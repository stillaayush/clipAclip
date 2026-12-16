"""Focused tests for the worker's dependency-light helpers."""

from __future__ import annotations

import argparse
import tempfile
import unittest
from pathlib import Path
from types import SimpleNamespace
from unittest.mock import patch

from worker.cut_clips import cut, format_timestamp, parse_facecam, parse_timestamp, read_times_file
from worker.rank_and_merge import rank_and_merge
from worker.transcribe import score_reaction


class TimestampTests(unittest.TestCase):
    def test_parses_supported_timestamp_forms(self) -> None:
        self.assertEqual(parse_timestamp("03:12"), 192)
        self.assertEqual(parse_timestamp("1:02:03.5"), 3723.5)
        self.assertEqual(format_timestamp(3723.5), "01:02:03.500")

    def test_reads_template_times(self) -> None:
        with tempfile.TemporaryDirectory() as temp_dir:
            times_file = Path(temp_dir) / "times.txt"
            times_file.write_text("03:12 20\n11:45 30\n18:20 15\n", encoding="utf-8")
            self.assertEqual(
                read_times_file(times_file),
                [("03:12", 20), ("11:45", 30), ("18:20", 15)],
            )


class ReactionScoringTests(unittest.TestCase):
    def test_scores_english_and_hinglish_reactions(self) -> None:
        self.assertEqual(score_reaction("NO WAY! clutch, bhai"), 1.0)
        self.assertEqual(score_reaction("just a normal sentence"), 0.0)


class RankingTests(unittest.TestCase):
    def test_merges_nearby_audio_and_speech_events(self) -> None:
        audio = [SimpleNamespace(start=10.0, end=12.0, score=0.9)]
        speech = [
            SimpleNamespace(
                start=12.5,
                end=13.5,
                text="clutch",
                reaction_score=0.8,
            )
        ]

        clips = rank_and_merge(
            audio,
            speech,
            video_duration=100,
            clip_length=15,
            padding_seconds=2,
        )

        self.assertEqual(len(clips), 1)
        self.assertLessEqual(clips[0].start, 8)
        self.assertGreaterEqual(clips[0].end, 15.5)
        self.assertAlmostEqual(clips[0].score, 0.86)
        self.assertEqual(clips[0].transcript, "clutch")


class ClipCutTests(unittest.TestCase):
    def test_cut_builds_ffmpeg_command_without_running_it(self) -> None:
        with tempfile.TemporaryDirectory() as temp_dir:
            root = Path(temp_dir)
            video = root / "input.mp4"
            video.touch()
            output = root / "nested" / "clip.mp4"

            with patch("worker.cut_clips.subprocess.run") as run:
                cut(video, "03:12", 30, output, shape="square")

            command = run.call_args.args[0]
            self.assertEqual(command[command.index("-ss") + 1], "03:12")
            self.assertEqual(command[command.index("-t") + 1], "30")
            self.assertIn("crop=ih:ih,scale=1080:1080", command)
            self.assertTrue(output.parent.is_dir())

    def test_facecam_cut_builds_vertical_split_filter(self) -> None:
        with tempfile.TemporaryDirectory() as temp_dir:
            root = Path(temp_dir)
            video = root / "input.mp4"
            video.touch()
            output = root / "clip.mp4"

            with patch("worker.cut_clips.subprocess.run") as run:
                cut(video, "00:00", 15, output, facecam=(0.1, 0.2, 0.3, 0.4))

            command = run.call_args.args[0]
            filter_graph = command[command.index("-filter_complex") + 1]
            self.assertIn("crop=iw*0.3:ih*0.4:iw*0.1:ih*0.2", filter_graph)
            self.assertIn("scale=1080:640:force_original_aspect_ratio=increase", filter_graph)
            self.assertIn("scale=1080:1280:force_original_aspect_ratio=increase", filter_graph)
            self.assertIn("vstack=inputs=2,setsar=1", filter_graph)
            self.assertIn("-map", command)

    def test_facecam_coordinates_must_fit_inside_source_frame(self) -> None:
        with self.assertRaises(argparse.ArgumentTypeError):
            parse_facecam("0.8,0.2,0.3,0.4")


if __name__ == "__main__":
    unittest.main()
