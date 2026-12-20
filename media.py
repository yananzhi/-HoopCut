"""Local media I/O. Everything written to a staging directory until complete."""
import json
import math
import os
from pathlib import Path
import shutil
import subprocess
import tempfile

_FLAGS = getattr(subprocess, "CREATE_NO_WINDOW", 0)
_INPUT = ["-protocol_whitelist", "file", "-format_whitelist",
          "mov,mp4,m4a,3gp,3g2,mj2,matroska,webm,avi,mpegts,mpeg,flv,asf"]
_FADE = 0.3
_WEBP_FPS = 12
_WEBP_WIDTH = 480
_WEBP_QUALITY = 75
_WEBP_SCALE = f"scale=w='min(iw,{_WEBP_WIDTH})':h=-2:flags=lanczos"


def _tool(name):
    local = Path(__file__).resolve().with_name(name + ".exe")
    if local.exists():
        return str(local)
    exe = shutil.which(name)
    if not exe:
        raise RuntimeError(f"找不到 {name}，请检查安装目录。")
    return exe


def _source(path):
    if str(path).replace("\\", "/").startswith("//"):
        raise ValueError("请选择本机视频。")
    file = Path(path).resolve()
    if str(file).replace("\\", "/").startswith("//") or not file.is_file():
        raise ValueError("无法打开本机视频。")
    return str(file)


def inspect_video(path: str) -> dict:
    cmd = [_tool("ffprobe"), "-v", "error", *_INPUT, "-show_streams",
           "-show_format", "-of", "json", "-i", _source(path)]
    result = subprocess.run(cmd, capture_output=True, stdin=subprocess.DEVNULL,
                            creationflags=_FLAGS, timeout=45)
    if result.returncode:
        raise ValueError("视频无法读取，请选择本地 MP4、MOV、MKV 等视频。")
    data = json.loads(result.stdout)
    video = next((s for s in data["streams"] if s["codec_type"] == "video"
                  and not s.get("disposition", {}).get("attached_pic")), None)
    if not video:
        raise ValueError("文件中没有视频画面。")
    duration = float(video.get("duration") or data["format"].get("duration") or 0)
    w, h = video["width"], video["height"]
    if not math.isfinite(duration) or duration <= 0 or min(w, h) <= 0:
        raise ValueError("无法读取视频时长或尺寸。")
    rotation = next((x["rotation"] for x in video.get("side_data_list", [])
                     if "rotation" in x), video.get("tags", {}).get("rotate", 0))
    if round(float(rotation)) % 180 == 90:
        w, h = h, w
    return dict(duration=duration, width=w, height=h, codec=video["codec_name"],
                audio=next((s["codec_name"] for s in data["streams"]
                            if s["codec_type"] == "audio"), None))


def _encode(args, length, description, progress, start=0., stop=1.):
    command = [_tool("ffmpeg"), "-hide_banner", "-nostdin", "-y", "-v", "error",
               "-nostats", "-progress", "pipe:1", *args]
    progress(start, description)
    with tempfile.TemporaryFile() as errors:
        proc = subprocess.Popen(command, stdin=subprocess.DEVNULL, stdout=subprocess.PIPE,
                                stderr=errors, creationflags=_FLAGS)
        try:
            for line in proc.stdout:
                if line.startswith(b"out_time_us="):
                    timestamp = line.strip().split(b"=")[1]
                    if timestamp.isdigit():
                        part = min(.999, int(timestamp) / 1_000_000 / length)
                        progress(start + part * (stop - start), description)
            if proc.wait():
                errors.seek(0)
                detail = errors.read(2048).decode("utf-8", "replace")
                raise RuntimeError(f"{description}失败。{detail[:400]}")
        finally:
            if proc.poll() is None:
                proc.kill()
                proc.wait()
            proc.stdout.close()


def _transcode(preview=False, extra_vf="", af=None):
    # Autorotate is enabled by default. Even dimensions are required for yuv420p.
    scale = ("scale=w='min(iw,1280)':h='min(ih,720)':force_original_aspect_ratio=decrease"
             ":force_divisible_by=2" if preview else "pad=ceil(iw/2)*2:ceil(ih/2)*2")
    vf = scale + (("," + extra_vf) if extra_vf else "")
    args = ["-map", "0:V:0", "-map", "0:a:0?", "-map_metadata", "-1", "-map_chapters", "-1",
            "-vf", vf]
    if af:
        args += ["-af", af]
    args += ["-c:v", "libx264", "-preset", "veryfast",
             "-crf", "25" if preview else "19", "-pix_fmt", "yuv420p",
             "-c:a", "aac", "-ac", "2", "-b:a", "160k"]
    return args


def _fades(index, count, sec, with_audio):
    """When several goals share one file, fade out at each clip's end and in at the next start."""
    if count < 2:
        return "", None
    fade = min(_FADE, sec / 2)
    if fade < 0.04:
        return "", None
    vf, af = [], []
    if index > 0:
        vf.append(f"fade=t=in:st=0:d={fade:.3f}")
        if with_audio:
            af.append(f"afade=t=in:st=0:d={fade:.3f}")
    if index < count - 1:
        start = max(0., sec - fade)
        vf.append(f"fade=t=out:st={start:.3f}:d={fade:.3f}")
        if with_audio:
            af.append(f"afade=t=out:st={start:.3f}:d={fade:.3f}")
    return ",".join(vf), (",".join(af) if af else None)


