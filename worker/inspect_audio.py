"""Show what the audio detector finds in a recording, to check it before trusting it.

Usage (from the project root):
    python worker/inspect_audio.py "samples/valo clip.mp4"
"""
import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).parent))

from audio_detect import audio_duration, detect_loud_moments, extracted_audio


def clock(seconds):
    total = int(seconds)
    return f"{total // 60:02d}:{total % 60:02d}"


def main():
    if len(sys.argv) != 2:
        print('Usage: python worker/inspect_audio.py "samples/your recording.mp4"')
        return 1
    with extracted_audio(Path(sys.argv[1])) as audio:
        length = audio_duration(audio)
        moments = detect_loud_moments(audio)

    flagged = sum(m.end - m.start for m in moments)
    print(f"Recording length: {clock(length)}   Moments found: {len(moments)}")
    print(f"Time flagged as active: {flagged:.0f}s of {length:.0f}s ({100 * flagged / length:.0f}%)")
    print("A healthy result flags a small share of the recording in short moments.")
    print("If most of it is flagged, or one moment lasts minutes, the audio is loud all the way through.")
    print()
    print("Rank  Window            Length   Score")
    for rank, m in enumerate(sorted(moments, key=lambda m: m.score, reverse=True), start=1):
        print(f"{rank:>4}  {clock(m.start)}-{clock(m.end)}      {m.end - m.start:>5.1f}s   {m.score:>5.2f}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
