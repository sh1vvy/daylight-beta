#!/usr/bin/env python3
# Copyright (C) 2026 sh1vvy. Original Daylight implementation.
"""Draws Replay's mark: drops chasing each other round a ring, swelling as they pass its heavy side,
merging and pulling apart. Seamless: in one loop every drop moves on exactly one place.

  python3 tools/replay_ring.py app/src/main/res/raw/replay_ring.webp   (needs numpy and Pillow)
"""
import sys
import numpy as np
from PIL import Image

SIZE, FRAMES, MS, DROPS = 288, 60, 17, 8
TAU = 2 * np.pi
yy, xx = np.mgrid[0:SIZE, 0:SIZE]
x, y = (xx + 0.5) / SIZE * 2 - 1, (yy + 0.5) / SIZE * 2 - 1


def frame(t):
    field = np.full((SIZE, SIZE), 9.0)
    for i in range(DROPS):
        a = TAU * (i + t) / DROPS
        # Uneven gaps, so some drops touch while others are on their own.
        a += 0.16 * np.sin(2 * a - TAU * t) + 0.10 * np.sin(3 * a)
        heavy = 0.5 + 0.5 * np.cos(a - 2.5)
        size = 0.150 + 0.115 * heavy + 0.022 * np.sin(3 * a + TAU * t)
        orbit = 0.685 - 0.05 * heavy
        cx, cy = orbit * np.cos(a), orbit * np.sin(a)
        # Each drop is drawn out a little along its way when small and quick.
        along = (x - cx) * -np.sin(a) + (y - cy) * np.cos(a)
        across = (x - cx) * np.cos(a) + (y - cy) * np.sin(a)
        stretch = 1.22 - 0.2 * heavy
        d = np.hypot(along / stretch, across * stretch ** 0.5) - size
        k = 0.10  # how far apart two drops start to reach for each other
        h = np.clip(0.5 + 0.5 * (field - d) / k, 0, 1)
        field = field * (1 - h) + d * h - k * h * (1 - h)
    alpha = np.clip(0.5 - field * SIZE / 2, 0, 1)
    out = np.full((SIZE, SIZE, 4), 255, np.uint8)
    out[..., 3] = np.round(alpha * 255)
    return Image.fromarray(out, "RGBA")


frames = [frame(n / FRAMES) for n in range(FRAMES)]
frames[0].save(sys.argv[1], save_all=True, append_images=frames[1:], duration=MS, loop=0, lossless=True, quality=90, method=6)
