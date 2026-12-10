"""The panels' fitted text in a RenderProbeTest run, glyph by glyph, against Gboard's.

usage: python3 text_edges.py RUN_DIR

For the strings r18 fitted (C42, C26a, C84) it prints each glyph's left ink edge in the render, Gboard's
on the r17c device captures and the difference, per theme, and exits non-zero when one is further off
than the fit allows. Only x is compared: the renders are full width, so their x is the screen's.
An ink column is one whose mean channel differs by more than 40 from the background pixel named below,
as in the device measurements. Needs numpy and Pillow.
"""
import os
import sys

import numpy as np
from PIL import Image

# name, png, ink band (x0, x1, y0, y1) in the render, background pixel, Gboard light, Gboard dark, allowed error
CHECKS = [
    ('section label "SMILEYS AND EMOTIONS" (C42)', 'emoji_panel', (30, 540, 150, 192), (600, 145),
     [37, 65, 99, 113, 136, 159, 184, 221, 252, 281, 324, 348, 382, 411, 438, 450, 483, 510], None, 2),
    ('bar "ABC" (C26a)', 'emoji_panel', (20, 125, 905, 960), (150, 990), [31, 64, 91], [30, 64, 91], 1),
    ('"Search emoji" title (C26a)', 'emoji_search', (150, 530, 50, 100), (600, 20),  # above j's tail
     [158, 195, 230, 265, 285, 320, 369, 405, 455, 492, 507], None, 2),
    ('page title "Theme" (C84)', 'theme_page', (60, 340, 340, 416), (600, 320), [74, 122, 167, 216, 287],
     [73, 122, 167, 216, 287], 1),
]


def left_edges(path, box, bg):
    x0, x1, y0, y1 = box
    img = np.asarray(Image.open(path).convert('RGB')).astype(int)
    background = img[bg[1], bg[0]].mean()
    ink = (np.abs(img[y0:y1, x0:x1].mean(axis=2) - background) > 40).any(axis=0)
    xs = np.nonzero(ink)[0]
    if not len(xs):
        return []
    runs = np.split(xs, np.nonzero(np.diff(xs) > 1)[0] + 1)
    return [int(r[0]) + x0 for r in runs]


def main(run):
    ok = True
    for name, scene, box, bg, light, dark, allowed in CHECKS:
        for theme, gboard in (('light', light), ('dark', dark or light)):
            path = os.path.join(run, f'{scene}__{theme}.png')
            if not os.path.exists(path):
                print(f'{name} {theme}: no {os.path.basename(path)}')
                ok = False
                continue
            frog = left_edges(path, box, bg)
            if len(frog) != len(gboard):
                print(f'{name} {theme}: {len(frog)} ink runs, expected {len(gboard)}: {frog}')
                ok = False
                continue
            errors = [f - g for f, g in zip(frog, gboard)]
            worst = max(abs(e) for e in errors)
            ok &= worst <= allowed
            verdict = 'ok' if worst <= allowed else f'OFF (allowed {allowed})'
            print(f'{name} {theme}: {" ".join(map(str, frog))}')
            print(f'    errors {" ".join(f"{e:+d}" for e in errors)}  max {worst} sum {sum(map(abs, errors))}  {verdict}')
    return 0 if ok else 1


if __name__ == '__main__':
    if len(sys.argv) != 2:
        sys.exit(__doc__)
    sys.exit(main(sys.argv[1]))
