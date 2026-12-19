# clipAclip web app

Next.js, TypeScript, and Tailwind CSS frontend for the clipAclip Creator Studio.

## Requirements

- Node.js 18.18 or newer
- npm
- The API running at `http://localhost:8080` on the same machine as the Next.js server

From the repository root in PowerShell, start the frontend with:

```powershell
Set-Location web
npm install
npm run dev
```

Open `http://localhost:3000`. Browser API requests use relative `/api` paths, which
Next.js rewrites to the local API at `http://localhost:8080`. To make the app public,
expose the Next.js server through a tunnel; the API remains on the same machine at
port 8080. For a Cloudflare Quick Tunnel, run this in another terminal:

```powershell
cloudflared tunnel --url http://localhost:3000
```

The studio includes caption, facecam, audio, and manual-timestamp settings;
completed clips can be trimmed and re-rendered from their Quick Edit drawer.
Uploads over 64 MB use resumable 8 MB chunks; if a connection drops, select the
same file again to resume the upload. Smaller files continue to use the direct
job upload endpoint.
Use `/terms` and `/privacy` for the local-release policies. The optional
Docker Compose setup configures the API rewrite with `API_BASE_URL` and does
not affect this local development workflow.
