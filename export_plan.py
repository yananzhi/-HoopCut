"""Export policy and batch runner shared by the Windows UI and tests.

Keeps the four output formats x merged/per-hit rules, dynamic-photo duration policy, cover
selection, generated asset naming, pre-flight checks, and per-item export / cancel / retry
bookkeeping in one place. No Qt imports here.
"""
from __future__ import annotations

import errno
import math
import os
import re
import shutil
import threading
import time
from pathlib import Path

import audio_engine
import dynamic_photo
import media

FORMATS = {
    "mp4": {
        "name": "MP4 视频", "subtitle": "保留原声或配音", "photo": False, "audio": True,
        "unit": "个", "ext": ".mp4", "target": "Movies / 篮刻", "windows_target": "自选位置",
    },
    "webp": {
        "name": "WebP 动图", "subtitle": "无声 · 循环播放", "photo": False, "audio": False,
        "unit": "份", "ext": ".webp", "target": "Pictures / 篮刻", "windows_target": "自选位置",
    },
    "motion": {
        "name": "Motion Photo", "subtitle": "Android · 开发中", "photo": True, "audio": True,
        "unit": "张", "ext": ".jpg", "target": "Pictures / 篮刻", "windows_target": "自选位置",
    },
    "live": {
        "name": "Live Photo", "subtitle": "iOS · 开发中", "photo": True, "audio": True,
        "unit": "组", "ext": ".jpg", "target": "DCIM / 篮刻", "windows_target": "自选位置",
    },
}
FORMAT_ORDER = ("mp4", "webp", "motion", "live")

# "Current configuration" for the in-development build, not a universal platform limit.
PHOTO_MAX_SECONDS = 30.0
PHOTO_LIMIT_TEXT = "在研版当前配置：单个动态照片最多 30 秒（不是平台通用上限，真机验收后再调整）"


class ExportError(Exception):
    def __init__(self, message, code="error", details=None):
        super().__init__(message)
        self.message = message
        self.code = code
        self.details = details or {}


class ExportCancelled(Exception):
    pass


# --------------------------------------------------------------------------- planning helpers

def intervals(events, before, after, duration, merge=True):
    """Kept ranges in source seconds; overlapping or adjacent ranges merge when requested."""
    result = []
    for hit in sorted(events, key=lambda e: e["time"]):
        if not hit.get("keep", True):
            continue
        a = max(0.0, hit["time"] - before)
        b = min(duration, hit["time"] + after)
        if b <= a:
            continue
        if merge and result and result[-1][1] >= a - 1e-9:
            result[-1] = (result[-1][0], max(result[-1][1], b))
        else:
            result.append((a, b))
    return result


def kept_events(events):
    return sorted([e for e in events if e.get("keep", True)], key=lambda e: e["time"])


def plan_pieces(events, before, after, duration, separate):
    """Return [{"label", "clips": [(a,b)...], "hit_time": t|None}] in output order."""
    kept = kept_events(events)
    if not kept:
        return []
    if separate:
        pieces = []
        for i, hit in enumerate(kept):
            a = max(0.0, hit["time"] - before)
            b = min(duration, hit["time"] + after)
            if b <= a:
                continue
            pieces.append({"label": f"第 {len(pieces) + 1:02d} 球", "clips": [(a, b)],
                           "hit_time": hit["time"], "hit_order": i})
        return pieces
    merged = intervals(kept, before, after, duration, merge=True)
    if not merged:
        return []
    return [{"label": "集锦", "clips": merged, "hit_time": None}]


def piece_duration(piece):
    return sum(b - a for a, b in piece["clips"])


def total_seconds(pieces):
    return sum(piece_duration(p) for p in pieces)


def photo_check(pieces, limit=PHOTO_MAX_SECONDS):
    issues = []
    for piece in pieces:
        d = piece_duration(piece)
        if d > limit + 1e-6:
            issues.append({"label": piece["label"], "duration": d, "over": d - limit})
    total = total_seconds(pieces)
    return {"ok": not issues, "issues": issues, "limit": limit, "total": total}


