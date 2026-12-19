"""Command-line entry point for the clipAclip local video worker."""

from __future__ import annotations

import argparse
import json
import shutil
from pathlib import Path


GAMING_PROMPT = (
    "Gaming commentary with English and Hinglish slang, player callouts, "
    "agent and map names, and short excited reactions."
)


def _parser() -> argparse.ArgumentParser:
    if __package__:
        from .cut_clips import parse_facecam
    else:
        from cut_clips import parse_facecam

    parser = argparse.ArgumentParser(
        description="Detect, rank, and export short clips from a recording."
    )
    parser.add_argument("video", type=Path, help="Path to an MP4/MKV recording")
    parser.add_argument("--shape", choices=("vertical", "square", "horizontal"), default="vertical")
    parser.add_argument("--facecam", type=parse_facecam, help="Normalized facecam crop as x,y,w,h")
    parser.add_argument("--auto-facecam", action="store_true")
    parser.add_argument("--length", type=int, choices=(15, 30, 60), default=30)
    parser.add_argument("--top", type=int, default=10, help="Maximum number of clips to export")
    parser.add_argument("--model", default="base", help="faster-whisper model size (default: base)")
    parser.add_argument("--initial-prompt", default=GAMING_PROMPT)
    parser.add_argument("--audio-threshold", type=float, default=0.65)
    parser.add_argument("--audio-weight", type=float, default=0.6)
    parser.add_argument("--speech-weight", type=float, default=0.4)
    parser.add_argument("--captions", action="store_true")
    parser.add_argument("--caption-size", type=int, default=52)
    parser.add_argument("--caption-color", default="#FFFFFF")
    parser.add_argument("--caption-highlight-color", default="#9AF25C")
    parser.add_argument("--caption-font", type=Path)
    parser.add_argument(
        "--audio-preset",
        choices=("Off", "Voice Boost", "Balanced Broadcast", "Bass Punch"),
        default="Off",
    )
    parser.add_argument("--normalize-audio", action="store_true")
    parser.add_argument("--manual-times-file", type=Path)
    parser.add_argument("--rerender-index", type=int)
    parser.add_argument("--rerender-start", type=float)
    parser.add_argument("--rerender-end", type=float)
    parser.add_argument("--rerender-transcript")
    parser.add_argument("--output-dir", type=Path, default=Path("output"))
    parser.add_argument("--progress-file", type=Path)
    return parser


def _set_stage(args: argparse.Namespace, stage: str) -> None:
    if args.progress_file is not None:
        args.progress_file.write_text(stage, encoding="utf-8")


def _caption_words(segment: object) -> list[tuple[float, float, str]]:
    return [
        (float(word.start), float(word.end), str(word.text))
        for word in getattr(segment, "words", ())
    ]


def _render_options(args: argparse.Namespace, facecam: object) -> dict[str, object]:
    return {
        "facecam": facecam,
        "caption_size": args.caption_size,
        "caption_color": args.caption_color,
        "caption_highlight_color": args.caption_highlight_color,
        "caption_font": args.caption_font,
        "audio_preset": args.audio_preset,
        "normalize_audio": args.normalize_audio,
    }


def _write_metadata(output_dir: Path, metadata: list[dict[str, object]]) -> None:
    (output_dir / "metadata.json").write_text(
        json.dumps(metadata, indent=2, ensure_ascii=False) + "\n",
        encoding="utf-8",
    )


def _rerender_clip(args: argparse.Namespace, facecam: object) -> None:
    if args.rerender_index is None or args.rerender_start is None or args.rerender_end is None:
        raise ValueError("Rerender requires a clip index, start time, and end time.")
    if args.rerender_index < 0 or args.rerender_end <= args.rerender_start:
        raise ValueError("Rerender time bounds or clip index are invalid.")
    metadata_path = args.output_dir / "metadata.json"
    metadata = json.loads(metadata_path.read_text(encoding="utf-8"))
    if not isinstance(metadata, list) or args.rerender_index >= len(metadata):
        raise ValueError("The clip to rerender was not found.")
    clip = metadata[args.rerender_index]
    if not isinstance(clip, dict) or not isinstance(clip.get("file"), str):
        raise ValueError("Clip metadata is invalid.")
    output_path = args.output_dir / Path(clip["file"]).name
    if output_path.parent.resolve() != args.output_dir.resolve():
        raise ValueError("Clip output path is invalid.")

    if __package__:
        from .cut_clips import cut, format_timestamp
    else:
        from cut_clips import cut, format_timestamp

    transcript = args.rerender_transcript or ""
    cut(
        args.video,
        format_timestamp(args.rerender_start),
        args.rerender_end - args.rerender_start,
        output_path,
        args.shape,
        **_render_options(args, facecam),
        caption_text=transcript,
    )
    clip.update(
        file=str(output_path),
        start_seconds=round(args.rerender_start, 3),
        end_seconds=round(args.rerender_end, 3),
        transcript=transcript,
        words=[],
    )
    _write_metadata(args.output_dir, metadata)


