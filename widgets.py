"""Custom widgets for the HoopCut 1.0 desktop UI (icons, cards, timeline, waveform...)."""
from __future__ import annotations

import math

from PySide6.QtCore import QEvent, QPoint, QPointF, QRect, QRectF, QSize, Qt, Signal
from PySide6.QtGui import (QColor, QFont, QFontMetrics, QIcon, QPainter, QPainterPath, QPen, QPixmap,
                           QTextOption)
from PySide6.QtWidgets import (QButtonGroup, QDialog, QFrame, QGraphicsDropShadowEffect, QHBoxLayout,
                               QLabel, QPushButton, QScrollArea, QSizePolicy, QVBoxLayout, QWidget)

from style import (AMBER, AMBER_SOFT, BG, BLUE, BLUE_SOFT, DIM, FIELD, FONT, LIME, LIME_EDGE, LIME_HOVER,
                   LIME_INK, LIME_SOFT, LINE, LINE_SOFT, MUTED, PANEL, PANEL_2, RED, ROW_ACTIVE, ROW_HOVER,
                   TEXT, ball_pixmap, clock, stamp_clock, stamp_precise)


# --------------------------------------------------------------------------- icons

def draw_icon(p, name, rect, color=TEXT, width=1.7):
    """Draw a simple vector icon using a 24-unit design grid scaled into `rect`."""
    p.save()
    p.setRenderHint(QPainter.Antialiasing)
    p.translate(rect.x(), rect.y())
    p.scale(rect.width() / 24.0, rect.height() / 24.0)
    stroke = max(1.0, width * 24.0 / max(rect.width(), 1.0))
    pen = QPen(QColor(color), stroke, Qt.SolidLine, Qt.RoundCap, Qt.RoundJoin)
    p.setPen(pen)
    p.setBrush(Qt.NoBrush)
    c = QColor(color)
    if name == "play":
        p.setPen(Qt.NoPen)
        p.setBrush(c)
        path = QPainterPath(QPointF(7, 4.5))
        path.lineTo(19.5, 12)
        path.lineTo(7, 19.5)
        path.closeSubpath()
        p.drawPath(path)
    elif name == "pause":
        p.setPen(Qt.NoPen)
        p.setBrush(c)
        p.drawRoundedRect(QRectF(6, 5, 4, 14), 1, 1)
        p.drawRoundedRect(QRectF(14, 5, 4, 14), 1, 1)
    elif name == "prev":
        p.setPen(Qt.NoPen)
        p.setBrush(c)
        path = QPainterPath(QPointF(16.5, 5.5))
        path.lineTo(8, 12)
        path.lineTo(16.5, 18.5)
        path.closeSubpath()
        p.drawPath(path)
    elif name == "next":
        p.setPen(Qt.NoPen)
        p.setBrush(c)
        path = QPainterPath(QPointF(7.5, 5.5))
        path.lineTo(16, 12)
        path.lineTo(7.5, 18.5)
        path.closeSubpath()
        p.drawPath(path)
    elif name == "plus":
        p.drawLine(QPointF(12, 5), QPointF(12, 19))
        p.drawLine(QPointF(5, 12), QPointF(19, 12))
    elif name == "minus":
        p.drawLine(QPointF(5, 12), QPointF(19, 12))
    elif name == "check":
        p.drawLine(QPointF(4.5, 12.5), QPointF(9.5, 17.5))
        p.drawLine(QPointF(9.5, 17.5), QPointF(19.5, 6.5))
    elif name == "close":
        p.drawLine(QPointF(6, 6), QPointF(18, 18))
        p.drawLine(QPointF(18, 6), QPointF(6, 18))
    elif name == "chevron_down":
        p.drawLine(QPointF(6, 9), QPointF(12, 15))
        p.drawLine(QPointF(12, 15), QPointF(18, 9))
    elif name == "chevron_right":
        p.drawLine(QPointF(9, 6), QPointF(15, 12))
        p.drawLine(QPointF(15, 12), QPointF(9, 18))
    elif name == "chevron_left":
        p.drawLine(QPointF(15, 6), QPointF(9, 12))
        p.drawLine(QPointF(9, 12), QPointF(15, 18))
    elif name == "arrow_left":
        p.drawLine(QPointF(19, 12), QPointF(5, 12))
        p.drawLine(QPointF(5, 12), QPointF(11, 6))
        p.drawLine(QPointF(5, 12), QPointF(11, 18))
    elif name == "fullscreen":
        for a, b, c2, d in [(4, 9, 4, 4), (4, 4, 9, 4), (15, 4, 20, 4), (20, 4, 20, 9),
                            (20, 15, 20, 20), (20, 20, 15, 20), (9, 20, 4, 20), (4, 20, 4, 15)]:
            p.drawLine(QPointF(a, b), QPointF(c2, d))
    elif name == "gear":
        p.drawEllipse(QPointF(12, 12), 3.2, 3.2)
        for k in range(8):
            ang = k * math.pi / 4
            p.drawLine(QPointF(12 + 6.2 * math.cos(ang), 12 + 6.2 * math.sin(ang)),
                       QPointF(12 + 8.4 * math.cos(ang), 12 + 8.4 * math.sin(ang)))
        p.drawEllipse(QPointF(12, 12), 6.2, 6.2)
    elif name == "folder":
        path = QPainterPath()
        path.moveTo(3, 7)
        path.lineTo(3, 19)
        path.lineTo(21, 19)
        path.lineTo(21, 8.5)
        path.lineTo(12, 8.5)
        path.lineTo(9.8, 5.5)
        path.lineTo(3, 5.5)
        path.closeSubpath()
        p.drawPath(path)
        p.drawLine(QPointF(3, 9), QPointF(21, 9))
    elif name == "film":
        p.drawRoundedRect(QRectF(3, 5, 18, 14), 2, 2)
        p.drawLine(QPointF(7.5, 5), QPointF(7.5, 19))
        p.drawLine(QPointF(16.5, 5), QPointF(16.5, 19))
        for y in (9, 15):
            p.drawLine(QPointF(3, y), QPointF(7.5, y))
            p.drawLine(QPointF(16.5, y), QPointF(21, y))
    elif name == "image":
        p.drawRoundedRect(QRectF(3, 4.5, 18, 15), 2, 2)
        p.drawEllipse(QPointF(8.5, 9.2), 1.4, 1.4)
        path = QPainterPath(QPointF(4.5, 17))
        path.lineTo(9.5, 12.5)
        path.lineTo(13, 15.5)
        path.lineTo(15.5, 13)
        path.lineTo(19.5, 17)
        p.drawPath(path)
    elif name == "live":
        p.drawEllipse(QPointF(12, 12), 8.5, 8.5)
        p.drawEllipse(QPointF(12, 12), 4.8, 4.8)
        p.drawEllipse(QPointF(12, 12), 1.4, 1.4)
    elif name == "motion":
        p.drawEllipse(QPointF(12, 12), 8.2, 8.2)
        p.drawArc(QRectF(7.8, 7.8, 8.4, 8.4), 30 * 16, 150 * 16)
        p.drawEllipse(QPointF(14.6, 9.8), 1.3, 1.3)
    elif name == "sound":
        p.setPen(Qt.NoPen)
        p.setBrush(c)
        path = QPainterPath(QPointF(4, 9.5))
        path.lineTo(8, 9.5)
        path.lineTo(13, 5)
        path.lineTo(13, 19)
        path.lineTo(8, 14.5)
        path.lineTo(4, 14.5)
        path.closeSubpath()
        p.drawPath(path)
        p.setBrush(Qt.NoBrush)
        p.setPen(pen)
        p.drawArc(QRectF(12.5, 8.2, 5.5, 7.6), -60 * 16, 120 * 16)
        p.drawArc(QRectF(12.8, 5.2, 8.4, 13.6), -55 * 16, 110 * 16)
    elif name == "mute":
        p.setPen(Qt.NoPen)
        p.setBrush(c)
        path = QPainterPath(QPointF(4, 9.5))
        path.lineTo(8, 9.5)
        path.lineTo(13, 5)
        path.lineTo(13, 19)
        path.lineTo(8, 14.5)
        path.lineTo(4, 14.5)
        path.closeSubpath()
        p.drawPath(path)
        p.setBrush(Qt.NoBrush)
        p.setPen(pen)
        p.drawLine(QPointF(16, 9), QPointF(21, 15))
        p.drawLine(QPointF(21, 9), QPointF(16, 15))
    elif name == "music":
        p.drawLine(QPointF(9, 17), QPointF(9, 5))
        p.drawLine(QPointF(9, 5), QPointF(19, 3.5))
        p.drawLine(QPointF(19, 3.5), QPointF(19, 15))
        p.drawEllipse(QPointF(6.5, 17.2), 2.6, 2.2)
        p.drawEllipse(QPointF(16.5, 15.2), 2.6, 2.2)
    elif name == "clock":
        p.drawEllipse(QPointF(12, 12), 8.5, 8.5)
        p.drawLine(QPointF(12, 7.5), QPointF(12, 12))
        p.drawLine(QPointF(12, 12), QPointF(15.5, 14))
    elif name == "more":
        p.setPen(Qt.NoPen)
        p.setBrush(c)
        for x in (6, 12, 18):
            p.drawEllipse(QPointF(x, 12), 1.4, 1.4)
    elif name == "info":
        p.drawEllipse(QPointF(12, 12), 8.5, 8.5)
        p.drawLine(QPointF(12, 11), QPointF(12, 16.5))
        p.setPen(Qt.NoPen)
        p.setBrush(c)
        p.drawEllipse(QPointF(12, 8), 1.1, 1.1)
    elif name == "retry":
        p.drawArc(QRectF(4.5, 4.5, 15, 15), 40 * 16, 290 * 16)
        p.drawLine(QPointF(17.5, 4.5), QPointF(18.6, 8.6))
        p.drawLine(QPointF(18.6, 8.6), QPointF(14.6, 8.2))
    elif name == "open":
        p.drawLine(QPointF(13, 5), QPointF(19, 5))
        p.drawLine(QPointF(19, 5), QPointF(19, 11))
        p.drawLine(QPointF(19, 5), QPointF(10.5, 13.5))
        p.drawLine(QPointF(17, 14), QPointF(17, 19))
        p.drawLine(QPointF(17, 19), QPointF(5, 19))
        p.drawLine(QPointF(5, 19), QPointF(5, 7))
        p.drawLine(QPointF(5, 7), QPointF(10, 7))
    elif name == "diamond":
        path = QPainterPath(QPointF(12, 4))
        path.lineTo(18.5, 12)
        path.lineTo(12, 20)
        path.lineTo(5.5, 12)
        path.closeSubpath()
        p.drawPath(path)
    elif name == "undo":
        p.drawArc(QRectF(5, 7, 14, 11), 30 * 16, 170 * 16)
        p.drawLine(QPointF(5.5, 6.5), QPointF(5.5, 11))
        p.drawLine(QPointF(5.5, 11), QPointF(10, 11))
    else:
        p.drawEllipse(QPointF(12, 12), 8, 8)
    p.restore()


