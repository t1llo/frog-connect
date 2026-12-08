#!/usr/bin/env python3
"""Builds Frog Keyboard's clipboard tile font from the Google Sans Flex variable font, and fits it.

usage: instance_tile_font.py build VARIABLE_TTF [--out app/src/main/res/font] [--any-source]
       instance_tile_font.py fit VARIABLE_TTF CAPTURES
       instance_tile_font.py check VARIABLE_TTF CAPTURES
       instance_tile_font.py pairs BOOK_TTF TILE_TTF

VARIABLE_TTF is GoogleSansFlex[ROND,opsz,slnt,wdth,wght].ttf from google/fonts (ofl/googlesansflex),
SIL Open Font License 1.1, no Reserved Font Name, pinned to the same release as the key fonts
(../key_font/instance_key_font.py). One font is written, subset like the key fonts:

  frog_sans_tile.ttf  Frog Tile Sans: the clipboard panel's clip text (tips and the My Mac page
                      keep Frog Sans Book). Frog Sans Book (wght 325, wdth 86, opsz 15) with the
                      per-glyph changes below, fitted to Gboard's clip tiles.

Gboard's tile text (Google Sans Text) is not one Flex location. At the size Frog draws it (14.8 sp,
44.4 px at 3 px per dp) its capitals and figures stand 2 px lower than Flex's, its ascenders 1 px
higher, its descenders 1 px shorter, its 'm' and '4' 2-3 px narrower, and its word space about 1 px
wider; one location left word boxes up to 3 px and 5 % ink off. The tile font keeps the book
location for every glyph and changes only these (DEFAULTS by class, GLYPHS by character):
'loc' (axis values that differ from the book), 'lift' (font units added to points above
LIFT_FROM: ascenders), 'raise' (units added to points below DESC_FROM: descenders), 'sy' about the
baseline (capitals, figures), and 'lsb' / 'rsb' (units added before / after the ink, so the
advance grows by both). Accented letters built on a changed glyph use the changed outline. The
font keeps the book's vertical metrics, so line heights do not move.

fit: measures every glyph of the three demo clips ("Call Anna back", "https://example.com/docs",
"Meeting at 5pm in room 4") on CAPTURES (clipboard__<gboard|frog>__<light|dark>.png at 1080 px,
the Frog ones drawn with frog_sans_book.ttf), searches each measured character's location and
scale for Gboard's ink width, top and ink, then the side bearings for Gboard's glyph positions
(bounded: no bearing more than half a pixel closer to its ink than the book's, shape changes
included, nor more than a pixel further), and prints the table. Prediction is geometric and differential: a glyph's box moves by its outline
bounds' change at 44.4 px, its ink by its outline area's ratio, and later glyphs by the advance
change, from the captured Frog glyph.

check: predicts every word's ink box and ink with GLYPHS against Gboard's, before and after.

pairs: every ordered pair of letters, figures and common punctuation, shaped with kerning in both
faces: the closest their outlines come on any scanline. Fails when a pair touches, or comes under
half a pixel apart, that did not in the book face.

Requires fontTools, Pillow, numpy and scipy (fit), uharfbuzz (pairs).
"""
import argparse
import functools
import json
import os
import sys

import numpy as np
from PIL import Image

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, os.path.join(HERE, '..', 'key_font'))
import instance_key_font as ikf  # noqa: E402

from fontTools.misc.roundTools import otRound  # noqa: E402
from fontTools.pens.areaPen import AreaPen  # noqa: E402
from fontTools.pens.basePen import BasePen  # noqa: E402
from fontTools.pens.boundsPen import BoundsPen  # noqa: E402
from fontTools.pens.recordingPen import DecomposingRecordingPen  # noqa: E402
from fontTools.pens.ttGlyphPen import TTGlyphPen  # noqa: E402
from fontTools.subset import Subsetter  # noqa: E402
from fontTools.ttLib import TTFont  # noqa: E402
from fontTools.varLib import instancer  # noqa: E402

FILE = 'frog_sans_tile.ttf'
FAMILY = 'Frog Tile Sans'
BASE = dict(wght=325, wdth=86, opsz=15, ROND=0, slnt=0)

# ClipPanelModel.TEXT_SP at 3 px per dp.
SIZE = 14.8 * 3
PX = SIZE / 2000.0

# Points above LIFT_FROM (the x-height is 1036) are ascenders; below DESC_FROM, descenders.
LIFT_FROM = 1150
DESC_FROM = -200

