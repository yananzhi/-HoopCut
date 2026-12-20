"""Export settings (P8/P9), dynamic photo check (P11) and result cards (P12)."""
from __future__ import annotations

import tempfile
import threading
import uuid
from pathlib import Path

from PySide6.QtCore import QObject, QUrl, Qt, QTimer, Signal
from PySide6.QtGui import QDesktopServices
from PySide6.QtMultimedia import QAudioOutput, QMediaPlayer
from PySide6.QtWidgets import (QApplication, QButtonGroup, QFrame, QGridLayout, QHBoxLayout, QLabel,
                               QProgressBar, QPushButton, QSizePolicy, QVBoxLayout, QWidget)

import audio_engine
import export_plan as ep
from dialogs import ConfirmDialog, SoundDialog
from style import (AMBER, BLUE, DIM, LIME, LIME_INK, LINE, LINE_SOFT, MUTED, PANEL, PANEL_2, TEXT,
                   clock, stamp_clock)
from widgets import (CardDialog, ChoiceCard, Poster, Segmented, Stepper, button, draw_icon, hbox,
                     hline, icon, icon_button, label, vbox)

FORMAT_LABELS = {
    "mp4": ("MP4 视频", "保留原声或配音", "film"),
    "webp": ("WebP 动图", "无声 · 循环播放", "image"),
    "motion": ("Motion Photo", "Android · 开发中", "motion"),
    "live": ("Live Photo", "iOS · 开发中", "live"),
}


def _kept(events):
    return sorted([e for e in events if e.get("keep", True)], key=lambda e: e["time"])


def _pieces(events, before, after, duration, separate):
    return ep.plan_pieces(events, before, after, duration, separate)


def _focus_hit_index(events, focus_index):
    kept_indices = [i for i, h in enumerate(events) if h.get("keep", True)]
    if focus_index in kept_indices:
        return kept_indices.index(focus_index)
    return 0


class SoundRow(QWidget):
    """Clickable settings row with icon, optional sub-label, summary and chevron."""
    clicked = Signal()

    def __init__(self, icon_name="sound", title="声音", parent=None):
        super().__init__(parent)
        self._enabled = True
        self._hover = False
        self.setFixedHeight(46)
        self.setCursor(Qt.PointingHandCursor)
        self.setAttribute(Qt.WA_Hover, True)
        self.setFocusPolicy(Qt.StrongFocus)
        lay = QHBoxLayout(self)
        lay.setContentsMargins(12, 0, 10, 0)
        lay.setSpacing(8)
        self.icon_label = QLabel()
        self.icon_label.setPixmap(icon(icon_name, 18, MUTED).pixmap(18, 18))
        self.icon_label.setAttribute(Qt.WA_TransparentForMouseEvents, True)
        self.title = label(title, "caption")
        self.title.setAttribute(Qt.WA_TransparentForMouseEvents, True)
        self.summary = label("", "small")
        self.summary.setAlignment(Qt.AlignRight | Qt.AlignVCenter)
        self.summary.setAttribute(Qt.WA_TransparentForMouseEvents, True)
        self.chevron = QLabel()
        self.chevron.setPixmap(icon("chevron_right", 16, MUTED).pixmap(16, 16))
        self.chevron.setAttribute(Qt.WA_TransparentForMouseEvents, True)
        lay.addWidget(self.icon_label)
        lay.addWidget(self.title)
        lay.addStretch(1)
        lay.addWidget(self.summary)
        lay.addWidget(self.chevron)

    def set_content(self, summary, clickable=True, color=MUTED, title="声音", icon_name="sound", show_chevron=True):
        self._enabled = clickable
        self.title.setText(title)
        self.summary.setText(summary)
        self.summary.setStyleSheet(f"color:{color};font-size:13px;background:transparent;")
        self.icon_label.setPixmap(icon(icon_name, 18, MUTED if not clickable else TEXT).pixmap(18, 18))
        self.chevron.setVisible(show_chevron and clickable)
        self.setCursor(Qt.PointingHandCursor if clickable else Qt.ArrowCursor)
        self.setFocusPolicy(Qt.StrongFocus if clickable else Qt.NoFocus)
        self.update()

    def mouseReleaseEvent(self, event):
        if self._enabled and event.button() == Qt.LeftButton and self.rect().contains(event.position().toPoint()):
            self.clicked.emit()
            event.accept()
            return
        super().mouseReleaseEvent(event)

    def keyPressEvent(self, event):
        if self._enabled and event.key() in (Qt.Key_Return, Qt.Key_Enter, Qt.Key_Space):
            self.clicked.emit()
            event.accept()
            return
        super().keyPressEvent(event)

    def enterEvent(self, event):
        self._hover = True
        self.update()
        super().enterEvent(event)

    def leaveEvent(self, event):
        self._hover = False
        self.update()
        super().leaveEvent(event)

    def paintEvent(self, event):
        from PySide6.QtGui import QColor, QPainter, QPen
        with QPainter(self) as p:
            p.setRenderHint(QPainter.Antialiasing)
            rect = self.rect().adjusted(0, 0, -1, -1)
            hover = self._enabled and (self._hover or self.hasFocus())
            p.setPen(QPen(QColor("#3C4E45" if self._hover and self._enabled else (LIME if self.hasFocus() else LINE)), 1.4 if self.hasFocus() else 1))
            p.setBrush(QColor("#233028" if self._enabled and self._hover else (PANEL_2 if self._enabled else "#1A2124")))
            p.drawRoundedRect(rect, 9, 9)


# =========================================================================== ExportDialog

