# clipAclip

clipAclip turns long gaming recordings into short, reviewable clips so creators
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

Milestone 1 includes a Spring Boot API and Next.js Creator Studio connected to
the local Python worker. Processing is local, and job status is held in memory.

## Architecture

```text
Creator
  |
  v
Next.js + TypeScript
  |
  v
Spring Boot API
  |
  v
Python worker
  |-- FFmpeg audio extraction and clip rendering
  |-- loud-moment detection (NumPy)
  |-- speech transcription and reaction scoring (faster-whisper)
  |
  v
Ranked clips + output/metadata.json
```

The Creator Studio uploads recordings to the local API, which runs the worker
and serves the resulting ranked clips for review and download.

## Run the application

Requirements: Java 17+, Node.js 18.18+, npm, Python with
`worker/requirements.txt` installed in `.venv`, and FFmpeg on `PATH`.

In the first PowerShell terminal, from the repository root:

```powershell
Set-Location api
.\mvnw.cmd spring-boot:run
```

In a second terminal:

```powershell
Set-Location web
npm install
npm run dev
```

Open `http://localhost:3000`. The default access code is `CLIP2026`; set
`CLIPACLIP_ACCESS_CODE` in the API environment to change it. Uploaded files and
rendered clips are stored under the Git-ignored `uploads/` directory.

To expose the Creator Studio through a Cloudflare Quick Tunnel, start this in
another terminal:

```powershell
cloudflared tunnel --url http://localhost:3000
```

Open the public URL printed by `cloudflared`; the Next.js server continues to
proxy `/api` requests to the local API.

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
