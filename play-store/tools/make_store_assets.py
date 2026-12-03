#!/usr/bin/env python3
"""
Builds the Google Play graphics for MedDocs.

    python3 play-store/tools/make_store_assets.py <raw-screenshots-dir> <font.ttf>

Inputs: raw 1080x2400 emulator screenshots named raw_<name>.png, and a Roboto
(variable) font, e.g. pulled from an emulator: adb pull /system/fonts/Roboto-Regular.ttf
Outputs (in play-store/): icon-512.png, feature-graphic.png, screenshots/phone-*.png
"""
import os
import sys

from PIL import Image, ImageDraw, ImageFilter, ImageFont

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
RAW = sys.argv[1]
FONT = sys.argv[2]

TEAL_TOP = (0, 131, 138)
TEAL_BOTTOM = (0, 79, 83)
TEAL = (0, 105, 110)
FOLD = (178, 228, 230)
WHITE = (255, 255, 255)


def font(size, weight=400):
    f = ImageFont.truetype(FONT, size)
    try:
        f.set_variation_by_axes([weight])
    except Exception:
        pass
    return f


def gradient(w, h, diagonal=True):
    img = Image.new("RGB", (w, h))
    px = img.load()
    for y in range(h):
        for x in range(w):
            t = ((x / w) + (y / h)) / 2 if diagonal else y / h
            px[x, y] = tuple(int(a + (b - a) * t) for a, b in zip(TEAL_TOP, TEAL_BOTTOM))
    return img


def quad(p0, p1, p2, n=12):
    return [
        ((1 - t) ** 2 * p0[0] + 2 * (1 - t) * t * p1[0] + t ** 2 * p2[0],
         (1 - t) ** 2 * p0[1] + 2 * (1 - t) * t * p1[1] + t ** 2 * p2[1])
        for t in (i / n for i in range(n + 1))
    ]


def draw_mark(draw, ox, oy, s):
    """The launcher foreground (108-unit viewport) at offset ox, oy and scale s."""
    def P(pts):
        return [(ox + x * s, oy + y * s) for x, y in pts]

    sheet = [(39, 30), (62, 30), (73, 41), (73, 75)] + quad((73, 75), (73, 79), (69, 79)) \
        + [(39, 79)] + quad((39, 79), (35, 79), (35, 75)) + [(35, 34)] + quad((35, 34), (35, 30), (39, 30))
    draw.polygon(P(sheet), fill=WHITE)
    fold = [(62, 30), (62, 38)] + quad((62, 38), (62, 41), (65, 41)) + [(73, 41)]
    draw.polygon(P(fold), fill=FOLD)
    cross = [(50.5, 47), (57.5, 47), (57.5, 54), (64.5, 54), (64.5, 61), (57.5, 61), (57.5, 68),
             (50.5, 68), (50.5, 61), (43.5, 61), (43.5, 54), (50.5, 54)]
    draw.polygon(P(cross), fill=TEAL)


def icon(size, zoom=1.35):
    """Square, full-bleed icon. zoom > 1 enlarges the mark beyond the adaptive-icon safe zone."""
    big = size * 4
    img = gradient(big, big)
    s = big / 108 * zoom
    off = big / 2 - 54.5 * s
    draw_mark(ImageDraw.Draw(img), off, off, s)
    return img.resize((size, size), Image.LANCZOS)


def rounded(img, radius):
    mask = Image.new("L", img.size, 0)
    ImageDraw.Draw(mask).rounded_rectangle((0, 0, img.width - 1, img.height + radius), radius, fill=255)
    out = img.convert("RGBA")
    out.putalpha(mask)
    return out


def shadowed_paste(canvas, shot, x, y, radius=40):
    shadow = Image.new("RGBA", canvas.size, (0, 0, 0, 0))
    ImageDraw.Draw(shadow).rounded_rectangle((x, y + 12, x + shot.width, y + shot.height + 200), radius, fill=(0, 0, 0, 90))
    shadow = shadow.filter(ImageFilter.GaussianBlur(24))
    canvas.alpha_composite(shadow)
    canvas.alpha_composite(shot, (x, y))


