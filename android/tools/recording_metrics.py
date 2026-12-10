#!/usr/bin/env python3
"""Measures the uinput recordings of Gboard and Frog Keyboard the same way every round.

From r18 the lead records rec_typing, rec_glide and rec_accent_cursor with absolute-time uinput touches
(touchscript.py), so both keyboards get identical timelines and their frames compare one for one. This
tool turns those recordings into the numbers four open decisions and the glide judging rest on:

    rec_typing         preview linger by key position, the first words' latency on the strip, pressed-space
                       frames on quick taps, and a contact sheet of the first word
    rec_glide          stroke pacing, live-word states with the trail's head key, trail width by age, and
                       onset previews
    rec_accent_cursor  whether the strip shows the clip chip or words in the long-press panel's last frame

usage: recording_metrics.py CAPDIR [--scenes rec_typing,rec_glide,rec_accent_cursor] [--out OUTDIR]
                            [--hold-ms 40] [--trail-cols 600,760] [--json] [--ffmpeg PATH] [--ffprobe PATH]

CAPDIR holds <scene>__<gboard|frog>__<light|dark>.mp4 (keyboard_capture.py's names). Each recording's
frames are extracted once, into OUTDIR/frames/<scene>__<kb>__<theme>/NNN.png with times.txt holding each
frame's pts in seconds: screenrecord writes variable frame rate (a frame only when the screen changes), so
every time here comes from the pts, never from a frame count. OUTDIR (default CAPDIR/metrics) also gets
metrics.json, metrics.txt (the table printed) and the contact sheets typing_first_word.png and
glide_live_words.png. See docs/gboard-parity.md, 'Measuring recordings', for the metrics and the gates.

Needs Python 3, Pillow and numpy (pip install pillow numpy), ffmpeg and ffprobe (on PATH or given).
All screen geometry is for 1080 x 2412 px at 480 dpi with the keyboard at its default height, in GEOM.
Tests: python3 -m unittest discover -s android/tools -p 'test_*.py'
"""
import argparse
import collections
import json
import os
import re
import shutil
import statistics
import subprocess
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import touchscript as TS  # noqa: E402  (standard library only: the scripted timelines)

# Every screen constant, in px of the 1080 x 2412 capture (3 px = 1 dp), the keyboard at its default
# height. A layout change is one edit here; tests may pass a scaled copy to any function taking `g`.
GEOM = {
    'size': (1080, 2412),
    # The suggestion strip, and the clip chip's part of it (x0, y0, x1, y1; x1/y1 exclusive).
    'strip_y': (1530, 1630),
    'chip_box': (360, 1548, 720, 1612),
    'chip_diff': 8,  # mean |luma - frame 0| over chip_box above which the first words are in
    # Key-preview bubbles. A row-1 key's bubble reaches above the strip, so a thin band there sees only
    # bubbles; a row-2 key's bubble crosses the strip's lower edge. Columns where |luma - frame 0| > diff
    # in at least min_rows rows of the band, runs at least min_w px wide (gaps up to run_gap px joined).
    'bubble_diff': 10,
    'row1_band': (1508, 1518), 'row1_min_rows': 8, 'row1_min_w': 40,
    'row2_band': (1648, 1654), 'row2_min_rows': 4, 'row2_min_w': 60,
    'row2_skip_px': 10,  # row-2 columns this close to a row-1 bubble belong to that bubble
    'run_gap': 2,
    # Key centres: letters, x of the first key, y; one key every key_pitch px.
    'rows': {1: ('qwertyuiop', 54, 1714), 2: ('asdfghjkl', 108, 1876), 3: ('zxcvbnm', 216, 2038)},
    'key_pitch': 108,
    # The space bar's sample pixel; a press differs from frame 0 by more than space_diff in a channel.
    # Light: rest (253,253,253), pressed (222,224,230). Dark: rest (47,49,53), pressed (63,68,76).
    'space_px': (520, 2200), 'space_diff': 6,
    # A space tap owns the pressed frames from its DOWN - before to DOWN + after (ms, on the aligned clock).
    'space_window_ms': (50, 200),
    # Contact sheet of strip + keyboard.
    'sheet_y': (1380, 2412), 'sheet_scale': 0.22, 'sheet_max_cells': 30,
    # Glide trail: (B - R) - frame 0's (B - R) above trail_sig, in trail_y. It grows when more than
    # trail_new_px pixels join it from one frame to the next; a pixel joins when its signal was below
    # trail_new_from in the previous frame (codec noise in a fading trail flickers around trail_sig and
    # must not read as growth: r17c's fades showed 30-190 such pixels a frame, real growth none of them).
    'trail_y': (1640, 2120), 'trail_sig': 25, 'trail_new_px': 30, 'trail_new_from': 10,
    'stroke_gap_ms': 250,  # growth frames further apart than this belong to different strokes
    'stroke_min_frames': 2,  # growth frames a stroke needs (one stray frame is no stroke)
    'onset_window_ms': 400,  # how far before a stroke's first trail frame its first touch may be
    # The trail's head: (B - R) > head_sig and B > head_b, new since the previous frame, more than
    # head_new_px pixels; its centroid's nearest key centre.
    'head_sig': 40, 'head_b': 150, 'head_new_px': 30,
    # Live words: the strip's centre; a new state when the mean |luma diff| to the previous frame > live_diff.
    'live_box': (300, 1545, 780, 1615), 'live_diff': 2.0,
    'live_cell_box': (150, 1540, 930, 1620),  # what a live-word sheet cell shows
    # Three slots (a glide's alternatives): ink in the left and the right slot, the strip's grid and Mac /
    # mic buttons left out. Ink: |luma - the strip's background| > slot_ink, at least slot_min_px pixels;
    # the background is the median luma of row slot_bg_y.
    'slot_left': (150, 1550, 370, 1610), 'slot_right': (710, 1550, 930, 1610),
    'slot_bg_y': 1540, 'slot_ink': 40, 'slot_min_px': 30,
    # Trail width by age: columns (x +- half), runs of the trail signal at least min_run px tall (gaps up
    # to run_gap joined); a run keeps its age while it stays within track_px of the run it continues.
    'trail_cols': (600, 760), 'trail_col_half': 1, 'trail_min_run': 4, 'trail_track_px': 12,
    # A fading trail only narrows and dims, so a run that grows taller by more than fresh_grow_px or whose
    # peak signal rises by more than fresh_rise over the run it would continue is new trail laid over the
    # old (the stroke crossing the column again: 'world' does at x 600), born now. Runs younger than
    # fresh_min_age_ms are exempt: a head reaching the column builds its run over a frame or two.
    'trail_fresh_grow_px': 4, 'trail_fresh_rise': 8, 'trail_fresh_min_age_ms': 100,
    'age_bucket_ms': 50,
    # The long-press (accent) panel, and the strip pixels that tell the clip chip from words under it.
    'panel_box': (30, 1395, 320, 1500), 'panel_diff': 12,
    'accent_chip_px': (705, 1548), 'accent_bg_px': (745, 1548), 'accent_left_px': (600, 1548),
    'accent_px_diff': 6,
}

