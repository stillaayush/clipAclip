"""Cut video clips with FFmpeg.

Standalone usage:
    python worker/cut_clips.py samples/match1.mp4 samples/match1_times.txt

Each non-empty line in the times file is ``start duration`` (for example
``12:30 30``). Start times may be mm:ss or hh:mm:ss.
"""

from __future__ import annotations

import argparse
import math
import subprocess
from pathlib import Path

Facecam = tuple[float, float, float, float]

SHAPES = {
    "vertical": "crop='min(iw,ih*9/16)':'min(ih,iw*16/9)',scale=1080:1920",
    "square": "crop='min(iw,ih)':'min(iw,ih)',scale=1080:1080",
    "horizontal": "scale=1920:1080",
}


def parse_facecam(value: str) -> Facecam:
    """Parse normalized x,y,w,h coordinates for the facecam crop."""
    try:
        coordinates = tuple(float(part.strip()) for part in value.split(","))
    except ValueError as exc:
        raise argparse.ArgumentTypeError("facecam must be four comma-separated numbers") from exc
    if len(coordinates) != 4:
        raise argparse.ArgumentTypeError("facecam must be four comma-separated numbers")
    x, y, width, height = coordinates
    if (
        not all(math.isfinite(coordinate) for coordinate in coordinates)
        or x < 0
        or y < 0
        or width <= 0
        or height <= 0
        or x + width > 1
        or y + height > 1
    ):
        raise argparse.ArgumentTypeError(
            "facecam coordinates must be within 0 to 1 and define a non-empty rectangle"
        )
    return x, y, width, height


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
    facecam: Facecam | None = None,
) -> None:
    """Cut one clip, transcoding it to the requested aspect ratio."""
    if shape not in SHAPES:
        raise ValueError(f"Unknown shape {shape!r}; choose from {', '.join(SHAPES)}")
    if facecam is not None:
        facecam = parse_facecam(",".join(str(coordinate) for coordinate in facecam))
        if shape != "vertical":
            raise ValueError("Facecam-on-top is only available for vertical clips")
    parse_timestamp(start)
    if length <= 0:
        raise ValueError("Clip duration must be greater than zero")
    if not video.is_file():
        raise FileNotFoundError(f"Input video does not exist: {video}")

    out.parent.mkdir(parents=True, exist_ok=True)
    cmd = [
        "ffmpeg", "-loglevel", "error", "-y",
        "-ss", start, "-i", str(video), "-t", f"{length:g}",
    ]
    if facecam is not None:
        x, y, width, height = facecam
        cmd.extend([
            "-filter_complex",
            (
                f"[0:v]split=2[face_src][game_src];"
                f"[face_src]crop=w='min(iw,max(2,trunc(iw*{width}/2)*2))':"
                f"h='min(ih,max(2,trunc(ih*{height}/2)*2))':"
                f"x='min(iw-ow,max(0,trunc(iw*{x})))':"
                f"y='min(ih-oh,max(0,trunc(ih*{y})))',"
                "scale=1080:640:force_original_aspect_ratio=increase,"
                "crop=1080:640[face];"
                "[game_src]scale=1080:1280:force_original_aspect_ratio=increase,"
                "crop=1080:1280[game];"
                "[face][game]vstack=inputs=2,setsar=1[v]"
            ),
            "-map", "[v]", "-map", "0:a?",
        ])
    else:
        cmd.extend(["-vf", SHAPES[shape]])
    cmd.extend([
        "-c:v", "libx264",
        "-pix_fmt", "yuv420p",
        "-c:a", "aac",
        "-movflags", "+faststart",
        str(out),
    ])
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
    parser.add_argument("--facecam", type=parse_facecam)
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
        cut(args.video, start, duration, out, args.shape, args.facecam)
        print(f"saved {out}")


if __name__ == "__main__":
    main()
