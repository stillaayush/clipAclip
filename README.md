# clipAclip

clipAclip is a local-first studio for finding and reviewing shareable moments
in long gaming recordings. Scrubbing hours of footage for a few good moments
is slow; clipAclip analyzes a recording, ranks candidate clips, and gives the
creator the final say. **Nothing posts on its own.** Uploads and exports stay
on the machine running the studio.

## Architecture

The browser talks to a local Spring API, which starts the Python/FFmpeg worker.
The worker writes clip files and `metadata.json` to the job's local folder.
There is no required database, Redis service, cloud storage, or Docker runtime.

```mermaid
flowchart LR
    Browser["Creator Studio"] --> API["Local Spring Boot API"]
    API --> Worker["Python worker"]
    Worker --> Ingest["Ingest"]
    Ingest --> Detect["Detect"]
    Detect --> Rank["Rank"]
    Rank --> Render["Layout & Render"]
    Render --> Review["Review & Export"]
    Rank --> Evaluation["Evaluation"]
    Review --> Creator["Creator decides what to share"]
```

Pipeline: **Ingest → Detect → Rank → Layout & Render → Review & Export**.
**Evaluation** compares ranked output with hand-marked answer keys.

## Local setup

Requirements: Java 17+, Node.js 18.18+, npm, Python 3.10+, and FFmpeg on
`PATH`. Run these commands from the repository root to set up the worker:

```powershell
py -m venv .venv
.\.venv\Scripts\python.exe -m pip install -r worker\requirements.txt
```

In the first terminal, configure a private studio access code and start the
API (from `api/`):

```powershell
$env:CLIPACLIP_ACCESS_CODE = "<choose-a-private-access-code>"
Set-Location api
.\mvnw.cmd spring-boot:run
```

In a second terminal, start the Web Studio (from `web/`):

```powershell
Set-Location web
npm install
npm run dev
```

Open `http://localhost:3000`. This default workflow needs no external
database, Redis, or Docker service.

### Security and local data

The API uses `CLIPACLIP_ACCESS_CODE` to protect the studio. Set it to a
private value before starting the API, keep it out of source control and
screenshots, and change it if it is exposed. The API logs a warning while the
development default (`CLIP2026`) is active. Do not expose the studio to a
network or tunnel while using that default.

Uploaded source videos and rendered clips are stored under `uploads/`.
Non-expired jobs are restored after an API restart; large uploads use resumable
chunks. Expired job folders are automatically deleted after 72 hours by default.
Set `CLIPACLIP_JOB_RETENTION_HOURS` to change that window. CLI outputs default
to `output/`. These runtime folders and common video/audio files are ignored
by Git.

## Worker CLI and evaluation

From the repository root, inspect a local recording, run the full pipeline,
and compare its metadata with verified answer-key moments:

```powershell
.\.venv\Scripts\python.exe worker\inspect_audio.py "samples\your-recording.mp4"
.\.venv\Scripts\python.exe worker\pipeline.py "samples\your-recording.mp4" --shape vertical --length 30 --top 10
.\.venv\Scripts\python.exe worker\evaluate.py --metadata output\metadata.json --key data\answer_key
```

The pipeline supports vertical, square, and horizontal output, 15-, 30-, and
60-second clips, and optional caption and facecam settings. Add only verified,
hand-marked moments to `data/answer_key/`.

### Beta accuracy targets

These are **beta targets, not measured results**. They have not yet been
measured on raw VODs; evaluate against representative, hand-marked recordings
before treating them as achieved.

| Metric | Beta target | Measurement |
| --- | ---: | --- |
| Moment recall | ≥ 70% | Relevant answer-key moments covered by a returned clip |
| Clip precision | ≥ 50% | Returned clips overlapping a relevant answer-key moment |

Run the focused worker tests from the repository root:

```powershell
.\.venv\Scripts\python.exe -m unittest worker.test_audio_detect worker.test_worker worker.test_evaluate
```

The GitHub Actions workflow runs the same worker unit tests on pushes and pull
requests using Python 3.12.

Uploads must be footage you own or have permission to process. See the
[Terms of Use](web/app/terms/page.tsx) and [Privacy Policy](web/app/privacy/page.tsx).
