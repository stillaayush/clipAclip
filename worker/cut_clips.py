"""Cut video clips with FFmpeg.

Standalone usage:
    python worker/cut_clips.py samples/match1.mp4 samples/match1_times.txt

Each non-empty line in the times file is ``start duration`` (for example
``12:30 30``). Start times may be mm:ss or hh:mm:ss.
"""

from __future__ import annotations

import argparse
import math
import re
import subprocess
from pathlib import Path
from typing import Sequence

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


def _ass_color(value: str) -> str:
    if len(value) != 7 or value[0] != "#" or any(
        character not in "0123456789abcdefABCDEF" for character in value[1:]
    ):
        raise ValueError("Caption colors must be #RRGGBB values")
    red, green, blue = value[1:3], value[3:5], value[5:7]
    return f"&H00{blue}{green}{red}".upper()


def _ass_timestamp(seconds: float) -> str:
    centiseconds = max(0, round(seconds * 100))
    hours, remainder = divmod(centiseconds, 360_000)
    minutes, remainder = divmod(remainder, 6_000)
    whole_seconds, centiseconds = divmod(remainder, 100)
    return f"{hours}:{minutes:02d}:{whole_seconds:02d}.{centiseconds:02d}"


def _ass_text(value: str) -> str:
    return re.sub(r"[\x00-\x1f]+", " ", value).replace("{", r"\{").replace("}", r"\}")


def write_ass_subtitles(
    subtitle_path: Path,
    clip_start: float,
    clip_end: float,
    words: Sequence[tuple[float, float, str]],
    fallback_text: str,
    font_size: int,
    primary_color: str,
    highlight_color: str,
    font_name: str,
) -> None:
    """Write bold, outlined ASS captions with karaoke word highlighting."""
    if not 16 <= font_size <= 120:
        raise ValueError("Caption font size must be between 16 and 120")
    primary = _ass_color(primary_color)
    highlight = _ass_color(highlight_color)
    safe_font_name = font_name.replace(",", "").replace("\n", "").replace("\r", "") or "Arial"
    events: list[str] = []
    usable_words = [
        (max(start, clip_start), min(end, clip_end), text.strip())
        for start, end, text in words
        if end > clip_start and start < clip_end and text.strip()
    ]
    if usable_words:
        karaoke: list[str] = []
        for start, end, text in usable_words:
            duration = max(1, round((min(end, clip_end) - max(start, clip_start)) * 100))
            escaped = _ass_text(text)
            karaoke.append(f"{{\\kf{duration}}}{escaped} ")
        events.append(
            f"Dialogue: 0,{_ass_timestamp(max(0, usable_words[0][0] - clip_start))},"
            f"{_ass_timestamp(min(clip_end, usable_words[-1][1]) - clip_start)},Default,,0,0,0,,"
            + "".join(karaoke).strip()
        )
    elif fallback_text.strip():
        safe_text = _ass_text(fallback_text.strip())
        events.append(
            f"Dialogue: 0,0,{_ass_timestamp(clip_end - clip_start)},Default,,0,0,0,,{safe_text}"
        )
    script = (
        "[Script Info]\n"
        "ScriptType: v4.00+\n"
        "PlayResX: 1080\n"
        "PlayResY: 1920\n"
        "WrapStyle: 2\n"
        "ScaledBorderAndShadow: yes\n"
        "\n[V4+ Styles]\n"
        "Format: Name, Fontname, Fontsize, PrimaryColour, SecondaryColour, OutlineColour, "
        "BackColour, Bold, Italic, Underline, StrikeOut, ScaleX, ScaleY, Spacing, Angle, "
        "BorderStyle, Outline, Shadow, Alignment, MarginL, MarginR, MarginV, Encoding\n"
        f"Style: Default,{safe_font_name},{font_size},{highlight},{primary},&H00101010,"
        "&H80000000,-1,0,0,0,100,100,0,0,1,4,1,2,70,70,220,1\n"
        "\n[Events]\n"
        "Format: Layer, Start, End, Style, Name, MarginL, MarginR, MarginV, Effect, Text\n"
        + "\n".join(events)
        + "\n"
    )
    subtitle_path.write_text(script, encoding="utf-8-sig")


