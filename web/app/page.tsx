"use client";

import { useCallback, useEffect, useRef, useState } from "react";
import type { ChangeEvent, DragEvent, FormEvent, PointerEvent as ReactPointerEvent } from "react";

type Clip = {
  file: string;
  start_seconds: number;
  end_seconds: number;
  score: number;
  audio_score?: number;
  speech_score?: number;
  transcript: string;
  kept?: boolean | null;
  reviewNote?: string;
};

type Job = {
  jobId: string;
  status: "QUEUED" | "PROCESSING" | "DONE" | "FAILED";
  stage: "UPLOADED" | "QUEUED" | "ANALYSING" | "RANKING" | "RENDERING" | "REVIEW" | "FAILED";
  error?: string | null;
  clips: Clip[];
  expiresAt: string;
  audioWarning?: string | null;
};

type UploadStatus = {
  uploadId: string;
  size: number;
  chunkSize: number;
  chunkCount: number;
  receivedChunks: number[];
  completedJob?: Job | null;
};

type Shape = "vertical" | "square" | "horizontal";
type AudioPreset = "Off" | "Voice Boost" | "Balanced Broadcast" | "Bass Punch";
type SourceTab = "upload" | "link";
type FacecamRect = { x: number; y: number; w: number; h: number };
type PreviewFrame = { left: number; top: number; width: number; height: number };
type FacecamInteraction = {
  mode: "draw" | "move" | "nw" | "ne" | "sw" | "se";
  startX: number;
  startY: number;
  initial: FacecamRect;
};

const INITIAL_FACECAM_RECT: FacecamRect = { x: 0.67, y: 0.04, w: 0.29, h: 0.29 };
const FACECAM_PRESETS: { label: string; value: string; x: number; y: number }[] = [
  { label: "Top-Left", value: "top-left", x: 0.04, y: 0.04 },
  { label: "Top-Right", value: "top-right", x: 0.67, y: 0.04 },
  { label: "Bottom-Left", value: "bottom-left", x: 0.04, y: 0.67 },
  { label: "Bottom-Right", value: "bottom-right", x: 0.67, y: 0.67 },
];
const FACECAM_HANDLE_CLASSES = {
  nw: "-top-1.5 -left-1.5 cursor-nw-resize",
  ne: "-top-1.5 -right-1.5 cursor-ne-resize",
  sw: "-bottom-1.5 -left-1.5 cursor-sw-resize",
  se: "-bottom-1.5 -right-1.5 cursor-se-resize",
};

function FacecamBoxSettings({
  file,
  enabled,
  onEnabledChange,
  rect,
  onRectChange,
  autoFacecam,
  onAutoFacecamChange,
  shape,
}: {
  file: File | null;
  enabled: boolean;
  onEnabledChange: (enabled: boolean) => void;
  rect: FacecamRect;
  onRectChange: (rect: FacecamRect) => void;
  autoFacecam: boolean;
  onAutoFacecamChange: (enabled: boolean) => void;
  shape: Shape;
}) {
  const [videoUrl, setVideoUrl] = useState<string | null>(null);
  const [previewFrame, setPreviewFrame] = useState<PreviewFrame | null>(null);
  const [preset, setPreset] = useState("top-right");
  const containerRef = useRef<HTMLDivElement>(null);
  const videoRef = useRef<HTMLVideoElement>(null);
  const frameOverlayRef = useRef<HTMLDivElement>(null);
  const interactionRef = useRef<FacecamInteraction | null>(null);

  const measureFrame = useCallback(() => {
    const container = containerRef.current;
    const video = videoRef.current;
    if (!container || !video?.videoWidth || !video.videoHeight) return;
    const bounds = container.getBoundingClientRect();
    const scale = Math.min(bounds.width / video.videoWidth, bounds.height / video.videoHeight);
    const width = video.videoWidth * scale;
    const height = video.videoHeight * scale;
    setPreviewFrame({
      left: ((bounds.width - width) / 2 / bounds.width) * 100,
      top: ((bounds.height - height) / 2 / bounds.height) * 100,
      width: (width / bounds.width) * 100,
      height: (height / bounds.height) * 100,
    });
  }, []);

  useEffect(() => {
    if (!file) {
      setVideoUrl(null);
      setPreviewFrame(null);
      return;
    }
    const url = URL.createObjectURL(file);
    setVideoUrl(url);
    return () => URL.revokeObjectURL(url);
  }, [file]);

  useEffect(() => {
    const container = containerRef.current;
    if (!container || !videoUrl) return;
    const observer = new ResizeObserver(measureFrame);
    observer.observe(container);
    measureFrame();
    return () => observer.disconnect();
  }, [measureFrame, videoUrl]);

  const pointerPosition = (event: ReactPointerEvent<HTMLElement>) => {
    const bounds = frameOverlayRef.current?.getBoundingClientRect();
    if (!bounds) return { x: 0, y: 0 };
    return {
      x: Math.min(1, Math.max(0, (event.clientX - bounds.left) / bounds.width)),
      y: Math.min(1, Math.max(0, (event.clientY - bounds.top) / bounds.height)),
    };
  };

  const beginInteraction = (
    event: ReactPointerEvent<HTMLElement>,
    mode: FacecamInteraction["mode"],
  ) => {
    event.preventDefault();
    event.stopPropagation();
    const position = pointerPosition(event);
    interactionRef.current = {
      mode,
      startX: position.x,
      startY: position.y,
      initial: rect,
    };
    event.currentTarget.setPointerCapture(event.pointerId);
  };

  const updateInteraction = (event: ReactPointerEvent<HTMLDivElement>) => {
    const interaction = interactionRef.current;
    if (!interaction) return;
    const position = pointerPosition(event);
    const dx = position.x - interaction.startX;
    const dy = position.y - interaction.startY;
    const initial = interaction.initial;
    let next: FacecamRect;

    if (interaction.mode === "draw") {
      const startX = Math.min(interaction.startX, position.x);
      const startY = Math.min(interaction.startY, position.y);
      next = {
        x: Math.min(startX, 0.97),
        y: Math.min(startY, 0.97),
        w: Math.max(0.03, Math.abs(dx)),
        h: Math.max(0.03, Math.abs(dy)),
      };
      next.w = Math.min(next.w, 1 - next.x);
      next.h = Math.min(next.h, 1 - next.y);
    } else if (interaction.mode === "move") {
      next = {
        ...initial,
        x: Math.min(1 - initial.w, Math.max(0, initial.x + dx)),
        y: Math.min(1 - initial.h, Math.max(0, initial.y + dy)),
      };
    } else {
      const left = interaction.mode === "nw" || interaction.mode === "sw";
      const top = interaction.mode === "nw" || interaction.mode === "ne";
      const x1 = left ? Math.min(initial.x + initial.w - 0.03, Math.max(0, initial.x + dx)) : initial.x;
      const x2 = left ? initial.x + initial.w : Math.max(initial.x + 0.03, Math.min(1, initial.x + initial.w + dx));
      const y1 = top ? Math.min(initial.y + initial.h - 0.03, Math.max(0, initial.y + dy)) : initial.y;
      const y2 = top ? initial.y + initial.h : Math.max(initial.y + 0.03, Math.min(1, initial.y + initial.h + dy));
      next = { x: x1, y: y1, w: x2 - x1, h: y2 - y1 };
    }
    setPreset("custom");
    onRectChange(next);
  };

  const selectPreset = (selected: typeof FACECAM_PRESETS[number]) => {
    setPreset(selected.value);
    onRectChange({
      ...rect,
      x: selected.x,
      y: selected.y,
      w: Math.min(rect.w, 1 - selected.x),
      h: Math.min(rect.h, 1 - selected.y),
    });
  };

  return (
    <section className="rounded-2xl border border-line bg-[#0e1118] p-4">
      <div className="flex items-start justify-between gap-3">
        <div>
          <h3 className="text-sm font-semibold text-slate-200">Facecam box</h3>
          <p className="mt-1 text-xs leading-5 text-slate-500">Place a clean facecam panel above vertical gameplay.</p>
        </div>
      </div>
      <label className="mt-4 flex cursor-pointer items-center justify-between gap-3 rounded-xl border border-line bg-[#11141c] p-3 text-xs text-slate-200">
        <span>Put facecam on top (9:16 split layout)</span>
        <input
          checked={enabled}
          className="h-4 w-4 accent-[#9af25c]"
          disabled={shape !== "vertical"}
          onChange={(event) => onEnabledChange(event.target.checked)}
          type="checkbox"
        />
      </label>
      <label className="mt-2 flex cursor-pointer items-center justify-between gap-3 rounded-xl border border-line bg-[#11141c] p-3 text-xs text-slate-200">
        <span>Auto-detect facecam location</span>
        <input
          checked={autoFacecam}
          className="h-4 w-4 accent-[#9af25c]"
          disabled={shape !== "vertical"}
          onChange={(event) => onAutoFacecamChange(event.target.checked)}
          type="checkbox"
        />
      </label>
      {shape !== "vertical" && <p className="mt-2 text-xs text-slate-500">Choose vertical output to use the facecam layout.</p>}
      {enabled && shape === "vertical" && (
        <div className="mt-4 space-y-3">
          {autoFacecam ? (
            <p className="text-xs leading-5 text-slate-500">We sample a few frames for a face near the video corners. If none is found, the standard vertical crop is used. Turn off auto-detection to choose a preset or draw a manual box.</p>
          ) : (
            <>
          <div className="grid grid-cols-2 gap-2">
            {FACECAM_PRESETS.map((item) => (
              <button
                className={`rounded-lg border px-2 py-2 text-xs transition ${preset === item.value ? "border-[#9af25c]/60 bg-[#9af25c]/10 text-[#b8ff84]" : "border-line text-slate-400 hover:border-slate-600"}`}
                key={item.value}
                onClick={() => selectPreset(item)}
                type="button"
              >
                {item.label}
              </button>
            ))}
          </div>
          {file ? (
            <div
              className="relative aspect-video touch-none overflow-hidden rounded-xl border border-line bg-black"
              ref={containerRef}
            >
              {videoUrl && (
                <video
                  className="h-full w-full object-contain"
                  muted
                  onLoadedMetadata={measureFrame}
                  ref={videoRef}
                  src={videoUrl}
                />
              )}
              {previewFrame && (
                <div
                  className="absolute touch-none"
                  ref={frameOverlayRef}
                  onPointerDown={(event) => {
                    if (event.target === event.currentTarget) beginInteraction(event, "draw");
                  }}
                  onPointerMove={updateInteraction}
                  onPointerUp={() => { interactionRef.current = null; }}
                  style={{
                    left: `${previewFrame.left}%`,
                    top: `${previewFrame.top}%`,
                    width: `${previewFrame.width}%`,
                    height: `${previewFrame.height}%`,
                  }}
                >
                  <div
                    className="absolute cursor-move border-2 border-[#9af25c] bg-[#9af25c]/25"
                    onPointerDown={(event) => beginInteraction(event, "move")}
                    style={{
                      left: `${rect.x * 100}%`,
                      top: `${rect.y * 100}%`,
                      width: `${rect.w * 100}%`,
                      height: `${rect.h * 100}%`,
                    }}
                  >
                    {(["nw", "ne", "sw", "se"] as const).map((corner) => (
                      <span
                        className={`absolute h-3 w-3 rounded-full border border-[#11180d] bg-[#b8ff84] ${FACECAM_HANDLE_CLASSES[corner]}`}
                        key={corner}
                        onPointerDown={(event) => beginInteraction(event, corner)}
                      />
                    ))}
                  </div>
                </div>
              )}
              {!videoUrl && <p className="absolute inset-0 grid place-items-center text-xs text-slate-500">Loading local preview…</p>}
            </div>
          ) : (
            <div className="grid aspect-video place-items-center rounded-xl border border-dashed border-slate-700 bg-[#0b0d12] px-4 text-center text-xs text-slate-500">
              Select a local video to draw the facecam region.
            </div>
          )}
          <p className="text-[11px] leading-5 text-slate-500">
            Drag on the preview to draw a box, move it by dragging, or resize it with a corner handle.
          </p>
            </>
          )}
        </div>
      )}
    </section>
  );
}

