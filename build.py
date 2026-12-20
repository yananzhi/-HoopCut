"""Build the Windows standalone folder using the existing .venv and prepared FFmpeg."""
from importlib.metadata import distribution
import importlib.util
import json
from pathlib import Path
import os
import shutil
import subprocess
import sys
import tempfile
import zipfile


ROOT = Path(__file__).resolve().parent
NAME = "篮刻"
VERSION = "1.0.0"
PYTHON = ROOT / ".venv/Scripts/python.exe"
DIST = ROOT / "dist"
OUTPUT = DIST / f"{NAME}-v{VERSION}"
WINDOWS_ZIP = DIST / f"{NAME}-Windows-x64-v{VERSION}.zip"

MODEL_FILES = (
    "yolov8n_ball_hoop.onnx",
    "YOLOv8n-BHE.txt",
    "LICENSE-YOLOv8-AGPL-3.0.txt",
)

# Qt modules/plugins that the app never uses. PyInstaller's PySide6 hook
# collects them anyway, so drop them after collection to keep the bundle small.
PYSIDE_UNUSED_FILES = (
    "opengl32sw.dll",
    "Qt6Qml.dll",
    "Qt6QmlMeta.dll",
    "Qt6QmlModels.dll",
    "Qt6QmlWorkerScript.dll",
    "Qt6Quick.dll",
    "Qt6Pdf.dll",
    "Qt6OpenGL.dll",
    "Qt6Svg.dll",
    "Qt6VirtualKeyboard.dll",
    "Qt6MultimediaWidgets.dll",
    "QtMultimediaWidgets.pyd",
)
PYSIDE_UNUSED_DIRS = (
    "translations",
    "plugins/iconengines",
    "plugins/generic",
    "plugins/networkinformation",
    "plugins/platforminputcontexts",
    "plugins/tls",
)
PYSIDE_UNUSED_PLUGINS = (
    "plugins/platforms/qdirect2d.dll",
    "plugins/platforms/qminimal.dll",
    "plugins/platforms/qoffscreen.dll",
    "plugins/imageformats/qgif.dll",
    "plugins/imageformats/qicns.dll",
    "plugins/imageformats/qpdf.dll",
    "plugins/imageformats/qsvg.dll",
    "plugins/imageformats/qtga.dll",
    "plugins/imageformats/qtiff.dll",
    "plugins/imageformats/qwbmp.dll",
    "plugins/multimedia/windowsmediaplugin.dll",
)
PYSIDE_REQUIRED_FILES = (
    "Qt6Core.dll",
    "Qt6Gui.dll",
    "Qt6Widgets.dll",
    "Qt6Multimedia.dll",
    "Qt6Network.dll",
    "QtCore.pyd",
    "QtGui.pyd",
    "QtWidgets.pyd",
    "QtMultimedia.pyd",
    "QtNetwork.pyd",
    "plugins/platforms/qwindows.dll",
    "plugins/multimedia/ffmpegmediaplugin.dll",
    "plugins/imageformats/qico.dll",
    "plugins/imageformats/qjpeg.dll",
)


def prune_pyside(output):
    root = output / "_internal" / "PySide6"
    if not root.is_dir():
        raise SystemExit(f"打包缺少 PySide6 目录: {root}")
    for name in PYSIDE_UNUSED_FILES:
        (root / name).unlink(missing_ok=True)
    for name in PYSIDE_UNUSED_PLUGINS:
        (root / name).unlink(missing_ok=True)
    for name in PYSIDE_UNUSED_DIRS:
        path = root / name
        if path.is_dir():
            shutil.rmtree(path)
        else:
            path.unlink(missing_ok=True)
    missing = [name for name in PYSIDE_REQUIRED_FILES if not (root / name).is_file()]
    if missing:
        raise SystemExit(f"裁剪后缺少必需的 PySide6 组件: {missing}")