# By class. Gboard's capitals and figures are 2 px (at 44.4 px) lower and as heavy: 0.94 high
# about the baseline at wght 365. Its ascenders stand 1 px (45 units) higher, its descenders end
# 1 px higher.
CAPS = 'ABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789'
ASCENDERS = 'bdfhkl'
DESCENDERS = 'gjpqy'
CAPS_SPEC = {'loc': {'wght': 365}, 'sy': 0.94}
LIFT = 45
RAISE = 45
# Measured exceptions to the classes: Gboard's 't' stands 1 px lower, its 'g' ends half a px higher.
SHAPES = {'t': {'lift': -45}, 'g': {'raise': 22}}

# By character, from `fit` (the class defaults above apply first; 'loc' entries merge), checked on the
# device: fit's 'c' (wdth 98, 1.5 px wider) inked 1.5-2 px wider than Gboard's on the r8 captures, where
# the book's 'c' matched it (r07c), so 'c' keeps the book's shape and spacing.
GLYPHS = {
    ' ': {'lsb': 22, 'rsb': 22},
    '.': {'loc': {'wght': 305}, 'lsb': 22, 'rsb': 11},
    '/': {'lsb': -11, 'rsb': 33},
    '4': {'loc': {'wght': 385, 'wdth': 70}, 'lsb': 44},
    '5': {'loc': {'wdth': 98}, 'sx': 0.94, 'lsb': 33, 'rsb': -22},
    ':': {'loc': {'wght': 305, 'wdth': 90}, 'lsb': -22, 'rsb': 33},
    'A': {'sx': 0.97, 'rsb': 44},
    'C': {'loc': {'wght': 405, 'wdth': 82}, 'rsb': -11},
    'M': {'loc': {'wdth': 82}, 'lsb': -11, 'rsb': 22},
    'a': {'rsb': -22},
    'b': {'loc': {'wght': 345, 'wdth': 90}, 'sx': 0.97, 'rsb': 22},
    'd': {'lsb': -22, 'rsb': -11},
    'e': {'rsb': -11},
    'g': {'loc': {'wdth': 90}, 'lsb': 11, 'rsb': -22},
    'h': {'loc': {'wght': 345, 'wdth': 98}, 'sx': 0.97, 'lsb': -22, 'rsb': -22},
    'i': {'loc': {'wdth': 114}, 'lsb': -33, 'rsb': -22},
    'k': {'loc': {'wght': 345}, 'sx': 0.94, 'lsb': 22},
    'l': {'loc': {'wdth': 102}, 'lsb': -22, 'rsb': 33},
    'm': {'loc': {'wdth': 78}, 'lsb': -11, 'rsb': 11},
    'n': {'rsb': 11},
    'o': {'lsb': -22, 'rsb': 22},
    'p': {'lsb': -11, 'rsb': -11},
    'r': {'rsb': -11},
    's': {'loc': {'wght': 345, 'wdth': 94}, 'lsb': 11, 'rsb': -22},
    't': {'rsb': -22},
    'x': {'lsb': 11, 'rsb': 44},
}

def spec_for(ch, glyphs=None):
    glyphs = GLYPHS if glyphs is None else glyphs
    spec = {}
    if ch in CAPS:
        spec = json.loads(json.dumps(CAPS_SPEC))
    if ch in ASCENDERS:
        spec['lift'] = LIFT
    if ch in DESCENDERS:
        spec['raise'] = RAISE
    spec.update(SHAPES.get(ch, {}))
    own = glyphs.get(ch, {})
    for k, v in own.items():
        if k == 'loc':
            spec['loc'] = dict(spec.get('loc', {}), **v)
        else:
            spec[k] = v
    return spec


