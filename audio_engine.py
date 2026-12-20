"""Custom audio for HoopCut exports: validation, coverage, FFmpeg filter chains and audition.

The same configuration is applied to MP4 files, Live Photo MOV payloads and Motion Photo
embedded MP4 payloads before they are packaged, and to the temporary audio-only audition
preview played by the sound dialog.

Audio configuration (plain dict so it serialises straight into the JSON draft):
    mode: "original" | "mix" | "replace"
    file: absolute path to a local audio file (or None)
    start: seconds into the imported file to start from
    end: optional seconds into the imported file to stop at (None = file end)
    kind: "music" | "voice"   (only music may be looped)
    orig_volume: 0..100       (original track gain while mixing)
    audio_volume: 0..100      (imported track gain)
    fade_out: bool            (fade imported audio out where its coverage ends)
    loop: bool                (music only, never in per-hit source-sync mode)
    per_hit_sync: "restart" | "source"
    sync_source: seconds on the source timeline aligned with audio `start`
"""
from __future__ import annotations

import array
import math
import os
import re
import subprocess
import sys
import tempfile
from pathlib import Path

import media

AUDIO_FILTER = "音频 (*.mp3 *.m4a *.aac *.wav *.flac *.ogg *.opus *.wma *.mp4 *.mov)"
AUDIO_FORMATS = {".mp3", ".m4a", ".aac", ".wav", ".flac", ".ogg", ".opus", ".wma", ".mp4", ".mov", ".mka"}
FADE_SECONDS = 0.8
ORIGINAL_FADE = 0.3
LIMIT = 0.95


class AudioError(Exception):
    """User-facing audio problem; the message is safe to show directly."""


def default_audio():
    return {
        "mode": "original",
        "file": None,
        "start": 0.0,
        "end": None,
        "kind": "music",
        "orig_volume": 35,
        "audio_volume": 80,
        "fade_out": True,
        "loop": False,
        "per_hit_sync": "restart",
        "sync_source": 0.0,
    }


def _num(value, default, lo=None, hi=None):
    try:
        value = float(value)
    except (TypeError, ValueError):
        value = float(default)
    if not math.isfinite(value):
        value = float(default)
    if lo is not None:
        value = max(lo, value)
    if hi is not None:
        value = min(hi, value)
    return value


def normalize(cfg):
    base = default_audio()
    if not isinstance(cfg, dict):
        return base
    out = dict(base)
    mode = cfg.get("mode", "original")
    out["mode"] = mode if mode in ("original", "mix", "replace") else "original"
    file = cfg.get("file")
    out["file"] = str(file) if isinstance(file, str) and file.strip() else None
    out["start"] = round(_num(cfg.get("start", 0), 0, 0), 3)
    end = cfg.get("end")
    if end is not None:
        try:
            end = float(end)
            out["end"] = round(end, 3) if math.isfinite(end) and end > 0 else None
        except (TypeError, ValueError):
            out["end"] = None
    out["kind"] = "voice" if cfg.get("kind") == "voice" else "music"
    out["orig_volume"] = int(round(_num(cfg.get("orig_volume", 35), 35, 0, 100)))
    out["audio_volume"] = int(round(_num(cfg.get("audio_volume", 80), 80, 0, 100)))
    out["fade_out"] = bool(cfg.get("fade_out", True))
    out["loop"] = bool(cfg.get("loop", False)) and out["kind"] == "music"
    out["per_hit_sync"] = "source" if cfg.get("per_hit_sync") == "source" else "restart"
    out["sync_source"] = round(_num(cfg.get("sync_source", 0), 0, 0), 3)
    if out["mode"] == "original":
        # Keep file/volume edits so switching back restores them, but loop has no meaning then.
        pass
    return out


def uses_custom(cfg):
    cfg = normalize(cfg)
    return cfg["mode"] in ("mix", "replace") and cfg["file"] is not None


def fmt(seconds):
    seconds = max(0.0, float(seconds))
    whole = int(seconds)
    h, rem = divmod(whole, 3600)
    m, s = divmod(rem, 60)
    if h:
        return f"{h:02d}:{m:02d}:{s:02d}"
    return f"{m:02d}:{s:02d}"