def screenshot(raw_name, title, subtitle, out_name):
    W, H = 1080, 1920
    canvas = gradient(W, H, diagonal=False).convert("RGBA")
    d = ImageDraw.Draw(canvas)
    tf, sf = font(76, 700), font(40, 400)
    d.text((W / 2, 150), title, font=tf, fill=WHITE, anchor="mm")
    d.text((W / 2, 245), subtitle, font=sf, fill=(208, 240, 241), anchor="mm")

    raw = Image.open(os.path.join(RAW, raw_name)).convert("RGB")
    raw = raw.crop((0, 63, raw.width, raw.height))  # drop the status bar
    shot_w = 860
    shot = raw.resize((shot_w, int(raw.height * shot_w / raw.width)), Image.LANCZOS)
    shot = shot.crop((0, 0, shot_w, H - 340))
    shot = rounded(shot, 44)
    shadowed_paste(canvas, shot, (W - shot_w) // 2, 340)
    path = os.path.join(ROOT, "screenshots", out_name)
    canvas.convert("RGB").save(path, optimize=True)
    print("wrote", path)


def feature_graphic():
    W, H = 1024, 500
    canvas = gradient(W, H).convert("RGBA")
    d = ImageDraw.Draw(canvas)
    mark = icon(200).convert("RGBA")
    canvas.alpha_composite(rounded_square(mark, 44), (70, 80))
    d.text((70, 330), "MedDocs", font=font(72, 700), fill=WHITE, anchor="ls")
    d.text((72, 380), "Patient records in your pocket.", font=font(30, 400), fill=(208, 240, 241), anchor="ls")
    d.text((72, 422), "Backed up to your own Drive.", font=font(30, 400), fill=(208, 240, 241), anchor="ls")

    raw = Image.open(os.path.join(RAW, "raw_dashboard.png")).convert("RGB").crop((0, 63, 1080, 1700))
    shot_w = 350
    shot = raw.resize((shot_w, int(raw.height * shot_w / 1080)), Image.LANCZOS)
    shot = shot.crop((0, 0, shot_w, H - 50))
    shot = rounded(shot, 26)
    shadowed_paste(canvas, shot, W - shot_w - 60, 50, 26)
    path = os.path.join(ROOT, "feature-graphic.png")
    canvas.convert("RGB").save(path, optimize=True)
    print("wrote", path)


def rounded_square(img, radius):
    mask = Image.new("L", img.size, 0)
    ImageDraw.Draw(mask).rounded_rectangle((0, 0, img.width - 1, img.height - 1), radius, fill=255)
    img.putalpha(mask)
    return img


if __name__ == "__main__":
    os.makedirs(os.path.join(ROOT, "screenshots"), exist_ok=True)
    icon(512).save(os.path.join(ROOT, "icon-512.png"), optimize=True)
    print("wrote icon-512.png")
    feature_graphic()
    shots = [
        ("raw_dashboard.png", "Your ward at a glance", "Patients, active cases and documents", "phone-1-dashboard.png"),
        ("raw_patients.png", "Find any patient fast", "Search by name, bed, ID, tag or diagnosis", "phone-2-patients.png"),
        ("raw_detail.png", "Every document attached", "Scans, lab reports, photos and voice notes", "phone-3-patient.png"),
        ("raw_onboarding.png", "Your records, your storage", "Backed up to your own Google Drive", "phone-4-your-storage.png"),
        ("raw_storage.png", "No MedDocs servers", "Sync to Drive or export a backup file", "phone-5-backup.png"),
        ("raw_dark_dashboard.png", "Made for night shifts", "A full dark theme", "phone-6-dark.png"),
    ]
    for args in shots:
        screenshot(*args)
