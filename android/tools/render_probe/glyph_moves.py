"""Which glyphs moved between two RenderProbeTest runs, and by how much.

usage: python3 glyph_moves.py BASE_DIR HEAD_DIR [SCENE ...]

For every scene and theme it prints "identical", or, per changed region, the whole-pixel move
(dx, dy) that maps the base render onto the head render there, EXACT when that move reproduces
every pixel, and both ink boxes. A glyph change lands exactly when every changed region is EXACT
and no region appears that the change was not meant to move. Needs numpy, scipy and Pillow.
"""
import os
import sys

import numpy as np
from PIL import Image
from scipy import ndimage


def load(path):
    return np.asarray(Image.open(path).convert('RGBA')).astype(int)


def ink_box(img, y0, y1, x0, x1):
    region = img[y0:y1, x0:x1, :3]
    flat = region.reshape(-1, 3)
    values, counts = np.unique(flat, axis=0, return_counts=True)
    background = values[counts.argmax()]
    mask = np.abs(region - background).sum(axis=2) > 45
    if not mask.any():
        return None
    ys, xs = np.nonzero(mask)
    return (int(xs.min() + x0), int(ys.min() + y0), int(xs.max() + x0), int(ys.max() + y0))


def compare(base, head, name):
    a, b = load(os.path.join(base, name)), load(os.path.join(head, name))
    if a.shape != b.shape:
        print(f'{name}: size {a.shape[1]}x{a.shape[0]} -> {b.shape[1]}x{b.shape[0]}')
        return
    changed = np.abs(a - b).max(axis=2) > 0
    if not changed.any():
        print(f'{name}: identical')
        return
    labels, _ = ndimage.label(ndimage.binary_dilation(changed, iterations=3))
    margin = 4
    for sl in ndimage.find_objects(labels):
        y0, y1 = max(margin, sl[0].start - margin), min(a.shape[0] - margin, sl[0].stop + margin)
        x0, x1 = max(margin, sl[1].start - margin), min(a.shape[1] - margin, sl[1].stop + margin)
        target = b[y0:y1, x0:x1]
        best = None
        for dy in range(-3, 4):
            for dx in range(-3, 4):
                diff = np.abs(a[y0 - dy:y1 - dy, x0 - dx:x1 - dx] - target)
                score = (diff.max(), diff.sum())
                if best is None or score < best[0]:
                    best = (score, dx, dy)
        (worst, _), dx, dy = best
        tag = 'EXACT' if worst == 0 else f'maxdiff={worst}'
        print(f'{name}: region ({x0},{y0})-({x1},{y1}) move=({dx},{dy}) {tag} '
              f'base ink={ink_box(a, y0, y1, x0, x1)} head ink={ink_box(b, y0, y1, x0, x1)}')


def main():
    if len(sys.argv) < 3:
        sys.exit(__doc__)
    base, head, scenes = sys.argv[1], sys.argv[2], sys.argv[3:]
    for name in sorted(os.listdir(base)):
        if name.endswith('.png') and (not scenes or name.split('__')[0] in scenes):
            compare(base, head, name)


if __name__ == '__main__':
    main()