def probe_audio(path):
    """Return duration/codec facts for a local audio file or raise AudioError."""
    if not path:
        raise AudioError("尚未选择音频文件。")
    p = Path(path)
    if not p.is_file():
        raise AudioError("音频文件不存在，请重新选择或改用原声。")
    cmd = [media._tool("ffprobe"), "-v", "error", "-show_streams", "-show_format", "-of", "json", str(p.resolve())]
    try:
        result = subprocess.run(cmd, capture_output=True, stdin=subprocess.DEVNULL,
                                creationflags=media._FLAGS, timeout=30)
    except (OSError, subprocess.TimeoutExpired) as exc:
        raise AudioError("无法读取音频文件，请重新选择或改用原声。") from exc
    if result.returncode:
        raise AudioError("音频无法解码，请重新选择或改用原声。")
    import json
    try:
        data = json.loads(result.stdout)
    except ValueError as exc:
        raise AudioError("音频无法解码，请重新选择或改用原声。") from exc
    stream = next((s for s in data.get("streams", []) if s.get("codec_type") == "audio"), None)
    if not stream:
        raise AudioError("所选文件里没有音频轨道，请重新选择。")
    duration = None
    for value in (stream.get("duration"), data.get("format", {}).get("duration")):
        try:
            duration = float(value)
            if math.isfinite(duration) and duration > 0:
                break
        except (TypeError, ValueError):
            duration = None
    if not duration:
        raise AudioError("无法读取音频时长，请重新选择。")
    return {
        "path": str(p.resolve()),
        "duration": duration,
        "codec": stream.get("codec_name", ""),
        "sample_rate": int(stream.get("sample_rate") or 0),
        "channels": int(stream.get("channels") or 0),
    }


_WAVE_CACHE = {}