async function responseError(response: Response): Promise<string> {
  try {
    const body = await response.json();
    return typeof body.error === "string" ? body.error : `Request failed (${response.status}).`;
  } catch {
    return `Request failed (${response.status}).`;
  }
}

async function authenticatedFetch(
  input: RequestInfo | URL,
  init: RequestInit,
  onUnauthorized: () => void,
): Promise<Response> {
  const response = await fetch(input, init);
  if (response.status === 401) onUnauthorized();
  return response;
}

async function retryableFetch(
  input: RequestInfo | URL,
  init: RequestInit,
  onUnauthorized: () => void,
): Promise<Response> {
  for (let attempt = 0; attempt < 4; attempt++) {
    try {
      const response = await authenticatedFetch(input, init, onUnauthorized);
      if (response.status === 401 || response.ok
        || ![408, 429, 500, 502, 503, 504].includes(response.status)
        || attempt === 3) {
        return response;
      }
    } catch (error) {
      if (attempt === 3) throw error;
    }
    await new Promise((resolve) => window.setTimeout(resolve, 500 * (2 ** attempt)));
  }
  throw new Error("Upload retry limit was reached.");
}

function formatTime(seconds: number): string {
  const wholeSeconds = Math.max(0, Math.floor(seconds));
  const minutes = Math.floor(wholeSeconds / 60);
  const remainder = wholeSeconds % 60;
  return `${minutes}:${remainder.toString().padStart(2, "0")}`;
}

