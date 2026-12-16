"""Cut clips from a recording using start times you type in a text file.

Usage:
    python worker/cut_clips.py samples/match1.mp4 samples/match1_times.txt

Each line in the times file is: start, length in seconds, e.g. 12:30 30
Start can be mm:ss or hh:mm:ss.
"""

import subprocess
import sys
from pathlib import Path

SHAPES = {
    "vertical": "crop=ih*9/16:ih,scale=1080:1920",   # 9:16
    "square": "crop=ih:ih,scale=1080:1080",          # 1:1
    "horizontal": "scale=1920:1080",                 # 16:9
}


def cut(video: Path, start: str, length: int, out: Path, shape: str = "vertical") -> None:
    cmd = [
        "ffmpeg", "-loglevel", "error", "-y",
        "-ss", start, "-i", str(video), "-t", str(length),
        "-vf", SHAPES[shape],
        "-c:v", "libx264", "-c:a", "aac",
        str(out),
    ]
    subprocess.run(cmd, check=True)


def main() -> None:
    video = Path(sys.argv[1])
    times_file = Path(sys.argv[2])
    out_dir = Path("output")
    out_dir.mkdir(exist_ok=True)

    lines = [l.split() for l in times_file.read_text().splitlines() if l.strip()]
    for i, (start, length) in enumerate(lines, start=1):
        out = out_dir / f"{video.stem}_clip{i:02d}.mp4"
        cut(video, start, int(length), out)
        print(f"saved {out}")


if __name__ == "__main__":
    main()