def cover_times(pieces, separate, cover_hit=0, cover_offset=0.0):
    """Cover position(s) in each output piece's own timeline (seconds)."""
    result = []
    for piece in pieces:
        d = piece_duration(piece)
        if d <= 0.1:
            result.append(d / 2.0)
            continue
        lo, hi = 0.02, max(0.02, d - 0.05)
        if len(piece["clips"]) > 1:
            # merged: pick the goal frame of the chosen kept hit inside its merged clip
            hit_time = piece.get("_cover_hit_time")
            if hit_time is None:
                hit_time = piece["clips"][0][0]
            cursor = 0.0
            target = None
            for a, b in piece["clips"]:
                if a - 1e-6 <= hit_time <= b + 1e-6:
                    target = min(cursor + (hit_time - a) + cover_offset, cursor + (b - a) - 0.05)
                    target = max(cursor + 0.02, target)
                    break
                cursor += b - a
            if target is None:
                target = min(cursor / 2.0, hi)
            result.append(max(lo, min(hi, target)))
        else:
            a, b = piece["clips"][0]
            hit = piece.get("hit_time")
            local = (hit - a) if hit is not None else (b - a) / 2.0
            result.append(max(lo, min(hi, local + cover_offset)))
    return result


def _merged_piece_for_cover(piece, events_kept, cover_hit):
    """Attach the selected hit time used by cover_times for a merged piece."""
    kept = events_kept
    if not kept:
        return dict(piece)
    idx = max(0, min(int(cover_hit), len(kept) - 1))
    out = dict(piece)
    out["_cover_hit_time"] = kept[idx]["time"]
    return out


def cover_times_for(pieces, kept, separate, before, after, duration, cover_hit=0, cover_offset=0.0):
    if not separate and pieces:
        pieces = [_merged_piece_for_cover(pieces[0], kept, cover_hit)]
    return cover_times(pieces, separate, cover_hit, cover_offset)


def cover_source_time(pieces, index, cover_time):
    """Map a cover time in the output piece back to a frame time in the source video."""
    piece = pieces[index]
    local = max(0.0, float(cover_time))
    for a, b in piece["clips"]:
        length = b - a
        if local <= length + 1e-9:
            return a + min(max(0.0, local), length)
        local -= length
    a, b = piece["clips"][-1]
    return max(a, b - 0.05)


# --------------------------------------------------------------------------- naming

def _numbered(path: Path, n: int) -> Path:
    if n <= 1:
        return path
    return path.with_name(f"{path.stem} ({n}){path.suffix}")


def _unique_single(path: Path) -> Path:
    candidate = path
    n = 1
    while candidate.exists():
        n += 1
        candidate = _numbered(path, n)
    return candidate


def unique_audio_path(chosen, format):
    chosen = Path(chosen)
    if format == "mp4":
        return _unique_single(chosen if chosen.suffix.lower() == ".mp4" else chosen.with_name(chosen.name + ".mp4"))
    if format == "webp":
        return _unique_single(chosen if chosen.suffix.lower() == ".webp" else chosen.with_name(chosen.name + ".webp"))
    if format == "motion":
        target = dynamic_photo.motion_photo_path(chosen)
        if not target.exists():
            return target
        stem = target.stem
        n = 2
        while True:
            cand = target.with_name(f"{stem} ({n}).jpg")
            if not cand.exists():
                return cand
            n += 1
    if format == "live":
        jpg, mov = dynamic_photo.live_pair_paths(chosen)
        n = 1
        while True:
            base = jpg.stem if n == 1 else f"{jpg.stem} ({n})"
            cj = jpg.with_name(base + ".jpg")
            cm = jpg.with_name(base + ".mov")
            if not cj.exists() and not cm.exists():
                return cj
            n += 1
    raise ExportError("不支持的导出格式。", "format")


def single_filenames(format, separate, stem, index, pieces=None):
    """Expected display filenames (first element is the main output path name)."""
    if format == "mp4":
        return [f"{stem}-集锦.mp4"] if not separate else [f"进球-{index:03d}.mp4"]
    if format == "webp":
        return [f"{stem}-集锦.webp"] if not separate else [f"进球-{index:03d}.webp"]
    if format == "motion":
        base = f"{stem}-集锦" if not separate else f"进球-{index:03d}"
        return [f"{base}MP.jpg"]
    if format == "live":
        base = f"{stem}-集锦" if not separate else f"进球-{index:03d}"
        return [f"{base}.jpg", f"{base}.mov"]
    raise ExportError("不支持的导出格式。", "format")


def separate_item_path(folder: Path, format, index):
    folder = Path(folder)
    if format == "mp4":
        return folder / f"进球-{index:03d}.mp4"
    if format == "webp":
        return folder / f"进球-{index:03d}.webp"
    if format == "motion":
        return folder / f"进球-{index:03d}MP.jpg"
    if format == "live":
        return folder / f"进球-{index:03d}.jpg"
    raise ExportError("不支持的导出格式。", "format")