def icon_pixmap(name, size=18, color=TEXT, width=1.7):
    scale = 2
    pix = QPixmap(size * scale, size * scale)
    pix.fill(Qt.transparent)
    pix.setDevicePixelRatio(scale)
    with QPainter(pix) as p:
        draw_icon(p, name, QRectF(0, 0, size, size), color, width)
    return pix


def icon(name, size=18, color=TEXT, width=1.7):
    return QIcon(icon_pixmap(name, size, color, width))


# --------------------------------------------------------------------------- small builders

def label(text="", kind="", wrap=False, selectable=False):
    w = QLabel(text)
    if kind:
        w.setObjectName(kind)
    w.setTextFormat(Qt.PlainText)
    w.setWordWrap(wrap)
    if selectable:
        w.setTextInteractionFlags(Qt.TextSelectableByMouse)
    return w


def button(text="", kind="", icon_name=None, icon_color=None, height=None, width=None):
    b = QPushButton(text)
    if kind:
        b.setObjectName(kind)
    b.setCursor(Qt.PointingHandCursor)
    if icon_name:
        col = icon_color or (LIME_INK if kind == "primary" else TEXT)
        b.setIcon(icon(icon_name, 16, col))
        b.setIconSize(QSize(16, 16))
    if height:
        b.setFixedHeight(height)
    if width:
        b.setFixedWidth(width)
    return b


def icon_button(icon_name, tooltip="", size=36, icon_size=18, color=TEXT, kind="icon", text=""):
    b = QPushButton("")
    b.setObjectName(kind)
    b.setFixedSize(size if isinstance(size, int) else size[0], size if isinstance(size, int) else size[1])
    b.setIcon(icon(icon_name, icon_size, color))
    b.setIconSize(QSize(icon_size, icon_size))
    b.setCursor(Qt.PointingHandCursor)
    if tooltip:
        b.setToolTip(tooltip)
    b.setAccessibleName(tooltip or text)
    return b


def hline():
    f = QFrame()
    f.setObjectName("hLine")
    f.setFixedHeight(1)
    return f


def vsep(height=18):
    f = QFrame()
    f.setObjectName("headerDivider")
    f.setFixedSize(1, height)
    return f


def hbox(*items, spacing=10, margins=(0, 0, 0, 0)):
    lay = QHBoxLayout()
    lay.setContentsMargins(*margins)
    lay.setSpacing(spacing)
    for it in items:
        if it is None:
            lay.addStretch(1)
        elif isinstance(it, int):
            lay.addSpacing(it)
        elif isinstance(it, QWidget):
            lay.addWidget(it)
        else:
            lay.addLayout(it)
    return lay