def _escape_filter_path(path: Path) -> str:
    return (
        path.resolve().as_posix()
        .replace("\\", "\\\\")
        .replace(":", r"\:")
        .replace("'", r"\'")
        .replace(",", r"\,")
    )


def _subtitles_filter(subtitle_path: Path, font_path: Path | None) -> str:
    options = f"filename='{_escape_filter_path(subtitle_path)}'"
    if font_path is not None:
        options += f":fontsdir='{_escape_filter_path(font_path.parent)}'"
    return f"subtitles={options}"


def _audio_filter(preset: str, normalize_audio: bool) -> str | None:
    presets = {
        "Off": [],
        "Voice Boost": [
            "highpass=f=80",
            "equalizer=f=250:t=q:w=1:g=-2",
            "equalizer=f=3000:t=q:w=1:g=3",
        ],
        "Balanced Broadcast": [
            "highpass=f=70",
            "equalizer=f=180:t=q:w=1:g=-1.5",
            "equalizer=f=2500:t=q:w=1:g=2",
        ],
        "Bass Punch": [
            "equalizer=f=90:t=q:w=1:g=4",
            "equalizer=f=280:t=q:w=1:g=-1",
        ],
    }
    if preset not in presets:
        raise ValueError(f"Unknown audio preset {preset!r}")
    filters = presets[preset].copy()
    if normalize_audio:
        filters.append("loudnorm=I=-16:TP=-1.5:LRA=11")
    return ",".join(filters) or None


def cut(
    video: Path,
    start: str,
    length: int | float,
    out: Path,
    shape: str = "vertical",
    facecam: Facecam | None = None,
    *,
    caption_words: Sequence[tuple[float, float, str]] = (),
    caption_text: str = "",
    caption_size: int = 52,
    caption_color: str = "#FFFFFF",
    caption_highlight_color: str = "#9AF25C",
    caption_font: Path | None = None,
    audio_preset: str = "Off",
    normalize_audio: bool = False,
) -> None:
    """Cut one clip, transcoding it to the requested aspect ratio."""
    if shape not in SHAPES:
        raise ValueError(f"Unknown shape {shape!r}; choose from {', '.join(SHAPES)}")
    clip_start = parse_timestamp(start)
    clip_end = clip_start + length
    if facecam is not None:
        facecam = parse_facecam(",".join(str(coordinate) for coordinate in facecam))
        if shape != "vertical":
            raise ValueError("Facecam-on-top is only available for vertical clips")
    if length <= 0:
        raise ValueError("Clip duration must be greater than zero")
    if not video.is_file():
        raise FileNotFoundError(f"Input video does not exist: {video}")

    out.parent.mkdir(parents=True, exist_ok=True)
    cmd = [
        "ffmpeg", "-loglevel", "error", "-y",
        "-ss", start, "-i", str(video), "-t", f"{length:g}",
    ]
    subtitle_filter: str | None = None
    if caption_words or caption_text.strip():
        subtitle_path = out.with_suffix(".ass")
        font_name = caption_font.stem if caption_font is not None else "Arial"
        write_ass_subtitles(
            subtitle_path,
            clip_start,
            clip_end,
            caption_words,
            caption_text,
            caption_size,
            caption_color,
            caption_highlight_color,
            font_name,
        )
        subtitle_filter = _subtitles_filter(subtitle_path, caption_font)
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
        ])
        if subtitle_filter:
            cmd[cmd.index("-filter_complex") + 1] += f";[v]{subtitle_filter}[outv]"
            cmd.extend(["-map", "[outv]"])
        else:
            cmd.extend(["-map", "[v]"])
        cmd.extend(["-map", "0:a?"])
    else:
        video_filter = SHAPES[shape]
        if subtitle_filter:
            video_filter += f",{subtitle_filter}"
        cmd.extend(["-vf", video_filter])
    audio_filter = _audio_filter(audio_preset, normalize_audio)
    if audio_filter:
        cmd.extend(["-af", audio_filter])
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
