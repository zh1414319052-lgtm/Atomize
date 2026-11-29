#!/usr/bin/env python3
"""
Deterministic 4x-supersampled vector Braun Precision Instrument app icon generator
for Atomize (原子化图像压缩器) — Style B (Tactile Horology).

Uses PySide6 QPainter with high-precision anti-aliased vector strokes at 2048x2048
for razor-sharp curves (zero polyline artifacts), then downsamples via Lanczos across
all 5 Android Adaptive Icon densities (mdpi..xxxhdpi), Android 13+ themed monochrome,
legacy rounded-square ic_atom.png, and a 512x512 master icon.
"""
import math
import os
import sys
from PIL import Image
from PySide6.QtCore import QPointF, QRectF, Qt
from PySide6.QtGui import (
    QColor,
    QGuiApplication,
    QImage,
    QPainter,
    QPainterPath,
    QPen,
    QRadialGradient,
)

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
RES_DIR = os.path.join(ROOT, "app", "src", "main", "res")
ART_DIR = os.path.join(ROOT, "art")

DENSITIES_ADAPTIVE = {
    "mdpi": 108,
    "hdpi": 162,
    "xhdpi": 216,
    "xxhdpi": 324,
    "xxxhdpi": 432,
}
DENSITIES_LEGACY = {
    "mdpi": 48,
    "hdpi": 72,
    "xhdpi": 96,
    "xxhdpi": 144,
    "xxxhdpi": 192,
}


def qimage_to_pil(qimg: QImage) -> Image.Image:
    qimg = qimg.convertToFormat(QImage.Format.Format_RGBA8888)
    w, h = qimg.width(), qimg.height()
    ptr = qimg.constBits()
    return Image.frombytes("RGBA", (w, h), bytes(ptr), "raw", "RGBA", qimg.bytesPerLine())


def render_background(size=2048) -> Image.Image:
    qimg = QImage(size, size, QImage.Format.Format_ARGB32_Premultiplied)
    qimg.fill(Qt.GlobalColor.transparent)
    p = QPainter(qimg)
    p.setRenderHint(QPainter.RenderHint.Antialiasing, True)

    grad = QRadialGradient(QPointF(size * 0.44, size * 0.38), size * 0.85)
    grad.setColorAt(0.0, QColor("#F7F6F1"))
    grad.setColorAt(0.62, QColor("#ECEBE4"))
    grad.setColorAt(1.0, QColor("#DFDDD4"))
    p.fillRect(QRectF(0, 0, size, size), grad)
    p.end()
    return qimage_to_pil(qimg)


def ellipse_point(cx, cy, rx, ry, angle_deg, param_deg):
    rad = math.radians(angle_deg)
    t = math.radians(param_deg)
    lx = rx * math.cos(t)
    ly = ry * math.sin(t)
    gx = cx + lx * math.cos(rad) - ly * math.sin(rad)
    gy = cy + lx * math.sin(rad) + ly * math.cos(rad)
    return QPointF(gx, gy)