FRAME_MS = 17  # one 60 Hz frame: the tolerance of every gate below
STROKE_MS = 700  # rec_glide's stroke length (touchscript.rec_glide dur_ms)
KBS = ('gboard', 'frog')
THEMES = ('light', 'dark')
SCENES = ('rec_typing', 'rec_glide', 'rec_accent_cursor')
CLASSES = ('mid-word', 'word-final', 'burst-final', 'repeat')
NAME_RE = re.compile(r'^(?P<scene>.+)__(?P<kb>gboard|frog)__(?P<theme>light|dark)\.mp4$')


def _np():
    try:
        import numpy
    except ImportError:
        raise SystemExit('recording_metrics.py needs numpy: pip install numpy pillow') from None
    return numpy


def _pil():
    try:
        from PIL import Image, ImageDraw
    except ImportError:
        Image = None
    if not hasattr(Image, 'open'):
        raise SystemExit('recording_metrics.py needs Pillow: pip install pillow numpy')
    return Image, ImageDraw


# frames ---------------------------------------------------------------------------------------------

def video_stamp(video):
    """The video's size and mtime, which extract keeps beside the frames (None when it cannot be read)."""
    try:
        st = os.stat(video)
    except OSError:
        return None
    return '%d %d\n' % (st.st_size, st.st_mtime_ns)


def extract(video, out_dir, ffmpeg='ffmpeg', ffprobe='ffprobe'):
    """video's native frames into out_dir/NNN.png and their pts into out_dir/times.txt, once: a folder
    whose PNG count matches its times.txt and whose source.txt matches the video's size and mtime is kept
    as it is (a video recorded again into the same CAPDIR is extracted again). Returns out_dir."""
    times_path = os.path.join(out_dir, 'times.txt')
    stamp_path = os.path.join(out_dir, 'source.txt')
    stamp = video_stamp(video)
    if os.path.exists(times_path):
        n = len(_read_times(times_path))
        old = None
        if os.path.exists(stamp_path):
            with open(stamp_path) as f:
                old = f.read()
        if n and n == len(_frame_paths(out_dir)) and (stamp is None or old == stamp):
            return out_dir
    os.makedirs(out_dir, exist_ok=True)
    for p in _frame_paths(out_dir) + [times_path, stamp_path]:
        if os.path.exists(p):
            os.remove(p)
    subprocess.run([ffmpeg, '-v', 'error', '-i', video, '-fps_mode', 'passthrough', '-frame_pts', '0',
                    os.path.join(out_dir, '%03d.png')], check=True)
    probe = subprocess.run([ffprobe, '-v', 'error', '-select_streams', 'v:0', '-show_entries', 'frame=pts_time',
                            '-of', 'csv=p=0', video], check=True, capture_output=True, text=True)
    with open(times_path, 'w') as f:
        f.write(probe.stdout)
    if stamp is not None:
        with open(stamp_path, 'w') as f:
            f.write(stamp)
    return out_dir


def _read_times(path):
    out = []
    with open(path) as f:
        for line in f:
            v = line.strip().strip(',')
            if v and v != 'N/A':
                out.append(float(v))
    return out


def _frame_paths(d):
    names = [n for n in os.listdir(d) if re.fullmatch(r'\d+\.png', n)] if os.path.isdir(d) else []
    return [os.path.join(d, n) for n in sorted(names, key=lambda n: int(n[:-4]))]


class Frames:
    """One recording's frames: times in s (pts) and the images, from a folder (extract's) or in memory
    (tests). Arrays are int16, loaded once per frame and kept for a few frames, frame 0 always."""

    def __init__(self, times, paths=None, images=None, name=''):
        n = len(paths if paths is not None else images)
        if len(times) != n:
            print(f'warning: {name or "frames"}: {len(times)} times but {n} frames; using the first '
                  f'{min(len(times), n)}', file=sys.stderr)
            n = min(len(times), n)
        if n == 0:
            raise ValueError(f'{name or "frames"}: no frames')
        self.times = list(times[:n])
        self.paths = paths[:n] if paths is not None else None
        self.images = images[:n] if images is not None else None
        self.name = name
        self._cache = collections.OrderedDict()

    @classmethod
    def from_dir(cls, d, name=None):
        return cls(_read_times(os.path.join(d, 'times.txt')), paths=_frame_paths(d), name=name or os.path.basename(d))

    def __len__(self):
        return len(self.times)

    def image(self, i):
        if self.images is not None:
            return self.images[i].convert('RGB')
        Image, _ = _pil()
        with Image.open(self.paths[i]) as im:
            return im.convert('RGB')

    def _load(self, i):
        if i in self._cache:
            self._cache.move_to_end(i)
            return self._cache[i]
        np = _np()
        im = self.image(i)
        pair = (np.asarray(im, dtype=np.int16), np.asarray(im.convert('L'), dtype=np.int16))
        self._cache[i] = pair
        while len(self._cache) > 4:
            k = next(iter(self._cache))
            if k == 0 and len(self._cache) > 1:
                self._cache.move_to_end(0)
                k = next(iter(self._cache))
            del self._cache[k]
        return pair

    def rgb(self, i):
        return self._load(i)[0]

    def luma(self, i):
        return self._load(i)[1]