def tools():
    local = ROOT / ".dev" / "ffmpeg" / "bin"
    files = [local / name for name in ("ffmpeg.exe", "ffprobe.exe")]
    if not all(path.is_file() for path in files):
        raise SystemExit(
            "找不到精简版 FFmpeg。请先运行：\n"
            r"  .venv\Scripts\python.exe scripts\prepare_ffmpeg.py"
        )
    return files


def licenses(ffmpeg):
    target = OUTPUT / "licenses"
    target.mkdir(exist_ok=True)
    versions = []
    for name in ("PySide6", "PySide6_Essentials", "PySide6_Addons", "shiboken6",
                 "numpy", "opencv-python-headless", "onnxruntime-directml",
                 "flatbuffers", "protobuf", "packaging", "sympy", "mpmath", "pyinstaller"):
        pkg = distribution(name)
        versions.append(f"{name} {pkg.version}    https://pypi.org/project/{name}/{pkg.version}/")
        for part in pkg.files or ():
            if not part.name.lower().startswith(("license", "copying", "thirdpartynotices", "notice")):
                continue
            path = Path(pkg.locate_file(part))
            if path.is_file() and ".." not in part.parts:
                dest = target / name / part
                dest.parent.mkdir(exist_ok=True, parents=True)
                shutil.copyfile(path, dest)
    for name in ("LICENSE", "README.txt"):
        shutil.copyfile(ffmpeg.parent.parent / name, target / ("FFmpeg-" + name))
    shutil.copyfile(Path(sys.base_prefix) / "LICENSE.txt", target / "Python.txt")
    shutil.copyfile(ROOT / "LICENSE", target / "AGPL-3.0.txt")
    shutil.copyfile(ROOT / "THIRD_PARTY_NOTICES.md", target / "THIRD_PARTY_NOTICES.md")
    shutil.copyfile(ROOT / "licenses" / "LGPL-3.0.txt", target / "LGPL-3.0.txt")
    shutil.copyfile(ROOT / "licenses" / "Apache-2.0.txt", target / "Apache-2.0.txt")
    for name in ("LivePhoto-MIT.txt", "video-to-live-photo-LICENSE.txt",
                 "video-to-live-photo-NOTICE.txt"):
        shutil.copyfile(ROOT / "licenses" / name, target / name)
    (OUTPUT / "第三方组件说明.txt").write_text(
        f"篮刻（HoopCut）v{VERSION} 整体以 GNU Affero General Public License v3.0（AGPL-3.0）发布，"
        "对应源码 https://github.com/yananzhi/-HoopCut ，许可证全文见 licenses\\AGPL-3.0.txt。\n"
        "篮刻 Windows 版使用以下第三方组件。相应许可证和署名见 licenses 文件夹及 THIRD_PARTY_NOTICES.md。\n"
        "Qt、PySide6 和 Shiboken6 按 LGPLv3 使用，动态链接库位于 _internal 下，可替换。\n"
        "Qt 源码 https://download.qt.io/archive/qt/ 和 https://code.qt.io/cgit/pyside/pyside-setup.git/\n"
        "LGPLv3 与 GPLv3 文本见 LGPL-3.0.txt 和 FFmpeg-LICENSE。\n"
        "FFmpeg 和 FFprobe 为 Gyan.dev essentials 构建的独立工具，按 GPLv3 发布。版本与源码见 FFmpeg-README.txt。\n"
        "ONNX Runtime 和 DirectML 来源 https://github.com/microsoft/onnxruntime（MIT）\n"
        "OpenCV（Apache-2.0）、NumPy（BSD-3-Clause）、flatbuffers（Apache-2.0）、protobuf（BSD-3-Clause）、"
        "packaging（Apache-2.0 OR BSD-2-Clause）、SymPy/mpmath（BSD-3-Clause）许可文本见 licenses 对应子目录。\n"
        "PyInstaller 引导程序按 GPLv2+ 例外条款使用，Python 按 PSF 许可使用。\n"
        "YOLOv8n 检查点元数据标注 AGPL-3.0。\n"
        "YOLOv8n 来源 https://github.com/yananzhi/basketball-highlight-editor 与 "
        "https://github.com/josephattalla/Basketball-Shot-Detection\n"
        "YOLOv8n 的 ONNX 文件由本项目对原始 PT 权重导出，导出来源、SHA-256 及 AGPL-3.0 文本见 _internal/models。\n"
        "最终应用运行时仅使用 ONNX Runtime（DirectML/CPU），不包含 PyTorch 或 Ultralytics；"
        "Ultralytics 仅用于导出模型。\n"
        "Live Photo 导出使用 efella/LivePhoto 的 Apple MakerNote 与 MOV 元数据写入实现（MIT，"
        "Copyright (c) 2026 efella），https://github.com/efella/LivePhoto ，许可证见 licenses/LivePhoto-MIT.txt。\n"
        "Motion Photo 导出使用 yangzhen-23/video-to-live-photo 的 Motion Photo 1.0 XMP/JPEG 封装实现"
        "（Apache-2.0，Copyright 2026 杨振），https://github.com/yangzhen-23/video-to-live-photo ，"
        "许可证与 NOTICE 见 licenses/video-to-live-photo-LICENSE.txt 和 licenses/video-to-live-photo-NOTICE.txt。\n"
        f"Python {sys.version.split()[0]}    https://www.python.org/downloads/source/\n"
        + "\n".join(versions) + "\n", encoding="utf-8-sig")