def unique_folder(parent: Path, stem: str):
    parent = Path(parent)
    stamp = time.strftime("%Y%m%d-%H%M%S")
    base = re.sub(r'[\\/:*?"<>|]+', "_", stem).strip(" .") or "视频"
    candidate = parent / f"{base}-进球-{stamp}"
    n = 2
    while candidate.exists():
        candidate = parent / f"{base}-进球-{stamp} ({n})"
        n += 1
    return candidate


# --------------------------------------------------------------------------- summaries

def _span_text(d):
    d = max(0.0, float(d))
    if abs(d - round(d)) < 0.05:
        return f"{int(round(d))} 秒"
    return f"{d:.1f} 秒"


def describe_summary(format, separate, pieces):
    meta = FORMATS[format]
    count = len(pieces) if separate else (1 if pieces else 0)
    if count == 0:
        return "尚未选择进球"
    unit = meta["unit"]
    total = total_seconds(pieces)
    durations = [piece_duration(p) for p in pieces]
    if separate:
        if max(durations) - min(durations) < 0.05:
            dur = f"每球 {_span_text(durations[0])}"
        else:
            dur = f"每球 {_span_text(min(durations))}–{_span_text(max(durations))}"
    else:
        dur = audio_engine.fmt(total)
    if format == "mp4":
        return f"{count} 个 MP4 视频 · {dur}"
    if format == "webp":
        return f"{count} 份 WebP 动图 · {dur}"
    if format == "motion":
        span = dur if separate else _span_text(total)
        return f"{count} 张 Motion Photo · {span} · 待检查"
    files = count * 2
    span = dur if separate else _span_text(total)
    return f"{count} 组 Live Photo · 共 {files} 个文件 · {span} · 待检查"


def mode_message(format, separate):
    photo = FORMATS[format]["photo"]
    if photo and separate:
        return "检查单球时长、封面与目标相册。"
    if photo:
        return "整段可能过长，可改为每球单独。"
    if separate:
        return "每球保留完整动作，重叠画面会重复。"
    return "重叠片段连在一起，按时间顺序播放。"


def filename_preview(format, separate, stem, pieces):
    if not pieces:
        return "—"
    if separate:
        n = len(pieces)
        names = single_filenames(format, True, stem, 1)
        tail = " …" if n > 1 else ""
        return " / ".join(names) + tail
    names = single_filenames(format, False, stem, 1)
    return " + ".join(names)


# --------------------------------------------------------------------------- plan

def build_plan(format, separate, source, events, before, after, duration, has_audio, audio,
               dest=None, folder=None, stem=None, cover_times_list=None):
    if format not in FORMATS:
        raise ExportError("不支持的导出格式。", "format")
    if not dest and not folder:
        raise ExportError("尚未选择保存位置。", "dest")
    pieces = plan_pieces(events, before, after, duration, separate)
    if not pieces:
        raise ExportError("还没有选择进球。", "empty")
    source = str(Path(source).resolve())
    stem = stem or Path(source).stem
    cfg = audio_engine.normalize(audio)
    items = []
    if separate:
        folder = Path(folder)
        if cover_times_list is None:
            kept = kept_events(events)
            cover_times_list = cover_times_for(pieces, kept, True, before, after, duration, 0, 0.0)
        for i, piece in enumerate(pieces):
            main = separate_item_path(folder, format, i + 1)
            names = single_filenames(format, True, stem, i + 1)
            audio_piece = audio_engine.piece_for_clips("per_hit", piece["clips"], piece.get("hit_time"))
            items.append({
                "index": i, "number": i + 1, "label": piece["label"], "piece": piece,
                "path": main, "names": names,
                "cover_time": cover_times_list[i] if i < len(cover_times_list) else None,
                "audio_piece": audio_piece,
            })
    else:
        dest = Path(dest)
        names = single_filenames(format, False, stem, 1)
        piece = pieces[0]
        items.append({
            "index": 0, "number": 1, "label": "集锦", "piece": piece,
            "path": dest, "names": names,
            "cover_time": cover_times_list[0] if cover_times_list else None,
            "audio_piece": audio_engine.piece_for_clips("merged", piece["clips"]),
        })
    plan = {
        "format": format, "separate": separate, "source": source, "duration": float(duration),
        "has_audio": bool(has_audio), "audio": cfg, "stem": stem,
        "pieces": pieces, "items": items, "dest": Path(dest) if dest else None,
        "folder": Path(folder) if folder else None,
        "photo_before": before, "photo_after": after,
    }
    return plan


# --------------------------------------------------------------------------- pre-flight

def _human_mb(value):
    return f"{value / 1048576.0:.0f} MB" if value >= 10 * 1048576 else f"{value / 1048576.0:.1f} MB"