def adjusted_glyph(source, name, spec):
    """[name] from [source], decomposed and changed by [spec]: (glyph, advance)."""
    gs = source.getGlyphSet()
    rec = DecomposingRecordingPen(gs)
    gs[name].draw(rec)
    bp = BoundsPen(None)
    rec.replay(bp)
    advance = source['hmtx'][name][0]
    lsb = spec.get('lsb', 0)
    rsb = spec.get('rsb', 0)
    if bp.bounds is None:
        pen = TTGlyphPen(None)
        rec.replay(pen)
        return pen.glyph(), otRound(advance + lsb + rsb)
    x0, _, x1, _ = bp.bounds
    lift = spec.get('lift', 0)
    rise = spec.get('raise', 0)
    sx = spec.get('sx', 1.0)
    sy = spec.get('sy', 1.0)

    def fn(pt):
        x, y = pt
        if lift and y > LIFT_FROM:
            y += lift
        if rise and y < DESC_FROM:
            y += rise
        x = x0 + (x - x0) * sx + lsb
        y = y * sy
        return (otRound(x), otRound(y))

    pen = TTGlyphPen(None)
    rec.replay(ikf._MapPen(pen, fn))
    return pen.glyph(), otRound(advance + (sx - 1.0) * (x1 - x0) + lsb + rsb)


class Builder:
    """Instances of the subset variable font by location, and glyphs built from them."""

    def __init__(self, src, chars=None):
        self.vf = TTFont(src)
        sub = Subsetter(ikf.subset_options())
        sub.populate(unicodes=sorted(set(map(ord, chars))) if chars else ikf.unicodes())
        sub.subset(self.vf)
        self._instances = {}

    def at(self, loc):
        key = tuple(sorted(dict(BASE, **loc).items()))
        f = self._instances.get(key)
        if f is None:
            f = instancer.instantiateVariableFont(self.vf, dict(key), updateFontNames=False)
            for tag in ('STAT', 'MVAR', 'HVAR', 'avar', 'fvar', 'gvar', 'cvar'):
                if tag in f:
                    del f[tag]
            self._instances[key] = f
        return f

    @functools.lru_cache(maxsize=None)
    def _geometry(self, ch, spec_json):
        spec = json.loads(spec_json)
        f = self.at(spec.get('loc', {}))
        glyph, advance = adjusted_glyph(f, f.getBestCmap()[ord(ch)], spec)
        if not glyph.numberOfContours:
            return (advance, 0, 0, 0, 0, 0.0)
        bp = BoundsPen(None)
        ap = AreaPen()
        glyph.draw(bp, f['glyf'])
        glyph.draw(ap, f['glyf'])
        x0, y0, x1, y1 = bp.bounds
        return (advance, x0, x1, y0, y1, abs(ap.value))

    def geometry(self, ch, spec):
        """(advance, xMin, xMax, yMin, yMax, outline area) in font units."""
        return self._geometry(ch, json.dumps(spec or {}, sort_keys=True))

    def font(self, glyphs=None):
        base = self.at({})
        import copy
        out = copy.deepcopy(base)
        cmap = out.getBestCmap()
        glyf = out['glyf']
        hmtx = out['hmtx']
        for ch in sorted(set(CAPS + ASCENDERS + DESCENDERS) | set(SHAPES) | set((GLYPHS if glyphs is None else glyphs).keys())):
            name = cmap.get(ord(ch))
            if name is None:
                continue
            spec = spec_for(ch, glyphs)
            glyph, advance = adjusted_glyph(self.at(spec.get('loc', {})), name, spec)
            glyf[name] = glyph
            glyph.recalcBounds(glyf)
            hmtx[name] = (advance, getattr(glyph, 'xMin', 0) if glyph.numberOfContours else 0)
        return out


def build(src, out_dir):
    font = Builder(src).font()
    ikf.set_names(font, 'Regular', 350, FAMILY,
                  'a static instance with some glyphs taken from other locations of the variable font, scaled, '
                  'raised or spaced, subset to the keyboard\'s characters')
    ikf.save(font, out_dir, FILE)


# ---- measuring the captures ------------------------------------------------------------------

# The demo clips' text lines on the 1080 px clipboard capture: (text, crop box, ink segments). A
# segment is a run of columns with ink; some hold two glyphs that touch.
LINES = [
    ('Call Anna back', (35, 1765, 500, 1825), ['C', 'a', 'l', 'l', 'A', 'n', 'n', 'a', 'b', 'a', 'c', 'k']),
    ('https://example.com', (570, 1765, 1040, 1830),
     ['h', 'tt', 'p', 's', ':', '//e', 'x', 'a', 'm', 'p', 'l', 'e', '.', 'c', 'o', 'm']),
    ('/docs', (570, 1832, 1040, 1890), ['/d', 'o', 'c', 's']),
    ('Meeting at 5pm in', (35, 1925, 500, 1990), list('Meetingat5pmin')),
    ('room 4', (35, 1995, 500, 2050), list('room4')),
]
INK_THR = 60
THEMES = ('light', 'dark')