# shared detectors -----------------------------------------------------------------------------------

def runs(mask, min_len, gap=2):
    """(first, last) index of each run of True in a 1-D mask, gaps up to `gap` joined, at least min_len
    True entries long."""
    np = _np()
    xs = np.nonzero(mask)[0]
    if not len(xs):
        return []
    parts = np.split(xs, np.nonzero(np.diff(xs) > gap)[0] + 1)
    return [(int(p[0]), int(p[-1])) for p in parts if len(p) >= min_len]


def key_in_row(x, row, g=GEOM):
    letters, x0, _ = g['rows'][row]
    k = int(round((x - x0) / g['key_pitch']))
    return letters[max(0, min(len(letters) - 1, k))]


def key_centres(g=GEOM):
    return {c: (x0 + g['key_pitch'] * i, y) for letters, x0, y in g['rows'].values() for i, c in enumerate(letters)}


def nearest_key(x, y, g=GEOM):
    kc = key_centres(g)
    return min(kc, key=lambda c: (kc[c][0] - x) ** 2 + (kc[c][1] - y) ** 2)


def bubble_keys(luma, luma0, g=GEOM):
    """The keys whose preview bubble shows: row-1 bubbles in the band above the strip, row-2 bubbles in
    the band at the strip's lower edge (minus columns beside a row-1 bubble). Sorted list."""
    return bubble_scan(luma, luma0, g)[0]


def bubble_scan(luma, luma0, g=GEOM):
    """(bubble_keys, occluded): occluded is the set of row-2 keys whose columns (centre +- half a key)
    a row-1 bubble masks in this frame, so their bubble may show without being seen ('o' over 'l')."""
    np = _np()
    d = g['bubble_diff']
    y0, y1 = g['row1_band']
    m1 = (np.abs(luma[y0:y1] - luma0[y0:y1]) > d).sum(0) >= g['row1_min_rows']
    r1 = runs(m1, g['row1_min_w'], g['run_gap'])
    keys = {key_in_row((a + b) / 2, 1, g) for a, b in r1}
    y0, y1 = g['row2_band']
    m2 = (np.abs(luma[y0:y1] - luma0[y0:y1]) > d).sum(0) >= g['row2_min_rows']
    skip = g['row2_skip_px']
    occluded = set()
    letters, x0, _ = g['rows'][2]
    half = g['key_pitch'] / 2
    for a, b in r1:
        lo, hi = max(0, a - skip), b + skip
        m2[lo:hi] = False
        occluded |= {c for i, c in enumerate(letters) if x0 + g['key_pitch'] * i - half < hi and lo < x0 + g['key_pitch'] * i + half}
    keys |= {key_in_row((a + b) / 2, 2, g) for a, b in runs(m2, g['row2_min_w'], g['run_gap'])}
    return sorted(keys), occluded


def bubble_lifetimes(times, keysets, occluded=None):
    """Each bubble from the first frame showing it to the first frame without it: dicts key, start_ms,
    life_ms, frames, occluded, sorted by start. A bubble still showing in the last frame has no end and is
    left out. occluded (a set of keys per frame, bubble_scan's) marks a bubble whose end frame, or the frame
    before its start, could not see its key: its lifetime is only a bound and stays out of the class stats."""
    occluded = occluded or [()] * len(times)
    open_, out = {}, []
    for i, (t, keys) in enumerate(zip(times, keysets)):
        for k in keys:
            open_.setdefault(k, i)
        for k in [k for k in open_ if k not in keys]:
            i0 = open_.pop(k)
            hidden = k in occluded[i] or (i0 > 0 and k in occluded[i0 - 1])
            out.append({'key': k, 'start_ms': times[i0] * 1000, 'life_ms': (t - times[i0]) * 1000, 'frames': i - i0,
                        'occluded': hidden})
    out.sort(key=lambda b: (b['start_ms'], b['key']))
    return out


def stats(values):
    """median, min, max, n of a list (None for an empty one)."""
    vs = [v for v in values if v is not None]
    if not vs:
        return None
    return {'median': statistics.median(vs), 'min': min(vs), 'max': max(vs), 'n': len(vs)}


# rec_typing -----------------------------------------------------------------------------------------

def scripted_taps(recipe='rec_typing', **params):
    """The recipe's taps from touchscript: dicts down_ms, up_ms, key (a letter, 'space', 'del', ...), in
    DOWN order, on the uinput clock (ms from the device's registration)."""
    s = TS.build(recipe, **params)
    by_xy = {}
    for name, xy in TS.KEYS.items():
        by_xy.setdefault(xy, name)
    taps = []
    for c in s.contacts:
        t0, _, x, y = c.actions[0]
        taps.append({'down_ms': t0, 'up_ms': c.actions[-1][0], 'key': by_xy.get((x, y), f'{x},{y}')})
    taps.sort(key=lambda t: t['down_ms'])
    return taps


def classify_letters(taps):
    """Each letter tap's position class: 'repeat' when the next tap is the same key (its bubble merges with
    the next one's), 'burst-final' for the last tap of the scene ('d' of world), 'word-final' when a space
    or Delete follows (the last letter of each word, the last 'o' of helo), else 'mid-word'. Returns the
    letter taps (copies) with 'cls' and their index among all taps."""
    out = []
    for i, t in enumerate(taps):
        if len(t['key']) != 1:
            continue
        nxt = taps[i + 1]['key'] if i + 1 < len(taps) else None
        if nxt == t['key']:
            cls = 'repeat'
        elif nxt is None:
            cls = 'burst-final'
        elif nxt in ('space', 'del'):
            cls = 'word-final'
        else:
            cls = 'mid-word'
        out.append(dict(t, cls=cls, index=i))
    return out


