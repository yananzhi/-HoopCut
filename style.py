"""HoopCut UI 1.0 design tokens, global stylesheet and brand mark (Windows desktop)."""
from PySide6.QtCore import QPointF, QRectF, Qt
from PySide6.QtGui import QColor, QPainter, QPainterPath, QPen, QPixmap

# Palette from the design document (page 13).
BG = "#101315"
PANEL = "#1B2023"
PANEL_2 = "#20282A"
FIELD = "#242D30"
LINE = "#2A3336"
LINE_SOFT = "#222A2D"
TEXT = "#F5F6F7"
MUTED = "#AAB5BC"
DIM = "#7D8A90"
LIME = "#CDF969"
LIME_HOVER = "#DDFF8A"
LIME_PRESSED = "#B4DF54"
LIME_INK = "#16200B"
LIME_SOFT = "#26311F"
LIME_EDGE = "#6F8B3D"
AMBER = "#FFBF70"
AMBER_SOFT = "#3A2B18"
BLUE = "#A9D7FF"
BLUE_SOFT = "#1D2D3C"
RED = "#FF8F7A"
ROW_ACTIVE = "#222C24"
ROW_HOVER = "#1E2628"

FONT = "Microsoft YaHei UI"
MONO = "Consolas"

QSS = f"""
* {{ outline: none; }}
QWidget {{ color:{TEXT}; font-family:"{FONT}"; font-size:14px; }}
QMainWindow, QDialog, QMessageBox {{ background:{BG}; }}
QWidget#root, QScrollArea, QScrollArea > QWidget > QWidget {{ background:transparent; }}
QFrame#panel {{ background:{PANEL}; border:1px solid {LINE_SOFT}; border-radius:14px; }}
QFrame#card {{ background:{PANEL_2}; border:1px solid {LINE}; border-radius:12px; }}
QFrame#cardSoft {{ background:#1C2426; border:1px solid {LINE_SOFT}; border-radius:12px; }}
QFrame#headerBar {{ background:{BG}; border-bottom:1px solid {LINE_SOFT}; }}
QFrame#headerDivider {{ background:{LINE}; }}
QFrame#hLine {{ background:{LINE_SOFT}; }}
QFrame#chipBar {{ background:#1E2628; border:1px solid {LINE}; border-radius:9px; }}
QLabel {{ background:transparent; }}
QLabel#h1 {{ font-size:22px; font-weight:700; color:{TEXT}; }}
QLabel#title {{ font-size:22px; font-weight:700; color:{TEXT}; }}
QLabel#h2 {{ font-size:20px; font-weight:700; color:{TEXT}; }}
QLabel#section {{ font-size:16px; font-weight:700; color:{TEXT}; }}
QLabel#body {{ font-size:16px; color:{TEXT}; }}
QLabel#muted {{ color:{MUTED}; font-size:14px; }}
QLabel#caption {{ color:{MUTED}; font-size:14px; font-weight:600; }}
QLabel#small {{ color:{MUTED}; font-size:13px; }}
QLabel#tiny {{ color:{DIM}; font-size:12px; }}
QLabel#lime {{ color:{LIME}; font-weight:600; }}
QLabel#amber {{ color:{AMBER}; font-weight:600; }}
QLabel#blue {{ color:{BLUE}; }}
QLabel#dim {{ color:{DIM}; font-size:13px; }}
QLabel#mono {{ font-family:"{MONO}"; font-size:16px; color:{TEXT}; }}
QLabel#monoSmall {{ font-family:"{MONO}"; font-size:13px; color:{MUTED}; }}
QLabel#bigPercent {{ font-family:"{MONO}"; font-size:54px; font-weight:700; color:{TEXT}; }}
QLabel#brandName {{ font-size:21px; font-weight:700; color:{TEXT}; }}
QLabel#brandTag {{ font-family:Arial; font-size:11px; font-weight:700; color:{MUTED}; letter-spacing:2px; }}
QLabel#draftBadge {{ background:{LIME_SOFT}; color:{LIME}; border:1px solid {LIME_EDGE}; border-radius:8px; padding:5px 10px; font-size:12px; font-weight:700; }}
QLabel#amberBadge {{ background:{AMBER_SOFT}; color:{AMBER}; border:1px solid #6E522C; border-radius:8px; padding:4px 9px; font-size:12px; font-weight:700; }}
QLabel#blueBadge {{ background:{BLUE_SOFT}; color:{BLUE}; border:1px solid #37536E; border-radius:8px; padding:4px 9px; font-size:12px; font-weight:700; }}
QLabel#neutralBadge {{ background:#20282A; color:{MUTED}; border:1px solid {LINE}; border-radius:8px; padding:4px 9px; font-size:12px; font-weight:700; }}
QLabel#notice {{ background:#182022; border:1px solid {LINE}; border-radius:10px; padding:12px 14px; color:{MUTED}; }}
QLabel#noticeGreen {{ background:{LIME_SOFT}; border:1px solid {LIME_EDGE}; border-radius:10px; padding:12px 14px; color:#E4F5C8; }}
QLabel#noticeAmber {{ background:#2A2118; border:1px solid #6B4E2A; border-radius:10px; padding:12px 14px; color:{AMBER}; }}

QPushButton {{ padding:0 14px; background:{FIELD}; border:1px solid #344045; border-radius:9px; font-weight:600; min-height:36px; color:{TEXT}; }}
QPushButton:hover {{ background:#2C3639; border-color:#45545A; }}
QPushButton:pressed {{ background:#354246; }}
QPushButton:focus {{ border:2px solid {LIME}; }}
QPushButton#primary {{ color:{LIME_INK}; background:{LIME}; border:1px solid {LIME}; min-height:44px; font-size:16px; font-weight:700; border-radius:10px; padding:0 20px; }}
QPushButton#primary:hover {{ background:{LIME_HOVER}; border-color:{LIME_HOVER}; }}
QPushButton#primary:pressed {{ background:{LIME_PRESSED}; }}
QPushButton#primary:focus {{ border:2px solid #F5F6F7; }}
QPushButton#primary:disabled {{ background:#252C2F; color:{DIM}; border-color:#2A3336; }}
QPushButton#ghost {{ background:transparent; color:{TEXT}; border:1px solid #46545A; min-height:40px; border-radius:10px; }}
QPushButton#ghost:hover {{ background:#1C2426; border-color:#5B6B72; }}
QPushButton#ghost:disabled {{ color:{DIM}; border-color:#293236; }}
QPushButton#plain {{ background:transparent; border:1px solid transparent; color:{MUTED}; padding:0 8px; min-height:32px; font-weight:500; }}
QPushButton#plain:hover {{ color:{LIME}; background:#1B2325; }}
QPushButton#plain:focus {{ border:2px solid {LIME}; }}
QPushButton#plain:disabled {{ color:{DIM}; }}
QPushButton#icon {{ background:transparent; border:1px solid transparent; border-radius:8px; padding:0; min-height:0; }}
QPushButton#icon:hover {{ background:#1F292C; border-color:{LINE}; }}
QPushButton#icon:focus {{ border:2px solid {LIME}; }}
QPushButton#icon:checked {{ background:{LIME_SOFT}; border-color:{LIME_EDGE}; }}
QPushButton#iconText {{ background:transparent; border:1px solid transparent; border-radius:8px; padding:0 10px; min-height:34px; color:{TEXT}; }}
QPushButton#iconText:hover {{ background:#1F292C; border-color:{LINE}; }}
QPushButton#seg {{ background:transparent; border:1px solid transparent; border-radius:8px; min-height:38px; color:{MUTED}; font-weight:600; padding:0 12px; }}
QPushButton#seg:hover {{ color:{TEXT}; background:#222B2E; }}
QPushButton#seg:checked {{ background:#2B3523; color:{LIME}; border-color:#5D7434; }}
QPushButton#seg:focus {{ border:2px solid {LIME}; }}
QPushButton#seg:disabled {{ color:{DIM}; }}
QPushButton#chip {{ background:#1E2628; border:1px solid #334044; border-radius:15px; min-height:30px; padding:0 12px; color:{MUTED}; font-size:12px; font-weight:600; }}
QPushButton#chip:hover {{ color:{TEXT}; border-color:#4A5B61; }}
QPushButton#chip:checked {{ background:#2A3523; color:{LIME}; border-color:#5D7434; }}
QPushButton#chip:disabled {{ color:{DIM}; border-color:#2A3336; }}
QPushButton#small {{ min-height:34px; padding:0 12px; font-size:13px; }}
QPushButton#modeBtn {{ background:transparent; border:0; border-radius:9px; min-height:58px; max-height:58px; padding:0; }}
QPushButton#rowBtn {{ background:transparent; border:1px solid transparent; border-radius:9px; text-align:left; padding:0 6px; min-height:34px; color:{TEXT}; font-weight:500; }}
QPushButton#rowBtn:hover {{ background:#20292B; }}
QPushButton#rowBtn:focus {{ border:2px solid {LIME}; }}
QPushButton#link {{ background:transparent; border:0; padding:0; min-height:24px; color:{LIME}; font-weight:600; }}
QPushButton#link:hover {{ color:#E6FFA6; }}
QPushButton#link:focus {{ border:1px solid {LIME}; border-radius:4px; }}
QPushButton#stepper {{ background:{FIELD}; border:1px solid #344045; border-radius:8px; min-height:32px; min-width:32px; padding:0; font-size:16px; font-weight:700; }}
QPushButton#stepper:hover {{ background:#2C3639; }}
QPushButton#stepper:focus {{ border:2px solid {LIME}; }}

QProgressBar {{ background:#263033; border:0; border-radius:3px; min-height:6px; max-height:6px; }}
QProgressBar::chunk {{ background:{LIME}; border-radius:3px; }}
QSlider::groove:horizontal {{ background:#333D40; height:5px; border-radius:2px; }}
QSlider::sub-page:horizontal {{ background:{LIME}; border-radius:2px; }}
QSlider::handle:horizontal {{ background:{LIME}; border:1px solid #15181C; width:14px; height:14px; margin:-6px 0; border-radius:8px; }}
QSlider::sub-page:horizontal:disabled {{ background:#4A565A; }}
QSlider::handle:horizontal:disabled {{ background:#556266; }}
QScrollArea {{ border:0; }}
QScrollBar:vertical {{ width:8px; background:transparent; margin:2px 0; }}
QScrollBar::handle:vertical {{ background:#3C484C; border-radius:4px; min-height:28px; }}
QScrollBar::handle:vertical:hover {{ background:#4F5E63; }}
QScrollBar::add-line:vertical, QScrollBar::sub-line:vertical {{ height:0; }}
QScrollBar::add-page:vertical, QScrollBar::sub-page:vertical {{ background:transparent; }}
QScrollBar:horizontal {{ height:8px; background:transparent; }}
QScrollBar::handle:horizontal {{ background:#3C484C; border-radius:4px; min-width:28px; }}
QScrollBar::add-line:horizontal, QScrollBar::sub-line:horizontal {{ width:0; }}
QToolTip {{ background:#263033; color:{TEXT}; border:1px solid #3D494E; padding:5px 7px; }}
QMenu {{ background:#1D2528; color:{TEXT}; border:1px solid #354145; padding:6px; }}
QMenu::item {{ padding:7px 18px; border-radius:6px; }}
QMenu::item:selected {{ background:#2A3524; color:{LIME}; }}
QMessageBox QLabel {{ color:{TEXT}; font-size:14px; min-width:320px; }}
"""