class ExportDialog(CardDialog):
    def __init__(self, parent, ctx, on_prefs_changed):
        super().__init__(parent, width=980, padding=20, card_padding=0)
        self.ctx = ctx
        self.on_prefs_changed = on_prefs_changed
        self.fmt = ctx["format"]
        self.separate = bool(ctx["separate"])
        self.audio = audio_engine.normalize(ctx.get("audio"))
        self.auditioned_key = ctx.get("auditioned_key")
        self.action = None
        self._thumbs = ctx["thumbs"]
        self._preview_gen = 0

        root = QHBoxLayout()
        root.setContentsMargins(0, 0, 0, 0)
        root.setSpacing(0)
        self.body.addLayout(root)

        # ---------------- left column
        left = QFrame()
        left.setObjectName("dialogLeft")
        left.setFixedWidth(338)
        left.setStyleSheet("QFrame#dialogLeft{background:#161D1F;border:0;border-right:1px solid #2A3336;"
                           "border-top-left-radius:16px;border-bottom-left-radius:16px;}")
        ll = QVBoxLayout(left)
        ll.setContentsMargins(20, 18, 18, 18)
        ll.setSpacing(10)
        self.close_btn = icon_button("close", "关闭（不改变勾选）", size=34, icon_size=16)
        self.close_btn.clicked.connect(self.reject)
        ll.addLayout(hbox(label("篮刻", "brandName"), label("HOOPCUT", "brandTag"), None, self.close_btn))
        self.poster = Poster(fit="cover", radius=12, bg="#080B0D")
        self.poster.setFixedHeight(168)
        self.poster.set_badge("片段预览")
        ll.addWidget(self.poster)
        self.count_label = label("", "h2")
        ll.addWidget(self.count_label)
        self.msg_label = label("", "muted", wrap=True)
        ll.addWidget(self.msg_label)
        ll.addWidget(hline())
        ll.addWidget(label("导出结果", "caption"))
        self.summary_label = label("", "section", wrap=True)
        ll.addWidget(self.summary_label)
        self.filename_label = label("", "small", wrap=True)
        self.filename_label.setStyleSheet(f"color:{MUTED};font-family:Consolas;font-size:12px;background:transparent;")
        ll.addWidget(self.filename_label)
        ll.addStretch(1)
        self.left_hint = label("", "tiny", wrap=True)
        ll.addWidget(self.left_hint)
        root.addWidget(left)

        # ---------------- right column
        right = QWidget()
        rl = QVBoxLayout(right)
        rl.setContentsMargins(22, 18, 20, 18)
        rl.setSpacing(10)
        rl.addWidget(label("格式", "caption"))
        grid = QGridLayout()
        grid.setHorizontalSpacing(10)
        grid.setVerticalSpacing(10)
        self._cards = {}
        self._format_group = QButtonGroup(self)
        self._format_group.setExclusive(True)
        for i, key in enumerate(ep.FORMAT_ORDER):
            title, sub, ic = FORMAT_LABELS[key]
            card = ChoiceCard(title, sub, ic)
            card.clicked.connect(lambda checked=False, k=key: self._format_clicked(k))
            self._format_group.addButton(card, i)
            self._cards[key] = card
            grid.addWidget(card, i // 2, i % 2)
        rl.addLayout(grid)

        rl.addWidget(label("导出方式", "caption"))
        self.mode_seg = Segmented(["合成集锦", "每球单独"], 0)
        self.mode_seg.changed.connect(self._mode_changed)
        rl.addWidget(self.mode_seg)
        self.mode_msg = label("", "muted", wrap=True)
        rl.addWidget(self.mode_msg)

        self.sound_row = SoundRow()
        self.sound_row.clicked.connect(self._open_sound)
        rl.addWidget(self.sound_row)
        rl.addStretch(1)

        self.cta_hint = label("", "small")
        self.cta = button("另存为…", "primary")
        self.cta.clicked.connect(self._proceed)
        rl.addLayout(hbox(self.cta_hint, None, self.cta, spacing=10))
        root.addWidget(right, 1)

        self._refresh()

    # ---------------- state helpers
    def _events(self):
        return self.ctx["events"]

    def _pieces(self):
        return _pieces(self._events(), self.ctx["before"], self.ctx["after"], self.ctx["duration"], self.separate)

    def _kept(self):
        return _kept(self._events())

    def _emit_prefs(self):
        if self.on_prefs_changed:
            self.on_prefs_changed(self.fmt, self.separate, self.audio, self.auditioned_key)

    def _format_clicked(self, key):
        if key == self.fmt:
            self._cards[key].setChecked(True)
            return
        self.fmt = key
        self._emit_prefs()
        self._refresh()

    def _mode_changed(self, index):
        self.separate = index == 1
        self._emit_prefs()
        self._refresh()

    def _sound_context(self):
        events = self._events()
        before, after, duration = self.ctx["before"], self.ctx["after"], self.ctx["duration"]
        merged = ep.intervals(events, before, after, duration, merge=True)
        per = [p["clips"][0] for p in _pieces(events, before, after, duration, True)]
        return {
            "source": self.ctx["path"], "duration": duration, "has_audio": self.ctx["has_audio"],
            "separate": self.separate, "merged_clips": merged, "per_hit_clips": per,
            "auditioned_key": self.auditioned_key, "cache_dir": self.ctx.get("cache_dir"),
        }

    def _open_sound(self):
        if not ep.FORMATS[self.fmt]["audio"]:
            return
        ctx = self._sound_context()
        if not ctx["merged_clips"] and not ctx["per_hit_clips"]:
            return
        dlg = SoundDialog(self, self.audio, ctx, self._sound_applied)
        created = []

        def apply(cfg, key):
            created.append((cfg, key))

        dlg.on_apply = lambda cfg, key: created.append((cfg, key))
        dlg.exec()
        if created:
            self.audio, self.auditioned_key = created[-1]
            self._emit_prefs()
            self._refresh()

    def _sound_applied(self, cfg, key):
        # Replaced by the wrapper in _open_sound; kept for signature clarity.
        self.audio, self.auditioned_key = cfg, key

    # ---------------- refresh
    def _refresh(self):
        fmt, separate = self.fmt, self.separate
        meta = ep.FORMATS[fmt]
        pieces = self._pieces()
        kept = self._kept()
        n = len(kept)
        self._cards[fmt].setChecked(True)
        self.mode_seg.blockSignals(True)
        self.mode_seg.setCurrent(1 if separate else 0)
        self.mode_seg.blockSignals(False)
        self.count_label.setText(f"已选 {n} 球")
        self.msg_label.setText(ep.mode_message(fmt, separate))
        self.summary_label.setText(ep.describe_summary(fmt, separate, pieces))
        self.filename_label.setText(ep.filename_preview(fmt, separate, self.ctx["stem"], pieces))
        self.poster.set_badge("封面候选" if meta["photo"] else "片段预览")
        self.left_hint.setText("开发预览：先在右侧选择格式与方式，再检查封面、时长与目标相册。"
                               if meta["photo"] else "")
        self.left_hint.setVisible(bool(meta["photo"]))

        # preview frame of current/focus hit
        if kept:
            focus_kept = _focus_hit_index(self._events(), self.ctx.get("focus_index", -1))
            focus_kept = max(0, min(focus_kept, len(kept) - 1))
            hit = kept[focus_kept]
            self._preview_gen += 1
            gen = self._preview_gen
            self.poster.set_pixmap(None)
            self.poster.set_note(stamp_clock(round(hit["time"])), MUTED)

            def on_thumb(pix, gen=gen, poster=self.poster):
                if gen == self._preview_gen:
                    try:
                        poster.set_pixmap(pix)
                        poster.set_note("")
                    except RuntimeError:
                        pass

            self._thumbs.request(self.ctx["path"], hit["time"], 660, 340, on_thumb)
        else:
            self.poster.set_pixmap(None)
            self.poster.set_note("尚未选择进球")

        # sound row
        if meta["audio"]:
            summary = audio_engine.sound_row_summary(self.audio, self.ctx["has_audio"])
            color = MUTED
            if self.audio["mode"] != "original":
                if not self.audio.get("file"):
                    summary, color = "请选择音频", AMBER
                elif not Path(self.audio["file"]).is_file():
                    summary, color = "音频文件缺失 · 请重新选择", AMBER
            self.sound_row.set_content(summary, clickable=True, color=color, title="声音", icon_name="sound")
            self.sound_row.setToolTip("打开声音设置：仅原声 / 与原声混合 / 替换原声、试听与音量")
        else:
            self.sound_row.set_content("不支持音频 · 切回有声格式恢复本次设置", clickable=False, color=MUTED,
                                       title="WebP 动图始终无声", icon_name="mute", show_chevron=False)
            self.sound_row.setToolTip("WebP 动图不写音轨；本次声音设置会被保留，切回 MP4 / Motion Photo / Live Photo 可恢复。")

        # CTA
        if n == 0:
            self.cta.setText("请至少选择一球")
            self.cta.setEnabled(False)
            self.cta_hint.setText("返回复核勾选至少一球")
        elif meta["photo"]:
            self.cta.setText("检查照片兼容性")
            self.cta.setEnabled(True)
            self.cta_hint.setText("开发预览：下一步选择封面并检查时长")
        elif separate:
            self.cta.setText("选择文件夹并导出")
            self.cta.setEnabled(True)
            self.cta_hint.setText("选择保存目录，自动新建子文件夹")
        else:
            self.cta.setText("另存为…")
            self.cta.setEnabled(True)
            self.cta_hint.setText("下一步选择文件名与保存位置")

    def _proceed(self):
        if not self._pieces():
            return
        self.action = "photo" if ep.FORMATS[self.fmt]["photo"] else "direct"
        self.accept()


# =========================================================================== PhotoCheckDialog

class PhotoCheckDialog(CardDialog):
    def __init__(self, parent, ctx, on_change):
        super().__init__(parent, width=940, padding=20)
        self.ctx = ctx
        self.on_change = on_change
        self.fmt = ctx["format"]
        self.separate = bool(ctx["separate"])
        self.photo_before = int(ctx.get("photo_before") or ctx["before"])
        self.photo_after = int(ctx.get("photo_after") or ctx["after"])
        kept = _kept(ctx["events"])
        self.kept_numbers = list(ctx.get("kept_numbers") or range(1, max(1, len(kept)) + 1))
        self.cover_hit = max(0, min(int(ctx.get("cover_hit", 0)), max(0, len(kept) - 1)))
        self.cover_offset = float(ctx.get("cover_offset", 0.0))
        self.result_data = None
        self._thumbs = ctx["thumbs"]
        self._preview_gen = 0
        self._playing = False
        self.cover_touched = bool(ctx.get("cover_touched", False))
        self._temp_files = []
        self.player = QMediaPlayer(self)
        self.audio_out = QAudioOutput(self)
        self.audio_out.setVolume(1.0)
        self.player.setAudioOutput(self.audio_out)
        self.player.playbackStateChanged.connect(self._playback_changed)

        head = hbox(label("检查动态照片", "h2"), label("开发预览", "amberBadge"), None, self._close_btn())
        self.body.addLayout(head)
        self.target_label = label("", "muted")
        self.body.addWidget(self.target_label)

        top = QHBoxLayout()
        top.setSpacing(18)
        self.poster = Poster(fit="cover", radius=12, bg="#080B0D")
        self.poster.setFixedSize(420, 236)
        top.addWidget(self.poster, 0, Qt.AlignTop)
        side = QVBoxLayout()
        side.setSpacing(8)
        self.fmt_title = label("", "h2")
        side.addWidget(self.fmt_title)
        cover_row = QHBoxLayout()
        cover_row.setSpacing(6)
        self.cover_caption = label("封面候选", "caption")
        cover_row.addWidget(self.cover_caption)
        self.prev_btn = icon_button("chevron_left", "上一个进球封面", size=34, icon_size=16, kind="icon")
        self.next_btn = icon_button("chevron_right", "下一个进球封面", size=34, icon_size=16, kind="icon")
        self.prev_btn.setStyleSheet(f"QPushButton#icon{{background:{PANEL_2};border:1px solid {LINE};border-radius:8px;}}")
        self.next_btn.setStyleSheet(f"QPushButton#icon{{background:{PANEL_2};border:1px solid {LINE};border-radius:8px;}}")
        self.cover_name = label("", "section")
        self.cover_name.setMinimumWidth(96)
        self.cover_name.setAlignment(Qt.AlignCenter)
        self.prev_btn.clicked.connect(lambda: self._cycle_cover(-1))
        self.next_btn.clicked.connect(lambda: self._cycle_cover(1))
        cover_row.addWidget(self.prev_btn)
        cover_row.addWidget(self.cover_name)
        cover_row.addWidget(self.next_btn)
        cover_row.addStretch(1)
        side.addLayout(cover_row)
        self.cover_help = label("", "small", wrap=True)
        side.addWidget(self.cover_help)
        offset_row = QHBoxLayout()
        offset_row.setSpacing(6)
        offset_row.addWidget(label("封面微调", "caption"))
        self.off_minus = button("−0.5 秒", "plain")
        self.off_plus = button("＋0.5 秒", "plain")
        self.off_reset = button("复位", "plain")
        self.offset_label = label("+0.0 秒", "mono")
        self.offset_label.setMinimumWidth(70)
        self.offset_label.setAlignment(Qt.AlignCenter)
        self.off_minus.clicked.connect(lambda: self._nudge_offset(-0.5))
        self.off_plus.clicked.connect(lambda: self._nudge_offset(0.5))
        self.off_reset.clicked.connect(lambda: self._set_offset(0.0))
        offset_row.addWidget(self.off_minus)
        offset_row.addWidget(self.offset_label)
        offset_row.addWidget(self.off_plus)
        offset_row.addWidget(self.off_reset)
        offset_row.addStretch(1)
        side.addLayout(offset_row)
        side.addWidget(label("微调夹在该球片段内，不会落在淡出边缘。", "tiny", wrap=True))
        side.addSpacing(4)
        self.audition_btn = button("试听动态", "ghost", icon_name="play", icon_color=LIME)
        self.audition_btn.clicked.connect(self._toggle_audition)
        self.audition_status = label("试听按当前照片范围与声音设置生成，不写入文件。", "small", wrap=True)
        side.addLayout(hbox(self.audition_btn, None))
        side.addWidget(self.audition_status)
        side.addStretch(1)
        top.addLayout(side, 1)
        self.body.addLayout(top)

        range_card = QFrame()
        range_card.setObjectName("card")
        rc = QVBoxLayout(range_card)
        rc.setContentsMargins(14, 10, 14, 10)
        rc.setSpacing(6)
        self.before_step = Stepper(self.photo_before, 1, 15, suffix=" 秒")
        self.after_step = Stepper(self.photo_after, 1, 10, suffix=" 秒")
        self.before_step.valueChanged.connect(self._photo_range_changed)
        self.after_step.valueChanged.connect(self._photo_range_changed)
        rc.addLayout(hbox(label("照片专用范围", "caption"), label("进球前", "small"), self.before_step,
                          label("进球后", "small"), self.after_step, None,
                          label("仅影响动态照片；MP4 设置与全局勾选不变", "tiny"), spacing=8))
        self.body.addWidget(range_card)

        self.info_label = label(f"当前配置：单个动态照片 ≤ {int(ep.PHOTO_MAX_SECONDS)} 秒（在研版配置，不是平台通用上限）。",
                                "tiny", wrap=True)
        self.body.addWidget(self.info_label)

        self.check_card = QFrame()
        self.check_card.setObjectName("card")
        cc = QVBoxLayout(self.check_card)
        cc.setContentsMargins(14, 12, 14, 12)
        cc.setSpacing(6)
        self.check_title = label("", "section", wrap=True)
        self.check_text = label("", "small", wrap=True)
        self.check_buttons = QHBoxLayout()
        self.check_buttons.setSpacing(8)
        cc.addWidget(self.check_title)
        cc.addWidget(self.check_text)
        cc.addLayout(self.check_buttons)
        self.body.addWidget(self.check_card)

        self.bottom_hint = label("", "small", wrap=True)
        self.back_btn = button("返回", "ghost")
        self.back_btn.clicked.connect(self.reject)
        self.save_btn = button("保存到…", "primary", width=150)
        self.save_btn.clicked.connect(self._confirm_save)
        self.bottom_row = hbox(self.bottom_hint, None, self.back_btn, self.save_btn, spacing=10)
        self.body.addLayout(self.bottom_row)
        self._refresh()

    def _close_btn(self):
        b = icon_button("close", "关闭", size=34, icon_size=16)
        b.clicked.connect(self.reject)
        return b

    def _kept(self):
        return _kept(self.ctx["events"])

    def _pieces(self):
        return _pieces(self.ctx["events"], self.photo_before, self.photo_after, self.ctx["duration"], self.separate)

    def _covers(self, pieces):
        kept = self._kept()
        return ep.cover_times_for(pieces, kept, self.separate, self.photo_before, self.photo_after,
                                  self.ctx["duration"], self.cover_hit, self.cover_offset)

    def _data(self):
        pieces = self._pieces()
        covers = self._covers(pieces)
        return {"format": self.fmt, "separate": self.separate, "photo_before": self.photo_before,
                "photo_after": self.photo_after, "cover_hit": self.cover_hit,
                "cover_offset": self.cover_offset, "cover_times": covers,
                "cover_touched": self.cover_touched}

    def _notify_change(self):
        if self.on_change:
            self.on_change(self._data())

    def _stop_audition(self):
        if self.player.playbackState() != QMediaPlayer.StoppedState:
            self.player.stop()
        self._playing = False

    def _cycle_cover(self, delta):
        kept = self._kept()
        if not kept:
            return
        self.cover_hit = (self.cover_hit + delta) % len(kept)
        self.cover_touched = True
        self._stop_audition()
        self._notify_change()
        self._refresh()

    def _nudge_offset(self, delta):
        self._set_offset(round(self.cover_offset + delta, 1))

    def _set_offset(self, value):
        self.cover_offset = max(-10.0, min(10.0, float(value)))
        self._stop_audition()
        self._notify_change()
        self._refresh()

    def _photo_range_changed(self, _value):
        self.photo_before = self.before_step.value()
        self.photo_after = self.after_step.value()
        self._stop_audition()
        self._notify_change()
        self._refresh()

    def _set_separate(self, value):
        self.separate = bool(value)
        self._stop_audition()
        self._notify_change()
        self._refresh()

    def _switch_mp4(self):
        self._stop_audition()
        data = self._data()
        data["switch_to_mp4"] = True
        self.result_data = data
        self.accept()

    def _cycle_cover_buttons(self, visible):
        self.prev_btn.setVisible(visible)
        self.next_btn.setVisible(visible)

    def _refresh(self):
        kept = self._kept()
        pieces = self._pieces()
        covers = self._covers(pieces)
        meta = ep.FORMATS[self.fmt]
        is_live = self.fmt == "live"
        album = "iPhone 相册" if is_live else "Android 相册"
        unit = "组" if is_live else "张"
        count = len(pieces) if self.separate else 1
        self.target_label.setText(
            f"目标：{album}　·　" + (f"每球单独 {count} {unit}" if self.separate else f"合成 1 {unit}")
            + ("（同名 JPG + MOV）" if is_live else "（单张内嵌视频照片）"))
        self.fmt_title.setText(meta["name"])
        self._cycle_cover_buttons(not self.separate)
        if self.separate:
            self.cover_caption.setText("各球封面")
            self.cover_name.setText("各自进球帧")
            self.cover_help.setText("每球默认取各自进球帧；下方的微调会统一应用到全部照片。")
        else:
            self.cover_caption.setText("封面候选")
            self.cover_name.setText(f"第 {self.kept_numbers[min(self.cover_hit, len(self.kept_numbers) - 1)]:02d} 球" if kept else "—")
            self.cover_help.setText("左右切换已选进球，封面取该球进球帧，可再前后微调。")
        self.offset_label.setText(f"{self.cover_offset:+.1f} 秒")
        self.off_minus.setEnabled(self.cover_offset > -10)
        self.off_plus.setEnabled(self.cover_offset < 10)
        self.off_reset.setEnabled(abs(self.cover_offset) > 1e-6)

        # poster preview
        self._preview_gen += 1
        gen = self._preview_gen
        if pieces and covers:
            src_t = ep.cover_source_time(pieces, 0, covers[0])
            if self.separate:
                badge = f"封面候选 · 第 01 球（共 {len(pieces)} {unit}）"
            else:
                badge = f"封面候选 · 第 {self.kept_numbers[min(self.cover_hit, len(self.kept_numbers) - 1)]:02d} 球"
            self.poster.set_badge(badge)
            self.poster.set_pixmap(None)
            self.poster.set_note(stamp_clock(round(src_t)), MUTED)

            def on_thumb(pix, gen=gen):
                if gen == self._preview_gen:
                    try:
                        self.poster.set_pixmap(pix)
                        self.poster.set_note("")
                    except RuntimeError:
                        pass

            self._thumbs.request(self.ctx["path"], src_t, 840, 472, on_thumb)
        else:
            self.poster.set_badge("封面候选")
            self.poster.set_pixmap(None)
            self.poster.set_note("还没有选择进球")

        # check
        check = ep.photo_check(pieces)
        while self.check_buttons.count():
            item = self.check_buttons.takeAt(0)
            w = item.widget()
            if w is not None:
                w.hide()
                w.setParent(None)
                w.deleteLater()
        if not pieces:
            self._set_check_title("尚未选择进球", AMBER)
            self.check_text.setText("请返回复核勾选至少一球。")
            self._set_check_style(False)
            self.save_btn.setEnabled(False)
        elif check["ok"]:
            self._set_check_title("检查通过 · 时长与声音符合当前配置", LIME)
            if self.separate:
                durations = [ep.piece_duration(p) for p in pieces]
                if max(durations) - min(durations) < 0.05:
                    span = f"每球 {durations[0]:.1f} 秒"
                else:
                    span = f"每球 {min(durations):.1f}–{max(durations):.1f} 秒"
                self.check_text.setText(
                    f"共 {len(pieces)} {unit}，{span}，均未超过当前配置 {int(ep.PHOTO_MAX_SECONDS)} 秒。"
                    " 开发预览：仍需在目标相册验证动态、声音与封面，朋友圈发布不做承诺。")
            else:
                self.check_text.setText(
                    f"合计 {ep.total_seconds(pieces):.1f} 秒，未超过当前配置 {int(ep.PHOTO_MAX_SECONDS)} 秒。"
                    " 开发预览：仍需在目标相册验证动态、声音与封面，朋友圈发布不做承诺。")
            self._set_check_style(True)
            self.save_btn.setEnabled(True)
        else:
            self._set_check_style(False)
            issues = check["issues"]
            if not self.separate:
                total = ep.total_seconds(pieces)
                self._set_check_title(f"{total:.0f} 秒集锦超出当前配置（{int(ep.PHOTO_MAX_SECONDS)} 秒）", AMBER)
                self.check_text.setText("可改为每球单独检查。要保留完整集锦和声音，请改用 MP4；不会自动丢球或去声。")
                b1 = button("改为每球单独检查", "primary")
                b1.clicked.connect(lambda: self._set_separate(True))
                b2 = button("改用 MP4", "ghost")
                b2.clicked.connect(self._switch_mp4)
                self.check_buttons.addWidget(b1)
                self.check_buttons.addWidget(b2)
                self.check_buttons.addStretch(1)
            else:
                names = "、".join(f"{it['label']} {it['duration']:.0f} 秒" for it in issues)
                self._set_check_title(f"{names} 超出当前配置（{int(ep.PHOTO_MAX_SECONDS)} 秒）", AMBER)
                self.check_text.setText("可缩短上面的「照片专用范围」，或改用 MP4；不会自动丢球或去声。")
                b2 = button("改用 MP4", "ghost")
                b2.clicked.connect(self._switch_mp4)
                self.check_buttons.addWidget(b2)
                self.check_buttons.addStretch(1)
            self.save_btn.setEnabled(False)
        self.save_btn.setToolTip("" if self.save_btn.isEnabled() else "请先解决时长超限，再保存")
        self.before_step.blockSignals(True)
        self.after_step.blockSignals(True)
        self.before_step.setValue(self.photo_before)
        self.after_step.setValue(self.photo_after)
        self.before_step.blockSignals(False)
        self.after_step.blockSignals(False)
        if is_live:
            self.bottom_hint.setText("输出：DCIM / 篮刻 · 同名 JPG + MOV 成对生成；导入 iPhone 相册时须一起选择")
        else:
            self.bottom_hint.setText("输出：Pictures / 篮刻 · 每张 *MP.jpg 内嵌视频与声音，请保留原件")
        self.audition_btn.setEnabled(bool(pieces))
        self.audition_btn.setIcon(icon("pause" if self._playing else "play", 16, LIME))
        self.audition_btn.setText("停止试听" if self._playing else "试听动态")
        if self.isVisible():
            self.body.activate()
            self.adjustSize()

    def _set_check_style(self, ok):
        self.check_card.setStyleSheet(
            f"QFrame#card{{background:{'#1B271E' if ok else '#231C15'};border:1px solid {'#40552D' if ok else '#6A4F2C'};border-radius:12px;}}")

    def _set_check_title(self, text, color):
        self.check_title.setText(text)
        self.check_title.setStyleSheet(f"color:{color};font-size:16px;font-weight:700;background:transparent;")

    def _playback_changed(self, state):
        self._playing = state == QMediaPlayer.PlayingState
        self.audition_btn.setText("停止试听" if self._playing else "试听动态")
        self.audition_btn.setIcon(icon("pause" if self._playing else "play", 16, LIME))

    def _toggle_audition(self):
        if self._playing:
            self._stop_audition()
            self._playback_changed(QMediaPlayer.StoppedState)
            return
        pieces = self._pieces()
        if not pieces:
            return
        piece = pieces[0]
        audio_piece = (audio_engine.piece_for_clips("per_hit", piece["clips"], piece.get("hit_time"))
                       if self.separate else audio_engine.piece_for_clips("merged", piece["clips"]))
        audio_cfg = audio_engine.normalize(self.ctx.get("audio"))
        try:
            cache = Path(self.ctx.get("cache_dir") or tempfile.gettempdir())
            cache.mkdir(parents=True, exist_ok=True)
            out = cache / f"photo-audition-{uuid.uuid4().hex[:8]}.m4a"
            self.audition_status.setText("正在生成试听…")
            QApplication.processEvents()
            audio_engine.render_audition(audio_cfg, audio_piece, self.ctx["path"], piece["clips"],
                                         bool(self.ctx.get("has_audio")), out)
        except audio_engine.AudioError as exc:
            self.audition_status.setText(str(exc))
            self.audition_status.setStyleSheet(f"color:{AMBER};")
            return
        self._temp_files.append(out)
        self.audition_status.setText("正在试听（封面为静帧，声音按当前范围合成；不写入文件）")
        self.audition_status.setStyleSheet(f"color:{MUTED};")
        self.player.setSource(QUrl.fromLocalFile(str(out)))
        self.audio_out.setVolume(1.0)
        self.player.play()

    def _confirm_save(self):
        pieces = self._pieces()
        if not pieces or not ep.photo_check(pieces)["ok"]:
            return
        self._stop_audition()
        self.result_data = self._data()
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
        self._cleanup()
        super().accept()


# =========================================================================== ExportResultDialog

class _ResultBridge(QObject):
    progress = Signal(float, str, int, int, int)
    done = Signal(object)
    error = Signal(str)


class ExportResultDialog(CardDialog):
    def __init__(self, parent, plan, previous=None, only_indices=None):
        super().__init__(parent, width=600, padding=20)
        self.plan = plan
        self.previous = previous
        self.only_indices = only_indices
        self.cancel_event = threading.Event()
        self._thread = None
        self._running = False
        self._cancelling = False
        self.final_report = None
        self._bridge = _ResultBridge()
        self._bridge.progress.connect(self._on_progress)
        self._bridge.done.connect(self._on_done)
        self._bridge.error.connect(self._on_error)
        self._started = False

        self.title = label("准备导出", "h2", wrap=True)
        self.close_btn = icon_button("close", "关闭", size=34, icon_size=16)
        self.close_btn.clicked.connect(self.reject)
        self.body.addLayout(hbox(self.title, None, self.close_btn))
        self.sub = label("", "muted", wrap=True)
        self.body.addWidget(self.sub)
        self.bar = QProgressBar()
        self.bar.setRange(0, 100)
        self.bar.setTextVisible(False)
        self.bar.setFixedHeight(6)
        self.body.addWidget(self.bar)
        self.detail = label("", "small", wrap=True)
        self.detail.setVisible(False)
        self.body.addWidget(self.detail)
        self.notes = label("", "small", wrap=True)
        self.notes.setWordWrap(True)
        self.notes.setVisible(False)
        self.body.addWidget(self.notes)
        self.buttons = QHBoxLayout()
        self.buttons.setSpacing(8)
        self.body.addLayout(self.buttons)
        self._clear_buttons()

    # ---------------- buttons helper
    def _clear_buttons(self):
        while self.buttons.count():
            item = self.buttons.takeAt(0)
            if item.widget() is not None:
                item.widget().deleteLater()

    def _add_button(self, text, kind, slot, enabled=True, tooltip=""):
        b = button(text, kind)
        b.clicked.connect(slot)
        b.setEnabled(enabled)
        if tooltip:
            b.setToolTip(tooltip)
        self.buttons.addWidget(b)
        return b

    # ---------------- lifecycle
    def showEvent(self, event):
        super().showEvent(event)
        if not self._started:
            self._started = True
            QTimer.singleShot(40, self._start)

    def _start(self):
        self._running = True
        self._cancelling = False
        self.cancel_event = threading.Event()
        self._clear_buttons()
        self.close_btn.setEnabled(True)
        self.bar.setValue(0)
        self.detail.setText("")
        self.detail.setVisible(False)
        self.notes.setVisible(False)
        self.title.setText("正在导出…")
        self.sub.setText("")
        self._add_button("取消导出", "ghost", self._request_cancel)
        self.buttons.addStretch(1)
        plan = self.plan
        previous = self.previous if self.only_indices else None
        only = self.only_indices

        def worker():
            try:
                report = ep.run_export(plan, progress=self._emit_progress, cancel=self.cancel_event,
                                       only_indices=only, previous=previous)
                self._bridge.done.emit(report)
            except Exception as exc:
                self._bridge.error.emit(str(exc))

        self._thread = threading.Thread(target=worker, name="hoopcut-export", daemon=True)
        self._thread.start()

    def _emit_progress(self, overall, text, completed, cur, count):
        self._bridge.progress.emit(float(overall), text or "", int(completed), int(cur), int(count))

    def _on_progress(self, overall, text, completed, cur, count):
        if not self._running:
            return
        if self._cancelling:
            return
        if count > 1:
            self.title.setText(f"正在导出第 {cur} / {count} 个")
        else:
            self.title.setText("正在导出")
        item = None
        for it in self.plan["items"]:
            if it["number"] == cur:
                item = it
                break
        name = self._display_name(item) if item else ""
        self.sub.setText(f"{name}　·　已完成 {completed} 个")
        self.bar.setValue(int(round(max(0.0, min(1.0, overall)) * 100)))

    def _request_cancel(self):
        if not self._running or self._cancelling:
            return
        ok = ConfirmDialog.ask(self, "取消导出？", "已完成的文件将保留，未开始的不会导出。",
                               "取消导出", "继续导出", confirm_primary=False)
        if ok:
            self._cancelling = True
            self.cancel_event.set()
            self.title.setText("正在取消…")
            self._clear_buttons()
            b = self._add_button("正在取消…", "ghost", lambda: None, enabled=False)
            self.buttons.addStretch(1)

    def reject(self):
        if self._running:
            self._request_cancel()
            return
        super().reject()

    def _folder_to_open(self):
        if not self.plan:
            return None
        if self.plan["separate"]:
            return self.plan["folder"]
        return self.plan["dest"].parent

    def _open_folder(self):
        folder = self._folder_to_open()
        if folder and Path(folder).exists():
            QDesktopServices.openUrl(QUrl.fromLocalFile(str(folder)))

    def _open_file(self, path=None):
        target = Path(path) if path else Path(self.plan["dest"])
        if target.exists():
            QDesktopServices.openUrl(QUrl.fromLocalFile(str(target)))

    def _on_error(self, message):
        self._running = False
        self._cancelling = False
        self.final_report = None
        self.title.setText("导出没有开始")
        self.sub.setText(message)
        self._clear_buttons()
        self.buttons.addStretch(1)
        self._add_button("关闭", "primary", self.accept)
        self.close_btn.setEnabled(True)

    def _display_name(self, item):
        if item is None:
            return ""
        if not self.plan["separate"]:
            dest = Path(item["path"])
            if self.plan["format"] == "live":
                return f"{dest.stem}.jpg + {dest.stem}.mov"
            return dest.name
        return item["names"][0]

    def _item_text(self, it):
        name = self._display_name(it)
        if it["status"] == "done":
            return f"{name}　·　已保存"
        if it["status"] == "failed":
            return f"{name}　·　{it.get('error') or '失败'}"
        return f"{name}　·　未开始"

    def _success_title(self, plan, report):
        fmt = plan["format"]
        n = report["done"]
        if fmt == "mp4":
            return f"已保存 {n} 个视频"
        if fmt == "webp":
            return f"已保存 {n} 份 WebP 动图"
        if fmt == "motion":
            return f"已保存 {n} 张 Motion Photo"
        return f"已保存 {n} 组 Live Photo"

    def _location_text(self, plan):
        if plan["separate"]:
            return f"{plan['folder']}"
        return f"{plan['dest']}"

    def _on_done(self, report):
        self._running = False
        self.final_report = report
        self._cancelling = False
        plan = self.plan
        fmt = plan["format"]
        self._clear_buttons()
        self.close_btn.setEnabled(True)
        done, failed, pending = report["done"], report["failed"], report["pending"]
        cancelled = report["cancelled"]

        if report["done"] == 0 and report["failed"] == 0 and cancelled:
            self.title.setText("已取消导出")
            self.sub.setText("没有导出新文件；未开始的片段保持在原编号。")
            self.detail.setText("\n".join(self._item_text(it) for it in report["items"]))
            self.detail.setVisible(True)
            self.notes.setVisible(False)
            self.buttons.addStretch(1)
            self._add_button("关闭", "primary", self.accept)
            return

        # failure path (partial or complete)
        if failed > 0:
            if done > 0:
                self.title.setText(f"已保存 {done} 个，{failed} 个失败")
            else:
                self.title.setText(f"导出失败：{failed} 个未保存")
            failed_items = [it for it in report["items"] if it["status"] == "failed"]
            first = failed_items[0]
            self.sub.setText(f"{self._display_name(first)}　·　{first.get('error') or '失败'}")
            self.bar.setValue(int(round(done / max(1, done + failed) * 100)))
            lines = [self._item_text(it) for it in report["items"] if it["status"] != "pending"]
            if cancelled or pending:
                lines.append(f"已取消：{pending} 个未开始（已完成的保留）")
            self.detail.setText("\n".join(lines))
            self.detail.setVisible(True)
            errors = "\n".join(f"· {self._display_name(it)}：{it.get('error')}" for it in failed_items)
            self.notes.setText(errors)
            self.notes.setStyleSheet(f"color:{AMBER};background:transparent;font-size:13px;")
            self.notes.setVisible(True)
            self._add_button("查看成功项", "ghost", self._open_folder, enabled=done > 0,
                             tooltip="" if done > 0 else "还没有成功保存的文件")
            self.buttons.addStretch(1)
            self._add_button("只重试失败项", "primary", self._retry_failed)
            return

        # all successes (possibly after a cancel with some done and rest pending)
        if cancelled and pending > 0:
            self.title.setText(f"已保存 {done} 个，{pending} 个未导出")
        else:
            self.title.setText(self._success_title(plan, report))
        self.bar.setValue(100)
        total = ep.total_seconds(plan["pieces"])
        if not plan["separate"] and done == 1:
            subs = [self._display_name(plan["items"][0]) + (f"　·　{stamp_clock(round(total))}" if fmt in ("mp4", "webp") else "")]
        else:
            subs = [f"{done} 个文件已写入"]
        subs.append(self._location_text(plan))
        self.sub.setText("\n".join(subs))
        self.detail.setVisible(False)
        notes = []
        if fmt == "live":
            notes.append("配对资源已生成（相册识别未验证）：同名 JPG + MOV 必须一起导入 iPhone 相册。")
        elif fmt == "motion":
            notes.append("动态照片已生成（相册识别未验证）：请保留 *MP.jpg 原件，在 Android 相册打开并开启声音验证。")
        elif fmt == "webp":
            notes.append("WebP 动图为无声循环图片，不包含音轨。")
        if plan["audio"]["mode"] != "original" and ep.FORMATS[fmt]["audio"]:
            mode_text = "与原声混合" if plan["audio"]["mode"] == "mix" else "替换原声 / 添加音频"
            notes.append(f"已写入自定义音频（{mode_text}）：{Path(plan['audio']['file']).name}"
                         + ("；原片无声，仅写入导入音频。" if plan["audio"]["mode"] == "mix" and not plan["has_audio"] else ""))
        if ep.FORMATS[fmt]["photo"]:
            notes.append("发朋友圈前检查：在目标相册打开并开启声音 → 从朋友圈选择原件查看动态标识与预览 → "
                         "若只显示静态或无声，先核对相册与传输是否保留原件，仍不支持可保留照片并另存 MP4。是否发布由你决定。")
        if cancelled and pending > 0:
            notes.append(f"取消时已完成的 {done} 个文件保留；未开始的 {pending} 个未写入。")
        self.notes.setText("\n".join(notes))
        self.notes.setStyleSheet("color:#AAB5BC;background:transparent;font-size:13px;")
        self.notes.setVisible(bool(notes))
        self.notes.setWordWrap(True)
        self.buttons.addStretch(1)
        if fmt == "mp4" and done == 1 and not plan["separate"]:
            self._add_button("打开文件夹", "ghost", self._open_folder)
            self._add_button("播放视频", "primary", lambda: self._open_file())
        else:
            self._add_button("完成", "ghost", self.accept)
            self._add_button("打开文件夹", "primary", self._open_folder)

    def _retry_failed(self):
        if not self.final_report:
            return
        self.only_indices = ep.retry_indices(self.final_report)
        if not self.only_indices:
            return
        self.previous = self.final_report
        self._start()

    def closeEvent(self, event):
        if self._running:
            self._request_cancel()
            event.ignore()
            return
        super().closeEvent(event)
