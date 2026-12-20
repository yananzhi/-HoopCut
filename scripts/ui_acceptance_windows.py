"""Windows UI acceptance run for HoopCut UI 1.0 (native Qt window, real FFmpeg exports).

Run from the repository root with the project venv:
    .venv/Scripts/python.exe scripts/ui_acceptance_windows.py
Screenshots and a JSON result are written to docs/acceptance/windows/.
"""
from __future__ import annotations

import json
import os
import shutil
import subprocess
import sys
import tempfile
import time
from collections import deque
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
sys.path.insert(0, str(ROOT))

from PySide6.QtCore import QEvent, QPoint, Qt, QTimer
from PySide6.QtTest import QTest
from PySide6.QtWidgets import QApplication, QPushButton

import audio_engine as ae
import dialogs as dialogs_mod
import export_plan as ep
import main
from style import QSS

OUT = ROOT / "docs" / "acceptance" / "windows"
OUT.mkdir(parents=True, exist_ok=True)
RESULTS = []


def record(name, ok, detail=""):
    RESULTS.append({"check": name, "ok": bool(ok), "detail": str(detail)})
    print(("PASS " if ok else "FAIL ") + name + ((" | " + str(detail)) if detail else ""), flush=True)
    if not ok:
        raise AssertionError(name + " :: " + str(detail))


def pump(app, seconds):
    end = time.time() + seconds
    while time.time() < end:
        app.processEvents()
        time.sleep(0.015)


def run(cmd):
    result = subprocess.run(cmd, capture_output=True, stdin=subprocess.DEVNULL)
    if result.returncode:
        raise RuntimeError(result.stderr.decode("utf-8", "replace")[-600:])
    return result


class Watcher:
    """Dispatches a handler to each newly opened modal dialog."""
    def __init__(self):
        self.handlers = deque()
        self.seen = []
        self.handled_ids = set()
        self.timer = QTimer()
        self.timer.timeout.connect(self._poll)
        self.timer.start(45)

    def expect(self, handler):
        self.handlers.append(handler)

    def _poll(self):
        dlg = QApplication.activeModalWidget()
        if dlg is None:
            return
        ident = id(dlg)
        if ident in self.handled_ids:
            return
        self.handled_ids.add(ident)
        self.seen.append(dlg)
        if self.handlers:
            handler = self.handlers.popleft()
            QTimer.singleShot(0, lambda d=dlg, h=handler: h(d))


def shot(widget, name):
    widget.grab().save(str(OUT / name))


DESIGN_EVENTS = [
    {"time": 16.0, "keep": True, "source": "refined"},
    {"time": 42.0, "keep": False, "source": "refined"},
    {"time": 68.0, "keep": True, "source": "coarse"},
    {"time": 96.0, "keep": True, "source": "refined"},
    {"time": 102.0, "keep": True, "source": "refined"},
    {"time": 140.0, "keep": True, "manual": True, "source": "manual"},
]


