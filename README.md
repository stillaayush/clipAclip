# clipAclip

clipAclip is a local-first highlight clipper for raw gaming VODs. A long
recording can contain hours of quiet gameplay and only a few moments worth
sharing; finding them by scrubbing manually is slow and easy to get wrong.
clipAclip analyzes audio and speech, ranks likely highlights, and turns them
into reviewable clips without sending recordings to a hosted processing service.

## Architecture and pipeline

The Next.js 15 Web Studio sends recordings and clip settings to the Spring Boot
3 API. The API runs the local Python worker, which analyzes and renders clips.
Job state is held in memory; uploads and generated files stay on the local
machine.

```mermaid
flowchart LR
    Web["Next.js 15 Web Studio"] --> API["Spring Boot 3 API"]
    API --> Worker["Python / FFmpeg Worker"]
    subgraph Pipeline["Local clip pipeline"]
        Audio["Extract audio"] --> Peaks["Detect audio peaks"]
        Peaks --> Transcribe["Transcribe speech"]
        Transcribe --> Rank["Rank and merge moments"]
        Rank --> Render["Cut clips, captions, and facecam"]
        Render --> Metadata["metadata.json"]
    end
    Worker --> Audio
```

## Run locally

Local development needs Java 17+, Node.js 18.18+, npm, Python 3.10+, and
FFmpeg on `PATH`. No PostgreSQL, Redis, cloud storage, or other external
service is required. PostgreSQL and Redis are deferred until public launch.

Create the worker environment once, from the repository root:

```powershell
py -m venv .venv
.\.venv\Scripts\Activate.ps1
python -m pip install -r worker/requirements.txt
```

In the first PowerShell terminal, set a private access code and start the API:

```powershell
$env:CLIPACLIP_ACCESS_CODE = "<choose-a-private-access-code>"
Set-Location api
.\mvnw.cmd spring-boot:run
```

In a second terminal, start the Web Studio:

```powershell
Set-Location web
npm install
npm run dev
```

Open `http://localhost:3000`.

Never commit the access code or expose the development default. If you choose
to expose the studio through a `cloudflared` tunnel, set the private
`CLIPACLIP_ACCESS_CODE` first, restart the API with that environment value,
and only then start the tunnel:

```powershell
cloudflared tunnel --url http://localhost:3000
```

## Worker CLI and evaluation

Place a recording you are permitted to process in `samples/`. The command-line
worker can inspect audio, produce ranked clips, and compare its output with
hand-marked answer-key CSV files:

```powershell
python worker/inspect_audio.py "samples/your-recording.mp4"
python worker/pipeline.py "samples/your-recording.mp4" --shape vertical --length 30 --top 10
python worker/evaluate.py --metadata output/metadata.json --key data/answer_key
```

`pipeline.py` supports `vertical`, `square`, and `horizontal` output, 15-, 30-,
or 60-second clips, and optional captions and facecam settings. The default
transcription model runs on CPU and is downloaded the first time it is needed.
`evaluate.py` compares generated clip windows with the CSV answer key; add only
verified, hand-marked moments to that key. The worker tests can be run from the
repository root with:

```powershell
.\.venv\Scripts\python.exe -m unittest worker.test_audio_detect worker.test_worker worker.test_evaluate
```

Uploaded recordings and generated clips are stored locally under `uploads/`;
CLI output defaults to `output/`. These runtime data directories and source
recordings are excluded from Git.

## Optional Docker deployment

Docker is an optional deployment path; local Maven and npm startup above remain
independent. Build and start both application containers with:

```powershell
docker compose up --build
```

Set `CLIPACLIP_ACCESS_CODE` before starting a deployment and optionally set
`CLIPACLIP_JOB_RETENTION_HOURS` to customize access and automatic job-folder
retention. The API health endpoint is `http://localhost:8080/api/health`.
Expired job folders are removed every hour; the default retention is 24 hours.

Uploads require confirmation that you own or may process the footage. Review
the [Terms of Use](web/app/terms/page.tsx) and [Privacy Policy](web/app/privacy/page.tsx)
and provide deployment-specific terms before operating the service for others.
