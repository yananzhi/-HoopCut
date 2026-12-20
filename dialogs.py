"""Dialogs for Windows UI 1.0: confirm, hit detail (P4) and custom sound (P10)."""
from __future__ import annotations

import hashlib
import json
import math
import tempfile
import uuid
from pathlib import Path

from PySide6.QtCore import QUrl, Qt, QTimer
from PySide6.QtMultimedia import QAudioOutput, QMediaPlayer
from PySide6.QtWidgets import (QApplication, QFileDialog, QFrame, QHBoxLayout, QLabel, QSizePolicy,
                               QSlider, QVBoxLayout, QWidget)

import audio_engine
from style import (AMBER, BLUE, DIM, LIME, LIME_INK, LINE_SOFT, MUTED, PANEL_2, TEXT, clock,
                   stamp_clock, stamp_precise)
from widgets import (CardDialog, Poster, RangeBars, Segmented, Stepper, WaveformView, button, hbox,
                     hline, icon, icon_button, label, vbox)


def hit_badge(hit):
    if hit.get("manual"):
        return "手动", "blueBadge"
    if hit.get("source") == "coarse":
        return "◇ 需核对", "amberBadge"
    return "自动", "neutralBadge"


def _secs_label(value):
    value = max(0.0, float(value))
    if abs(value - round(value)) < 0.05:
        return f"{int(round(value))} 秒"
    return f"{value:.1f} 秒"


class ConfirmDialog(CardDialog):
    """Modal confirmation; `confirm_text` is the stop/destructive action (ghost by default)."""
    def __init__(self, parent, title, message, confirm_text, keep_text, confirm_primary=False,
                 extra_text=None):
        super().__init__(parent, width=460 if not extra_text else 560)
        self.add_header(title)
        self.body.addWidget(label(message, "muted", wrap=True))
        if extra_text:
            extra = label(extra_text, "notice", wrap=True)
            self.body.addWidget(extra)
        self.confirm_btn = button(confirm_text, "primary" if confirm_primary else "ghost")
        self.keep_btn = button(keep_text, "ghost" if confirm_primary else "primary")
        self.confirm_btn.clicked.connect(self.accept)
        self.keep_btn.clicked.connect(self.reject)
        self.body.addSpacing(4)
        self.body.addLayout(hbox(self.confirm_btn, None, self.keep_btn))
        self.keep_btn.setDefault(True)
        self.keep_btn.setFocus()

    @staticmethod
    def ask(parent, title, message, confirm_text, keep_text, confirm_primary=False, extra_text=None):
        dlg = ConfirmDialog(parent, title, message, confirm_text, keep_text, confirm_primary, extra_text)
        return dlg.exec() == CardDialog.Accepted


