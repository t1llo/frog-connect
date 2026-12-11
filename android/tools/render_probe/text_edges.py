"""The panels' fitted text in a RenderProbeTest run, glyph by glyph, against Gboard's.

usage: python3 text_edges.py RUN_DIR

For the strings r18 and r20 fitted (C42, C26a, C84) it prints each glyph's left ink edge in the render,
Gboard's on the device captures (r17c; the pill's "Search" r19c) and the difference, per theme, and,
where a row names one, the line's right ink edge against Gboard's; it exits non-zero when an edge is
further off than the fit allows. Only x is compared: the renders are full width, so their x is the screen's.
An ink column is one whose mean channel differs by more than 40 from the background pixel named below,
as in the device measurements. Needs numpy and Pillow.
"""
import os
import sys

import numpy as np
from PIL import Image

# name, png, ink band (x0, x1, y0, y1) in the render, background pixel, Gboard light, Gboard dark, allowed
# error, Gboard's right ink edge (or None), and optionally the render's own left edges, which must then match
# exactly (a fit that moves edges further than a pixel on purpose pins what it accepted)
CHECKS = [
    ('section label "SMILEYS AND EMOTIONS" (C42)', 'emoji_panel', (30, 540, 150, 192), (600, 145),
     [37, 65, 99, 113, 136, 159, 184, 221, 252, 281, 324, 348, 382, 411, 438, 450, 483, 510], None, 2, 529),
    # r20 (C26a): r19c, both themes. The bundled face's r and c touch, so that run is compared at r's edge
    # (Gboard's c starts at 588).
    ('pill hint "Search" (C26a)', 'emoji_panel', (480, 700, 40, 90), (460, 65),
     [489, 518, 545, 572, 615], None, 1, 636),
    ('bar "ABC" (C26a)', 'emoji_panel', (20, 125, 905, 960), (150, 990), [31, 64, 91], [30, 64, 91], 1, None),
    ('"Search emoji" title (C26a)', 'emoji_search', (150, 530, 50, 100), (600, 20),  # above j's tail
     [158, 195, 230, 265, 285, 320, 369, 405, 455, 492, 507], None, 2, 515),
    # r21 (C84): the title drawn 1.7 px right for its ink centroid (Frog Sans's letters end short of
    # Gboard's; 202.85 light, 202.96 dark against 202.81 and 202.80), which takes its left edges 1-2 px past
    # Gboard's. Those edges are pinned, both themes.
    ('page title "Theme" (C84)', 'theme_page', (60, 340, 340, 416), (600, 320), [74, 122, 167, 216, 287],
     [73, 122, 167, 216, 287], 2, None, [75, 123, 169, 218, 288]),
]


def ink_runs(path, box, bg):
    x0, x1, y0, y1 = box
    img = np.asarray(Image.open(path).convert('RGB')).astype(int)
    background = img[bg[1], bg[0]].mean()
    ink = (np.abs(img[y0:y1, x0:x1].mean(axis=2) - background) > 40).any(axis=0)
    xs = np.nonzero(ink)[0]
    if not len(xs):
        return []
    return [(int(r[0]) + x0, int(r[-1]) + x0) for r in np.split(xs, np.nonzero(np.diff(xs) > 1)[0] + 1)]


def main(run):
    ok = True
    for name, scene, box, bg, light, dark, allowed, right, *pin in CHECKS:
        pinned = pin[0] if pin else None
        for theme, gboard in (('light', light), ('dark', dark or light)):
            path = os.path.join(run, f'{scene}__{theme}.png')
            if not os.path.exists(path):
                print(f'{name} {theme}: no {os.path.basename(path)}')
                ok = False
                continue
            runs = ink_runs(path, box, bg)
            frog = [a for a, _ in runs]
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
            if pinned is not None:
                ok &= frog == pinned
                print(f'    pinned {" ".join(map(str, pinned))}  ' + ('ok' if frog == pinned else 'MOVED'))
            if right is not None:
                end = runs[-1][1] - right
                ok &= abs(end) <= allowed
                print(f'    right edge {runs[-1][1]} against {right}: {end:+d}  ' +
                      ('ok' if abs(end) <= allowed else f'OFF (allowed {allowed})'))
    return 0 if ok else 1


if __name__ == '__main__':
    if len(sys.argv) != 2:
        sys.exit(__doc__)
    sys.exit(main(sys.argv[1]))
