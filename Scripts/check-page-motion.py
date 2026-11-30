#!/usr/bin/env python3
"""Finds anything on the LCD that does not move with its page, in a screen recording.

    python3 Scripts/check-page-motion.py recording.mp4 [prefix for pictures of what was found]

For each page change, every frame should be the old page moved out by some distance and the new
page moved in by the same. What is left over is something that did not go along. It expects a
recording of an iPhone with a 1320 by 2868 screen, the player in its centered position, and needs
numpy and opencv-python-headless. It is run by hand and is not part of verify.sh.

A finding is a place to look, not a verdict. A blinking cursor, a striped picture that shimmers as
it moves, and a Simulator that stands still for a moment are also found.
"""
import cv2, sys, numpy as np
path = sys.argv[1]; save = sys.argv[2] if len(sys.argv) > 2 else None
cap = cv2.VideoCapture(path); raw, times = [], []
W, H, FULL = 400, 284, 407   # the page slides by the whole LCD, a little more than is compared
while True:
    ok, f = cap.read()
    if not ok: break
    h, w = f.shape[:2]
    lcd = f[int(h*.2160):int(h*.4440), int(w*.1200):int(w*.8800)]
    g = cv2.resize(cv2.cvtColor(lcd, cv2.COLOR_BGR2GRAY), (W, H), interpolation=cv2.INTER_AREA).astype(np.float32)
    g = cv2.GaussianBlur(g, (0, 0), 1.3)
    raw.append(g - cv2.GaussianBlur(g, (0, 0), 14)); times.append(cap.get(cv2.CAP_PROP_POS_MSEC) / 1000)
n = len(raw)
d = [0.0] + [float(np.mean(np.abs(raw[i] - raw[i-1]))) for i in range(1, n)]
def compose(a, b, s, forward):
    out = np.zeros_like(a); known = np.zeros(a.shape, np.uint8); x = FULL - s
    if forward:
        if s < W: out[:, :W-s] = a[:, s:]; known[:, :W-s] = 1
        if x < W: out[:, x:] = b[:, :W-x]; known[:, x:] = 1
    else:
        if s < W: out[:, s:] = a[:, :W-s]; known[:, s:] = 1
        if x < W: out[:, :W-x] = b[:, x:]; known[:, :W-x] = 1
    return out, known
def mismatch(a, b, f, s, forward, step=1):
    x = FULL - s; total = 0.0; count = 0
    parts = []
    if forward:
        if s < W: parts.append((a[::step, s:], f[::step, :W-s]))
        if x < W: parts.append((b[::step, :W-x], f[::step, x:]))
    else:
        if s < W: parts.append((a[::step, :W-s], f[::step, s:]))
        if x < W: parts.append((b[::step, x:], f[::step, :W-x]))
    for p, q in parts: total += float(np.abs(p - q).sum()); count += p.size
    return total / max(1, count)
def fit(a, b, f, after=0, ways=(True, False)):
    """How far the slide has got. It only ever goes on, so it is looked for from where it was."""
    best = min((mismatch(a, b, f, s, way, 4), s, way) for way in ways for s in list(range(after, FULL, 6)) + [FULL - 1])
    _, s0, way = best
    return min((mismatch(a, b, f, s, way, 2), s, way) for s in range(max(after, s0 - 6), min(FULL, s0 + 7)))
def leftover(a, b, f, s, forward):
    c, known = compose(a, b, s, forward)
    k = np.ones((11, 11))
    err = np.maximum(np.maximum(cv2.erode(c, k) - f, f - cv2.dilate(c, k)), 0)
    safe = cv2.erode(known, np.ones((1, 29)))
    safe[:, :14] = 0; safe[:, -14:] = 0; safe[:8] = 0; safe[-8:] = 0
    seam = W - s if forward else s
    safe[:, max(0, seam - 18):seam + 34] = 0
    mask = cv2.morphologyEx(((err * safe) > 11).astype(np.uint8), cv2.MORPH_CLOSE, np.ones((5, 13)))
    count, _, stats, _ = cv2.connectedComponentsWithStats(mask)
    return [tuple(int(v) for v in stats[q][:5]) for q in range(1, count) if stats[q][4] > 60 and stats[q][2] > 8]
i = 1; changes = bad = 0
while i < n:
    if d[i] < 2.0: i += 1; continue
    s0 = i - 1; last = j = i
    while j < n and times[j] - times[last] < 0.2:
        if d[j] > 0.8: last = j
        j += 1
    settle = last
    while settle < n - 1 and times[settle] - times[last] < 0.06: settle += 1
    length = times[last] - times[s0]
    if 0.15 < length < 0.9:
        b = raw[settle]
        # The highlight may move a moment before the slide, so the old page is the last frame in
        # which nothing has slid yet.
        a0 = s0
        for k in range(s0 + 1, last):
            m, s, way = fit(raw[s0], b, raw[k])
            if s > 5: break
            a0 = k
        options = True
        if options:
            a = raw[a0]
            worst = None; slide = 0
            # which way, from the frame in the middle
            ways = [fit(a, b, raw[k])[2] for k in range(a0 + 1, last)][1:6]
            ways = (max(set(ways), key=ways.count),) if ways else (True, False)
            went = 0
            for k in range(a0 + 1, last):
                m, s, way = fit(a, b, raw[k], max(0, went - 3), ways)
                went = max(went, s)
                if not 12 < s < W - 12: continue
                slide += 1
                parts = leftover(a, b, raw[k], s, way); area = sum(p[4] for p in parts)
                if worst is None or area > worst[0]: worst = (area, k, s, way, parts)
            if slide >= 2:
                area, k, s, way, parts = worst; fine = area < 300
                changes += 1; bad += not fine
                print(f"{times[s0]:6.2f}s {'forward' if way else 'back   '} {length:.2f}s  left over {area:5d}  {'ok' if fine else 'NOT TOGETHER ' + str([p[:4] for p in sorted(parts, key=lambda p: -p[4])[:3]])}", flush=True)
                if save and not fine:
                    cv2.imwrite(f"{save}-{times[s0]:.2f}.png", np.hstack([np.clip(v + 128, 0, 255).astype(np.uint8) for v in (raw[k], compose(a, b, s, way)[0])]))
    i = settle + 1
print(f"{changes} page changes, {bad} with something that did not move along")
