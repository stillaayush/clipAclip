"""Compare the clips from the pipeline with your hand-marked answer key.

Run from the project root:
    python worker/evaluate.py
    python worker/evaluate.py --metadata output/metadata.json --key data/answer_key
    python worker/evaluate.py --tolerance 3

How it scores:
  A marked moment is FOUND when it falls inside a clip window
  (start_seconds to end_seconds), widened by --tolerance seconds on each side.
  A clip is a HIT when it contains at least one marked moment.

  recall    = marked moments found / marked moments
  precision = clips that are hits / clips returned

Answer key CSV (one file per recording, or several files in one folder):
    recording,time_seconds
    valo clip.mp4,192
    valo clip.mp4,03:45
Times can be seconds (192, 192.5) or mm:ss / h:mm:ss. Lines starting with # are ignored.
"""
import argparse
import csv
import json
import re
import sys
from pathlib import Path


def parse_time(text):
    """'192', '192.5', '03:12' or '1:03:12' -> seconds as a float."""
    text = str(text).strip()
    if ":" in text:
        seconds = 0.0
        for part in text.split(":"):
            seconds = seconds * 60 + float(part)
        return seconds
    return float(text)


def format_time(seconds):
    total = int(seconds)
    hours, rest = divmod(total, 3600)
    minutes, secs = divmod(rest, 60)
    if hours:
        return f"{hours}:{minutes:02d}:{secs:02d}"
    return f"{minutes:02d}:{secs:02d}"


def recording_of_clip(file_field):
    """'output\\valo clip_clip01.mp4' -> 'valo clip' (the recording it came from)."""
    stem = Path(str(file_field).replace("\\", "/")).stem
    return re.sub(r"_clip\d+$", "", stem)


def load_clips(path):
    """Read output/metadata.json. Clips are ranked in the order they appear."""
    data = json.loads(Path(path).read_text(encoding="utf-8"))
    if isinstance(data, dict):
        for key in ("clips", "events", "results"):
            if isinstance(data.get(key), list):
                data = data[key]
                break
        else:
            raise ValueError(f"{path}: expected a list of clips or a dict with a 'clips' list")
    clips = []
    for rank, item in enumerate(data, start=1):
        clips.append({
            "rank": rank,
            "recording": recording_of_clip(item["file"]),
            "start": float(item["start_seconds"]),
            "end": float(item["end_seconds"]),
            "score": item.get("score"),
            "audio": item.get("audio_score"),
            "speech": item.get("speech_score"),
        })
    return clips


def load_key(path):
    """Read the answer key (a CSV file or a folder of CSV files).

    Returns {recording name without extension: sorted list of moment times in seconds}.
    """
    path = Path(path)
    files = sorted(path.glob("*.csv")) if path.is_dir() else [path]
    moments = {}
    for file in files:
        with open(file, newline="", encoding="utf-8-sig") as handle:
            for row in csv.DictReader(handle):
                recording = (row.get("recording") or "").strip()
                seconds = (row.get("time_seconds") or "").strip()
                if not recording or not seconds or recording.startswith("#"):
                    continue
                moments.setdefault(Path(recording).stem, []).append(parse_time(seconds))
    return {name: sorted(times) for name, times in moments.items()}


def evaluate(clips, moments, tolerance=0.0):
    """Match one recording's clips against its marked moments."""
    found_by = {}      # index of marked moment -> rank of the first clip that covers it
    clip_hits = {}     # clip rank -> marked moments inside that clip
    for clip in clips:
        inside = [
            i for i, t in enumerate(moments)
            if clip["start"] - tolerance <= t <= clip["end"] + tolerance
        ]
        clip_hits[clip["rank"]] = [moments[i] for i in inside]
        for i in inside:
            found_by.setdefault(i, clip["rank"])
    hit_clips = sum(1 for hits in clip_hits.values() if hits)
    return {
        "marked": len(moments),
        "found": len(found_by),
        "clips": len(clips),
        "hit_clips": hit_clips,
        "recall": len(found_by) / len(moments) if moments else None,
        "precision": hit_clips / len(clips) if clips else None,
        "clip_hits": clip_hits,
        "missed": [moments[i] for i in range(len(moments)) if i not in found_by],
    }


def percent(value):
    return "n/a" if value is None else f"{100 * value:.0f}%"


def number(value, width):
    return f"{'-':>{width}}" if value is None else f"{float(value):>{width}.2f}"


def print_report(name, clips, result):
    print(f"\nRecording: {name}")
    print(f"  Marked moments: {result['marked']}   Clips returned: {result['clips']}")
    print(f"  Found {result['found']} of {result['marked']} marked moments   (recall {percent(result['recall'])})")
    print(f"  {result['hit_clips']} of {result['clips']} clips contain a marked moment   (precision {percent(result['precision'])})")
    print()
    print("  Rank  Window            Score  Audio  Speech   Result")
    for clip in clips:
        hits = result["clip_hits"][clip["rank"]]
        window = f"{format_time(clip['start'])}-{format_time(clip['end'])}"
        verdict = "HIT " + ", ".join(format_time(t) for t in hits) if hits else "extra (no marked moment)"
        print(f"  {clip['rank']:>4}  {window:<16}  {number(clip['score'], 5)}  {number(clip['audio'], 5)}  {number(clip['speech'], 6)}   {verdict}")
    if result["missed"]:
        print("\n  Missed moments: " + ", ".join(format_time(t) for t in result["missed"]))


def main(argv=None):
    parser = argparse.ArgumentParser(description="Compare detected clips with your answer key.")
    parser.add_argument("--metadata", nargs="+", default=["output/metadata.json"],
                        help="metadata.json from the pipeline (default: output/metadata.json)")
    parser.add_argument("--key", default="data/answer_key",
                        help="answer key CSV file or folder of CSV files (default: data/answer_key)")
    parser.add_argument("--tolerance", type=float, default=0.0,
                        help="extra seconds allowed around each clip window (default: 0)")
    args = parser.parse_args(argv)

    for path in args.metadata:
        if not Path(path).is_file():
            print(f"Cannot find {path}. Run the pipeline first so it writes metadata.json.")
            return 1
    if not Path(args.key).exists():
        print(f"Cannot find the answer key at {args.key}. Create a CSV with the columns recording,time_seconds.")
        return 1

    clips = []
    for path in args.metadata:
        clips.extend(load_clips(path))
    key = load_key(args.key)

    by_recording = {}
    for clip in clips:
        by_recording.setdefault(clip["recording"], []).append(clip)

    totals = {"marked": 0, "found": 0, "clips": 0, "hit_clips": 0}
    evaluated = 0
    for name, recording_clips in by_recording.items():
        if name not in key:
            print(f"\nRecording: {name}\n  No marked moments for this recording in {args.key}. "
                  f"Add rows with recording name '{name}.mp4' (or any extension).")
            continue
        result = evaluate(recording_clips, key[name], args.tolerance)
        print_report(name, recording_clips, result)
        evaluated += 1
        for field in totals:
            totals[field] += result[field]

    for name in key:
        if name not in by_recording:
            print(f"\nNote: the answer key has moments for '{name}' but no clips were found for it.")

    if evaluated > 1:
        recall = totals["found"] / totals["marked"] if totals["marked"] else None
        precision = totals["hit_clips"] / totals["clips"] if totals["clips"] else None
        print(f"\nAll recordings: recall {percent(recall)} ({totals['found']}/{totals['marked']}), "
              f"precision {percent(precision)} ({totals['hit_clips']}/{totals['clips']})")
    if evaluated == 0:
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