def estimate_bytes(plan):
    fmt = plan["format"]
    if fmt == "webp":
        # Size depends heavily on motion; do not pretend to know it.
        return None
    try:
        source = Path(plan["source"])
        size = source.stat().st_size
        duration = float(plan["duration"])
        if duration <= 0 or size <= 0:
            return None
        out_seconds = sum(piece_duration(p) for p in plan["pieces"])
        factor = 1.35 if fmt in ("live", "motion") else 1.2
        return int(size / duration * out_seconds * factor) + 2 * 1024 * 1024
    except Exception:
        return None


def preflight(plan, free_bytes=None):
    cfg = plan["audio"]
    # 1. input
    if not Path(plan["source"]).is_file():
        raise ExportError("源视频已失效或被移动，请重新选择视频。", "input")
    # 2. audio validation (do not silently downgrade); WebP never carries audio
    if FORMATS[plan["format"]]["audio"] and cfg["mode"] != "original":
        if not cfg["file"]:
            raise ExportError("尚未选择音频文件，请重新选择音频或改用原声。", "audio")
        if not Path(cfg["file"]).is_file():
            raise ExportError("音频文件不存在，请重新选择音频或改用原声。", "audio")
        try:
            info = audio_engine.probe_audio(cfg["file"])
            for item in plan["items"]:
                audio_engine.plan_piece(cfg, item["audio_piece"], info["duration"], plan["has_audio"])
        except audio_engine.AudioError as exc:
            raise ExportError(str(exc), "audio") from exc
    # 3. destination availability and space
    target_dir = plan["folder"].parent if plan["separate"] else plan["dest"].parent
    try:
        target_dir.mkdir(parents=True, exist_ok=True)
    except OSError as exc:
        raise ExportError(f"保存位置不可用：{target_dir}（{exc}）", "dest") from exc
    if not os.access(target_dir, os.W_OK):
        raise ExportError(f"保存位置不可写：{target_dir}", "dest")
    if plan["separate"] and plan["folder"].exists():
        try:
            if any(plan["folder"].iterdir()):
                raise ExportError(f"保存位置不可用：文件夹已存在且非空 {plan['folder']}", "dest")
        except OSError as exc:
            raise ExportError(f"保存位置不可用：{plan['folder']}（{exc}）", "dest") from exc
    needed = estimate_bytes(plan)
    if needed:
        try:
            free = int(free_bytes) if free_bytes is not None else shutil.disk_usage(str(target_dir)).free
        except OSError:
            free = None
        if free is not None and free < needed:
            gap = needed - free
            raise ExportError(
                f"空间不足：预计需要 {_human_mb(needed)}，可用 {_human_mb(free)}，缺口约 {_human_mb(gap)}。请清理空间后重试。",
                "space", {"needed": needed, "free": free, "gap": gap})
    return True


# --------------------------------------------------------------------------- batch runner

def _friendly_failure(exc):
    if isinstance(exc, ExportError):
        return exc.message
    if isinstance(exc, audio_engine.AudioError):
        return str(exc)
    if isinstance(exc, OSError):
        if exc.errno == errno.ENOSPC:
            return "空间不足"
        if exc.errno in (errno.EACCES, errno.EPERM):
            return "没有写入权限或保存位置不可用"
        text = exc.strerror or str(exc)
        return text if text else "写入失败"
    if isinstance(exc, subprocess_error()):
        return str(exc)[:300]
    text = str(exc).strip()
    if "No space left" in text or "not enough space" in text.lower():
        return "空间不足"
    return (text or type(exc).__name__)[:400]


def subprocess_error():
    import subprocess
    return subprocess.SubprocessError


def _cleanup_item(plan, item):
    fmt = plan["format"]
    paths = [Path(item["path"])]
    if fmt == "live":
        jpg, mov = dynamic_photo.live_pair_paths(item["path"])
        paths = [jpg, mov]
    for path in paths:
        try:
            if path.is_file():
                path.unlink()
        except OSError:
            pass


