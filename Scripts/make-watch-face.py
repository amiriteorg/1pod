#!/usr/bin/env python3
"""Makes the Apple Watch player's face from a photograph, as the iPhone's housing is made.

The source is "Yellow iPod Shuffle (Front).jpg" by DiscoA340 on Wikimedia Commons, released
under CC0: https://commons.wikimedia.org/wiki/File:Yellow_iPod_Shuffle_(Front).jpg
(3343 x 3126). Download the original, then:

    python3 Scripts/make-watch-face.py <photo.jpg>

It needs Pillow and NumPy. It straightens the face from the four corners measured on that
photo, cuts it out with its rounded corners, takes the yellow out of the aluminium and the warm
cast out of the plastic ring, and evens out the lamp's light, so the watch's shader can dye it
for each finish and lights it, as the iPhone's `classicFinish` shader does. SwiftUI has no
shaders on watchOS, so that shader's sums are done here, once for each finish, and the watch shows
the finished pictures: `iOS/1PodWatch/Assets.xcassets/ShuffleFace-<finish>.imageset`. It prints
where the ring is, as shares of the face's width, for `ShuffleGeometry`.
"""

import json
import os
import sys

import numpy as np
from PIL import Image, ImageDraw, ImageFilter

# Where to start looking on the source photograph, read off it by eye: the ring's middle, and
# the bands the face's left and top edges fall in. Everything else is measured from these.
RING_GUESS = (1647.0, 1540.0)
LEFT_BAND, TOP_BAND = (300, 700), (250, 650)
OUT_WIDTH = 1200
# The corner radius, as a share of the width, read off the same crops.
CORNER = 0.012
# The two steel parts on the top edge, the same round part each: their width and how far they
# stand up, as shares of the face's width, measured on the straight-on drawing of the shuffle
# family the owner gave as the reference (both 0.092 wide, standing 0.008; drawn at 0.0095 so a
# watch still shows them). `ShuffleGeometry.partWidth` and `partsShare` repeat these.
PART_WIDTH = 0.092
PART_HEIGHT = 0.0095

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
CATALOG = os.path.join(ROOT, "iOS", "1PodWatch", "Assets.xcassets")

# What the silver face is multiplied by for each anodized color: the iPhone's `Theme.anodize`,
# by `ShellFinish` name. Silver is left alone. Over 1 lightens, as for pink, which came out dusty
# when it only darkened. The black player's ring is its pale ring's negative.
DYES = {
    "violet": (0.78, 0.66, 1.0),
    "smoke": (0.33, 0.33, 0.35),
    "glacier": (0.62, 0.95, 0.86),
    "cobalt": (0.36, 0.58, 1.0),
    "ember": (1.0, 0.58, 0.34),
    "rose": (1.24, 0.66, 0.86),
    "bone": (1.0, 1.0, 1.0),
}


def perspective_coefficients(source, target):
    """PIL wants the map from the output's corners back to the source's."""
    rows = []
    for (x, y), (u, v) in zip(target, source):
        rows.append([x, y, 1, 0, 0, 0, -u * x, -u * y])
        rows.append([0, 0, 0, x, y, 1, -v * x, -v * y])
    a = np.array(rows, dtype=np.float64)
    b = np.array([c for point in source for c in point], dtype=np.float64)
    return np.linalg.solve(a, b).tolist()


