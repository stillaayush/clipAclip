"""Focused tests for the worker's dependency-light helpers."""

from __future__ import annotations

import argparse
import sys
import tempfile
import unittest
from pathlib import Path
from types import ModuleType, SimpleNamespace
from unittest.mock import patch

from worker.cut_clips import (
    _audio_filter,
    _subtitles_filter,
    cut,
    format_timestamp,
    parse_facecam,
    parse_timestamp,
    read_times_file,
    write_ass_subtitles,
)
from worker.rank_and_merge import rank_and_merge
from worker.transcribe import score_reaction, transcribe_audio
from worker.pipeline import _set_stage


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


class PipelineProgressTests(unittest.TestCase):
    def test_writes_current_stage_for_the_api_to_poll(self) -> None:
        with tempfile.TemporaryDirectory() as temp_dir:
            progress_file = Path(temp_dir) / "progress.txt"
            _set_stage(argparse.Namespace(progress_file=progress_file), "RANKING")
            self.assertEqual(progress_file.read_text(encoding="utf-8"), "RANKING")


class ReactionScoringTests(unittest.TestCase):
    def test_scores_english_and_hinglish_reactions(self) -> None:
        self.assertEqual(score_reaction("NO WAY! clutch, bhai"), 1.0)
        self.assertEqual(score_reaction("just a normal sentence"), 0.0)


class WordTimestampTests(unittest.TestCase):
    def test_transcription_requests_word_timestamps_and_returns_words(self) -> None:
        module = ModuleType("faster_whisper")
        observed: dict[str, object] = {}

        class FakeWhisperModel:
            def __init__(self, model_size: str, device: str, compute_type: str) -> None:
                observed["model_size"] = model_size

            def transcribe(self, audio_path: str, **options: object) -> tuple[list[object], None]:
                observed.update(options)
                word = SimpleNamespace(start=1.2, end=1.7, word=" clutch")
                segment = SimpleNamespace(start=1.0, end=2.0, text="clutch", words=[word])
                return [segment], None

        module.WhisperModel = FakeWhisperModel
        with patch.dict(sys.modules, {"faster_whisper": module}):
            segments = transcribe_audio(Path("audio.wav"), initial_prompt="Hinglish gaming")

        self.assertTrue(observed["word_timestamps"])
        self.assertEqual(observed["initial_prompt"], "Hinglish gaming")
        self.assertEqual(segments[0].words[0].start, 1.2)
        self.assertEqual(segments[0].words[0].text, " clutch")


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
            self.assertIn("crop='min(iw,ih)':'min(iw,ih)',scale=1080:1080", command)
            self.assertTrue(output.parent.is_dir())

    def test_portrait_and_landscape_shapes_use_bounded_crops(self) -> None:
        expected_filters = {
            "vertical": "crop='min(iw,ih*9/16)':'min(ih,iw*16/9)',scale=1080:1920",
            "square": "crop='min(iw,ih)':'min(iw,ih)',scale=1080:1080",
            "horizontal": "scale=1920:1080",
        }
        with tempfile.TemporaryDirectory() as temp_dir:
            root = Path(temp_dir)
            video = root / "input.mp4"
            video.touch()
            for shape, expected_filter in expected_filters.items():
                with self.subTest(shape=shape), patch("worker.cut_clips.subprocess.run") as run:
                    cut(video, "00:00", 15, root / f"{shape}.mp4", shape=shape)
                    command = run.call_args.args[0]
                    self.assertIn(expected_filter, command)

    def test_facecam_cut_builds_vertical_split_filter(self) -> None:
        with tempfile.TemporaryDirectory() as temp_dir:
            root = Path(temp_dir)
            video = root / "input.mp4"
            video.touch()
            output = root / "clip.mp4"

            with patch("worker.cut_clips.subprocess.run") as run:
                cut(
                    video,
                    "00:00",
                    15,
                    output,
                    facecam=(0.1, 0.2, 0.3, 0.4),
                    caption_text="captions",
                )

            command = run.call_args.args[0]
            filter_graph = command[command.index("-filter_complex") + 1]
            self.assertIn("trunc(iw*0.3/2)*2", filter_graph)
            self.assertIn("trunc(ih*0.4/2)*2", filter_graph)
            self.assertIn("trunc(iw*0.1)", filter_graph)
            self.assertIn("trunc(ih*0.2)", filter_graph)
            self.assertIn("scale=1080:640:force_original_aspect_ratio=increase", filter_graph)
            self.assertIn("scale=1080:1280:force_original_aspect_ratio=increase", filter_graph)
            self.assertIn("vstack=inputs=2,setsar=1", filter_graph)
            self.assertIn(";[v]subtitles=", filter_graph)
            self.assertIn("[outv]", filter_graph)
            self.assertIn("-map", command)
            self.assertEqual(command[command.index("-pix_fmt") + 1], "yuv420p")
            self.assertEqual(command[command.index("-movflags") + 1], "+faststart")

    def test_facecam_crop_is_safe_for_tiny_valid_regions(self) -> None:
        with tempfile.TemporaryDirectory() as temp_dir:
            root = Path(temp_dir)
            video = root / "input.mp4"
            video.touch()

            with patch("worker.cut_clips.subprocess.run") as run:
                cut(video, "00:00", 15, root / "clip.mp4", facecam=(0, 0, 1e-12, 1e-12))

            filter_graph = run.call_args.args[0][
                run.call_args.args[0].index("-filter_complex") + 1
            ]
            self.assertIn("max(2,trunc(iw*1e-12/2)*2)", filter_graph)
            self.assertIn("max(2,trunc(ih*1e-12/2)*2)", filter_graph)
            self.assertIn("min(iw-ow,max(0,trunc(iw*0.0)))", filter_graph)
            self.assertIn("min(ih-oh,max(0,trunc(ih*0.0)))", filter_graph)

    def test_facecam_coordinates_must_fit_inside_source_frame(self) -> None:
        with self.assertRaises(argparse.ArgumentTypeError):
            parse_facecam("0.8,0.2,0.3,0.4")

    def test_caption_file_has_styled_word_highlighting(self) -> None:
        with tempfile.TemporaryDirectory() as temp_dir:
            subtitle_path = Path(temp_dir) / "clip.ass"
            write_ass_subtitles(
                subtitle_path,
                10,
                12,
                [(10.2, 10.5, " clutch"), (10.5, 10.9, " now")],
                "",
                52,
                "#FFFFFF",
                "#9AF25C",
                "CreatorFont",
            )
            contents = subtitle_path.read_text(encoding="utf-8-sig")
            self.assertIn("Style: Default,CreatorFont,52,&H005CF29A,&H00FFFFFF", contents)
            self.assertIn(r"{\kf30}clutch", contents)
            self.assertIn(r"{\kf40}now", contents)

    def test_audio_presets_and_subtitle_paths_build_filter_options(self) -> None:
        self.assertIn("equalizer=f=3000", _audio_filter("Voice Boost", False) or "")
        self.assertIn("loudnorm=I=-16", _audio_filter("Off", True) or "")
        with tempfile.TemporaryDirectory() as temp_dir:
            subtitle_path = Path(temp_dir) / "captions.ass"
            font_path = Path(temp_dir) / "creator.ttf"
            subtitle_option = _subtitles_filter(subtitle_path, font_path)
            self.assertIn("subtitles=filename=", subtitle_option)
            self.assertIn("fontsdir=", subtitle_option)
            if ":" in str(subtitle_path):
                self.assertIn(r"\:", subtitle_option)


if __name__ == "__main__":
    unittest.main()