def ensure_opencv_config(output):
    """OpenCV's loader executes config.py + config-3.py at import time; verify they are present."""
    spec = importlib.util.find_spec("cv2")
    if spec is None or not spec.origin:
        raise SystemExit("当前环境未安装 OpenCV，无法校验打包配置。")
    source = Path(spec.origin).resolve().parent
    target = output / "_internal" / "cv2"
    target.mkdir(parents=True, exist_ok=True)
    names = ["__init__.py", "config.py", "config-3.py", "load_config_py3.py", "version.py"]
    names.extend(path.name for path in source.glob("config-3.*.py"))
    for name in names:
        src = source / name
        dst = target / name
        if src.is_file() and (not dst.is_file() or dst.stat().st_size == 0):
            shutil.copy2(src, dst)
    required = ("__init__.py", "config.py", "config-3.py", "load_config_py3.py", "cv2.pyd")
    missing = [name for name in required if not (target / name).is_file()]
    if missing:
        raise SystemExit(f"打包缺少 OpenCV 配置文件: {missing} ({target})")
    return target


def verify_package():
    internal = OUTPUT / "_internal"
    required = (
        "ffmpeg.exe", "ffprobe.exe", "DirectML.dll", "ffmpegmediaplugin.dll",
        "qwindows.dll", "Qt6Multimedia.dll",
        "opencv_videoio_ffmpeg*.dll", "yolov8n_ball_hoop.onnx",
        "YOLOv8n-BHE.txt", "LICENSE-YOLOv8-AGPL-3.0.txt",
    )
    for name in required:
        if not any(internal.rglob(name)):
            raise SystemExit(f"打包缺少 {name}")
    if any(internal.rglob("yolov8n_ball_hoop.pt")):
        raise SystemExit("最终应用不应包含 PyTorch 检查点 yolov8n_ball_hoop.pt")
    if any(internal.rglob("rfdetr_m_640.onnx")):
        raise SystemExit("最终应用只保留 YOLOv8n，不应包含 RF-DETR 权重")
    for path in internal.rglob("*"):
        lowered = path.name.lower()
        if lowered in {"torch", "torchvision", "ultralytics"} or lowered.startswith(("torch-", "ultralytics-")):
            raise SystemExit(f"最终应用不应包含 {path}")
        if lowered in {"_ssl.pyd", "_hashlib.pyd"} or lowered.startswith(("libssl-", "libcrypto-")):
            raise SystemExit(f"最终应用不应包含 OpenSSL: {path}")
    ensure_opencv_config(OUTPUT)
    with tempfile.TemporaryDirectory() as folder:
        result_path = Path(folder) / "self-check.json"
        completed = subprocess.run(
            [str(OUTPUT / f"{NAME}.exe"), "--self-check", str(result_path)],
            timeout=180, check=False,
        )
        if not result_path.is_file():
            raise SystemExit(f"打包自检未产生结果（退出码 {completed.returncode}）")
        result = json.loads(result_path.read_text(encoding="utf8"))
        if not result.get("ok"):
            raise SystemExit("打包自检失败：\n" + str(result.get("error", result)))
        print(json.dumps(result, ensure_ascii=False, indent=2))