class ClipDetailDialog(CardDialog):
    """P4: hit time, 4 s quick look and full export range with a frame strip."""
    def __init__(self, parent, source, hits, index, duration, before, after, thumbs,
                 on_timing_changed, on_preview_full, on_seek):
        super().__init__(parent, width=880)
        self.source = source
        self.hits = hits
        self.index = index
        self.duration = duration
        self.before = int(before)
        self.after = int(after)
        self.thumbs = thumbs
        self.on_timing_changed = on_timing_changed
        self.on_preview_full = on_preview_full
        self.on_seek = on_seek
        self.mode = "full"
        self._gen = 0

        hit = hits[index]
        tag, tag_kind = hit_badge(hit)
        title_row = QHBoxLayout()
        title_row.setSpacing(10)
        title_row.addWidget(label(f"第 {index + 1:02d} 球", "h2"))
        title_row.addWidget(label(tag, tag_kind))
        title_row.addSpacing(4)
        title_row.addWidget(label("进球时刻", "small"))
        self.time_lbl = label(stamp_precise(hit["time"]), "mono")
        title_row.addWidget(self.time_lbl)
        title_row.addStretch(1)
        self.mode_seg = Segmented(["快速回看 · 4 秒", "完整片段 · 9 秒"], 1, compact=True)
        self.mode_seg.setFixedWidth(300)
        self.mode_seg.changed.connect(self._mode_changed)
        title_row.addWidget(self.mode_seg, 0, Qt.AlignVCenter)
        self.close_btn = icon_button("close", "关闭", size=34, icon_size=16)
        self.close_btn.clicked.connect(self.reject)
        title_row.addWidget(self.close_btn)
        self.body.addLayout(title_row)

        self.strip_host = QWidget()
        self.strip_layout = QHBoxLayout(self.strip_host)
        self.strip_layout.setContentsMargins(0, 4, 0, 0)
        self.strip_layout.setSpacing(4)
        self.body.addWidget(self.strip_host)

        self.bars = RangeBars()
        self.body.addWidget(self.bars)
        self.body.addWidget(hline())

        self.before_step = Stepper(self.before, 1, 15, suffix=" 秒")
        self.after_step = Stepper(self.after, 1, 10, suffix=" 秒")
        self.before_step.valueChanged.connect(self._stepper_changed)
        self.after_step.valueChanged.connect(self._stepper_changed)
        self.preview_btn = button("预览完整片段", "plain", icon_name="play", icon_color=TEXT)
        self.preview_btn.clicked.connect(self._preview_full)
        bottom = hbox(
            label("所有片段", "section"),
            label("进球前", "small"), self.before_step,
            label("进球后", "small"), self.after_step,
            None,
            label("调整时长无需重新识别", "tiny"),
            self.preview_btn,
            spacing=8,
        )
        self.body.addLayout(bottom)
        self._refresh()

    def _quick_range(self):
        t = self.hits[self.index]["time"]
        return max(0.0, t - 2.0), min(self.duration, t + 2.0)

    def _full_range(self):
        t = self.hits[self.index]["time"]
        return max(0.0, t - self.before), min(self.duration, t + self.after)

    def _mode_changed(self, index):
        self.mode = "quick" if index == 0 else "full"
        self._refresh()

    def _stepper_changed(self, _value):
        self.before = self.before_step.value()
        self.after = self.after_step.value()
        if self.on_timing_changed:
            self.on_timing_changed(self.before, self.after)
        self._refresh()

    def _preview_full(self):
        if self.on_preview_full:
            self.on_preview_full(self.index)
        self.accept()

    def _refresh(self):
        t = self.hits[self.index]["time"]
        qa, qb = self._quick_range()
        fa, fb = self._full_range()
        qd, fd = qb - qa, fb - fa
        self.mode_seg.blockSignals(True)
        self.mode_seg.setOptionText(0, f"快速回看 · {_secs_label(qd)}")
        self.mode_seg.setOptionText(1, f"完整片段 · {_secs_label(fd)}")
        self.mode_seg.setCurrent(0 if self.mode == "quick" else 1)
        self.mode_seg.blockSignals(False)
        lo, hi = (qa, qb) if self.mode == "quick" else (fa, fb)
        span = max(0.1, hi - lo)
        self.bars.set_data(lo, hi, (qa, qb), (fa, fb))
        while self.strip_layout.count():
            item = self.strip_layout.takeAt(0)
            if item.widget() is not None:
                item.widget().deleteLater()
        self._gen += 1
        gen = self._gen

        def frame_time(i, n):
            if n <= 1:
                return lo
            return lo + span * i / (n - 1)

        if self.mode == "quick":
            n = max(3, min(6, int(round(span)) + 1))
        else:
            n = max(3, min(10, int(round(span)) + 1))
        times = [frame_time(i, n) for i in range(n)]
        for tt in times:
            cell = QWidget()
            v = QVBoxLayout(cell)
            v.setContentsMargins(0, 0, 0, 0)
            v.setSpacing(4)
            poster = Poster(fit="cover", radius=6, bg="#0F1416", show_badge=False)
            poster.setFixedHeight(78)
            poster.set_clickable(True)
            poster.set_note(clock(round(tt)), MUTED)
            poster.clicked.connect(lambda tt=tt: self._click_frame(tt))
            v.addWidget(poster)
            tl = label(clock(round(tt)), "monoSmall")
            tl.setAlignment(Qt.AlignCenter)
            v.addWidget(tl)
            self.strip_layout.addWidget(cell, 1)

            def on_thumb(pix, poster=poster, gen=gen):
                if gen == self._gen and poster is not None:
                    try:
                        poster.set_pixmap(pix)
                    except RuntimeError:
                        pass

            self.thumbs.request(self.source, tt, 220, 132, on_thumb)

    def _click_frame(self, tt):
        if self.on_seek:
            self.on_seek(tt)


