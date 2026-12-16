"""Combine audio and transcript evidence into ranked clip windows."""

from __future__ import annotations

from dataclasses import dataclass
from typing import TYPE_CHECKING, Sequence

if TYPE_CHECKING:
    if __package__:
        from .audio_detect import AudioMoment
        from .transcribe import TranscriptSegment
    else:
        from audio_detect import AudioMoment
        from transcribe import TranscriptSegment


@dataclass(frozen=True)
class ClipCandidate:
    """A padded clip interval and its component/final scores."""

    start: float
    end: float
    score: float
    audio_score: float
    speech_score: float
    vision_score: float
    transcript: str


@dataclass
class _Event:
    start: float
    end: float
    audio_score: float = 0.0
    speech_score: float = 0.0
    vision_score: float = 0.0
    transcript_parts: list[str] | None = None

    def add_transcript(self, text: str) -> None:
        if text and (self.transcript_parts is None or text not in self.transcript_parts):
            if self.transcript_parts is None:
                self.transcript_parts = []
            self.transcript_parts.append(text)


def _clip_window(
    event_start: float,
    event_end: float,
    video_duration: float,
    clip_length: int,
    padding_seconds: float,
) -> tuple[float, float]:
    desired_length = min(float(clip_length), video_duration)
    padded_start = max(0.0, event_start - padding_seconds)
    padded_end = min(video_duration, event_end + padding_seconds)

    if padded_end - padded_start >= desired_length:
        center = (event_start + event_end) / 2
        start = min(max(0.0, center - desired_length / 2), video_duration - desired_length)
    else:
        start = max(0.0, min(padded_start, video_duration - desired_length))
    return start, min(video_duration, start + desired_length)


def rank_and_merge(
    audio_moments: Sequence[AudioMoment],
    transcript_segments: Sequence[TranscriptSegment],
    video_duration: float,
    clip_length: int = 30,
    top_k: int = 10,
    merge_gap_seconds: float = 4.0,
    padding_seconds: float = 3.0,
    audio_weight: float = 0.6,
    speech_weight: float = 0.4,
    vision_weight: float = 0.0,
) -> list[ClipCandidate]:
    """Merge nearby evidence, pad the moments, score, and keep the best clips.

    ``vision_weight`` reserves a score slot for a future kill-feed detector;
    it currently contributes zero because no vision signal is implemented.
    """
    if video_duration <= 0:
        raise ValueError("video_duration must be greater than zero")
    if clip_length not in (15, 30, 60):
        raise ValueError("clip_length must be 15, 30, or 60 seconds")
    if top_k <= 0 or merge_gap_seconds < 0 or padding_seconds < 0:
        raise ValueError("top_k must be positive; merge gap and padding must be non-negative")
    weights = (audio_weight, speech_weight, vision_weight)
    if any(weight < 0 for weight in weights) or sum(weights) <= 0:
        raise ValueError("score weights must be non-negative and at least one must be positive")

    events: list[_Event] = []
    for moment in audio_moments:
        start = max(0.0, moment.start)
        end = min(video_duration, moment.end)
        if end > start:
            events.append(_Event(start, end, audio_score=moment.score))

    for segment in transcript_segments:
        start = max(0.0, segment.start)
        end = min(video_duration, segment.end)
        if segment.reaction_score > 0 and end > start:
            event = _Event(
                start,
                end,
                speech_score=segment.reaction_score,
            )
            event.add_transcript(segment.text)
            events.append(event)

    if not events:
        return []

    events.sort(key=lambda event: event.start)
    clusters: list[_Event] = []
    current = events[0]
    for event in events[1:]:
        if event.start <= current.end + merge_gap_seconds:
            current.end = max(current.end, event.end)
            current.audio_score = max(current.audio_score, event.audio_score)
            current.speech_score = max(current.speech_score, event.speech_score)
            current.vision_score = max(current.vision_score, event.vision_score)
            for text in event.transcript_parts or []:
                current.add_transcript(text)
        else:
            clusters.append(current)
            current = event
    clusters.append(current)

    weight_total = sum(weights)
    candidates: list[ClipCandidate] = []
    for event in clusters:
        start, end = _clip_window(
            event.start,
            min(event.end, video_duration),
            video_duration,
            clip_length,
            padding_seconds,
        )
        score = (
            audio_weight * event.audio_score
            + speech_weight * event.speech_score
            + vision_weight * event.vision_score
        ) / weight_total
        candidates.append(
            ClipCandidate(
                start=start,
                end=end,
                score=score,
                audio_score=event.audio_score,
                speech_score=event.speech_score,
                vision_score=event.vision_score,
                transcript=" ".join(event.transcript_parts or []),
            )
        )

    candidates.sort(key=lambda candidate: (-candidate.score, candidate.start))
    selected: list[ClipCandidate] = []
    for candidate in candidates:
        overlaps_existing = any(
            max(0.0, min(candidate.end, chosen.end) - max(candidate.start, chosen.start))
            / min(candidate.end - candidate.start, chosen.end - chosen.start)
            >= 0.5
            for chosen in selected
        )
        if not overlaps_existing:
            selected.append(candidate)
        if len(selected) == top_k:
            break
    return selected
