"""Writes every form of the Newzuku mark from one set of numbers.

    python tools/make_brand.py

The mark is a droplet - shizuku is Japanese for one - with an N cut out of it. The SVGs in
docs/brand and the vector drawables in the manager are all produced here, so they cannot drift.
"""
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
BRAND = ROOT / "docs" / "brand"
RES = ROOT / "manager" / "src" / "main" / "res"
K = 0.5522847

BG = ("#1B2C6B", "#070B1F")
DROP = (("0", "#C6FFF3"), ("0.45", "#35E3D0"), ("1", "#2A66FF"))
INK = "#0A1130"


def mark(cx, cy, r):
    """The droplet and the N inside it, with the belly centred on (cx, cy)."""
    ty = cy - r * 1.86
    t = r * 0.11
    f = lambda v: f"{v:.2f}".rstrip("0").rstrip(".")
    p = lambda *v: " ".join(f(x) for x in v)
    drop = (
        f"M{p(cx - t, ty + t * .9)}"
        f"C{p(cx - t * .45, ty, cx + t * .45, ty, cx + t, ty + t * .9)}"
        f"C{p(cx + r * .54, ty + (cy - ty) * .40, cx + r, cy - r * .64, cx + r, cy)}"
        f"C{p(cx + r, cy + r * K, cx + r * K, cy + r, cx, cy + r)}"
        f"C{p(cx - r * K, cy + r, cx - r, cy + r * K, cx - r, cy)}"
        f"C{p(cx - r, cy - r * .64, cx - r * .54, ty + (cy - ty) * .40, cx - t, ty + t * .9)}Z")
    w, h, ny = r * .80, r * .86, cy - r * .02
    l, right, top, bottom = cx - w / 2, cx + w / 2, ny - h / 2, ny + h / 2
    n = f"M{p(l, bottom)}L{p(l, top)}L{p(right, bottom)}L{p(right, top)}"
    return drop, n, r * .27, (ty, cy + r)


def centred(size, height):
    """A mark of [height], optically centred: a drop's weight is in its belly, so it sits high."""
    r = height / 2.86
    top = (size - height) / 2 - height * .035
    return mark(size / 2, top + r * 1.86, r)


def svg(body, size=512, defs=""):
    return (f'<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 {size} {size}" role="img" '
            f'aria-label="Newzuku">\n{defs}{body}</svg>\n')


def write(path, text):
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(text, encoding="utf-8", newline="\n")
    print(path.relative_to(ROOT))


def svgs():
    stops = "".join(f'      <stop offset="{o}" stop-color="{c}"/>\n' for o, c in DROP)
    grad = ('    <linearGradient id="nz-drop" x1=".25" y1="0" x2=".75" y2="1">\n'
            f'{stops}    </linearGradient>\n')
    bg = ('    <linearGradient id="nz-bg" x1="0" y1="0" x2="1" y2="1">\n'
          f'      <stop offset="0" stop-color="{BG[0]}"/>\n      <stop offset="1" stop-color="{BG[1]}"/>\n'
          '    </linearGradient>\n')
    stroke = 'fill="none" stroke-linecap="round" stroke-linejoin="round"'

    d, n, w, _ = centred(512, 352)
    write(BRAND / "newzuku.svg", svg(
        '  <rect width="512" height="512" rx="116" fill="url(#nz-bg)"/>\n'
        f'  <path d="{d}" fill="url(#nz-drop)"/>\n'
        f'  <path d="{n}" {stroke} stroke="{INK}" stroke-width="{w:.1f}"/>\n',
        defs=f"  <defs>\n{bg}{grad}  </defs>\n"))

    d, n, w, _ = centred(512, 480)
    cut = ('    <mask id="nz-n">\n      <rect width="512" height="512" fill="#fff"/>\n'
           f'      <path d="{n}" {stroke} stroke="#000" stroke-width="{w:.1f}"/>\n    </mask>\n')
    write(BRAND / "newzuku-mark.svg", svg(
        f'  <path d="{d}" fill="url(#nz-drop)" mask="url(#nz-n)"/>\n', defs=f"  <defs>\n{grad}{cut}  </defs>\n"))
    write(BRAND / "newzuku-mono.svg", svg(
        f'  <path d="{d}" fill="currentColor" mask="url(#nz-n)"/>\n', defs=f"  <defs>\n{cut}  </defs>\n"))


def outline_n(size, height):
    """The N as a filled outline, so that a one-colour icon can cut it out of the drop."""
    import math
    r = height / 2.86
    cx = size / 2
    cy = (size - height) / 2 - height * .035 + r * 1.86
    w, h, ny, s = r * .80, r * .86, cy - r * .02, r * .27 / 2
    l, right, top, bottom = cx - w / 2, cx + w / 2, ny - h / 2, ny + h / 2
    # Walk the stroke's edge: two legs with round caps, a diagonal that leaves each corner
    # tangentially. The offsets of the diagonal's edges meet the legs at x = l + s and right - s.
    ang = math.atan2(bottom - top, right - l)
    nx, ny_ = math.sin(ang) * s, -math.cos(ang) * s   # unit normal * s, pointing up and right
    # Upper edge of the diagonal meets the right leg's inner side; lower edge the left leg's.
    slope = (bottom - top) / (right - l)
    upper = lambda x: (top + ny_) + (x - (l + nx)) * slope
    lower = lambda x: (top - ny_) + (x - (l - nx)) * slope
    f = lambda *v: ",".join(f"{x:.3f}" for x in v)
    a = f"A{s:.3f},{s:.3f} 0 0,1 "
    return (f"M{f(l - s, bottom)}L{f(l - s, top)}{a}{f(l + nx, top + ny_)}"
            f"L{f(right - s, upper(right - s))}L{f(right - s, top)}{a}{f(right + s, top)}"
            f"L{f(right + s, bottom)}{a}{f(right - nx, bottom - ny_)}"
            f"L{f(l + s, lower(l + s))}L{f(l + s, bottom)}{a}{f(l - s, bottom)}Z")