def vbox(*items, spacing=10, margins=(0, 0, 0, 0)):
    lay = QVBoxLayout()
    lay.setContentsMargins(*margins)
    lay.setSpacing(spacing)
    for it in items:
        if it is None:
            lay.addStretch(1)
        elif isinstance(it, int):
            lay.addSpacing(it)
        elif isinstance(it, QWidget):
            lay.addWidget(it)
        else:
            lay.addLayout(it)
    return lay


def clear_layout(layout):
    while layout.count():
        item = layout.takeAt(0)
        w = item.widget()
        if w is not None:
            w.setParent(None)
            w.deleteLater()
        elif item.layout() is not None:
            clear_layout(item.layout())


# --------------------------------------------------------------------------- brand

class Brand(QWidget):
    def __init__(self, parent=None):
        super().__init__(parent)
        lay = QHBoxLayout(self)
        lay.setContentsMargins(0, 0, 0, 0)
        lay.setSpacing(8)
        mark = QLabel()
        mark.setPixmap(ball_pixmap(30))
        mark.setFixedSize(30, 30)
        name = label("篮刻", "brandName")
        tag = label("HOOPCUT", "brandTag")
        lay.addWidget(mark)
        lay.addWidget(name)
        lay.addSpacing(2)
        lay.addWidget(tag)
        self.setAccessibleName("篮刻 HOOPCUT")


# --------------------------------------------------------------------------- poster / image

class Poster(QWidget):
    """Rounded image area with optional badge, note and predictable placeholder look."""
    clicked = Signal()

    def __init__(self, fit="contain", radius=12, bg="#0A0D0F", show_badge=True, parent=None):
        super().__init__(parent)
        self._pix = None
        self._badge = ""
        self._note = ""
        self._fit = fit
        self._radius = radius
        self._bg = QColor(bg)
        self._dim = False
        self._show_badge = show_badge
        self._clickable = False
        self._note_color = MUTED
        self.setMinimumSize(40, 30)
        self.setSizePolicy(QSizePolicy.Expanding, QSizePolicy.Expanding)

    def set_pixmap(self, pix):
        self._pix = pix if pix is not None and not pix.isNull() else None
        self.update()

    def set_badge(self, text):
        if text != self._badge:
            self._badge = text or ""
            self.update()

    def set_note(self, text, color=MUTED):
        self._note = text or ""
        self._note_color = color
        self.update()

    def set_dim(self, dim):
        self._dim = bool(dim)
        self.update()

    def set_clickable(self, clickable=True):
        self._clickable = bool(clickable)
        self.setCursor(Qt.PointingHandCursor if clickable else Qt.ArrowCursor)

    def mouseReleaseEvent(self, event):
        if self._clickable and event.button() == Qt.LeftButton and self.rect().contains(event.position().toPoint()):
            self.clicked.emit()
            event.accept()
            return
        super().mouseReleaseEvent(event)

    def paintEvent(self, event):
        with QPainter(self) as p:
            p.setRenderHint(QPainter.Antialiasing)
            p.setRenderHint(QPainter.SmoothPixmapTransform)
            w, h = self.width(), self.height()
            if w <= 2 or h <= 2:
                return
            path = QPainterPath()
            path.addRoundedRect(QRectF(0.5, 0.5, w - 1, h - 1), self._radius, self._radius)
            p.setClipPath(path)
            p.fillRect(QRectF(0, 0, w, h), self._bg)
            if self._pix is not None:
                dpr = self._pix.devicePixelRatio() or 1.0
                pw, ph = self._pix.width() / dpr, self._pix.height() / dpr
                source = QRectF(self._pix.rect())
                if self._fit == "cover":
                    scale = max(w / max(pw, 1), h / max(ph, 1))
                    tw, th = pw * scale, ph * scale
                    target = QRectF((w - tw) / 2.0, (h - th) / 2.0, tw, th)
                else:
                    scale = min(w / max(pw, 1), h / max(ph, 1))
                    tw, th = pw * scale, ph * scale
                    target = QRectF((w - tw) / 2.0, (h - th) / 2.0, tw, th)
                p.setOpacity(0.58 if self._dim else 1.0)
                p.drawPixmap(target, self._pix, source)
                p.setOpacity(1.0)
            elif self._note:
                p.setPen(QColor(self._note_color))
                f = QFont(FONT)
                f.setPixelSize(14)
                p.setFont(f)
                option = QTextOption(Qt.AlignCenter)
                option.setWrapMode(QTextOption.WordWrap)
                rect = QRectF(16, 16, w - 32, h - 32)
                if self._badge:
                    rect.setTop(38)
                p.drawText(rect, self._note, option)
            p.setClipping(False)
            if self._badge:
                f = QFont(FONT)
                f.setPixelSize(12)
                f.setBold(True)
                fm = QFontMetrics(f)
                tw = fm.horizontalAdvance(self._badge)
                th = fm.height()
                bw, bh = tw + 18, th + 8
                br = QRectF(10, 10, bw, bh)
                p.setPen(Qt.NoPen)
                p.setBrush(QColor(12, 16, 17, 224))
                p.drawRoundedRect(br, 7, 7)
                p.setPen(QColor(TEXT))
                p.setFont(f)
                p.drawText(br, Qt.AlignCenter, self._badge)
            if self._clickable and self.hasFocus():
                p.setPen(QPen(QColor(LIME), 2))
                p.setBrush(Qt.NoBrush)
                p.drawRoundedRect(QRectF(1, 1, w - 2, h - 2), self._radius, self._radius)


# --------------------------------------------------------------------------- checkbox / stepper / segmented

class CheckMark(QWidget):
    toggled = Signal(bool)

    def __init__(self, checked=False, size=36, box=22, parent=None):
        super().__init__(parent)
        self._checked = bool(checked)
        self._hover = False
        self._box = box
        self.setFixedSize(size, size)
        self.setFocusPolicy(Qt.StrongFocus)
        self.setCursor(Qt.PointingHandCursor)
        self.setAttribute(Qt.WA_Hover, True)
        self._sync_desc()

    def isChecked(self):
        return self._checked

    def setChecked(self, value, emit=False):
        value = bool(value)
        changed = value != self._checked
        self._checked = value
        self._sync_desc()
        self.update()
        if emit and changed:
            self.toggled.emit(self._checked)

    def _sync_desc(self):
        self.setAccessibleName("保留，已勾选" if self._checked else "保留，未勾选")
        self.setToolTip("保留 / 排除（仅影响导出）")

    def enterEvent(self, event):
        self._hover = True
        self.update()
        super().enterEvent(event)

    def leaveEvent(self, event):
        self._hover = False
        self.update()
        super().leaveEvent(event)

    def mouseReleaseEvent(self, event):
        if event.button() == Qt.LeftButton and self.rect().contains(event.position().toPoint()):
            self.setFocus()
            self.setChecked(not self._checked, emit=True)
            event.accept()
            return
        super().mouseReleaseEvent(event)

    def keyPressEvent(self, event):
        if event.key() in (Qt.Key_Space, Qt.Key_Return, Qt.Key_Enter):
            self.setChecked(not self._checked, emit=True)
            event.accept()
            return
        super().keyPressEvent(event)

    def paintEvent(self, event):
        with QPainter(self) as p:
            p.setRenderHint(QPainter.Antialiasing)
            w, h = self.width(), self.height()
            size = self._box
            rect = QRectF((w - size) / 2.0, (h - size) / 2.0, size, size)
            if self._checked:
                p.setPen(Qt.NoPen)
                p.setBrush(QColor(LIME_HOVER if self._hover else LIME))
                p.drawRoundedRect(rect, 6, 6)
                draw_icon(p, "check", rect.adjusted(4.5, 4.5, -4.5, -4.5), LIME_INK, 2.2)
            else:
                p.setPen(QPen(QColor("#5C6B71" if not self._hover else MUTED), 1.6))
                p.setBrush(QColor("#141B1D" if not self._hover else "#1D272A"))
                p.drawRoundedRect(rect.adjusted(0.8, 0.8, -0.8, -0.8), 6, 6)
            if self.hasFocus():
                p.setPen(QPen(QColor(LIME), 2))
                p.setBrush(Qt.NoBrush)
                p.drawRoundedRect(QRectF(1.5, 1.5, w - 3, h - 3), 8, 8)