def ball_pixmap(size=64):
    pix = QPixmap(size, size)
    pix.fill(Qt.transparent)
    with QPainter(pix) as p:
        p.setRenderHint(QPainter.Antialiasing)
        paint_ball(p, size / 2.0, size / 2.0, size * 0.47)
    return pix


def paint_ball(p, x, y, r, color=LIME, seams=BG):
    p.save()
    p.translate(x, y)
    p.scale(r / 50.0, r / 50.0)
    p.rotate(-28)
    p.setPen(Qt.NoPen)
    p.setBrush(QColor(color))
    p.drawEllipse(QPointF(), 50, 50)
    p.setPen(QPen(QColor(seams), max(2.6, 5.2)))
    p.setBrush(Qt.NoBrush)
    p.drawLine(QPointF(0, -50), QPointF(0, 50))
    p.drawLine(QPointF(-50, 0), QPointF(50, 0))
    for s in (-1, 1):
        path = QPainterPath(QPointF(32 * s, -39))
        path.cubicTo(QPointF(11 * s, -17), QPointF(11 * s, 17), QPointF(32 * s, 39))
        p.drawPath(path)
    p.restore()


def logo():
    return ball_pixmap(256)


def stamp_clock(seconds):
    """mm:ss, or hh:mm:ss once the value reaches one hour."""
    seconds = max(0, int(seconds))
    h, rem = divmod(seconds, 3600)
    m, s = divmod(rem, 60)
    return f"{h:02d}:{m:02d}:{s:02d}" if h else f"{m:02d}:{s:02d}"


def stamp_precise(seconds):
    """hh:mm:ss.s (or mm:ss.s under an hour) for local detail readouts."""
    seconds = max(0.0, float(seconds))
    tenths = int(round(seconds * 10))
    whole, t = divmod(tenths, 10)
    h, rem = divmod(whole, 3600)
    m, s = divmod(rem, 60)
    if h:
        return f"{h:02d}:{m:02d}:{s:02d}.{t}"
    return f"{m:02d}:{s:02d}.{t}"


def stamp_ms(ms):
    return stamp_clock(int(ms) / 1000.0)


def clock(seconds):
    """Short clock for chips/timeline labels: mm:ss (hh:mm:ss above one hour)."""
    return stamp_clock(seconds)