def render_foreground(size=2048, monochrome=False) -> Image.Image:
    qimg = QImage(size, size, QImage.Format.Format_ARGB32_Premultiplied)
    qimg.fill(Qt.GlobalColor.transparent)
    p = QPainter(qimg)
    p.setRenderHint(QPainter.RenderHint.Antialiasing, True)
    p.setRenderHint(QPainter.RenderHint.SmoothPixmapTransform, True)

    cx = cy = size / 2.0
    dial_r = size * 0.285  # Strictly inside Android 66dp/108dp safe zone

    c_carbon = QColor("#FFFFFF") if monochrome else QColor("#1D1D1A")
    c_carbon_soft = QColor("#FFFFFF") if monochrome else QColor("#57564F")
    c_seam = QColor("#D5D4CC")
    c_ivory = QColor("#FAFAF6")
    c_orange = QColor("#FFFFFF") if monochrome else QColor("#E85D04")
    c_green = QColor("#FFFFFF") if monochrome else QColor("#1F7A4C")
    c_slate = QColor("#FFFFFF") if monochrome else QColor("#3A3A35")

    ring_w = size * 0.0115

    # 1. Precision instrument dial plate & bezel
    if not monochrome:
        # Subtle contact drop shadow beneath bezel
        p.setPen(Qt.PenStyle.NoPen)
        p.setBrush(QColor(22, 22, 20, 24))
        p.drawEllipse(QPointF(cx, cy + size * 0.009), dial_r + ring_w * 0.4, dial_r + ring_w * 0.4)

        # Recessed matte ivory dial face
        dial_grad = QRadialGradient(QPointF(cx - dial_r * 0.25, cy - dial_r * 0.28), dial_r * 1.45)
        dial_grad.setColorAt(0.0, QColor("#FFFFFF"))
        dial_grad.setColorAt(0.75, QColor("#F6F5F0"))
        dial_grad.setColorAt(1.0, QColor("#EBEAE2"))
        p.setBrush(dial_grad)
        p.setPen(QPen(c_carbon, ring_w, Qt.PenStyle.SolidLine, Qt.PenCapStyle.RoundCap))
        p.drawEllipse(QPointF(cx, cy), dial_r, dial_r)

        # Delicate inner machined hairline circle
        inner_r = dial_r * 0.895
        p.setBrush(Qt.BrushStyle.NoBrush)
        p.setPen(QPen(c_seam, size * 0.0042))
        p.drawEllipse(QPointF(cx, cy), inner_r, inner_r)
    else:
        p.setBrush(Qt.BrushStyle.NoBrush)
        p.setPen(QPen(c_carbon, ring_w))
        p.drawEllipse(QPointF(cx, cy), dial_r, dial_r)

    # 4 cardinal precision viewfinder index ticks (12 o'clock tick in Braun signal orange)
    tick_outer = dial_r * 0.90
    tick_inner = dial_r * 0.82
    for deg in (0, 90, 180, 270):
        rad = math.radians(deg)
        p1 = QPointF(cx + tick_outer * math.cos(rad), cy + tick_outer * math.sin(rad))
        p2 = QPointF(cx + tick_inner * math.cos(rad), cy + tick_inner * math.sin(rad))
        col = c_orange if (deg == 270 and not monochrome) else c_carbon_soft
        p.setPen(QPen(col, size * 0.009, Qt.PenStyle.SolidLine, Qt.PenCapStyle.RoundCap))
        p.drawLine(p1, p2)

    # 2. Three razor-sharp equal-stroke vector elliptical atomic orbits
    rx = dial_r * 0.675
    ry = dial_r * 0.27
    orbit_w = size * 0.0145
    orbit_pen = QPen(c_carbon, orbit_w, Qt.PenStyle.SolidLine, Qt.PenCapStyle.RoundCap, Qt.PenJoinStyle.RoundJoin)
    p.setBrush(Qt.BrushStyle.NoBrush)
    p.setPen(orbit_pen)
    for angle in (30.0, 90.0, 150.0):
        p.save()
        p.translate(cx, cy)
        p.rotate(angle)
        p.drawEllipse(QRectF(-rx, -ry, rx * 2.0, ry * 2.0))
        p.restore()

    # 3. Central Braun Signal Orange optical nucleus with clean negative-space halo
    knockout_r = dial_r * 0.19
    core_r = dial_r * 0.132
    p.setPen(Qt.PenStyle.NoPen)
    if monochrome:
        p.setCompositionMode(QPainter.CompositionMode.CompositionMode_Clear)
        p.setBrush(QColor(0, 0, 0, 255))
        p.drawEllipse(QPointF(cx, cy), knockout_r, knockout_r)
        p.setCompositionMode(QPainter.CompositionMode.CompositionMode_SourceOver)
        p.setBrush(c_carbon)
        p.drawEllipse(QPointF(cx, cy), core_r, core_r)
    else:
        p.setBrush(c_ivory)
        p.drawEllipse(QPointF(cx, cy), knockout_r, knockout_r)
        core_grad = QRadialGradient(QPointF(cx - core_r * 0.35, cy - core_r * 0.35), core_r * 1.45)
        core_grad.setColorAt(0.0, QColor("#FF7E29"))
        core_grad.setColorAt(0.55, QColor("#E85D04"))
        core_grad.setColorAt(1.0, QColor("#C64B00"))
        p.setBrush(core_grad)
        p.drawEllipse(QPointF(cx, cy), core_r, core_r)

    # 4. Three balanced symmetric electron beads on the outer lobes (exact 120-deg triad)
    #    - Orbit 90° @ param 180° -> top apex (12 o'clock, -Y)     -> Graphite slate
    #    - Orbit 150° @ param 0°  -> lower-left apex (8 o'clock)   -> Safety Forest Green
    #    - Orbit 30° @ param 0°   -> lower-right apex (4 o'clock)  -> Braun Signal Orange
    bead_r = dial_r * 0.080
    halo_r = bead_r * 1.48
    beads = [
        (90.0, 180.0, c_slate),   # Top apex (cleanly below 12 o'clock orange tick)
        (150.0, 0.0, c_green),    # Lower-left apex
        (30.0, 0.0, c_orange),    # Lower-right apex
    ]
    for orbit_angle, param_deg, col in beads:
        pt = ellipse_point(cx, cy, rx, ry, orbit_angle, param_deg)
        if monochrome:
            p.setCompositionMode(QPainter.CompositionMode.CompositionMode_Clear)
            p.setBrush(QColor(0, 0, 0, 255))
            p.drawEllipse(pt, halo_r, halo_r)
            p.setCompositionMode(QPainter.CompositionMode.CompositionMode_SourceOver)
            p.setBrush(c_carbon)
            p.drawEllipse(pt, bead_r, bead_r)
        else:
            p.setBrush(c_ivory)
            p.drawEllipse(pt, halo_r, halo_r)
            p.setBrush(col)
            p.drawEllipse(pt, bead_r, bead_r)

    p.end()
    return qimage_to_pil(qimg)


