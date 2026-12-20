"""Fetch the lightweight Gyan FFmpeg essentials build used by the Windows bundle.

The official full_build static binaries are ~220 MB each; findings show the
app only needs the essentials set. This script caches ffmpeg.exe / ffprobe.exe
under .dev/ffmpeg/ so build.py can bundle them reproducibly without relying on
whatever FFmpeg happens to be on PATH.

Usage (from the repository root, with the project venv):
    .venv/Scripts/python.exe scripts/prepare_ffmpeg.py
    .venv/Scripts/python.exe scripts/prepare_ffmpeg.py --archive path/to/ffmpeg-9.1-essentials_build.7z
"""
from __future__ import annotations

import hashlib
import shutil
import subprocess
import sys
import tempfile
import urllib.error
import urllib.request
import zipfile
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
TARGET = ROOT / ".dev" / "ffmpeg"
BIN = TARGET / "bin"
VERSION = "9.1"
GITHUB = ("https://github.com/GyanD/codexffmpeg/releases/download/"
          f"{VERSION}/ffmpeg-{VERSION}-essentials_build")
ARTIFACTS = {
    ".7z": {
        "urls": (
            "https://gh-proxy.com/" + GITHUB + ".7z",
            "https://ghproxy.net/" + GITHUB + ".7z",
            GITHUB + ".7z",
            "https://www.gyan.dev/ffmpeg/builds/ffmpeg-release-essentials.7z",
        ),
        "sha256": "835b9a733445ba7a56a37a26cf7bde84e2f3ce7da2a8ec984276bb2abb1b922c",
    },
    ".zip": {
        "urls": (
            "https://gh-proxy.com/" + GITHUB + ".zip",
            "https://ghproxy.net/" + GITHUB + ".zip",
            GITHUB + ".zip",
            "https://www.gyan.dev/ffmpeg/builds/ffmpeg-release-essentials.zip",
        ),
        "sha256": "b9bbbb3acece000cbeec994f856649354e52c773807841e78908374b24d658fd",
    },
}


def find_7z():
    for name in ("7z.exe", "7z", "7za.exe", "7za"):
        found = shutil.which(name)
        if found:
            return found
    default = Path(r"C:\Program Files\7-Zip\7z.exe")
    return str(default) if default.is_file() else None


def sha256_file(path):
    digest = hashlib.sha256()
    with open(path, "rb") as handle:
        for chunk in iter(lambda: handle.read(1024 * 1024), b""):
            digest.update(chunk)
    return digest.hexdigest()


def download(url, destination):
    print(f"下载 FFmpeg essentials: {url}")
    request = urllib.request.Request(url, headers={"User-Agent": "HoopCut-build"})
    with urllib.request.urlopen(request, timeout=60) as response, open(destination, "wb") as out:
        while True:
            chunk = response.read(1024 * 1024)
            if not chunk:
                break
            out.write(chunk)


def ready():
    return all((BIN / name).is_file() for name in ("ffmpeg.exe", "ffprobe.exe"))


def extract(archive, suffix, destination):
    if suffix == ".7z":
        seven = find_7z()
        if not seven:
            raise SystemExit("解压 .7z 需要安装 7-Zip，或改用 --archive 传入 .zip 包。")
        subprocess.run(
            [seven, "x", "-y", f"-o{destination}", str(archive)],
            check=True, stdout=subprocess.DEVNULL,
        )
    else:
        with zipfile.ZipFile(archive) as bundle:
            bundle.extractall(destination)


def main(argv):
    force = "--force" in argv
    archive_arg = None
    if "--archive" in argv:
        index = argv.index("--archive")
        if index + 1 >= len(argv):
            raise SystemExit("--archive 后面需要文件路径。")
        archive_arg = Path(argv[index + 1]).resolve()
    if ready() and not force and archive_arg is None:
        print(f"已准备: {BIN / 'ffmpeg.exe'}")
        return 0
    if archive_arg is not None:
        if not archive_arg.is_file():
            raise SystemExit(f"找不到压缩包: {archive_arg}")
        suffix = archive_arg.suffix.lower()
        if suffix not in ARTIFACTS:
            raise SystemExit("只支持 ffmpeg essentials 的 .7z 或 .zip 包。")
        archive = archive_arg
    else:
        suffix = ".7z" if find_7z() else ".zip"
        spec = ARTIFACTS[suffix]
        archive = TARGET / f"ffmpeg-{VERSION}-essentials_build{suffix}"
        if not archive.is_file() or sha256_file(archive) != spec["sha256"]:
            archive.parent.mkdir(parents=True, exist_ok=True)
            last_error = None
            for url in spec["urls"]:
                try:
                    download(url, archive)
                    if sha256_file(archive) != spec["sha256"]:
                        raise RuntimeError("SHA-256 不匹配")
                    break
                except Exception as exc:  # try the next mirror
                    last_error = exc
                    archive.unlink(missing_ok=True)
                    print(f"  失败: {exc}")
            else:
                raise SystemExit(f"FFmpeg 下载失败: {last_error}")
    spec = ARTIFACTS[suffix]
    actual = sha256_file(archive)
    if actual != spec["sha256"]:
        raise SystemExit(f"压缩包 SHA-256 不匹配: {actual}")
    with tempfile.TemporaryDirectory(prefix="hoopcut-ffmpeg-") as folder:
        extracted = Path(folder)
        extract(archive, suffix, extracted)
        binaries = {}
        for name in ("ffmpeg.exe", "ffprobe.exe"):
            matches = list(extracted.glob(f"*/bin/{name}")) + list(extracted.glob(f"**/bin/{name}"))
            if not matches:
                raise SystemExit(f"压缩包内找不到 {name}")
            binaries[name] = matches[0]
        roots = [path.parent.parent for path in binaries.values()]
        license_root = next((path for path in roots if (path / "LICENSE").is_file()), None)
        if license_root is None:
            raise SystemExit("压缩包内找不到 LICENSE")
        BIN.mkdir(parents=True, exist_ok=True)
        for name, source in binaries.items():
            shutil.copyfile(source, BIN / name)
        shutil.copyfile(license_root / "LICENSE", TARGET / "LICENSE")
        if (license_root / "README.txt").is_file():
            shutil.copyfile(license_root / "README.txt", TARGET / "README.txt")
    if archive_arg is None:
        archive.unlink(missing_ok=True)
    print(f"已准备: {BIN / 'ffmpeg.exe'}")
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