def main(argv: list[str] | None = None) -> None:
    parser = _parser()
    args = parser.parse_args(argv)
    if not args.video.is_file():
        parser.error(f"input video does not exist: {args.video}")
    if args.top <= 0:
        parser.error("--top must be greater than zero")
    if not 0 <= args.audio_threshold <= 1:
        parser.error("--audio-threshold must be between 0 and 1")
    if args.audio_weight < 0 or args.speech_weight < 0:
        parser.error("score weights must be non-negative")
    if args.audio_weight + args.speech_weight == 0:
        parser.error("at least one of --audio-weight and --speech-weight must be positive")
    if args.captions and not 16 <= args.caption_size <= 120:
        parser.error("--caption-size must be between 16 and 120")
    if args.caption_font is not None and not args.caption_font.is_file():
        parser.error(f"caption font does not exist: {args.caption_font}")
    if args.shape != "vertical" and (args.facecam is not None or args.auto_facecam):
        parser.error("Facecam-on-top is only available for vertical clips")
    if shutil.which("ffmpeg") is None:
        parser.error("ffmpeg was not found on PATH; install FFmpeg and open a new terminal")

    if __package__:
        from .cut_clips import cut, format_timestamp, parse_timestamp, read_times_file
        from .rank_and_merge import rank_and_merge
        from .transcribe import transcribe_audio
    else:
        from cut_clips import cut, format_timestamp, parse_timestamp, read_times_file
        from rank_and_merge import rank_and_merge
        from transcribe import transcribe_audio

    facecam = args.facecam
    if facecam is None and args.auto_facecam:
        if __package__:
            from .facecam import detect_facecam
        else:
            from facecam import detect_facecam
        facecam = detect_facecam(args.video)
        if facecam is None:
            print("No facecam was detected; rendering the standard vertical crop.")

    args.output_dir.mkdir(parents=True, exist_ok=True)
    if args.rerender_index is not None:
        _set_stage(args, "RENDERING")
        _rerender_clip(args, facecam)
        return

    metadata: list[dict[str, object]] = []
    if args.manual_times_file is not None:
        if not args.manual_times_file.is_file():
            parser.error(f"manual timestamp file does not exist: {args.manual_times_file}")
        try:
            manual_entries = read_times_file(args.manual_times_file)
        except ValueError as exc:
            parser.error(str(exc))
        manual_transcript = []
        if args.captions:
            _set_stage(args, "ANALYSING")
            if __package__:
                from .audio_detect import extracted_audio
            else:
                from audio_detect import extracted_audio
            with extracted_audio(args.video) as audio_path:
                manual_transcript = transcribe_audio(
                    audio_path,
                    model_size=args.model,
                    initial_prompt=args.initial_prompt or None,
                )
        _set_stage(args, "RENDERING")
        for index, (start, duration) in enumerate(manual_entries[: args.top], start=1):
            start_seconds = parse_timestamp(start)
            output_path = args.output_dir / f"{args.video.stem}_clip{index:02d}.mp4"
            words = [
                word
                for segment in manual_transcript
                for word in _caption_words(segment)
                if word[1] > start_seconds and word[0] < start_seconds + duration
            ]
            cut(
                args.video,
                format_timestamp(start_seconds),
                duration,
                output_path,
                **_render_options(args, facecam),
                caption_words=words if args.captions else (),
            )
            metadata.append(
                {
                    "file": str(output_path),
                    "start_seconds": round(start_seconds, 3),
                    "end_seconds": round(start_seconds + duration, 3),
                    "score": 0.0,
                    "audio_score": 0.0,
                    "speech_score": 0.0,
                    "transcript": " ".join(text for _start, _end, text in words).strip(),
                    "words": [
                        {"start": start, "end": end, "text": text}
                        for start, end, text in words
                    ],
                }
            )
    else:
        _set_stage(args, "ANALYSING")
        if __package__:
            from .audio_detect import audio_duration, detect_loud_moments, extracted_audio
        else:
            from audio_detect import audio_duration, detect_loud_moments, extracted_audio
        with extracted_audio(args.video) as audio_path:
            duration = audio_duration(audio_path)
            audio_moments = detect_loud_moments(
                audio_path,
                threshold=args.audio_threshold,
            )
            transcript_segments = transcribe_audio(
                audio_path,
                model_size=args.model,
                initial_prompt=args.initial_prompt or None,
            )
        _set_stage(args, "RANKING")
        candidates = rank_and_merge(
            audio_moments,
            transcript_segments,
            video_duration=duration,
            clip_length=args.length,
            top_k=args.top,
            audio_weight=args.audio_weight,
            speech_weight=args.speech_weight,
        )
        _set_stage(args, "RENDERING")
        for index, candidate in enumerate(candidates, start=1):
            output_path = args.output_dir / f"{args.video.stem}_clip{index:02d}.mp4"
            words = [
                word
                for segment in transcript_segments
                for word in _caption_words(segment)
                if word[1] > candidate.start and word[0] < candidate.end
            ]
            cut(
                args.video,
                format_timestamp(candidate.start),
                candidate.end - candidate.start,
                output_path,
                **_render_options(args, facecam),
                caption_words=words if args.captions else (),
            )
            metadata.append(
                {
                    "file": str(output_path),
                    "start_seconds": round(candidate.start, 3),
                    "end_seconds": round(candidate.end, 3),
                    "score": round(candidate.score, 4),
                    "audio_score": round(candidate.audio_score, 4),
                    "speech_score": round(candidate.speech_score, 4),
                    "transcript": candidate.transcript,
                    "words": [
                        {"start": start, "end": end, "text": text}
                        for start, end, text in words
                    ],
                }
            )

    _write_metadata(args.output_dir, metadata)
    print(f"Exported {len(metadata)} clip(s); metadata saved to {args.output_dir / 'metadata.json'}")


if __name__ == "__main__":
    main()