class Stepper(QWidget):
    valueChanged = Signal(int)

    def __init__(self, value=0, lo=0, hi=99, suffix="", prefix="", fmt=None, parent=None):
        super().__init__(parent)
        self._lo, self._hi = lo, hi
        self._suffix, self._prefix, self._fmt = suffix, prefix, fmt
        self._value = max(lo, min(hi, int(value)))
        lay = QHBoxLayout(self)
        lay.setContentsMargins(0, 0, 0, 0)
        lay.setSpacing(4)
        self.minus = QPushButton("−")
        self.minus.setObjectName("stepper")
        self.minus.setFixedSize(32, 32)
        self.minus.setCursor(Qt.PointingHandCursor)
        self.minus.setAccessibleName("减少")
        self.value_label = QLabel("")
        self.value_label.setAlignment(Qt.AlignCenter)
        self.value_label.setMinimumWidth(64)
        f = self.value_label.font()
        f.setPixelSize(14)
        f.setBold(True)
        self.value_label.setFont(f)
        self.plus = QPushButton("＋")
        self.plus.setObjectName("stepper")
        self.plus.setFixedSize(32, 32)
        self.plus.setCursor(Qt.PointingHandCursor)
        self.plus.setAccessibleName("增加")
        lay.addWidget(self.minus)
        lay.addWidget(self.value_label)
        lay.addWidget(self.plus)
        self.minus.clicked.connect(lambda: self.setValue(self._value - 1, emit=True))
        self.plus.clicked.connect(lambda: self.setValue(self._value + 1, emit=True))
        self._sync()

    def value(self):
        return self._value

    def setValue(self, value, emit=False):
        value = max(self._lo, min(self._hi, int(value)))
        changed = value != self._value
        self._value = value
        self._sync()
        if emit and changed:
            self.valueChanged.emit(self._value)

    def _sync(self):
        self.value_label.setText(self._fmt(self._value) if self._fmt else f"{self._prefix}{self._value}{self._suffix}")
        self.minus.setEnabled(self._value > self._lo)
        self.plus.setEnabled(self._value < self._hi)
        self.value_label.setAccessibleName(self.value_label.text())


class Segmented(QFrame):
    """Pill-shaped exclusive segmented control (single source name acts as an extra token)."""
    changed = Signal(int)

    def __init__(self, options, index=0, compact=False, parent=None):
        super().__init__(parent)
        self.setObjectName("chipBar")
        lay = QHBoxLayout(self)
        lay.setContentsMargins(3, 3, 3, 3)
        lay.setSpacing(2)
        self._group = QButtonGroup(self)
        self._group.setExclusive(True)
        self._buttons = []
        for i, text in enumerate(options):
            b = QPushButton(text)
            b.setObjectName("seg")
            b.setCheckable(True)
            b.setCursor(Qt.PointingHandCursor)
            b.setFocusPolicy(Qt.StrongFocus)
            if compact:
                b.setFixedHeight(32)
            self._group.addButton(b, i)
            self._buttons.append(b)
            lay.addWidget(b, 1)
            b.clicked.connect(lambda checked=False, i=i: self._on_clicked(i))
        self._buttons[max(0, min(index, len(options) - 1))].setChecked(True)

    def _on_clicked(self, index):
        self.changed.emit(index)

    def current(self):
        return self._group.checkedId()

    def setCurrent(self, index, emit=False):
        index = max(0, min(index, len(self._buttons) - 1))
        self._buttons[index].setChecked(True)
        if emit:
            self.changed.emit(index)

    def setOptionEnabled(self, index, enabled):
        self._buttons[index].setEnabled(enabled)

    def setOptionText(self, index, text):
        self._buttons[index].setText(text)


class ChoiceCard(QPushButton):
    """Format card: icon + title + subtitle + check mark, full card clickable."""
    def __init__(self, title, subtitle, icon_name, parent=None):
        super().__init__(parent)
        self._title = title
        self._subtitle = subtitle
        self._icon = icon_name
        self.setCheckable(True)
        self.setCursor(Qt.PointingHandCursor)
        self.setFixedHeight(68)
        self.setSizePolicy(QSizePolicy.Expanding, QSizePolicy.Fixed)
        self.setAccessibleName(f"{title}，{subtitle}")
        self.setStyleSheet("QPushButton{background:transparent;border:0;padding:0;min-height:68px;max-height:68px;}")

    def set_subtitle(self, text):
        self._subtitle = text
        self.update()

    def paintEvent(self, event):
        with QPainter(self) as p:
            p.setRenderHint(QPainter.Antialiasing)
            w, h = self.width(), self.height()
            checked = self.isChecked()
            hovered = self.underMouse()
            rect = QRectF(0.8, 0.8, w - 1.6, h - 1.6)
            p.setPen(QPen(QColor(LIME_EDGE if checked else ("#3C4A4F" if hovered else LINE)), 1.2 if not checked else 1.4))
            p.setBrush(QColor("#26311F" if checked else (PANEL_2 if not hovered else "#232C2F")))
            p.drawRoundedRect(rect, 11, 11)
            ic = QRectF(16, (h - 24) / 2.0, 24, 24)
            draw_icon(p, self._icon, ic, LIME if checked else MUTED, 1.6)
            f = QFont(FONT)
            f.setPixelSize(15)
            f.setBold(True)
            p.setFont(f)
            p.setPen(QColor(LIME if checked else TEXT))
            p.drawText(QRectF(50, 12, w - 86, 22), Qt.AlignVCenter | Qt.AlignLeft, self._title)
            f2 = QFont(FONT)
            f2.setPixelSize(12)
            p.setFont(f2)
            p.setPen(QColor("#B9CFA0" if checked else MUTED))
            p.drawText(QRectF(50, 34, w - 86, 20), Qt.AlignVCenter | Qt.AlignLeft, self._subtitle)
            if checked:
                draw_icon(p, "check", QRectF(w - 32, (h - 18) / 2.0, 18, 18), LIME, 2.0)
            if self.hasFocus():
                p.setPen(QPen(QColor(LIME), 2))
                p.setBrush(Qt.NoBrush)
                p.drawRoundedRect(QRectF(2, 2, w - 4, h - 4), 10, 10)


