#!/usr/bin/env python3
"""Generate the folia-xinxin 4-block F launcher/splash icon set.

The F geometry follows the separated-block construction used by the
whycfawa/folia-android reference icon, recolored to folia-xinxin's rainbow
palette (coral -> amber -> aqua/blue -> violet) on a light sky-blue stage.
Run from the repo root: python3 tools/generate_icon.py
"""
from __future__ import annotations

import math
import os
from PIL import Image, ImageDraw, ImageFilter

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
RES = os.path.join(ROOT, "app", "src", "main", "res")

# F bounding box in 512-viewBox coordinates, centered horizontally (x=130..382).
# Same 250:340 proportion as the reference icon, four independent rounded blocks.
BLOCKS = {
    "stem": (130, 86, 88, 156, ("#FF5A4E", "#FF7F3A")),
    "top": (230, 86, 150, 84, ("#FFD23A", "#FFA51F")),
    "middle": (130, 254, 200, 80, ("#18D2D2", "#2A7DFF")),
    "foot": (130, 346, 88, 80, ("#8066FF", "#BD73FF")),
}
BLOCK_ORDER = ("stem", "top", "middle", "foot")
RADIUS = 11
BG = (185, 224, 255, 255)  # #B9E0FF


def hex_rgb(h: str):
    h = h.lstrip("#")
    return tuple(int(h[i:i + 2], 16) for i in (0, 2, 4))