HEAD = ('<?xml version="1.0" encoding="utf-8"?>\n<!-- Written by tools/make_brand.py. -->\n'
        '<vector xmlns:android="http://schemas.android.com/apk/res/android"\n{aapt}'
        '    android:width="{dp}dp"\n    android:height="{dp}dp"\n'
        '    android:viewportWidth="{vp}"\n    android:viewportHeight="{vp}">\n')
AAPT = '    xmlns:aapt="http://schemas.android.com/aapt"\n'


def gradient(attrs, stops):
    items = "".join(f'                <item android:offset="{o}" android:color="{c}"/>\n' for o, c in stops)
    return ('        <aapt:attr name="android:fillColor">\n            <gradient ' + attrs + ">\n" + items +
            "            </gradient>\n        </aapt:attr>\n")


def coloured(dp, vp, height, background=None):
    """The coloured mark as a vector drawable, on [background] (a path) when there is one."""
    d, n, w, (top, bottom) = centred(vp, height)
    out = HEAD.format(aapt=AAPT, dp=dp, vp=vp)
    if background:
        out += (f'    <path android:pathData="{background}">\n' + gradient(
            f'android:type="linear" android:startX="0" android:startY="0" android:endX="{vp}" android:endY="{vp}"',
            (("0", BG[0]), ("1", BG[1]))) + "    </path>\n")
    q = vp * .1
    out += (f'    <path android:pathData="{d}">\n' + gradient(
        f'android:type="linear" android:startX="{vp / 2 - q:.1f}" android:startY="{top:.1f}" '
        f'android:endX="{vp / 2 + q:.1f}" android:endY="{bottom:.1f}"', DROP) + "    </path>\n")
    out += (f'    <path android:pathData="{n}"\n        android:strokeColor="{INK}" android:strokeWidth="{w:.2f}"\n'
            '        android:strokeLineCap="round" android:strokeLineJoin="round"/>\n</vector>\n')
    return out


def single_colour(dp, vp, height):
    d, *_ = centred(vp, height)
    return (HEAD.format(aapt="", dp=dp, vp=vp) +
            f'    <path android:fillColor="#fff" android:fillType="evenOdd"\n'
            f'        android:pathData="{d}{outline_n(vp, height)}"/>\n</vector>\n')


def drawables():
    square = "M0,0h108v108h-108Z"
    # 108 dp canvas, of which a launcher may keep only the middle 66 dp circle.
    write(RES / "drawable/ic_launcher_foreground.xml", coloured(108, 108, 58))
    write(RES / "drawable/ic_launcher_monochrome.xml", single_colour(108, 108, 58))
    write(RES / "drawable/ic_launcher_background.xml",
          HEAD.format(aapt=AAPT, dp=108, vp=108) + f'    <path android:pathData="{square}">\n' + gradient(
              'android:type="linear" android:startX="18" android:startY="18" android:endX="90" android:endY="90"',
              (("0", BG[0]), ("1", BG[1]))) + "    </path>\n</vector>\n")
    write(RES / "drawable/ic_system_icon.xml", single_colour(24, 24, 21))
    # Before Android 8 there are no adaptive icons: the finished shape is drawn whole.
    rounded = "M12,2H36A10,10 0 0,1 46,12V36A10,10 0 0,1 36,46H12A10,10 0 0,1 2,36V12A10,10 0 0,1 12,2Z"
    write(RES / "drawable/ic_launcher.xml", coloured(48, 48, 31, rounded))
    circle = "M24,1A23,23 0 1,1 24,47A23,23 0 1,1 24,1Z"
    write(RES / "drawable/ic_launcher_round.xml", coloured(48, 48, 31, circle))
    # The television banner, 16:9 with the mark in the middle.
    d, n, w, (top, bottom) = mark(160, 90 + 21, 45)
    write(RES / "drawable/banner.xml",
          HEAD.format(aapt=AAPT, dp=0, vp=0).replace('width="0dp"', 'width="320dp"').replace('height="0dp"', 'height="180dp"')
          .replace('viewportWidth="0"', 'viewportWidth="320"').replace('viewportHeight="0"', 'viewportHeight="180"') +
          '    <path android:pathData="M0,0h320v180h-320Z">\n' + gradient(
              'android:type="linear" android:startX="0" android:startY="0" android:endX="320" android:endY="180"',
              (("0", BG[0]), ("1", BG[1]))) + "    </path>\n" +
          f'    <path android:pathData="{d}">\n' + gradient(
              f'android:type="linear" android:startX="145" android:startY="{top:.1f}" android:endX="175" android:endY="{bottom:.1f}"',
              DROP) + "    </path>\n" +
          f'    <path android:pathData="{n}" android:strokeColor="{INK}" android:strokeWidth="{w:.2f}"\n'
          '        android:strokeLineCap="round" android:strokeLineJoin="round"/>\n</vector>\n')
    adaptive = ('<?xml version="1.0" encoding="utf-8"?>\n'
                '<adaptive-icon xmlns:android="http://schemas.android.com/apk/res/android">\n'
                '    <background android:drawable="@drawable/ic_launcher_background" />\n'
                '    <foreground android:drawable="@drawable/ic_launcher_foreground" />\n'
                '    <monochrome android:drawable="@drawable/ic_launcher_monochrome" />\n</adaptive-icon>\n')
    write(RES / "drawable-v26/ic_launcher.xml", adaptive)
    write(RES / "drawable-v26/ic_launcher_round.xml", adaptive)


if __name__ == "__main__":
    svgs()
    drawables()
