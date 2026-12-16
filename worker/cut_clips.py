"""Cut video clips with FFmpeg.

Standalone usage:
    python worker/cut_clips.py samples/match1.mp4 samples/match1_times.txt

Each non-empty line in the times file is ``start duration`` (for example
``12:30 30``). Start times may be mm:ss or hh:mm:ss.
"""

from __future__ import annotations

import argparse
import subprocess
from pathlib import Path

SHAPES = {
    "vertical": "crop=ih*9/16:ih,scale=1080:1920",
    "square": "crop=ih:ih,scale=1080:1080",
    "horizontal": "scale=1920:1080",
}


def parse_timestamp(value: str) -> float:
    """Convert mm:ss or hh:mm:ss to seconds and reject malformed values."""
    parts = value.split(":")
    if len(parts) not in (2, 3):
        raise ValueError(f"Invalid timestamp {value!r}; use mm:ss or hh:mm:ss")

    try:
        numbers = [float(part) for part in parts]
    except ValueError as exc:
        raise ValueError(f"Invalid timestamp {value!r}; use numeric time fields") from exc

    if any(number < 0 for number in numbers):
        raise ValueError(f"Invalid timestamp {value!r}; values must be non-negative")
    if not 0 <= numbers[-1] < 60 or (len(numbers) == 3 and not 0 <= numbers[-2] < 60):
        raise ValueError(f"Invalid timestamp {value!r}; seconds and minutes must be below 60")

    if len(numbers) == 2:
        return numbers[0] * 60 + numbers[1]
    return numbers[0] * 3600 + numbers[1] * 60 + numbers[2]


def format_timestamp(seconds: float) -> str:
    """Format seconds as an FFmpeg-compatible hh:mm:ss.mmm timestamp."""
    milliseconds = round(seconds * 1000)
    hours, remainder = divmod(milliseconds, 3_600_000)
    minutes, remainder = divmod(remainder, 60_000)
    whole_seconds, milliseconds = divmod(remainder, 1000)
    return f"{hours:02d}:{minutes:02d}:{whole_seconds:02d}.{milliseconds:03d}"


def cut(
    video: Path,
    start: str,
    length: int | float,
    out: Path,
    shape: str = "vertical",
) -> None:
    """Cut one clip, transcoding it to the requested aspect ratio."""
    if shape not in SHAPES:
        raise ValueError(f"Unknown shape {shape!r}; choose from {', '.join(SHAPES)}")
    parse_timestamp(start)
    if length <= 0:
        raise ValueError("Clip duration must be greater than zero")
    if not video.is_file():
        raise FileNotFoundError(f"Input video does not exist: {video}")

    out.parent.mkdir(parents=True, exist_ok=True)
    cmd = [
        "ffmpeg", "-loglevel", "error", "-y",
        "-ss", start, "-i", str(video), "-t", f"{length:g}",
        "-vf", SHAPES[shape],
        "-c:v", "libx264", "-c:a", "aac",
        str(out),
    ]
    subprocess.run(cmd, check=True)


def read_times_file(times_file: Path) -> list[tuple[str, int]]:
    """Read and validate start/duration rows, preserving source line numbers."""
    entries: list[tuple[str, int]] = []
    for line_number, line in enumerate(times_file.read_text(encoding="utf-8").splitlines(), start=1):
        fields = line.split()
        if not fields:
            continue
        if len(fields) != 2:
            raise ValueError(f"{times_file}:{line_number}: expected 'start duration'")
        start, duration_text = fields
        parse_timestamp(start)
        try:
            duration = int(duration_text)
        except ValueError as exc:
            raise ValueError(f"{times_file}:{line_number}: duration must be a whole number") from exc
        if duration <= 0:
            raise ValueError(f"{times_file}:{line_number}: duration must be greater than zero")
        entries.append((start, duration))
    return entries


def main(argv: list[str] | None = None) -> None:
    parser = argparse.ArgumentParser(description="Cut clips listed in a times file.")
    parser.add_argument("video", type=Path)
    parser.add_argument("times_file", type=Path)
    parser.add_argument("--shape", choices=SHAPES, default="vertical")
    parser.add_argument("--output-dir", type=Path, default=Path("output"))
    args = parser.parse_args(argv)

    if not args.video.is_file():
        parser.error(f"input video does not exist: {args.video}")
    if not args.times_file.is_file():
        parser.error(f"times file does not exist: {args.times_file}")

    try:
        entries = read_times_file(args.times_file)
    except ValueError as exc:
        parser.error(str(exc))

    for index, (start, duration) in enumerate(entries, start=1):
        out = args.output_dir / f"{args.video.stem}_clip{index:02d}.mp4"
        cut(args.video, start, duration, out, args.shape)
        print(f"saved {out}")


if __name__ == "__main__":
    main()