def segments(path, box):
    """Ink segments in [box]: (x0, top, x1, bottom, ink), bottom and x1 exclusive."""
    x0, y0, x1, y1 = box
    a = np.asarray(Image.open(path).convert('RGB'), dtype=np.int32)[y0:y1, x0:x1]
    d = np.abs(a - a[2, 2]).max(axis=2)
    on = (d > INK_THR).any(axis=0)
    out = []
    i = 0
    while i < len(on):
        if not on[i]:
            i += 1
            continue
        j = i
        while j < len(on) and on[j]:
            j += 1
        rows = np.nonzero((d[:, i:j] > INK_THR).any(axis=1))[0]
        out.append((x0 + i, y0 + rows[0], x0 + j, y0 + rows[-1] + 1, float(d[:, i:j].sum())))
        i = j
    return out


def measured(captures):
    """Every segment on both keyboards: (theme, line, start index, chars, gboard box, frog box)."""
    out = []
    for theme in THEMES:
        for text, box, segs in LINES:
            g = segments(os.path.join(captures, f'clipboard__gboard__{theme}.png'), box)
            f = segments(os.path.join(captures, f'clipboard__frog__{theme}.png'), box)
            if not (len(g) == len(f) == len(segs)):
                sys.exit(f'{theme} "{text}": {len(g)} Gboard / {len(f)} Frog segments, expected {len(segs)}')
            pos = 0
            for s, gb, fb in zip(segs, g, f):
                while text[pos] == ' ':
                    pos += 1
                out.append((theme, text, pos, s, gb, fb))
                pos += len(s)
    return out


# ---- prediction --------------------------------------------------------------------------------

# Frog draws the clip text 1 px higher than the book face's captures (ClipPanelModel
# CLIP_TEXT_RAISE_DP): Gboard's baselines sit 1 px above Frog's former ones.
BASELINE_SHIFT = -1


class Predictor:
    def __init__(self, builder, segs):
        self.b = builder
        self.segs = segs

    def delta(self, ch, glyphs):
        o = self.b.geometry(ch, {})
        n = self.b.geometry(ch, spec_for(ch, glyphs))
        return dict(adv=(n[0] - o[0]) * PX, x0=(n[1] - o[1]) * PX, x1=(n[2] - o[2]) * PX,
                    top=(n[4] - o[4]) * PX, bottom=(n[3] - o[3]) * PX, area=n[5] / o[5] if o[5] else 1.0)

    def glyph_boxes(self, glyphs, shift=BASELINE_SHIFT):
        out = []
        for theme, text, pos, s, g, f in self.segs:
            before = sum(self.delta(ch, glyphs)['adv'] for ch in text[:pos])
            to_last = sum(self.delta(ch, glyphs)['adv'] for ch in text[:pos + len(s) - 1])
            ds = [self.delta(ch, glyphs) for ch in s]
            box = (f[0] + before + ds[0]['x0'], f[1] + shift - max(d['top'] for d in ds),
                   f[2] + to_last + ds[-1]['x1'], f[3] + shift - min(d['bottom'] for d in ds),
                   f[4] * float(np.mean([d['area'] for d in ds])))
            out.append((theme, text, pos, s, g, box))
        return out

    def words(self, glyphs, shift=BASELINE_SHIFT, frog=False):
        """(theme, word, gboard box, predicted box); frog=True gives the captured Frog boxes."""
        boxes = [(t, x, p, s, g, f) for t, x, p, s, g, f in self.segs] if frog else self.glyph_boxes(glyphs, shift)
        out = []
        for theme in THEMES:
            for text, _, _ in LINES:
                segs = [b for b in boxes if b[0] == theme and b[1] == text]
                start = 0
                for w in text.split(' '):
                    ws = [b for b in segs if start <= b[2] < start + len(w)]

                    def word_box(i):
                        return (ws[0][i][0], min(b[i][1] for b in ws), ws[-1][i][2], max(b[i][3] for b in ws),
                                sum(b[i][4] for b in ws))
                    out.append((theme, w, word_box(4), word_box(5)))
                    start += len(w) + 1
        return out


def word_errors(words):
    return [(t, w, [n[i] - g[i] for i in range(4)] + [100.0 * (n[4] / g[4] - 1.0)]) for t, w, g, n in words]


# ---- fit ---------------------------------------------------------------------------------------

