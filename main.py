"""篮刻 HoopCut — Windows desktop editor (UI 1.0)."""
from __future__ import annotations

import hashlib
import json
import math
import os
import sys
import threading
import time
import traceback
from pathlib import Path

from PySide6.QtCore import QEvent, QPointF, QRectF, QSize, QStandardPaths, QThread, QTimer, QUrl, Qt, Signal
from PySide6.QtGui import (QColor, QDesktopServices, QFont, QFontMetrics, QIcon, QPainter, QPainterPath,
                           QPen, QPixmap, QRadialGradient)
from PySide6.QtMultimedia import QAudioOutput, QMediaPlayer
from PySide6.QtWidgets import (QAbstractButton, QApplication, QFileDialog, QFrame, QHBoxLayout, QLabel,
                               QMainWindow, QMessageBox, QProgressBar, QPushButton, QScrollArea,
                               QSizePolicy, QSlider, QStackedWidget, QVBoxLayout, QWidget)

import audio_engine
import dynamic_photo
import export_plan as ep
import media
from dialogs import ClipDetailDialog, ConfirmDialog, SoundDialog, hit_badge
from export_ui import ExportDialog, ExportResultDialog, PhotoCheckDialog
from style import (AMBER, BG, BLUE, DIM, FONT, LIME, LIME_HOVER, LIME_INK, LINE, LINE_SOFT, MUTED, PANEL,
                   PANEL_2, QSS, RED, TEXT, ball_pixmap, clock, logo, paint_ball, stamp_clock,
                   stamp_precise)
from thumbs import ThumbService
from widgets import (Brand, CardDialog, CheckMark, HitList, Poster, Segmented, Stepper, TimelineBar,
                     WaveformView, button, clear_layout, hbox, hline, icon, icon_button, label,
                     vbox, vsep, draw_icon)

VIDEO_TYPES = "*.mp4 *.mov *.m4v *.avi *.mkv *.webm *.mts *.ts *.m2ts *.wmv *.flv"
MODES = ("auto", "fixed", "moving")
PREVIEW_BEFORE, PREVIEW_AFTER = 2.0, 2.0
PAGE_INTRO, PAGE_PREPARE, PAGE_PROGRESS, PAGE_REVIEW = range(4)


def _focus_kept_index(events, focus_index):
    kept_indices = [i for i, e in enumerate(events) if e.get("keep", True)]
    if focus_index in kept_indices:
        return kept_indices.index(focus_index)
    return 0


def is_pending(hit):
    return (not hit.get("manual")) and hit.get("source") == "coarse"


def secs_text(value):
    value = max(0.0, float(value))
    if abs(value - round(value)) < 0.05:
        return f"{int(round(value))} 秒"
    return f"{value:.1f} 秒"


class CancelledWork(Exception):
    pass


class AnalyzeJob(QThread):
    updated = Signal(float, str)

    def __init__(self, path, mode):
        super().__init__()
        self.path = path
        self.mode = mode
        self.stop = threading.Event()
        self.value = None
        self.cancelled = False
        self.error = None
        self.last_emit = 0.0
        self.last_change = time.monotonic()
        self.began = time.monotonic()

    def progress(self, fraction, message):
        if self.stop.is_set() and fraction < 1:
            raise CancelledWork()
        self.last_change = time.monotonic()
        now = time.monotonic()
        if now - self.last_emit > 0.10 or fraction >= 1:
            self.last_emit = now
            self.updated.emit(float(fraction), str(message))

    def run(self):
        try:
            import vision
            self.value = vision.detect(self.path, self.mode, self.progress)
        except CancelledWork:
            self.cancelled = True
        except Exception as exc:
            self.error = str(exc) or type(exc).__name__
            try:
                (cache_dir() / "error.log").write_text(traceback.format_exc(), encoding="utf8")
            except OSError:
                pass


def cache_dir():
    path = Path(QStandardPaths.writableLocation(QStandardPaths.AppLocalDataLocation))
    path.mkdir(parents=True, exist_ok=True)
    return path


def draft_key(path, stat):
    return hashlib.sha256(f"{path}:{stat.st_size}:{stat.st_mtime_ns}".encode()).hexdigest()


# --------------------------------------------------------------------------- small custom widgets

class ModeButton(QPushButton):
    def __init__(self, title, subtitle, parent=None):
        super().__init__("", parent)
        self._title = title
        self._subtitle = subtitle
        self.setObjectName("modeBtn")
        self.setCheckable(True)
        self.setCursor(Qt.PointingHandCursor)
        self.setMinimumHeight(58)
        self.setSizePolicy(QSizePolicy.Expanding, QSizePolicy.Fixed)
        self.setAccessibleName(f"{title}，{subtitle}")

    def paintEvent(self, event):
        with QPainter(self) as p:
            p.setRenderHint(QPainter.Antialiasing)
            w, h = self.width(), self.height()
            checked = self.isChecked()
            hovered = self.underMouse()
            p.setPen(QPen(QColor("#5D7434" if checked else (LINE if hovered else "transparent")), 1.2))
            p.setBrush(QColor("#2A3322" if checked else ("#1F282A" if hovered else "transparent")))
            p.drawRoundedRect(QRectF(0.6, 0.6, w - 1.2, h - 1.2), 9, 9)
            f = QFont(FONT)
            f.setPixelSize(14)
            f.setBold(True)
            p.setFont(f)
            p.setPen(QColor(LIME if checked else TEXT))
            p.drawText(QRectF(0, 8, w, 22), Qt.AlignHCenter | Qt.AlignVCenter, self._title)
            f2 = QFont(FONT)
            f2.setPixelSize(11)
            p.setFont(f2)
            p.setPen(QColor("#B9CFA0" if checked else MUTED))
            p.drawText(QRectF(0, 30, w, 18), Qt.AlignHCenter | Qt.AlignVCenter, self._subtitle)
            if self.hasFocus():
                p.setPen(QPen(QColor(LIME), 2))
                p.setBrush(Qt.NoBrush)
                p.drawRoundedRect(QRectF(2, 2, w - 4, h - 4), 8, 8)


class CourtCard(QWidget):
    """Dashed import card: whole surface clickable and drop-aware; court art behind the copy."""
    clicked = Signal()

    def __init__(self, parent=None):
        super().__init__(parent)
        self.hovering = False
        self.setCursor(Qt.PointingHandCursor)
        self.setFocusPolicy(Qt.StrongFocus)
        self.setMinimumHeight(360)
        self.setAccessibleName("拖入一段篮球录像，选择视频")
        lay = QVBoxLayout(self)
        lay.setContentsMargins(30, 30, 30, 30)
        lay.setSpacing(8)
        lay.addStretch(5)
        self.title = label("拖入一段篮球录像", "h1")
        self.title.setStyleSheet("font-size:28px;font-weight:700;")
        self.subtitle = label("支持 MP4、MOV、MKV 等本地视频", "muted")
        choose = button("选择视频", "primary", icon_name="folder", width=176, height=46)
        choose.clicked.connect(self.clicked.emit)
        for w in (self.title, self.subtitle):
            w.setAttribute(Qt.WA_TransparentForMouseEvents, True)
        lay.addWidget(self.title, 0, Qt.AlignHCenter)
        lay.addWidget(self.subtitle, 0, Qt.AlignHCenter)
        lay.addSpacing(10)
        lay.addWidget(choose, 0, Qt.AlignHCenter)
        lay.addStretch(4)

    def set_hovering(self, value):
        if self.hovering != value:
            self.hovering = value
            self.update()

    def mouseReleaseEvent(self, event):
        if event.button() == Qt.LeftButton and self.rect().contains(event.position().toPoint()):
            self.setFocus()
            self.clicked.emit()
            event.accept()
            return
        super().mouseReleaseEvent(event)

    def keyPressEvent(self, event):
        if event.key() in (Qt.Key_Return, Qt.Key_Enter, Qt.Key_Space):
            self.clicked.emit()
            event.accept()
            return
        super().keyPressEvent(event)

    def paintEvent(self, event):
        with QPainter(self) as p:
            p.setRenderHint(QPainter.Antialiasing)
            w, h = self.width(), self.height()
            rect = QRectF(1, 1, w - 2, h - 2)
            path = QPainterPath()
            path.addRoundedRect(rect, 18, 18)
            p.save()
            p.setClipPath(path)
            grad = QRadialGradient(w / 2, h * 0.30, max(w, h) * 0.62)
            grad.setColorAt(0.0, QColor("#1A2A23"))
            grad.setColorAt(0.62, QColor("#141D1E"))
            grad.setColorAt(1.0, QColor("#111719"))
            p.fillPath(path, grad)
            # subtle court markings
            p.setPen(QPen(QColor("#263230"), 1.4))
            p.setBrush(Qt.NoBrush)
            p.drawEllipse(QPointF(w * 0.5, h * 1.12), w * 0.56, h * 0.36)
            p.drawEllipse(QPointF(w * 0.5, h * 1.12), w * 0.25, h * 0.19)
            p.drawLine(QPointF(w * 0.5, h * 0.76), QPointF(w * 0.5, h))
            p.drawLine(QPointF(0, h * 0.70), QPointF(w, h * 0.70))
            # shot artwork
            k = min(w / 560.0, h / 380.0) * 1.15
            p.save()
            p.translate(w * 0.5, h * 0.255)
            p.scale(k, k)
            p.setPen(QPen(QColor("#829286"), 2.2, Qt.DashLine, Qt.RoundCap))
            arc = QPainterPath(QPointF(-150, 20))
            arc.cubicTo(-84, -74, 10, -86, 66, -2)
            p.drawPath(arc)
            p.setPen(QPen(QColor("#8A998D"), 2.4, Qt.SolidLine, Qt.RoundCap))
            p.drawRoundedRect(QRectF(46, -34, 78, 44), 5, 5)
            p.drawRoundedRect(QRectF(72, -10, 26, 20), 2, 2)
            p.setPen(QPen(QColor("#96A498"), 1.5))
            for j in range(5):
                p.drawLine(QPointF(36 + 13 * j, 10), QPointF(58 + 6 * j, 42))
                p.drawLine(QPointF(49 + 13 * j, 10), QPointF(52 + 6 * j, 42))
            p.setPen(QPen(QColor(LIME), 4, Qt.SolidLine, Qt.RoundCap))
            p.drawLine(QPointF(30, 10), QPointF(104, 10))
            paint_ball(p, -52, -32, 25)
            p.restore()
            p.restore()
            pen = QPen(QColor(LIME if self.hovering else "#3B484C"), 2.0 if self.hovering else 1.4, Qt.DashLine)
            pen.setDashPattern([5, 4])
            p.setPen(pen)
            p.setBrush(Qt.NoBrush)
            p.drawRoundedRect(QRectF(13, 13, w - 26, h - 26), 13, 13)
            if self.hasFocus():
                p.setPen(QPen(QColor(LIME), 2))
                p.drawRoundedRect(QRectF(2, 2, w - 4, h - 4), 17, 17)