def run_export(plan, progress=None, cancel=None, only_indices=None, previous=None):
    """Run all items (or only the failed ones) and return a report.

    progress(overall_fraction, text, completed_count, current_index, current_count)
    cancel: threading.Event-like object with is_set().
    """
    cancel = cancel or threading.Event()
    items = plan["items"]
    fmt = plan["format"]
    previous_items = {}
    if previous:
        previous_items = {it["index"]: dict(it) for it in previous.get("items", [])}
    report_items = []
    for item in items:
        base = previous_items.get(item["index"], {})
        text = base.get("text")
        report_items.append({
            "index": item["index"], "number": item["number"], "label": item["label"],
            "names": list(item["names"]), "path": str(item["path"]),
            "text": text, "status": base.get("status", "pending"),
            "error": base.get("error"),
        })
    to_run = [it for it in report_items if (only_indices is None or it["index"] in set(only_indices))]
    # Never re-run prior successes unless explicitly requested.
    to_run = [it for it in to_run if it["status"] != "done"]
    for it in to_run:
        it.update(status="pending", error=None, text=None)
    report = {"items": report_items, "cancelled": False, "destination": None}
    attempted = len(to_run)
    position = 0
    try:
        if plan["separate"]:
            plan["folder"].mkdir(parents=True, exist_ok=True)
        else:
            plan["dest"].parent.mkdir(parents=True, exist_ok=True)
    except OSError as exc:
        raise ExportError(f"保存位置不可用：{exc}", "dest") from exc

    for it in to_run:
        item = items[it["index"]]
        if cancel.is_set():
            report["cancelled"] = True
            break
        _cleanup_item(plan, item)
        left = attempted - position
        base_overall = (attempted - left) / attempted if attempted else 0.0

        def wrapped(fraction, message, _position=position, _left=left, _item=item, _attempted=attempted):
            if cancel.is_set():
                raise ExportCancelled()
            fraction = max(0.0, min(1.0, float(fraction)))
            overall = (_position + fraction) / max(1, _attempted)
            done_here = sum(1 for x in report_items if x["status"] == "done")
            if progress:
                if _attempted > 1:
                    text = f"正在导出第 {_item['number']} / {len(items)} 个"
                else:
                    text = "正在导出"
                progress(overall, text, done_here, _item["number"], len(items))

        try:
            clip_ranges = [(a, b) for a, b in item["piece"]["clips"]]
            error = None
            try:
                if fmt == "mp4":
                    media.export(plan["source"], str(item["path"]), clip_ranges,
                                 wrapped, audio=plan["audio"], piece=item["audio_piece"])
                elif fmt == "webp":
                    media.export_webp(plan["source"], str(item["path"]), clip_ranges, wrapped)
                elif fmt == "motion":
                    dynamic_photo.export_motion_photo(
                        plan["source"], str(item["path"]), clip_ranges,
                        wrapped, audio=plan["audio"], piece=item["audio_piece"], cover_time=item.get("cover_time"))
                elif fmt == "live":
                    dynamic_photo.export_live_photo(
                        plan["source"], str(item["path"]), clip_ranges,
                        wrapped, audio=plan["audio"], piece=item["audio_piece"], cover_time=item.get("cover_time"))
            except ExportCancelled:
                raise
            except Exception as exc:  # per-item failure is recorded, other items continue
                error = _friendly_failure(exc)
            if error:
                _cleanup_item(plan, item)
                it["status"] = "failed"
                it["error"] = error
            else:
                it["status"] = "done"
                it["error"] = None
            if progress:
                done_here = sum(1 for x in report_items if x["status"] == "done")
                progress((position + 1) / max(1, attempted), "", done_here, it["number"], len(items))
        except ExportCancelled:
            _cleanup_item(plan, item)
            it["status"] = "pending"
            report["cancelled"] = True
            break
        position += 1
    report["destination"] = str(plan["folder"] if plan["separate"] else plan["dest"])
    # Counts across all items (including previous successes when retrying).
    report["done"] = sum(1 for x in report_items if x["status"] == "done")
    report["failed"] = sum(1 for x in report_items if x["status"] == "failed")
    report["pending"] = sum(1 for x in report_items if x["status"] == "pending")
    report["attempted"] = attempted
    report["plan"] = plan
    return report


def retry_indices(report):
    return [it["index"] for it in report["items"] if it["status"] == "failed"]


def report_titles(plan, report):
    """Human-readable names for finished / failed items."""
    out = []
    for it in report["items"]:
        out.append({"number": it["number"], "names": it["names"], "status": it["status"],
                    "error": it.get("error"), "label": it["label"]})
    return out


def find_audio_problems(plan):
    """Return AudioError message if the configured custom audio is not usable, else None."""
    cfg = plan["audio"]
    if cfg["mode"] == "original":
        return None
    try:
        if not cfg["file"]:
            raise audio_engine.AudioError("尚未选择音频文件。")
        info = audio_engine.probe_audio(cfg["file"])
        for item in plan["items"]:
            audio_engine.plan_piece(cfg, item["audio_piece"], info["duration"], plan["has_audio"])
    except audio_engine.AudioError as exc:
        return str(exc)
    return None
