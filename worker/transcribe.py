"""Transcribe audio and score English/Hinglish gaming reactions."""

from __future__ import annotations

import re
from dataclasses import dataclass
from pathlib import Path


REACTION_PHRASES = {
    "let's go": 0.55,
    "no way": 0.55,
    "mar gaya": 0.65,
    "clutch": 0.50,
    "ace": 0.50,
    "insane": 0.40,
    "bhai": 0.25,
    "what": 0.20,
    "op": 0.30,
}


@dataclass(frozen=True)
class TranscriptWord:
    """A single recognized word with its time bounds."""

    start: float
    end: float
    text: str


@dataclass(frozen=True)
class TranscriptSegment:
    """A timestamped speech segment and its reaction-word score."""

    start: float
    end: float
    text: str
    reaction_score: float
    words: tuple[TranscriptWord, ...] = ()


def score_reaction(text: str) -> float:
    """Return a bounded score based on recognized gaming-reaction phrases."""
    normalized = text.casefold().replace("’", "'")
    score = 0.0
    for phrase, weight in REACTION_PHRASES.items():
        pattern = rf"(?<!\w){re.escape(phrase)}(?!\w)"
        if re.search(pattern, normalized):
            score += weight
    return min(1.0, score)


def transcribe_audio(
    audio_path: Path,
    model_size: str = "base",
    initial_prompt: str | None = None,
) -> list[TranscriptSegment]:
    """Run faster-whisper on CPU using int8 to keep the default laptop-friendly."""
    try:
        from faster_whisper import WhisperModel
    except ImportError as exc:
        raise RuntimeError(
            "faster-whisper is not installed; activate .venv and install worker/requirements.txt"
        ) from exc

    model = WhisperModel(model_size, device="cpu", compute_type="int8")
    raw_segments, _info = model.transcribe(
        str(audio_path),
        language=None,
        beam_size=5,
        vad_filter=True,
        word_timestamps=True,
        initial_prompt=initial_prompt,
    )
    return [
        TranscriptSegment(
            start=float(segment.start),
            end=float(segment.end),
            text=segment.text.strip(),
            reaction_score=score_reaction(segment.text),
            words=tuple(
                TranscriptWord(float(word.start), float(word.end), word.word)
                for word in (segment.words or ())
                if word.start is not None and word.end is not None
            ),
        )
        for segment in raw_segments
    ]