class VideoCanvas(QWidget):
    """Paints decoded video frames from a QVideoSink (reliable child overlay + screenshot capture)."""
    def __init__(self, parent=None):
        super().__init__(parent)
        from PySide6.QtMultimedia import QVideoSink
        self.sink = QVideoSink(self)
        self.sink.videoFrameChanged.connect(self._on_frame)
        self._image = None
        self.setSizePolicy(QSizePolicy.Expanding, QSizePolicy.Expanding)
        self.setMinimumHeight(120)
        self.setAccessibleName("视频画面")

    def _on_frame(self, frame):
        try:
            image = frame.toImage()
        except Exception:
            return
        if not image.isNull():
            self._image = image
            self.update()

    def clear(self):
        self._image = None
        self.update()

    def paintEvent(self, event):
        with QPainter(self) as p:
            p.fillRect(self.rect(), QColor("#06090A"))
            image = self._image
            if image is None or image.isNull():
                return
            p.setRenderHint(QPainter.SmoothPixmapTransform)
            w, h = self.width(), self.height()
            iw, ih = image.width(), image.height()
            if iw <= 0 or ih <= 0:
                return
            scale = min(w / iw, h / ih)
            dw, dh = iw * scale, ih * scale
            target = QRectF((w - dw) / 2.0, (h - dh) / 2.0, dw, dh)
            p.drawImage(target, image)


