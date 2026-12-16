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
session token. Send that token as `X-Access-Token` for all `/api/jobs/**`
requests. Uploads and rendered clips are stored under the ignored `uploads/`
directory; job records are in-memory and do not survive an API restart.