def _output(path, dest):
    out = Path(dest).resolve()
    if out == Path(path).resolve():
        raise ValueError("导出路径不能覆盖原视频。")
    out.parent.mkdir(exist_ok=True, parents=True)
    return out


def _clips(ranges, duration):
    if not ranges or any(not math.isfinite(x) for pair in ranges for x in pair):
        raise ValueError("请至少选择一个有效片段。")
    clips = [(max(0., a), min(duration, b)) for a, b in ranges]
    if any(end <= start for start, end in clips):
        raise ValueError("片段时长必须大于零。")
    return clips


def make_preview(path: str, dest: str, progress):
    info = inspect_video(path)
    out = _output(path, dest)
    with tempfile.TemporaryDirectory(dir=out.parent) as work:
        movie = Path(work) / "preview.mp4"
        _encode([*_INPUT, "-i", _source(path), *_transcode(True),
                 "-movflags", "+faststart", str(movie)], info["duration"], "正在生成预览", progress)
        os.replace(movie, out)
    progress(1., "预览已生成")


def export(path: str, dest: str, ranges: list[tuple[float, float]], progress, audio=None, piece=None):
    source = _source(path)
    info = inspect_video(source)
    duration = info["duration"]
    has_audio = info.get("audio") is not None
    clips = _clips(ranges, duration)
    total = sum(b - a for a, b in clips)
    out = _output(path, dest)
    with tempfile.TemporaryDirectory(dir=out.parent) as work:
        root = Path(work)
        done = 0.
        manifest = []
        for index, (start, end) in enumerate(clips, 1):
            clip = root / f"clip{index}.mp4"
            sec = end - start
            extra_vf, af = _fades(index - 1, len(clips), sec, has_audio)
            flags = ["-movflags", "+faststart"] if len(clips) == 1 else []
            _encode([*_INPUT, "-ss", f"{start:.6f}", "-i", source, "-t", f"{sec:.6f}",
                     *_transcode(extra_vf=extra_vf, af=af), *flags, str(clip)], sec,
                    f"正在剪辑第 {index} / {len(clips)} 段", progress,
                    .96 * done / total, .96 * (done + sec) / total)
            done += sec
            manifest.append(f"file {clip.name}\n")
        if len(clips) > 1:
            listing = root / "clips.txt"
            listing.write_text("".join(manifest), encoding="ascii")
            clip = root / "highlights.mp4"
            _encode(["-protocol_whitelist", "file", "-f", "concat", "-safe", "1",
                     "-i", str(listing), "-c", "copy", "-movflags", "+faststart",
                     str(clip)], total, "正在合并集锦", progress, .96)
        if audio is not None and piece is not None:
            import audio_engine
            audio_engine.apply_audio_to_mp4(clip, audio, piece, has_audio)
        inspect_video(clip)
        os.replace(clip, out)
    progress(1., "集锦已导出")


def export_webp(path: str, dest: str, ranges: list[tuple[float, float]], progress):
    """Animate one or more ranges as a single WebP; several ranges get fade-out / fade-in joins."""
    source = _source(path)
    duration = inspect_video(source)["duration"]
    clips = _clips(ranges, duration)
    total = sum(b - a for a, b in clips)
    out = _output(path, dest)
    with tempfile.TemporaryDirectory(dir=out.parent) as work:
        target = Path(work) / "animation.webp"
        chains = []
        for index, (start, end) in enumerate(clips):
            sec = end - start
            extra_vf, _ = _fades(index, len(clips), sec, False)
            chain = [f"trim=start={start:.6f}:end={end:.6f}", "setpts=PTS-STARTPTS",
                     f"fps={_WEBP_FPS}", _WEBP_SCALE]
            if extra_vf:
                chain.append(extra_vf)
            chains.append(",".join(chain))
        if len(clips) == 1:
            graph = f"[0:V:0]{chains[0]}[vout]"
        else:
            labels_in = "".join(f"[s{i}]" for i in range(len(clips)))
            body = ";".join(f"[s{i}]{chains[i]}[v{i}]" for i in range(len(clips)))
            labels_out = "".join(f"[v{i}]" for i in range(len(clips)))
            graph = (f"[0:V:0]split={len(clips)}{labels_in};{body};"
                     f"{labels_out}concat=n={len(clips)}:v=1:a=0[vout]")
        _encode([*_INPUT, "-i", source, "-filter_complex", graph, "-map", "[vout]", "-an",
                 "-c:v", "libwebp_anim", "-lossless", "0", "-quality", str(_WEBP_QUALITY),
                 "-preset", "picture", "-loop", "0", "-f", "webp", str(target)],
                total, "正在生成 WebP 动图", progress, 0., .99)
        if not target.is_file() or target.stat().st_size <= 0:
            raise RuntimeError("动图生成失败。请检查视频，或缩短保留时长后重试。")
        os.replace(target, out)
    progress(1., "动图已导出")