# --------------------------------------------------------------------------- timeline

class TimelineBar(QWidget):
    """Overview scrub bar: retained green bands, hit markers, cluster badges and playhead."""
    seeked = Signal(float)
    scrubStarted = Signal()
    scrubFinished = Signal()
    clusterClicked = Signal(list)

    def __init__(self, show_labels=True, parent=None):
        super().__init__(parent)
        self.duration = 0.0
        self.position = 0.0
        self.ranges = []
        self.hits = []
        self.focus_time = None
        self.show_labels = show_labels
        self._drag = False
        self._near_cluster = None
        self._clusters = []
        self.setMouseTracking(True)
        self.setFocusPolicy(Qt.NoFocus)
        self.setMinimumHeight(58 if show_labels else 34)
        self.setAccessibleName("时间轴")
        self.setToolTip("绿带是保留区间；点击或拖动定位。点位密集时聚成数量标记。")

    def set_data(self, duration, position, ranges, hits, focus_time=None):
        self.duration = max(0.001, float(duration))
        self.position = max(0.0, float(position))
        self.ranges = list(ranges)
        self.hits = list(hits)
        self.focus_time = focus_time
        self.update()

    def set_position(self, seconds):
        if self._drag:
            return
        self.position = max(0.0, float(seconds))
        self.update()

    def _geom(self):
        left, right = 8.0, self.width() - 8.0
        return left, max(1.0, right - left)

    def _x(self, t):
        left, span = self._geom()
        return left + span * max(0.0, min(1.0, t / self.duration))

    def _t(self, x):
        left, span = self._geom()
        return max(0.0, min(self.duration, (x - left) / span * self.duration))

    def _cluster_positions(self):
        marks = []
        for i, hit in enumerate(self.hits):
            x = self._x(hit["time"])
            marks.append((x, i))
        marks.sort(key=lambda v: v[0])
        clusters = []
        for x, i in marks:
            if clusters and abs(x - clusters[-1]["x"]) <= 13.0:
                clusters[-1]["indices"].append(i)
                clusters[-1]["x"] = sum(self._x(self.hits[j]["time"]) for j in clusters[-1]["indices"]) / len(clusters[-1]["indices"])
            else:
                clusters.append({"x": x, "indices": [i]})
        self._clusters = clusters
        return clusters

    def paintEvent(self, event):
        with QPainter(self) as p:
            p.setRenderHint(QPainter.Antialiasing)
            w, h = self.width(), self.height()
            left, span = self._geom()
            cy = 13.0
            # rail
            p.setPen(Qt.NoPen)
            p.setBrush(QColor("#344044"))
            p.drawRoundedRect(QRectF(left, cy - 2.5, span, 5), 2.5, 2.5)
            # kept ranges
            for a, b in self.ranges:
                x1, x2 = self._x(a), self._x(b)
                if x2 - x1 < 2:
                    x2 = x1 + 2
                p.setPen(Qt.NoPen)
                p.setBrush(QColor(205, 249, 105, 170))
                p.drawRoundedRect(QRectF(x1, cy - 4.5, x2 - x1, 9), 4.5, 4.5)
            # focus tick
            if self.focus_time is not None:
                fx = self._x(self.focus_time)
                p.setPen(QPen(QColor("#FFFFFF"), 1.2))
                p.drawLine(QPointF(fx, cy - 9), QPointF(fx, cy + 9))
            # hits & clusters
            for cl in self._cluster_positions():
                if len(cl["indices"]) > 1:
                    cx = cl["x"]
                    p.setPen(QPen(QColor(AMBER), 1.2))
                    p.setBrush(QColor("#2B2418"))
                    p.drawEllipse(QPointF(cx, cy), 8.5, 8.5)
                    p.setPen(QColor(TEXT))
                    f = QFont(FONT)
                    f.setPixelSize(10)
                    f.setBold(True)
                    p.setFont(f)
                    p.drawText(QRectF(cx - 9, cy - 8, 18, 16), Qt.AlignCenter, str(len(cl["indices"])))
                    continue
                i = cl["indices"][0]
                hit = self.hits[i]
                x = cl["x"]
                if hit.get("keep", True):
                    p.setPen(Qt.NoPen)
                    p.setBrush(QColor(AMBER if hit.get("pending") else LIME))
                    p.drawEllipse(QPointF(x, cy), 4.0, 4.0)
                    if hit.get("pending"):
                        p.setPen(QPen(QColor("#15191B"), 1.2))
                        p.setBrush(Qt.NoBrush)
                        p.drawEllipse(QPointF(x, cy), 4.0, 4.0)
                else:
                    p.setPen(QPen(QColor("#8B9AA0"), 1.4))
                    p.setBrush(QColor(BG))
                    p.drawEllipse(QPointF(x, cy), 4.2, 4.2)
            # playhead
            px = self._x(self.position)
            p.setPen(QPen(QColor("#FFFFFF"), 1.8))
            p.drawLine(QPointF(px, 2), QPointF(px, cy + 11))
            p.setPen(Qt.NoPen)
            p.setBrush(QColor("#FFFFFF"))
            p.drawEllipse(QPointF(px, 3.2), 2.6, 2.6)
            # labels
            if self.show_labels:
                f = QFont("Consolas")
                f.setPixelSize(11)
                p.setFont(f)
                p.setPen(QColor(MUTED))
                ticks = 5 if w > 420 else 4
                for k in range(ticks):
                    t = self.duration * k / (ticks - 1)
                    x = self._x(t)
                    s = stamp_clock(round(t))
                    fm = QFontMetrics(f)
                    tw = fm.horizontalAdvance(s)
                    if k == 0:
                        rect = QRectF(left, 30, tw + 4, 16)
                        align = Qt.AlignLeft
                    elif k == ticks - 1:
                        rect = QRectF(w - 8 - tw - 4, 30, tw + 4, 16)
                        align = Qt.AlignRight
                    else:
                        rect = QRectF(x - tw / 2 - 4, 30, tw + 8, 16)
                        align = Qt.AlignCenter
                    p.drawText(rect, align, s)

    def _cluster_at(self, x):
        for cl in self._clusters:
            if len(cl["indices"]) > 1 and abs(x - cl["x"]) <= 10.0:
                return cl
        return None

    def mousePressEvent(self, event):
        if event.button() != Qt.LeftButton:
            return
        x = event.position().x()
        cl = self._cluster_at(x)
        if cl is not None:
            self.clusterClicked.emit([self.hits[i]["event_index"] for i in cl["indices"]])
            return
        self._drag = True
        self.scrubStarted.emit()
        self.position = self._t(x)
        self.update()
        self.seeked.emit(self.position)

    def mouseMoveEvent(self, event):
        if self._drag:
            self.position = self._t(event.position().x())
            self.update()
            self.seeked.emit(self.position)
        else:
            cl = self._cluster_at(event.position().x())
            self.setCursor(Qt.PointingHandCursor if cl is not None else Qt.ArrowCursor)

    def mouseReleaseEvent(self, event):
        if self._drag and event.button() == Qt.LeftButton:
            self._drag = False
            self.position = self._t(event.position().x())
            self.update()
            self.seeked.emit(self.position)
            self.scrubFinished.emit()


