export default function PrivacyPage() {
  return (
    <main className="mx-auto min-h-screen max-w-3xl px-5 py-12 text-slate-300">
      <a className="text-sm text-[#b8ff84] hover:underline" href="/">← Back to clipAclip</a>
      <h1 className="mt-8 text-3xl font-semibold text-white">Privacy Policy</h1>
      <p className="mt-2 text-sm text-slate-500">Last updated December 16, 2026</p>
      <div className="mt-8 space-y-6 text-sm leading-7">
        <section>
          <h2 className="text-lg font-semibold text-white">What is processed</h2>
          <p className="mt-2">When you use the local Creator Studio, the selected video, optional font, clip settings, and generated clips are stored under the local <code className="text-slate-200">uploads/</code> directory. The access token is held by the browser and API for the local session.</p>
        </section>
        <section>
          <h2 className="text-lg font-semibold text-white">Where it is processed</h2>
          <p className="mt-2">The application is designed to process files on the machine running the API and worker. Speech recognition may download its model when first used. Do not expose the application to a network unless you have configured and secured that environment for your use.</p>
        </section>
        <section>
          <h2 className="text-lg font-semibold text-white">Retention and deletion</h2>
          <p className="mt-2">By default, completed and failed job folders are automatically removed after 24 hours. An administrator can configure the retention period. You can also remove stored job folders directly from the local uploads directory when the application is stopped.</p>
        </section>
        <section>
          <h2 className="text-lg font-semibold text-white">Questions</h2>
          <p className="mt-2">This policy describes the local development release. Operators deploying the application elsewhere are responsible for providing an accurate policy for their deployment, storage, and access practices.</p>
        </section>
      </div>
    </main>
  );
}
