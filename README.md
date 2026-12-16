# AceReel (stream-to-shorts)

AceReel turns long gaming recordings into short, reviewable clips so creators
can quickly find and publish their best moments.

## MVP scope

- Upload a long-form gameplay recording.
- Detect likely highlights using audio energy spikes and English/Hinglish
  gaming-reaction speech.
- Review the detected clips before publishing.
- Export clips in vertical 9:16, square 1:1, or horizontal 16:9 formats.
- Provide English and Hinglish captions for review through timestamped worker
  transcripts. Caption styling and burn-in can be added in the review/export
  experience.

The current Phase 1 implementation is the local Python worker. The API and web
directories are placeholders for Phase 2.

## Architecture

```text
Creator
  |
  v
Next.js + TypeScript (Phase 2)
  |
  v
Spring Boot API (Phase 2) ---- PostgreSQL (Phase 2)
  |
  v
Redis job queue (Phase 2)
  |
  v
Python worker (Phase 1)
  |-- FFmpeg audio extraction and clip rendering
  |-- loud-moment detection (NumPy)
  |-- speech transcription and reaction scoring (faster-whisper)
  |
  v
Ranked clips + output/metadata.json
```

In the Phase 1 local workflow, run the Python worker directly on a recording.
Phase 2 will connect the web upload and review flow to the worker through the
API and queue.

## Run the worker

Requirements: Python 3.10+, FFmpeg available on `PATH`, and enough disk space
for the source recording and rendered clips. The default `base` transcription
model runs on CPU; its first run downloads the model.

From the repository root in PowerShell:

```powershell
py -m venv .venv
.\.venv\Scripts\Activate.ps1
python -m pip install -r worker/requirements.txt
```

If PowerShell blocks environment activation, run
`Set-ExecutionPolicy -Scope CurrentUser RemoteSigned`, then activate again.

Place a recording in `samples/` and run:

```powershell
python worker/pipeline.py samples/match1.mp4 --shape vertical --length 30 --top 10
```

Supported shapes are `vertical`, `square`, and `horizontal`; supported lengths
are 15, 30, and 60 seconds. The worker writes rendered MP4 clips and
`output/metadata.json`. Both local recording and output directories are ignored
by Git.

To cut manually selected timestamps instead of running highlight detection,
create a text file with one `start duration` entry per line (`mm:ss` or
`hh:mm:ss`) and run:

```powershell
python worker/cut_clips.py samples/match1.mp4 samples/match1_times.txt --shape vertical
```

Run the dependency-light worker tests from the repository root with:

```powershell
python -m unittest worker.test_worker
```