def _match(bubbles, letters, offset, tol):
    used, pairs = set(), []
    for b in bubbles:
        best = None
        for j, L in enumerate(letters):
            if j in used or L['key'] != b['key']:
                continue
            err = abs(b['start_ms'] - (L['down_ms'] + offset))
            if err <= tol and (best is None or err < best[0]):
                best = (err, j)
        if best is not None:
            used.add(best[1])
            pairs.append((b, letters[best[1]], best[0]))
    return pairs


def align_bubbles(bubbles, letters, tol_ms=60):
    """Lines the detected bubbles up with the scripted letter taps: the clock offset (recording ms minus
    script ms, display latency included) that matches the most bubbles to a tap of the same key within
    tol_ms, then refined to the median residual. Returns (offset_ms, [(bubble, letter)])."""
    best = None
    for b in bubbles:
        for L in letters:
            if L['key'] != b['key']:
                continue
            off = b['start_ms'] - L['down_ms']
            pairs = _match(bubbles, letters, off, tol_ms)
            score = (len(pairs), -sum(e for _, _, e in pairs))
            if best is None or score > best[0]:
                best = (score, off)
    if best is None:
        return None, []
    off = best[1]
    pairs = _match(bubbles, letters, off, tol_ms)
    if pairs:
        off = statistics.median(b['start_ms'] - L['down_ms'] for b, L, _ in pairs)
        pairs = _match(bubbles, letters, off, tol_ms)
    return off, [(b, L) for b, L, _ in pairs]


def align_in_order(bubbles, letters):
    """The fallback when the recording is not on the scripted clock (an `input`-driven capture, whose taps
    come in bursts): the longest in-order match of bubble keys to scripted letters (LCS). Bubbles that
    start in the same frame are put in the order the script types them first. Returns [(bubble, letter)]."""
    seq, p, i = [], 0, 0
    while i < len(bubbles):
        j = i
        while j < len(bubbles) and bubbles[j]['start_ms'] == bubbles[i]['start_ms']:
            j += 1
        group = bubbles[i:j]

        def pos(b):
            return next((k for k in range(p, len(letters)) if letters[k]['key'] == b['key']), len(letters))
        group.sort(key=pos)
        found = [pos(b) for b in group if pos(b) < len(letters)]
        if found:
            p = min(found) + len(group)
        seq += group
        i = j
    n, m = len(seq), len(letters)
    L = [[0] * (m + 1) for _ in range(n + 1)]
    for a in range(n - 1, -1, -1):
        for b in range(m - 1, -1, -1):
            L[a][b] = L[a + 1][b + 1] + 1 if seq[a]['key'] == letters[b]['key'] else max(L[a + 1][b], L[a][b + 1])
    pairs, a, b = [], 0, 0
    while a < n and b < m:
        if seq[a]['key'] == letters[b]['key'] and L[a][b] == L[a + 1][b + 1] + 1:
            pairs.append((seq[a], letters[b]))
            a, b = a + 1, b + 1
        elif L[a + 1][b] >= L[a][b + 1]:
            a += 1
        else:
            b += 1
    return pairs


def analyse_typing(fr, hold_ms=TS.TAP_DOWN_MS, g=GEOM, taps=None):
    """rec_typing: bubbles and their lingers by class, first words, space press. One pass over the frames."""
    np = _np()
    taps = scripted_taps('rec_typing') if taps is None else taps
    luma0, rgb0 = fr.luma(0), fr.rgb(0)
    sx, sy = g['space_px']
    ref = rgb0[sy, sx].copy()
    cx0, cy0, cx1, cy1 = g['chip_box']
    keysets, hidden, chip, space = [], [], [], []
    for i in range(len(fr)):
        luma, rgb = fr.luma(i), fr.rgb(i)
        keys, occ = bubble_scan(luma, luma0, g)
        keysets.append(keys)
        hidden.append(occ)
        chip.append(float(np.abs(luma[cy0:cy1, cx0:cx1] - luma0[cy0:cy1, cx0:cx1]).mean()))
        space.append((int(np.abs(rgb[sy, sx] - ref).max()), tuple(int(v) for v in rgb[sy, sx])))
    times = fr.times

    bubbles = bubble_lifetimes(times, keysets, hidden)
    letters = classify_letters(taps)
    offset, pairs = align_bubbles(bubbles, letters)
    mode = 'time'
    if offset is None or not pairs or len(pairs) < 0.6 * min(len(bubbles), len(letters)):
        # Not on the scripted clock: match in order, and place each space between its neighbours' bubbles.
        mode, offset, pairs = 'order', None, align_in_order(bubbles, letters)
        if not pairs:
            mode = 'none'  # no bubbles seen (previews off, another keyboard height, a broken capture)
    matched = {id(b) for b, _ in pairs}
    for b, L in pairs:
        b.update(cls=L['cls'], tap_ms=L['down_ms'], linger_ms=b['life_ms'] - hold_ms)
    classes = {}
    for cls in CLASSES:
        bs = [b for b, L in pairs if L['cls'] == cls and not b['occluded']]
        hid = sum(1 for b, L in pairs if L['cls'] == cls and b['occluded'])
        if bs or hid:
            classes[cls] = {'life': stats([b['life_ms'] for b in bs]), 'linger': stats([b['linger_ms'] for b in bs]),
                            'keys': ''.join(b['key'] for b in bs), 'occluded': hid}

    first_bubble = next((i for i, k in enumerate(keysets) if k), None)
    first_words = None
    if first_bubble is not None:
        first_words = next((i for i in range(first_bubble, len(fr)) if chip[i] > g['chip_diff']), None)
    fw_ms = None if first_words is None else (times[first_words] - times[first_bubble]) * 1000

    pressed = [i for i, (d, _) in enumerate(space) if d > g['space_diff']]
    space_taps = [t for t in taps if t['key'] == 'space']
    before, after = g['space_window_ms']
    starts = {L['index']: b['start_ms'] for b, L in pairs}
    per_tap, owned = [], set()
    for t in space_taps if mode != 'none' else ():  # without bubbles no tap can own a frame: all stray
        if mode == 'time':
            lo, hi = t['down_ms'] + offset - before, t['down_ms'] + offset + after
        else:
            k = taps.index(t)
            lo = max((v for idx, v in starts.items() if idx < k), default=None)
            hi = min((v for idx, v in starts.items() if idx > k), default=None)
            lo = -1e9 if lo is None else lo
            hi = 1e9 if hi is None else hi + 1  # a burst may show the space and the next letter in one frame
        n = 0
        for i in pressed:
            if i not in owned and lo <= times[i] * 1000 < hi:
                n += 1
                owned.add(i)
        per_tap.append(n)
    stray = [{'t': times[i], 'rgb': space[i][1]} for i in pressed if i not in owned]
    return {
        'frames': len(fr),
        'align': mode,
        'offset_ms': offset,
        'scripted_letters': len(letters),
        'bubbles': [dict(b) for b in bubbles],
        'matched': len(pairs),
        'occluded': sum(1 for b, _ in pairs if b['occluded']),
        'unmatched': [b['key'] + '@%.3f' % (b['start_ms'] / 1000) for b in bubbles if id(b) not in matched],
        'classes': classes,
        'first_bubble_s': None if first_bubble is None else times[first_bubble],
        'first_words_s': None if first_words is None else times[first_words],
        'first_words_ms': fw_ms,
        'space': {'rest_rgb': tuple(int(v) for v in ref), 'frames': [times[i] for i in pressed], 'per_tap': per_tap,
                  'median_per_tap': statistics.median(per_tap) if per_tap else None, 'stray': stray,
                  'total': len(pressed)},
    }


