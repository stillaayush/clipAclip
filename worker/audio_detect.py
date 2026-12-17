"""Extract audio and find high-energy moments in a recording."""

from __future__ import annotations

import subprocess
import tempfile
import wave
from contextlib import contextmanager
from dataclasses import dataclass
from pathlib import Path
from typing import Iterator

import numpy as np


@dataclass(frozen=True)
class AudioMoment:
    """A detected high-energy interval.

    ``score`` is how far the loudest part of the interval rose above the sound
    just before it, scaled to [0, 1]. Constant loud sound (music, a noisy lobby)
    scores near 0, and a sudden burst over quiet sound scores high.
    """

    start: float
    end: float
    score: float


@contextmanager
def extracted_audio(video: Path) -> Iterator[Path]:
    """Yield a temporary 16 kHz mono WAV and remove it when processing ends."""
    if not video.is_file():
        raise FileNotFoundError(f"Input video does not exist: {video}")

    with tempfile.NamedTemporaryFile(suffix=".wav", delete=False) as temp_file:
        audio_path = Path(temp_file.name)

    try:
        subprocess.run(
            [
                "ffmpeg", "-loglevel", "error", "-y",
                "-i", str(video), "-vn",
                "-ac", "1", "-ar", "16000", "-acodec", "pcm_s16le",
                str(audio_path),
            ],
            check=True,
        )
        yield audio_path
    finally:
        audio_path.unlink(missing_ok=True)


def audio_duration(audio_path: Path) -> float:
    """Return a WAV file's duration in seconds."""
    with wave.open(str(audio_path), "rb") as wav_file:
        return wav_file.getnframes() / wav_file.getframerate()


def detect_loud_moments(
    audio_path: Path,
    threshold: float = 0.65,
    spike_db: float = 8.0,
    window_seconds: float = 0.5,
    merge_gap_seconds: float = 1.0,
    lift_full_db: float = 40.0,
) -> list[AudioMoment]:
    """Find sustained loud windows and sudden energy jumps.

    Loudness is mapped from dBFS into [0, 1]. A moment is selected if its
    normalized level crosses ``threshold`` or it jumps above the recent
    5-second median by ``spike_db``.

    Each moment's score is its biggest jump above that recent median, divided by
    ``lift_full_db`` and capped at 1. Unlike absolute loudness this does not
    saturate, so loud moments keep a meaningful order.
    """
    if not 0 <= threshold <= 1:
        raise ValueError("threshold must be between 0 and 1")
    if spike_db < 0 or window_seconds <= 0 or merge_gap_seconds < 0:
        raise ValueError("spike_db and merge_gap_seconds must be non-negative; window_seconds must be positive")
    if lift_full_db <= 0:
        raise ValueError("lift_full_db must be positive")

    with wave.open(str(audio_path), "rb") as wav_file:
        if wav_file.getsampwidth() != 2:
            raise ValueError("Expected 16-bit PCM WAV audio")
        sample_rate = wav_file.getframerate()
        channel_count = wav_file.getnchannels()
        frame_count = wav_file.getnframes()
        samples = np.frombuffer(wav_file.readframes(frame_count), dtype="<i2")

    if frame_count == 0:
        return []

    if channel_count > 1:
        samples = samples.reshape(-1, channel_count).mean(axis=1)
    samples = samples.astype(np.float32) / 32768.0
    total_duration = len(samples) / sample_rate
    window_frames = max(1, round(sample_rate * window_seconds))

    decibels: list[float] = []
    for offset in range(0, len(samples), window_frames):
        window = samples[offset : offset + window_frames]
        rms = float(np.sqrt(np.mean(np.square(window), dtype=np.float64)))
        decibels.append(20.0 * np.log10(max(rms, 1e-10)))

    scores = [min(1.0, max(0.0, (level + 60.0) / 50.0)) for level in decibels]
    lifts = [0.0] * len(decibels)  # dB above the median of the previous 10 windows
    active: list[bool] = []
    for index, level in enumerate(decibels):
        is_spike = False
        if index:
            baseline = float(np.median(decibels[max(0, index - 10) : index]))
            lifts[index] = max(0.0, level - baseline)
            is_spike = lifts[index] >= spike_db and scores[index] >= 0.25
        active.append(scores[index] >= threshold or is_spike)

    moments: list[AudioMoment] = []
    group_start: int | None = None
    group_end = 0

    def save_group(first: int, last: int) -> None:
        start = first * window_frames / sample_rate
        end = min(total_duration, (last + 1) * window_frames / sample_rate)
        peak_lift = max(lifts[first : last + 1])
        moments.append(AudioMoment(start, end, min(1.0, peak_lift / lift_full_db)))

    for index, is_active in enumerate(active):
        if not is_active:
            continue
        if group_start is None:
            group_start = group_end = index
            continue

        gap = (index - group_end - 1) * window_frames / sample_rate
        if gap <= merge_gap_seconds:
            group_end = index
        else:
            save_group(group_start, group_end)
            group_start = group_end = index

    if group_start is not None:
        save_group(group_start, group_end)
    return moments