def render_legacy_squircle(bg_2048: Image.Image, fg_2048: Image.Image, size=512) -> Image.Image:
    comp = Image.alpha_composite(bg_2048, fg_2048)
    margin = int(comp.width * 0.145)
    cropped = comp.crop((margin, margin, comp.width - margin, comp.height - margin))
    resized = cropped.resize((size, size), Image.Resampling.LANCZOS)

    # Crisp anti-aliased squircle mask using QPainter
    qmask = QImage(size, size, QImage.Format.Format_ARGB32_Premultiplied)
    qmask.fill(Qt.GlobalColor.transparent)
    p = QPainter(qmask)
    p.setRenderHint(QPainter.RenderHint.Antialiasing, True)
    path = QPainterPath()
    r = size * 0.22
    path.addRoundedRect(QRectF(0, 0, size, size), r, r)
    p.fillPath(path, QColor(255, 255, 255, 255))
    p.end()
    mask_l = qimage_to_pil(qmask).split()[3]

    out = Image.new("RGBA", (size, size), (0, 0, 0, 0))
    out.paste(resized, (0, 0), mask_l)
    return out


def main():
    os.environ.setdefault("QT_QPA_PLATFORM", "offscreen")
    _app = QGuiApplication.instance() or QGuiApplication(sys.argv)

    os.makedirs(ART_DIR, exist_ok=True)
    bg_master = render_background(2048)
    fg_master = render_foreground(2048, monochrome=False)
    mono_master = render_foreground(2048, monochrome=True)

    for density, px in DENSITIES_ADAPTIVE.items():
        mdir = os.path.join(RES_DIR, f"mipmap-{density}")
        os.makedirs(mdir, exist_ok=True)
        bg_master.resize((px, px), Image.Resampling.LANCZOS).save(
            os.path.join(mdir, "ic_atom_background.png"), optimize=True
        )
        fg_master.resize((px, px), Image.Resampling.LANCZOS).save(
            os.path.join(mdir, "ic_atom_foreground.png"), optimize=True
        )
        mono_master.resize((px, px), Image.Resampling.LANCZOS).save(
            os.path.join(mdir, "ic_atom_monochrome.png"), optimize=True
        )

    for density, px in DENSITIES_LEGACY.items():
        mdir = os.path.join(RES_DIR, f"mipmap-{density}")
        os.makedirs(mdir, exist_ok=True)
        render_legacy_squircle(bg_master, fg_master, px).save(
            os.path.join(mdir, "ic_atom.png"), optimize=True
        )

    anydpi = os.path.join(RES_DIR, "mipmap-anydpi-v26")
    os.makedirs(anydpi, exist_ok=True)
    adaptive_xml = """<?xml version="1.0" encoding="utf-8"?>
<adaptive-icon xmlns:android="http://schemas.android.com/apk/res/android">
    <background android:drawable="@mipmap/ic_atom_background" />
    <foreground android:drawable="@mipmap/ic_atom_foreground" />
    <monochrome android:drawable="@mipmap/ic_atom_monochrome" />
</adaptive-icon>
"""
    with open(os.path.join(anydpi, "ic_atom.xml"), "w", encoding="utf-8", newline="\n") as f:
        f.write(adaptive_xml)

    master_512 = render_legacy_squircle(bg_master, fg_master, 512)
    master_path = os.path.join(ART_DIR, "icon_braun_512.png")
    master_512.save(master_path, optimize=True)
    print(f"Exported razor-sharp QPainter Braun icon suite. Master: {master_path}")


if __name__ == "__main__":
    main()
