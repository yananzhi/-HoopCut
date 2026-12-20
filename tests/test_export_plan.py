"""Export policy, naming, cover selection, custom-audio batch and retry tests."""
import json
import subprocess
import tempfile
import threading
import unittest
from pathlib import Path

import audio_engine
import dynamic_photo
import export_plan as ep


def run(cmd, **kw):
    result = subprocess.run(cmd, capture_output=True, stdin=subprocess.DEVNULL, **kw)
    if result.returncode:
        raise RuntimeError(result.stderr.decode("utf-8", "replace")[-800:])
    return result


def make_video(path, seconds=6.0, tone=440):
    run(["ffmpeg", "-hide_banner", "-v", "error", "-y",
         "-f", "lavfi", "-i", "testsrc=size=160x90:rate=15",
         "-f", "lavfi", "-i", f"sine=frequency={tone}:sample_rate=48000",
         "-t", f"{seconds}", "-c:v", "libx264", "-preset", "ultrafast", "-pix_fmt", "yuv420p",
         "-c:a", "aac", "-b:a", "128k", "-ac", "2", "-shortest", str(path)])
    return path


def make_tone(path, seconds=20.0, tone=1320, fmt="wav"):
    codec = ["-c:a", "pcm_s16le"] if fmt == "wav" else ["-c:a", "aac", "-b:a", "128k"]
    run(["ffmpeg", "-hide_banner", "-v", "error", "-y", "-f", "lavfi",
         "-i", f"sine=frequency={tone}:sample_rate=44100", "-t", f"{seconds}", *codec, str(path)])
    return path


def band_volume(path, freq):
    cmd = ["ffmpeg", "-hide_banner", "-nostdin", "-i", str(path), "-vn",
           "-af", f"bandpass=f={freq}:width_type=h:w=120,volumedetect", "-f", "null", "-"]
    text = subprocess.run(cmd, capture_output=True, stdin=subprocess.DEVNULL).stderr.decode("utf-8", "replace")
    for line in text.splitlines():
        if "mean_volume:" in line:
            return float(line.split("mean_volume:")[1].split("dB")[0])
    return -120.0


SAMPLE_EVENTS = [
    {"time": 16.0, "keep": True, "source": "refined"},
    {"time": 42.0, "keep": False, "source": "refined"},
    {"time": 68.0, "keep": True, "source": "coarse"},
    {"time": 96.0, "keep": True, "source": "refined"},
    {"time": 102.0, "keep": True, "source": "refined"},
    {"time": 140.0, "keep": True, "source": "manual", "manual": True},
]