function clipReason(clip: Clip): string {
  const audioCue = (clip.audio_score ?? 0) >= 0.3;
  const reactionWords = /\b(ace|clutch|no way|let'?s go|oh my|insane|what a|nice|wow|bhai|kya)\b/i
    .test(clip.transcript);
  const speechCue = (clip.speech_score ?? 0) >= 0.3 || reactionWords;
  if (audioCue && speechCue) return "Loud spike + Reaction words";
  if (audioCue) return "Loud spike";
  if (speechCue) return "Reaction words";
  return "Strong overall moment";
}

function formatRetention(expiresAt: string, now: number): string {
  const remaining = Math.max(0, new Date(expiresAt).getTime() - now);
  const totalHours = Math.floor(remaining / 3_600_000);
  const days = Math.floor(totalHours / 24);
  const hours = totalHours % 24;
  return `Files auto-delete in ${days}d ${hours}h`;
}

const REVIEW_STAGES = [
  ["UPLOADED", "Uploaded"],
  ["QUEUED", "Queued"],
  ["ANALYSING", "Analysing"],
  ["RANKING", "Ranking"],
  ["RENDERING", "Rendering"],
  ["REVIEW", "Review"],
] as const;

function ClipCard({ clip, jobId, index, token, onClipUpdated, onSessionExpired }: {
  clip: Clip;
  jobId: string;
  index: number;
  token: string;
  onClipUpdated: (clip: Clip) => void;
  onSessionExpired: () => void;
}) {
  const [loadError, setLoadError] = useState("");
  const [editing, setEditing] = useState(false);
  const [start, setStart] = useState(String(clip.start_seconds));
  const [end, setEnd] = useState(String(clip.end_seconds));
  const [transcript, setTranscript] = useState(clip.transcript);
  const [saving, setSaving] = useState(false);
  const [editError, setEditError] = useState("");
  const [reviewNote, setReviewNote] = useState(clip.reviewNote ?? "");
  const [reviewSaving, setReviewSaving] = useState(false);
  const [reviewError, setReviewError] = useState("");
  const [downloadError, setDownloadError] = useState("");
  const filename = clip.file.split(/[\\/]/).pop() || `clip-${index + 1}.mp4`;
  const mediaEndpoint = `/api/jobs/${encodeURIComponent(jobId)}/clips/${encodeURIComponent(filename)}`;

  useEffect(() => setReviewNote(clip.reviewNote ?? ""), [clip.reviewNote]);

  const updateReview = async (kept: boolean) => {
    setReviewSaving(true);
    setReviewError("");
    try {
      const response = await authenticatedFetch(
        `/api/jobs/${encodeURIComponent(jobId)}/clips/${index}/review`,
        {
          method: "POST",
          headers: { "Content-Type": "application/json", "X-Access-Token": token },
          body: JSON.stringify({ kept, note: kept ? "" : reviewNote }),
        },
        onSessionExpired,
      );
      if (response.status === 401) return;
      if (!response.ok) throw new Error(await responseError(response));
      onClipUpdated(await response.json() as Clip);
    } catch (error) {
      setReviewError(error instanceof Error ? error.message : "Could not save this review.");
    } finally {
      setReviewSaving(false);
    }
  };

  const downloadClip = async () => {
    setDownloadError("");
    try {
      const response = await authenticatedFetch(
        mediaEndpoint,
        { headers: { "X-Access-Token": token } },
        onSessionExpired,
      );
      if (response.status === 401) return;
      if (!response.ok) throw new Error(await responseError(response));
      const url = URL.createObjectURL(await response.blob());
      const link = document.createElement("a");
      link.href = url;
      link.download = filename;
      link.click();
      window.setTimeout(() => URL.revokeObjectURL(url), 1000);
    } catch (error) {
      setDownloadError(error instanceof Error ? error.message : "Could not download this clip.");
    }
  };

  const rerender = async (event: FormEvent<HTMLFormElement>) => {
    event.preventDefault();
    setSaving(true);
    setEditError("");
    try {
      const response = await authenticatedFetch(
        `/api/jobs/${encodeURIComponent(jobId)}/clips/${index}/rerender`,
        {
          method: "POST",
          headers: { "Content-Type": "application/json", "X-Access-Token": token },
          body: JSON.stringify({
            startSeconds: Number(start),
            endSeconds: Number(end),
            transcript,
          }),
        },
        onSessionExpired,
      );
      if (response.status === 401) return;
      if (!response.ok) throw new Error(await responseError(response));
      const updated = await response.json() as Clip;
      onClipUpdated(updated);
      setEditing(false);
    } catch (error) {
      setEditError(error instanceof Error ? error.message : "Could not re-render this clip.");
    } finally {
      setSaving(false);
    }
  };

  return (
    <article className="overflow-hidden rounded-2xl border border-line bg-[#11141c]">
      <div className="relative aspect-video bg-black">
        <video
          className="h-full w-full object-contain"
          controls
          onError={() => {
            void authenticatedFetch(
              `/api/jobs/${encodeURIComponent(jobId)}`,
              { headers: { "X-Access-Token": token } },
              onSessionExpired,
            ).then(() => setLoadError("Could not load clip preview."))
              .catch(() => setLoadError("Could not load clip preview."));
          }}
          preload="metadata"
          src={mediaEndpoint}
        >
          Your browser does not support video playback.
        </video>
        {loadError && (
          <div className="absolute inset-0 grid place-items-center bg-black/80 px-4 text-center text-sm text-rose-300" role="alert">
            {loadError}
          </div>
        )}
      </div>
      <div className="space-y-4 p-4">
        <div className="flex items-start justify-between gap-3">
          <div>
            <p className="text-sm font-semibold text-white">Clip {String(index + 1).padStart(2, "0")}</p>
            <p className="mt-1 text-xs text-slate-400">
              {formatTime(clip.start_seconds)} – {formatTime(clip.end_seconds)}
            </p>
          </div>
          <span className="rounded-full border border-[#9af25c]/25 bg-[#9af25c]/10 px-2.5 py-1 text-xs font-semibold text-[#b8ff84]">
            {Math.round(clip.score * 100)} score
          </span>
        </div>
        <div className="flex flex-wrap items-center gap-2">
          <span className="rounded-full border border-[#9af25c]/25 bg-[#9af25c]/10 px-2.5 py-1 text-[11px] font-semibold text-[#b8ff84]">
            Rank #{index + 1}
          </span>
          <span className="rounded-full border border-line bg-[#0b0d12] px-2.5 py-1 text-[11px] text-slate-300">
            {clipReason(clip)}
          </span>
        </div>
        <p className="min-h-10 text-sm leading-5 text-slate-300">
          {clip.transcript || <span className="text-slate-500">No transcript detected</span>}
        </p>
        <div className="grid grid-cols-2 gap-2">
          <button
            className={`rounded-xl border px-3 py-2 text-sm font-semibold transition disabled:opacity-50 ${clip.kept === true ? "border-[#9af25c]/50 bg-[#9af25c]/10 text-[#b8ff84]" : "border-line text-slate-300 hover:border-slate-500"}`}
            disabled={reviewSaving}
            onClick={() => void updateReview(true)}
            type="button"
          >
            Keep
          </button>
          <button
            className={`rounded-xl border px-3 py-2 text-sm font-semibold transition disabled:opacity-50 ${clip.kept === false ? "border-rose-500/40 bg-rose-500/10 text-rose-200" : "border-line text-slate-300 hover:border-slate-500"}`}
            disabled={reviewSaving}
            onClick={() => void updateReview(false)}
            type="button"
          >
            Reject
          </button>
        </div>
        <label className="block text-[11px] text-slate-500">
          Optional rejection note
          <input
            className="mt-1 w-full rounded-lg border border-line bg-[#0b0d12] px-3 py-2 text-xs text-slate-200 placeholder:text-slate-600"
            maxLength={80}
            onChange={(event) => setReviewNote(event.target.value)}
            placeholder="Boring, Bad cut, Wrong moment…"
            value={reviewNote}
          />
        </label>
        {reviewError && <p className="text-xs text-rose-300" role="alert">{reviewError}</p>}
        <button
          className="block w-full rounded-xl bg-[#9af25c] px-4 py-2.5 text-center text-sm font-bold text-[#11180d] transition hover:bg-[#b2ff7e]"
          onClick={() => void downloadClip()}
          type="button"
        >
          Download MP4
        </button>
        {downloadError && <p className="text-xs text-rose-300" role="alert">{downloadError}</p>}
        <button
          className="w-full rounded-xl border border-line px-4 py-2.5 text-sm font-semibold text-slate-200 transition hover:border-slate-500 hover:text-white"
          onClick={() => {
            setStart(String(clip.start_seconds));
            setEnd(String(clip.end_seconds));
            setTranscript(clip.transcript);
            setEditError("");
            setEditing(!editing);
          }}
          type="button"
        >
          {editing ? "Close Quick Edit" : "Quick Edit"}
        </button>
        {editing && (
          <form className="space-y-3 rounded-xl border border-line bg-[#0b0d12] p-3" onSubmit={rerender}>
            <p className="text-xs font-semibold text-slate-200">Trim bounds (seconds)</p>
            <div className="grid grid-cols-2 gap-2">
              <label className="text-[11px] text-slate-400">
                Start
                <input
                  className="mt-1 w-full rounded-lg border border-line bg-[#11141c] px-2 py-2 text-xs text-white"
                  min="0"
                  onChange={(event) => setStart(event.target.value)}
                  required
                  step="0.1"
                  type="number"
                  value={start}
                />
              </label>
              <label className="text-[11px] text-slate-400">
                End
                <input
                  className="mt-1 w-full rounded-lg border border-line bg-[#11141c] px-2 py-2 text-xs text-white"
                  min="0.1"
                  onChange={(event) => setEnd(event.target.value)}
                  required
                  step="0.1"
                  type="number"
                  value={end}
                />
              </label>
            </div>
            <label className="block text-[11px] text-slate-400">
              Caption text
              <textarea
                className="mt-1 min-h-20 w-full resize-y rounded-lg border border-line bg-[#11141c] px-2 py-2 text-xs text-white"
                maxLength={5000}
                onChange={(event) => setTranscript(event.target.value)}
                value={transcript}
              />
            </label>
            {editError && <p className="text-xs text-rose-300" role="alert">{editError}</p>}
            <button
              className="w-full rounded-lg bg-[#9af25c] px-3 py-2 text-xs font-bold text-[#11180d] disabled:cursor-wait disabled:opacity-60"
              disabled={saving}
              type="submit"
            >
              {saving ? "Re-rendering…" : "Re-render clip"}
            </button>
          </form>
        )}
      </div>
    </article>
  );
}

export default function Home() {
  const [ready, setReady] = useState(false);
  const [token, setToken] = useState("");
  const [accessCode, setAccessCode] = useState("");
  const [authError, setAuthError] = useState("");
  const [authLoading, setAuthLoading] = useState(false);
  const [logoutError, setLogoutError] = useState("");
  const [sourceTab, setSourceTab] = useState<SourceTab>("upload");
  const [file, setFile] = useState<File | null>(null);
  const [shape, setShape] = useState<Shape>("vertical");
  const [facecamEnabled, setFacecamEnabled] = useState(false);
  const [autoFacecam, setAutoFacecam] = useState(false);
  const [facecamRect, setFacecamRect] = useState<FacecamRect>(INITIAL_FACECAM_RECT);
  const [captionsEnabled, setCaptionsEnabled] = useState(false);
  const [captionSize, setCaptionSize] = useState(52);
  const [captionColor, setCaptionColor] = useState("#FFFFFF");
  const [captionHighlightColor, setCaptionHighlightColor] = useState("#9AF25C");
  const [captionFont, setCaptionFont] = useState<File | null>(null);
  const [audioPreset, setAudioPreset] = useState<AudioPreset>("Off");
  const [normalizeAudio, setNormalizeAudio] = useState(false);
  const [manualMode, setManualMode] = useState(false);
  const [manualTimes, setManualTimes] = useState("");
  const [ownsFootage, setOwnsFootage] = useState(false);
  const [length, setLength] = useState(30);
  const [top, setTop] = useState(5);
  const [dragging, setDragging] = useState(false);
  const [uploading, setUploading] = useState(false);
  const [uploadProgress, setUploadProgress] = useState(0);
  const [uploadError, setUploadError] = useState("");
  const [jobId, setJobId] = useState("");
  const [job, setJob] = useState<Job | null>(null);
  const [pollError, setPollError] = useState("");
  const [pollRevision, setPollRevision] = useState(0);
  const [showKeptOnly, setShowKeptOnly] = useState(false);
  const [retrying, setRetrying] = useState(false);
  const [jobActionError, setJobActionError] = useState("");
  const [zipDownloading, setZipDownloading] = useState(false);
  const [zipError, setZipError] = useState("");
  const [now, setNow] = useState(0);
  const fileInput = useRef<HTMLInputElement>(null);
  const fontInput = useRef<HTMLInputElement>(null);

  const handleSessionExpired = useCallback(() => {
    window.localStorage.removeItem("clipaclip-token");
    setToken("");
    setJob(null);
    setJobId("");
    setAuthError("Session expired — please unlock studio again.");
    setUploadError("");
    setPollError("");
    setLogoutError("");
  }, []);

  useEffect(() => {
    setToken(window.localStorage.getItem("clipaclip-token") ?? "");
    setJobId(window.localStorage.getItem("clipaclip-job-id") ?? "");
    setNow(Date.now());
    setReady(true);
  }, []);

  useEffect(() => {
    const timer = window.setInterval(() => setNow(Date.now()), 60_000);
    return () => window.clearInterval(timer);
  }, []);

  useEffect(() => {
    if (!token || !jobId) return;
    let cancelled = false;
    let timeout: number | undefined;

    const poll = async () => {
      try {
        const response = await authenticatedFetch(
          `/api/jobs/${encodeURIComponent(jobId)}`,
          { headers: { "X-Access-Token": token } },
          handleSessionExpired,
        );
        if (response.status === 401) return;
        if (!response.ok) {
          throw new Error(await responseError(response));
        }
        const result = await response.json() as Job;
        if (cancelled) return;
        setJob(result);
        setPollError("");
        if (result.status !== "DONE" && result.status !== "FAILED") {
          timeout = window.setTimeout(poll, 1800);
        }
      } catch (error) {
        if (cancelled) return;
        setPollError(error instanceof Error ? error.message : "Could not check job status.");
        timeout = window.setTimeout(poll, 3000);
      }
    };

    void poll();
    return () => {
      cancelled = true;
      if (timeout) window.clearTimeout(timeout);
    };
  }, [handleSessionExpired, jobId, pollRevision, token]);

  const chooseFile = useCallback((candidate: File | undefined) => {
    if (!candidate) return;
    if (!/\.(mp4|mkv)$/i.test(candidate.name)) {
      setUploadError("Choose a video file with an .mp4 or .mkv extension.");
      setFile(null);
      return;
    }
    if (candidate.size > 2 * 1024 * 1024 * 1024) {
      setUploadError("Video uploads must be 2 GB or smaller.");
      setFile(null);
      return;
    }
    setUploadError("");
    setFile(candidate);
  }, []);

  const chooseFont = (candidate: File | undefined) => {
    if (!candidate) return;
    if (!/\.(ttf|otf)$/i.test(candidate.name)) {
      setUploadError("Custom fonts must use a .ttf or .otf extension.");
      setCaptionFont(null);
      return;
    }
    if (candidate.size > 10 * 1024 * 1024) {
      setUploadError("Custom font files must be 10 MB or smaller.");
      setCaptionFont(null);
      return;
    }
    setUploadError("");
    setCaptionFont(candidate);
  };

  const handleFileChange = (event: ChangeEvent<HTMLInputElement>) => {
    chooseFile(event.target.files?.[0]);
  };

  const handleDrop = (event: DragEvent<HTMLDivElement>) => {
    event.preventDefault();
    setDragging(false);
    chooseFile(event.dataTransfer.files[0]);
  };

  const unlock = async (event: FormEvent<HTMLFormElement>) => {
    event.preventDefault();
    setAuthError("");
    setAuthLoading(true);
    try {
      const response = await fetch("/api/auth/verify", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ code: accessCode }),
      });
      if (!response.ok) {
        throw new Error(await responseError(response));
      }
      const result = await response.json() as { valid: boolean; token: string };
      if (!result.valid || !result.token) {
        throw new Error("The access code could not be verified.");
      }
      window.localStorage.setItem("clipaclip-token", result.token);
      setToken(result.token);
      setJobId(window.localStorage.getItem("clipaclip-job-id") ?? "");
      setAccessCode("");
    } catch (error) {
      setAuthError(error instanceof Error ? error.message : "Could not connect to clipAclip.");
    } finally {
      setAuthLoading(false);
    }
  };

  const logout = async () => {
    setLogoutError("");
    try {
      const response = await authenticatedFetch(
        "/api/auth/logout",
        {
          method: "POST",
          headers: { "X-Access-Token": token },
        },
        handleSessionExpired,
      );
      if (response.status === 401) return;
      if (!response.ok) {
        throw new Error(await responseError(response));
      }
    } catch (error) {
      setLogoutError(error instanceof Error ? error.message : "Could not lock the studio.");
      return;
    }
    window.localStorage.removeItem("clipaclip-token");
    window.localStorage.removeItem("clipaclip-job-id");
    setToken("");
    setJob(null);
    setJobId("");
  };

  const retryJob = async () => {
    if (!jobId) return;
    setRetrying(true);
    setJobActionError("");
    try {
      const response = await authenticatedFetch(
        `/api/jobs/${encodeURIComponent(jobId)}/retry`,
        { method: "POST", headers: { "X-Access-Token": token } },
        handleSessionExpired,
      );
      if (response.status === 401) return;
      if (!response.ok) throw new Error(await responseError(response));
      setJob(await response.json() as Job);
      setPollError("");
      setPollRevision((value) => value + 1);
    } catch (error) {
      setJobActionError(error instanceof Error ? error.message : "Could not retry this job.");
    } finally {
      setRetrying(false);
    }
  };

  const downloadZip = async () => {
    if (!job) return;
    setZipDownloading(true);
    setZipError("");
    try {
      const response = await authenticatedFetch(
        `/api/jobs/${encodeURIComponent(job.jobId)}/export-zip`,
        { headers: { "X-Access-Token": token } },
        handleSessionExpired,
      );
      if (response.status === 401) return;
      if (!response.ok) throw new Error(await responseError(response));
      const url = URL.createObjectURL(await response.blob());
      const link = document.createElement("a");
      link.href = url;
      link.download = `clipAclip-${job.jobId}-kept-clips.zip`;
      link.click();
      window.setTimeout(() => URL.revokeObjectURL(url), 1000);
    } catch (error) {
      setZipError(error instanceof Error ? error.message : "Could not download the clip archive.");
    } finally {
      setZipDownloading(false);
    }
  };

  const submitUpload = async (event: FormEvent<HTMLFormElement>) => {
    event.preventDefault();
    if (!file || !token) return;
    if (!ownsFootage) {
      setUploadError("Confirm that you own or have permission to process this footage.");
      return;
    }
    if (manualMode && !manualTimes.trim()) {
      setUploadError("Enter at least one manual start and duration before processing.");
      return;
    }
    setUploading(true);
    setUploadProgress(0);
    setUploadError("");
    setPollError("");
    setJob(null);
    setJobId("");
    window.localStorage.removeItem("clipaclip-job-id");

    const options = {
      shape,
      length,
      top,
      facecam: facecamEnabled && shape === "vertical" && !autoFacecam
        ? [facecamRect.x, facecamRect.y, facecamRect.w, facecamRect.h]
          .map((coordinate) => coordinate.toFixed(5))
          .join(",")
        : null,
      autoFacecam: facecamEnabled && shape === "vertical" && autoFacecam,
      captions: captionsEnabled,
      captionSize,
      captionColor,
      captionHighlightColor,
      audioPreset,
      normalizeAudio,
      manualTimes: manualMode ? manualTimes : null,
    };

    try {
      let result: Job;
      if (file.size > 64 * 1024 * 1024) {
        const resumeKey = "clipaclip-upload-resume";
        const previousResume = window.localStorage.getItem(resumeKey);
        let uploadId = "";
        let status: UploadStatus | null = null;
        if (previousResume) {
          try {
            const saved = JSON.parse(previousResume) as {
              fileName: string; size: number; lastModified: number; uploadId: string;
            };
            if (saved.fileName === file.name && saved.size === file.size
              && saved.lastModified === file.lastModified) {
              uploadId = saved.uploadId;
              const statusResponse = await authenticatedFetch(
                `/api/uploads/${encodeURIComponent(uploadId)}/status`,
                { headers: { "X-Access-Token": token } },
                handleSessionExpired,
              );
              if (statusResponse.status === 401) return;
              if (statusResponse.ok) {
                status = await statusResponse.json() as UploadStatus;
              } else if (statusResponse.status === 404) {
                uploadId = "";
              } else {
                throw new Error(await responseError(statusResponse));
              }
            }
          } catch {
            window.localStorage.removeItem(resumeKey);
          }
        }

        if (status?.completedJob) {
          result = status.completedJob;
        } else {
          if (!uploadId) {
            const initData = new FormData();
            initData.append("metadata", new Blob([JSON.stringify({
              fileName: file.name,
              size: file.size,
              options,
            })], { type: "application/json" }));
            if (captionFont) initData.append("captionFont", captionFont);
            const initResponse = await authenticatedFetch(
              "/api/uploads/init",
              { method: "POST", headers: { "X-Access-Token": token }, body: initData },
              handleSessionExpired,
            );
            if (initResponse.status === 401) return;
            if (!initResponse.ok) throw new Error(await responseError(initResponse));
            status = await initResponse.json() as UploadStatus;
            uploadId = status.uploadId;
            window.localStorage.setItem(resumeKey, JSON.stringify({
              fileName: file.name,
              size: file.size,
              lastModified: file.lastModified,
              uploadId,
            }));
          }

          if (!status) {
            const statusResponse = await authenticatedFetch(
              `/api/uploads/${encodeURIComponent(uploadId)}/status`,
              { headers: { "X-Access-Token": token } },
              handleSessionExpired,
            );
            if (statusResponse.status === 401) return;
            if (!statusResponse.ok) throw new Error(await responseError(statusResponse));
            status = await statusResponse.json() as UploadStatus;
          }
          if (status.completedJob) {
            result = status.completedJob;
          } else {
            const received = new Set(status.receivedChunks);
            let sentBytes = status.receivedChunks.reduce((total, index) => (
              total + Math.min(status!.chunkSize, file.size - index * status!.chunkSize)
            ), 0);
            setUploadProgress(Math.floor((sentBytes / file.size) * 100));
            for (let index = 0; index < status.chunkCount; index++) {
              if (received.has(index)) continue;
              const start = index * status.chunkSize;
              const end = Math.min(file.size, start + status.chunkSize);
              const response = await retryableFetch(
                `/api/uploads/${encodeURIComponent(uploadId)}/chunks/${index}`,
                {
                  method: "PUT",
                  headers: {
                    "X-Access-Token": token,
                    "Content-Type": "application/octet-stream",
                  },
                  body: file.slice(start, end),
                },
                handleSessionExpired,
              );
              if (response.status === 401) return;
              if (!response.ok) throw new Error(await responseError(response));
              sentBytes += end - start;
              setUploadProgress(Math.floor((sentBytes / file.size) * 100));
            }
            const completeResponse = await retryableFetch(
              `/api/uploads/${encodeURIComponent(uploadId)}/complete`,
              { method: "POST", headers: { "X-Access-Token": token } },
              handleSessionExpired,
            );
            if (completeResponse.status === 401) return;
            if (!completeResponse.ok) throw new Error(await responseError(completeResponse));
            result = await completeResponse.json() as Job;
          }
        }
        window.localStorage.removeItem(resumeKey);
      } else {
        const formData = new FormData();
        formData.append("file", file);
        formData.append("shape", shape);
        formData.append("length", String(length));
        formData.append("top", String(top));
        if (options.facecam) formData.append("facecam", options.facecam);
        if (options.autoFacecam) formData.append("autoFacecam", "true");
        formData.append("captions", String(captionsEnabled));
        formData.append("captionSize", String(captionSize));
        formData.append("captionColor", captionColor);
        formData.append("captionHighlightColor", captionHighlightColor);
        if (captionFont) formData.append("captionFont", captionFont);
        formData.append("audioPreset", audioPreset);
        formData.append("normalizeAudio", String(normalizeAudio));
        if (manualMode) formData.append("manualTimes", manualTimes);
        const response = await authenticatedFetch(
          "/api/jobs",
          { method: "POST", headers: { "X-Access-Token": token }, body: formData },
          handleSessionExpired,
        );
        if (response.status === 401) return;
        if (!response.ok) throw new Error(await responseError(response));
        result = await response.json() as Job;
        setUploadProgress(100);
      }
      setJob(result);
      setJobId(result.jobId);
      window.localStorage.setItem("clipaclip-job-id", result.jobId);
    } catch (error) {
      const message = error instanceof Error ? error.message : "Upload failed. Please try again.";
      setUploadError(file.size > 64 * 1024 * 1024
        ? `${message} The partial upload is saved; submit the same file again to resume.`
        : message);
    } finally {
      setUploading(false);
    }
  };

  if (!ready) {
    return <main className="min-h-screen bg-ink" aria-label="Loading clipAclip" />;
  }

  if (!token) {
    return (
      <main className="flex min-h-screen items-center justify-center px-5 py-10">
        <div className="grid w-full max-w-5xl overflow-hidden rounded-[2rem] border border-line bg-[#10131b] shadow-2xl shadow-black/40 md:grid-cols-[1.05fr_0.95fr]">
          <section className="flex flex-col justify-between p-8 sm:p-12">
            <a className="flex items-center gap-3 text-lg font-bold tracking-tight" href="#">
              <span className="grid h-10 w-10 place-items-center rounded-xl bg-[#9af25c] text-[#11180d]">C</span>
              clipAclip
            </a>
            <div className="py-12">
              <p className="mb-4 text-xs font-bold uppercase tracking-[0.22em] text-[#9af25c]">Creator access</p>
              <h1 className="max-w-md text-4xl font-semibold leading-tight tracking-tight text-white sm:text-5xl">
                Your best plays, <span className="text-slate-500">ready to share.</span>
              </h1>
              <p className="mt-5 max-w-sm text-sm leading-6 text-slate-400">
                Unlock your studio to find the standout moments hidden in your gameplay recordings.
              </p>
              <form className="mt-9 max-w-sm space-y-3" onSubmit={unlock}>
                <label className="block text-xs font-semibold text-slate-300" htmlFor="access-code">Access code</label>
                <input
                  autoComplete="one-time-code"
                  className="w-full rounded-xl border border-line bg-[#0a0c11] px-4 py-3 text-sm text-white placeholder:text-slate-600"
                  id="access-code"
                  onChange={(event) => setAccessCode(event.target.value)}
                  placeholder="Enter your invite code"
                  required
                  value={accessCode}
                />
                {authError && <p className="text-sm text-rose-300" role="alert">{authError}</p>}
                <button
                  className="w-full rounded-xl bg-[#9af25c] px-4 py-3 text-sm font-bold text-[#11180d] transition hover:bg-[#b2ff7e] disabled:cursor-wait disabled:opacity-70"
                  disabled={authLoading}
                  type="submit"
                >
                  {authLoading ? "Verifying…" : "Unlock studio"}
                </button>
              </form>
            </div>
            <div className="flex items-center justify-between gap-3 text-xs text-slate-600">
              <span>Private creator preview · clipAclip</span>
              <span className="flex gap-3"><a className="hover:text-slate-300" href="/terms">Terms</a><a className="hover:text-slate-300" href="/privacy">Privacy</a></span>
            </div>
          </section>
          <aside className="relative hidden min-h-[560px] overflow-hidden border-l border-line bg-[#151a20] p-10 md:flex md:flex-col md:justify-between">
            <div className="absolute -right-20 -top-20 h-80 w-80 rounded-full bg-[#9af25c]/10 blur-3xl" />
            <div className="relative flex justify-end">
              <span className="rounded-full border border-white/10 bg-black/20 px-3 py-1.5 text-xs text-slate-300">CREATOR STUDIO</span>
            </div>
            <div className="relative space-y-4">
              <div className="rounded-2xl border border-white/10 bg-black/25 p-5 backdrop-blur">
                <div className="flex items-center justify-between text-xs text-slate-400">
                  <span>ROUND 18 · ASCENT</span><span className="text-[#b8ff84]">ACE MOMENT</span>
                </div>
                <div className="mt-5 flex h-36 items-end gap-1.5">
                  {[24, 38, 29, 62, 46, 80, 56, 95, 50, 72, 43, 86, 62, 37, 73, 52, 94, 58, 34, 69, 48, 82, 43, 65].map((height, index) => (
                    <span className="flex-1 rounded-t-sm bg-[#9af25c]/70" key={index} style={{ height: `${height}%` }} />
                  ))}
                </div>
                <div className="mt-4 flex justify-between text-[10px] text-slate-600"><span>04:12</span><span>04:42</span></div>
              </div>
              <div className="flex items-center gap-3 rounded-2xl border border-white/10 bg-[#10131b]/80 p-4">
                <span className="grid h-10 w-10 place-items-center rounded-xl bg-[#9af25c]/10 text-sm font-bold text-[#b8ff84]">01</span>
                <div><p className="text-sm font-semibold text-white">Highlights, found.</p><p className="mt-1 text-xs text-slate-500">Ranked, clipped, and ready to review.</p></div>
              </div>
            </div>
            <p className="relative text-xs text-slate-500">A smarter starting point for every recording.</p>
          </aside>
        </div>
      </main>
    );
  }

  return (
    <main className="min-h-screen px-4 py-5 sm:px-7 lg:px-10">
      <div className="mx-auto max-w-7xl">
        <header className="flex items-center justify-between border-b border-line pb-5">
          <div className="flex items-center gap-3">
            <span className="grid h-10 w-10 place-items-center rounded-xl bg-[#9af25c] text-lg font-black text-[#11180d]">C</span>
            <div><p className="font-bold tracking-tight text-white">clipAclip</p><p className="text-[11px] text-slate-500">CREATOR STUDIO</p></div>
          </div>
          <div className="flex items-center gap-3">
            <span className="hidden items-center gap-2 rounded-full border border-line px-3 py-1.5 text-xs text-slate-400 sm:inline-flex">
              <span className="h-1.5 w-1.5 rounded-full bg-[#9af25c]" /> Studio unlocked
            </span>
            <button className="rounded-lg border border-line px-3 py-2 text-xs font-semibold text-slate-300 transition hover:border-slate-500 hover:text-white" onClick={logout} type="button">
              Lock studio
            </button>
          </div>
        </header>
        {logoutError && <p className="mt-3 text-right text-sm text-rose-300" role="alert">{logoutError}</p>}

        <section className="mb-8 mt-8 flex flex-col justify-between gap-4 sm:flex-row sm:items-end">
          <div>
            <p className="text-xs font-bold uppercase tracking-[0.2em] text-[#9af25c]">Your next highlight starts here</p>
            <h1 className="mt-2 text-3xl font-semibold tracking-tight text-white sm:text-4xl">Create a clip session</h1>
            <p className="mt-2 max-w-xl text-sm leading-6 text-slate-400">Upload a recording, tune your output, and let clipAclip surface the moments worth sharing.</p>
          </div>
          <span className="w-fit rounded-full border border-line bg-[#11141c] px-3 py-1.5 text-xs text-slate-400">MILESTONE 2 · LOCAL PROCESSING</span>
        </section>

        <div className="grid items-start gap-5 lg:grid-cols-[minmax(0,1.35fr)_minmax(320px,0.65fr)]">
          <section className="rounded-2xl border border-line bg-[#11141c] p-5 sm:p-6">
            <div className="flex items-center justify-between gap-3">
              <div><h2 className="font-semibold text-white">Source recording</h2><p className="mt-1 text-xs text-slate-500">Choose what you want to turn into clips.</p></div>
              <span className="text-xs text-slate-500">01 / 02</span>
            </div>
            <div className="mt-5 inline-flex rounded-xl border border-line bg-[#0b0d12] p-1">
              <button className={`rounded-lg px-3 py-2 text-xs font-semibold ${sourceTab === "upload" ? "bg-[#282d39] text-white" : "text-slate-500 hover:text-slate-300"}`} onClick={() => setSourceTab("upload")} type="button">Direct upload</button>
              <button aria-disabled="true" className="flex cursor-not-allowed items-center gap-2 rounded-lg px-3 py-2 text-xs font-semibold text-slate-600 opacity-70" disabled title="Paste link is coming in Milestone 2" type="button">Paste link <span className="rounded bg-slate-800 px-1.5 py-0.5 text-[9px] uppercase tracking-wide text-slate-400">Coming Soon</span></button>
            </div>

            {sourceTab === "upload" ? (
              <form className="mt-5" onSubmit={submitUpload}>
                <input accept=".mp4,.mkv,video/mp4,video/x-matroska" className="sr-only" onChange={handleFileChange} ref={fileInput} type="file" />
                <input
                  accept=".ttf,.otf,font/ttf,font/otf"
                  className="sr-only"
                  onChange={(event) => chooseFont(event.target.files?.[0])}
                  ref={fontInput}
                  type="file"
                />
                <div
                  className="drop-target flex min-h-64 cursor-pointer flex-col items-center justify-center rounded-2xl border border-dashed border-slate-700 bg-[#0c0f15] px-5 py-8 text-center"
                  data-dragging={dragging}
                  onClick={() => fileInput.current?.click()}
                  onDragEnter={(event) => { event.preventDefault(); setDragging(true); }}
                  onDragLeave={(event) => { event.preventDefault(); setDragging(false); }}
                  onDragOver={(event) => event.preventDefault()}
                  onDrop={handleDrop}
                  role="button"
                  tabIndex={0}
                  onKeyDown={(event) => { if (event.key === "Enter" || event.key === " ") fileInput.current?.click(); }}
                >
                  <span className="grid h-12 w-12 place-items-center rounded-2xl border border-line bg-[#151923] text-xl text-[#b8ff84]">↑</span>
                  <p className="mt-4 text-sm font-semibold text-white">{file ? file.name : "Drop your gameplay video here"}</p>
                  <p className="mt-2 text-xs text-slate-500">{file ? `${(file.size / (1024 * 1024)).toFixed(1)} MB · Ready to process` : "or click to browse your files"}</p>
                  <span className="mt-4 rounded-lg border border-line px-3 py-1.5 text-xs font-medium text-slate-300">MP4 or MKV · up to 2 GB</span>
                </div>
                {uploadError && <p className="mt-3 text-sm text-rose-300" role="alert">{uploadError}</p>}
                <label className="mt-4 flex items-start gap-3 text-xs leading-5 text-slate-400">
                  <input
                    checked={ownsFootage}
                    className="mt-1 h-4 w-4 shrink-0 accent-[#9af25c]"
                    onChange={(event) => setOwnsFootage(event.target.checked)}
                    required
                    type="checkbox"
                  />
                  <span>
                    I own this footage or have permission to process it. See our{" "}
                    <a className="text-[#b8ff84] underline" href="/terms">Terms</a> and{" "}
                    <a className="text-[#b8ff84] underline" href="/privacy">Privacy Policy</a>.
                  </span>
                </label>
                <div className="mt-5 flex flex-col justify-between gap-3 border-t border-line pt-5 sm:flex-row sm:items-center">
                  <p className="text-xs leading-5 text-slate-500">Your upload stays on this local machine while the worker finds highlights.</p>
                  <button className="shrink-0 rounded-xl bg-[#9af25c] px-5 py-3 text-sm font-bold text-[#11180d] transition hover:bg-[#b2ff7e] disabled:cursor-not-allowed disabled:bg-slate-700 disabled:text-slate-400" disabled={!file || uploading} type="submit">
                    {uploading ? "Uploading…" : "Find my clips"}
                  </button>
                </div>
              </form>
            ) : (
              <div className="mt-5 flex min-h-64 flex-col items-center justify-center rounded-2xl border border-dashed border-slate-700 bg-[#0c0f15] px-6 text-center">
                <span className="rounded-full border border-slate-700 px-3 py-1 text-[10px] font-semibold uppercase tracking-wide text-slate-400">Coming soon</span>
                <h3 className="mt-4 text-base font-semibold text-white">Bring a link, skip the upload</h3>
                <p className="mt-2 max-w-sm text-sm leading-6 text-slate-500">Paste a video URL to import a recording directly. Link imports will arrive in a future milestone.</p>
              </div>
            )}
          </section>

          <aside className="space-y-5 rounded-2xl border border-line bg-[#11141c] p-5 sm:p-6">
            <div className="flex items-center justify-between">
              <div><h2 className="font-semibold text-white">Clip settings</h2><p className="mt-1 text-xs text-slate-500">Make every export fit your feed.</p></div>
              <span className="text-xs text-slate-500">02 / 02</span>
            </div>
            <fieldset>
              <legend className="mb-2 text-xs font-semibold text-slate-300">Aspect ratio</legend>
              <div className="grid grid-cols-3 gap-2">
                {([
                  ["vertical", "9:16", "Vertical"],
                  ["square", "1:1", "Square"],
                  ["horizontal", "16:9", "Horizontal"],
                ] as const).map(([value, ratio, label]) => (
                  <button className={`rounded-xl border px-2 py-3 text-center transition ${shape === value ? "border-[#9af25c]/60 bg-[#9af25c]/10 text-white" : "border-line bg-[#0b0d12] text-slate-400 hover:border-slate-600"}`} key={value} onClick={() => { setShape(value); if (value !== "vertical") { setFacecamEnabled(false); setAutoFacecam(false); } }} type="button">
                    <span className="block text-xs font-bold">{ratio}</span><span className="mt-1 block text-[10px]">{label}</span>
                  </button>
                ))}
              </div>
            </fieldset>
            <fieldset>
              <legend className="mb-2 text-xs font-semibold text-slate-300">Clip length</legend>
              <div className="grid grid-cols-3 gap-2">
                {[15, 30, 60].map((seconds) => (
                  <button className={`rounded-xl border py-2.5 text-xs font-semibold transition ${length === seconds ? "border-[#9af25c]/60 bg-[#9af25c]/10 text-[#b8ff84]" : "border-line bg-[#0b0d12] text-slate-400 hover:border-slate-600"}`} key={seconds} onClick={() => setLength(seconds)} type="button">{seconds}s</button>
                ))}
              </div>
            </fieldset>
            <div>
              <div className="mb-2 flex items-center justify-between">
                <label className="text-xs font-semibold text-slate-300" htmlFor="max-clips">Max clips</label>
                <span className="rounded-md bg-[#252a34] px-2 py-1 text-xs font-bold text-white">{top}</span>
              </div>
              <input className="range-slider w-full cursor-pointer" id="max-clips" max="10" min="1" onChange={(event) => setTop(Number(event.target.value))} type="range" value={top} />
              <div className="mt-1 flex justify-between text-[10px] text-slate-600"><span>1 clip</span><span>10 clips</span></div>
            </div>
            <section className="rounded-2xl border border-line bg-[#0e1118] p-4">
              <label className="flex cursor-pointer items-center justify-between gap-3 text-sm font-semibold text-slate-200">
                Manual timestamp mode
                <input
                  checked={manualMode}
                  className="h-4 w-4 accent-[#9af25c]"
                  onChange={(event) => setManualMode(event.target.checked)}
                  type="checkbox"
                />
              </label>
              <p className="mt-1 text-xs leading-5 text-slate-500">Skip highlight detection and cut the exact moments you specify.</p>
              {manualMode && (
                <label className="mt-3 block text-xs text-slate-400">
                  One start and duration per line (mm:ss 30)
                  <textarea
                    className="mt-1 min-h-24 w-full resize-y rounded-lg border border-line bg-[#0b0d12] px-3 py-2 font-mono text-xs text-white"
                    onChange={(event) => setManualTimes(event.target.value)}
                    placeholder={"00:42 20\n04:15 30"}
                    value={manualTimes}
                  />
                </label>
              )}
            </section>
            <div className="space-y-3 border-t border-line pt-4">
              <FacecamBoxSettings
                enabled={facecamEnabled}
                file={file}
                autoFacecam={autoFacecam}
                onAutoFacecamChange={(enabled) => {
                  setAutoFacecam(enabled);
                  if (enabled) setFacecamEnabled(true);
                }}
                onEnabledChange={(enabled) => {
                  setFacecamEnabled(enabled);
                  if (!enabled) setAutoFacecam(false);
                }}
                onRectChange={setFacecamRect}
                rect={facecamRect}
                shape={shape}
              />
              <section className="rounded-2xl border border-line bg-[#0e1118] p-4">
                <label className="flex cursor-pointer items-center justify-between gap-3 text-sm font-semibold text-slate-200">
                  Auto-captions
                  <input
                    checked={captionsEnabled}
                    className="h-4 w-4 accent-[#9af25c]"
                    onChange={(event) => setCaptionsEnabled(event.target.checked)}
                    type="checkbox"
                  />
                </label>
                <p className="mt-1 text-xs leading-5 text-slate-500">Burn in bold, word-highlighted captions for mobile viewing.</p>
                <div className={`mt-3 space-y-3 ${captionsEnabled ? "" : "opacity-50"}`}>
                  <label className="block text-xs text-slate-400">
                    Font size · {captionSize}px
                    <input
                      className="range-slider mt-2 w-full"
                      disabled={!captionsEnabled}
                      max="90"
                      min="24"
                      onChange={(event) => setCaptionSize(Number(event.target.value))}
                      type="range"
                      value={captionSize}
                    />
                  </label>
                  <div className="grid grid-cols-2 gap-3">
                    <label className="flex items-center justify-between gap-2 text-xs text-slate-400">
                      Primary text
                      <input
                        aria-label="Primary caption color"
                        className="h-8 w-10 cursor-pointer rounded border-0 bg-transparent p-0"
                        disabled={!captionsEnabled}
                        onChange={(event) => setCaptionColor(event.target.value.toUpperCase())}
                        type="color"
                        value={captionColor}
                      />
                    </label>
                    <label className="flex items-center justify-between gap-2 text-xs text-slate-400">
                      Highlight
                      <input
                        aria-label="Caption highlight color"
                        className="h-8 w-10 cursor-pointer rounded border-0 bg-transparent p-0"
                        disabled={!captionsEnabled}
                        onChange={(event) => setCaptionHighlightColor(event.target.value.toUpperCase())}
                        type="color"
                        value={captionHighlightColor}
                      />
                    </label>
                  </div>
                  <button
                    className="w-full rounded-lg border border-line px-3 py-2 text-left text-xs text-slate-300 disabled:cursor-not-allowed"
                    disabled={!captionsEnabled}
                    onClick={() => fontInput.current?.click()}
                    type="button"
                  >
                    {captionFont ? `Font: ${captionFont.name}` : "Upload local .ttf / .otf font"}
                  </button>
                </div>
              </section>
              <section className="rounded-2xl border border-line bg-[#0e1118] p-4">
                <h3 className="text-sm font-semibold text-slate-200">Audio equalizer</h3>
                <p className="mt-1 text-xs leading-5 text-slate-500">Choose a clean creator mix for your export.</p>
                <label className="mt-3 block text-xs text-slate-400" htmlFor="audio-preset">Creator preset</label>
                <select
                  className="mt-1 w-full rounded-lg border border-line bg-[#0b0d12] px-3 py-2 text-xs text-white"
                  id="audio-preset"
                  onChange={(event) => setAudioPreset(event.target.value as AudioPreset)}
                  value={audioPreset}
                >
                  {(["Off", "Voice Boost", "Balanced Broadcast", "Bass Punch"] as const).map((preset) => (
                    <option key={preset} value={preset}>{preset}</option>
                  ))}
                </select>
                <label className="mt-3 flex cursor-pointer items-center justify-between gap-3 text-xs text-slate-300">
                  Loudness normalization
                  <input
                    checked={normalizeAudio}
                    className="h-4 w-4 accent-[#9af25c]"
                    onChange={(event) => setNormalizeAudio(event.target.checked)}
                    type="checkbox"
                  />
                </label>
              </section>
            </div>
          </aside>
        </div>

        {(job || uploading || pollError) && (
          <section className="mt-8 scroll-mt-8" aria-live="polite">
            <div className="mb-4 flex flex-col justify-between gap-3 sm:flex-row sm:items-end">
              <div>
                <p className="text-xs font-bold uppercase tracking-[0.2em] text-[#9af25c]">Processing & results</p>
                <h2 className="mt-2 text-2xl font-semibold text-white">Your clip session</h2>
              </div>
              {job && (
                <div className="flex flex-wrap items-center gap-2">
                  <span className={`rounded-full border px-3 py-1.5 text-xs font-semibold ${job.status === "DONE" ? "border-[#9af25c]/30 bg-[#9af25c]/10 text-[#b8ff84]" : job.status === "FAILED" ? "border-rose-500/30 bg-rose-500/10 text-rose-300" : "border-line bg-[#11141c] text-slate-300"}`}>
                    {job.status === "FAILED" ? "Failed" : REVIEW_STAGES.find(([stage]) => stage === job.stage)?.[1] ?? "Queued"}
                  </span>
                  {job.status === "DONE" && now > 0 && (
                    <span className="rounded-full border border-line bg-[#11141c] px-3 py-1.5 text-xs text-slate-400">
                      {formatRetention(job.expiresAt, now)}
                    </span>
                  )}
                </div>
              )}
            </div>
            {uploading && (
              <div className="rounded-xl border border-line bg-[#11141c] p-4 text-sm text-slate-300">
                <div className="flex justify-between gap-3">
                  <span>{file && file.size > 64 * 1024 * 1024 ? "Uploading in resumable chunks…" : "Uploading your recording…"}</span>
                  <span>{uploadProgress}%</span>
                </div>
                <div className="mt-3 h-2 overflow-hidden rounded-full bg-slate-800">
                  <div className="h-full rounded-full bg-[#9af25c] transition-[width]" style={{ width: `${uploadProgress}%` }} />
                </div>
                {file && file.size > 64 * 1024 * 1024 && (
                  <p className="mt-2 text-xs text-slate-500">If the connection drops, select the same file again to resume.</p>
                )}
              </div>
            )}
            {job?.audioWarning && (
              <p className="mb-4 rounded-xl border border-amber-400/30 bg-amber-400/5 p-4 text-sm text-amber-200" role="status">
                {job.audioWarning}
              </p>
            )}
            {pollError && <p className="mb-4 rounded-xl border border-rose-500/30 bg-rose-500/5 p-4 text-sm text-rose-300" role="alert">{pollError} Retrying status check…</p>}
            {job && job.status !== "FAILED" && (
              <ol className="mb-5 grid grid-cols-2 gap-2 sm:grid-cols-3 lg:grid-cols-6" aria-label="Job progress">
                {REVIEW_STAGES.map(([stage, label], index) => {
                  const currentIndex = REVIEW_STAGES.findIndex(([current]) => current === job.stage);
                  const complete = job.status === "DONE" || index < currentIndex;
                  const active = job.status !== "DONE" && index === currentIndex;
                  return (
                    <li
                      className={`rounded-xl border px-3 py-2 text-xs ${complete ? "border-[#9af25c]/30 bg-[#9af25c]/5 text-[#b8ff84]" : active ? "border-[#9af25c]/60 bg-[#9af25c]/10 text-white" : "border-line bg-[#11141c] text-slate-600"}`}
                      key={stage}
                      aria-current={active ? "step" : undefined}
                    >
                      <span className="mr-1.5">{complete ? "✓" : `${index + 1}.`}</span>{label}
                    </li>
                  );
                })}
              </ol>
            )}
            {job?.status === "FAILED" && (
              <div className="mb-4 rounded-xl border border-rose-500/30 bg-rose-500/5 p-4">
                <p className="text-sm text-rose-200" role="alert">{job.error || "We couldn't process this video. Check that it plays locally, then retry."}</p>
                <button
                  className="mt-3 rounded-lg bg-[#9af25c] px-4 py-2 text-sm font-bold text-[#11180d] disabled:cursor-wait disabled:opacity-60"
                  disabled={retrying}
                  onClick={() => void retryJob()}
                  type="button"
                >
                  {retrying ? "Retrying…" : "Retry"}
                </button>
                {jobActionError && <p className="mt-2 text-xs text-rose-300" role="alert">{jobActionError}</p>}
              </div>
            )}
            {job?.status === "DONE" && (
              job.clips.length > 0 ? (
                <>
                  <div className="mb-4 flex flex-col gap-3 rounded-2xl border border-line bg-[#11141c] p-4 sm:flex-row sm:items-center sm:justify-between">
                    <div>
                      <p className="text-sm font-semibold text-white">
                        Kept {job.clips.filter((clip) => clip.kept === true).length} / {job.clips.length}
                      </p>
                      <p className="mt-1 text-xs text-slate-500">Choose what to keep before exporting your review set.</p>
                    </div>
                    <div className="flex flex-wrap gap-2">
                      <button
                        className={`rounded-lg border px-3 py-2 text-xs font-semibold ${showKeptOnly ? "border-[#9af25c]/50 bg-[#9af25c]/10 text-[#b8ff84]" : "border-line text-slate-300 hover:border-slate-500"}`}
                        onClick={() => setShowKeptOnly(!showKeptOnly)}
                        type="button"
                      >
                        {showKeptOnly ? "Show all clips" : "Filter to Kept"}
                      </button>
                      <button
                        className="rounded-lg bg-[#9af25c] px-3 py-2 text-xs font-bold text-[#11180d] disabled:cursor-wait disabled:opacity-60"
                        disabled={zipDownloading}
                        onClick={() => void downloadZip()}
                        type="button"
                      >
                        {zipDownloading ? "Preparing ZIP…" : "Download kept clips (.zip)"}
                      </button>
                    </div>
                    {zipError && <p className="basis-full text-xs text-rose-300" role="alert">{zipError}</p>}
                  </div>
                  <div className="grid gap-4 sm:grid-cols-2 xl:grid-cols-3">
                  {job.clips
                    .map((clip, index) => ({ clip, index }))
                    .filter(({ clip }) => !showKeptOnly || clip.kept === true)
                    .map(({ clip, index }) => (
                    <ClipCard
                      clip={clip}
                      index={index}
                      jobId={job.jobId}
                      key={`${clip.file}-${index}`}
                      onClipUpdated={(updatedClip) => {
                        setJob((current) => current
                          ? { ...current, clips: current.clips.map((item, clipIndex) => clipIndex === index ? updatedClip : item) }
                          : current);
                      }}
                      onSessionExpired={handleSessionExpired}
                      token={token}
                    />
                  ))}
                  </div>
                </>
              ) : (
                <div className="rounded-2xl border border-line bg-[#11141c] p-6 text-sm text-slate-400">Processing completed, but no highlight moments were detected. Try a longer recording or a different clip length.</div>
              )
            )}
          </section>
        )}

        <footer className="mt-12 flex flex-col items-center justify-between gap-3 border-t border-line py-5 text-xs text-slate-600 sm:flex-row">
          <span>clipAclip Creator Studio · Your recordings stay on your machine</span>
          <span className="flex gap-4"><a className="hover:text-slate-300" href="/terms">Terms</a><a className="hover:text-slate-300" href="/privacy">Privacy Policy</a></span>
        </footer>
      </div>
    </main>
  );
}
