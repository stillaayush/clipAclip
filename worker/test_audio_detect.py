import sys
import tempfile
import unittest
import wave
from pathlib import Path

import numpy as np

sys.path.insert(0, str(Path(__file__).parent))

from audio_detect import detect_loud_moments

SAMPLE_RATE = 16000


def write_wav(path, segments, total_seconds=60.0, seed=1):
    """segments: (start, end, noise level) tuples laid over silence."""
    rng = np.random.default_rng(seed)
    samples = np.zeros(int(total_seconds * SAMPLE_RATE))
    for start, end, level in segments:
        a, b = int(start * SAMPLE_RATE), int(end * SAMPLE_RATE)
        samples[a:b] = rng.normal(0, level, b - a)
    samples = np.clip(samples, -1, 1)
    with wave.open(str(path), "wb") as wav_file:
        wav_file.setnchannels(1)
        wav_file.setsampwidth(2)
        wav_file.setframerate(SAMPLE_RATE)
        wav_file.writeframes((samples * 32767).astype("<i2").tobytes())


class AudioDetectTests(unittest.TestCase):
    def setUp(self):
        self.folder = tempfile.TemporaryDirectory()
        self.addCleanup(self.folder.cleanup)
        self.path = Path(self.folder.name) / "test.wav"

    def test_bigger_spikes_score_higher_instead_of_tying(self):
        write_wav(self.path, [(0, 60, 0.02), (10, 11, 0.5), (30, 31, 0.35)])
        first, second = detect_loud_moments(self.path)
        self.assertGreater(first.score, second.score)
        self.assertLess(first.score, 1.0)

    def test_constant_loud_sound_scores_low(self):
        write_wav(self.path, [(0, 60, 0.3)])
        moments = detect_loud_moments(self.path)
        self.assertTrue(all(moment.score < 0.1 for moment in moments))

    def test_quiet_audio_finds_nothing(self):
        write_wav(self.path, [(0, 60, 0.001)])
        self.assertEqual(detect_loud_moments(self.path), [])

    def test_scores_stay_between_zero_and_one(self):
        write_wav(self.path, [(0, 60, 0.001), (20, 21, 0.9)])
        for moment in detect_loud_moments(self.path):
            self.assertTrue(0.0 <= moment.score <= 1.0)

    def test_rejects_bad_lift_setting(self):
        write_wav(self.path, [(0, 5, 0.1)], total_seconds=5)
        with self.assertRaises(ValueError):
            detect_loud_moments(self.path, lift_full_db=0)


if __name__ == "__main__":
    unittest.main()