class PolicyTests(unittest.TestCase):
    def test_design_sample_42s_merged_and_5_separate(self):
        merged = ep.plan_pieces(SAMPLE_EVENTS, 6, 3, 160.0, False)
        self.assertEqual(len(merged), 1)
        self.assertEqual(len(merged[0]["clips"]), 4, "5 kept ranges collapse into 4 merged clips")
        self.assertAlmostEqual(ep.total_seconds(merged), 42.0, places=6)
        self.assertAlmostEqual(ep.plan_pieces(SAMPLE_EVENTS, 6, 3, 160.0, True)[0]["clips"][0][0], 10.0)
        self.assertAlmostEqual(ep.plan_pieces(SAMPLE_EVENTS, 6, 3, 160.0, True)[0]["clips"][0][1], 19.0)
        separate = ep.plan_pieces(SAMPLE_EVENTS, 6, 3, 160.0, True)
        self.assertEqual(len(separate), 5)
        self.assertTrue(all(abs(ep.piece_duration(p) - 9.0) < 1e-6 for p in separate))
        # excluded 00:42 hit contributes no clip
        self.assertFalse(any(p["hit_time"] == 42.0 for p in separate))

    def test_all_excluded_yields_no_pieces(self):
        events = [dict(h, keep=False) for h in SAMPLE_EVENTS]
        self.assertEqual(ep.plan_pieces(events, 6, 3, 160.0, False), [])
        self.assertEqual(ep.plan_pieces(events, 6, 3, 160.0, True), [])
        with self.assertRaises(ep.ExportError) as ctx:
            ep.build_plan("mp4", False, "x.mp4", events, 6, 3, 160.0, True, None, dest=Path("out.mp4"))
        self.assertEqual(ctx.exception.code, "empty")

    def test_clamping_at_file_edges(self):
        events = [{"time": 1.0, "keep": True}, {"time": 159.0, "keep": True}]
        pieces = ep.plan_pieces(events, 6, 3, 160.0, True)
        self.assertEqual(pieces[0]["clips"][0], (0.0, 4.0))
        self.assertEqual(pieces[1]["clips"][0], (153.0, 160.0))

    def test_summaries(self):
        merged = ep.plan_pieces(SAMPLE_EVENTS, 6, 3, 160.0, False)
        separate = ep.plan_pieces(SAMPLE_EVENTS, 6, 3, 160.0, True)
        self.assertEqual(ep.describe_summary("mp4", False, merged), "1 个 MP4 视频 · 00:42")
        self.assertEqual(ep.describe_summary("mp4", True, separate), "5 个 MP4 视频 · 每球 9 秒")
        self.assertEqual(ep.describe_summary("webp", True, separate), "5 份 WebP 动图 · 每球 9 秒")
        self.assertEqual(ep.describe_summary("motion", False, merged), "1 张 Motion Photo · 42 秒 · 待检查")
        self.assertEqual(ep.describe_summary("live", True, separate),
                         "5 组 Live Photo · 共 10 个文件 · 每球 9 秒 · 待检查")
        self.assertEqual(ep.describe_summary("mp4", False, []), "尚未选择进球")
        self.assertEqual(ep.mode_message("mp4", False), "重叠片段连在一起，按时间顺序播放。")
        self.assertEqual(ep.mode_message("mp4", True), "每球保留完整动作，重叠画面会重复。")
        self.assertEqual(ep.mode_message("motion", False), "整段可能过长，可改为每球单独。")
        self.assertEqual(ep.mode_message("live", True), "检查单球时长、封面与目标相册。")

    def test_public_photo_limits(self):
        merged = ep.plan_pieces(SAMPLE_EVENTS, 6, 3, 160.0, False)
        separate = ep.plan_pieces(SAMPLE_EVENTS, 6, 3, 160.0, True)
        check = ep.photo_check(merged)
        self.assertFalse(check["ok"])
        self.assertEqual(check["limit"], 30.0)
        self.assertEqual(check["issues"][0]["label"], "集锦")
        self.assertAlmostEqual(check["issues"][0]["duration"], 42.0)
        self.assertTrue(ep.photo_check(separate)["ok"])
        # shortening the photo-specific range brings a single clip under the limit
        longer = ep.plan_pieces([{"time": 30.0, "keep": True}], 20, 20, 100.0, True)
        self.assertEqual(ep.photo_check(longer)["issues"][0]["label"], "第 01 球")
        shorter = ep.plan_pieces([{"time": 30.0, "keep": True}], 12, 12, 100.0, True)
        self.assertTrue(ep.photo_check(shorter)["ok"])

    def test_cover_times_merged_and_separate(self):
        merged = ep.plan_pieces(SAMPLE_EVENTS, 6, 3, 160.0, False)
        kept = ep.kept_events(SAMPLE_EVENTS)
        covers = ep.cover_times_for(merged, kept, False, 6, 3, 160.0, cover_hit=1, cover_offset=0.5)
        # clips: [10,19] [62,71] [90,105] [134,143]; hit 68 lives 6s into clip 2 => 9 + 6.5
        self.assertAlmostEqual(covers[0], 15.5)
        self.assertAlmostEqual(ep.cover_source_time(merged, 0, covers[0]), 68.5)
        default = ep.cover_times_for(merged, kept, False, 6, 3, 160.0, cover_hit=0, cover_offset=0.0)
        self.assertAlmostEqual(default[0], 6.0)
        # offset is clamped to the chosen hit's own clip
        clamped = ep.cover_times_for(merged, kept, False, 6, 3, 160.0, cover_hit=1, cover_offset=-20.0)
        self.assertAlmostEqual(clamped[0], 9.02, places=2)
        separate = ep.plan_pieces(SAMPLE_EVENTS, 6, 3, 160.0, True)
        sep_covers = ep.cover_times_for(separate, kept, True, 6, 3, 160.0, cover_offset=0.5)
        self.assertEqual(len(sep_covers), 5)
        self.assertTrue(all(abs(c - 6.5) < 1e-6 for c in sep_covers))
        self.assertAlmostEqual(ep.cover_source_time(separate, 0, sep_covers[0]), 16.5)

    def test_names_and_collision_numbering(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            first = root / "周六投篮练习-集锦.jpg"
            self.assertEqual(ep.unique_audio_path(first, "live"), first)
            first.write_bytes(b"x")
            self.assertEqual(ep.unique_audio_path(first, "live"), root / "周六投篮练习-集锦 (2).jpg")
            mov = root / "周六投篮练习-集锦.mov"
            mov.write_bytes(b"y")
            self.assertEqual(ep.unique_audio_path(first, "live"), root / "周六投篮练习-集锦 (2).jpg")
            motion = ep.unique_audio_path(root / "clip.jpg", "motion")
            self.assertEqual(motion.name, "clipMP.jpg")
            self.assertEqual(ep.unique_audio_path(Path("a/b/c"), "mp4").name, "c.mp4")
            self.assertEqual(ep.unique_audio_path(Path("a/b/c.webp"), "webp").name, "c.webp")
            folder = ep.unique_folder(root, "周六投篮练习")
            folder.mkdir()
            folder2 = ep.unique_folder(root, "周六投篮练习")
            self.assertNotEqual(folder, folder2)
            self.assertTrue(folder2.name.endswith(" (2)"))
            self.assertEqual(ep.single_filenames("live", False, "S", 1), ["S-集锦.jpg", "S-集锦.mov"])
            self.assertEqual(ep.single_filenames("motion", True, "S", 3), ["进球-003MP.jpg"])
            self.assertEqual(ep.separate_item_path(folder, "live", 2).name, "进球-002.jpg")
            self.assertEqual(ep.filename_preview("mp4", True, "S", [1, 2]), "进球-001.mp4 …")
            self.assertEqual(ep.filename_preview("live", False, "S", [1]), "S-集锦.jpg + S-集锦.mov")

    def test_preflight_audio_space_and_source(self):
        events = [{"time": 3.0, "keep": True}]
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            video = make_video(root / "v.mp4", seconds=4.0)
            audio = make_tone(root / "m.wav", seconds=10.0)
            bad_dest = root / "out.mp4"
            base_kw = dict(format="mp4", separate=False, source=str(video), events=events, before=1, after=1,
                           duration=4.0, has_audio=True)
            plan = ep.build_plan(audio=audio_engine.normalize({"mode": "mix", "file": str(audio)}),
                                 dest=bad_dest, **base_kw)
            self.assertTrue(ep.preflight(plan))
            # space check uses provided free bytes and reports the gap
            with self.assertRaises(ep.ExportError) as ctx:
                ep.preflight(plan, free_bytes=1024)
            self.assertEqual(ctx.exception.code, "space")
            self.assertIn("空间不足", ctx.exception.message)
            self.assertIn("缺口", ctx.exception.message)
            # missing audio is an audio error, never a silent downgrade
            plan_missing = ep.build_plan(audio=audio_engine.normalize({"mode": "replace", "file": str(root / "no.mp3")}),
                                         dest=bad_dest, **base_kw)
            with self.assertRaises(ep.ExportError) as ctx:
                ep.preflight(plan_missing)
            self.assertEqual(ctx.exception.code, "audio")
            self.assertIn("音频文件不存在", ctx.exception.message)
            # start beyond the file length is reported before encoding
            plan_late = ep.build_plan(audio=audio_engine.normalize({"mode": "replace", "file": str(audio), "start": 50}),
                                      dest=bad_dest, **base_kw)
            with self.assertRaises(ep.ExportError) as ctx:
                ep.preflight(plan_late)
            self.assertEqual(ctx.exception.code, "audio")
            self.assertIn("音频起点", ctx.exception.message)
            # webp does not estimate space and ignores audio
            plan_webp = ep.build_plan(format="webp", separate=False, source=str(video), events=events,
                                      before=1, after=1, duration=4.0, has_audio=True,
                                      audio=audio_engine.normalize({"mode": "replace", "file": str(root / "no.mp3")}),
                                      dest=root / "out.webp")
            self.assertTrue(ep.preflight(plan_webp, free_bytes=0))
            self.assertIsNone(ep.estimate_bytes(plan_webp))
            # missing source
            plan_src = ep.build_plan(audio=audio_engine.default_audio(), dest=bad_dest,
                                     **{**base_kw, "source": str(root / "missing.mp4")})
            with self.assertRaises(ep.ExportError) as ctx:
                ep.preflight(plan_src)
            self.assertEqual(ctx.exception.code, "input")


class BatchExportTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.tmp = tempfile.TemporaryDirectory()
        cls.root = Path(cls.tmp.name)
        cls.video = make_video(cls.root / "source.mp4", seconds=6.0, tone=440)
        cls.tone = make_tone(cls.root / "music.wav", seconds=20.0, tone=1320)
        cls.events = [{"time": 2.0, "keep": True}, {"time": 4.8, "keep": True, "manual": True}]

    @classmethod
    def tearDownClass(cls):
        cls.tmp.cleanup()

    def test_separate_mix_export_writes_both_with_custom_audio(self):
        folder = self.root / "sep-mix"
        plan = ep.build_plan(format="mp4", separate=True, source=str(self.video), events=self.events,
                             before=1, after=1, duration=6.0, has_audio=True,
                             audio=audio_engine.normalize({"mode": "mix", "file": str(self.tone), "start": 0.5,
                                                           "orig_volume": 60, "audio_volume": 90}),
                             folder=folder, stem="source")
        self.assertTrue(ep.preflight(plan))
        self.assertEqual(ep.photo_check([])["ok"], True)
        report = ep.run_export(plan)
        self.assertEqual(report["done"], 2)
        self.assertEqual(report["failed"], 0)
        self.assertEqual(report["pending"], 0)
        self.assertFalse(report["cancelled"])
        for i in (1, 2):
            clip = folder / f"进球-{i:03d}.mp4"
            self.assertTrue(clip.is_file())
            info = json.loads(run(["ffprobe", "-v", "error", "-show_streams", "-show_format", "-of", "json",
                                   str(clip)]).stdout)
            self.assertAlmostEqual(float(info["format"]["duration"]), 2.0, delta=0.2)
            self.assertGreater(band_volume(clip, 440), -40)
            self.assertGreater(band_volume(clip, 1320), -40)
        self.assertEqual(ep.filename_preview("mp4", True, "source", [{"clips": [(0, 2)]}] * 2), "进球-001.mp4 …")

    def test_partial_failure_keeps_success_and_retry_uses_original_numbers(self):
        folder = self.root / "retry"
        plan = ep.build_plan(format="mp4", separate=True, source=str(self.video), events=self.events,
                             before=1, after=1, duration=6.0, has_audio=True,
                             audio=audio_engine.default_audio(), folder=folder, stem="source")
        original = ep.media.export
        calls = {"n": 0}

        def flaky(*args, **kwargs):
            calls["n"] += 1
            if calls["n"] == 2:
                raise RuntimeError("模拟第 2 球写入失败")
            return original(*args, **kwargs)

        ep.media.export = flaky
        try:
            report = ep.run_export(plan)
        finally:
            ep.media.export = original
        self.assertEqual((report["done"], report["failed"], report["pending"]), (1, 1, 0))
        self.assertEqual([it["status"] for it in report["items"]], ["done", "failed"])
        self.assertIn("模拟第 2 球写入失败", report["items"][1]["error"])
        self.assertTrue((folder / "进球-001.mp4").is_file())
        self.assertFalse((folder / "进球-002.mp4").exists(), "failed item must be cleaned up")
        self.assertEqual(ep.retry_indices(report), [1])
        retry = ep.run_export(plan, only_indices=ep.retry_indices(report), previous=report)
        self.assertEqual((retry["done"], retry["failed"], retry["pending"]), (2, 0, 0))
        self.assertTrue((folder / "进球-001.mp4").is_file())
        self.assertTrue((folder / "进球-002.mp4").is_file())
        self.assertEqual(retry["items"][1]["names"], ["进球-002.mp4"])

    def test_cancel_stops_current_item_and_marks_rest_pending(self):
        folder = self.root / "cancel"
        plan = ep.build_plan(format="mp4", separate=True, source=str(self.video), events=self.events,
                             before=1, after=1, duration=6.0, has_audio=True,
                             audio=audio_engine.default_audio(), folder=folder, stem="source")
        cancel = threading.Event()
        seen = []

        def progress(overall, text, done, number, count):
            seen.append((overall, done, number, count))
            if overall > 0.0:
                cancel.set()

        report = ep.run_export(plan, progress=progress, cancel=cancel)
        self.assertTrue(report["cancelled"])
        self.assertEqual((report["done"], report["failed"], report["pending"]), (0, 0, 2))
        self.assertTrue(seen)
        if folder.exists():
            self.assertEqual(list(folder.glob("*.mp4")), [], "cancelled partial output must be removed")

    def test_merged_mp4_replace_custom_audio(self):
        dest = self.root / "merged.mp4"
        plan = ep.build_plan(format="mp4", separate=False, source=str(self.video), events=self.events,
                             before=1, after=1, duration=6.0, has_audio=True,
                             audio=audio_engine.normalize({"mode": "replace", "file": str(self.tone),
                                                           "audio_volume": 100, "fade_out": True}),
                             dest=dest, stem="source")
        report = ep.run_export(plan)
        self.assertEqual(report["done"], 1)
        # ranges [1,3] and [3.8,5.8] -> 4.0 s merged
        info = json.loads(run(["ffprobe", "-v", "error", "-show_streams", "-show_format", "-of", "json",
                               str(dest)]).stdout)
        self.assertAlmostEqual(float(info["format"]["duration"]), 4.0, delta=0.25)
        self.assertGreater(band_volume(dest, 1320), -40)
        self.assertLess(band_volume(dest, 440), -42)

    def test_live_and_motion_keep_custom_audio_and_cover(self):
        root = self.root / "dynamic"
        root.mkdir(exist_ok=True)
        cfg = audio_engine.normalize({"mode": "replace", "file": str(self.tone), "start": 1.0,
                                      "audio_volume": 100, "fade_out": True})
        events = [{"time": 2.5, "keep": True}]
        # Live Photo: jpg + mov pair, MOV carries the replaced custom audio
        live = ep.build_plan(format="live", separate=False, source=str(self.video), events=events,
                             before=1, after=1, duration=6.0, has_audio=True, audio=cfg,
                             dest=root / "live.jpg", cover_times_list=[1.2], stem="source")
        report = ep.run_export(live)
        self.assertEqual(report["done"], 1, report)
        jpg, mov = dynamic_photo.live_pair_paths(root / "live.jpg")
        self.assertTrue(jpg.is_file() and mov.is_file())
        info = json.loads(run(["ffprobe", "-v", "error", "-show_streams", "-show_format", "-of", "json",
                               str(mov)]).stdout)
        self.assertTrue(any(s["codec_type"] == "audio" for s in info["streams"]))
        self.assertGreater(band_volume(mov, 1320), -40)
        # Motion Photo: JPEG with embedded MP4 carrying the replaced custom audio
        motion_dest = ep.unique_audio_path(root / "motion.jpg", "motion")
        motion = ep.build_plan(format="motion", separate=False, source=str(self.video), events=events,
                               before=1, after=1, duration=6.0, has_audio=True, audio=cfg,
                               dest=motion_dest, cover_times_list=[0.8], stem="source")
        report = ep.run_export(motion)
        self.assertEqual(report["done"], 1, report)
        self.assertTrue(motion_dest.is_file())
        facts = dynamic_photo.inspect_motion_photo(motion_dest)
        data = motion_dest.read_bytes()
        embedded = root / "embedded.mp4"
        embedded.write_bytes(data[facts["video_offset"]:])
        emb_info = json.loads(run(["ffprobe", "-v", "error", "-show_streams", "-of", "json",
                                   str(embedded)]).stdout)
        self.assertTrue(any(s["codec_type"] == "audio" for s in emb_info["streams"]))
        self.assertGreater(band_volume(embedded, 1320), -40)

    def test_live_photo_pair_failure_rolls_back_both(self):
        folder = self.root / "live-fail"
        events = [{"time": 2.0, "keep": True}, {"time": 4.8, "keep": True}]
        plan = ep.build_plan(format="live", separate=True, source=str(self.video), events=events,
                             before=1, after=1, duration=6.0, has_audio=True,
                             audio=audio_engine.default_audio(), folder=folder, stem="source")
        original = ep.dynamic_photo.export_live_photo
        calls = {"n": 0}

        def flaky(source, dest, ranges, progress, **kw):
            calls["n"] += 1
            if calls["n"] == 2:
                Path(dest).with_suffix(".mov").write_bytes(b"partial")
                raise RuntimeError("磁盘写入失败")
            return original(source, dest, ranges, progress, **kw)

        ep.dynamic_photo.export_live_photo = flaky
        try:
            report = ep.run_export(plan)
        finally:
            ep.dynamic_photo.export_live_photo = original
        self.assertEqual((report["done"], report["failed"]), (1, 1))
        self.assertTrue((folder / "进球-001.jpg").is_file() and (folder / "进球-001.mov").is_file())
        self.assertFalse((folder / "进球-002.jpg").exists())
        self.assertFalse((folder / "进球-002.mov").exists(), "pair must roll back together")
        self.assertEqual(ep.retry_indices(report), [1])


if __name__ == "__main__":
    unittest.main()
