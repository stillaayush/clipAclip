"""Command-line entry point for the clipAclip local video worker."""

from __future__ import annotations

import argparse
import json
import shutil
from pathlib import Path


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
    parser.add_argument("--length", type=int, choices=(15, 30, 60), default=30)
    parser.add_argument("--top", type=int, default=10, help="Maximum number of clips to export")
    parser.add_argument("--model", default="base", help="faster-whisper model size (default: base)")
    parser.add_argument("--audio-threshold", type=float, default=0.65)
    parser.add_argument("--audio-weight", type=float, default=0.6)
    parser.add_argument("--speech-weight", type=float, default=0.4)
    parser.add_argument("--output-dir", type=Path, default=Path("output"))
    return parser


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
    if shutil.which("ffmpeg") is None:
        parser.error("ffmpeg was not found on PATH; install FFmpeg and open a new terminal")

    if __package__:
        from .audio_detect import audio_duration, detect_loud_moments, extracted_audio
        from .cut_clips import cut, format_timestamp
        from .rank_and_merge import rank_and_merge
        from .transcribe import transcribe_audio
    else:
        from audio_detect import audio_duration, detect_loud_moments, extracted_audio
        from cut_clips import cut, format_timestamp
        from rank_and_merge import rank_and_merge
        from transcribe import transcribe_audio

    args.output_dir.mkdir(parents=True, exist_ok=True)
    with extracted_audio(args.video) as audio_path:
        duration = audio_duration(audio_path)
        audio_moments = detect_loud_moments(
            audio_path,
            threshold=args.audio_threshold,
        )
        transcript_segments = transcribe_audio(audio_path, model_size=args.model)

    candidates = rank_and_merge(
        audio_moments,
        transcript_segments,
        video_duration=duration,
        clip_length=args.length,
        top_k=args.top,
        audio_weight=args.audio_weight,
        speech_weight=args.speech_weight,
    )

    metadata: list[dict[str, object]] = []
    for index, candidate in enumerate(candidates, start=1):
        output_path = args.output_dir / f"{args.video.stem}_clip{index:02d}.mp4"
        cut(
            args.video,
            format_timestamp(candidate.start),
            candidate.end - candidate.start,
            output_path,
            args.shape,
            args.facecam,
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
            }
        )

    metadata_path = args.output_dir / "metadata.json"
    metadata_path.write_text(json.dumps(metadata, indent=2, ensure_ascii=False) + "\n", encoding="utf-8")

    print(f"{'Clip':<6} {'Start (s)':>10} {'End (s)':>10} {'Score':>8}  Transcript")
    print("-" * 76)
    for index, candidate in enumerate(candidates, start=1):
        snippet = candidate.transcript.replace("\n", " ")[:48]
        print(
            f"{index:<6} {candidate.start:>10.2f} {candidate.end:>10.2f} "
            f"{candidate.score:>8.3f}  {snippet}"
        )
    print(f"Exported {len(candidates)} clip(s); metadata saved to {metadata_path}")


if __name__ == "__main__":
    main()