class RangeBars(QWidget):
    """Two proportional range bars from the design's hit detail (quick look vs actual export)."""
    def __init__(self, parent=None):
        super().__init__(parent)
        self.lo, self.hi = 0.0, 1.0
        self.quick = (0.0, 0.0)
        self.export = (0.0, 0.0)
        self.setFixedHeight(78)

    def set_data(self, lo, hi, quick, export):
        self.lo, self.hi = float(lo), max(float(hi), float(lo) + 0.01)
        self.quick = quick
        self.export = export
        self.update()

    def paintEvent(self, event):
        with QPainter(self) as p:
            p.setRenderHint(QPainter.Antialiasing)
            w = self.width()
            label_w = 76
            bar_x = label_w + 10
            bar_w = max(20, w - bar_x - 6)
            f = QFont(FONT)
            f.setPixelSize(13)
            f.setBold(True)
            p.setFont(f)
            p.setPen(QColor(TEXT))
            p.drawText(QRectF(0, 8, label_w, 24), Qt.AlignVCenter | Qt.AlignLeft, "快速回看")
            p.drawText(QRectF(0, 44, label_w, 24), Qt.AlignVCenter | Qt.AlignLeft, "实际导出")

            def fx(t):
                return bar_x + bar_w * max(0.0, min(1.0, (t - self.lo) / (self.hi - self.lo)))

            def bar(y, a, b, fill, text):
                x1, x2 = fx(a), fx(b)
                x2 = max(x1 + 4, x2)
                rect = QRectF(x1, y, min(x2, bar_x + bar_w) - x1, 24)
                p.setPen(Qt.NoPen)
                p.setBrush(QColor(fill))
                p.drawRoundedRect(rect, 5, 5)
                f2 = QFont("Consolas")
                f2.setPixelSize(12)
                f2.setBold(True)
                p.setFont(f2)
                p.setPen(QColor("#1A2224" if fill == LIME else "#11202C"))
                p.drawText(rect, Qt.AlignCenter, text)

            bar(8, self.quick[0], self.quick[1], BLUE, f"{stamp_clock(round(self.quick[0]))} — {stamp_clock(round(self.quick[1]))}")
            bar(44, self.export[0], self.export[1], LIME, f"{stamp_clock(round(self.export[0]))} — {stamp_clock(round(self.export[1]))}")


# --------------------------------------------------------------------------- waveform

class WaveformView(QWidget):
    startChanged = Signal(float)

    def __init__(self, parent=None):
        super().__init__(parent)
        self.peaks = []
        self.duration = 0.0
        self.start = 0.0
        self.selected_len = 0.0     # length highlighted from start (loop range or needed span)
        self.use_len = 0.0          # actually used seconds from start (for fade marker)
        self.fade = 0.0
        self.looped = False
        self._drag = False
        self.setMinimumHeight(112)
        self.setCursor(Qt.PointingHandCursor)
        self.setAccessibleName("音频波形，拖动设置音频起点")

    def set_state(self, peaks, duration, start, selected_len, use_len, fade=0.0, looped=False):
        self.peaks = list(peaks or [])
        self.duration = max(0.01, float(duration))
        self.start = max(0.0, min(float(start), self.duration))
        self.selected_len = max(0.0, float(selected_len))
        self.use_len = max(0.0, float(use_len))
        self.fade = max(0.0, float(fade))
        self.looped = bool(looped)
        self.update()

    def _pad(self):
        return 10.0

    def _x_to_t(self, x):
        pad = self._pad()
        span = max(1.0, self.width() - pad * 2)
        return max(0.0, min(self.duration, (x - pad) / span * self.duration))

    def _t_to_x(self, t):
        pad = self._pad()
        span = max(1.0, self.width() - pad * 2)
        return pad + span * max(0.0, min(1.0, t / self.duration))

    def _set_from_x(self, x):
        limit = max(0.0, self.duration - 0.05)
        value = round(min(limit, self._x_to_t(x)) * 10) / 10.0
        if abs(value - self.start) > 1e-9:
            self.start = value
            self.update()
            self.startChanged.emit(value)

    def mousePressEvent(self, event):
        if event.button() == Qt.LeftButton:
            self._drag = True
            self._set_from_x(event.position().x())

    def mouseMoveEvent(self, event):
        if self._drag:
            self._set_from_x(event.position().x())

    def mouseReleaseEvent(self, event):
        self._drag = False

    def paintEvent(self, event):
        with QPainter(self) as p:
            p.setRenderHint(QPainter.Antialiasing)
            w, h = self.width(), self.height()
            rect = QRectF(1, 1, w - 2, h - 2)
            p.setPen(QPen(QColor(LINE), 1))
            p.setBrush(QColor("#131A1C"))
            p.drawRoundedRect(rect, 10, 10)
            pad = self._pad()
            top, bottom = 18.0, h - 18.0
            mid = (top + bottom) / 2.0
            half = (bottom - top) / 2.0
            span = max(1.0, w - pad * 2)
            n = len(self.peaks)
            if n == 0:
                p.setPen(QPen(QColor("#39464A"), 1))
                p.drawLine(QPointF(pad, mid), QPointF(w - pad, mid))
                return
            sel_end = self.start + self.selected_len
            use_end = self.start + self.use_len
            x_start = self._t_to_x(self.start)
            x_sel_end = self._t_to_x(sel_end)
            # selection frame background
            p.setPen(Qt.NoPen)
            p.setBrush(QColor(205, 249, 105, 22))
            p.drawRoundedRect(QRectF(x_start, top - 6, max(4.0, x_sel_end - x_start), bottom - top + 12), 6, 6)
            bar_step = span / max(1, n)
            bar_w = max(1.6, bar_step * 0.55)
            for i, peak in enumerate(self.peaks):
                t0 = i * self.duration / n
                t1 = (i + 1) * self.duration / n
                if t1 <= self.start:
                    color = QColor("#46565B")
                elif t0 <= sel_end and (self.looped or t0 < use_end + 1e-6):
                    color = QColor(LIME)
                else:
                    color = QColor("#46565B")
                x = pad + span * (i + 0.5) / n
                amp = max(2.0, (peak ** 0.9) * half)
                p.setPen(QPen(color, bar_w, Qt.SolidLine, Qt.RoundCap))
                p.drawLine(QPointF(x, mid - amp), QPointF(x, mid + amp))
            # used boundary (dotted) for short audio
            if not self.looped and self.use_len + 0.05 < self.selected_len:
                x_use = self._t_to_x(use_end)
                pen = QPen(QColor(AMBER), 1.2, Qt.DashLine)
                p.setPen(pen)
                p.drawLine(QPointF(x_use, top - 4), QPointF(x_use, bottom + 4))
            # start marker
            p.setPen(QPen(QColor(TEXT), 1.6))
            p.drawLine(QPointF(x_start, top - 8), QPointF(x_start, bottom + 4))
            p.setPen(Qt.NoPen)
            p.setBrush(QColor(TEXT))
            path = QPainterPath(QPointF(x_start - 5, top - 12))
            path.lineTo(x_start + 5, top - 12)
            path.lineTo(x_start, top - 5)
            path.closeSubpath()
            p.drawPath(path)
            # end handle hint
            p.setPen(QPen(QColor(LIME), 1.2))
            p.setBrush(QColor(LIME))
            p.drawEllipse(QPointF(x_sel_end, top - 7), 3, 3)


