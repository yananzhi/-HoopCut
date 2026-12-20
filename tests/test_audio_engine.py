"""Unit and FFmpeg integration tests for custom audio (Windows export pipeline)."""
import json
import subprocess
import tempfile
import unittest
from pathlib import Path

import audio_engine as ae


def run(cmd, **kw):
    result = subprocess.run(cmd, capture_output=True, stdin=subprocess.DEVNULL, **kw)
    if result.returncode:
        raise RuntimeError(result.stderr.decode("utf-8", "replace")[-800:])
    return result


def make_video(path, seconds=4.0, tone=440, size="160x90"):
    run(["ffmpeg", "-hide_banner", "-v", "error", "-y",
         "-f", "lavfi", "-i", f"testsrc=size={size}:rate=15",
         "-f", "lavfi", "-i", f"sine=frequency={tone}:sample_rate=48000",
         "-t", f"{seconds}", "-c:v", "libx264", "-preset", "ultrafast", "-pix_fmt", "yuv420p",
         "-c:a", "aac", "-b:a", "128k", "-ac", "2", "-shortest", str(path)])
    return path


def make_tone(path, seconds=6.0, tone=1320, fmt="wav"):
    codec = ["-c:a", "pcm_s16le"] if fmt == "wav" else ["-c:a", "aac", "-b:a", "128k"]
    run(["ffmpeg", "-hide_banner", "-v", "error", "-y", "-f", "lavfi",
         "-i", f"sine=frequency={tone}:sample_rate=44100", "-t", f"{seconds}", *codec, str(path)])
    return path


def probe(path):
    result = run(["ffprobe", "-v", "error", "-show_streams", "-show_format", "-of", "json", str(path)])
    return json.loads(result.stdout)


def band_volume(path, filter_expr, ss=None, dur=None):
    cmd = ["ffmpeg", "-hide_banner", "-nostdin"]
    if ss is not None:
        cmd += ["-ss", f"{ss}", "-t", f"{dur}"]
    cmd += ["-i", str(path), "-vn", "-af", f"{filter_expr},volumedetect", "-f", "null", "-"]
    result = subprocess.run(cmd, capture_output=True, stdin=subprocess.DEVNULL)
    text = result.stderr.decode("utf-8", "replace")
    for line in text.splitlines():
        if "mean_volume:" in line:
            return float(line.split("mean_volume:")[1].split("dB")[0])
    return -120.0


