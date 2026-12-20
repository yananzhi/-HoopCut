"""End-to-end checks for Live Photo and Motion Photo export (requires ffmpeg/ffprobe on PATH).

Run from the repository root:
    python -m unittest tests.test_dynamic_media -v
"""
import json
import re
import struct
import subprocess
import tempfile
import unittest
from pathlib import Path

import dynamic_photo


def run(cmd, **kwargs):
    return subprocess.run(cmd, capture_output=True, **kwargs)


def make_sample(directory: Path) -> Path:
    """Create a tiny H.264 + AAC clip so no private sample media is needed."""
    video = directory / "sample.mp4"
    result = run([
        "ffmpeg", "-hide_banner", "-loglevel", "error", "-y",
        "-f", "lavfi", "-i", "testsrc=size=160x90:rate=15",
        "-f", "lavfi", "-i", "sine=frequency=440:sample_rate=48000",
        "-t", "1.4", "-c:v", "libx264", "-preset", "ultrafast", "-pix_fmt", "yuv420p",
        "-c:a", "aac", "-b:a", "96k", "-ac", "2", "-shortest", str(video),
    ])
    if result.returncode:
        raise RuntimeError(result.stderr.decode("utf-8", "replace"))
    return video


def probe(path: Path, data=None):
    target = str(path) if data is None else "-"
    result = run(["ffprobe", "-v", "error", "-show_streams", "-show_format", "-of", "json", target],
                 input=data)
    if result.returncode:
        raise AssertionError(result.stderr.decode("utf-8", "replace"))
    return json.loads(result.stdout)


def fp_mediainfo(path: Path) -> dict:
    """Return simple stream facts using ffprobe JSON."""
    info = probe(path)
    streams = info["streams"]
    return {
        "video": [s for s in streams if s["codec_type"] == "video"],
        "audio": [s for s in streams if s["codec_type"] == "audio"],
        "data": [s for s in streams if s["codec_type"] == "data"],
        "duration": float(info["format"]["duration"]),
    }


class DynamicPathTests(unittest.TestCase):
    def test_live_pair_paths_share_stem(self):
        with tempfile.TemporaryDirectory() as folder:
            root = Path(folder)
            jpg, mov = dynamic_photo.live_pair_paths(root / "集锦.jpg")
            self.assertEqual(jpg.name, "集锦.jpg")
            self.assertEqual(mov.name, "集锦.mov")
            self.assertEqual(jpg.parent, mov.parent)
            jpg2, mov2 = dynamic_photo.live_pair_paths(root / "集锦.mov")
            self.assertEqual((jpg2.name, mov2.name), ("集锦.jpg", "集锦.mov"))

    def test_motion_photo_name_ends_with_mp(self):
        with tempfile.TemporaryDirectory() as folder:
            root = Path(folder)
            self.assertEqual(dynamic_photo.motion_photo_path(root / "集锦.jpg").name, "集锦MP.jpg")
            self.assertEqual(dynamic_photo.motion_photo_path(root / "集锦MP.jpg").name, "集锦MP.jpg")
            self.assertEqual(dynamic_photo.motion_photo_path(root / "集锦").name, "集锦MP.jpg")
            regex = re.compile(r"^([^\s/\\][^/\\]*MP)\.(JPG|jpg|JPEG|jpeg)$")
            self.assertRegex(dynamic_photo.motion_photo_path(root / "集锦.jpg").name, regex)