# --------------------------------------------------------------------------- hit rows

class HitRow(QFrame):
    clicked = Signal(int)
    toggled = Signal(int, bool)

    def __init__(self, index, number, hit, parent=None):
        super().__init__(parent)
        self.index = index
        self.number = number
        self._active = False
        self._hover = False
        self._pending = False
        self._keep = True
        self.setFixedHeight(66)
        self.setCursor(Qt.PointingHandCursor)
        self.setAttribute(Qt.WA_Hover, True)
        self.setFocusPolicy(Qt.NoFocus)
        self.setStyleSheet("QFrame{background:transparent;border:0;}")
        lay = QHBoxLayout(self)
        lay.setContentsMargins(8, 6, 12, 6)
        lay.setSpacing(10)
        self.check = CheckMark(checked=hit.get("keep", True), size=36, box=21)
        self.check.toggled.connect(lambda checked: self.toggled.emit(self.index, checked))
        self.poster = Poster(fit="cover", radius=6, bg="#1D2528", show_badge=False)
        self.poster.setFixedSize(66, 40)
        self.poster.set_note(stamp_clock(round(hit["time"])), DIM)
        self.poster.setAttribute(Qt.WA_TransparentForMouseEvents, True)
        self.time_label = QLabel("")
        self.time_label.setObjectName("mono")
        self.time_label.setAttribute(Qt.WA_TransparentForMouseEvents, True)
        self.time_label.setMinimumWidth(62)
        self.kind_label = QLabel("")
        self.kind_label.setAlignment(Qt.AlignRight | Qt.AlignVCenter)
        self.kind_label.setAttribute(Qt.WA_TransparentForMouseEvents, True)
        self.kind_label.setSizePolicy(QSizePolicy.Expanding, QSizePolicy.Preferred)
        lay.addWidget(self.check)
        lay.addWidget(self.poster)
        lay.addWidget(self.time_label)
        lay.addWidget(self.kind_label)
        self.update_hit(hit)

    def update_hit(self, hit):
        self._keep = bool(hit.get("keep", True))
        self.check.setChecked(self._keep)
        self._pending = (not hit.get("manual")) and hit.get("source") == "coarse"
        self.time_label.setText(stamp_clock(round(hit["time"])))
        self.time_label.setToolTip(stamp_precise(hit["time"]))
        if not self._keep:
            kind, color = "已排除", DIM
        elif hit.get("manual"):
            kind, color = "手动", BLUE
        elif self._pending:
            kind, color = "◇ 需核对", AMBER
        else:
            kind, color = "自动", MUTED
        self.kind_label.setText(kind)
        self.kind_label.setStyleSheet(f"color:{color};font-size:13px;font-weight:{'700' if self._pending and self._keep else '500'};background:transparent;")
        self.time_label.setStyleSheet(f"color:{TEXT if self._keep else DIM};background:transparent;font-family:Consolas;font-size:15px;font-weight:700;")
        self.poster.set_dim(not self._keep)
        tag = "需核对" if self._pending else ("手动标记" if hit.get("manual") else "自动候选")
        self.setAccessibleName(f"第 {self.number} 球，{stamp_clock(round(hit['time']))}，{tag}，回看")
        self.setToolTip(f"第 {self.number} 球 · 进球时刻 {stamp_precise(hit['time'])} · 点击回看 {'（已排除，仅影响导出）' if not self._keep else ''}")

    def set_active(self, active):
        if active != self._active:
            self._active = active
            self.update()

    def set_thumb(self, pix):
        self.poster.set_pixmap(pix)

    def mouseReleaseEvent(self, event):
        if event.button() == Qt.LeftButton and self.rect().contains(event.position().toPoint()):
            self.clicked.emit(self.index)
            event.accept()
            return
        super().mouseReleaseEvent(event)

    def enterEvent(self, event):
        self._hover = True
        self.update()
        super().enterEvent(event)

    def leaveEvent(self, event):
        self._hover = False
        self.update()
        super().leaveEvent(event)

    def paintEvent(self, event):
        with QPainter(self) as p:
            p.setRenderHint(QPainter.Antialiasing)
            rect = QRectF(0, 1, self.width(), self.height() - 2)
            if self._active:
                p.setPen(Qt.NoPen)
                p.setBrush(QColor(ROW_ACTIVE))
                p.drawRoundedRect(rect, 9, 9)
                p.setBrush(QColor(LIME))
                p.drawRoundedRect(QRectF(0, 10, 3, self.height() - 20), 1.5, 1.5)
            elif self._hover:
                p.setPen(Qt.NoPen)
                p.setBrush(QColor(ROW_HOVER))
                p.drawRoundedRect(rect, 9, 9)
        super().paintEvent(event)