def waveform_peaks(path, bars=120):
    """Decode a mono preview stream and return `bars` normalised peak values (0..1)."""
    p = Path(path)
    if not p.is_file():
        raise AudioError("音频文件不存在，请重新选择或改用原声。")
    key = (str(p.resolve()), p.stat().st_size, p.stat().st_mtime_ns, bars)
    if key in _WAVE_CACHE:
        return list(_WAVE_CACHE[key])
    cmd = [media._tool("ffmpeg"), "-hide_banner", "-nostdin", "-v", "error", "-i", str(p),
           "-vn", "-ac", "1", "-ar", "8000", "-f", "s16le", "-"]
    try:
        result = subprocess.run(cmd, capture_output=True, stdin=subprocess.DEVNULL,
                                creationflags=media._FLAGS, timeout=90)
    except (OSError, subprocess.TimeoutExpired) as exc:
        raise AudioError("音频无法解码，请重新选择或改用原声。") from exc
    if result.returncode or not result.stdout:
        raise AudioError("音频无法解码，请重新选择或改用原声。")
    samples = array.array("h")
    samples.frombytes(result.stdout[: len(result.stdout) // 2 * 2])
    if sys.byteorder != "little":
        samples.byteswap()
    total = len(samples)
    peaks = [0.0] * bars
    if total:
        step = max(1, total // bars)
        top = 0.0
        for i in range(bars):
            chunk = samples[i * step:(i + 1) * step]
            if not chunk:
                chunk = samples[-step:]
            peak = max(max(chunk), -min(chunk)) / 32768.0
            peaks[i] = peak
            top = max(top, peak)
        if top > 1e-4:
            peaks = [min(1.0, (v / top) ** 0.72) for v in peaks]
        else:
            peaks = [0.0] * bars
    _WAVE_CACHE[key] = list(peaks)
    return peaks


def plan_piece(cfg, piece, audio_duration, orig_has_audio=True):
    """Work out where the imported audio lands in one exported piece.

    piece = {"layout": "merged" | "per_hit", "source_start": seconds, "duration": seconds}
    Returns a dict with: active, lead, take, video_duration, audio_start, audio_end,
    looped, fade, fade_start, gap_leading, gap_trailing, layout, effective_mode.
    """
    cfg = normalize(cfg)
    duration = max(0.0, float(piece.get("duration", 0.0)))
    layout = piece.get("layout", "per_hit")
    mode = cfg["mode"]
    effective = mode
    if mode == "mix" and not orig_has_audio:
        effective = "replace"
    plan = {
        "active": False, "lead": 0.0, "take": 0.0, "video_duration": duration,
        "audio_start": cfg["start"], "audio_end": cfg["start"], "looped": False,
        "fade": 0.0, "fade_start": 0.0, "gap_leading": duration, "gap_trailing": 0.0,
        "layout": layout, "mode": mode, "effective_mode": effective, "source_sync": False,
    }
    if mode == "original" or not cfg["file"]:
        return plan
    if duration <= 0:
        return plan
    start = cfg["start"]
    end = cfg["end"] if cfg["end"] is not None else audio_duration
    end = min(end, audio_duration)
    if start >= end - 0.02:
        raise AudioError(f"音频起点（{fmt(start)}）超出可用音频（{fmt(audio_duration)}），请调整起点或改用原声。")

    source_sync = layout == "per_hit" and cfg["per_hit_sync"] == "source"
    if source_sync:
        a_at_zero = start + (float(piece.get("source_start", 0.0)) - cfg["sync_source"])
        low = max(0.0, -a_at_zero)
        high = min(duration, end - a_at_zero)
        if high <= low + 0.02:
            raise AudioError("所选音频没有覆盖这个片段，请检查对齐点或改用原声。")
        seg_start = a_at_zero + low
        seg_end = a_at_zero + high
        plan.update(active=True, lead=low, take=high - low, audio_start=seg_start,
                    audio_end=seg_end, source_sync=True, gap_leading=low,
                    gap_trailing=duration - high)
    else:
        available = end - start
        looped = bool(cfg["loop"]) and cfg["kind"] == "music" and available > 0.05
        take = duration if looped else min(duration, available)
        plan.update(active=True, lead=0.0, take=take, audio_start=start,
                    audio_end=end if looped else start + take, looped=looped,
                    gap_leading=0.0, gap_trailing=duration - take)
    take = plan["take"]
    if plan["active"] and cfg["fade_out"] and take > 0.06:
        fade = min(FADE_SECONDS, take / 2.0)
        plan["fade"] = fade
        plan["fade_start"] = plan["lead"] + take - fade
    return plan


def _s(value):
    return f"{float(value):.6f}"


def _volume_pct(pct):
    return max(0.0, min(1.0, float(pct) / 100.0))


def _custom_chain(plan, audio_volume, input_label="[1:a]"):
    """Filter chain that cuts/gains/loops the imported audio and pads it to the full piece."""
    d = plan["video_duration"]
    take = plan["take"]
    chain = (f"{input_label}atrim=start={_s(plan['audio_start'])}:end={_s(plan['audio_end'])}"
             f",asetpts=PTS-STARTPTS,aresample=48000:async=1,volume={_volume_pct(audio_volume):.4f}")
    if plan["looped"]:
        samples = max(1, int(round((plan["audio_end"] - plan["audio_start"]) * 48000)))
        chain += f",aloop=loop=-1:size={samples},atrim=0:{_s(take)},asetpts=PTS-STARTPTS"
    else:
        chain += f",atrim=0:{_s(take)},asetpts=PTS-STARTPTS"
    if plan["fade"] > 0.0:
        chain += f",afade=t=out:st={_s(plan['fade_start'])}:d={_s(plan['fade'])}"
    if plan["lead"] > 0.001:
        chain += f",adelay={int(round(plan['lead'] * 1000))}:all=1"
    chain += f",apad=whole_dur={_s(d)},atrim=0:{_s(d)},asetpts=PTS-STARTPTS[cust]"
    return chain


def _finish_graph(custom_chain, plan, orig_chain, mode, orig_volume):
    """Combine the original audio (already faded per clip in the base) with `[cust]`."""
    parts = []
    if custom_chain:
        parts.append(custom_chain)
    d = plan["video_duration"]
    use_original = mode == "mix" and orig_chain is not None
    orig_text = (f"{orig_chain or ''}aresample=48000:async=1,volume={_volume_pct(orig_volume):.4f}"
                 f",atrim=0:{_s(d)},asetpts=PTS-STARTPTS,apad=whole_dur={_s(d)},atrim=0:{_s(d)}")
    if custom_chain:
        if use_original:
            parts.append(orig_text + "[orig]")
            parts.append(
                "[orig][cust]amix=inputs=2:duration=first:normalize=0:dropout_transition=0"
                f",alimiter=limit={LIMIT}:level=false[aout]")
        else:
            parts.append("[cust]anull[aout]")
    elif orig_chain is not None:
        parts.append(orig_text + "[aout]")
    else:
        parts.append(f"anullsrc=r=48000:cl=stereo,atrim=0:{_s(d)},asetpts=PTS-STARTPTS[aout]")
    return ";".join(parts)


def apply_audio_to_mp4(mp4_path, cfg, piece, orig_has_audio, progress=None):
    """Replace the audio track of `mp4_path` in place using the custom audio settings.

    Returns True when the file was rewritten, False when the configuration asks for the
    original track (or has no custom file in original mode).
    """
    cfg = normalize(cfg)
    if cfg["mode"] == "original":
        return False
    mp4_path = Path(mp4_path)
    if cfg["mode"] in ("mix", "replace"):
        if not cfg["file"]:
            raise AudioError("尚未选择音频文件，请重新选择或改用原声。")
        info = probe_audio(cfg["file"])
        plan = plan_piece(cfg, piece, info["duration"], orig_has_audio)
        if not plan["active"]:
            return False
        graph = _finish_graph(_custom_chain(plan, cfg["audio_volume"]), plan, "[0:a:0]" if orig_has_audio else None,
                              cfg["mode"], cfg["orig_volume"])
        tmp = mp4_path.with_name(mp4_path.stem + ".audio.tmp.mp4")
        cmd = [media._tool("ffmpeg"), "-hide_banner", "-nostdin", "-y", "-v", "error",
               "-i", str(mp4_path), "-i", str(Path(cfg["file"]).resolve()),
               "-filter_complex", graph, "-map", "0:v:0", "-map", "[aout]",
               "-map_metadata", "-1", "-map_chapters", "-1",
               "-c:v", "copy", "-c:a", "aac", "-b:a", "160k", "-ar", "48000", "-ac", "2",
               "-movflags", "+faststart", str(tmp)]
        if progress:
            progress(0.0, "正在写入自定义音频")
        try:
            result = subprocess.run(cmd, capture_output=True, stdin=subprocess.DEVNULL,
                                    creationflags=media._FLAGS, timeout=900)
            if result.returncode or not tmp.is_file() or tmp.stat().st_size <= 0:
                detail = result.stderr.decode("utf-8", "replace")[-400:].strip()
                raise AudioError("写入自定义音频失败，请检查音频文件或改用原声。" + (" " + detail if detail else ""))
            os.replace(tmp, mp4_path)
        finally:
            try:
                tmp.unlink(missing_ok=True)
            except OSError:
                pass
        if progress:
            progress(1.0, "自定义音频已写入")
        return True
    return False


def _base_audio_chain(clips):
    """Filter chains that reproduce the original-audio cut + 0.3 s fades for an audition."""
    count = len(clips)
    chains = []
    labels = []
    for i, (a, b) in enumerate(clips):
        sec = b - a
        text = f"[0:a:0]atrim=start={_s(a)}:end={_s(b)},asetpts=PTS-STARTPTS,aresample=48000:async=1"
        if count > 1:
            fade = min(ORIGINAL_FADE, sec / 2.0)
            if fade >= 0.04:
                if i > 0:
                    text += f",afade=t=in:st=0:d={_s(fade)}"
                if i < count - 1:
                    text += f",afade=t=out:st={_s(max(0.0, sec - fade))}:d={_s(fade)}"
        if count == 1:
            text += "[base]"
        else:
            text += f"[b{i}]"
            labels.append(f"[b{i}]")
        chains.append(text)
    if count > 1:
        chains.append("".join(labels) + f"concat=n={count}:v=0:a=1[base]")
    return ";".join(chains), "[base]"


def render_audition(cfg, piece, source_path, clips, orig_has_audio, out_path, progress=None):
    """Render an audio-only preview (.m4a) with the exact cut, gains and fades of the export."""
    cfg = normalize(cfg)
    duration = max(0.0, float(piece.get("duration", 0.0)))
    if duration <= 0 or not clips:
        raise AudioError("没有可试听的片段。")
    mode = cfg["mode"]
    parts = []
    orig_label = None
    if orig_has_audio and mode != "replace":
        chain, orig_label = _base_audio_chain(clips)
        parts.append(chain)
    custom_chain = None
    plan = None
    if mode in ("mix", "replace"):
        if not cfg["file"]:
            raise AudioError("尚未选择音频文件，请重新选择或改用原声。")
        info = probe_audio(cfg["file"])
        plan = plan_piece(cfg, piece, info["duration"], orig_has_audio)
        if not plan["active"]:
            raise AudioError("没有可试听的导入音频。")
        custom_chain = _custom_chain(plan, cfg["audio_volume"])
    if not orig_has_audio and mode == "original":
        raise AudioError("原片没有声音可试听；选择导入音频后可以试听合成效果。")
    audio_input = custom_chain is not None
    if orig_label is not None and custom_chain is not None:
        parts.append(custom_chain)
        parts.append(
            f"{orig_label}aresample=48000:async=1,volume={_volume_pct(cfg['orig_volume']):.4f}"
            f",atrim=0:{_s(duration)},asetpts=PTS-STARTPTS,apad=whole_dur={_s(duration)},atrim=0:{_s(duration)}[orig]")
        parts.append("[orig][cust]amix=inputs=2:duration=first:normalize=0:dropout_transition=0"
                     f",alimiter=limit={LIMIT}:level=false[aout]")
    elif orig_label is not None:
        parts.append(f"{orig_label}aresample=48000:async=1,atrim=0:{_s(duration)},asetpts=PTS-STARTPTS,apad=whole_dur={_s(duration)},atrim=0:{_s(duration)}[aout]")
    elif custom_chain is not None:
        parts.append(custom_chain)
        parts.append("[cust]anull[aout]")
    else:
        raise AudioError("没有可试听的音频。")
    graph = ";".join(parts)
    out_path = Path(out_path)
    out_path.parent.mkdir(parents=True, exist_ok=True)
    cmd = [media._tool("ffmpeg"), "-hide_banner", "-nostdin", "-y", "-v", "error",
           "-i", str(Path(source_path).resolve())]
    if audio_input:
        cmd += ["-i", str(Path(cfg["file"]).resolve())]
    cmd += ["-filter_complex", graph, "-map", "[aout]", "-vn",
            "-c:a", "aac", "-b:a", "128k", "-ar", "48000", "-ac", "2",
            "-movflags", "+faststart", str(out_path)]
    if progress:
        progress(0.0, "正在生成试听")
    try:
        result = subprocess.run(cmd, capture_output=True, stdin=subprocess.DEVNULL,
                                creationflags=media._FLAGS, timeout=900)
    except (OSError, subprocess.TimeoutExpired) as exc:
        raise AudioError("生成试听失败，请重试或改用原声。") from exc
    if result.returncode or not out_path.is_file() or out_path.stat().st_size <= 0:
        detail = result.stderr.decode("utf-8", "replace")[-300:].strip()
        raise AudioError("生成试听失败。" + (" " + detail if detail else ""))
    if progress:
        progress(1.0, "试听已生成")
    return out_path


def sound_row_summary(cfg, orig_has_audio):
    """Short description shown on the export sheet's sound row."""
    cfg = normalize(cfg)
    mode = cfg["mode"]
    name = Path(cfg["file"]).name if cfg["file"] else ""
    if mode == "original":
        return "保留原声" if orig_has_audio else "原片无声"
    if not cfg["file"]:
        return "请选择音频"
    if mode == "mix":
        if orig_has_audio:
            return f"与原声混合 · {name}"
        return f"添加音频 · {name}"
    return (f"替换原声 · {name}" if orig_has_audio else f"添加音频 · {name}")


def validate_for_ui(cfg, orig_has_audio):
    """Check the configuration before enabling Apply / export. Raises AudioError."""
    cfg = normalize(cfg)
    if cfg["mode"] == "original":
        return True
    if not cfg["file"]:
        raise AudioError("请选择音频文件。")
    info = probe_audio(cfg["file"])
    end = cfg["end"] if cfg["end"] is not None else info["duration"]
    if cfg["start"] >= min(end, info["duration"]) - 0.02:
        raise AudioError("音频起点超出音频时长，请调整音频起点。")
    return True


def piece_for_clips(layout, clips, hit_time=None):
    """Build the audio piece descriptor for merged ranges or a single per-hit clip."""
    if layout == "merged":
        return {"layout": "merged", "source_start": clips[0][0] if clips else 0.0,
                "duration": sum(b - a for a, b in clips)}
    a, b = clips[0]
    return {"layout": "per_hit", "source_start": a, "duration": b - a, "hit_time": hit_time}


def coverage_warnings(cfg, clips, audio_duration, orig_has_audio, separate):
    """Human-readable notes for the sound dialog (short audio, gaps, silent original)."""
    cfg = normalize(cfg)
    notes = []
    if cfg["mode"] == "original":
        return notes
    if not orig_has_audio and cfg["mode"] == "mix":
        notes.append("原片无声：混合将只写入导入音频，余段静音。")
    if not clips or not cfg["file"]:
        return notes
    if separate:
        if cfg["per_hit_sync"] == "source":
            gaps = []
            for i, (a, b) in enumerate(clips):
                piece = piece_for_clips("per_hit", [(a, b)])
                try:
                    plan = plan_piece(cfg, piece, audio_duration, orig_has_audio)
                except AudioError:
                    gaps.append(f"第 {i + 1} 球完全无配音")
                    continue
                if plan["gap_leading"] > 0.05 or plan["gap_trailing"] > 0.05:
                    parts = []
                    if plan["gap_leading"] > 0.05:
                        parts.append(f"开头 {plan['gap_leading']:.1f} 秒")
                    if plan["gap_trailing"] > 0.05:
                        parts.append(f"结尾 {plan['gap_trailing']:.1f} 秒")
                    gaps.append(f"第 {i + 1} 球" + "、".join(parts) + "无配音")
            if gaps:
                tail = "保留原声" if (orig_has_audio and cfg["mode"] == "mix") else "静音"
                notes.append("同步空缺：" + "；".join(gaps) + f"（{tail}）。")
        else:
            first = clips[0]
            piece = piece_for_clips("per_hit", first)
            try:
                plan = plan_piece(cfg, piece, audio_duration, orig_has_audio)
                avail = (cfg["end"] or audio_duration) - cfg["start"]
                if avail < piece["duration"] - 0.05 and not plan["looped"]:
                    mode = "保留原声" if orig_has_audio and cfg["mode"] == "mix" else "静音"
                    if cfg["kind"] == "music":
                        notes.append(f"音频比片段短 {piece['duration'] - avail:.1f} 秒：不自动循环，余段{mode}；可手动勾选循环。")
                    else:
                        notes.append(f"音频比片段短 {piece['duration'] - avail:.1f} 秒：不自动循环，余段{mode}。")
            except AudioError as exc:
                notes.append(str(exc))
        return notes
    # merged
    total = sum(b - a for a, b in clips)
    avail = (cfg["end"] or audio_duration) - cfg["start"]
    if avail < total - 0.05:
        if cfg["loop"] and cfg["kind"] == "music":
            notes.append(f"音频将在选定范围内循环，覆盖成片 {fmt(total)}。")
        else:
            tail = "保留原声" if orig_has_audio and cfg["mode"] == "mix" else "静音"
            if cfg["kind"] == "music":
                notes.append(f"音频比成片短 {total - avail:.1f} 秒：不自动循环，余段{tail}；可手动勾选循环。")
            else:
                notes.append(f"音频比成片短 {total - avail:.1f} 秒：不自动循环，余段{tail}。")
    return notes