def cmd_fit(a):
    segs = measured(a.captures)
    chars = sorted({ch for _, text, _, _, _, _ in segs for ch in text})
    b = Builder(a.variable_ttf, ''.join(chars) + CAPS + ASCENDERS + DESCENDERS)
    pred = Predictor(b, segs)
    singles = {}
    for theme, text, pos, s, g, f in segs:
        if len(s) == 1:
            singles.setdefault(s, []).append((g, f))
    table = {}
    for ch, obs in sorted(singles.items()):
        want_w = np.mean([(g[2] - g[0]) - (f[2] - f[0]) for g, f in obs])
        want_top = np.mean([f[1] + BASELINE_SHIFT - g[1] for g, f in obs])
        want_ink = np.mean([g[4] / f[4] for g, f in obs])
        best = None
        for wght in range(285, 406, 20):
            for wdth in range(62, 115, 4):
                for sx in (1.0, 0.97, 0.94, 0.91):
                    own = {'loc': {'wght': wght, 'wdth': wdth}}
                    if sx != 1.0:
                        own['sx'] = sx
                    d = pred.delta(ch, {ch: own})
                    pull = abs(wght - spec_for(ch, {}).get('loc', {}).get('wght', BASE['wght'])) / 400 \
                        + abs(wdth - BASE['wdth']) / 200 + (1.0 - sx)
                    c = max(abs(d['x1'] - d['x0'] - want_w), abs(d['top'] - want_top),
                            abs(d['area'] - want_ink) / 0.03) + pull
                    if best is None or c < best[0]:
                        best = (c, own)
        own = best[1]
        default_loc = spec_for(ch, {}).get('loc', {})
        if own['loc'] == dict(dict(wght=BASE['wght'], wdth=BASE['wdth']), **default_loc) and 'sx' not in own:
            continue
        loc = {k: v for k, v in own['loc'].items() if dict(BASE, **default_loc).get(k) != v}
        entry = {}
        if loc:
            entry['loc'] = loc
        if 'sx' in own:
            entry['sx'] = own['sx']
        if entry:
            table[ch] = entry
    # Side bearings: ridge least squares on every glyph's left and right ink edge, bounded so no glyph's
    # bearing ends more than MAX_TIGHTEN closer to its ink than the book's (shape changes included) or
    # more than MAX_LOOSEN further: fitted on three strings, the bearings must not overfit them.
    boxes = pred.glyph_boxes(table)
    idx = {c: i for i, c in enumerate(chars)}
    n = len(chars)
    rows, ys = [], []
    for theme, text, pos, s, g, p in boxes:
        rl, rr = np.zeros(2 * n), np.zeros(2 * n)
        for ch in text[:pos]:
            rl[idx[ch]] += 1
            rl[n + idx[ch]] += 1
        for ch in text[:pos + len(s) - 1]:
            rr[idx[ch]] += 1
            rr[n + idx[ch]] += 1
        rl[idx[s[0]]] += 1
        rr[idx[s[-1]]] += 1
        rows += [rl, rr]
        ys += [g[0] - p[0], g[2] - p[2]]
    m = np.vstack([np.array(rows), a.ridge * np.eye(2 * n)])
    y = np.concatenate([np.array(ys), np.zeros(2 * n)])
    lo, hi = np.zeros(2 * n), np.zeros(2 * n)
    for c in chars:
        for side, (lo_u, hi_u) in enumerate(bearing_bounds(b, c, table)):
            lo[side * n + idx[c]], hi[side * n + idx[c]] = lo_u * PX, hi_u * PX
    from scipy.optimize import lsq_linear
    x = lsq_linear(m, y, bounds=(lo, hi)).x
    step = 11  # a quarter pixel at 44.4 px
    for c in chars:
        lo_l, hi_l = bearing_bounds(b, c, table)[0]
        lo_r, hi_r = bearing_bounds(b, c, table)[1]
        lsb = int(np.clip(round(x[idx[c]] / PX / step) * step, lo_l, hi_l))
        rsb = int(np.clip(round(x[n + idx[c]] / PX / step) * step, lo_r, hi_r))
        if lsb or rsb:
            e = table.setdefault(c, {})
            if lsb:
                e['lsb'] = lsb
            if rsb:
                e['rsb'] = rsb
    print('GLYPHS = {')
    for c, e in sorted(table.items()):
        print(f'    {c!r}: {e},')
    print('}')
    report(pred, table)


