export default function TermsPage() {
  return (
    <main className="mx-auto min-h-screen max-w-3xl px-5 py-12 text-slate-300">
      <a className="text-sm text-[#b8ff84] hover:underline" href="/">← Back to clipAclip</a>
      <h1 className="mt-8 text-3xl font-semibold text-white">Terms of Use</h1>
      <p className="mt-2 text-sm text-slate-500">Last updated December 16, 2026</p>
      <div className="mt-8 space-y-6 text-sm leading-7">
        <section>
          <h2 className="text-lg font-semibold text-white">Your content and permissions</h2>
          <p className="mt-2">Only upload footage that you own or are authorized to process. You are responsible for ensuring that your use of the footage and resulting clips complies with applicable law and any rights or agreements that apply to it.</p>
        </section>
        <section>
          <h2 className="text-lg font-semibold text-white">Local processing</h2>
          <p className="mt-2">This development release processes recordings on the machine running the clipAclip API and worker. You are responsible for securing that machine, its access code, and any exported clips.</p>
        </section>
        <section>
          <h2 className="text-lg font-semibold text-white">No guarantees</h2>
          <p className="mt-2">Clip detection, transcription, captions, and rendering are automated and may be inaccurate or incomplete. Review every result before sharing it. clipAclip is provided as-is, without a guarantee that a particular result will be produced or preserved.</p>
        </section>
        <section>
          <h2 className="text-lg font-semibold text-white">Acceptable use</h2>
          <p className="mt-2">Do not use the application to upload content you are not permitted to process, interfere with other users or systems, or attempt to bypass its access controls.</p>
        </section>
      </div>
    </main>
  );
}