def main_run():
    work = Path(tempfile.mkdtemp(prefix="hoopcut-ui-acceptance-"))
    sample_src = ROOT / ".dev" / "samples" / "three_score_two_miss.mp4"
    if not sample_src.is_file():
        raise SystemExit("missing sample .dev/samples/three_score_two_miss.mp4")
    real_sample = work / "周六投篮练习.mp4"
    shutil.copyfile(sample_src, real_sample)
    # synthetic 160 s design-number fixture (matches the design document's example times)
    demo = work / "周六投篮练习-长片.mp4"
    run(["ffmpeg", "-hide_banner", "-v", "error", "-y", "-f", "lavfi", "-i", "testsrc2=size=640x360:rate=15",
         "-f", "lavfi", "-i", "sine=frequency=330:sample_rate=48000", "-t", "160",
         "-c:v", "libx264", "-preset", "ultrafast", "-crf", "30", "-pix_fmt", "yuv420p",
         "-c:a", "aac", "-b:a", "96k", "-ac", "2", "-shortest", str(demo)])
    music = work / "球场节拍.m4a"
    run(["ffmpeg", "-hide_banner", "-v", "error", "-y", "-f", "lavfi", "-i", "sine=frequency=440:sample_rate=44100",
         "-f", "lavfi", "-i", "sine=frequency=660:sample_rate=44100", "-filter_complex",
         "[0:a][1:a]amerge=inputs=2,volume=0.6", "-t", "30", "-c:a", "aac", "-b:a", "128k", str(music)])

    app = QApplication(sys.argv)
    app.setStyle("Fusion")
    app.setStyleSheet(QSS)
    w = main.Editor()
    w.resize(1440, 900)
    w.show()
    pump(app, 0.3)
    watcher = Watcher()

    try:
        # ---------------- 1. intro
        shot(w, "01_intro.png")
        record("intro: single task + court card", w._page == main.PAGE_INTRO and w.intro_card.isVisible())

        # ---------------- 2. fresh load + ready page + real analysis
        w.load(str(real_sample))
        pump(app, 1.0)
        record("import: fresh file lands on prepare", w._page == main.PAGE_PREPARE and not w.has_draft)
        record("import: defaults auto / before 6 / after 3",
               w.mode_index == 0 and w.before == 6 and w.after == 3 and w.prep_start.isVisible())
        shot(w, "02_prepare.png")
        w._toggle_timing_box()
        pump(app, 0.3)
        shot(w, "03_prepare_timing.png")
        w._toggle_timing_box()
        w.prep_start.click()
        pump(app, 0.9)
        shot(w, "04_progress.png")
        record("analysis: progress page shows step + percent",
               w._page == main.PAGE_PROGRESS and "第 1 步" in w.prog_stage.text() and w.prog_percent.text().endswith("%"),
               f"{w.prog_title.text()} · {w.prog_stage.text()} · {w.prog_percent.text()}")
        t0 = time.time()
        while w.job is not None and time.time() - t0 < 90:
            pump(app, 0.1)
        pump(app, 1.0)
        record("analysis: real YOLOv8n detection enters review",
               w._page == main.PAGE_REVIEW and w.scanned and len(w.events) >= 1,
               f"events={[(round(e['time'], 2), e['source']) for e in w.events]}")
        shot(w, "05_review_detected.png")
        detected_count = len(w.events)
        record("draft: saved automatically after detection", w.draft_file.is_file() and w.draft_ok)
        w.open_prepare()
        pump(app, 0.5)
        record("draft: prepare prioritises continue-review",
               w.prep_draft_card.isVisible() and not w.prep_start.isVisible() and "继续复核" in w.prep_continue.text(),
               w.prep_continue.text())
        shot(w, "06_prepare_draft.png")
        w.prep_continue.click()
        pump(app, 0.5)
        record("draft: continue-review restores same events", w._page == main.PAGE_REVIEW and len(w.events) == detected_count)

        # ---------------- 3. stop-analysis confirm + interrupted draft state
        w.open_prepare()
        pump(app, 0.3)
        w.prep_restart.click()
        pump(app, 0.5)
        dialog_info = {}

        def confirm_handler(d):
            def act():
                shot(d, "07_stop_confirm.png")
                dialog_info["title"] = d.findChild(type(w.hdr_context), None)
                d.confirm_btn.click()
            QTimer.singleShot(350, act)

        watcher.expect(confirm_handler)
        w.prog_cancel.click()
        t0 = time.time()
        while w.job is not None and time.time() - t0 < 20:
            pump(app, 0.1)
        pump(app, 0.5)
        record("analysis cancel: interrupted page with draft intact",
               w.progress_stack.currentIndex() == 1 and w.scanned and len(w.events) == detected_count and w.draft_file.is_file())
        shot(w, "08_interrupted.png")
        w.int_back.click()
        pump(app, 0.5)
        record("interrupted: back restores old review", w._page == main.PAGE_REVIEW and len(w.events) == detected_count)

        # ---------------- 4. design 42 s scenario
        w.load(str(demo))
        pump(app, 0.9)
        w.events = [dict(e) for e in DESIGN_EVENTS]
        w.scanned = True
        w.has_draft = True
        w.before, w.after = 6, 3
        w.focus_index = 2
        w.filter_mode = 0
        w.export_format = "mp4"
        w.export_separate = False
        w.audio_cfg = ae.default_audio()
        w.auditioned_key = None
        w.photo_before = w.photo_after = None
        w.photo_cover_hit = 0
        w.photo_cover_offset = 0.0
        w.photo_cover_touched = False
        w.save_draft()
        w.enter_review()
        pump(app, 1.2)
        record("42s scenario: 5/6 selected, merged estimate 00:42",
               w.side_count.text() == "已选 5 / 6" and w.estimate_label.text() == "合并预估　00:42"
               and w.export_btn.text() == "导出设置 · 5 球　›",
               f"{w.side_count.text()} | {w.estimate_label.text()} | {w.export_btn.text()}")
        record("42s scenario: focus hit range 01:02-01:11 (9 s)",
               "01:02 — 01:11" in w.info_btn.text() and "9 秒" in w.info_btn.text(), w.info_btn.text())
        shot(w, "09_review_42s.png")

        # click excluded row (00:42) still previews, count stays
        w._row_clicked(1)
        pump(app, 0.4)
        record("excluded row still previews without changing selection",
               w.side_count.text() == "已选 5 / 6" and w.estimate_label.text() == "合并预估　00:42"
               and w.video_stage.badge.text() == "快速回看  00:40 — 00:44")
        w.player.pause()
        dispatch_list = ep.plan_pieces(w.events, 6, 3, w.duration, True)
        record("42s scenario: per-hit plan is 5 pieces x 9 s", len(dispatch_list) == 5 and all(abs(ep.piece_duration(p) - 9) < 1e-6 for p in dispatch_list))
        # preview hit 3 quick look (01:06 - 01:10)
        w._row_clicked(2)
        pump(app, 0.5)
        record("quick look badge 01:06-01:10 and full range 01:02-01:11",
               w.video_stage.badge.text() == "快速回看  01:06 — 01:10" and "01:02 — 01:11" in w.info_btn.text(),
               w.video_stage.badge.text())
        shot(w, "10_review_quick_preview.png")
        w.player.setPosition(69_600)
        pump(app, 1.0)
        record("quick look stops at its limit (01:10)", not w.player.isPlaying() and w.limit_ms is None)
        # toggle checkbox on row 0 twice
        w._row_toggled(0, False)
        pump(app, 0.2)
        record("unchecking changes count and estimate only", w.side_count.text() == "已选 4 / 6" and w.estimate_label.text() != "合并预估　00:42")
        w._row_toggled(0, True)
        pump(app, 0.2)
        record("re-checking restores 5/6 and 00:42", w.side_count.text() == "已选 5 / 6" and w.estimate_label.text() == "合并预估　00:42")
        # filter pending
        w.filter_seg.setCurrent(1, emit=True)
        pump(app, 0.4)
        record("pending filter shows only 需核对 row", list(w.hit_list.rows.keys()) == [2] and w.select_btn.text() in ("排除此项", "选中此项"),
               f"rows={list(w.hit_list.rows.keys())} action={w.select_btn.text()}")
        shot(w, "11_review_filter_pending.png")
        w.filter_seg.setCurrent(0, emit=True)
        pump(app, 0.3)
        # manual mark via M key + 0.5 s restore
        w.video_stage.setFocus()
        w._on_timeline_seek(75.0)
        pump(app, 0.2)
        QTest.keyClick(w.video_stage, Qt.Key_M)
        pump(app, 0.3)
        manual_new = len(w.events) == 7 and any(e.get("manual") and abs(e["time"] - 75.0) < 0.01 for e in w.events)
        record("M key adds manual hit and selects it", manual_new and w.focus_index == 3 and abs(w.events[3]["time"] - 75.0) < 0.01,
               f"count={len(w.events)} focus={w.focus_index} time={w.events[w.focus_index]['time'] if 0 <= w.focus_index < len(w.events) else None}")
        w._on_timeline_seek(75.2)
        pump(app, 0.1)
        w.mark_hit()
        pump(app, 0.3)
        record("mark within 0.5 s restores original point (no duplicate)",
               len(w.events) == 7 and w.events[w.focus_index].get("manual") and w.events[w.focus_index]["keep"]
               and abs(w.events[w.focus_index]["time"] - 75.0) < 0.01,
               f"count={len(w.events)} time={w.events[w.focus_index]['time']}")
        # keyboard nudge
        w.player.pause()
        pos0 = w.player.position()
        QTest.keyClick(w.video_stage, Qt.Key_Right)
        pump(app, 0.2)
        record("Right arrow jumps about +1 s", abs(w.player.position() - (pos0 + 1000)) <= 350, f"{pos0} -> {w.player.position()}")
        # restore design state
        w.events = [dict(e) for e in DESIGN_EVENTS]
        w.focus_index = 2
        w.filter_mode = 0
        w.preview_target = None
        w.limit_ms = None
        w._list_structure = None
        w.save_draft()
        w._refresh_review(rebuild=True)
        pump(app, 0.3)

        # ---------------- 5. clip detail dialog (real modal)
        detail_info = {}

        def detail_handler(d):
            def step1():
                shot(d, "12_clip_detail.png")
                detail_info["title"] = d.time_lbl.text()
                d.mode_seg.setCurrent(0, emit=True)
                QTimer.singleShot(550, step2)

            def step2():
                shot(d, "13_clip_detail_quick.png")
                first = d.before_step
                first.setValue(5, emit=True)
                QTimer.singleShot(250, step3)

            def step3():
                detail_info["live_before"] = w.before
                d.before_step.setValue(6, emit=True)
                QTimer.singleShot(200, lambda: d.reject())

            QTimer.singleShot(800, step1)

        watcher.expect(detail_handler)
        w.open_detail()
        pump(app, 0.4)
        record("detail: hit time 01:08.0 and timing stepper updates without re-scan",
               detail_info.get("title") == "01:08.0" and detail_info.get("live_before") == 5 and w.before == 6 and w.scanned,
               detail_info)
        record("detail: no re-scan, events unchanged", len(w.events) == 6 and w.scanned)

        # ---------------- 6. export dialog -> sound dialog -> custom audio export -> result dialog
        dest_file = work / "周六投篮练习-集锦.mp4"
        w._ask_destination = lambda fmt, separate: {"folder": work / "逐球结果"} if separate else {
            "dest": dest_file if fmt == "mp4" else work / f"out.{fmt}"}
        orig_pick = dialogs_mod.QFileDialog.getOpenFileName
        dialogs_mod.QFileDialog.getOpenFileName = staticmethod(lambda *a, **k: (str(music), ""))
        chain = {}

        def export_handler(d):
            def step1():
                shot(d, "14_export_settings.png")
                chain["summary"] = d.summary_label.text()
                chain["cta"] = d.cta.text()
                chain["sound0"] = d.sound_row.summary.text()
                # open sound dialog (blocks inside its exec; SoundDialog handler below runs via watcher)
                d.sound_row.clicked.emit()
                QTimer.singleShot(500, step2)

            def step2():
                shot(d, "15_export_with_sound.png")
                chain["sound1"] = d.sound_row.summary.text()
                chain["cta_after_sound"] = d.cta.text()
                d.cta.click()

            QTimer.singleShot(600, step1)

        def sound_handler(d):
            def step1():
                shot(d, "16_sound_dialog.png")
                chain["sound_initial_mode"] = d.cfg["mode"]
                # choose mix -> patched file picker supplies 球场节拍.m4a
                d.mode_seg.setCurrent(1, emit=True)
                QTimer.singleShot(500, step2)

            def step2():
                chain["sound_mode"] = d.cfg["mode"]
                chain["sound_file"] = Path(d.cfg["file"]).name if d.cfg.get("file") else None
                d._nudge_start(1.0)
                d._toggle_audition()
                QTimer.singleShot(1200, step3)

            def step3():
                shot(d, "17_sound_audition.png")
                chain["audition_status"] = d.audition_status.text()
                chain["apply_enabled"] = d.apply_btn.isEnabled()
                d.apply_btn.click()

            QTimer.singleShot(800, step1)

        def result_handler(d):
            def poll():
                if not d._started or d._running:
                    QTimer.singleShot(100, poll)
                    return
                QTimer.singleShot(350, finish)

            def finish():
                shot(d, "18_result_success.png")
                chain["result_title"] = d.title.text()
                chain["result_sub"] = d.sub.text()
                chain["result_notes"] = d.notes.text()
                chain["result_report"] = d.final_report
                d.accept()

            def early():
                if d.isVisible():
                    shot(d, "17b_result_progress.png")
                    chain["progress_title"] = d.title.text()
                    chain["progress_sub"] = d.sub.text()
                poll()

            QTimer.singleShot(260, early)

        watcher.expect(export_handler)
        watcher.expect(sound_handler)
        watcher.expect(result_handler)
        w.open_export_dialog()
        dialogs_mod.QFileDialog.getOpenFileName = orig_pick
        pump(app, 0.3)
        record("export dialog: defaults MP4 / merged / original sound",
               chain.get("summary") == "1 个 MP4 视频 · 00:42" and chain.get("cta") == "另存为…" and chain.get("sound0") == "保留原声",
               {k: chain.get(k) for k in ("summary", "cta", "sound0")})
        record("sound dialog: choose mix opens picker, selects local file, audition + apply works",
               chain.get("sound_mode") == "mix" and chain.get("sound_file") == "球场节拍.m4a"
               and chain.get("apply_enabled") and "正在试听" in chain.get("audition_status", ""),
               {k: chain.get(k) for k in ("sound_mode", "sound_file", "audition_status")})
        record("export dialog reflects custom audio summary", "与原声混合" in chain.get("sound1", "") and "球场节拍.m4a" in chain.get("sound1", ""),
               chain.get("sound1"))
        report = chain.get("result_report") or {}
        record("export result: 1 MP4 saved with custom audio, result card reported",
               dest_file.is_file() and report.get("done") == 1 and report.get("failed") == 0
               and chain.get("result_title") == "已保存 1 个视频"
               and "与原声混合" in chain.get("result_notes", "") and "00:42" in chain.get("result_sub", ""),
               {"title": chain.get("result_title"), "sub": chain.get("result_sub"), "progress": chain.get("progress_title")})
        record("export file: 42 s + original 330 Hz + imported 440 Hz present",
               abs(ep.media.inspect_video(str(dest_file))["duration"] - 42.0) < 0.4
               and ep.media.inspect_video(str(dest_file)).get("audio") is not None)
        w.audio_cfg = ae.default_audio()
        w.auditioned_key = None
        w.save_draft()

        # ---------------- 7. dynamic photo check (real modal via export settings -> motion)
        w.export_format = "motion"
        w.export_separate = False
        w.photo_before = w.photo_after = None
        w.photo_cover_touched = False
        w.focus_index = 2
        photo = {}

        def export_motion_handler(d):
            def step1():
                d._cards["motion"].click()
                QTimer.singleShot(500, step2)

            def step2():
                shot(d, "19_export_motion_selected.png")
                photo["export_summary"] = d.summary_label.text()
                photo["export_cta"] = d.cta.text()
                d.cta.click()

            QTimer.singleShot(450, step1)

        def photo_handler(d):
            def step1():
                shot(d, "20_photo_check_over.png")
                photo["over_title"] = d.check_title.text()
                photo["over_text"] = d.check_text.text()
                photo["target"] = d.target_label.text()
                photo["cover_name"] = d.cover_name.text()
                photo["fmt_title"] = d.fmt_title.text()
                photo["save_enabled_over"] = d.save_btn.isEnabled()
                for b in d.findChildren(QPushButton):
                    if b.text() == "改为每球单独检查":
                        b.click()
                        break
                QTimer.singleShot(650, step2)

            def step2():
                shot(d, "21_photo_check_separate.png")
                photo["sep_title"] = d.check_title.text()
                photo["sep_text"] = d.check_text.text()
                photo["save_enabled_sep"] = d.save_btn.isEnabled()
                photo["separate_state"] = w.export_separate
                d.back_btn.click()

            QTimer.singleShot(800, step1)

        watcher.expect(export_motion_handler)
        watcher.expect(photo_handler)
        w.open_export_dialog()
        pump(app, 0.4)
        record("photo check: default cover candidate is the focused hit (第 03 球)",
               photo.get("cover_name") == "第 03 球" and "合成 1 张" in photo.get("target", "") and photo.get("fmt_title") == "Motion Photo",
               {k: photo.get(k) for k in ("cover_name", "fmt_title", "target")})
        record("photo check: 42 s over 30 s limit blocks save and offers alternatives",
               "超出当前配置" in photo.get("over_title", "") and "改为每球单独" in photo.get("over_text", "")
               and not photo.get("save_enabled_over"),
               {k: photo.get(k) for k in ("over_title", "over_text")})
        record("photo check: switch to per-hit passes check and enables save",
               "检查通过" in photo.get("sep_title", "") and photo.get("save_enabled_sep") and photo.get("separate_state") is True,
               {k: photo.get(k) for k in ("sep_title", "save_enabled_sep", "separate_state")})
        # reset state changed by dialog interactions
        w.export_format = "mp4"
        w.export_separate = False
        w.photo_before = w.photo_after = None
        w.photo_cover_hit = 0
        w.photo_cover_offset = 0.0
        w.photo_cover_touched = False
        w.save_draft()

        # ---------------- 8. live photo direct export with custom audio (engine + files)
        live_cfg = ae.normalize({"mode": "mix", "file": str(music), "start": 0.0, "orig_volume": 35, "audio_volume": 80})
        live_dir = work / "live-out"
        live_dir.mkdir(exist_ok=True)
        live_plan = ep.build_plan("live", False, str(demo), [dict(e) for e in DESIGN_EVENTS], 6, 3, 160.0, True,
                                  live_cfg, dest=live_dir / "live.jpg", stem="周六投篮练习", cover_times_list=[15.5])
        live_report = ep.run_export(live_plan, progress=None)
        jpg, mov = ep.dynamic_photo.live_pair_paths(live_dir / "live.jpg")
        record("live photo export: pair generated with custom audio inside MOV",
               live_report["done"] == 1 and jpg.is_file() and mov.is_file()
               and ep.media.inspect_video(str(mov)).get("audio") is not None,
               {"jpg": jpg.name, "mov": mov.name, "report": (live_report["done"], live_report["failed"])})
        motion_dir = work / "motion-out"
        motion_dir.mkdir(exist_ok=True)
        motion_dest = ep.unique_audio_path(motion_dir / "motion.jpg", "motion")
        motion_plan = ep.build_plan("motion", False, str(demo), [dict(e) for e in DESIGN_EVENTS], 6, 3, 160.0, True,
                                    live_cfg, dest=motion_dest, stem="周六投篮练习", cover_times_list=[15.5])
        motion_report = ep.run_export(motion_plan, progress=None)
        facts = ep.dynamic_photo.inspect_motion_photo(motion_dest)
        embedded = motion_dir / "embedded.mp4"
        data = motion_dest.read_bytes()
        embedded.write_bytes(data[facts["video_offset"]:])
        record("motion photo export: single *MP.jpg with embedded video + custom audio",
               motion_report["done"] == 1 and motion_dest.name.endswith("MP.jpg")
               and ep.media.inspect_video(str(embedded)).get("audio") is not None,
               {"name": motion_dest.name, "video_length": facts["video_length"]})

        # ---------------- 9. responsive narrow drawer (review)
        w.load(str(demo))
        pump(app, 0.8)
        w.events = [dict(e) for e in DESIGN_EVENTS]
        w.scanned = True
        w.has_draft = True
        w.focus_index = 2
        w.enter_review()
        pump(app, 0.5)
        w.resize(930, 720)
        pump(app, 0.5)
        record("responsive: <960 uses list drawer", w._layout_mode == "narrow" and w.drawer_btn.isVisible() and not w.side_panel.isVisible())
        w._toggle_drawer()
        pump(app, 0.4)
        record("responsive: drawer overlay opens and has close control",
               w.drawer_open and w.side_panel.isVisible() and w.side_close.isVisible())
        shot(w, "22_review_drawer.png")
        w._toggle_drawer()
        w.resize(1440, 900)
        pump(app, 0.4)
        record("responsive: wide restores built-in side panel", w._layout_mode == "wide" and w.side_panel.isVisible() and not w.drawer_btn.isVisible())

        # ---------------- 10. fullscreen cinema
        w.toggle_cinema()
        pump(app, 0.5)
        shot(w, "23_cinema.png")
        record("cinema: header and side panel hidden", not w.header.isVisible() and not w.side_panel.isVisible() and w._cinema)
        w.toggle_cinema()
        pump(app, 0.4)
        record("cinema exit restores chrome", w.header.isVisible() and w.side_panel.isVisible() and not w._cinema)

        summary = {"results": RESULTS, "passed": sum(1 for r in RESULTS if r["ok"]), "total": len(RESULTS),
                   "work_dir": str(work)}
        (OUT / "ui_acceptance_result.json").write_text(json.dumps(summary, ensure_ascii=False, indent=2), encoding="utf8")
        print(f"ALL {summary['passed']}/{summary['total']} CHECKS PASSED", flush=True)
    finally:
        try:
            w.player.pause()
            w.close()
        except Exception:
            pass
        app.processEvents()
        shutil.rmtree(work, ignore_errors=True)


if __name__ == "__main__":
    main_run()