# rec_glide ------------------------------------------------------------------------------------------

def three_slots(luma, g=GEOM):
    """Whether the strip shows words in its left and its right slot (a glide's alternatives)."""
    np = _np()
    bg = float(np.median(luma[g['slot_bg_y']]))
    for x0, y0, x1, y1 in (g['slot_left'], g['slot_right']):
        if int((np.abs(luma[y0:y1, x0:x1] - bg) > g['slot_ink']).sum()) < g['slot_min_px']:
            return False
    return True


def trail_runs(sig_col, g=GEOM):
    """Runs of the trail signal in one column: (y_top, height) in screen px."""
    y0 = g['trail_y'][0]
    return [(a + y0, b - a + 1) for a, b in runs(sig_col > g['trail_sig'], g['trail_min_run'], g['run_gap'])]


def width_by_age(samples, bucket_ms):
    """{bucket start ms: {'median', 'min', 'max', 'n'}} of (age_ms, width) samples."""
    by = collections.defaultdict(list)
    for age, w in samples:
        by[int(age // bucket_ms) * bucket_ms].append(w)
    return {k: stats(v) for k, v in sorted(by.items())}


def analyse_glide(fr, g=GEOM, cols=None):
    """rec_glide: strokes (pacing, onset previews), live-word states, trail width by age. One pass."""
    np = _np()
    cols = tuple(cols or g['trail_cols'])
    ty0, ty1 = g['trail_y']
    lx0, ly0, lx1, ly1 = g['live_box']
    half = g['trail_col_half']
    rgb0, luma0 = fr.rgb(0), fr.luma(0)
    br0 = rgb0[ty0:ty1, :, 2] - rgb0[ty0:ty1, :, 0]
    times = fr.times
    per = []
    prev_sig = prev_head = prev_live = last_head = None
    states = []
    tracks = {x: [] for x in cols}
    samples = {x: [] for x in cols}
    for i in range(len(fr)):
        rgb, luma = fr.rgb(i), fr.luma(i)
        reg = rgb[ty0:ty1]
        br = reg[:, :, 2] - reg[:, :, 0]
        sig = br - br0
        mask = sig > g['trail_sig']
        new = 0 if prev_sig is None else int((mask & (prev_sig < g['trail_new_from'])).sum())
        head_mask = (br > g['head_sig']) & (reg[:, :, 2] > g['head_b'])
        head = None
        if prev_head is not None:
            ys, xs = np.nonzero(head_mask & ~prev_head)
            if len(xs) > g['head_new_px']:
                head = last_head = nearest_key(float(xs.mean()), float(ys.mean()) + ty0, g)
        prev_sig, prev_head = sig, head_mask
        live = luma[ly0:ly1, lx0:lx1]
        if prev_live is None or float(np.abs(live - prev_live).mean()) > g['live_diff']:
            # the head: this frame's, else the last one seen (a state often changes a frame after its key)
            states.append({'t': times[i], 'frame': i, 'head': head or last_head, 'head_now': head is not None,
                           'trail_px': int(mask.sum())})
        prev_live = live
        per.append({'trail_px': int(mask.sum()), 'new': new, 'keys': bubble_keys(luma, luma0, g),
                    'slots3': three_slots(luma, g)})
        t_ms = times[i] * 1000
        for x in cols:
            col = sig[:, max(0, x - half):x + half + 1].mean(1)
            kept = []
            for y, h in trail_runs(col, g):
                yc = y + h / 2
                peak = float(col[y - ty0:y - ty0 + h].max())
                near = [tr for tr in tracks[x] if abs(tr['y'] - yc) <= g['trail_track_px'] and not tr.get('used')]
                birth = t_ms
                if near:
                    tr = min(near, key=lambda tr: abs(tr['y'] - yc))
                    tr['used'] = True
                    fresh = (t_ms - tr['birth'] >= g['trail_fresh_min_age_ms']
                             and (h - tr['h'] > g['trail_fresh_grow_px'] or peak - tr['peak'] > g['trail_fresh_rise']))
                    if not fresh:
                        birth = tr['birth']
                kept.append({'y': yc, 'birth': birth, 'h': h, 'peak': peak})
                samples[x].append((t_ms - birth, h))
            tracks[x] = kept

    # strokes: clusters of growth frames
    growth = [i for i in range(1, len(per)) if per[i]['new'] > g['trail_new_px']]
    clusters = []
    for i in growth:
        if clusters and (times[i] - times[clusters[-1][-1]]) * 1000 <= g['stroke_gap_ms']:
            clusters[-1].append(i)
        else:
            clusters.append([i])
    clusters = [c for c in clusters if len(c) >= g['stroke_min_frames']]
    strokes = []
    boundary = 0
    for k, c in enumerate(clusters):
        first, last = c[0], c[-1]
        nxt = clusters[k + 1][0] if k + 1 < len(clusters) else len(per)
        # the alternatives may come in the last growth frame itself (the trail's last bit drawn late)
        slots = next((i for i in range(last, nxt) if per[i]['slots3']), None)
        # the first touch: the earliest frame showing a preview within onset_window_ms before the first
        # trail frame and after the previous stroke (the first trail frame itself when none does)
        touch = first
        for i in range(first - 1, boundary, -1):
            if (times[first] - times[i]) * 1000 > g['onset_window_ms']:
                break
            if per[i]['keys']:
                touch = i
        onset = [i for i in range(touch, first) if per[i]['keys']]
        strokes.append({
            'touch_s': times[touch], 'first_trail_s': times[first], 'last_growth_s': times[last],
            'slots_s': None if slots is None else times[slots],
            'duration_ms': (times[last] - times[first]) * 1000,
            'touch_to_last_ms': (times[last] - times[touch]) * 1000,
            'last_to_slots_ms': None if slots is None else (times[slots] - times[last]) * 1000,
            'onset_previews': len(onset),
            'onset_ms': (times[first] - times[touch]) * 1000,
            'onset_keys': [per[i]['keys'] for i in onset],
        })
        boundary = slots if slots is not None else last
    return {
        'frames': len(fr),
        'strokes': strokes,
        'live_states': states,
        'trail_width': {str(x): {str(k): v for k, v in width_by_age(samples[x], g['age_bucket_ms']).items()} for x in cols},
    }


# rec_accent_cursor ----------------------------------------------------------------------------------

def strip_is_chip(rgb, g=GEOM):
    """The clip chip in the strip: its pixel differs from the strip's background beside it and matches
    the chip's left part."""
    np = _np()
    (cx, cy), (bx, by), (lx, ly) = g['accent_chip_px'], g['accent_bg_px'], g['accent_left_px']
    chip, bg, left = rgb[cy, cx], rgb[by, bx], rgb[ly, lx]
    d = g['accent_px_diff']
    return bool(np.abs(chip - bg).max() > d and np.abs(left - chip).max() < d)


def analyse_accent(fr, g=GEOM):
    """rec_accent_cursor: the last frame where the long-press panel still shows (its region differs from
    the video's last frame), and whether the strip shows the chip or words in it."""
    np = _np()
    x0, y0, x1, y1 = g['panel_box']
    last = fr.rgb(len(fr) - 1)[y0:y1, x0:x1].copy()
    panel = None
    for i in range(len(fr)):
        if float(np.abs(fr.rgb(i)[y0:y1, x0:x1] - last).mean()) > g['panel_diff']:
            panel = i
    if panel is None:
        return {'frames': len(fr), 'panel_last_s': None, 'panel_last_frame': None}
    return {'frames': len(fr), 'panel_last_s': fr.times[panel],
            'panel_last_frame': 'chip' if strip_is_chip(fr.rgb(panel), g) else 'words'}


# contact sheets -------------------------------------------------------------------------------------

def typing_sheet(rows, out, g=GEOM):
    """rows: [(label, Frames, first_bubble_s)]; one row per recording, the strip and keyboard of each
    frame from just before the first bubble through the first word and its space."""
    Image, ImageDraw = _pil()
    sc = g['sheet_scale']
    y0, y1 = g['sheet_y']
    W, H = int(g['size'][0] * sc), int((y1 - y0) * sc)
    cells = []
    for label, fr, fb in rows:
        if fb is None:
            continue
        idx = [i for i, t in enumerate(fr.times) if fb - 0.05 <= t <= fb + 0.8][:g['sheet_max_cells']]
        cells.append((label, fr, idx))
    if not cells:
        return None
    cols = max(len(c[2]) for c in cells)
    S = Image.new('RGB', (max(1, cols) * W + 10, len(cells) * (H + 14)), 'white')
    D = ImageDraw.Draw(S)
    for r, (label, fr, idx) in enumerate(cells):
        y = r * (H + 14)
        for c, i in enumerate(idx):
            S.paste(fr.image(i).crop((0, y0, g['size'][0], y1)).resize((W, H)), (c * W, y + 14))
            D.text((c * W + 2, y), '%s%03d %.3f' % (label + ' ' if c == 0 else '', i + 1, fr.times[i]), fill='red')
    S.save(out)
    return out


def live_words_sheet(rows, out, g=GEOM):
    """rows: [(label, Frames, live_states)]; one cell per distinct centre-strip state with its time and
    the trail's head key (words are not OCRed: the sheet is for eyes)."""
    Image, ImageDraw = _pil()
    x0, y0, x1, y1 = g['live_cell_box']
    W, H, LW = 260, int(round(260 * (y1 - y0) / (x1 - x0))), 150
    maxn = max((len(s) for _, _, s in rows), default=0)
    if not maxn:
        return None
    S = Image.new('RGB', (LW + maxn * W, len(rows) * (H + 14)), 'white')
    D = ImageDraw.Draw(S)
    for r, (label, fr, states) in enumerate(rows):
        y = r * (H + 14)
        D.text((2, y + 12), label[-22:], fill='black')
        for c, st in enumerate(states):
            S.paste(fr.image(st['frame']).crop((x0, y0, x1, y1)).resize((W, H)), (LW + c * W, y + 12))
            D.text((LW + c * W + 2, y), '%.3f %s' % (st['t'], st['head'] or '-'), fill='red')
    S.save(out)
    return out


# report ---------------------------------------------------------------------------------------------

def _f(v, fmt='%.0f'):
    return '-' if v is None else fmt % v


def _st(s):
    return '-' if not s else '%.0f [%.0f..%.0f] n%d' % (s['median'], s['min'], s['max'], s['n'])


def _table(title, rows, recs):
    """rows: [(label, fn(result) -> str)]; recs: {(kb, theme): result}."""
    cols = [(kb, th) for th in THEMES for kb in KBS]
    w = 24
    out = [title, ' ' * 30 + ''.join(('%s %s' % (kb, th)).ljust(w) for kb, th in cols)]
    for label, fn in rows:
        cells = []
        for c in cols:
            r = recs.get(c)
            cells.append(('n/a' if r is None else fn(r)).ljust(w))
        out.append(label.ljust(30) + ''.join(cells))
    return out


def _pooled(recs, kb, fn):
    vs = []
    for th in THEMES:
        r = recs.get((kb, th))
        if r is not None:
            vs += fn(r)
    return statistics.median(vs) if vs else None


def verdicts(results):
    """The decision lines: LINGER, FIRST WORDS, SPACE PRESS, STROKE, ACCENT CLOSE."""
    lines = []
    ty = results.get('rec_typing', {})
    if ty:
        def lingers(cls):
            return lambda r: [b['linger_ms'] for b in r['bubbles'] if b.get('cls') == cls and not b.get('occluded')]
        X, Y = _pooled(ty, 'gboard', lingers('mid-word')), _pooled(ty, 'frog', lingers('mid-word'))
        if X is not None and Y is not None:
            act = ('set PreviewTiming.LINGER_MS to %.0f' % X) if abs(X - Y) > FRAME_MS else 'keep PreviewTiming.LINGER_MS'
            lines.append('LINGER: Gboard mid-word %.0f ms, Frog %.0f ms -> set PreviewTiming.LINGER_MS to %.0f '
                         'when |X-Y| > %d: %s' % (X, Y, X, FRAME_MS, act))
            for cls in ('word-final', 'burst-final'):
                Z = _pooled(ty, 'gboard', lingers(cls))
                if Z is not None and abs(Z - X) > FRAME_MS:
                    lines.append('LINGER: position rule: Gboard %s %.0f ms vs mid-word %.0f ms' % (cls, Z, X))
        for th in THEMES:
            G, F = ty.get(('gboard', th)), ty.get(('frog', th))
            if not G or not F:
                continue
            X, Y = G['first_words_ms'], F['first_words_ms']
            if X is not None and Y is not None:
                lines.append('FIRST WORDS (%s): Gboard %.0f, Frog %.0f (gate: Y <= X + %d): %s'
                             % (th, X, Y, FRAME_MS, 'pass' if Y <= X + FRAME_MS else 'FAIL'))
            gs, fs = G['space']['median_per_tap'], F['space']['median_per_tap']
            if gs is not None and fs is not None:
                bad = fs - gs >= 1 or gs - fs >= 1
                lines.append('SPACE PRESS (%s): Gboard %g frames/tap, Frog %g (gate: within 1 frame per tap): %s; '
                             'stray pressed frames Gboard %d, Frog %d'
                             % (th, gs, fs, 'FAIL' if bad else 'pass', len(G['space']['stray']), len(F['space']['stray'])))
    gl = results.get('rec_glide', {})
    for th in THEMES:
        parts, ok = [], True
        for kb in KBS:
            r = gl.get((kb, th))
            if not r:
                continue
            ds = [s['duration_ms'] for s in r['strokes']]
            ok &= bool(ds) and all(abs(d - STROKE_MS) <= FRAME_MS for d in ds)
            touch = ' '.join('%.0f' % s['touch_to_last_ms'] for s in r['strokes'] if 'touch_to_last_ms' in s)
            parts.append('%s %s%s' % (kb.capitalize(), ' '.join('%.0f' % d for d in ds) or 'none',
                                      ' (from the touch %s)' % touch if touch else ''))
        if parts:
            lines.append('STROKE (%s): %s ms first trail -> last growth (gate: %d +- %d): %s'
                         % (th, ', '.join(parts), STROKE_MS, FRAME_MS, 'pass' if ok else 'FAIL'))
    ac = results.get('rec_accent_cursor', {})
    for th in THEMES:
        G, F = ac.get(('gboard', th)), ac.get(('frog', th))
        if G and F:
            a, b = G['panel_last_frame'], F['panel_last_frame']
            lines.append('ACCENT CLOSE (%s): panel-last-frame Gboard %s, Frog %s: %s' % (th, a, b, 'same' if a == b else 'DIFFER'))
    return lines


def report(results):
    out = []
    ty = results.get('rec_typing')
    if ty:
        rows = [('frames', lambda r: str(r['frames'])),
                ('bubbles matched/scripted', lambda r: '%d/%d (+%d, %d occl)' % (r['matched'], r['scripted_letters'],
                                                                                len(r['unmatched']), r.get('occluded', 0))),
                ('aligned by / clock offset ms', lambda r: '%s %s' % (r['align'], _f(r['offset_ms'])))]
        for cls in CLASSES:
            rows.append(('life %s' % cls, lambda r, c=cls: _st(r['classes'].get(c, {}).get('life'))))
            rows.append(('  linger %s' % cls, lambda r, c=cls: _st(r['classes'].get(c, {}).get('linger'))))
        rows += [('first bubble s', lambda r: _f(r['first_bubble_s'], '%.3f')),
                 ('first words s', lambda r: _f(r['first_words_s'], '%.3f')),
                 ('first words ms', lambda r: _f(r['first_words_ms'])),
                 ('space frames per tap', lambda r: ' '.join(map(str, r['space']['per_tap'])) or '-'),
                 ('space stray frames', lambda r: ' '.join('%.3f' % s['t'] for s in r['space']['stray']) or '0')]
        out += _table('rec_typing (lifetimes ms: median [min..max] n; linger = life - hold)', rows, ty) + ['']
    gl = results.get('rec_glide')
    if gl:
        rows = [('frames', lambda r: str(r['frames'])), ('strokes', lambda r: str(len(r['strokes'])))]
        for k in range(max(len(r['strokes']) for r in gl.values())):
            def s(r, k=k):
                return r['strokes'][k] if k < len(r['strokes']) else None
            rows += [
                ('stroke %d touch/trail s' % (k + 1), lambda r, s=s: '-' if not s(r) else '%.3f/%.3f' % (s(r)['touch_s'], s(r)['first_trail_s'])),
                ('  trail -> last growth ms', lambda r, s=s: '-' if not s(r) else '%.0f' % s(r)['duration_ms']),
                ('  touch -> last growth ms', lambda r, s=s: '-' if not s(r) else '%.0f' % s(r)['touch_to_last_ms']),
                ('  last growth -> 3 slots ms', lambda r, s=s: '-' if not s(r) else _f(s(r)['last_to_slots_ms'])),
                ('  onset previews', lambda r, s=s: '-' if not s(r) else '%d %s' % (s(r)['onset_previews'], ''.join(''.join(k) for k in s(r)['onset_keys']))),
            ]
        rows.append(('live-word states', lambda r: str(len(r['live_states']))))
        rows.append(('  head keys', lambda r: ''.join(st['head'] or '.' for st in r['live_states'])[:22]))
        out += _table('rec_glide', rows, gl) + ['']
        cols = sorted({x for r in gl.values() for x in r['trail_width']}, key=int)
        for th in THEMES:
            for x in cols:
                G = (gl.get(('gboard', th)) or {}).get('trail_width', {}).get(x, {})
                F = (gl.get(('frog', th)) or {}).get('trail_width', {}).get(x, {})
                if not G and not F:
                    continue
                out.append('trail width by age, x=%s, %s (px: median [min..max] n)' % (x, th))
                out.append('  age ms'.ljust(12) + 'Gboard'.ljust(26) + 'Frog')
                for b in sorted(set(G) | set(F), key=int):
                    out.append(('  %s' % b).ljust(12) + _st(G.get(b)).ljust(26) + _st(F.get(b)))
                out.append('')
    ac = results.get('rec_accent_cursor')
    if ac:
        out += _table('rec_accent_cursor', [
            ('panel last frame s', lambda r: _f(r['panel_last_s'], '%.3f')),
            ('panel-last-frame', lambda r: r['panel_last_frame'] or '-')], ac) + ['']
    out += verdicts(results)
    return '\n'.join(out)


def _json_ready(results):
    return {scene: {'%s__%s' % k: v for k, v in recs.items()} for scene, recs in results.items()}


def find_tool(name, given):
    found = given or shutil.which(name)
    if not found:
        for d in ('/opt/homebrew/bin', '/usr/local/bin'):
            if os.path.exists(os.path.join(d, name)):
                return os.path.join(d, name)
        raise SystemExit(f'{name} not found: put it on PATH or pass --{name}')
    return found


def main(argv=None):
    ap = argparse.ArgumentParser(description='Measure Gboard and Frog recordings (rec_typing, rec_glide, rec_accent_cursor).')
    ap.add_argument('capdir', help='folder with <scene>__<gboard|frog>__<light|dark>.mp4')
    ap.add_argument('--scenes', default=','.join(SCENES), help='comma-separated (default: %(default)s)')
    ap.add_argument('--out', help='output folder (default CAPDIR/metrics)')
    ap.add_argument('--hold-ms', type=float, default=TS.TAP_DOWN_MS, help='tap DOWN to UP, ms (default %(default)s)')
    ap.add_argument('--trail-cols', default=','.join(map(str, GEOM['trail_cols'])), help='trail width columns, px (default %(default)s)')
    ap.add_argument('--json', action='store_true', help='print metrics.json instead of the table')
    ap.add_argument('--ffmpeg', help='ffmpeg binary (default: on PATH)')
    ap.add_argument('--ffprobe', help='ffprobe binary (default: on PATH)')
    a = ap.parse_args(argv)
    scenes = [s for s in a.scenes.split(',') if s]
    bad = [s for s in scenes if s not in SCENES]
    if bad:
        ap.error('unknown scene(s) %s (have: %s)' % (', '.join(bad), ', '.join(SCENES)))
    cols = [int(v) for v in a.trail_cols.split(',') if v]
    out = a.out or os.path.join(a.capdir, 'metrics')
    os.makedirs(out, exist_ok=True)
    vids = {}
    for n in sorted(os.listdir(a.capdir)):
        m = NAME_RE.match(n)
        if m and m['scene'] in scenes:
            vids[(m['scene'], m['kb'], m['theme'])] = os.path.join(a.capdir, n)
    if not vids:
        ap.error('no recordings of %s in %s' % (', '.join(scenes), a.capdir))
    _np(), _pil()  # before any extraction
    ffmpeg, ffprobe = find_tool('ffmpeg', a.ffmpeg), find_tool('ffprobe', a.ffprobe)
    results, frames = {}, {}
    for (scene, kb, th), path in vids.items():
        d = extract(path, os.path.join(out, 'frames', '%s__%s__%s' % (scene, kb, th)), ffmpeg, ffprobe)
        fr = Frames.from_dir(d, name='%s %s %s' % (scene, kb, th))
        frames[(scene, kb, th)] = fr
        fn = {'rec_typing': lambda f: analyse_typing(f, a.hold_ms),
              'rec_glide': lambda f: analyse_glide(f, cols=cols),
              'rec_accent_cursor': analyse_accent}[scene]
        results.setdefault(scene, {})[(kb, th)] = fn(fr)
    order = [(kb, th) for th in THEMES for kb in KBS]
    if 'rec_typing' in results:
        rows = [('%s %s' % k, frames[('rec_typing',) + k], results['rec_typing'][k]['first_bubble_s'])
                for k in order if k in results['rec_typing']]
        typing_sheet(rows, os.path.join(out, 'typing_first_word.png'))
    if 'rec_glide' in results:
        rows = [('%s %s' % k, frames[('rec_glide',) + k], results['rec_glide'][k]['live_states'])
                for k in order if k in results['rec_glide']]
        live_words_sheet(rows, os.path.join(out, 'glide_live_words.png'))
    data = dict(_json_ready(results), verdicts=verdicts(results), hold_ms=a.hold_ms, geometry=GEOM)
    with open(os.path.join(out, 'metrics.json'), 'w') as f:
        json.dump(data, f, indent=1, default=list)
    text = report(results)
    with open(os.path.join(out, 'metrics.txt'), 'w') as f:
        f.write(text + '\n')
    print(json.dumps(data, indent=1, default=list) if a.json else text)
    return 0


if __name__ == '__main__':
    sys.exit(main())
