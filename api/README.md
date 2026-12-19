# clipAclip API

Spring Boot 3 REST API for access-code verification, video uploads, and
asynchronous execution of the Python worker.

## Requirements

- Java 17 or newer
- FFmpeg available on `PATH`
- The repository `.venv` with `worker/requirements.txt` installed

From the repository root in PowerShell, start the API with:

```powershell
Set-Location api
.\mvnw.cmd spring-boot:run
```

The API listens on `http://localhost:8080`. Set `CLIPACLIP_ACCESS_CODE` to
override the default invite code (`CLIP2026`).

`POST /api/auth/verify` accepts `{"code":"..."}` and returns a bearer-like
session token and an HttpOnly cookie for browser video playback. Send the token
as `X-Access-Token` for `/api/jobs/**` requests; `POST /api/auth/logout`
revokes it and clears the cookie. Authentication and job submissions are
rate-limited by client IP and, for jobs, by access token.

`POST /api/jobs` accepts small MP4/MKV uploads and retains the optional TTF/OTF
caption fonts up to 10 MB. Larger files use `POST /api/uploads/init`, resumable
8 MB `PUT /api/uploads/{uploadId}/chunks/{index}` requests,
`GET /api/uploads/{uploadId}/status`, and `POST /api/uploads/{uploadId}/complete`.
Upload chunks and job metadata are stored under the ignored `uploads/` directory.
The API enforces a 2 GB total video limit.
`POST /api/jobs/{jobId}/clips/{clipIndex}/rerender` adjusts a completed clip
without running highlight detection or transcription again. Clip responses are
inline MP4s and support HTTP byte ranges. `GET /api/health` reports FFmpeg and
worker availability.

Job responses include a stage (`UPLOADED`, `QUEUED`, `ANALYSING`, `RANKING`,
`RENDERING`, `REVIEW`, or `FAILED`) and an ISO-8601 `expiresAt`. Creators can
persist a Keep/Reject choice with
`POST /api/jobs/{jobId}/clips/{clipIndex}/review`, retry a failed job with
`POST /api/jobs/{jobId}/retry`, and stream reviewed clips as a ZIP from
`GET /api/jobs/{jobId}/export-zip`. Until any review choices are made, the ZIP
contains all clips; after that, it contains only clips marked Keep.

Uploads and rendered clips are stored under the ignored `uploads/` directory.
Job state is atomically saved to each job folder's `job.json`; non-expired jobs
are restored on API restart, and queued/interrupted jobs are queued again when
their source video is present. Keep/Reject choices and processing settings are
included in the saved state. Abandoned partial uploads are removed on the same
retention schedule as jobs.
Expired job folders, including source videos and generated clips, are cleaned
up hourly after 72 hours by default. Configure
`CLIPACLIP_JOB_RETENTION_HOURS` or `clipaclip.cleanup.retention-hours` to
change the retention period.

The local job executor runs one job at a time by default and queues submissions
in FIFO order. Limits are configurable with `CLIPACLIP_MAX_CONCURRENT_JOBS`,
`CLIPACLIP_JOB_QUEUE_CAPACITY`, `CLIPACLIP_MAX_JOBS_PER_TOKEN`,
`CLIPACLIP_MAX_ACTIVE_UPLOADS_PER_TOKEN`, `CLIPACLIP_AUTH_ATTEMPTS_PER_MINUTE`,
and `CLIPACLIP_MAX_UPLOAD_BYTES`; uploads remain local and require no database,
Redis, or Docker service. A successful `ffprobe` check adds a non-blocking job
warning when a video contains multiple audio tracks.