def blur(values, mask, factor):
    """A wide blur of the masked values only: shrink, then grow again, weighted by the mask."""
    h, w = values.shape
    small = (max(1, w // factor), max(1, h // factor))

    def resample(a):
        image = Image.fromarray(a.astype(np.float32), mode="F")
        down = image.resize(small, Image.BOX)
        return np.asarray(down.resize((w, h), Image.BICUBIC), dtype=np.float32)

    weight = resample(mask)
    return resample(values * mask) / np.maximum(weight, 1e-4)


def circle(points):
    """Kasa's fit, x^2 + y^2 = 2ax + 2by + c, and each point's distance from the circle."""
    a = np.column_stack([2 * points[:, 0], 2 * points[:, 1], np.ones(len(points))])
    b = (points ** 2).sum(1)
    (gx, gy, c), *_ = np.linalg.lstsq(a, b, rcond=None)
    radius = np.sqrt(c + gx ** 2 + gy ** 2)
    return gx, gy, radius, np.hypot(points[:, 0] - gx, points[:, 1] - gy) - radius


def ring_edges(lum, guess, outer_band, inner_band):
    """The ring's outer and inner edges: along rays from the guessed middle, the steepest fall in
    brightness going out across the outer edge and the steepest rise across the inner one, each
    fitted with a circle after dropping what a symbol or a glint put off it."""
    found = []
    for (low, high), falling in ((outer_band, True), (inner_band, False)):
        points = []
        for angle in np.linspace(0, 2 * np.pi, 720, endpoint=False):
            r = np.arange(low, high)
            x = (guess[0] + np.cos(angle) * r).round().astype(int)
            y = (guess[1] + np.sin(angle) * r).round().astype(int)
            if x.min() < 0 or y.min() < 0 or x.max() >= lum.shape[1] or y.max() >= lum.shape[0]:
                continue
            slope = np.gradient(np.convolve(lum[y, x], np.ones(5) / 5, mode="same"))[3:-3]
            step = (np.argmin(slope) if falling else np.argmax(slope)) + 3
            points.append((x[step], y[step]))
        points = np.array(points, dtype=np.float64)
        for _ in range(4):
            *_, misses = circle(points)
            points = points[np.abs(misses) < max(2.5 * np.median(np.abs(misses)), 3)]
        found.append(circle(points)[:3])
    return found


def robust_line(points, vertical):
    """A straight edge through the points, refitted without the ones far off it. Vertical edges
    are x = a*y + b, the others y = a*x + b."""
    p = np.array(points, dtype=np.float64)
    along, across = (p[:, 1], p[:, 0]) if vertical else (p[:, 0], p[:, 1])
    keep = np.ones(len(p), dtype=bool)
    for _ in range(3):
        a, b = np.polyfit(along[keep], across[keep], 1)
        miss = np.abs(across - (a * along + b))
        keep = miss < max(2.5 * np.median(miss), 2)
    return (a, b) if vertical else (a, b)


def meet(vertical, horizontal):
    """Where x = a*y + b meets y = c*x + d."""
    a, b = vertical
    c, d = horizontal
    y = (c * b + d) / (1 - c * a)
    return (a * y + b, y)


def runs(on):
    """The stretches of True in a row of booleans, as (first, last) pairs."""
    found, start = [], None
    for i, value in enumerate(list(on) + [False]):
        if value and start is None:
            start = i
        elif not value and start is not None:
            found.append((start, i - 1))
            start = None
    return found


def symbols(ring_marks, center_ink, angle, cx, cy, width, height):
    """Masks of the four ring symbols and the play-and-pause print, drawn as exact shapes, and of
    the places the photographed ring symbols were, a little larger, to be cleaned.

    Sizes come from the photographed print; places are squared to the ring's middle: the plus and
    the minus on its vertical line, back and next on its horizontal one, each pair at the same
    distance out, and the center print centered."""
    def box(mask):
        ys, xs = np.nonzero(mask)
        if len(xs) < 20:
            sys.exit("could not find a symbol on the photograph")
        return (np.percentile(xs, 0.5), np.percentile(ys, 0.5), np.percentile(xs, 99.5) + 1, np.percentile(ys, 99.5) + 1)

    sector = lambda centre: np.abs((angle - centre + np.pi) % (2 * np.pi) - np.pi) < np.radians(20)
    top, bottom = box(ring_marks & sector(-np.pi / 2)), box(ring_marks & sector(np.pi / 2))
    left, right = box(ring_marks & sector(np.pi)), box(ring_marks & sector(0.0))

    where = np.zeros((height, width), dtype=np.float32)
    margin = 0.022 * width
    for x0, y0, x1, y1 in (top, bottom, left, right):
        where[int(max(0, y0 - margin)):int(min(height, y1 + margin)), int(max(0, x0 - margin)):int(min(width, x1 + margin))] = 1

    scale = 4
    ring_big = Image.new("L", (width * scale, height * scale), 0)
    center_big = Image.new("L", (width * scale, height * scale), 0)
    ring_pen, center_pen = ImageDraw.Draw(ring_big), ImageDraw.Draw(center_big)

    def rect(pen, x0, y0, x1, y1):
        pen.rectangle([x0 * scale, y0 * scale, x1 * scale - 1, y1 * scale - 1], fill=255)

    def triangle(pen, tip_x, base_x, mid_y, half):
        pen.polygon([(tip_x * scale, mid_y * scale), (base_x * scale, (mid_y - half) * scale), (base_x * scale, (mid_y + half) * scale)], fill=255)

    # Plus and minus: the same stroke, the plus as wide as it is tall, both on the vertical line
    # through the ring's middle, the same distance above and below it.
    plus = min(top[2] - top[0], top[3] - top[1])
    stroke = plus * 0.2
    reach = ((cy - (top[1] + top[3]) / 2) + ((bottom[1] + bottom[3]) / 2 - cy)) / 2
    minus = bottom[2] - bottom[0]
    py = cy - reach
    rect(ring_pen, cx - plus / 2, py - stroke / 2, cx + plus / 2, py + stroke / 2)
    rect(ring_pen, cx - stroke / 2, py - plus / 2, cx + stroke / 2, py + plus / 2)
    my = cy + reach
    rect(ring_pen, cx - minus / 2, my - stroke / 2, cx + minus / 2, my + stroke / 2)

    # Back and next: a bar and two arrowheads, the same size, on the horizontal line through the
    # ring's middle, the same distance either side of it.
    wide = ((left[2] - left[0]) + (right[2] - right[0])) / 2
    tall = ((left[3] - left[1]) + (right[3] - right[1])) / 2
    out = ((cx - (left[0] + left[2]) / 2) + ((right[0] + right[2]) / 2 - cx)) / 2
    bar = wide * 0.13
    head = (wide - bar) / 2
    for side in (-1, 1):
        middle = cx + side * out
        near, far = middle - side * wide / 2, middle + side * wide / 2
        # Back has its bar at its outer end, its heads pointing out; next is its mirror.
        bar_edge = far if side == -1 else far
        x0, x1 = sorted((bar_edge, bar_edge - side * bar))
        rect(ring_pen, x0, cy - tall / 2, x1, cy + tall / 2)
        tip = bar_edge - side * bar
        triangle(ring_pen, tip, tip - side * head, cy, tall / 2)
        triangle(ring_pen, tip - side * head, tip - side * 2 * head, cy, tall / 2)

    # Play and pause: a triangle and two bars, centered on the button.
    ys, xs = np.nonzero(center_ink)
    columns = runs(np.bincount(xs - xs.min(), minlength=xs.max() - xs.min() + 1) > 0)
    if len(columns) != 3:
        sys.exit(f"expected a triangle and two bars in the center print, found {len(columns)} parts")
    (t0, t1), (b0, b1), (c0, c1) = [(a + xs.min(), b + xs.min() + 1) for a, b in columns]
    tri_h = np.percentile(ys[(xs >= t0) & (xs < t1)], 99.5) - np.percentile(ys[(xs >= t0) & (xs < t1)], 0.5)
    bar_h = np.percentile(ys[xs >= b0], 99.5) - np.percentile(ys[xs >= b0], 0.5)
    bar_w = ((b1 - b0) + (c1 - c0)) / 2
    gap_tb, gap_bb = b0 - t1, c0 - b1
    total = (t1 - t0) + gap_tb + bar_w + gap_bb + bar_w
    x = cx - total / 2
    triangle(center_pen, x + (t1 - t0), x, cy, tri_h / 2)
    x += (t1 - t0) + gap_tb
    rect(center_pen, x, cy - bar_h / 2, x + bar_w, cy + bar_h / 2)
    x += bar_w + gap_bb
    rect(center_pen, x, cy - bar_h / 2, x + bar_w, cy + bar_h / 2)

    down = lambda image: np.asarray(image.resize((width, height), Image.BOX), dtype=np.float32) / 255
    return down(ring_big), down(center_big), where


def fill(values, mask):
    """The masked values spread into the gaps between them: an average of what is near, finest
    first, and wider only where nothing is near enough."""
    h, w = values.shape
    out = np.zeros_like(values)
    done = np.zeros_like(values, dtype=bool)

    def resample(a, small):
        image = Image.fromarray(a.astype(np.float32), mode="F")
        return np.asarray(image.resize(small, Image.BOX).resize((w, h), Image.BICUBIC), dtype=np.float32)

    for factor in (60, 30, 15, 8, 4):
        small = (max(1, w // factor), max(1, h // factor))
        weight = resample(mask, small)
        mean = resample(values * mask, small) / np.maximum(weight, 1e-4)
        take = (~done) & (weight > 0.3)
        out[take] = mean[take]
        done |= take
    out[~done] = float((values * mask).sum() / max(mask.sum(), 1))
    return out


def bilinear(image, x, y):
    """The image at fractional pixel places."""
    h, w = image.shape
    x = np.clip(x, 0, w - 1.001)
    y = np.clip(y, 0, h - 1.001)
    x0, y0 = np.floor(x).astype(int), np.floor(y).astype(int)
    fx, fy = x - x0, y - y0
    top = image[y0, x0] * (1 - fx) + image[y0, x0 + 1] * fx
    low = image[y0 + 1, x0] * (1 - fx) + image[y0 + 1, x0 + 1] * fx
    return top * (1 - fy) + low * fy


def around_ring(values, good, cx, cy, inner, outer):
    """The ring's light carried around it into the places where it is not good: at each distance
    from the middle, blended from the good plastic before and after the gap at that distance, so
    the ring's rounded light runs on unbroken."""
    steps = 2048
    radii = np.arange(np.floor(inner), np.ceil(outer) + 1, 0.5)
    turns = np.linspace(-np.pi, np.pi, steps, endpoint=False)
    rr, tt = np.meshgrid(radii, turns, indexing="ij")
    xs, ys = cx + rr * np.cos(tt), cy + rr * np.sin(tt)
    polar = bilinear(values, xs, ys)
    keep = bilinear(good, xs, ys) > 0.98
    for row in range(len(radii)):
        ok = keep[row]
        if ok.all() or not ok.any():
            continue
        where = np.nonzero(ok)[0]
        # Around the circle: the good samples once more on either side, so a gap can wrap.
        around = np.concatenate([where - steps, where, where + steps])
        polar[row] = np.interp(np.arange(steps), around, np.tile(polar[row][where], 3))
    h, w = values.shape
    gx, gy = np.meshgrid(np.arange(w) + 0.5, np.arange(h) + 0.5)
    r = np.hypot(gx - cx, gy - cy)
    t = np.arctan2(gy - cy, gx - cx)
    ri = (np.clip(r, radii[0], radii[-1]) - radii[0]) / 0.5
    ti = (t + np.pi) / (2 * np.pi) * steps
    wrapped = np.concatenate([polar, polar[:, :1]], axis=1)
    return bilinear(wrapped.T, ri, ti).astype(np.float32) if False else bilinear(wrapped, ti, ri).astype(np.float32)


def main():
    if len(sys.argv) != 2:
        sys.exit(__doc__)
    photo = Image.open(sys.argv[1]).convert("RGB")
    if photo.size != (3343, 3126):
        sys.exit(f"expected the 3343 x 3126 original, got {photo.size}")

    source = np.asarray(photo, dtype=np.float32) / 255.0
    source_lum = source @ np.array([0.299, 0.587, 0.114], dtype=np.float32)
    top = source.max(-1)
    source_sat = (top - source.min(-1)) / np.maximum(top, 1e-4)

    # The ring, measured where the photograph is sharpest. Its two edges share a middle to within
    # a few pixels, and the real one sits in the middle of the face.
    (ox, oy, outer), (ix, iy, inner) = ring_edges(source_lum, RING_GUESS, (820, 1040), (470, 680))
    cx, cy = (ox + ix) / 2, (oy + iy) / 2

    # The face's left and top edges are clean steps from the yellow metal to the grey wall. Its
    # right and bottom edges are lost in its shadow, so they are the left and top edges turned
    # through the ring's middle. The width over the height comes out at 1.091; Apple gives
    # 31.6 mm by 29.0 mm, 1.090.
    smooth = lambda v: np.convolve(v, np.ones(9) / 9, mode="same")
    left = robust_line([(np.argmax(np.gradient(smooth(source_sat[y, :]))[LEFT_BAND[0]:LEFT_BAND[1]]) + LEFT_BAND[0], y) for y in range(700, 2350, 25)], vertical=True)
    top_edge = robust_line([(x, np.argmax(np.gradient(smooth(source_sat[:, x]))[TOP_BAND[0]:TOP_BAND[1]]) + TOP_BAND[0]) for x in range(750, 2550, 25)], vertical=False)
    right = (left[0], 2 * cx - 2 * cy * left[0] - left[1])
    bottom = (top_edge[0], 2 * cy - 2 * cx * top_edge[0] - top_edge[1])
    corners = [meet(left, top_edge), meet(right, top_edge), meet(right, bottom), meet(left, bottom)]
    across = (np.hypot(*np.subtract(corners[1], corners[0])) + np.hypot(*np.subtract(corners[2], corners[3]))) / 2
    down = (np.hypot(*np.subtract(corners[3], corners[0])) + np.hypot(*np.subtract(corners[2], corners[1]))) / 2

    width = OUT_WIDTH
    height = round(width * down / across)
    target = [(0, 0), (width, 0), (width, height), (0, height)]
    face = photo.transform((width, height), Image.PERSPECTIVE, perspective_coefficients(corners, target), Image.BICUBIC)
    rgb = np.asarray(face, dtype=np.float32) / 255.0
    lum = rgb @ np.array([0.299, 0.587, 0.114], dtype=np.float32)

    # The ring again on the straightened face, where the layout needs it.
    scale = width / across
    (ox, oy, outer), (ix, iy, inner) = ring_edges(lum, (width / 2, height / 2), (0.36 * width, 0.43 * width), (0.21 * width, 0.27 * width))
    cx, cy = (ox + ix) / 2, (oy + iy) / 2
    distance = np.hypot(np.arange(width)[None, :] - cx, np.arange(height)[:, None] - cy)

    # Aluminium, ring and the dark groove around it, from the measured circles.
    ring = np.clip((outer - distance) + 0.5, 0, 1) * np.clip((distance - inner) + 0.5, 0, 1)
    metal = 1.0 - ring

    # The aluminium: most of the lamp's fall-off taken out, some kept, since the real light on the
    # real metal is what makes a photograph look like one; the light below adds its own. The ring
    # keeps all of its photographed shading, the rounding of the plastic and the shadow in each
    # groove, and is only made white rather than warm. The two meet softly at the ring's edges.
    pixel = width / 720
    soft_ring = np.clip((outer - distance) / (3 * pixel) + 0.5, 0, 1) * np.clip((distance - inner) / (3 * pixel) + 0.5, 0, 1)
    shade = blur(lum, metal, 48)
    mean = float((shade * metal).sum() / metal.sum())
    aluminium = lum / np.maximum(shade, 1e-3) * 0.74 * np.maximum(shade / mean, 1e-3) ** 0.45
    plastic_top = np.percentile(lum[ring > 0.5], 97)
    plastic = lum / plastic_top * 0.96
    flat = np.clip(aluminium * (1 - soft_ring) + plastic * soft_ring, 0, 1)

    # A new player, not a used one. The photographed one has dust, scratches and worn spots. The
    # aluminium keeps its light, the bevels at its sides and the shading of its edges, but its
    # surface is made again as fresh bead-blasting: an even, fine grain as strong as the
    # photograph's. The plastic is cleaned of dust by a median, which keeps the symbols' edges.
    # The grooves around the ring are left exactly as photographed, so they stay sharp.
    def as8(a):
        return Image.fromarray((np.clip(a, 0, 1) * 255).round().astype(np.uint8))

    def back(image):
        return np.asarray(image, dtype=np.float32) / 255

    worn = back(as8(flat).filter(ImageFilter.GaussianBlur(1.5 * pixel)))
    grain_before = float(np.std((flat - worn)[metal > 0.5]))
    metal_mean = float(flat[metal > 0.5].mean())
    plastic_mean = float(flat[ring > 0.5].mean())
    metal_only = np.where(soft_ring < 0.5, flat, metal_mean)
    plastic_only = np.where(soft_ring > 0.5, flat, plastic_mean)
    size = int(round(4 * pixel)) | 1
    metal_light = back(as8(metal_only).filter(ImageFilter.MedianFilter(size)).filter(ImageFilter.GaussianBlur(2.5 * pixel)))
    fresh = np.random.default_rng(5).normal(0, 1, flat.shape).astype(np.float32)
    fresh = back(as8(0.5 + fresh * 0.12).filter(ImageFilter.GaussianBlur(0.45 * pixel))) - 0.5
    fresh = fresh / max(float(fresh.std()), 1e-4) * grain_before * 0.8
    clean_metal = metal_light + fresh
    # The play and pause print on the center button: found as what is clearly darker than the
    # metal around it, in the middle of the button, measured, and cleaned off with the wear. It
    # is printed again later as exact shapes.
    center_disc = np.clip((inner * 0.62 - distance) / (3 * pixel) + 0.5, 0, 1)
    # The metal under the print: the brightest metal within a stroke's reach, worked at a quarter
    # of the size so the reach is wide enough for the triangle, then blurred and brought back.
    quarter = as8(flat).resize((width // 4, height // 4), Image.BOX).filter(ImageFilter.MaxFilter(9)).filter(ImageFilter.GaussianBlur(2))
    under = back(quarter.resize((width, height), Image.BICUBIC))
    ink = np.clip((under - flat - 0.09) / 0.08, 0, 1) * center_disc
    # Dust is darker too, but smaller than a stroke: an opening takes it out. The outline is
    # then smoothed and cut again, so the print's edges are clean, as printed ink is.
    speck = int(round(5 * pixel)) | 1
    ink = back(as8(ink).filter(ImageFilter.MinFilter(speck)).filter(ImageFilter.MaxFilter(speck)).filter(ImageFilter.GaussianBlur(1.2 * pixel)))
    ink = np.clip((ink - 0.5) / 0.22 + 0.5, 0, 1)
    center_ink = ink > 0.5
    covered = back(as8(ink).filter(ImageFilter.MaxFilter(int(round(18 * pixel)) | 1)).filter(ImageFilter.GaussianBlur(2.5 * pixel)))
    # Under the print, the button's own light: a smooth surface fitted to the clean metal of the
    # button around it, which cannot drift lighter or darker at the print's edge.
    on_button = distance < inner - 8 * pixel
    sample = on_button & (covered < 0.02)
    yy, xx = np.nonzero(sample)
    pick = np.random.default_rng(3).choice(len(xx), size=min(20000, len(xx)), replace=False)
    u_, v_ = (xx[pick] - cx) / inner, (yy[pick] - cy) / inner
    terms = lambda u, v: np.stack([np.ones_like(u), u, v, u * u, u * v, v * v], -1)
    coef, *_ = np.linalg.lstsq(terms(u_, v_), metal_light[yy[pick], xx[pick]], rcond=None)
    gx, gy = np.meshgrid((np.arange(width) - cx) / inner, (np.arange(height) - cy) / inner)
    button_light = (terms(gx, gy) @ coef).astype(np.float32)
    clean_metal = clean_metal * (1 - covered) + (button_light + fresh) * covered
    clean_plastic = back(as8(plastic_only).filter(ImageFilter.MedianFilter(size)).filter(ImageFilter.GaussianBlur(0.7 * pixel)))
    groove = np.clip(1 - np.minimum(np.abs(distance - outer), np.abs(distance - inner)) / (5 * pixel), 0, 1)
    clean = clean_metal * (1 - soft_ring) + clean_plastic * soft_ring
    flat = np.clip(clean * (1 - groove) + flat * groove, 0, 1)

    # The cut-out: the face's rectangle with its rounded corners, softened by a pixel.
    radius = CORNER * width
    px = np.abs(np.arange(width)[None, :] + 0.5 - width / 2) - (width / 2 - radius)
    py = np.abs(np.arange(height)[:, None] + 0.5 - height / 2) - (height / 2 - radius)
    outside = np.hypot(np.maximum(px, 0), np.maximum(py, 0)) + np.minimum(np.maximum(px, py), 0) - radius
    alpha = np.clip(0.5 - outside, 0, 1)

    # The iPhone's `classicFinish`, done once per finish. The light comes from the upper left and
    # stays put; the fleck is the bead-blasted metal catching it; the ring stays pale plastic.
    u = (np.arange(width)[None, :] + 0.5) / width
    v = (np.arange(height)[:, None] + 0.5) / height
    pool = np.exp(-(((u - 0.30) ** 2) + ((v - 0.20) * height / width) ** 2) * 2.2)
    rng = np.random.default_rng(7)
    cells = rng.random((height // 3 + 1, width // 3 + 1))
    fleck = np.clip((cells - 0.975) / 0.025, 0, 1)
    fleck = np.kron(fleck, np.ones((3, 3)))[:height, :width] * rng.random((height, width)) ** 0.5
    # The white ring a touch whiter than photographed, its grey symbols still clear on it.
    pale = (1 - (1 - flat) * 0.8) * (0.98 + 0.04 * pool)
    # The black player's ring: black plastic that keeps the pale ring's light and shade, so it is
    # still lit from above, with its printed symbols turned white. The symbols are what is darker
    # than the plastic around them, looked for only along the middle of the ring, where they are
    # printed, so the grooves at its edges are not taken for them.
    # The plastic's own brightness under each symbol: the brightest plastic within a few
    # strokes' reach, which a symbol's grey cannot pull down.
    reach = int(round(13 * pixel)) | 1
    lifted = Image.fromarray((flat * 255).astype(np.uint8)).filter(ImageFilter.MaxFilter(reach)).filter(ImageFilter.GaussianBlur(2 * pixel))
    around = np.asarray(lifted, dtype=np.float32) / 255
    middle = (inner + outer) / 2
    band = np.clip(1 - np.abs(distance - middle) / ((outer - inner) * 0.3), 0, 1) ** 0.5
    # And only where the four symbols are printed, at the top, bottom, left and right of the
    # ring: elsewhere the plastic beside a bright reflection is darker than the reflection
    # spread around it, and would be taken for print.
    angle = np.arctan2(np.arange(height)[:, None] + 0.5 - cy, np.arange(width)[None, :] + 0.5 - cx)
    off_axis = np.abs((angle + np.pi / 4) % (np.pi / 2) - np.pi / 4)
    on_symbol = np.clip((np.radians(16) - off_axis) / np.radians(3) + 0.5, 0, 1)
    printed = np.clip((around - flat - 0.05) / 0.08, 0, 1) * band * on_symbol
    # Dust on the ring is darker than the plastic too, but far smaller than a stroke: an opening
    # takes out anything narrower than a stroke and leaves the symbols whole.
    size = int(round(5 * pixel)) | 1
    opened = Image.fromarray((printed * 255).astype(np.uint8)).filter(ImageFilter.MinFilter(size)).filter(ImageFilter.MaxFilter(size))
    printed = np.asarray(opened, dtype=np.float32) / 255
    # The photographed symbols are measured, then cleaned off the plastic: under each, the
    # plastic's own brightness from around it.
    ring_marks = printed > 0.5
    ring_glyphs, center_glyphs, where = symbols(ring_marks, center_ink, angle, cx, cy, width, height)
    # Faint print can escape the search, so the whole place of each symbol is cleaned.
    covered = back(as8(np.clip(printed * 1.6, 0, 1)).filter(ImageFilter.MaxFilter(int(round(7 * pixel)) | 1)).filter(ImageFilter.GaussianBlur(1.5 * pixel)))
    covered = np.maximum(covered, back(as8(where).filter(ImageFilter.GaussianBlur(2 * pixel)))) * soft_ring
    # What goes under them is the plastic's own light there, averaged from the clean plastic
    # around, so the cleaned places cannot be told from the rest.
    bare = ((soft_ring > 0.5) & (covered < 0.02)).astype(np.float32)
    plastic_clean = flat * (1 - covered) + around_ring(flat, bare, cx, cy, inner, outer) * covered
    pale = (1 - (1 - plastic_clean) * 0.8) * (0.98 + 0.04 * pool)
    # The black ring is the white ring's own plastic, only black: the same texture and the same
    # light and shade, darkened evenly, with nothing added.
    negative = (1 - (1 - plastic_clean) * 0.8) * 0.17

    # The symbols, printed again as exact shapes: a photograph's print is never as clean as the
    # real thing's. Each is drawn at four times the size and brought down, so its edges are
    # smooth and straight, at the size and place measured on the photograph, squared to the
    # ring's middle so the four sit exactly opposite each other and the center print is centered.
    print_zone = as8(np.maximum(ring_glyphs, center_glyphs)).filter(ImageFilter.MaxFilter(int(round(4 * pixel)) | 1)).filter(ImageFilter.GaussianBlur(pixel))
    pale = pale * (1 - ring_glyphs) + 0.46 * ring_glyphs
    negative = negative * (1 - ring_glyphs) + 0.95 * ring_glyphs
    for name, dye in DYES.items():
        dye = np.array(dye, dtype=np.float32)
        aluminum = flat[..., None] * dye * (0.94 + 0.16 * pool)[..., None] + (fleck * (0.05 + 0.09 * pool))[..., None] * (0.4 + dye * 0.6)
        # The silver one has a black ring too, as the real silver one and the owner's reference do.
        plastic = (negative if name in ("smoke", "bone") else pale)[..., None].repeat(3, -1)
        color = aluminum * (1 - soft_ring[..., None]) + plastic * soft_ring[..., None]
        # The center print is the same dark ink on every one.
        color = color * (1 - center_glyphs[..., None]) + 0.17 * center_glyphs[..., None]
        # On the watch the face always sits on black, so it is kept on black, without transparency.
        color = np.clip(color, 0, 1) * alpha[..., None]
        folder = os.path.join(CATALOG, f"ShuffleFace-{name}.imageset")
        os.makedirs(folder, exist_ok=True)
        # The source is soft where the lens was: a light unsharp mask brings the print and the
        # grooves back without sharpening the camera's noise.
        picture = Image.fromarray((color * 255).round().astype(np.uint8), mode="RGB")
        sharpened = picture.filter(ImageFilter.UnsharpMask(radius=1.6 * pixel, percent=70, threshold=3))
        # The printed symbols are drawn sharp already; sharpening them again would ring.
        picture = Image.composite(picture, sharpened, print_zone)
        picture.save(os.path.join(folder, "face.jpg"), quality=94, subsampling=0)
        with open(os.path.join(folder, "Contents.json"), "w") as f:
            json.dump({"images": [{"filename": "face.jpg", "idiom": "universal"}], "info": {"author": "xcode", "version": 1}}, f)

    # The steel part, made as part of the same picture: as many pixels to the face's width, the
    # photograph's lens softness and camera noise and the same sharpening, so the watch shows one
    # object and not a drawing set on a photograph. It is a mirror-polished cylinder standing up
    # from the top, seen side-on, shaded as the reference drawing shades it: dark at each end
    # where it turns away, a near-white band toward each end, a dark band down its middle where it
    # mirrors the dark straight ahead, brightest at its foot and darker over its rounded top edge.
    eight = Image.fromarray((flat * 255).round().astype(np.uint8))
    smoothed = np.asarray(eight.filter(ImageFilter.GaussianBlur(1.5 * pixel)), dtype=np.float32) / 255
    grain = float(np.std((np.asarray(eight, dtype=np.float32) / 255 - smoothed)[metal > 0.5]))
    part_w, part_h = round(PART_WIDTH * width), max(4, round(PART_HEIGHT * width))
    across = (np.arange(part_w) + 0.5) / part_w
    # The reference's light across the part, measured off it, a little sharper for the mirror.
    stops = [(0.0, 0.14), (0.07, 0.42), (0.19, 0.98), (0.30, 0.86), (0.46, 0.38), (0.55, 0.40), (0.71, 0.84), (0.81, 0.98), (0.93, 0.44), (1.0, 0.14)]
    profile = np.interp(across, [p for p, _ in stops], [v for _, v in stops])
    rows = (np.arange(part_h) + 0.5)[:, None] / part_h
    steel = profile[None, :] * (0.62 + 0.38 * np.clip(rows / 0.7, 0, 1) ** 0.8)
    # Its top corners are rounded: the reference's top row is a pixel shorter at each end.
    corner_r = part_h * 0.9
    cx_left = np.abs(np.arange(part_w)[None, :] + 0.5 - part_w / 2) - (part_w / 2 - corner_r)
    cy_top = corner_r - (np.arange(part_h)[:, None] + 0.5)
    inside = np.hypot(np.maximum(cx_left, 0), np.maximum(cy_top, 0)) - corner_r
    part_alpha = np.clip(0.5 - inside, 0, 1)
    steel = steel + np.random.default_rng(11).normal(0, grain / 4, steel.shape)
    lens = Image.fromarray((np.clip(steel, 0, 1) * 255).round().astype(np.uint8)).filter(ImageFilter.GaussianBlur(0.6 * pixel))
    lens = lens.filter(ImageFilter.UnsharpMask(radius=1.6 * pixel, percent=70, threshold=3))
    grey = np.asarray(lens)
    a8 = (part_alpha * 255).round().astype(np.uint8)
    part = np.dstack([grey, grey, grey, a8])
    folder = os.path.join(CATALOG, "ShufflePart.imageset")
    os.makedirs(folder, exist_ok=True)
    Image.fromarray(part, mode="RGBA").save(os.path.join(folder, "part.png"), optimize=True)
    with open(os.path.join(folder, "Contents.json"), "w") as f:
        json.dump({"images": [{"filename": "part.png", "idiom": "universal"}], "info": {"author": "xcode", "version": 1}}, f)

    print(json.dumps({
        "aspect": round(width / height, 4),
        "ringCenterX": round(cx / width, 4),
        "ringCenterY": round(cy / width, 4),
        "ringOuter": round(outer / width, 4),
        "ringInner": round(inner / width, 4),
        "corner": CORNER,
        "partWidth": PART_WIDTH,
        "partHeight": PART_HEIGHT,
        "grain": round(grain, 4),
    }, indent=2))


if __name__ == "__main__":
    main()