def gradient_rect(w: int, h: int, c0, c1):
    """Vertical gradient image."""
    a, b = hex_rgb(c0), hex_rgb(c1)
    im = Image.new("RGBA", (w, h))
    px = im.load()
    for y in range(h):
        t = y / max(1, h - 1)
        r = round(a[0] + (b[0] - a[0]) * t)
        g = round(a[1] + (b[1] - a[1]) * t)
        bl = round(a[2] + (b[2] - a[2]) * t)
        for x in range(w):
            px[x, y] = (r, g, bl, 255)
    # soft top gloss
    gloss = Image.new("RGBA", (w, h), (0, 0, 0, 0))
    gd = ImageDraw.Draw(gloss)
    gd.rectangle((0, 0, w, max(2, h // 4)), fill=(255, 255, 255, 28))
    im = Image.alpha_composite(im, gloss.filter(ImageFilter.GaussianBlur(max(1, h // 10))))
    return im


def draw_background(size: int, rounded: bool, circle: bool = False) -> Image.Image:
    """Soft sky-blue launch-stage background with a gentle top-left glow."""
    # Build at half-res for speed, then upscale smoothly.
    small = 256
    base = Image.new("RGBA", (small, small), BG)
    px = base.load()
    for y in range(small):
        for x in range(small):
            u, v = x / (small - 1), y / (small - 1)
            # diagonal sky gradient: #D9F2FF (top-left) -> #9FD2FF (bottom-right)
            t = min(1.0, max(0.0, u * 0.42 + v * 0.58))
            r = round(217 + (159 - 217) * t)
            g = round(242 + (210 - 242) * t)
            b = round(255 + (255 - 255) * t)
            # gentle white bloom top-left
            d = math.hypot((u - 0.26) * 1.0, (v - 0.18) * 1.0)
            glow = max(0.0, 1.0 - d / 0.72) ** 2.0 * 0.16
            r = min(255, round(r + (255 - r) * glow))
            g = min(255, round(g + (255 - g) * glow))
            b = min(255, round(b + (255 - b) * glow))
            px[x, y] = (r, g, b, 255)
    im = base.resize((size, size), Image.LANCZOS)
    if circle:
        mask = Image.new("L", (size, size), 0)
        ImageDraw.Draw(mask).ellipse((0, 0, size - 1, size - 1), fill=255)
        out = Image.new("RGBA", (size, size), (0, 0, 0, 0))
        out.paste(im, (0, 0), mask)
        return out
    if rounded:
        mask = Image.new("L", (size, size), 0)
        # Reference icon: 32/512 margin, rx 112/512.
        margin = round(size * 32 / 512)
        rad = round(size * 112 / 512)
        ImageDraw.Draw(mask).rounded_rectangle((margin, margin, size - margin - 1, size - margin - 1), radius=rad, fill=255)
        out = Image.new("RGBA", (size, size), (0, 0, 0, 0))
        out.paste(im, (0, 0), mask)
        return out
    return im


def paste_f(canvas: Image.Image, f_bbox, scale_hint: float, opaque: bool = True,
            shadow: bool = True, mono: bool = False, color_override=None):
    """Draw the four-block F on canvas. f_bbox=(left, top, width, height) in px."""
    left, top, w, h = f_bbox
    sx, sy = w / 250.0, h / 340.0
    SS = 2
    ww, hh = canvas.size
    big = Image.new("RGBA", (ww * SS, hh * SS), (0, 0, 0, 0))
    shadow_layer = Image.new("RGBA", (ww * SS, hh * SS), (0, 0, 0, 0))
    for name in BLOCK_ORDER:
        bx, by, bw, bh, colors = BLOCKS[name]
        x0 = round((left + (bx - 130) * sx) * SS)
        y0 = round((top + (by - 86) * sy) * SS)
        bw_px = round(bw * sx * SS)
        bh_px = round(bh * sy * SS)
        rad = round(RADIUS * sx * SS)
        mask = Image.new("L", (bw_px, bh_px), 0)
        ImageDraw.Draw(mask).rounded_rectangle((0, 0, bw_px - 1, bh_px - 1), radius=rad, fill=255)
        if shadow:
            sh = Image.new("RGBA", (bw_px, bh_px), (0, 0, 0, 0))
            ImageDraw.Draw(sh).rounded_rectangle((0, 0, bw_px - 1, bh_px - 1), radius=rad, fill=(14, 52, 104, 72))
            shadow_layer.alpha_composite(sh, (x0, y0 + round(26 * SS)))
        if mono:
            fill = Image.new("RGBA", (bw_px, bh_px), (255, 255, 255, 255))
        elif color_override:
            fill = Image.new("RGBA", (bw_px, bh_px), color_override + (255,))
        else:
            fill = gradient_rect(bw_px, bh_px, colors[0], colors[1])
        big.paste(fill, (x0, y0), mask)
    if shadow:
        shadow_layer = shadow_layer.filter(ImageFilter.GaussianBlur(round(18 * SS)))
        big = Image.alpha_composite(shadow_layer, big)
    canvas.alpha_composite(big.resize((ww, hh), Image.LANCZOS))
    return canvas


def make_legacy(size: int, round_icon: bool = False) -> Image.Image:
    SS = 2
    canvas = draw_background(size * SS, rounded=not round_icon, circle=round_icon).resize((size, size), Image.LANCZOS)
    if round_icon:
        # Slightly smaller F inside circular masks.
        fw = size * (0.44 if not round_icon else 0.42)
    else:
        fw = size * 0.448
    fh = fw * 340 / 250
    # The reference SVG F sits slightly right of true center; optical centering reads better.
    fx = (size - fw) / 2 - size * 0.006
    fy = (size - fh) / 2 - size * 0.004
    # Render the F at 2x internally so curves stay crisp.
    fcanvas = Image.new("RGBA", (size * SS, size * SS), (0, 0, 0, 0))
    paste_f(fcanvas, (fx * SS, fy * SS, fw * SS, fh * SS), 1.0)
    fsmall = fcanvas.resize((size, size), Image.LANCZOS)
    return Image.alpha_composite(canvas, fsmall)


def make_foreground(size: int, mono: bool = False) -> Image.Image:
    # Match the reference adaptive foreground proportions: F bbox 36% x 49% of 432.
    SS = 2
    canvas = Image.new("RGBA", (size * SS, size * SS), (0, 0, 0, 0))
    fw = size * SS * 0.365
    fh = fw * 340 / 250
    fx = (size * SS - fw) / 2
    fy = (size * SS - fh) / 2 - size * SS * 0.006
    out = paste_f(canvas, (fx, fy, fw, fh), 1.0, shadow=not mono, mono=mono)
    return out.resize((size, size), Image.LANCZOS)


def main():
    # Master 1024 icon for README / preview.
    master = make_legacy(1024)
    master.save(os.path.join(ROOT, "docs", "icon.png"))
    master.save(os.path.join(os.path.dirname(ROOT), "folia-xinxin-icon-block-f-master.png"))
    master.save(os.path.join(ROOT, "..", "folia-xinxin-icon-block-f-preview.png"))

    for density, base in (("mdpi", 48), ("hdpi", 72), ("xhdpi", 96), ("xxhdpi", 144), ("xxxhdpi", 192)):
        d = os.path.join(RES, f"mipmap-{density}")
        os.makedirs(d, exist_ok=True)
        make_legacy(base).save(os.path.join(d, "ic_launcher.png"))
        make_legacy(base, round_icon=True).save(os.path.join(d, "ic_launcher_round.png"))
        make_foreground(int(base * 2.25)).save(os.path.join(d, "ic_launcher_foreground.png"))

    nodpi = os.path.join(RES, "drawable-nodpi")
    os.makedirs(nodpi, exist_ok=True)
    make_foreground(432).save(os.path.join(nodpi, "ic_launcher_foreground.png"))
    make_foreground(432, mono=True).save(os.path.join(nodpi, "ic_launcher_monochrome.png"))
    draw_background(432, rounded=False).save(os.path.join(nodpi, "ic_launcher_background.png"))
    print("icon set written")


if __name__ == "__main__":
    main()