class DynamicExportTests(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.root = Path(self.tmp.name)
        self.source = make_sample(self.root)

    def tearDown(self):
        self.tmp.cleanup()

    def test_live_photo_single_and_merged_keep_audio_and_metadata(self):
        for label, ranges in (("single", [(0.1, 1.1)]), ("merged", [(0.0, 0.5), (0.7, 1.2)])):
            jpg, mov = dynamic_photo.live_pair_paths(self.root / f"{label}.jpg")
            dynamic_photo.export_live_photo(str(self.source), str(jpg), ranges, lambda *_: None)
            self.assertTrue(jpg.is_file() and mov.is_file())
            self.assertEqual(jpg.read_bytes()[:2], b"\xff\xd8")
            # UUID appears identically in the JPEG MakerNote payload and MOV metadata.
            uuid_re = re.compile(rb"[0-9A-F]{8}-[0-9A-F]{4}-[0-9A-F]{4}-[0-9A-F]{4}-[0-9A-F]{12}")
            jpg_uuids = set(uuid_re.findall(jpg.read_bytes()))
            mov_uuids = set(uuid_re.findall(mov.read_bytes()))
            self.assertEqual(len(jpg_uuids), 1)
            self.assertEqual(jpg_uuids, mov_uuids)
            mov_bytes = mov.read_bytes()
            self.assertIn(b"com.apple.quicktime.content.identifier", mov_bytes)
            self.assertIn(b"com.apple.quicktime.still-image-time", mov_bytes)
            self.assertIn(b"mebx", mov_bytes)
            info = fp_mediainfo(mov)
            self.assertEqual(info["video"][0]["codec_name"], "h264")
            self.assertEqual(info["audio"][0]["codec_name"], "aac")
            self.assertEqual(info["data"][0]["codec_tag_string"], "mebx")
            self.assertEqual(info["data"][0]["nb_frames"], "1")
            packet = run(["ffprobe", "-v", "error", "-select_streams", "d", "-show_entries",
                          "packet=pts_time", "-of", "csv=p=0", str(mov)])
            self.assertEqual(packet.stdout.decode().strip().count("\n"), 0)
            still_pts = float(packet.stdout.decode().strip())
            # Single clip -> midpoint; merged clip -> midpoint of the first clip (never the fade-to-black boundary).
            expected_still = ((ranges[0][1] - ranges[0][0]) / 2.0 if len(ranges) > 1
                              else info["duration"] / 2.0)
            self.assertAlmostEqual(still_pts, expected_still, delta=0.08)
            decoded = run(["ffmpeg", "-v", "error", "-xerror", "-i", str(mov),
                           "-map", "0:v:0", "-map", "0:a:0", "-f", "null", "-"])
            self.assertEqual(decoded.returncode, 0, decoded.stderr.decode("utf-8", "replace"))

    def test_motion_photo_single_and_merged_are_valid_jpeg_with_mp4_audio(self):
        for label, ranges in (("single", [(0.1, 1.1)]), ("merged", [(0.0, 0.5), (0.7, 1.2)])):
            dest = dynamic_photo.motion_photo_path(self.root / f"{label}.jpg")
            dynamic_photo.export_motion_photo(str(self.source), str(dest), ranges, lambda *_: None)
            self.assertEqual(dest.name, f"{label}MP.jpg")
            data = dest.read_bytes()
            self.assertEqual(data[:2], b"\xff\xd8")
            info = dynamic_photo.inspect_motion_photo(dest)
            self.assertEqual(info["version"], 1)
            self.assertGreater(info["video_offset"], 0)
            self.assertGreater(info["presentation_timestamp_us"], 0)
            # XMP in the JPEG prefix must be readable by ElementTree and use the exact namespaces.
            packet = dynamic_photo.extract_standard_xmp(data[:info["video_offset"]])
            self.assertIn(b"http://ns.google.com/photos/1.0/camera/", packet)
            self.assertIn(b"http://ns.google.com/photos/1.0/container/", packet)
            self.assertIn(b'Semantic="MotionPhoto"', packet)
            self.assertIn(f'Length="{info["video_length"]}"'.encode(), packet)
            video = data[info["video_offset"]:]
            self.assertEqual(video[4:8], b"ftyp")
            embedded = probe(dest, data=video)
            codecs = [s["codec_name"] for s in embedded["streams"] if s["codec_type"] == "audio"]
            self.assertEqual(codecs, ["aac"])
            video_codecs = [s["codec_name"] for s in embedded["streams"] if s["codec_type"] == "video"]
            self.assertEqual(video_codecs, ["h264"])
            decoded = run(["ffmpeg", "-v", "error", "-xerror", "-i", "-", "-map", "0:v:0",
                           "-map", "0:a:0", "-f", "null", "-"], input=video)
            self.assertEqual(decoded.returncode, 0, decoded.stderr.decode("utf-8", "replace"))

    def test_live_photo_refuses_to_overwrite_source_video(self):
        source = self.root / "clip.mov"
        original = self.source.read_bytes()
        source.write_bytes(original)
        with self.assertRaises(ValueError):
            dynamic_photo.export_live_photo(str(source), str(self.root / "clip.jpg"),
                                            [(0.0, 0.5)], lambda *_: None)
        self.assertEqual(source.read_bytes(), original)


if __name__ == "__main__":
    unittest.main()