# A fitted side bearing may end at most MAX_TIGHTEN units (half a pixel at 44.4 px) closer to its ink
# than Frog Sans Book's, the shape changes included, and at most MAX_LOOSEN further: any pair of
# glyphs then sits at most a pixel tighter than in the book face (`pairs` checks it on every pair).
MAX_TIGHTEN = 22
MAX_LOOSEN = 44


def bearing_bounds(builder, ch, glyphs):
    """((lo, hi) for lsb, (lo, hi) for rsb) in font units, for [ch]'s fitted 'lsb' / 'rsb'."""
    if ch == ' ':
        return ((-MAX_TIGHTEN, MAX_LOOSEN), (-MAX_TIGHTEN, MAX_LOOSEN))
    shape = {k: v for k, v in spec_for(ch, glyphs).items() if k not in ('lsb', 'rsb')}
    o = builder.geometry(ch, {})
    s = builder.geometry(ch, shape)
    out = []
    for book, now in ((o[1], s[1]), (o[0] - o[2], s[0] - s[2])):
        lo = -MAX_TIGHTEN - (now - book)
        out.append((int(np.ceil(lo / 11.0)) * 11 if lo > 0 else -int(np.floor(-lo / 11.0)) * 11, MAX_LOOSEN))
    return tuple(out)


# Ordered pairs `pairs` checks: letters, figures and common punctuation.
PAIR_CHARS = 'abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789.,:;/-\'"?!()@&'


class _FlatPen(BasePen):
    """Collects a glyph's outline as straight edges, curves split into short chords."""

    def __init__(self, glyphset):
        super().__init__(glyphset)
        self.edges = []
        self._last = None

    def _moveTo(self, pt):
        self._last = self._start = pt

    def _lineTo(self, pt):
        self.edges.append((self._last, pt))
        self._last = pt

    def _curveToOne(self, p1, p2, p3):
        p0 = self._last
        for i in range(1, 9):
            t = i / 8.0
            u = 1.0 - t
            self._lineTo((u ** 3 * p0[0] + 3 * u * u * t * p1[0] + 3 * u * t * t * p2[0] + t ** 3 * p3[0],
                          u ** 3 * p0[1] + 3 * u * u * t * p1[1] + 3 * u * t * t * p2[1] + t ** 3 * p3[1]))

    def _qCurveToOne(self, p1, p2):
        p0 = self._last
        for i in range(1, 9):
            t = i / 8.0
            u = 1.0 - t
            self._lineTo((u * u * p0[0] + 2 * u * t * p1[0] + t * t * p2[0], u * u * p0[1] + 2 * u * t * p1[1] + t * t * p2[1]))

    def _closePath(self):
        if self._last != self._start:
            self._lineTo(self._start)


ROW = 8  # font units between the scanlines an ink gap is measured on


def ink_rows(glyphset, name):
    """{scanline: (leftmost, rightmost) ink x} of [name]'s outline, in font units."""
    pen = _FlatPen(glyphset)
    glyphset[name].draw(pen)
    rows = {}
    for (x0, y0), (x1, y1) in pen.edges:
        if y0 == y1:
            continue
        lo, hi = sorted((y0, y1))
        for r in range(int(np.ceil(lo / ROW)), int(np.floor(hi / ROW)) + 1):
            y = r * ROW
            if not (lo <= y < hi):
                continue
            x = x0 + (x1 - x0) * (y - y0) / (y1 - y0)
            a, b = rows.get(r, (x, x))
            rows[r] = (min(a, x), max(b, x))
    return rows


def pair_gaps(path):
    """{pair: ink gap in font units} for every ordered pair of PAIR_CHARS, shaped with kerning: the
    closest the two outlines come on any scanline they share (no shared scanline: no entry)."""
    import uharfbuzz as hb
    font = hb.Font(hb.Face(hb.Blob.from_file_path(path)))
    tt = TTFont(path)
    gs = tt.getGlyphSet()
    order = tt.getGlyphOrder()
    rows = {}
    out = {}
    for pair in (x + y for x in PAIR_CHARS for y in PAIR_CHARS):
        buf = hb.Buffer()
        buf.add_str(pair)
        buf.guess_segment_properties()
        hb.shape(font, buf, {'liga': False})
        names = [order[i.codepoint] for i in buf.glyph_infos]
        for name in names:
            if name not in rows:
                rows[name] = ink_rows(gs, name)
        r1, r2 = rows[names[0]], rows[names[1]]
        p1, p2 = buf.glyph_positions
        shared = r1.keys() & r2.keys()
        if shared:
            dx = p1.x_advance + p2.x_offset - p1.x_offset
            out[pair] = min(dx + r2[r][0] - r1[r][1] for r in shared)
    return out


