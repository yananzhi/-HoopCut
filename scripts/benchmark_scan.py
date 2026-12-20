"""Benchmark vision.detect() using local fixtures or --sample videos.

By default this concatenates the local .dev/samples fixtures into two ~2-minute
long samples under .dev/bench/ and runs them in auto mode. Use --sample to
benchmark other videos instead.

Examples (from repository root):
    .venv/Scripts/python.exe scripts/benchmark_scan.py
    .venv/Scripts/python.exe scripts/benchmark_scan.py --repeat 3 --mode auto
    .venv/Scripts/python.exe scripts/benchmark_scan.py --sample .dev/samples/vid29.mp4
    .venv/Scripts/python.exe scripts/benchmark_scan.py --out .dev/scan_result.json
"""
from __future__ import annotations

import argparse
import datetime as dt
import importlib.metadata
import json
import os
import platform
import shutil
import statistics
import subprocess
import sys
import time
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
sys.path.insert(0, str(ROOT))

import media
import vision

FIXTURES = {
    "long_landscape": {
        "source": ROOT / ".dev" / "samples" / "three_score_two_miss.mp4",
        "loops": 10,
        "description": "2-minute 960x540 30fps landscape (10x three_score_two_miss)",
    },
    "long_portrait": {
        "source": ROOT / ".dev" / "samples" / "vid29.mp4",
        "loops": 4,
        "description": "2-minute 720x1280 ~29.97fps portrait (4x vid29)",
    },
}


def ffmpeg():
    local = ROOT / ".dev" / "ffmpeg" / "bin" / "ffmpeg.exe"
    if local.is_file():
        return str(local)
    found = shutil.which("ffmpeg")
    if not found:
        raise SystemExit("找不到 ffmpeg，无法生成基准长样片；可运行 scripts/prepare_ffmpeg.py。")
    return found


def ensure_fixture(name):
    spec = FIXTURES[name]
    target = ROOT / ".dev" / "bench" / f"{name}.mp4"
    if target.is_file() and target.stat().st_size > 0:
        return target
    source = spec["source"]
    if not source.is_file():
        raise SystemExit(
            f"缺少基准源样片 {source}（本地样本目录 .dev/samples 被 .gitignore 忽略），"
            "请准备后再运行，或用 --sample 指定视频。"
        )
    target.parent.mkdir(parents=True, exist_ok=True)
    listing = target.with_suffix(".concat.txt")
    listing.write_text(
        "".join(f"file '{source.as_posix()}'\n" for _ in range(spec["loops"])),
        encoding="utf8",
    )
    print(f"生成基准样片 {name} ({spec['description']}) ...", flush=True)
    try:
        subprocess.run(
            [ffmpeg(), "-hide_banner", "-v", "error", "-y", "-f", "concat",
             "-safe", "0", "-i", str(listing), "-c", "copy", str(target)],
            check=True,
        )
    finally:
        listing.unlink(missing_ok=True)
    return target


def package_version(name):
    try:
        return importlib.metadata.version(name)
    except importlib.metadata.PackageNotFoundError:
        return None


def environment():
    try:
        commit = subprocess.check_output(
            ["git", "rev-parse", "--short", "HEAD"], cwd=ROOT, text=True
        ).strip()
    except Exception:
        commit = None
    return {
        "commit": commit,
        "python": platform.python_version(),
        "platform": platform.platform(),
        "machine": platform.machine(),
        "cpu_count": os.cpu_count(),
        "packages": {
            name: package_version(name)
            for name in ("onnxruntime-directml", "opencv-python-headless", "numpy",
                         "PySide6", "pyinstaller")
        },
        "onnxruntime_providers": __import__("onnxruntime").get_available_providers(),
    }


def sample_info(path):
    try:
        info = media.inspect_video(str(path))
    except Exception:
        return {}
    return {key: info.get(key) for key in ("duration", "width", "height")}


def benchmark(path, mode, repeat):
    runs = []
    for index in range(repeat):
        print(f"  {path.name} [{mode}] run {index + 1}/{repeat} ...", flush=True)
        started = time.perf_counter()
        events = vision.detect(str(path), mode, lambda *_: None)
        elapsed = time.perf_counter() - started
        runs.append({
            "seconds": round(elapsed, 3),
            "events": len(events),
            "event_times": [event["time"] for event in events],
            "event_confidences": [event["confidence"] for event in events],
        })
    seconds = [item["seconds"] for item in runs]
    return {
        "mode": mode,
        "repeat": repeat,
        "median_seconds": round(statistics.median(seconds), 3),
        "mean_seconds": round(statistics.mean(seconds), 3),
        "min_seconds": min(seconds),
        "max_seconds": max(seconds),
        "events": runs[0]["events"],
        "runs": runs,
    }


def main(argv):
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("--sample", action="append", default=[],
                        help="视频路径，可重复；不传则使用自动生成的两个 2 分钟基准样片")
    parser.add_argument("--mode", choices=("auto", "fixed", "moving"), default="auto")
    parser.add_argument("--repeat", type=int, default=2)
    parser.add_argument("--out", type=Path, help="保存结果 JSON 的路径")
    args = parser.parse_args(argv)
    if args.repeat < 1:
        raise SystemExit("--repeat 至少为 1")

    if args.sample:
        samples = [(Path(item).resolve(), {"name": Path(item).stem}) for item in args.sample]
    else:
        samples = []
        for name in FIXTURES:
            samples.append((ensure_fixture(name), {"name": name, **FIXTURES[name]}))

    result = {
        "generated_at": dt.datetime.now().astimezone().isoformat(timespec="seconds"),
        "environment": environment(),
        "samples": [],
    }
    for path, meta in samples:
        if not path.is_file():
            raise SystemExit(f"找不到样片: {path}")
        info = sample_info(path)
        try:
            shown_path = path.resolve().relative_to(ROOT.resolve()).as_posix()
        except ValueError:
            shown_path = path.as_posix()
        item = {
            "name": meta["name"],
            "description": meta.get("description"),
            "path": shown_path,
            **info,
        }
        item.update(benchmark(path, args.mode, args.repeat))
        result["samples"].append(item)
        print(
            f"{item['name']}: median={item['median_seconds']:.3f}s "
            f"runs={[run['seconds'] for run in item['runs']]} "
            f"events={[run['events'] for run in item['runs']]}",
            flush=True,
        )

    if args.out:
        args.out.parent.mkdir(parents=True, exist_ok=True)
        args.out.write_text(json.dumps(result, ensure_ascii=False, indent=2) + "\n", encoding="utf8")
        print(f"已写入 {args.out}")
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