class CoverageTests(unittest.TestCase):
    def test_normalize_clamps_and_derives_loop(self):
        cfg = ae.normalize({"mode": "mix", "file": "a.mp3", "start": -3, "orig_volume": 300,
                            "audio_volume": -5, "kind": "voice", "loop": True, "per_hit_sync": "x"})
        self.assertEqual(cfg["mode"], "mix")
        self.assertEqual(cfg["start"], 0.0)
        self.assertEqual(cfg["orig_volume"], 100)
        self.assertEqual(cfg["audio_volume"], 0)
        self.assertFalse(cfg["loop"], "voice-over must never loop")
        self.assertEqual(cfg["per_hit_sync"], "restart")
        self.assertEqual(ae.normalize(None), ae.default_audio())

    def test_merged_short_audio_keeps_tail_gap(self):
        cfg = ae.normalize({"mode": "replace", "file": "a.wav", "start": 1.0, "fade_out": True})
        plan = ae.plan_piece(cfg, {"layout": "merged", "duration": 9.0}, 4.0, True)
        self.assertTrue(plan["active"])
        self.assertAlmostEqual(plan["take"], 3.0)
        self.assertAlmostEqual(plan["gap_trailing"], 6.0)
        self.assertAlmostEqual(plan["fade"], 0.8)
        self.assertAlmostEqual(plan["fade_start"], 2.2)

    def test_music_loop_fills_piece(self):
        cfg = ae.normalize({"mode": "mix", "file": "a.wav", "start": 1.0, "end": 2.5,
                            "loop": True, "kind": "music"})
        plan = ae.plan_piece(cfg, {"layout": "merged", "duration": 9.0}, 4.0, True)
        self.assertTrue(plan["looped"])
        self.assertAlmostEqual(plan["take"], 9.0)
        self.assertAlmostEqual(plan["gap_trailing"], 0.0)

    def test_voice_loop_flag_ignored(self):
        cfg = ae.normalize({"mode": "mix", "file": "a.wav", "start": 1.0, "loop": True, "kind": "voice"})
        plan = ae.plan_piece(cfg, {"layout": "merged", "duration": 9.0}, 4.0, True)
        self.assertFalse(plan["looped"])
        self.assertAlmostEqual(plan["take"], 3.0)

    def test_start_beyond_audio_raises(self):
        cfg = ae.normalize({"mode": "replace", "file": "a.wav", "start": 5.0})
        with self.assertRaises(ae.AudioError):
            ae.plan_piece(cfg, {"layout": "merged", "duration": 9.0}, 4.0, True)

    def test_per_hit_source_sync_leading_and_trailing_gaps(self):
        # sync point: source 10s == audio 10s; clip [8, 13] -> coverage video 2..5, audio 10..13
        # source 10s aligns with audio 0s; clip [8, 13] begins 2s before the audio exists
        cfg = ae.normalize({"mode": "mix", "file": "a.wav", "start": 0.0, "per_hit_sync": "source",
                            "sync_source": 10.0})
        plan = ae.plan_piece(cfg, {"layout": "per_hit", "source_start": 8.0, "duration": 5.0}, 20.0, True)
        self.assertTrue(plan["source_sync"])
        self.assertAlmostEqual(plan["gap_leading"], 2.0)
        self.assertAlmostEqual(plan["take"], 3.0)
        self.assertAlmostEqual(plan["gap_trailing"], 0.0)
        self.assertAlmostEqual(plan["audio_start"], 0.0)
        self.assertAlmostEqual(plan["audio_end"], 3.0)
        plan2 = ae.plan_piece(cfg, {"layout": "per_hit", "source_start": 12.0, "duration": 4.0}, 20.0, True)
        self.assertAlmostEqual(plan2["gap_leading"], 0.0)
        self.assertAlmostEqual(plan2["audio_start"], 2.0)
        self.assertAlmostEqual(plan2["take"], 4.0)
        # clip [8, 10] ends exactly at the sync point; audio 0..2 maps to video 2..4 of [8, 12]
        plan3 = ae.plan_piece(cfg, {"layout": "per_hit", "source_start": 8.0, "duration": 4.0}, 1.0, True)
        self.assertAlmostEqual(plan3["gap_leading"], 2.0)
        self.assertAlmostEqual(plan3["take"], 1.0)
        self.assertAlmostEqual(plan3["gap_trailing"], 1.0)

    def test_per_hit_source_sync_no_overlap_raises(self):
        cfg = ae.normalize({"mode": "replace", "file": "a.wav", "start": 0.0, "per_hit_sync": "source",
                            "sync_source": 0.0})
        with self.assertRaises(ae.AudioError):
            ae.plan_piece(cfg, {"layout": "per_hit", "source_start": 15.0, "duration": 5.0}, 10.0, True)

    def test_silent_original_makes_mix_effective_replace(self):
        cfg = ae.normalize({"mode": "mix", "file": "a.wav"})
        plan = ae.plan_piece(cfg, {"layout": "merged", "duration": 4.0}, 10.0, False)
        self.assertEqual(plan["effective_mode"], "replace")

    def test_coverage_warnings(self):
        cfg = ae.normalize({"mode": "replace", "file": "a.wav", "start": 0, "kind": "music"})
        notes = ae.coverage_warnings(cfg, [(0.0, 9.0)], 4.0, True, False)
        self.assertTrue(any("不自动循环" in n for n in notes))
        cfg["loop"] = True
        notes = ae.coverage_warnings(cfg, [(0.0, 9.0)], 4.0, True, False)
        self.assertTrue(any("循环" in n for n in notes))
        cfg2 = ae.normalize({"mode": "replace", "file": "a.wav", "start": 0.0, "per_hit_sync": "source",
                             "sync_source": 3.0})
        notes = ae.coverage_warnings(cfg2, [(0.0, 2.0), (12.0, 13.5)], 10.0, True, True)
        self.assertTrue(any("第 1 球完全无配音" in n for n in notes), notes)
        self.assertTrue(any("第 2 球结尾 0.5 秒无配音" in n for n in notes), notes)


class FfmpegAudioTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.tmp = tempfile.TemporaryDirectory()
        cls.root = Path(cls.tmp.name)
        cls.video = make_video(cls.root / "base.mp4", seconds=4.0, tone=440)
        cls.tone = make_tone(cls.root / "music.wav", seconds=5.0, tone=1320)
        cls.info = ae.probe_audio(str(cls.tone))
        cls.peaks = ae.waveform_peaks(str(cls.tone), 48)

    @classmethod
    def tearDownClass(cls):
        cls.tmp.cleanup()

    def copy_video(self, name):
        target = self.root / name
        target.write_bytes(self.video.read_bytes())
        return target

    def test_probe_and_waveform(self):
        self.assertAlmostEqual(self.info["duration"], 5.0, delta=0.05)
        self.assertEqual(len(self.peaks), 48)
        self.assertGreater(max(self.peaks), 0.8)

    def test_mix_keeps_original_and_adds_custom(self):
        out = self.copy_video("mix.mp4")
        cfg = ae.normalize({"mode": "mix", "file": str(self.tone), "start": 1.0,
                            "orig_volume": 60, "audio_volume": 80})
        self.assertTrue(ae.apply_audio_to_mp4(out, cfg, {"layout": "merged", "duration": 4.0,
                                                        "source_start": 0.0}, True))
        info = probe(out)
        audio = [s for s in info["streams"] if s["codec_type"] == "audio"]
        self.assertEqual(len(audio), 1)
        self.assertEqual(audio[0]["codec_name"], "aac")
        self.assertAlmostEqual(float(info["format"]["duration"]), 4.0, delta=0.15)
        self.assertGreater(band_volume(out, "bandpass=f=440:width_type=h:w=100"), -40, "original 440 Hz should remain")
        self.assertGreater(band_volume(out, "bandpass=f=1320:width_type=h:w=140"), -40, "imported 1320 Hz should be present")

    def test_replace_drops_original(self):
        out = self.copy_video("replace.mp4")
        cfg = ae.normalize({"mode": "replace", "file": str(self.tone), "start": 0.0,
                            "audio_volume": 100, "fade_out": False})
        ae.apply_audio_to_mp4(out, cfg, {"layout": "merged", "duration": 4.0}, True)
        base440 = band_volume(self.video, "bandpass=f=440:width_type=h:w=100")
        base1320 = band_volume(self.video, "bandpass=f=1320:width_type=h:w=140")
        rep440 = band_volume(out, "bandpass=f=440:width_type=h:w=100")
        rep1320 = band_volume(out, "bandpass=f=1320:width_type=h:w=140")
        self.assertGreater(rep1320, base1320 + 15, "imported tone should replace the original")
        self.assertLess(rep440, base440 - 15, "original audio must be gone")

    def test_original_mode_does_not_rewrite(self):
        out = self.copy_video("orig.mp4")
        before = out.read_bytes()
        self.assertFalse(ae.apply_audio_to_mp4(out, ae.default_audio(), {"layout": "merged", "duration": 4.0}, True))
        self.assertEqual(before, out.read_bytes())

    def test_replace_short_audio_fades_and_silences_tail(self):
        out = self.copy_video("short.mp4")
        cfg = ae.normalize({"mode": "replace", "file": str(self.tone), "start": 3.5,
                            "audio_volume": 100, "fade_out": True})
        ae.apply_audio_to_mp4(out, cfg, {"layout": "merged", "duration": 4.0}, True)
        self.assertGreater(band_volume(out, "bandpass=f=1320:width_type=h:w=140", ss=0.1, dur=0.5), -45)
        self.assertLess(band_volume(out, "bandpass=f=1320:width_type=h:w=140", ss=2.2, dur=1.0), -80)

    def test_mix_short_audio_keeps_original_tail(self):
        out = self.copy_video("mixshort.mp4")
        cfg = ae.normalize({"mode": "mix", "file": str(self.tone), "start": 3.5,
                            "orig_volume": 100, "audio_volume": 100, "fade_out": True})
        ae.apply_audio_to_mp4(out, cfg, {"layout": "merged", "duration": 4.0}, True)
        self.assertGreater(band_volume(out, "bandpass=f=440:width_type=h:w=100", ss=2.2, dur=1.0), -45)

    def test_loop_covers_full_piece(self):
        out = self.copy_video("loop.mp4")
        cfg = ae.normalize({"mode": "replace", "file": str(self.tone), "start": 1.0, "end": 2.5,
                            "loop": True, "audio_volume": 100, "fade_out": False})
        ae.apply_audio_to_mp4(out, cfg, {"layout": "merged", "duration": 4.0}, True)
        self.assertGreater(band_volume(out, "bandpass=f=1320:width_type=h:w=140", ss=3.0, dur=0.8), -45)

    def test_no_loop_leaves_tail_silent(self):
        out = self.copy_video("noloop.mp4")
        cfg = ae.normalize({"mode": "replace", "file": str(self.tone), "start": 1.0, "end": 2.5,
                            "loop": True, "kind": "voice", "audio_volume": 100, "fade_out": False})
        ae.apply_audio_to_mp4(out, cfg, {"layout": "merged", "duration": 4.0}, True)
        self.assertGreater(band_volume(out, "bandpass=f=1320:width_type=h:w=140", ss=0.1, dur=1.0), -45)
        self.assertLess(band_volume(out, "bandpass=f=1320:width_type=h:w=140", ss=2.0, dur=1.8), -80)

    def test_per_hit_source_sync_takes_shifted_slice(self):
        out = self.copy_video("sync.mp4")
        cfg = ae.normalize({"mode": "replace", "file": str(self.tone), "start": 0.0,
                            "audio_volume": 100, "fade_out": False, "per_hit_sync": "source",
                            "sync_source": 2.0})
        ae.apply_audio_to_mp4(out, cfg, {"layout": "per_hit", "source_start": 2.5, "duration": 4.0}, True)
        info = probe(out)
        self.assertAlmostEqual(float(info["format"]["duration"]), 4.0, delta=0.15)
        self.assertGreater(band_volume(out, "bandpass=f=1320:width_type=h:w=140"), -45)

    def test_silent_source_adds_audio(self):
        silent = make_video(self.root / "silent.mp4", seconds=3.0)
        stripped = self.root / "silent_noaudio.mp4"
        run(["ffmpeg", "-hide_banner", "-v", "error", "-y", "-i", str(silent), "-an", "-c:v", "copy", str(stripped)])
        out = self.root / "silent_out.mp4"
        out.write_bytes(stripped.read_bytes())
        cfg = ae.normalize({"mode": "mix", "file": str(self.tone), "audio_volume": 90})
        ae.apply_audio_to_mp4(out, cfg, {"layout": "merged", "duration": 3.0}, False)
        info = probe(out)
        self.assertEqual(len([s for s in info["streams"] if s["codec_type"] == "audio"]), 1)
        self.assertGreater(band_volume(out, "bandpass=f=1320:width_type=h:w=140"), -45)

    def test_audition_matches_mix_and_duration(self):
        out = self.root / "audition.m4a"
        cfg = ae.normalize({"mode": "mix", "file": str(self.tone), "start": 0.5,
                            "orig_volume": 50, "audio_volume": 90})
        clips = [(0.0, 1.5), (2.5, 4.0)]
        piece = {"layout": "merged", "duration": 3.0, "source_start": 0.0}
        ae.render_audition(cfg, piece, str(self.video), clips, True, out)
        info = probe(out)
        self.assertAlmostEqual(float(info["format"]["duration"]), 3.0, delta=0.2)
        self.assertGreater(band_volume(out, "bandpass=f=440:width_type=h:w=100"), -50)
        self.assertGreater(band_volume(out, "bandpass=f=1320:width_type=h:w=140"), -45)

    def test_audition_without_original_raises(self):
        with self.assertRaises(ae.AudioError):
            ae.render_audition(ae.default_audio(), {"layout": "merged", "duration": 3.0}, str(self.video),
                               [(0.0, 3.0)], False, self.root / "none.m4a")

    def test_limiter_keeps_peak_below_full_scale(self):
        loud = make_tone(self.root / "loud.wav", seconds=1.2, tone=220)
        out = self.copy_video("limit.mp4")
        cfg = ae.normalize({"mode": "mix", "file": str(loud), "orig_volume": 100, "audio_volume": 100,
                            "fade_out": False})
        ae.apply_audio_to_mp4(out, cfg, {"layout": "merged", "duration": 1.2}, True)
        cmd = ["ffmpeg", "-hide_banner", "-nostdin", "-i", str(out), "-vn", "-af", "volumedetect", "-f", "null", "-"]
        text = subprocess.run(cmd, capture_output=True, stdin=subprocess.DEVNULL).stderr.decode("utf-8", "replace")
        peak = None
        for line in text.splitlines():
            if "max_volume:" in line:
                peak = float(line.split("max_volume:")[1].split("dB")[0])
        self.assertIsNotNone(peak)
        self.assertLessEqual(peak, -0.2, "alimiter must prevent clipping")


if __name__ == "__main__":
    unittest.main()
