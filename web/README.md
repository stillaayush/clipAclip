# clipAclip web app

Next.js, TypeScript, and Tailwind CSS frontend for the clipAclip Creator Studio.

## Requirements

- Node.js 18.18 or newer
- npm
- The API running at `http://localhost:8080`

From the repository root in PowerShell, start the frontend with:

```powershell
Set-Location web
npm install
npm run dev
```

Open `http://localhost:3000`. To use another API URL, set
`NEXT_PUBLIC_API_BASE_URL` before starting the development server.
