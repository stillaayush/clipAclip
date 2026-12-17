import sys
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).parent))

from evaluate import evaluate, format_time, parse_time, recording_of_clip


def clip(rank, start, end):
    return {"rank": rank, "recording": "r", "start": start, "end": end,
            "score": None, "audio": None, "speech": None}


class EvaluateTests(unittest.TestCase):
    def test_parse_time_accepts_seconds_and_clock_formats(self):
        self.assertEqual(parse_time("192"), 192.0)
        self.assertEqual(parse_time("192.5"), 192.5)
        self.assertEqual(parse_time("03:12"), 192.0)
        self.assertEqual(parse_time("1:03:12"), 3792.0)

    def test_format_time(self):
        self.assertEqual(format_time(192), "03:12")
        self.assertEqual(format_time(3792), "1:03:12")

    def test_recording_of_clip_handles_windows_paths_and_spaces(self):
        self.assertEqual(recording_of_clip("output\\valo clip_clip01.mp4"), "valo clip")
        self.assertEqual(recording_of_clip("output/match1_clip10.mp4"), "match1")

    def test_recall_and_precision(self):
        clips = [clip(1, 0, 30), clip(2, 100, 130), clip(3, 500, 530)]
        result = evaluate(clips, [10, 50, 120])
        self.assertEqual(result["found"], 2)
        self.assertEqual(result["hit_clips"], 2)
        self.assertAlmostEqual(result["recall"], 2 / 3)
        self.assertAlmostEqual(result["precision"], 2 / 3)
        self.assertEqual(result["missed"], [50])

    def test_tolerance_widens_the_window(self):
        clips = [clip(1, 0, 30)]
        self.assertEqual(evaluate(clips, [32])["found"], 0)
        self.assertEqual(evaluate(clips, [32], tolerance=3)["found"], 1)

    def test_moment_covered_by_two_clips_counts_once(self):
        clips = [clip(1, 0, 30), clip(2, 20, 50)]
        result = evaluate(clips, [25])
        self.assertEqual(result["found"], 1)
        self.assertEqual(result["hit_clips"], 2)

    def test_empty_inputs_do_not_crash(self):
        self.assertIsNone(evaluate([], [])["recall"])
        self.assertIsNone(evaluate([], [])["precision"])


if __name__ == "__main__":
    unittest.main()