def cmd_pairs(a):
    """Every pair's ink gap in [a.tile] against [a.book]. Fails when a pair touches that did not in the
    book face, or comes under half a pixel apart that was not; lists the pairs that come within a pixel
    more than half a pixel closer than in the book face."""
    book, tile = pair_gaps(a.book), pair_gaps(a.tile)
    one = 1.0 / PX
    touching = [(k, book[k], tile[k]) for k in book if book[k] > 0 >= tile[k]]
    tight = [(k, book[k], tile[k]) for k in book if 0 < tile[k] < one / 2 <= book[k]]
    closer = [(k, book[k], tile[k]) for k in book if 0 < tile[k] < one and tile[k] < book[k] - one / 2]
    close = [k for k in book if 0 < tile[k] < one]
    print(f'{len(book)} pairs at {SIZE:.1f} px: {len(touching)} newly touching, {len(tight)} newly under half a pixel '
          f'apart; {len(close)} under 1 px apart ({sum(0 < book[k] < one for k in book)} in the book face), '
          f'{len(closer)} of them over half a pixel closer than there')
    for k, g0, g1 in sorted(set(touching + tight + closer), key=lambda t: t[2])[:20]:
        print(f'  {k!r}: {g0 * PX:+.2f} -> {g1 * PX:+.2f} px')
    if touching or tight:
        sys.exit(1)


def report(pred, glyphs):
    before = word_errors(pred.words(glyphs, frog=True))
    after = word_errors(pred.words(glyphs))
    print(f'{"":6} {"word":20} {"before: dL dT dR dB ink":>34}   {"after (predicted)":>32}')
    for (t, w, e0), (_, _, e1) in zip(before, after):
        f0 = ' '.join(f'{v:+4.0f}' for v in e0[:4]) + f' {e0[4]:+5.1f}%'
        f1 = ' '.join(f'{v:+5.1f}' for v in e1[:4]) + f' {e1[4]:+5.1f}%'
        print(f'{t:6} {w:20} {f0:>34}   {f1:>32}')
    for name, errs in (('before', before), ('after', after)):
        e = np.array([x[2] for x in errs])
        print(f'{name}: box max {np.abs(e[:, :4]).max():.1f} px, ink max {np.abs(e[:, 4]).max():.1f} %')


def cmd_check(a):
    segs = measured(a.captures)
    chars = sorted({ch for _, text, _, _, _, _ in segs for ch in text})
    b = Builder(a.variable_ttf, ''.join(chars) + CAPS + ASCENDERS + DESCENDERS)
    report(Predictor(b, segs), GLYPHS)


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    sub = ap.add_subparsers(dest='cmd', required=True)
    p = sub.add_parser('build')
    p.add_argument('variable_ttf')
    p.add_argument('--out', default=os.path.normpath(os.path.join(HERE, '..', '..', 'app', 'src', 'main', 'res', 'font')))
    p.add_argument('--any-source', action='store_true', help='skip the SHA-256 pin of the variable font')
    p = sub.add_parser('pairs', help='ink gaps of every pair against the book face (needs uharfbuzz)')
    p.add_argument('book')
    p.add_argument('tile')
    for name in ('fit', 'check'):
        p = sub.add_parser(name)
        p.add_argument('variable_ttf')
        p.add_argument('captures')
        p.add_argument('--any-source', action='store_true')
        if name == 'fit':
            p.add_argument('--ridge', type=float, default=0.5, help='pull of the side bearings towards 0')
    a = ap.parse_args()
    if a.cmd == 'pairs':
        return cmd_pairs(a)
    digest = ikf.sha256(a.variable_ttf)
    if digest != ikf.PINNED_SHA256 and not a.any_source:
        sys.exit(f'{a.variable_ttf}: SHA-256 {digest} is not the pinned release {ikf.PINNED_SHA256} (use --any-source)')
    if a.cmd == 'build':
        build(a.variable_ttf, a.out)
    elif a.cmd == 'fit':
        cmd_fit(a)
    else:
        cmd_check(a)


if __name__ == '__main__':
    main()