def archive_windows_folder():
    if WINDOWS_ZIP.exists():
        WINDOWS_ZIP.unlink()
    print(f"压缩 Windows 便携版: {WINDOWS_ZIP}")
    with zipfile.ZipFile(WINDOWS_ZIP, "w", zipfile.ZIP_DEFLATED) as bundle:
        for path in sorted(OUTPUT.rglob("*")):
            if path.is_file():
                arcname = f"{OUTPUT.name}/{path.relative_to(OUTPUT).as_posix()}"
                bundle.write(path, arcname)
    return WINDOWS_ZIP


def main():
    if not PYTHON.is_file():
        raise SystemExit("请先准备项目 .venv 环境。")
    if not PYTHON.samefile(sys.executable):
        return subprocess.call([str(PYTHON), str(Path(__file__).resolve())], cwd=ROOT)
    os.chdir(ROOT)
    ffmpeg, ffprobe = tools()
    required_models = [ROOT / "models" / name for name in MODEL_FILES]
    missing_models = [str(path) for path in required_models if not path.is_file()]
    if missing_models:
        raise SystemExit(
            "缺少模型文件：\n" + "\n".join(missing_models)
            + "\nYOLOv8n ONNX 可用 .venv 或独立导出环境运行 "
            "python scripts/export_yolov8n_model.py 生成。"
        )
    args = [sys.executable, "-m", "PyInstaller", "--noconfirm", "--onedir", "--windowed",
            "--noupx", "--name", NAME, "--icon", str(ROOT / "logo.ico"),
            "--distpath", str(DIST), "--workpath", str(ROOT / "build/yolo-preview"),
            "--specpath", str(ROOT / "build/yolo-preview/specs"),
            "--hidden-import", "vision", "--hidden-import", "media",
            "--hidden-import", "dynamic_photo",
            # Offline app: drop OpenSSL-backed ssl/hashlib extensions (hashlib
            # falls back to Python's built-in _sha2/_sha1/_md5 implementations).
            "--exclude-module", "ssl", "--exclude-module", "_ssl",
            "--exclude-module", "_hashlib",
            "--collect-binaries", "onnxruntime",
            "--add-data", f"{ROOT / 'logo.ico'};.",
            "--add-data", f"{ffmpeg};.", "--add-data", f"{ffprobe};.", str(ROOT / "main.py")]
    for name in MODEL_FILES:
        args.extend(["--add-data", f"{ROOT / 'models' / name};models"])
    subprocess.run(args, check=True)
    built = DIST / NAME
    if OUTPUT.exists():
        shutil.rmtree(OUTPUT)
    if built != OUTPUT:
        built.rename(OUTPUT)
    # Qt expects the Windows 10/11 ICU API. A foreign copy found in PATH
    # (for example Poppler's version-suffixed ICU) shadows that system DLL.
    for dll in ("icuuc.dll", "icudt78.dll"):
        (OUTPUT / "_internal" / dll).unlink(missing_ok=True)
    prune_pyside(OUTPUT)
    # The TLS plugins are pruned above; leftover OpenSSL runtime DLLs pulled in
    # for those plugins are no longer referenced.
    for pattern in ("libssl-*.dll", "libcrypto-*.dll"):
        for path in (OUTPUT / "_internal").glob(pattern):
            path.unlink()
    ensure_opencv_config(OUTPUT)
    licenses(ffmpeg)
    shutil.copyfile(ROOT / "使用说明.txt", OUTPUT / "使用说明.txt")
    verify_package()
    archive_windows_folder()
    print(OUTPUT / f"{NAME}.exe")
    print(WINDOWS_ZIP)


if __name__ == "__main__":
    sys.exit(main())