class VideoStage(QFrame):
    def __init__(self, parent=None):
        super().__init__(parent)
        self.setObjectName("videoStage")
        self.setStyleSheet("QFrame#videoStage{background:#06090A;border:1px solid #1C2528;border-radius:14px;}")
        self.setFocusPolicy(Qt.StrongFocus)
        self.setMinimumHeight(240)
        self.setAccessibleName("视频画面")
        lay = QVBoxLayout(self)
        lay.setContentsMargins(2, 2, 2, 2)
        self.stack = QStackedWidget()
        self.stack.setStyleSheet("QStackedWidget{background:#06090A;border:0;}")
        self.cover = Poster(fit="contain", radius=8, bg="#06090A", show_badge=False)
        self.video = VideoCanvas()
        self.stack.addWidget(self.cover)
        self.stack.addWidget(self.video)
        self.stack.setCurrentIndex(0)
        lay.addWidget(self.stack)
        self.badge = QLabel(self)
        self.badge.setStyleSheet(
            f"background:rgba(10,14,15,232);color:{TEXT};border-radius:8px;padding:6px 10px;"
            f"font-size:12px;font-weight:700;font-family:'{FONT}';")
        self.badge.setAttribute(Qt.WA_TransparentForMouseEvents, True)
        self.badge.hide()
        self.hint = QLabel(self)
        self.hint.setAlignment(Qt.AlignCenter)
        self.hint.setWordWrap(True)
        self.hint.setStyleSheet(
            f"background:rgba(10,14,15,210);color:{MUTED};border-radius:8px;padding:8px 12px;"
            f"font-size:13px;font-family:'{FONT}';")
        self.hint.setAttribute(Qt.WA_TransparentForMouseEvents, True)
        self.hint.hide()
        self._cover_gen = 0

    def set_cover(self, pix=None, note="", badge=None):
        self._cover_gen += 1
        gen = self._cover_gen
        if badge:
            self.set_badge(badge)
        self.cover.set_pixmap(pix)
        self.cover.set_note(note, MUTED)
        self.stack.setCurrentIndex(0)
        if self.badge.isVisible():
            self.badge.raise_()
        return gen

    def set_cover_pixmap(self, gen, pix):
        if gen == self._cover_gen and self.stack.currentIndex() == 0 and pix is not None:
            self.cover.set_pixmap(pix)
            self.cover.set_note("")

    def hide_cover(self):
        self._cover_gen += 1
        self.stack.setCurrentIndex(1)

    def resizeEvent(self, event):
        super().resizeEvent(event)
        self.badge.adjustSize()
        self.badge.move(14, 14)
        self.badge.raise_()
        if self.hint.isVisible():
            self.hint.setFixedWidth(min(420, max(160, self.width() - 60)))
            self.hint.adjustSize()
            self.hint.move((self.width() - self.hint.width()) // 2, (self.height() - self.hint.height()) // 2)
            self.hint.raise_()

    def set_badge(self, text):
        self.badge.setText(text or "")
        if text:
            self.badge.adjustSize()
            self.badge.show()
            self.badge.raise_()
        else:
            self.badge.hide()

    def set_hint(self, text):
        self.hint.setText(text or "")
        if text:
            self.hint.setFixedWidth(min(420, max(160, self.width() - 60)))
            self.hint.adjustSize()
            self.hint.move((self.width() - self.hint.width()) // 2, (self.height() - self.hint.height()) // 2)
            self.hint.show()
            self.hint.raise_()
        else:
            self.hint.hide()

    def paintEvent(self, event):
        super().paintEvent(event)
        if self.hasFocus():
            with QPainter(self) as p:
                p.setRenderHint(QPainter.Antialiasing)
                p.setPen(QPen(QColor(LIME), 2))
                p.setBrush(Qt.NoBrush)
                p.drawRoundedRect(QRectF(2, 2, self.width() - 4, self.height() - 4), 13, 13)


# --------------------------------------------------------------------------- editor

class Editor(QMainWindow):
    def __init__(self):
        super().__init__()
        self.setWindowTitle("篮刻  ·  篮球集锦剪辑")
        self.setWindowIcon(QIcon(logo()))
        self.setMinimumSize(900, 640)
        self.resize(1440, 900)
        self.setAcceptDrops(True)

        # ---- state
        self.path = None
        self.info = None
        self.file_size = 0
        self.duration = 0.0
        self.has_audio = False
        self.events = []
        self.scanned = False
        self.before = 6
        self.after = 3
        self.mode_index = 0
        self.filter_mode = 0
        self.focus_index = -1
        self.preview_target = None
        self.limit_ms = None
        self.export_format = "mp4"
        self.export_separate = False
        self.audio_cfg = audio_engine.default_audio()
        self.auditioned_key = None
        self.photo_before = None
        self.photo_after = None
        self.photo_cover_hit = 0
        self.photo_cover_offset = 0.0
        self.photo_cover_touched = False
        self.draft_file = None
        self.has_draft = False
        self.draft_ok = True
        self.save_error = ""
        self.job = None
        self._closing_pending = False
        self._page = PAGE_INTRO
        self._muted = False
        self._cinema = False
        self._layout_mode = None
        self.drawer_open = False
        self._poster_gen = 0
        self._poster_pix = None
        self._list_structure = None
        self._scrub_was_playing = False
        self._flash_token = 0
        self._job_fraction = 0.0
        self._job_message = ""
        self._job_last_change = time.monotonic()
        self.cursor_ms = 0

        self.thumbs = ThumbService(self)
        self.player = QMediaPlayer(self)
        self.audio = QAudioOutput(self)
        self.audio.setVolume(0.72)
        self.player.setAudioOutput(self.audio)

        self._build_ui()
        self._connect_player()
        self._install_drop_targets()

        self.elapsed_timer = QTimer(self)
        self.elapsed_timer.setInterval(1000)
        self.elapsed_timer.timeout.connect(self._tick_elapsed)

        self._switch_page(PAGE_INTRO)

    # ================================================================== UI construction

    def _build_ui(self):
        central = QWidget()
        central.setObjectName("root")
        self.setCentralWidget(central)
        root = QVBoxLayout(central)
        root.setContentsMargins(0, 0, 0, 0)
        root.setSpacing(0)
        self._build_header()
        root.addWidget(self.header)
        body = QWidget()
        body.setObjectName("root")
        body_lay = QVBoxLayout(body)
        body_lay.setContentsMargins(24, 18, 24, 20)
        body_lay.setSpacing(0)
        root.addWidget(body, 1)
        self.body_host = body
        self.pages = QStackedWidget()
        body_lay.addWidget(self.pages, 1)
        self._build_intro_page()
        self._build_prepare_page()
        self._build_progress_page()
        self._build_review_page()

        self.flash = QLabel(body)
        self.flash.setWordWrap(True)
        self.flash.setStyleSheet(
            f"background:#26302F;border:1px solid #44554E;color:{TEXT};border-radius:10px;"
            f"padding:10px 16px;font-size:14px;font-weight:600;")
        self.flash.hide()

    def _build_header(self):
        self.header = QFrame()
        self.header.setObjectName("headerBar")
        self.header.setFixedHeight(58)
        lay = QHBoxLayout(self.header)
        lay.setContentsMargins(24, 0, 24, 0)
        lay.setSpacing(12)
        self.brand = Brand()
        lay.addWidget(self.brand)
        lay.addWidget(vsep(20))
        self.hdr_context = label("", "muted")
        self.hdr_context.setMaximumWidth(520)
        lay.addWidget(self.hdr_context)
        lay.addStretch(1)
        self.hdr_draft = QPushButton("草稿已保存")
        self.hdr_draft.setObjectName("plain")
        self.hdr_draft.setCursor(Qt.PointingHandCursor)
        self.hdr_draft.setFocusPolicy(Qt.NoFocus)
        self.hdr_draft.clicked.connect(self._retry_save)
        lay.addWidget(self.hdr_draft)
        self.hdr_change = button("更换视频", "plain")
        self.hdr_change.clicked.connect(self.choose)
        lay.addWidget(self.hdr_change)
        self.hdr_settings = button("设置", "plain", icon_name="gear", icon_color=MUTED)
        self.hdr_settings.clicked.connect(self.open_prepare)
        lay.addWidget(self.hdr_settings)
        self.hdr_local = label("●  本机处理 · 无需上传", "lime")
        lay.addWidget(self.hdr_local)
        self.hdr_help = button("使用说明", "plain")
        self.hdr_help.clicked.connect(self.help)
        lay.addWidget(self.hdr_help)

    def _build_intro_page(self):
        page = QWidget()
        lay = QVBoxLayout(page)
        lay.setContentsMargins(0, 0, 0, 0)
        lay.setSpacing(0)
        self.intro_card = CourtCard()
        self.intro_card.clicked.connect(self.choose)
        lay.addWidget(self.intro_card, 1)
        self.intro_page = page
        self.pages.addWidget(page)

    def _build_prepare_page(self):
        page = QWidget()
        lay = QHBoxLayout(page)
        lay.setContentsMargins(0, 0, 0, 0)
        lay.setSpacing(28)
        self.prep_poster = Poster(fit="contain", radius=14, bg="#080B0D")
        self.prep_poster.setMinimumWidth(340)
        self.prep_poster.set_badge("")
        lay.addWidget(self.prep_poster, 5)

        right = QWidget()
        rv = QVBoxLayout(right)
        rv.setContentsMargins(0, 6, 0, 6)
        rv.setSpacing(8)
        self.prep_name = label("", "h1")
        self.prep_name.setSizePolicy(QSizePolicy.Ignored, QSizePolicy.Preferred)
        self.prep_change = button("更换视频", "plain")
        self.prep_change.clicked.connect(self.choose)
        rv.addLayout(hbox(self.prep_name, self.prep_change, spacing=8))
        self.prep_meta = label("", "muted")
        rv.addWidget(self.prep_meta)
        rv.addSpacing(6)
        rv.addWidget(label("拍摄机位", "caption"))
        self.prep_modes = []
        mode_row = QHBoxLayout()
        mode_row.setSpacing(8)
        for i, (title, sub) in enumerate([("自动识别", "自动寻找篮筐"), ("固定机位", "三脚架 · 半场录像"),
                                          ("移动跟拍", "手持拍摄 · 实验中")]):
            b = ModeButton(title, sub)
            b.clicked.connect(lambda checked=False, i=i: self._mode_clicked(i))
            self.prep_modes.append(b)
            mode_row.addWidget(b, 1)
        rv.addLayout(mode_row)
        rv.addWidget(label("固定单筐选「固定机位」，手持转镜选「移动跟拍」（实验中）；不确定时用自动。", "tiny", wrap=True))
        rv.addSpacing(2)
        self.prep_timing_toggle = QPushButton("片段时长")
        self.prep_timing_toggle.setObjectName("rowBtn")
        self.prep_timing_toggle.setCursor(Qt.PointingHandCursor)
        self.prep_timing_toggle.clicked.connect(self._toggle_timing_box)
        rv.addWidget(self.prep_timing_toggle, 0, Qt.AlignLeft)
        self.prep_timing_box = QFrame()
        self.prep_timing_box.setObjectName("card")
        tb = QVBoxLayout(self.prep_timing_box)
        tb.setContentsMargins(14, 10, 14, 10)
        tb.setSpacing(6)
        self.prep_before_step = Stepper(self.before, 1, 15, suffix=" 秒")
        self.prep_after_step = Stepper(self.after, 1, 10, suffix=" 秒")
        self.prep_before_step.valueChanged.connect(self._timing_step_changed)
        self.prep_after_step.valueChanged.connect(self._timing_step_changed)
        tb.addLayout(hbox(label("进球前保留", "caption"), None, self.prep_before_step, spacing=8))
        tb.addLayout(hbox(label("进球后保留", "caption"), None, self.prep_after_step, spacing=8))
        tb.addWidget(label("调整时长无需重新识别；遇到片头片尾会按实际长度截断。", "tiny", wrap=True))
        self.prep_timing_box.hide()
        rv.addWidget(self.prep_timing_box)

        self.prep_draft_card = QFrame()
        self.prep_draft_card.setObjectName("card")
        dc = QVBoxLayout(self.prep_draft_card)
        dc.setContentsMargins(14, 12, 14, 12)
        dc.setSpacing(6)
        self.prep_draft_title = label("发现上次复核草稿", "section")
        self.prep_draft_body = label("", "small", wrap=True)
        dc.addWidget(self.prep_draft_title)
        dc.addWidget(self.prep_draft_body)
        self.prep_continue = button("继续复核", "primary")
        self.prep_continue.clicked.connect(lambda: self.enter_review())
        self.prep_restart = button("重新识别", "ghost")
        self.prep_restart.clicked.connect(self.start_analyze)
        dc.addLayout(hbox(self.prep_continue, self.prep_restart, None, spacing=8))
        self.prep_draft_card.hide()
        rv.addWidget(self.prep_draft_card)

        rv.addStretch(1)
        self.prep_start = button("开始识别", "primary", height=48)
        self.prep_start.clicked.connect(self.start_analyze)
        rv.addWidget(self.prep_start)
        lay.addWidget(right, 4)
        self.prepare_page = page
        self.pages.addWidget(page)

    def _build_progress_page(self):
        page = QWidget()
        lay = QVBoxLayout(page)
        lay.setContentsMargins(0, 0, 0, 0)
        self.progress_stack = QStackedWidget()

        running = QFrame()
        running.setObjectName("panel")
        rl = QHBoxLayout(running)
        rl.setContentsMargins(24, 22, 24, 22)
        rl.setSpacing(26)
        self.prog_poster = Poster(fit="contain", radius=12, bg="#080B0D")
        self.prog_poster.setMinimumWidth(340)
        rl.addWidget(self.prog_poster, 5)
        right = QWidget()
        rv = QVBoxLayout(right)
        rv.setContentsMargins(0, 0, 0, 0)
        rv.setSpacing(8)
        self.prog_title = label("正在识别", "h2")
        self.prog_stage = label("第 1 步 / 共 2 步", "muted")
        rv.addLayout(hbox(self.prog_title, None, self.prog_stage))
        self.prog_percent = label("0%", "bigPercent")
        rv.addWidget(self.prog_percent)
        self.prog_bar = QProgressBar()
        self.prog_bar.setRange(0, 100)
        self.prog_bar.setTextVisible(False)
        self.prog_bar.setFixedHeight(6)
        rv.addWidget(self.prog_bar)
        self.prog_elapsed = label("已用 00:00", "small")
        self.prog_elapsed.setStyleSheet(f"color:{MUTED};font-family:Consolas;font-size:13px;")
        rv.addLayout(hbox(label("总进度", "small"), None, self.prog_elapsed))
        rv.addWidget(hline())
        self.prog_step1 = label("○  正在寻找投篮", "section")
        self.prog_step2 = label("○  正在核对投篮", "section")
        self.prog_step1.setWordWrap(True)
        self.prog_step2.setWordWrap(True)
        rv.addWidget(self.prog_step1)
        rv.addWidget(self.prog_step2)
        self.prog_stale = label("", "amber")
        self.prog_stale.hide()
        rv.addWidget(self.prog_stale)
        rv.addWidget(label("先按固定时间网格寻找可能的投篮，再回到原视频核对球有没有穿过篮筐。"
                           "两步共用一条总进度，切阶段不归零。", "small", wrap=True))
        rv.addStretch(1)
        self.prog_cancel = button("取消识别", "ghost")
        self.prog_cancel.clicked.connect(self.request_cancel_analysis)
        rv.addLayout(hbox(label("可以最小化窗口，完成后回到这里复核。", "small"), None, self.prog_cancel))
        rl.addWidget(right, 4)

        interrupted = QFrame()
        interrupted.setObjectName("panel")
        il = QVBoxLayout(interrupted)
        il.setContentsMargins(28, 26, 28, 26)
        il.setSpacing(10)
        il.addStretch(1)
        il.addWidget(label("识别中断，草稿还在", "h1"))
        il.addWidget(label("上次分析没有完成。重新开始会从头识别；已保存的复核记录仍可打开。", "muted", wrap=True))
        self.int_back = button("返回草稿", "ghost")
        self.int_back.clicked.connect(self._interrupted_back)
        self.int_restart = button("重新开始", "primary")
        self.int_restart.clicked.connect(self.start_analyze)
        il.addLayout(hbox(self.int_back, self.int_restart, None, spacing=10))
        il.addStretch(1)

        self.progress_stack.addWidget(running)
        self.progress_stack.addWidget(interrupted)
        lay.addWidget(self.progress_stack)
        self.progress_page = page
        self.pages.addWidget(page)

    def _build_review_page(self):
        page = QWidget()
        self.review_page = page
        self.review_layout = QHBoxLayout(page)
        self.review_layout.setContentsMargins(0, 0, 0, 0)
        self.review_layout.setSpacing(20)

        self.stage_col = QWidget()
        sv = QVBoxLayout(self.stage_col)
        sv.setContentsMargins(0, 0, 0, 0)
        sv.setSpacing(8)
        self.video_stage = VideoStage()
        self.video = self.video_stage.video
        self.player.setVideoSink(self.video.sink)
        sv.addWidget(self.video_stage, 1)

        self.btn_prev = icon_button("prev", "上一球", size=34, icon_size=17)
        self.btn_play = icon_button("play", "播放 / 暂停（空格）", size=42, icon_size=19)
        self.btn_next = icon_button("next", "下一球", size=34, icon_size=17)
        self.btn_prev.clicked.connect(lambda: self._step_hit(-1))
        self.btn_play.clicked.connect(self.toggle_play)
        self.btn_next.clicked.connect(lambda: self._step_hit(1))
        self.clock_label = label("00:00 / 00:00", "mono")
        self.btn_mark = button("＋ 补记进球　M", "ghost")
        self.btn_mark.setFixedHeight(38)
        self.btn_mark.setToolTip("在当前播放位置补记一次进球（M）；0.5 秒内已有候选时恢复为保留")
        self.btn_mark.clicked.connect(self.mark_hit)
        self.drawer_btn = button("复核列表", "plain", icon_name="more", icon_color=MUTED)
        self.drawer_btn.clicked.connect(self._toggle_drawer)
        self.drawer_btn.hide()
        self.btn_volume = icon_button("sound", "静音 / 取消静音", size=34, icon_size=18)
        self.btn_volume.clicked.connect(self.toggle_mute)
        self.btn_full = icon_button("fullscreen", "全屏画面（Esc 退出）", size=34, icon_size=18)
        self.btn_full.clicked.connect(self.toggle_cinema)
        sv.addLayout(hbox(self.btn_prev, self.btn_play, self.btn_next, 4, self.clock_label, None,
                          self.drawer_btn, self.btn_mark, self.btn_volume, self.btn_full, spacing=6))

        self.timeline = TimelineBar(show_labels=True)
        self.timeline.seeked.connect(self._on_timeline_seek)
        self.timeline.scrubStarted.connect(self._on_scrub_start)
        self.timeline.scrubFinished.connect(self._on_scrub_end)
        self.timeline.clusterClicked.connect(self._on_cluster)
        sv.addWidget(self.timeline)

        self.info_btn = QPushButton("")
        self.info_btn.setObjectName("rowBtn")
        self.info_btn.setCursor(Qt.PointingHandCursor)
        self.info_btn.setToolTip("查看进球时刻、快速回看与实际导出范围")
        self.info_btn.clicked.connect(self.open_detail)
        self.timing_btn = QPushButton("")
        self.timing_btn.setObjectName("rowBtn")
        self.timing_btn.setCursor(Qt.PointingHandCursor)
        self.timing_btn.setToolTip("调整所有片段的进球前 / 后保留秒数（无需重新识别）")
        self.timing_btn.clicked.connect(self.open_detail)
        self.full_btn = QPushButton("看完整片段")
        self.full_btn.setObjectName("rowBtn")
        self.full_btn.setIcon(icon("play", 14, MUTED))
        self.full_btn.setCursor(Qt.PointingHandCursor)
        self.full_btn.setToolTip("按实际导出范围预览当前球的完整片段")
        self.full_btn.clicked.connect(self._toggle_full_preview)
        sv.addLayout(hbox(self.info_btn, None, self.timing_btn, self.full_btn, spacing=6))
        self.review_hint = label("空格 播放　← / → 跳 1 秒　M 补记　·　点击行回看，勾选框只决定导不导出", "tiny")
        sv.addWidget(self.review_hint)
        self.review_layout.addWidget(self.stage_col, 1)

        side = QFrame()
        side.setObjectName("panel")
        self.side_panel = side
        side.setFixedWidth(380)
        sl = QVBoxLayout(side)
        sl.setContentsMargins(16, 14, 16, 14)
        sl.setSpacing(8)
        self.side_count = label("已选 0 / 0", "muted")
        self.side_close = icon_button("close", "收起复核列表", size=28, icon_size=13)
        self.side_close.setFixedSize(28, 28)
        self.side_close.clicked.connect(self._toggle_drawer)
        self.side_close.hide()
        sl.addLayout(hbox(label("进球复核", "h2"), None, self.side_count, self.side_close, spacing=6))
        self.filter_seg = Segmented(["全部 0", "需核对 0"], 0, compact=True)
        self.filter_seg.changed.connect(self._filter_changed)
        self.select_btn = button("全选", "plain")
        self.select_btn.clicked.connect(self._select_action)
        sl.addLayout(hbox(self.filter_seg, self.select_btn, spacing=6))
        self.hit_list = HitList(self.thumbs)
        self.hit_list.clicked.connect(self._row_clicked)
        self.hit_list.toggled.connect(self._row_toggled)
        self.hit_list.focusMoved.connect(self._list_focus_moved)
        sl.addWidget(self.hit_list, 1)
        sl.addWidget(hline())
        self.estimate_label = label("合并预估　00:00", "section")
        self.estimate_label.setStyleSheet(f"color:{LIME};background:transparent;font-size:14px;font-weight:700;")
        self.estimate_order = label("按原片顺序", "small")
        sl.addLayout(hbox(self.estimate_label, None, self.estimate_order))
        self.export_btn = button("导出设置", "primary", height=46)
        self.export_btn.clicked.connect(self.open_export_dialog)
        sl.addWidget(self.export_btn)
        self.review_layout.addWidget(side)
        self.pages.addWidget(page)

    # ================================================================== helpers / header / navigation

    def _set_header(self, mode):
        self.hdr_draft.hide()
        self.hdr_change.hide()
        self.hdr_settings.hide()
        self.hdr_local.hide()
        self.hdr_help.hide()
        name = Path(self.path).name if self.path else ""
        if mode == "intro":
            self.hdr_context.setText("本机处理 · 无需上传")
            self.hdr_help.show()
        elif mode == "prepare":
            if self.path:
                self.hdr_context.setText("本机处理 · 无需上传")
                self.hdr_draft.show()
            else:
                self.hdr_context.setText("本机处理 · 无需上传")
            self.hdr_help.show()
        elif mode == "progress":
            self.hdr_context.setText(name)
            self.hdr_help.show()
        elif mode == "review":
            self.hdr_context.setText(name)
            self.hdr_draft.show()
            self.hdr_change.show()
            self.hdr_settings.show()
        self._update_draft_button()

    def _update_draft_button(self):
        if self.draft_ok:
            self.hdr_draft.setText("草稿已保存")
            self.hdr_draft.setStyleSheet(f"color:{MUTED};background:transparent;border:0;")
            self.hdr_draft.setToolTip("复核记录已自动保存")
        else:
            self.hdr_draft.setText("草稿未保存 · 重试")
            self.hdr_draft.setStyleSheet(f"color:{AMBER};background:#2A2118;border:1px solid #6B4E2A;"
                                         f"border-radius:8px;padding:4px 9px;font-weight:700;")
            self.hdr_draft.setToolTip("草稿未能保存：" + (self.save_error or "请检查磁盘空间") + " · 点击重试")

    def _switch_page(self, index):
        if self._cinema:
            self._toggle_cinema()
        self._page = index
        self.pages.setCurrentIndex(index)
        if index == PAGE_INTRO:
            self._set_header("intro")
        elif index == PAGE_PREPARE:
            self._set_header("prepare")
            self._apply_responsive(force=True)
        elif index == PAGE_PROGRESS:
            self._set_header("progress")
        elif index == PAGE_REVIEW:
            self._set_header("review")
            self._apply_responsive(force=True)
        self._position_flash()

    def flash_message(self, text, ms=2600):
        self._flash_token += 1
        token = self._flash_token
        self.flash.setText(text)
        self.flash.adjustSize()
        self._position_flash()
        self.flash.show()
        self.flash.raise_()

        def hide():
            if token == self._flash_token:
                self.flash.hide()

        QTimer.singleShot(ms, hide)

    def _position_flash(self):
        if not hasattr(self, "flash"):
            return
        parent = self.body_host
        if parent is None:
            return
        self.flash.setMaximumWidth(min(640, max(240, parent.width() - 80)))
        self.flash.adjustSize()
        x = max(20, (parent.width() - self.flash.width()) // 2)
        y = max(12, parent.height() - self.flash.height() - 22)
        self.flash.move(x, y)

    def resizeEvent(self, event):
        super().resizeEvent(event)
        self._apply_responsive()
        self._position_flash()

    def _apply_responsive(self, force=False):
        if not hasattr(self, "side_panel") or self._cinema:
            return
        w = self.width()
        mode = "wide" if w >= 1100 else ("mid" if w >= 960 else "narrow")
        self._layout_mode = mode
        self.side_close.setVisible(mode == "narrow" and self.drawer_open)
        if mode in ("wide", "mid"):
            if self.drawer_open:
                self.drawer_open = False
            self.side_panel.setFixedWidth(380 if mode == "wide" else 320)
            # make sure the panel is in the review layout
            idx = self.review_layout.indexOf(self.side_panel)
            if idx == -1:
                self.side_panel.setParent(self.review_page)
                self.review_layout.insertWidget(1, self.side_panel)
            if self._page == PAGE_REVIEW:
                self.side_panel.show()
            self.drawer_btn.hide()
        else:
            idx = self.review_layout.indexOf(self.side_panel)
            if idx != -1:
                self.review_layout.removeWidget(self.side_panel)
            self.side_panel.setParent(self.review_page)
            self.side_panel.setFixedWidth(352)
            if self._page == PAGE_REVIEW:
                self.drawer_btn.show()
                if self.drawer_open:
                    self.side_panel.setGeometry(max(0, self.review_page.width() - 352), 0, 352, self.review_page.height())
                    self.side_panel.show()
                    self.side_panel.raise_()
                else:
                    self.side_panel.hide()
        if self._page == PAGE_REVIEW:
            self.drawer_btn.setText(f"复核列表 · {self._kept_count()}")
            if self.drawer_open and mode == "narrow":
                self.side_panel.raise_()

    def _toggle_drawer(self):
        self.drawer_open = not self.drawer_open
        self._apply_responsive(force=True)
        if self.drawer_open:
            self.hit_list.setFocus()

    # ================================================================== draft

    def _draft_payload(self):
        return {
            "events": self.events, "before": self.before, "after": self.after,
            "scanned": self.scanned, "mode": self.mode_index,
            "export_format": self.export_format, "export_separate": self.export_separate,
            "audio": self.audio_cfg,
            "photo_before": self.photo_before, "photo_after": self.photo_after,
            "photo_cover_hit": self.photo_cover_hit, "photo_cover_offset": self.photo_cover_offset,
            "photo_cover_touched": self.photo_cover_touched,
        }

    def save_draft(self):
        if not self.path or not self.draft_file:
            return True
        data = self._draft_payload()
        try:
            part = self.draft_file.with_suffix(".part")
            part.write_text(json.dumps(data, ensure_ascii=False), encoding="utf8")
            part.replace(self.draft_file)
            self.draft_ok = True
            self.save_error = ""
        except (OSError, TypeError, ValueError) as exc:
            self.draft_ok = False
            self.save_error = str(exc)
        self._update_draft_button()
        return self.draft_ok

    def _retry_save(self):
        if not self.path:
            return
        if self.save_draft():
            self.flash_message("草稿已保存")
        else:
            QMessageBox.warning(self, "草稿未能保存",
                                "复核记录未能保存：" + (self.save_error or "请检查磁盘空间") + "\n\n"
                                "本次选择仍保留在内存中，可清理空间后点击顶栏状态重试。")

    def _confirm_save_before_switch(self):
        if not self.path:
            return True
        if self.save_draft():
            return True
        box = QMessageBox(self)
        box.setIcon(QMessageBox.Warning)
        box.setWindowTitle("草稿未能保存")
        box.setText("当前复核记录未能保存：" + (self.save_error or "请检查磁盘空间"))
        box.setInformativeText("可以重试保存，或仍然更换视频（本次修改会丢失）。")
        retry = box.addButton("重试保存", QMessageBox.AcceptRole)
        keep = box.addButton("留在当前视频", QMessageBox.RejectRole)
        discard = box.addButton("仍然换片", QMessageBox.DestructiveRole)
        box.exec()
        clicked = box.clickedButton()
        if clicked is retry:
            if self.save_draft():
                return True
            return False
        return clicked is discard

    def _read_draft(self, file):
        if not file.is_file():
            return None
        try:
            data = json.loads(file.read_text(encoding="utf8"))
            if not isinstance(data, dict):
                return None
            return data
        except (OSError, ValueError):
            return None

    def _apply_draft(self, data):
        if "mode" in data:
            try:
                self.mode_index = max(0, min(2, int(data["mode"])))
            except (TypeError, ValueError):
                pass
        if "before" in data:
            try:
                self.before = max(1, min(15, int(data["before"])))
            except (TypeError, ValueError):
                pass
        if "after" in data:
            try:
                self.after = max(1, min(10, int(data["after"])))
            except (TypeError, ValueError):
                pass
        events = []
        for item in data.get("events") or []:
            try:
                t = float(item["time"])
            except (KeyError, TypeError, ValueError):
                continue
            if not math.isfinite(t) or t < 0:
                continue
            manual = bool(item.get("manual", False))
            source = item.get("source") if isinstance(item.get("source"), str) else ("manual" if manual else "refined")
            events.append({"time": round(t, 3), "keep": bool(item.get("keep", True)),
                           "manual": manual, "source": source})
        events.sort(key=lambda e: e["time"])
        self.events = events
        self.scanned = bool(data.get("scanned", False))
        fmt = data.get("export_format")
        if fmt in ep.FORMATS:
            self.export_format = fmt
        self.export_separate = bool(data.get("export_separate", False))
        self.audio_cfg = audio_engine.normalize(data.get("audio"))
        try:
            self.photo_before = max(1, min(15, int(data["photo_before"]))) if data.get("photo_before") is not None else None
            self.photo_after = max(1, min(10, int(data["photo_after"]))) if data.get("photo_after") is not None else None
            self.photo_cover_hit = max(0, int(data.get("photo_cover_hit", 0)))
            self.photo_cover_offset = float(data.get("photo_cover_offset", 0.0))
            self.photo_cover_touched = bool(data.get("photo_cover_touched", False))
            if not math.isfinite(self.photo_cover_offset):
                self.photo_cover_offset = 0.0
        except (TypeError, ValueError):
            self.photo_before = self.photo_after = None
            self.photo_cover_hit = 0
            self.photo_cover_offset = 0.0

    # ================================================================== load / drag & drop

    def _install_drop_targets(self):
        for widget in self.findChildren(QWidget):
            widget.setAcceptDrops(True)
            widget.installEventFilter(self)

    def eventFilter(self, obj, event):
        kind = event.type()
        if (kind in (QEvent.DragEnter, QEvent.DragMove, QEvent.Drop, QEvent.DragLeave)
                and obj is not self and isinstance(obj, QWidget) and self.isAncestorOf(obj)):
            if kind == QEvent.DragEnter:
                self.dragEnterEvent(event)
            elif kind == QEvent.DragMove:
                self.dragMoveEvent(event)
            elif kind == QEvent.DragLeave:
                self.dragLeaveEvent(event)
            else:
                self.dropEvent(event)
            return True
        return super().eventFilter(obj, event)

    @staticmethod
    def _drop_paths(event):
        data = event.mimeData()
        if not data.hasUrls():
            return []
        return [u.toLocalFile() for u in data.urls() if u.isLocalFile() and u.toLocalFile()]

    def dragEnterEvent(self, e):
        paths = self._drop_paths(e)
        if self.job or not paths:
            return
        e.acceptProposedAction()
        if self._page == PAGE_INTRO:
            self.intro_card.set_hovering(len(paths) == 1)

    def dragMoveEvent(self, e):
        if not self.job and self._drop_paths(e):
            e.acceptProposedAction()

    def dragLeaveEvent(self, e):
        if hasattr(self, "intro_card"):
            self.intro_card.set_hovering(False)

    def dropEvent(self, e):
        paths = self._drop_paths(e)
        if hasattr(self, "intro_card"):
            self.intro_card.set_hovering(False)
        if self.job or not paths:
            return
        e.acceptProposedAction()
        if len(paths) != 1:
            message = "请一次选择一段录像。"
            self.flash_message(message, 3200)
            if self._page != PAGE_INTRO:
                QMessageBox.information(self, "一次一段", "请一次选择一段录像。")
            return
        self.load(paths[0])

    def choose(self):
        if self.job:
            return
        path, _ = QFileDialog.getOpenFileName(self, "选择篮球录像", str(Path.home()), "视频 (" + VIDEO_TYPES + ")")
        if path:
            self.load(path)

    def load(self, path):
        if self.job:
            return
        if not self._confirm_save_before_switch():
            return
        try:
            resolved = str(Path(path).resolve())
            info = media.inspect_video(resolved)
            stat = Path(resolved).stat()
        except Exception as exc:
            QMessageBox.warning(self, "无法导入", str(exc) or "无法读取所选视频，请选择 MP4、MOV、MKV 等本地视频。")
            return

        # reset
        self.player.stop()
        self.path = resolved
        self.info = info
        self.file_size = stat.st_size
        self.duration = float(info["duration"])
        self.has_audio = info.get("audio") is not None
        self.events = []
        self.scanned = False
        self.before, self.after, self.mode_index = 6, 3, 0
        self.filter_mode = 0
        self.focus_index = -1
        self.preview_target = None
        self.limit_ms = None
        self.export_format = "mp4"
        self.export_separate = False
        self.audio_cfg = audio_engine.default_audio()
        self.auditioned_key = None
        self.photo_before = self.photo_after = None
        self.photo_cover_hit = 0
        self.photo_cover_offset = 0.0
        self.photo_cover_touched = False
        self._list_structure = None
        self._muted = False
        self.audio.setMuted(False)
        self.btn_volume.setIcon(icon("sound", 18, TEXT))
        self.draft_ok = True
        self.save_error = ""

        self.draft_file = cache_dir() / (draft_key(resolved, stat) + ".json")
        data = self._read_draft(self.draft_file)
        if data is not None:
            self._apply_draft(data)
        self.has_draft = data is not None and (self.scanned or bool(self.events))

        self.player.setSource(QUrl.fromLocalFile(resolved))
        self.player.pause()
        self.cursor_ms = 0
        self.timeline.set_data(self.duration, 0.0, [], [], None)
        self.clock_label.setText(f"00:00 / {clock(self.duration)}")
        self._load_poster()
        self._refresh_prepare()
        self._switch_page(PAGE_PREPARE)

    def _load_poster(self):
        self._poster_gen += 1
        gen = self._poster_gen
        self._poster_pix = None
        self.prep_poster.set_badge(clock(self.duration))
        self.prep_poster.set_pixmap(None)
        self.prep_poster.set_note("正在读取首帧…", MUTED)
        self.prog_poster.set_badge("原片 · " + clock(self.duration))
        self.prog_poster.set_pixmap(None)
        self.prog_poster.set_note("正在读取首帧…", MUTED)
        path = self.path

        def on_thumb(pix):
            if gen != self._poster_gen:
                return
            if pix is not None:
                self._poster_pix = pix
                self.prep_poster.set_pixmap(pix)
                self.prep_poster.set_note("")
                self.prog_poster.set_pixmap(pix)
                self.prog_poster.set_note("")
            else:
                self.prep_poster.set_pixmap(None)
                self.prep_poster.set_note("无法预览，换一段视频", AMBER)
                self.prog_poster.set_pixmap(None)
                self.prog_poster.set_note("无法预览，换一段视频", AMBER)

        self.thumbs.request(path, 0.0, 760, 428, on_thumb)

    # ================================================================== prepare page

    def _refresh_prepare(self):
        if not self.path or not self.info:
            return
        info = self.info
        self.prep_name.setText(Path(self.path).name)
        self.prep_name.setToolTip(self.path)
        audio_text = "有原声" if self.has_audio else "无原声"
        self.prep_meta.setText(f"{info['width']} × {info['height']}　·　{audio_text}　·　"
                               f"{self.file_size / 1048576.0:.1f} MB")
        for i, b in enumerate(self.prep_modes):
            b.blockSignals(True)
            b.setChecked(i == self.mode_index)
            b.blockSignals(False)
        self.prep_before_step.blockSignals(True)
        self.prep_after_step.blockSignals(True)
        self.prep_before_step.setValue(self.before)
        self.prep_after_step.setValue(self.after)
        self.prep_before_step.blockSignals(False)
        self.prep_after_step.blockSignals(False)
        self.prep_timing_toggle.setText(f"片段时长　前 {self.before} 秒 / 后 {self.after} 秒　　⌄")
        self.prep_timing_toggle.setToolTip("展开调整进球前 / 后保留秒数；当前 " + f"{self.before} / {self.after} 秒")
        kept = self._kept_count()
        self.prep_draft_card.setVisible(self.has_draft)
        self.prep_start.setVisible(not self.has_draft)
        if self.has_draft:
            self.prep_draft_title.setText("发现上次复核草稿")
            state = "已识别完成" if self.scanned else "识别尚未完成"
            self.prep_draft_body.setText(f"已选 {kept} / {len(self.events)} 个进球 · {state}。\n"
                                         "优先继续复核上次的选择；「重新识别」会保留手动标记与 1 秒内勾选状态。")
            self.prep_continue.setText(f"继续复核（已选 {kept} 球）")
        self.prep_start.setText("开始识别")

    def _toggle_timing_box(self):
        visible = not self.prep_timing_box.isVisible()
        self.prep_timing_box.setVisible(visible)
        arrow = "⌃" if visible else "⌄"
        self.prep_timing_toggle.setText(f"片段时长　前 {self.before} 秒 / 后 {self.after} 秒　　{arrow}")

    def _mode_clicked(self, index):
        if self.job or self.mode_index == index:
            # keep the clicked radio selected
            self._refresh_prepare()
            return
        self.mode_index = index
        self.save_draft()
        self._refresh_prepare()

    def _timing_step_changed(self, _value):
        if self.job:
            return
        self.before = self.prep_before_step.value()
        self.after = self.prep_after_step.value()
        self.save_draft()
        self._refresh_prepare()
        if self._page == PAGE_REVIEW:
            self._refresh_review()

    def open_prepare(self):
        if self.job or not self.path:
            return
        self.player.pause()
        self.save_draft()
        self._refresh_prepare()
        self._switch_page(PAGE_PREPARE)
        self.prep_start.setFocus()

    # ================================================================== analysis

    def start_analyze(self):
        if not self.path or self.job:
            return
        if not self.save_draft():
            # old draft protection still attempted; analysis can proceed with in-memory state
            pass
        self.player.pause()
        self.preview_target = None
        self.limit_ms = None
        self._job_fraction = 0.0
        self._job_message = ""
        self._job_last_change = time.monotonic()
        self.prog_bar.setValue(0)
        self.prog_percent.setText("0%")
        self.prog_title.setText("正在寻找投篮")
        self.prog_stage.setText("第 1 步 / 共 2 步")
        self.prog_step1.setText("○  正在寻找投篮")
        self.prog_step1.setStyleSheet(f"color:{TEXT};font-size:16px;font-weight:700;")
        self.prog_step2.setText("○  正在核对投篮")
        self.prog_step2.setStyleSheet(f"color:{DIM};font-size:16px;font-weight:700;")
        self.prog_stale.hide()
        self.prog_elapsed.setText("已用 00:00")
        self.prog_cancel.setText("取消识别")
        self.prog_cancel.setEnabled(True)
        job = AnalyzeJob(self.path, MODES[self.mode_index])
        job.updated.connect(self._on_job_progress)
        job.finished.connect(self._on_job_finished)
        self.job = job
        self.progress_stack.setCurrentIndex(0)
        self._switch_page(PAGE_PROGRESS)
        self.began = time.monotonic()
        self.elapsed_timer.start()
        job.start()

    def _render_progress(self, fraction, message):
        fraction = max(0.0, min(1.0, float(fraction)))
        self._job_fraction = fraction
        self._job_message = message
        percent = min(99, int(round(fraction * 100)))
        self.prog_bar.setValue(percent)
        self.prog_percent.setText(f"{percent}%")
        stage2 = fraction >= 0.42 or ("精扫" in message) or ("核对" in message)
        if stage2:
            self.prog_title.setText("正在核对投篮")
            self.prog_stage.setText("第 2 步 / 共 2 步")
            self.prog_step1.setText("✓  已找完可能的投篮")
            self.prog_step1.setStyleSheet(f"color:{LIME};font-size:16px;font-weight:700;")
            self.prog_step2.setText("◷  正在检查球有没有穿过篮筐")
            self.prog_step2.setStyleSheet(f"color:{TEXT};font-size:16px;font-weight:700;")
        else:
            self.prog_title.setText("正在寻找投篮")
            self.prog_stage.setText("第 1 步 / 共 2 步")
            self.prog_step1.setText("◷  正在寻找可能的投篮")
            self.prog_step1.setStyleSheet(f"color:{TEXT};font-size:16px;font-weight:700;")
            self.prog_step2.setText("○  正在核对投篮")
            self.prog_step2.setStyleSheet(f"color:{DIM};font-size:16px;font-weight:700;")
        # keep the detail message available as tooltip (e.g. model / decoder hints)
        self.prog_title.setToolTip(message or "")

    def _on_job_progress(self, fraction, message):
        if self.job is None:
            return
        self._job_last_change = time.monotonic()
        self._render_progress(fraction, message)
        self.prog_stale.hide()

    def _tick_elapsed(self):
        if not self.job:
            return
        elapsed = int(time.monotonic() - self.began)
        self.prog_elapsed.setText("已用 " + clock(elapsed))
        if self.job.stop.is_set():
            self.prog_stale.setText("正在停止并清理临时结果…")
            self.prog_stale.show()
            return
        stale = time.monotonic() - self._job_last_change
        if stale >= 8:
            self.prog_stale.setText(f"最近更新 {int(stale)} 秒前 · 仍在处理，可继续等待或取消。")
            self.prog_stale.show()
        else:
            self.prog_stale.hide()

    def request_cancel_analysis(self):
        job = self.job
        if job is None or job.stop.is_set():
            return
        ok = ConfirmDialog.ask(self, "停止这次识别？", "本次进度会丢失。已保存的复核记录仍可打开。",
                               "停止识别", "继续等待", confirm_primary=False)
        if not ok:
            return
        job.stop.set()
        self.prog_cancel.setText("正在取消…")
        self.prog_cancel.setEnabled(False)
        self.prog_stale.setText("正在停止并清理临时结果…")
        self.prog_stale.show()

    def _on_job_finished(self):
        job = self.job
        if job is None:
            return
        self.elapsed_timer.stop()
        self.job = None
        job.deleteLater()
        if self._closing_pending:
            self._closing_pending = False
            self.close()
            return
        if job.error is not None:
            self._switch_page(PAGE_PREPARE)
            self._refresh_prepare()
            QMessageBox.warning(self, "任务没有完成",
                                "识别没有完成：" + job.error[:600] + "\n\n已保存的复核记录仍可打开。")
            return
        if job.cancelled:
            self._show_interrupted()
            return
        # Task finished writing its result: show 100% once, then persist and enter review.
        self.prog_bar.setValue(100)
        self.prog_percent.setText("100%")
        self.prog_title.setText("分析完成")
        self.prog_step2.setText("✓  已完成核对")
        QApplication.processEvents()
        self.detected(job.value or [])

    def _show_interrupted(self):
        self.prog_cancel.setText("取消识别")
        self.prog_cancel.setEnabled(True)
        self.progress_stack.setCurrentIndex(1)
        old_exists = bool(self.events) or self.scanned
        self.int_back.setVisible(True)
        self.int_back.setText("返回草稿" if old_exists else "返回准备")
        self._switch_page(PAGE_PROGRESS)
        self.int_restart.setFocus()

    def _interrupted_back(self):
        if self.events or self.scanned:
            self.enter_review()
        else:
            self._refresh_prepare()
            self._switch_page(PAGE_PREPARE)

    def detected(self, hits):
        old = list(self.events)
        new_events = [dict(e, manual=True) for e in old if e.get("manual")]
        for h in hits:
            try:
                t = float(h["time"])
            except (KeyError, TypeError, ValueError):
                continue
            if not (0 <= t <= self.duration):
                continue
            if any(abs(e["time"] - t) < 1.0 for e in new_events):
                continue
            previous = next((e for e in old if not e.get("manual") and abs(e["time"] - t) < 1.0), {})
            source = h.get("source", "refined")
            new_events.append({
                "time": round(t, 3), "keep": bool(previous.get("keep", True)),
                "manual": False, "source": source if isinstance(source, str) else "refined",
            })
        new_events.sort(key=lambda e: e["time"])
        self.events = new_events
        self.scanned = True
        self.filter_mode = 0
        self.preview_target = None
        self.limit_ms = None
        self.focus_index = next((i for i, e in enumerate(self.events) if e.get("keep", True)), 0 if self.events else -1)
        self.has_draft = True
        self._list_structure = None
        self.save_draft()
        self._refresh_prepare()
        self.enter_review()

    # ================================================================== review

    def _kept_count(self):
        return sum(1 for e in self.events if e.get("keep", True))

    def _kept_events(self):
        return [e for e in self.events if e.get("keep", True)]

    def _merged_ranges(self, events=None, before=None, after=None):
        return ep.intervals(self.events if events is None else events,
                            self.before if before is None else before,
                            self.after if after is None else after, self.duration, merge=True)

    def _focus_hit(self):
        if 0 <= self.focus_index < len(self.events):
            return self.events[self.focus_index]
        return None

    def enter_review(self):
        if not self.path:
            return
        self.events.sort(key=lambda e: e["time"])
        if self.focus_index >= len(self.events) or self.focus_index < 0:
            self.focus_index = next((i for i, e in enumerate(self.events) if e.get("keep", True)), 0 if self.events else -1)
        self._list_structure = None
        self.cursor_ms = 0
        self.video.clear()
        self.player.setSource(QUrl.fromLocalFile(self.path))
        self.player.pause()
        self._switch_page(PAGE_REVIEW)
        self._refresh_review(rebuild=True)
        self._show_review_cover()
        self.video_stage.setFocus()

    def _show_review_cover(self):
        if not self.path:
            return
        hit = self._focus_hit()
        t = hit["time"] if hit is not None else min(1.0, self.duration * 0.2)
        note = "正在读取画面…" if self._poster_pix is None else ""
        gen = self.video_stage.set_cover(self._poster_pix, note, badge="原片")
        # refresh badge through the usual helper after set_cover
        self._update_badge()
        self._refresh_badge_raise()

        def on_thumb(pix, gen=gen):
            if pix is not None:
                self.video_stage.set_cover_pixmap(gen, pix)

        self.thumbs.request(self.path, t, 920, 520, on_thumb)

    def _refresh_badge_raise(self):
        if self.video_stage.badge.isVisible():
            self.video_stage.badge.raise_()

    def _visible_indices(self):
        if self.filter_mode == 1:
            return [i for i, e in enumerate(self.events) if is_pending(e)]
        return list(range(len(self.events)))

    def _refresh_review(self, rebuild=False):
        if not hasattr(self, "events"):
            return
        self.events.sort(key=lambda e: e["time"])
        m = len(self.events)
        n_keep = self._kept_count()
        pending = [i for i, e in enumerate(self.events) if is_pending(e)]
        p = len(pending)
        if self.filter_mode == 1 and p == 0:
            self.filter_mode = 0
            rebuild = True
        if self.focus_index >= m:
            self.focus_index = m - 1 if m else -1
        self.filter_seg.blockSignals(True)
        self.filter_seg.setOptionText(0, f"全部 {m}")
        self.filter_seg.setOptionText(1, f"需核对 {p}")
        self.filter_seg.setOptionEnabled(1, p > 0 or self.filter_mode == 1)
        self.filter_seg.setCurrent(self.filter_mode)
        self.filter_seg.blockSignals(False)
        self.side_count.setText(f"已选 {n_keep} / {m}")

        if self.filter_mode == 1:
            any_unkept = any(not self.events[i].get("keep", True) for i in pending)
            self.select_btn.setText("选中此项" if any_unkept else "排除此项")
            self.select_btn.setEnabled(bool(pending))
        else:
            self.select_btn.setText("全选" if n_keep < m else "全不选")
            self.select_btn.setEnabled(m > 0)

        # list
        visible = self._visible_indices()
        if self.focus_index not in visible and visible:
            # keep focus index only if visible; highlight nothing when filtered out
            pass
        self.hit_list.setFocusPolicy(Qt.StrongFocus)
        if rebuild or self._list_structure != (tuple(id(e) for e in self.events), self.filter_mode, self.path):
            self._list_structure = (tuple(id(e) for e in self.events), self.filter_mode, self.path)
            if not self.events:
                self.hit_list.rebuild(self.path, self.events, [], -1)
                self.hit_list.set_empty_text("没有找到进球。\n可调整机位与时长后重新识别，或在视频下方按 M「＋ 补记进球」。", True)
            elif not visible:
                self.hit_list.rebuild(self.path, self.events, [], -1)
                self.hit_list.set_empty_text("没有需要核对的进球。\n切回「全部」可查看与勾选其他候选。", True)
            else:
                self.hit_list.set_empty_text("", False)
                self.hit_list.rebuild(self.path, self.events, visible,
                                      self.focus_index if self.focus_index in visible else visible[0])
        else:
            self.hit_list.refresh(self.events, self.focus_index)

        # timeline
        kept_ranges = self._merged_ranges()
        hits_payload = [{"time": e["time"], "keep": e.get("keep", True), "pending": is_pending(e) and e.get("keep", True),
                         "event_index": i} for i, e in enumerate(self.events)]
        focus_time = self.events[self.focus_index]["time"] if 0 <= self.focus_index < m else None
        self.timeline.set_data(self.duration, self.cursor_ms / 1000.0, kept_ranges, hits_payload, focus_time)

        # info row
        hit = self._focus_hit()
        if hit is not None:
            t = hit["time"]
            a, b = max(0.0, t - self.before), min(self.duration, t + self.after)
            if hit.get("keep", True):
                self.info_btn.setText(f"第 {self.focus_index + 1:02d} 球　导出范围　{clock(a)} — {clock(b)}　·　{secs_text(b - a)}")
            else:
                self.info_btn.setText(f"第 {self.focus_index + 1:02d} 球　已排除（仅回看）　·　{clock(a)} — {clock(b)}")
            self.info_btn.setEnabled(True)
        else:
            self.info_btn.setText("还没有进球片段")
            self.info_btn.setEnabled(False)
        self.timing_btn.setText(f"前 {self.before} 秒 / 后 {self.after} 秒　⌄")
        if hit is not None:
            full = self.preview_target == (self.focus_index, "full")
            self.full_btn.setText("快速回看" if full else "看完整片段")
            self.full_btn.setEnabled(True)
        else:
            self.full_btn.setText("看完整片段")
            self.full_btn.setEnabled(False)

        # estimate / export
        total = sum(b - a for a, b in kept_ranges)
        self.estimate_label.setText(f"合并预估　{clock(round(total))}")
        if n_keep > 0:
            self.export_btn.setText(f"导出设置 · {n_keep} 球　›")
            self.export_btn.setEnabled(self.job is None)
            self.export_btn.setToolTip("打开导出设置：四种格式、合成 / 每球单独、自定义声音")
        else:
            self.export_btn.setText("请至少选择一球" if m else "没有可导出的进球")
            self.export_btn.setEnabled(False)
            self.export_btn.setToolTip("先点击候选左侧方框勾选至少一个进球" if m else "没有候选：可直接补记进球或重新识别")
        self.drawer_btn.setText(f"复核列表 · {n_keep}")
        self.clock_label.setText(f"{clock(self.cursor_ms / 1000.0)} / {clock(self.duration)}")
        self._update_badge()

    def _update_badge(self):
        target = self.preview_target
        if target and 0 <= target[0] < len(self.events):
            hit = self.events[target[0]]
            t = hit["time"]
            if target[1] == "full":
                a, b = max(0.0, t - self.before), min(self.duration, t + self.after)
                self.video_stage.set_badge(f"完整片段  {clock(a)} — {clock(b)}")
            else:
                a, b = max(0.0, t - PREVIEW_BEFORE), min(self.duration, t + PREVIEW_AFTER)
                self.video_stage.set_badge(f"快速回看  {clock(a)} — {clock(b)}")
        else:
            self.video_stage.set_badge("原片")

    # ---------------- review events

    def _filter_changed(self, index):
        self.filter_mode = 1 if index == 1 else 0
        visible = self._visible_indices()
        if visible and self.focus_index not in visible:
            self.focus_index = visible[0]
        self._refresh_review(rebuild=True)

    def _select_action(self):
        if not self.events:
            return
        if self.filter_mode == 1:
            pending = [i for i, e in enumerate(self.events) if is_pending(e)]
            target = any(not self.events[i].get("keep", True) for i in pending)
            for i in pending:
                self.events[i]["keep"] = target
        else:
            target = any(not e.get("keep", True) for e in self.events)
            for e in self.events:
                e["keep"] = target
        self.save_draft()
        self._refresh_review()

    def _row_clicked(self, index):
        self.preview_hit(index, "quick")
        if self._layout_mode == "narrow" and self.drawer_open:
            self.drawer_open = False
            self._apply_responsive(force=True)

    def _row_toggled(self, index, checked):
        if not (0 <= index < len(self.events)):
            return
        self.events[index]["keep"] = bool(checked)
        if self.filter_mode == 1 and is_pending(self.events[index]):
            pass
        self.save_draft()
        self._refresh_review()

    def _list_focus_moved(self, index):
        if 0 <= index < len(self.events):
            self.focus_index = index
            self._refresh_review()

    def preview_hit(self, index, mode="quick"):
        if self.job or not self.path or not (0 <= index < len(self.events)):
            return
        hit = self.events[index]
        t = hit["time"]
        self.focus_index = index
        if mode == "full":
            a, b = max(0.0, t - self.before), min(self.duration, t + self.after)
        else:
            a, b = max(0.0, t - PREVIEW_BEFORE), min(self.duration, t + PREVIEW_AFTER)
        self.preview_target = (index, "full" if mode == "full" else "quick")
        self.limit_ms = int(round(b * 1000))
        self.cursor_ms = int(round(a * 1000))
        self.player.pause()
        self.player.setPosition(int(round(a * 1000)))
        if b > a + 0.02:
            self.player.play()
        self.timeline.set_position(a)
        self.clock_label.setText(f"{clock(a)} / {clock(self.duration)}")
        self._refresh_review()
        self.hit_list.scroll_to(index)

    def _toggle_full_preview(self):
        if not (0 <= self.focus_index < len(self.events)):
            return
        if self.preview_target == (self.focus_index, "full"):
            self.preview_hit(self.focus_index, "quick")
        else:
            self.preview_hit(self.focus_index, "full")

    def _step_hit(self, delta):
        if not self.events or self.job:
            return
        if 0 <= self.focus_index < len(self.events):
            target = max(0, min(len(self.events) - 1, self.focus_index + delta))
        else:
            target = 0 if delta > 0 else len(self.events) - 1
        self.preview_hit(target, "quick")

    def open_detail(self):
        if self.job or not self.path or not (0 <= self.focus_index < len(self.events)):
            return
        self.player.pause()
        dlg = ClipDetailDialog(self, self.path, self.events, self.focus_index, self.duration,
                               self.before, self.after, self.thumbs,
                               on_timing_changed=self._timing_changed_from_dialog,
                               on_preview_full=lambda idx: self.preview_hit(idx, "full"),
                               on_seek=self._detail_seek)
        dlg.exec()
        self._refresh_review()

    def _timing_changed_from_dialog(self, before, after):
        self.before = max(1, min(15, int(before)))
        self.after = max(1, min(10, int(after)))
        self.save_draft()
        self._refresh_prepare()
        self._refresh_review()

    def _detail_seek(self, t):
        self.limit_ms = None
        self.preview_target = None
        self.player.pause()
        self.cursor_ms = int(round(max(0.0, min(self.duration, float(t))) * 1000))
        self.player.setPosition(self.cursor_ms)
        self.timeline.set_position(float(t))
        self.clock_label.setText(f"{clock(t)} / {clock(self.duration)}")
        self._refresh_review()

    def _on_cluster(self, indices):
        if not indices:
            return
        index = indices[0]
        if 0 <= index < len(self.events):
            self.focus_index = index
            self.player.pause()
            self._refresh_review()
            self.open_detail()

    # ---------------- player events

    def _connect_player(self):
        self.player.positionChanged.connect(self._on_position)
        self.player.playbackStateChanged.connect(self._on_play_state)
        self.player.errorOccurred.connect(self._on_player_error)

    def _on_position(self, pos):
        self.cursor_ms = max(0, int(pos))
        if self._page == PAGE_REVIEW:
            self.timeline.set_position(pos / 1000.0)
            self.clock_label.setText(f"{clock(pos / 1000.0)} / {clock(self.duration)}")
        if self.limit_ms is not None and pos >= self.limit_ms:
            self.limit_ms = None
            self.player.pause()

    def _on_play_state(self, state):
        playing = state == QMediaPlayer.PlayingState
        self.btn_play.setIcon(icon("pause" if playing else "play", 19, TEXT))
        self.btn_play.setToolTip("暂停（空格）" if playing else "播放（空格）")
        if playing:
            self.video_stage.hide_cover()

    def _on_player_error(self, *_args):
        if self.player.errorString():
            self.video_stage.set_hint("画面预览失败，请尝试 H.264 MP4 格式。")

    def toggle_play(self):
        if not self.path or self.job or self._page != PAGE_REVIEW:
            return
        if self.player.isPlaying():
            self.player.pause()
            return
        pos = max(0, self.cursor_ms)
        if pos >= self.duration * 1000 - 80:
            self.cursor_ms = 0
            self.player.setPosition(0)
            pos = 0
        if self.player.playbackState() == QMediaPlayer.StoppedState:
            self.player.setSource(QUrl.fromLocalFile(self.path))
        self.preview_target = None
        self.limit_ms = None
        self.player.play()
        self._refresh_review()

    def _nudge_play(self, delta_sec):
        if not self.path or self.job or self._page != PAGE_REVIEW:
            return
        self.preview_target = None
        self.limit_ms = None
        pos = max(0, min(int(self.duration * 1000), self.cursor_ms + int(delta_sec * 1000)))
        self.cursor_ms = pos
        self.player.setPosition(pos)
        self.timeline.set_position(pos / 1000.0)
        self.clock_label.setText(f"{clock(pos / 1000.0)} / {clock(self.duration)}")
        self._refresh_review()

    def _on_scrub_start(self):
        self._scrub_was_playing = self.player.isPlaying()
        if self._scrub_was_playing:
            self.player.pause()

    def _on_timeline_seek(self, seconds):
        if not self.path or self.job:
            return
        self.limit_ms = None
        self.preview_target = None
        self.video_stage.hide_cover()
        ms = int(round(max(0.0, min(self.duration, float(seconds))) * 1000))
        self.cursor_ms = ms
        self.player.setPosition(ms)
        self.clock_label.setText(f"{clock(ms / 1000.0)} / {clock(self.duration)}")
        self._update_badge()

    def _on_scrub_end(self):
        if self._scrub_was_playing and self.path and not self.job:
            self.player.play()
        self._scrub_was_playing = False
        self._refresh_review()

    def mark_hit(self):
        if self.job or not self.path or self._page != PAGE_REVIEW:
            return
        t = round(max(0.0, min(self.duration, self.cursor_ms / 1000.0)), 3)
        self.player.pause()
        close_index = next((i for i, e in enumerate(self.events) if abs(e["time"] - t) < 0.5), None)
        if close_index is not None:
            hit = self.events[close_index]
            hit["keep"] = True
            index = close_index
            msg = "已保留该球（距离原点不足 0.5 秒，已恢复为保留）"
        else:
            new_hit = {"time": t, "keep": True, "manual": True, "source": "manual"}
            self.events.append(new_hit)
            self.events.sort(key=lambda e: e["time"])
            index = next(i for i, e in enumerate(self.events) if e is new_hit)
            msg = f"已补记手动进球 · 第 {index + 1:02d} 球 · {stamp_precise(t)}"
        self.filter_mode = 0
        self.focus_index = index if index is not None else 0
        self.preview_target = None
        self.limit_ms = None
        self.save_draft()
        self._list_structure = None
        self._refresh_review(rebuild=True)
        self.hit_list.scroll_to(self.focus_index)
        self.timeline.set_position(self.cursor_ms / 1000.0)
        self.flash_message(msg)

    def toggle_mute(self):
        self._muted = not self._muted
        self.audio.setMuted(self._muted)
        self.btn_volume.setIcon(icon("mute" if self._muted else "sound", 18, AMBER if self._muted else TEXT))

    # ---------------- keyboard (review page)

    def keyPressEvent(self, event):
        key = event.key()
        if self._cinema and key == Qt.Key_Escape:
            self._toggle_cinema()
            event.accept()
            return
        if (key == Qt.Key_Escape and self._page == PAGE_REVIEW and self.drawer_open
                and self._layout_mode == "narrow" and not self.job):
            self.drawer_open = False
            self._apply_responsive(force=True)
            event.accept()
            return
        if self._page != PAGE_REVIEW or self.job:
            return super().keyPressEvent(event)
        focused = QApplication.focusWidget()
        if key == Qt.Key_M and not isinstance(focused, (QSlider,)):
            self.mark_hit()
            event.accept()
            return
        if isinstance(focused, (QAbstractButton, QSlider)):
            return super().keyPressEvent(event)
        if isinstance(focused, HitList):
            if key in (Qt.Key_Up, Qt.Key_Down, Qt.Key_Return, Qt.Key_Enter, Qt.Key_Space):
                return super().keyPressEvent(event)
        if key == Qt.Key_Space:
            self.toggle_play()
            event.accept()
            return
        if key in (Qt.Key_Left, Qt.Key_Right):
            self._nudge_play(-1 if key == Qt.Key_Left else 1)
            event.accept()
            return
        super().keyPressEvent(event)

    # ---------------- cinema (fullscreen focus mode)

    def _set_review_chrome(self, visible):
        for w in (self.timeline, self.info_btn, self.timing_btn, self.full_btn, self.review_hint):
            w.setVisible(visible)
        if not visible:
            self.drawer_btn.hide()
            self.side_panel.hide()
            self.btn_mark.hide()
            self.btn_prev.hide()
            self.btn_next.hide()
        else:
            self.btn_mark.show()
            self.btn_prev.show()
            self.btn_next.show()
            self._apply_responsive(force=True)
            if self._layout_mode in ("wide", "mid"):
                self.side_panel.show()

    def toggle_cinema(self):
        if self._page != PAGE_REVIEW or not self.path:
            return
        if not self._cinema:
            self._cinema = True
            self.header.hide()
            self._set_review_chrome(False)
            self.btn_full.setIcon(icon("close", 18, TEXT))
            self.btn_full.setToolTip("退出全屏画面（Esc）")
            self.showFullScreen()
            self.video_stage.setFocus()
        else:
            self._cinema = False
            self.showNormal()
            self.header.show()
            self.btn_full.setIcon(icon("fullscreen", 18, TEXT))
            self.btn_full.setToolTip("全屏画面（Esc 退出）")
            self._set_review_chrome(True)
            self._apply_responsive(force=True)

    # ================================================================== export flows

    def _export_ctx(self, fmt=None, separate=None, before=None, after=None):
        return {
            "format": fmt or self.export_format,
            "separate": self.export_separate if separate is None else separate,
            "audio": audio_engine.normalize(self.audio_cfg),
            "auditioned_key": self.auditioned_key,
            "has_audio": self.has_audio,
            "duration": self.duration,
            "events": [dict(e) for e in self.events],
            "before": self.before if before is None else before,
            "after": self.after if after is None else after,
            "stem": Path(self.path).stem if self.path else "视频",
            "path": self.path,
            "thumbs": self.thumbs,
            "focus_index": self.focus_index,
            "cache_dir": cache_dir() / "audition",
        }

    def _sound_context_for(self, separate, before=None, after=None):
        before = self.before if before is None else before
        after = self.after if after is None else after
        merged = ep.intervals(self.events, before, after, self.duration, merge=True)
        per = [p["clips"][0] for p in ep.plan_pieces(self.events, before, after, self.duration, True)]
        return {
            "source": self.path, "duration": self.duration, "has_audio": self.has_audio,
            "separate": bool(separate), "merged_clips": merged, "per_hit_clips": per,
            "auditioned_key": self.auditioned_key, "cache_dir": cache_dir() / "audition",
        }

    def _on_export_prefs_changed(self, fmt, separate, audio, auditioned_key):
        self.export_format = fmt
        self.export_separate = bool(separate)
        self.audio_cfg = audio_engine.normalize(audio)
        self.auditioned_key = auditioned_key
        self.save_draft()

    def open_export_dialog(self, fmt_override=None):
        if self.job or not self.path:
            return
        if self._kept_count() == 0:
            self.flash_message("请先勾选至少一个进球（点候选左侧方框）")
            return
        if fmt_override in ep.FORMATS:
            self.export_format = fmt_override
        self.save_draft()
        ctx = self._export_ctx()
        dlg = ExportDialog(self, ctx, self._on_export_prefs_changed)
        dlg.exec()
        if dlg.action == "photo":
            self._open_photo_check()
        elif dlg.action == "direct":
            self._direct_export()

    def _ask_destination(self, fmt, separate):
        stem = Path(self.path).stem
        base_dir = Path(self.path).parent
        if separate:
            parent = QFileDialog.getExistingDirectory(self, "选择保存位置（将在其中新建子文件夹）", str(base_dir))
            if not parent:
                return None
            return {"folder": ep.unique_folder(Path(parent), stem)}
        defaults = {
            "mp4": (f"{stem}-集锦.mp4", "MP4 视频 (*.mp4)"),
            "webp": (f"{stem}-集锦.webp", "WebP 动图 (*.webp)"),
            "motion": (f"{stem}-集锦.jpg", "Motion Photo 图片 (*.jpg)"),
            "live": (f"{stem}-集锦.jpg", "Live Photo 静态图 (*.jpg)"),
        }
        default_name, filter_text = defaults[fmt]
        title = {"mp4": "导出 MP4 集锦", "webp": "导出 WebP 动图集锦",
                 "motion": "导出 Motion Photo 集锦（自动以 MP.jpg 结尾）",
                 "live": "导出 Live Photo 集锦（同名 JPG + MOV）"}[fmt]
        chosen, _ = QFileDialog.getSaveFileName(self, title, str(base_dir / default_name), filter_text)
        if not chosen:
            return None
        final = ep.unique_audio_path(Path(chosen), fmt)
        return {"dest": final}

    def _build_plan(self, fmt, separate, dest=None, folder=None, before=None, after=None, covers=None):
        before = self.before if before is None else before
        after = self.after if after is None else after
        events = [dict(e) for e in self.events]
        return ep.build_plan(fmt, separate, self.path, events, before, after, self.duration, self.has_audio,
                             audio_engine.normalize(self.audio_cfg), dest=dest, folder=folder,
                             stem=Path(self.path).stem, cover_times_list=covers)

    def _direct_export(self):
        fmt = self.export_format
        separate = self.export_separate
        where = self._ask_destination(fmt, separate)
        if not where:
            return
        try:
            plan = self._build_plan(fmt, separate, dest=where.get("dest"), folder=where.get("folder"))
        except ep.ExportError as exc:
            QMessageBox.warning(self, "无法导出", exc.message)
            return
        self._run_plan(plan)

    def _photo_state_changed(self, data):
        self.export_separate = bool(data.get("separate", self.export_separate))
        self.photo_before = int(data.get("photo_before", self.before))
        self.photo_after = int(data.get("photo_after", self.after))
        self.photo_cover_hit = int(data.get("cover_hit", 0))
        self.photo_cover_offset = float(data.get("cover_offset", 0.0))
        self.photo_cover_touched = bool(data.get("cover_touched", self.photo_cover_touched))
        self.save_draft()

    def _open_photo_check(self, fmt_override=None):
        fmt = fmt_override if fmt_override in ("motion", "live") else self.export_format
        if fmt not in ("motion", "live"):
            fmt = "motion"
        self.export_format = fmt
        kept = self._kept_events()
        if not kept:
            self.flash_message("请先勾选至少一个进球")
            return
        ctx = self._export_ctx(fmt=fmt)
        focus_kept = _focus_kept_index(self.events, self.focus_index)
        cover_hit = self.photo_cover_hit if self.photo_cover_touched else focus_kept
        ctx.update({
            "photo_before": self.photo_before if self.photo_before is not None else self.before,
            "photo_after": self.photo_after if self.photo_after is not None else self.after,
            "cover_hit": max(0, min(cover_hit, len(kept) - 1)),
            "cover_offset": self.photo_cover_offset,
            "cover_touched": self.photo_cover_touched,
            "kept_numbers": [i + 1 for i, e in enumerate(self.events) if e.get("keep", True)],
        })
        dlg = PhotoCheckDialog(self, ctx, self._photo_state_changed)
        dlg.exec()
        data = dlg.result_data
        if not data:
            return
        self._photo_state_changed(data)
        if data.get("switch_to_mp4"):
            self.export_format = "mp4"
            self.save_draft()
            self.open_export_dialog("mp4")
            return
        separate = bool(data["separate"])
        photo_before = int(data["photo_before"])
        photo_after = int(data["photo_after"])
        cover_hit = int(data["cover_hit"])
        cover_offset = float(data["cover_offset"])
        pieces = ep.plan_pieces(self.events, photo_before, photo_after, self.duration, separate)
        if not pieces:
            QMessageBox.warning(self, "无法导出", "还没有可导出的进球片段。")
            return
        where = self._ask_destination(fmt, separate)
        if not where:
            return
        kept = self._kept_events()
        covers = ep.cover_times_for(pieces, kept, separate, photo_before, photo_after, self.duration,
                                    cover_hit, cover_offset)
        try:
            plan = self._build_plan(fmt, separate, dest=where.get("dest"), folder=where.get("folder"),
                                    before=photo_before, after=photo_after, covers=covers)
        except ep.ExportError as exc:
            QMessageBox.warning(self, "无法导出", exc.message)
            return
        self._run_plan(plan)

    def _run_plan(self, plan):
        if self.job:
            return
        try:
            ep.preflight(plan)
        except ep.ExportError as exc:
            if exc.code == "audio":
                self._handle_audio_problem(exc.message, plan)
            else:
                QMessageBox.warning(self, "无法开始导出", exc.message)
            return
        dlg = ExportResultDialog(self, plan)
        dlg.exec()
        if self.path:
            self.save_draft()

    def _handle_audio_problem(self, message, plan):
        box = QMessageBox(self)
        box.setIcon(QMessageBox.Warning)
        box.setWindowTitle("自定义音频不可用")
        box.setText("导出前检查发现自定义音频需要处理")
        box.setInformativeText(message + "\n\n可以重新选择音频，或明确改用原声；不会自动降级。")
        rechoose = box.addButton("重新选择音频", QMessageBox.ActionRole)
        use_original = box.addButton("改用原声", QMessageBox.AcceptRole)
        box.addButton("取消", QMessageBox.RejectRole)
        box.exec()
        clicked = box.clickedButton()
        if clicked is use_original:
            self.audio_cfg = audio_engine.normalize(self.audio_cfg)
            self.audio_cfg["mode"] = "original"
            self.auditioned_key = None
            self.save_draft()
            plan["audio"] = audio_engine.normalize(self.audio_cfg)
            self._run_plan(plan)
        elif clicked is rechoose:
            ctx = self._sound_context_for(plan["separate"],
                                          before=(self.photo_before if plan["format"] in ("motion", "live") and self.photo_before else self.before),
                                          after=(self.photo_after if plan["format"] in ("motion", "live") and self.photo_after else self.after))
            ctx["auditioned_key"] = self.auditioned_key
            applied = []

            def on_apply(cfg, key):
                applied.append((cfg, key))

            dlg = SoundDialog(self, self.audio_cfg, ctx, on_apply)
            dlg.exec()
            if applied:
                self.audio_cfg, self.auditioned_key = applied[-1]
                self.save_draft()
                plan["audio"] = audio_engine.normalize(self.audio_cfg)
                self._run_plan(plan)

    # ================================================================== help / close

    def help(self):
        box = QMessageBox(self)
        box.setWindowTitle("使用说明")
        box.setIcon(QMessageBox.NoIcon)
        box.setText("篮刻 HoopCut · 使用说明")
        box.setInformativeText(
            "1. 选择或拖入一段本地录像：先看首帧与时长，机位默认「自动识别」；固定单筐选「固定机位」，手持转镜选「移动跟拍」（实验中）。\n"
            "2. 片段时长默认进球前 6 秒 / 后 3 秒，可随时调整，无需重新识别；遇到片头片尾按实际长度截断。\n"
            "3. 识别先粗扫「寻找投篮」，再精扫「核对投篮」，共用一条总进度；取消、关闭窗口、返回键都会先确认。\n"
            "4. 复核页点击任意行快速回看「进球前 2 秒 → 进球后 2 秒」并在末尾暂停；点左侧方框只切换保留 / 排除，不跳播。"
            "按 M 或「＋ 补记进球」可在当前位置补记；0.5 秒内已有候选会恢复为保留。空格播放 / 暂停，← / → 跳 1 秒。\n"
            "5. 导出设置先选格式（MP4 视频 / WebP 动图 / Motion Photo / Live Photo），再选合成集锦或每球单独。\n"
            "6. 声音：MP4 / Motion Photo / Live Photo 可用自定义音频（本地音乐或解说，不请求麦克风）。仅原声为默认；"
            "与原声混合保留两条音量并可试听；替换原声丢弃原声。合成集锦只铺一次、与成片 00:00 对齐；每球单独默认从选定起点播放，"
            "「按原片同步」按对齐点从原片时间取音。短音频不自动循环（仅配乐可手动循环），余段混合保留原声 / 替换静音；"
            "长音频按成片截断并可结尾淡出；混音输出限幅。WebP 始终无声，但会暂存声音设置。\n"
            "7. Motion Photo 输出 *MP.jpg 单张内嵌视频（保留声音），写入 Android 相册 Pictures/篮刻；"
            "Live Photo 输出同名 JPG + MOV 成对文件（保留声音），导入 iPhone 需把两者一起选中；开发预览期间称「资源已生成」，"
            "是否被相册识别、朋友圈是否显示动态仍需按机型验证。\n"
            "8. 动态照片的时长上限是当前「在研版配置」（默认 30 秒，非平台通用上限）；超限时可改为每球单独、缩短照片专用范围或改用 MP4，"
            "不会自动丢球或去声。封面可在合并时点选一球，逐球默认取各自进球帧并可微调。\n"
            "9. 重新打开同一视频会显示「发现上次复核草稿」，优先继续复核；重新识别会保留手动标记与 1 秒内勾选状态。")
        box.addButton("知道了", QMessageBox.AcceptRole)
        box.exec()

    def closeEvent(self, event):
        job = self.job
        if job is not None:
            if job.stop.is_set():
                event.ignore()
                return
            ok = ConfirmDialog.ask(self, "停止这次识别？", "本次进度会丢失。已保存的复核记录仍可打开。",
                                   "停止识别", "继续等待", confirm_primary=False)
            if ok:
                self._closing_pending = True
                job.stop.set()
                self.prog_cancel.setText("正在取消…")
                self.prog_cancel.setEnabled(False)
            event.ignore()
            return
        if self.path and not self.save_draft():
            box = QMessageBox(self)
            box.setWindowTitle("草稿未保存")
            box.setIcon(QMessageBox.Warning)
            box.setText("复核记录未能保存：" + (self.save_error or "请检查磁盘空间"))
            box.setInformativeText("仍要退出吗？本次修改将丢失。")
            retry = box.addButton("重试保存", QMessageBox.AcceptRole)
            stay = box.addButton("留在应用", QMessageBox.RejectRole)
            leave = box.addButton("仍然退出", QMessageBox.DestructiveRole)
            box.exec()
            clicked = box.clickedButton()
            if clicked is retry:
                if not self.save_draft():
                    event.ignore()
                    return
            elif clicked is not leave:
                event.ignore()
                return
        try:
            self.player.stop()
        except Exception:
            pass
        self.thumbs.shutdown()
        event.accept()


def fit_window(window, screen):
    if screen is None:
        window.show()
        return
    available = screen.availableGeometry()
    width = min(1440, max(960, available.width() - 48))
    height = min(900, max(660, available.height() - 72))
    window.setMinimumSize(min(900, width), min(620, height))
    window.resize(width, height)
    frame = window.frameGeometry()
    frame.moveCenter(available.center())
    window.move(frame.topLeft())
    window.show()


def self_check(output):
    import numpy as np
    result = {"frozen": bool(getattr(sys, "frozen", False)), "executable": sys.executable}
    try:
        import cv2
        import onnxruntime as ort
        import vision
        result.update(cv2_file=str(Path(cv2.__file__).resolve()), cv2_version=cv2.__version__,
                      providers=ort.get_available_providers())
        frame = np.zeros((64, 64, 3), np.uint8)
        detector = vision.Detector(gpu=True)
        began = time.monotonic()
        detector.infer(frame)
        result["models"] = {"yolov8n": {
            "path": str(vision.MODEL),
            "providers": detector.session.get_providers(),
            "gpu": detector.gpu,
            "infer_seconds": round(time.monotonic() - began, 3),
        }}
        result["ui"] = {"theme": "1.0", "audio": "custom", "photo_limit": ep.PHOTO_MAX_SECONDS}
        result["ok"] = True
    except Exception:
        result["ok"] = False
        result["error"] = traceback.format_exc()
    Path(output).write_text(json.dumps(result, ensure_ascii=False, indent=2), encoding="utf8")
    return 0 if result.get("ok") else 1


def main():
    if len(sys.argv) >= 3 and sys.argv[1] == "--self-check":
        sys.exit(self_check(Path(sys.argv[2])))
    app = QApplication(sys.argv)
    app.setApplicationName("HoopCut")
    app.setStyle("Fusion")
    app.setStyleSheet(QSS)
    window = Editor()
    fit_window(window, app.primaryScreen())
    if len(sys.argv) > 1 and Path(sys.argv[1]).is_file():
        QTimer.singleShot(120, lambda: window.load(sys.argv[1]))
    sys.exit(app.exec())


if __name__ == "__main__":
    main()
