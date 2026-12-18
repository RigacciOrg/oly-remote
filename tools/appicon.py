#!/usr/bin/env python3
"""Build Android launcher icons from a square artwork PNG on a white background.

Produces, per density:
  ic_launcher_foreground.png  108dp adaptive foreground, art fits the 66dp safe circle
  ic_launcher_monochrome.png  108dp themed-icon (Android 13+) silhouette
  ic_launcher.png             48dp legacy square icon (API 24-25)
  ic_launcher_round.png       48dp legacy round icon

usage: appicon.py <art.png> <res_dir>
"""
import math, os, sys
from PIL import Image, ImageChops, ImageDraw, ImageOps

src, res = sys.argv[1:3]
art = Image.open(src).convert("RGB")

# "Ink" = anything noticeably different from white. Its alpha lets the art sit on
# any background and gives us the silhouette for the monochrome layer.
diff = ImageChops.difference(art, Image.new("RGB", art.size, "white")).convert("L")
ink = diff.point(lambda v: 255 if v > 24 else 0)
bbox = ink.getbbox()
art = art.crop(bbox)
ink = ink.crop(bbox)
rgba = art.convert("RGBA")
# Soft alpha: keep anti-aliased edges, drop the white paper.
rgba.putalpha(diff.crop(bbox).point(lambda v: min(255, v * 6)))

# Farthest inked pixel from the centre decides how big the art may be in a circle.
w, h = ink.size
cx, cy = w / 2, h / 2
px = ink.load()
rmax = max(math.hypot(x - cx, y - cy) for y in range(0, h, 2) for x in range(0, w, 2) if px[x, y])

DENS = {"mdpi": 1, "hdpi": 1.5, "xhdpi": 2, "xxhdpi": 3, "xxxhdpi": 4}


def place(canvas_px, radius_px, layer):
    """Scale `layer` so its farthest ink is radius_px from centre; centre it."""
    k = radius_px / rmax
    lw, lh = max(1, round(w * k)), max(1, round(h * k))
    scaled = layer.resize((lw, lh), Image.LANCZOS)
    out = Image.new("RGBA", (canvas_px, canvas_px), (0, 0, 0, 0))
    out.alpha_composite(scaled, ((canvas_px - lw) // 2, (canvas_px - lh) // 2))
    return out


for dn, f in DENS.items():
    d = os.path.join(res, f"mipmap-{dn}")
    os.makedirs(d, exist_ok=True)

    fg_px = round(108 * f)
    fg = place(fg_px, 32 * f, rgba)          # inside the 66dp (r=33dp) safe circle
    fg.save(os.path.join(d, "ic_launcher_foreground.png"))

    mono = Image.new("RGBA", rgba.size, (0, 0, 0, 255))
    mono.putalpha(rgba.getchannel("A"))
    place(fg_px, 32 * f, mono).save(os.path.join(d, "ic_launcher_monochrome.png"))

    lg_px = round(48 * f)
    # Legacy square: white rounded tile.
    sq = Image.new("RGBA", (lg_px, lg_px), (0, 0, 0, 0))
    ImageDraw.Draw(sq).rounded_rectangle([0, 0, lg_px - 1, lg_px - 1], radius=round(8 * f), fill="white")
    sq.alpha_composite(place(lg_px, 22 * f, rgba))
    sq.save(os.path.join(d, "ic_launcher.png"))

    # Legacy round: white disc.
    rd = Image.new("RGBA", (lg_px, lg_px), (0, 0, 0, 0))
    ImageDraw.Draw(rd).ellipse([0, 0, lg_px - 1, lg_px - 1], fill="white")
    rd.alpha_composite(place(lg_px, 21 * f, rgba))
    rd.save(os.path.join(d, "ic_launcher_round.png"))

print("rmax", round(rmax), "of", w, "x", h)