class SoundDialog(CardDialog):
    """P10 custom audio editor. Works on a local copy; applies only on 应用并返回."""
    MODES = ("original", "mix", "replace")
    MODE_LABELS = ("仅原声", "与原声混合", "替换原声")

    def __init__(self, parent, cfg, context, on_apply):
        super().__init__(parent, width=900)
        self.ctx = context
        self.cfg = audio_engine.normalize(cfg)
        self.on_apply = on_apply
        self.audio_info = None
        self.peaks = []
        self.audition_key = context.get("auditioned_key")
        self._ever_auditioned = bool(self.audition_key)
        self._temp_files = []
        self._audition_seq = 0
        self._refreshing = False
        self._syncing = False

        self.player = QMediaPlayer(self)
        self.audio_out = QAudioOutput(self)
        self.audio_out.setVolume(1.0)
        self.player.setAudioOutput(self.audio_out)
        self.player.playbackStateChanged.connect(self._playback_changed)
        self.player.errorOccurred.connect(self._playback_error)

        self.subtitle = label("", "muted", wrap=True)
        head = hbox(label("声音", "h2"), None, self._close_button())
        self.body.addLayout(head)
        self.body.addWidget(self.subtitle)

        self.mode_seg = Segmented(self.MODE_LABELS, 0)
        self.mode_seg.changed.connect(self._mode_changed)
        self.body.addWidget(self.mode_seg)

        # ---- file card
        file_card = QFrame()
        file_card.setObjectName("card")
        frow = QHBoxLayout(file_card)
        frow.setContentsMargins(14, 10, 12, 10)
        frow.setSpacing(10)
        mic = QLabel()
        mic.setPixmap(icon("music", 18, LIME).pixmap(18, 18))
        self.file_name = label("尚未选择音频", "section")
        self.file_dur = label("", "monoSmall")
        self.file_btn = button("更换音频", "ghost")
        self.file_btn.setFixedHeight(38)
        self.file_btn.clicked.connect(self._pick_and_store)
        frow.addWidget(mic)
        frow.addWidget(self.file_name, 1)
        frow.addWidget(self.file_dur)
        frow.addWidget(self.file_btn)
        self.body.addWidget(file_card)

        # ---- waveform
        self.wave = WaveformView()
        self.wave.startChanged.connect(self._wave_start_changed)
        self.body.addWidget(self.wave)
        self.start_label = label("音频起点 —", "small")
        self.usage_label = label("使用 —", "small")
        self.start_minus = button("−1 秒", "plain")
        self.start_plus = button("＋1 秒", "plain")
        self.start_minus.clicked.connect(lambda: self._nudge_start(-1.0))
        self.start_plus.clicked.connect(lambda: self._nudge_start(1.0))
        self.body.addLayout(hbox(self.start_label, self.start_minus, self.start_plus, None, self.usage_label, spacing=6))

        # ---- options row
        self.kind_seg = Segmented(["配乐", "解说"], 0, compact=True)
        self.kind_seg.setFixedWidth(150)
        self.kind_seg.changed.connect(self._kind_changed)
        self.loop_btn = button("循环音频", "chip")
        self.loop_btn.setCheckable(True)
        self.loop_btn.clicked.connect(self._loop_clicked)
        self.fade_btn = button("结尾淡出", "chip")
        self.fade_btn.setCheckable(True)
        self.fade_btn.clicked.connect(self._fade_clicked)
        self.loop_hint = label("仅配乐可循环", "tiny")
        self.body.addLayout(hbox(label("音频用途", "small"), self.kind_seg, self.loop_btn, self.fade_btn,
                                 self.loop_hint, None, spacing=8))

        # ---- per-hit sync row
        self.perhit = QFrame()
        self.perhit.setObjectName("cardSoft")
        pv = QVBoxLayout(self.perhit)
        pv.setContentsMargins(14, 10, 14, 10)
        pv.setSpacing(8)
        self.sync_seg = Segmented(["每球从头播放", "按原片同步"], 0, compact=True)
        self.sync_seg.setFixedWidth(250)
        self.sync_seg.changed.connect(self._sync_changed)
        self.sync_stepper = Stepper(0, 0, max(1, int(self.ctx.get("duration", 0))), fmt=lambda v: clock(v))
        self.sync_stepper.valueChanged.connect(self._sync_source_changed)
        self.sync_seg_row = hbox(label("每球单独", "caption"), self.sync_seg, None, spacing=10)
        pv.addLayout(self.sync_seg_row)
        self.sync_align_row = QWidget()
        sa = hbox(label("对齐点　原片", "small"), self.sync_stepper, self._align_to_label(), None, spacing=6)
        self.sync_align_row.setLayout(sa)
        self._sync_align_layout = sa
        pv.addWidget(self.sync_align_row)
        pv.addWidget(label("按原片时间取音：对齐点处对应音频起点，空缺部分在下方说明。", "tiny", wrap=True))
        self.body.addWidget(self.perhit)

        # ---- volumes
        vols = QHBoxLayout()
        vols.setSpacing(22)
        self.orig_slider, orig_col, orig_head = self._volume_column("现场原声")
        self.orig_value = orig_head
        self.orig_slider.valueChanged.connect(self._orig_volume_changed)
        self.imp_slider, imp_col, imp_head = self._volume_column("导入音频")
        self.imp_value = imp_head
        self.imp_slider.valueChanged.connect(self._imp_volume_changed)
        vols.addLayout(orig_col, 1)
        vols.addLayout(imp_col, 1)
        self.body.addLayout(vols)
        self.vol_note = label("", "tiny", wrap=True)
        self.body.addWidget(self.vol_note)

        self.notes_label = label("", "small", wrap=True)
        self.body.addWidget(self.notes_label)
        self.error_label = label("", "amber", wrap=True)
        self.body.addWidget(self.error_label)

        self.audition_btn = button("试听合成效果", "plain", icon_name="play", icon_color=LIME)
        self.audition_btn.clicked.connect(self._toggle_audition)
        self.audition_status = label("", "small")
        self.apply_btn = button("应用并返回", "primary", width=150)
        self.apply_btn.clicked.connect(self._apply)
        self.body.addLayout(hbox(self.audition_btn, self.audition_status, None, self.apply_btn, spacing=10))

        # Load an already configured file (if any) without opening a picker.
        self._load_existing()
        self._refresh()

    def _close_button(self):
        b = icon_button("close", "关闭", size=34, icon_size=16)
        b.clicked.connect(self.reject)
        return b

    def _align_to_label(self):
        self.align_to = label("", "small")
        return self.align_to

    def _volume_column(self, title):
        col = QVBoxLayout()
        col.setSpacing(6)
        name = label(title, "caption")
        value = label("0%", "monoSmall")
        value.setAlignment(Qt.AlignRight | Qt.AlignVCenter)
        col.addLayout(hbox(name, None, value))
        slider = QSlider(Qt.Horizontal)
        slider.setRange(0, 100)
        slider.setFixedHeight(22)
        slider.setCursor(Qt.PointingHandCursor)
        col.addWidget(slider)
        return slider, col, value

    # ------------------------------------------------------------------ helpers

    def _key(self):
        payload = {
            "cfg": self.cfg, "sep": bool(self.ctx.get("separate")),
            "merged": self._fmt_clips(self.ctx.get("merged_clips")),
            "per": self._fmt_clips(self.ctx.get("per_hit_clips")),
            "dur": self.ctx.get("duration"), "has_audio": bool(self.ctx.get("has_audio")),
        }
        return hashlib.sha1(json.dumps(payload, sort_keys=True, ensure_ascii=False).encode("utf-8")).hexdigest()

    @staticmethod
    def _fmt_clips(clips):
        return [[round(a, 3), round(b, 3)] for a, b in (clips or [])]

    def _piece_and_clips(self):
        sep = bool(self.ctx.get("separate"))
        per = list(self.ctx.get("per_hit_clips") or [])
        merged = list(self.ctx.get("merged_clips") or [])
        if sep and per:
            source_sync = self.cfg.get("per_hit_sync") == "source" and self.cfg.get("mode", "original") != "original"
            if source_sync and self.audio_info is not None:
                # Audition the first hit that the aligned commentary actually covers.
                for a, b in per:
                    piece = {"layout": "per_hit", "source_start": a, "duration": b - a}
                    try:
                        audio_engine.plan_piece(self.cfg, piece, self.audio_info["duration"],
                                                bool(self.ctx.get("has_audio")))
                        return piece, [(a, b)]
                    except audio_engine.AudioError:
                        continue
            a, b = per[0]
            return {"layout": "per_hit", "source_start": a, "duration": b - a}, [(a, b)]
        if not merged:
            merged = [(0.0, float(self.ctx.get("duration") or 0.0))]
        return {"layout": "merged", "source_start": merged[0][0],
                "duration": sum(b - a for a, b in merged)}, merged

    def _coverage_ok(self):
        if self.audio_info is None or not self.cfg.get("file"):
            return False
        has_audio = bool(self.ctx.get("has_audio"))
        sep = bool(self.ctx.get("separate"))
        per = list(self.ctx.get("per_hit_clips") or [])
        if sep and self.cfg.get("per_hit_sync") == "source":
            for a, b in per:
                piece = {"layout": "per_hit", "source_start": a, "duration": b - a}
                try:
                    audio_engine.plan_piece(self.cfg, piece, self.audio_info["duration"], has_audio)
                    return True
                except audio_engine.AudioError:
                    continue
            return False
        piece, _ = self._piece_and_clips()
        return self._used_take(piece) is not None

    def _clips_for_notes(self):
        if self.ctx.get("separate"):
            return list(self.ctx.get("per_hit_clips") or [])
        return list(self.ctx.get("merged_clips") or [])

    def _set_error(self, text=""):
        self.error_label.setText(text or "")
        self.error_label.setVisible(bool(text))

    def _stop_playback(self, clear_key=False):
        if self.player.playbackState() != QMediaPlayer.StoppedState:
            self.player.stop()

    def _load_existing(self):
        file = self.cfg.get("file")
        if not file:
            return
        try:
            info = audio_engine.probe_audio(file)
            peaks = audio_engine.waveform_peaks(file, 120)
            self.audio_info = info
            self.peaks = peaks
            if self.cfg["start"] >= info["duration"] - 0.05:
                self.cfg["start"] = 0.0
        except audio_engine.AudioError:
            self.audio_info = None
            self.peaks = []

    # ------------------------------------------------------------------ events

    def _mode_changed(self, index):
        if self._refreshing:
            return
        previous = self.cfg["mode"]
        mode = self.MODES[index]
        if mode == "original":
            self._stop_playback()
            self.cfg["mode"] = "original"
            self._set_error("")
            self._refresh()
            return
        valid = self.audio_info is not None and self.cfg.get("file") and Path(self.cfg["file"]).is_file()
        if not valid:
            if not self._pick_audio():
                self._refresh()  # reverts segment to previous mode
                return
            if not self.cfg.get("file"):
                self._refresh()
                return
        self._stop_playback()
        self.cfg["mode"] = mode
        self._set_error("")
        self._refresh()

    def _pick_and_store(self):
        if self.cfg["mode"] == "original":
            return
        before = self.cfg.get("file")
        if self._pick_audio():
            self._stop_playback()
            self.cfg["mode"] = self.MODES[self.mode_seg.current()]
            self._set_error("")
        elif self.cfg.get("file") == before:
            pass
        self._refresh()

    def _pick_audio(self):
        start_dir = str(Path(self.cfg["file"]).parent) if self.cfg.get("file") else str(Path.home())
        path, _ = QFileDialog.getOpenFileName(self, "选择音频文件", start_dir, audio_engine.AUDIO_FILTER)
        if not path:
            return False
        try:
            info = audio_engine.probe_audio(path)
            peaks = audio_engine.waveform_peaks(path, 120)
        except audio_engine.AudioError as exc:
            self._set_error(str(exc))
            return False
        self.cfg["file"] = info["path"]
        self.cfg["end"] = None
        self.audio_info = info
        self.peaks = peaks
        if self.cfg["start"] >= info["duration"] - 0.05:
            self.cfg["start"] = 0.0
        self._set_error("")
        return True

    def _wave_start_changed(self, value):
        if self._refreshing:
            return
        self._stop_playback()
        self.cfg["start"] = round(max(0.0, float(value)), 1)
        self._set_error("")
        self._refresh()

    def _nudge_start(self, delta):
        if self.audio_info is None:
            return
        self._stop_playback()
        limit = max(0.0, self.audio_info["duration"] - 0.2)
        self.cfg["start"] = round(min(limit, max(0.0, self.cfg["start"] + delta)), 1)
        self._refresh()

    def _kind_changed(self, index):
        if self._refreshing:
            return
        self.cfg["kind"] = "voice" if index == 1 else "music"
        if self.cfg["kind"] == "voice":
            self.cfg["loop"] = False
        self._stop_playback()
        self._refresh()

    def _loop_clicked(self):
        if self._refreshing:
            return
        self.cfg["loop"] = bool(self.loop_btn.isChecked())
        self._stop_playback()
        self._refresh()

    def _fade_clicked(self):
        if self._refreshing:
            return
        self.cfg["fade_out"] = bool(self.fade_btn.isChecked())
        self._stop_playback()
        self._refresh()

    def _sync_changed(self, index):
        if self._refreshing:
            return
        self.cfg["per_hit_sync"] = "source" if index == 1 else "restart"
        if self.cfg["per_hit_sync"] == "source":
            self.cfg["loop"] = False
        self._stop_playback()
        self._refresh()

    def _sync_source_changed(self, value):
        if self._refreshing:
            return
        self.cfg["sync_source"] = float(value)
        self._stop_playback()
        self._refresh()

    def _orig_volume_changed(self, value):
        if self._refreshing:
            return
        self.cfg["orig_volume"] = int(value)
        self._stop_playback()
        self._refresh()

    def _imp_volume_changed(self, value):
        if self._refreshing:
            return
        self.cfg["audio_volume"] = int(value)
        self._stop_playback()
        self._refresh()

    # ------------------------------------------------------------------ playback

    def _playback_changed(self, state):
        if state == QMediaPlayer.PlayingState:
            self.audition_btn.setText("停止试听")
            self.audition_btn.setIcon(icon("pause", 16, LIME))
        else:
            self.audition_btn.setText("试听合成效果")
            self.audition_btn.setIcon(icon("play", 16, LIME))
        self._update_status()

    def _playback_error(self, *_args):
        if self.player.playbackState() == QMediaPlayer.StoppedState:
            return
        self.audition_status.setText("已生成试听，但当前无法播放（检查系统音频设备）")
        self.audition_status.setStyleSheet(f"color:{AMBER};")
        self.player.stop()

    def _toggle_audition(self):
        if self.player.playbackState() == QMediaPlayer.PlayingState:
            self.player.stop()
            return
        if self.cfg["mode"] != "original" and (self.audio_info is None or not self.cfg.get("file")):
            self._set_error("请先选择音频文件，或切回「仅原声」。")
            self._refresh()
            return
        piece, clips = self._piece_and_clips()
        try:
            out_dir = Path(self.ctx.get("cache_dir") or tempfile.gettempdir())
            out_dir.mkdir(parents=True, exist_ok=True)
            self._audition_seq += 1
            out = out_dir / f"audition-{self._audition_seq}-{uuid.uuid4().hex[:6]}.m4a"
            self.audition_status.setText("正在生成试听…")
            self.audition_status.setStyleSheet(f"color:{MUTED};")
            QApplication.processEvents()
            audio_engine.render_audition(self.cfg, piece, self.ctx["source"], clips,
                                         bool(self.ctx.get("has_audio")), out)
        except audio_engine.AudioError as exc:
            self._set_error(str(exc))
            self._update_status()
            return
        except Exception as exc:  # pragma: no cover - defensive UI path
            self._set_error(f"生成试听失败：{exc}")
            self._update_status()
            return
        self._temp_files.append(out)
        self.audition_key = self._key()
        self._ever_auditioned = True
        self._set_error("")
        self.player.setSource(QUrl.fromLocalFile(str(out)))
        self.audio_out.setVolume(1.0)
        self.player.play()
        self._update_status()

    # ------------------------------------------------------------------ refresh

    def _used_take(self, piece):
        try:
            plan = audio_engine.plan_piece(self.cfg, piece, self.audio_info["duration"], bool(self.ctx.get("has_audio")))
            return plan
        except audio_engine.AudioError:
            return None

    def _refresh(self):
        self._refreshing = True
        try:
            cfg = self.cfg
            mode = cfg["mode"]
            valid = self.audio_info is not None and bool(cfg.get("file")) and Path(cfg["file"]).is_file()
            sep = bool(self.ctx.get("separate"))
            self.subtitle.setText("自定义配音　/　" + ("每球单独示例" if sep else "合成集锦示例")
                                  + "　·　" + ("原片无声" if not self.ctx.get("has_audio") else "原片有声"))
            self.mode_seg.setCurrent(self.MODES.index(mode))
            self.mode_seg.setOptionText(0, "仅原声" if self.ctx.get("has_audio") else "保持无声")

            if valid:
                self.file_name.setText(Path(cfg["file"]).name)
                self.file_name.setToolTip(cfg["file"])
                self.file_dur.setText(audio_engine.fmt(self.audio_info["duration"]))
            else:
                self.file_name.setText("尚未选择音频" if cfg.get("file") is None else "音频文件不可用")
                self.file_name.setToolTip(cfg.get("file") or "")
                self.file_dur.setText("")
            self.file_btn.setEnabled(mode != "original")
            self.file_btn.setText("更换音频" if (valid and mode != "original") else "选择音频")
            self.file_btn.setToolTip("选择「与原声混合」或「替换原声」后选择本地音频文件"
                                     if mode == "original" else "从本地选择音频文件（不请求麦克风）")

            kind_idx = 1 if cfg["kind"] == "voice" else 0
            self.kind_seg.setCurrent(kind_idx)
            source_sync = sep and cfg["per_hit_sync"] == "source"
            loop_ok = mode != "original" and valid and cfg["kind"] == "music" and not source_sync
            if not loop_ok:
                cfg["loop"] = False
            self.loop_btn.blockSignals(True)
            self.loop_btn.setChecked(bool(cfg["loop"]))
            self.loop_btn.blockSignals(False)
            self.loop_btn.setEnabled(loop_ok)
            if cfg["kind"] != "music":
                self.loop_btn.setToolTip("解说不会循环播放")
            elif source_sync:
                self.loop_btn.setToolTip("按原片同步时不会循环")
            elif mode == "original":
                self.loop_btn.setToolTip("选择混合或替换后可循环")
            else:
                self.loop_btn.setToolTip("音频不足时循环选定范围")
            self.fade_btn.blockSignals(True)
            self.fade_btn.setChecked(bool(cfg["fade_out"]))
            self.fade_btn.blockSignals(False)
            self.fade_btn.setEnabled(mode != "original" and valid)
            self.loop_hint.setText("解说不会循环" if cfg["kind"] == "voice" else "仅配乐可循环")

            self.perhit.setVisible(sep)
            self.sync_seg.blockSignals(True)
            self.sync_seg.setCurrent(1 if source_sync else 0)
            self.sync_seg.blockSignals(False)
            self.sync_seg.setEnabled(mode != "original" or valid)
            self.sync_seg.setOptionText(0, f"每球从头播放 · {_secs_label(self._first_piece_len())}")
            self.sync_align_row.setVisible(source_sync)
            self.sync_stepper.setValue(int(round(cfg["sync_source"])))
            self.align_to.setText(f"↔ 音频起点 {audio_engine.fmt(cfg['start'])}" if valid else "↔ 音频起点 —")
            self._sync_stepper_help(valid, mode, source_sync)

            self.fade_btn.setText("结尾淡出")
            self.orig_slider.blockSignals(True)
            self.imp_slider.blockSignals(True)
            self.orig_slider.setValue(int(cfg["orig_volume"]))
            self.imp_slider.setValue(int(cfg["audio_volume"]))
            self.orig_slider.blockSignals(False)
            self.imp_slider.blockSignals(False)
            orig_ok = mode == "mix" and valid and bool(self.ctx.get("has_audio"))
            imp_ok = mode != "original" and valid
            self.orig_slider.setEnabled(orig_ok)
            self.imp_slider.setEnabled(imp_ok)
            self.orig_value.setText(f"{int(cfg['orig_volume'])}%" if self.ctx.get("has_audio") else "原片无声")
            self.imp_value.setText(f"{int(cfg['audio_volume'])}%")
            if mode == "original":
                self.orig_slider.setToolTip("仅「与原声混合」时生效")
                self.imp_slider.setToolTip("选择混合或替换后生效")
                self.vol_note.setText("当前仅保留原声，不写入自定义音频。")
            elif not self.ctx.get("has_audio"):
                self.vol_note.setText("原片没有音轨：只写入导入音频；原声增益不可用。")
            elif mode == "replace":
                self.vol_note.setText("替换原声：丢弃原声，仅写入导入音频。")
            else:
                self.vol_note.setText("混合保留两条音轨，输出限幅防爆音。")
            self.orig_slider.setToolTip("混合时的现场原声增益；原片无声时不可用" if not orig_ok else "混合时的现场原声增益")
            self.imp_slider.setToolTip("导入音频增益" if imp_ok else "选择混合或替换后可调导入音频增益")

            # waveform + labels
            piece, _clips = self._piece_and_clips()
            if valid and mode != "original":
                plan = self._used_take(piece)
                end = self.audio_info["duration"] if cfg["end"] is None else min(cfg["end"], self.audio_info["duration"])
                available = max(0.0, end - cfg["start"])
                if sep and source_sync:
                    sel_len = available
                    use_len = plan["take"] if plan else 0.0
                    fade = 0.0
                    looped = False
                else:
                    looped = bool(cfg["loop"] and cfg["kind"] == "music")
                    sel_len = available if looped else min(available, piece["duration"])
                    use_len = plan["take"] if plan else sel_len
                    fade = plan["fade"] if plan else 0.0
                self.wave.set_state(self.peaks, self.audio_info["duration"], cfg["start"], sel_len, use_len, fade, looped)
                self.start_label.setText(f"音频起点 {audio_engine.fmt(cfg['start'])}")
                take = plan["take"] if plan else 0.0
                tail = "循环选定范围" if (cfg["loop"] and cfg["kind"] == "music" and not source_sync) else (
                    "按原片同步取音" if source_sync else ("结尾淡出" if cfg["fade_out"] else "结尾不淡出"))
                self.usage_label.setText(f"使用 {audio_engine.fmt(take)} · {tail}")
                self.wave.setEnabled(True)
                self.start_minus.setEnabled(True)
                self.start_plus.setEnabled(True)
            else:
                self.wave.set_state([], 0.01, 0.0, 0.0, 0.0)
                self.start_label.setText("音频起点 —")
                self.usage_label.setText("使用 —")
                self.wave.setEnabled(False)
                self.start_minus.setEnabled(False)
                self.start_plus.setEnabled(False)

            # notes
            notes = []
            if mode == "original":
                notes.append("默认仅原声。需要自己的配乐或解说时，选择「与原声混合」或「替换原声」并选择本地音频文件；不请求麦克风。")
            elif not valid:
                notes.append("请选择可用的本地音频文件；取消选择不会改变原有方案。")
            else:
                try:
                    audio_engine.validate_for_ui(cfg, bool(self.ctx.get("has_audio")))
                except audio_engine.AudioError as exc:
                    notes.append(str(exc))
                notes.extend(audio_engine.coverage_warnings(
                    cfg, self._clips_for_notes(), self.audio_info["duration"],
                    bool(self.ctx.get("has_audio")), sep))
                if not sep:
                    notes.append("合成集锦只铺一次：与成片 00:00 对齐，配乐跨镜头连续，只有原声跟随片段过渡。")
                else:
                    notes.append("每球单独导出各自处理；重叠画面会各自取音。")
            self.notes_label.setText("\n".join(f"· {n}" for n in notes))

            # apply state
            apply_ok = mode == "original"
            if mode != "original" and valid:
                try:
                    audio_engine.validate_for_ui(cfg, bool(self.ctx.get("has_audio")))
                    if self._coverage_ok():
                        apply_ok = True
                except audio_engine.AudioError:
                    apply_ok = False
            self.apply_btn.setEnabled(apply_ok)
            self.apply_btn.setToolTip("" if apply_ok else "请先选择可用的音频并检查起点")
            if not self._error_label_visible():
                self._update_status()
        finally:
            self._refreshing = False

    def _error_label_visible(self):
        return bool(self.error_label.text())

    def _first_piece_len(self):
        if self.ctx.get("separate") and self.ctx.get("per_hit_clips"):
            a, b = self.ctx["per_hit_clips"][0]
            return b - a
        if self.ctx.get("merged_clips"):
            return sum(b - a for a, b in self.ctx["merged_clips"])
        return float(self.ctx.get("duration") or 0.0)

    def _sync_stepper_help(self, valid, mode, source_sync):
        enabled = source_sync and mode != "original"
        self.sync_stepper.minus.setEnabled(enabled and self.sync_stepper.value() > self.sync_stepper._lo)
        self.sync_stepper.plus.setEnabled(enabled and self.sync_stepper.value() < self.sync_stepper._hi)
        self.sync_stepper.setToolTip("原片中与音频起点对齐的时刻（仅「按原片同步」生效）" if source_sync else "选择「按原片同步」后设置")

    def _update_status(self):
        if self.player.playbackState() == QMediaPlayer.PlayingState:
            self.audition_status.setText("正在试听（与成品相同的裁切与增益）")
            self.audition_status.setStyleSheet(f"color:{LIME};")
            return
        key = self._key()
        if self.audition_key == key:
            self.audition_status.setText("已试听当前设置")
            self.audition_status.setStyleSheet(f"color:{MUTED};")
        elif self._ever_auditioned:
            self.audition_status.setText("设置已变化 · 请重新试听")
            self.audition_status.setStyleSheet(f"color:{AMBER};")
        else:
            self.audition_status.setText("建议先试听再应用")
            self.audition_status.setStyleSheet(f"color:{MUTED};")

    # ------------------------------------------------------------------ apply / close

    def _apply(self):
        if self.cfg["mode"] != "original":
            try:
                audio_engine.validate_for_ui(self.cfg, bool(self.ctx.get("has_audio")))
            except audio_engine.AudioError as exc:
                self._set_error(str(exc))
                self._update_status()
                return
            if not self._coverage_ok():
                self._set_error("所选音频没有覆盖当前片段，请检查音频起点、对齐点或改用原声。")
                self._update_status()
                return
        key = self._key()
        cfg = audio_engine.normalize(self.cfg)
        self._cleanup()
        self.on_apply(cfg, key if self.audition_key == key else None)
        self.accept()

    def _cleanup(self):
        try:
            self.player.stop()
            self.player.setSource(QUrl())
        except Exception:
            pass
        for f in self._temp_files:
            try:
                Path(f).unlink(missing_ok=True)
            except OSError:
                pass
        self._temp_files = []

    def reject(self):
        self._cleanup()
        super().reject()

    def accept(self):
        super().accept()

    def closeEvent(self, event):
        self._cleanup()
        super().closeEvent(event)