class HitList(QWidget):
    """Scrollable candidate list. Owns keyboard focus so Space/Enter never leak to playback."""
    clicked = Signal(int)
    toggled = Signal(int, bool)
    focusMoved = Signal(int)

    def __init__(self, thumbs, parent=None):
        super().__init__(parent)
        self.thumbs = thumbs
        self.events = []
        self.rows = {}
        self.focus_index = -1
        self._source_path = ""
        self.setFocusPolicy(Qt.StrongFocus)
        lay = QVBoxLayout(self)
        lay.setContentsMargins(0, 0, 0, 0)
        self.scroll = QScrollArea()
        self.scroll.setWidgetResizable(True)
        self.scroll.setFrameShape(QFrame.NoFrame)
        self.scroll.setHorizontalScrollBarPolicy(Qt.ScrollBarAlwaysOff)
        self.scroll.setStyleSheet("QScrollArea{background:transparent;border:0;} QScrollArea > QWidget > QWidget{background:transparent;}")
        self.holder = QWidget()
        self.holder.setStyleSheet("background:transparent;")
        self.vlay = QVBoxLayout(self.holder)
        self.vlay.setContentsMargins(0, 0, 2, 0)
        self.vlay.setSpacing(3)
        self.vlay.addStretch(1)
        self.scroll.setWidget(self.holder)
        lay.addWidget(self.scroll)
        self.empty = label("", "muted", wrap=True)
        self.empty.setAlignment(Qt.AlignCenter)
        self.empty.setContentsMargins(12, 28, 12, 28)
        self.empty.hide()
        lay.addWidget(self.empty)

    def set_empty_text(self, text, show=False):
        self.empty.setText(text)
        self.empty.setVisible(show)
        self.scroll.setVisible(not show)

    def rebuild(self, path, events, visible_indices, focus_index):
        self._source_path = path
        self.events = events
        self.focus_index = focus_index
        for row in self.rows.values():
            row.setParent(None)
            row.deleteLater()
        self.rows = {}
        while self.vlay.count():
            item = self.vlay.takeAt(0)
            if item.widget() is not None:
                item.widget().setParent(None)
                item.widget().deleteLater()
        self.vlay.addStretch(1)
        for index in visible_indices:
            hit = events[index]
            row = HitRow(index, index + 1, hit)
            row.set_thumb(self.thumbs.peek(path, hit["time"], 132, 80))
            row.clicked.connect(self._row_clicked)
            row.toggled.connect(self._row_toggled)
            self.vlay.insertWidget(self.vlay.count() - 1, row)
            self.rows[index] = row

            def on_thumb(pix, row=row):
                if row in self.rows.values():
                    row.set_thumb(pix)

            self.thumbs.request(path, hit["time"], 132, 80, on_thumb)
        self.refresh(events, focus_index)

    def refresh(self, events, focus_index):
        self.events = events
        self.focus_index = focus_index
        for index, row in self.rows.items():
            row.update_hit(events[index])
            row.set_active(index == focus_index)

    def scroll_to(self, index, keep_position=False):
        if keep_position or index not in self.rows:
            return
        row = self.rows[index]
        self.scroll.ensureWidgetVisible(row, 0, 24)

    def _row_clicked(self, index):
        self.setFocus()
        self.clicked.emit(index)

    def _row_toggled(self, index, checked):
        self.setFocus()
        self.toggled.emit(index, checked)

    def _visible_order(self):
        return list(self.rows.keys())

    def keyPressEvent(self, event):
        order = self._visible_order()
        key = event.key()
        if not order:
            super().keyPressEvent(event)
            return
        current = self.focus_index if self.focus_index in order else order[0]
        if key == Qt.Key_Up:
            pos = order.index(current)
            new = order[max(0, pos - 1)]
            self.focus_index = new
            self.scroll_to(new)
            self.focusMoved.emit(new)
            event.accept()
            return
        if key == Qt.Key_Down:
            pos = order.index(current)
            new = order[min(len(order) - 1, pos + 1)]
            self.focus_index = new
            self.scroll_to(new)
            self.focusMoved.emit(new)
            event.accept()
            return
        if key in (Qt.Key_Return, Qt.Key_Enter):
            self.clicked.emit(current)
            event.accept()
            return
        if key == Qt.Key_Space:
            self.toggled.emit(current, not self.events[current].get("keep", True))
            event.accept()
            return
        super().keyPressEvent(event)

    def focusInEvent(self, event):
        self.update()
        super().focusInEvent(event)

    def focusOutEvent(self, event):
        self.update()
        super().focusOutEvent(event)

    def paintEvent(self, event):
        with QPainter(self) as p:
            p.setRenderHint(QPainter.Antialiasing)
            if self.hasFocus():
                p.setPen(QPen(QColor(LIME), 2))
                p.setBrush(Qt.NoBrush)
                p.drawRoundedRect(QRectF(1, 1, self.width() - 2, self.height() - 2), 10, 10)


# --------------------------------------------------------------------------- dialog base

class CardDialog(QDialog):
    """Frameless rounded dark dialog with shadow; drag by its card background; Esc closes."""
    def __init__(self, parent=None, width=None, height=None, padding=22, card_padding=22, radius=16):
        super().__init__(parent)
        self.setWindowFlags(Qt.Dialog | Qt.FramelessWindowHint)
        self.setAttribute(Qt.WA_TranslucentBackground, True)
        self.setModal(True)
        self._drag_offset = None
        outer = QVBoxLayout(self)
        outer.setContentsMargins(padding, padding, padding, padding)
        outer.setSpacing(0)
        self.card = QFrame()
        self.card.setObjectName("dialogCard")
        self.card.setStyleSheet(
            f"QFrame#dialogCard{{background:{PANEL};border:1px solid #354246;border-radius:{radius}px;}}")
        effect = QGraphicsDropShadowEffect(self.card)
        effect.setBlurRadius(46)
        effect.setOffset(0, 10)
        effect.setColor(QColor(0, 0, 0, 180))
        self.card.setGraphicsEffect(effect)
        outer.addWidget(self.card)
        self.body = QVBoxLayout(self.card)
        self.body.setContentsMargins(card_padding, card_padding, card_padding, card_padding)
        self.body.setSpacing(12)
        self.card.installEventFilter(self)
        if width:
            self.setMinimumWidth(width + padding * 2)
        if height:
            self.setMinimumHeight(height + padding * 2)

    def eventFilter(self, obj, event):
        if obj is self.card:
            et = event.type()
            if et == QEvent.MouseButtonPress and event.button() == Qt.LeftButton:
                self._drag_offset = event.globalPosition().toPoint() - self.frameGeometry().topLeft()
                return False
            if et == QEvent.MouseMove and self._drag_offset is not None:
                self.move(event.globalPosition().toPoint() - self._drag_offset)
                return False
            if et == QEvent.MouseButtonRelease:
                self._drag_offset = None
        return super().eventFilter(obj, event)

    def showEvent(self, event):
        super().showEvent(event)
        parent = self.parentWidget()
        if parent is not None:
            win = parent.window()
            geo = win.frameGeometry()
            self.move(geo.center().x() - self.width() // 2, geo.center().y() - self.height() // 2)

    def add_header(self, title, subtitle=None, right=None):
        box = QVBoxLayout()
        box.setSpacing(3)
        box.addWidget(label(title, "h2"))
        if subtitle:
            box.addWidget(label(subtitle, "muted", wrap=True))
        row = QHBoxLayout()
        row.setSpacing(10)
        row.addLayout(box, 1)
        if right is not None:
            row.addWidget(right, 0, Qt.AlignTop)
        self.close_btn = icon_button("close", "关闭", size=34, icon_size=16)
        self.close_btn.clicked.connect(self.reject)
        row.addWidget(self.close_btn, 0, Qt.AlignTop)
        self.body.addLayout(row)
        return row
