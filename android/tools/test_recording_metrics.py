"""Tests for recording_metrics.py and strip_trace.py on synthetic recordings and logs written here.
Run: python3 -m unittest discover -s android/tools -p 'test_*.py'

The recording tests need Pillow and numpy and are skipped without them; strip_trace's need neither.
Frames are drawn at the capture's full 1080 x 2412 with the tool's own GEOM, variable frame rate like
screenrecord's (a frame only when something changes), so the tool sees what it sees on a device.

Optional smoke checks on real frames (never committed): run recording_metrics.py once on a capture, then
RECORDING_METRICS_R17C=OUTDIR/frames python3 -m unittest discover -s android/tools -p 'test_recording_metrics.py'
checks the r17c numbers the planners measured by hand; RECORDING_METRICS_R21C=OUTDIR/frames (and
RECORDING_METRICS_R21C_CAP=CAPDIR for the autofill still) the r21c ones of the round-22 sections."""
import io
import os
import sys
import tempfile
import unittest

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import recording_metrics as M  # noqa: E402
import strip_trace as S  # noqa: E402

try:
    import numpy  # noqa: F401
    from PIL import Image, ImageDraw
    HAVE_IMAGING = hasattr(Image, 'new')  # not test_keyboard_capture's stand-in for a missing Pillow
except ImportError:
    HAVE_IMAGING = False

needs_imaging = unittest.skipUnless(HAVE_IMAGING, 'needs Pillow and numpy (pip install pillow numpy)')

G = M.GEOM
W, H = G['size']
BASE = (240, 240, 240)
BUBBLE = (90, 90, 90)
SPACE_REST, SPACE_DOWN = (253, 253, 253), (222, 224, 230)
SPACE_BOX = (400, 2170, 650, 2230)
DEL_REST, DEL_DOWN = (215, 223, 244), (242, 250, 255)
DEL_BOX = (920, 2040, 970, 2090)
CHIP = (210, 210, 225)
TRAIL = (150, 170, 250)  # B - R = 100: the trail signal; B > 150: the head mask too
INK = (40, 40, 40)


def key_x(c):
    return M.key_centres(G)[c][0]


def draw_bubble(d, c):
    """A preview bubble over key c: a row-1 bubble reaches above the strip, a row-2 one crosses its edge."""
    x = key_x(c)
    row = 1 if c in G['rows'][1][0] else 2
    d.rectangle((x - 50, 1480, x + 49, 1600) if row == 1 else (x - 50, 1620, x + 49, 1700), fill=BUBBLE)


def frame(state):
    """One screen: bubbles, chip or words in the strip, the space bar, a trail, live words, slots, panel."""
    im = Image.new('RGB', (W, H), BASE)
    d = ImageDraw.Draw(im)
    d.rectangle(SPACE_BOX, fill=SPACE_DOWN if state.get('space') else SPACE_REST)
    d.rectangle(DEL_BOX, fill=DEL_DOWN if state.get('del') else DEL_REST)
    for box, colour in state.get('rects', ()):
        d.rectangle(box, fill=colour)
    x0, y0, x1, y1 = G['chip_box']
    if state.get('words'):
        d.rectangle((x0 + 40, y0 + 10, x1 - 40, y1 - 10), fill=INK)
    for c in state.get('bubbles', ()):
        draw_bubble(d, c)
    for x, w in state.get('trail', ()):
        if w > 0:
            d.rectangle((x, 1800 - w // 2, x + 3, 1800 - w // 2 + w - 1), fill=TRAIL)
    for w, sig in state.get('bands', ()):  # trail across x 560-640 at y 1800, w px tall, B - R = sig
        if w > 0:
            d.rectangle((560, 1800 - w // 2, 640, 1800 - w // 2 + w - 1), fill=(150, 170, 150 + sig))
    if state.get('flicker') is not None:
        d.rectangle((200, 1900, 259, 1909), fill=state['flicker'])
    if state.get('live') is not None:
        w = 40 + 30 * state['live']
        d.rectangle((540 - w // 2, 1565, 540 + w // 2, 1595), fill=INK)
    if state.get('slots'):
        for bx0, by0, bx1, by1 in (G['slot_left'], G['slot_right']):
            d.rectangle((bx0 + 40, by0 + 15, bx1 - 40, by1 - 15), fill=state.get('slots_ink', INK))
    if state.get('panel'):
        px0, py0, px1, py1 = G['panel_box']
        d.rectangle((px0, py0, px1 - 1, py1 - 1), fill=(60, 60, 70))
    if state.get('strip_chip') is not None:
        y = G['accent_chip_px'][1]
        if state['strip_chip']:
            d.rectangle((560, y - 30, 720, y + 30), fill=CHIP)  # covers (600, y) and (705, y), not (745, y)
        else:
            d.rectangle((480, y + 8, 600, y + 30), fill=INK)  # words: (705, y) is the strip's background
    return im


def vfr(state_at, times):
    """Frames only where the state changes (screenrecord's variable frame rate), times in s."""
    out_t, out_im, prev = [], [], None
    for t in times:
        st = state_at(t)
        if prev is None or st != prev:
            out_t.append(t)
            out_im.append(frame(st))
            prev = st
    return M.Frames(out_t, images=out_im, name='synthetic')


def grid(end_s, step):
    return [round(k * step, 6) for k in range(int(end_s / step) + 1)]


# rec_typing --------------------------------------------------------------------------------------------

TAPS = [{'down_ms': 1000, 'up_ms': 1040, 'key': 'h'},  # mid-word, row 2
        {'down_ms': 1100, 'up_ms': 1140, 'key': 'e'},  # word-final, row 1
        {'down_ms': 1350, 'up_ms': 1390, 'key': 'space'},
        {'down_ms': 1450, 'up_ms': 1490, 'key': 'del'},
        {'down_ms': 1570, 'up_ms': 1610, 'key': 'del'},
        {'down_ms': 1700, 'up_ms': 1740, 'key': 'w'}]  # burst-final, row 1
OFFSET_MS = -500  # the recording's clock minus the script's
LATENCY_MS = 17  # touch to screen
LINGER_MS = 60


def typing_state(t):
    ms = t * 1000
    st = {'bubbles': [], 'space': False, 'del': False, 'words': ms >= 650}
    for k, tap in enumerate(TAPS):
        on = tap['down_ms'] + OFFSET_MS + LATENCY_MS
        if tap['key'] == 'space':
            st['space'] |= on <= ms < tap['up_ms'] + OFFSET_MS + LATENCY_MS
        elif tap['key'] == 'del':
            # the first Delete's press lingers 40 ms past its lift in a second frame, the second's not
            if on <= ms < tap['up_ms'] + OFFSET_MS + LATENCY_MS + (40 if k == 3 else 0):
                st['del'] = 1 if ms < tap['up_ms'] + OFFSET_MS + LATENCY_MS else 2
        elif on <= ms < tap['up_ms'] + OFFSET_MS + LATENCY_MS + LINGER_MS:
            st['bubbles'].append(tap['key'])
    if 1300 <= ms < 1320:  # a pressed frame no space tap explains
        st['space'] = True
    st['bubbles'] = sorted(st['bubbles'])
    return st


@needs_imaging
class TypingTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.fr = vfr(typing_state, grid(1.6, 1 / 60))
        cls.r = M.analyse_typing(cls.fr, hold_ms=40, taps=TAPS)

    def test_bubble_keys_map_band_runs_to_keys(self):
        st = {'bubbles': ['q', 'l']}
        luma = M._np().asarray(frame(st).convert('L'), dtype='int16')
        luma0 = M._np().asarray(frame({}).convert('L'), dtype='int16')
        self.assertEqual(M.bubble_keys(luma, luma0), ['l', 'q'])

    def test_lifetimes_and_linger_by_class(self):
        r = self.r
        self.assertEqual(r['align'], 'time')
        self.assertEqual(r['matched'], 3)
        self.assertAlmostEqual(r['offset_ms'], OFFSET_MS + LATENCY_MS, delta=M.FRAME_MS)
        for cls, key in (('mid-word', 'h'), ('word-final', 'e'), ('burst-final', 'w')):
            c = r['classes'][cls]
            self.assertEqual(c['keys'], key)
            self.assertAlmostEqual(c['life']['median'], 40 + LINGER_MS, delta=M.FRAME_MS)
            self.assertAlmostEqual(c['linger']['median'], LINGER_MS, delta=M.FRAME_MS)

    def test_first_words_from_first_bubble_to_chip_change(self):
        first_bubble = (1000 + OFFSET_MS + LATENCY_MS) / 1000
        self.assertAlmostEqual(self.r['first_bubble_s'], first_bubble, delta=1 / 60)
        self.assertAlmostEqual(self.r['first_words_ms'], 650 - first_bubble * 1000, delta=M.FRAME_MS)

    def test_space_frames_per_tap_and_stray(self):
        sp = self.r['space']
        self.assertEqual(sp['rest_rgb'], SPACE_REST)
        self.assertEqual(sp['per_tap'], [1])
        self.assertEqual(len(sp['stray']), 1)
        self.assertAlmostEqual(sp['stray'][0]['t'], 1.3, delta=1 / 60)
        self.assertEqual(sp['stray'][0]['rgb'], SPACE_DOWN)

    def test_space_pressed_ms_per_tap(self):
        sp = self.r['space']
        self.assertEqual(len(sp['span_ms']), 1)
        self.assertAlmostEqual(sp['span_ms'][0], 40, delta=M.FRAME_MS)  # pressed for the 40 ms tap
        self.assertAlmostEqual(sp['mean_span_ms'], sp['span_ms'][0])

    def test_field_changes_and_the_first_bubble_clock(self):
        self.assertAlmostEqual(self.r['first_offset_ms'], OFFSET_MS + LATENCY_MS, delta=M.FRAME_MS)
        self.assertEqual(self.r['field_changes'], [])  # no text drawn

    def test_delete_frames_per_tap(self):
        # the first Delete shows pressed in two frames, the second in one; 120 ms apart, so the taps
        # share the frames at the midpoint of their DOWNs
        dl = self.r['del']
        self.assertEqual(dl['rest_rgb'], DEL_REST)
        self.assertEqual(dl['per_tap'], [2, 1])
        self.assertAlmostEqual(dl['mean_per_tap'], 1.5)
        self.assertEqual(dl['stray'], [])
        self.assertAlmostEqual(self.r['space']['mean_per_tap'], 1.0)

    def test_press_frames_split_at_the_midpoint_of_the_downs(self):
        # Delete taps 120 ms apart; on the preview clock (offset 900) their DOWNs show at 1000, 1120,
        # 1240. The second press shows 30 ms early (no preview latency): still the second tap's, as is the
        # third tap's frame 50 ms late.
        taps = [{'down_ms': d} for d in (100, 220, 340)]
        times = [t / 1000 for t in (1005, 1022, 1090, 1107, 1290, 1500)]
        per_tap, stray = M.press_per_tap(times, list(range(6)), taps, 'time', 900, (50, 200))
        self.assertEqual(per_tap, [2, 2, 1])
        self.assertEqual(stray, [5])

    def test_one_bubble_at_a_time(self):
        st = self.r['stacking']
        self.assertEqual((st['ge2'], st['ge3'], st['runs'], st['longest_frames']), (0, 0, [], 0))

    def test_classes_of_the_rec_typing_script(self):
        letters = M.classify_letters(M.scripted_taps('rec_typing'))
        text = ''.join(L['key'] for L in letters)
        self.assertEqual(text, 'hellohowareyoutehheloworld')
        cls = {L['index']: L['cls'] for L in letters}
        by = [(L['key'], L['cls']) for L in letters]
        self.assertEqual(by[2], ('l', 'repeat'))  # hel|lo: the first l's bubble runs into the second's
        self.assertEqual(by[4], ('o', 'word-final'))
        self.assertEqual(by[20], ('o', 'word-final'))  # the last 'o' of helo, before the Deletes
        self.assertEqual(by[-1], ('d', 'burst-final'))
        self.assertEqual(sum(1 for c in cls.values() if c == 'word-final'), 6)
        self.assertEqual(sum(1 for t in M.scripted_taps('rec_typing') if t['key'] == 'space'), 5)

    def test_row2_bubble_hidden_by_a_row1_bubble_is_occluded(self):
        # l (x 972) still shows when o (x 918) comes up: o's masked columns leave too little of l to see,
        # so l's lifetime is cut short; it is flagged and kept out of the class stats.
        taps = [{'down_ms': 1000, 'up_ms': 1040, 'key': 'h'}, {'down_ms': 1100, 'up_ms': 1140, 'key': 'l'},
                {'down_ms': 1200, 'up_ms': 1240, 'key': 'o'}]

        def state(t):
            ms = t * 1000
            return {'bubbles': sorted(tp['key'] for tp in taps if tp['down_ms'] <= ms < tp['up_ms'] + 80)}
        r = M.analyse_typing(vfr(state, grid(1.6, 1 / 60)), hold_ms=40, taps=taps)
        self.assertEqual(r['align'], 'time')
        self.assertEqual(r['matched'], 3)
        self.assertEqual(r['occluded'], 1)
        b = next(b for b in r['bubbles'] if b['key'] == 'l')
        self.assertTrue(b['occluded'])
        self.assertLess(b['life_ms'], 100)  # truly 120, seen until o comes up
        self.assertEqual(r['classes']['mid-word']['keys'], 'h')
        self.assertEqual(r['classes']['mid-word']['occluded'], 1)
        self.assertAlmostEqual(r['classes']['mid-word']['life']['median'], 120, delta=M.FRAME_MS)
        res = {'rec_typing': {(kb, 'light'): r for kb in M.KBS}}
        h = r['classes']['mid-word']['linger']['median']
        self.assertIn('mid-word Gboard %.0f,' % h, M.verdicts(res)[0])  # h's linger only, not l's

    def test_no_bubbles_reports_instead_of_raising(self):
        def state(t):
            return {'space': 0.1 <= t < 0.12}
        r = M.analyse_typing(vfr(state, grid(0.3, 1 / 60)), hold_ms=40, taps=TAPS)
        self.assertEqual(r['align'], 'none')
        self.assertEqual((r['matched'], r['bubbles'], r['classes']), (0, [], {}))
        self.assertIsNone(r['first_words_ms'])
        self.assertEqual(r['space']['per_tap'], [])
        self.assertIsNone(r['space']['median_per_tap'])
        self.assertEqual(len(r['space']['stray']), 1)
        res = {'rec_typing': {(kb, th): r for kb in M.KBS for th in M.THEMES}}
        self.assertIn('rec_typing', M.report(res))

    def test_no_ll_gap_off_the_scripted_clock(self):
        # an input-paced burst: the bubbles do not keep the script's 200 ms pitch, so the letters are matched in
        # order and LL GAP, which needs the scripted clock, is left out
        taps = [{'down_ms': 200 * i, 'up_ms': 200 * i + 40, 'key': c} for i, c in enumerate('hello')]
        shown = [('h', 1000, 1050), ('e', 1060, 1110), ('l', 1120, 1200), ('o', 1210, 1260)]

        def state(t):
            ms = t * 1000
            return {'bubbles': sorted(k for k, a, b in shown if a <= ms < b)}
        r = M.analyse_typing(vfr(state, grid(1.6, 1 / 60)), hold_ms=40, taps=taps)
        self.assertEqual(r['align'], 'order')
        self.assertIsNone(r['ll_gap'])

    def test_in_order_fallback_for_bursts(self):
        letters = M.classify_letters([{'down_ms': 100 * i, 'up_ms': 100 * i + 40, 'key': c} for i, c in enumerate('hello')])
        bubbles = [{'key': 'e', 'start_ms': 100.0}, {'key': 'h', 'start_ms': 100.0},
                   {'key': 'l', 'start_ms': 150.0}, {'key': 'o', 'start_ms': 200.0}]
        pairs = M.align_in_order(bubbles, letters)
        self.assertEqual([(b['key'], L['index']) for b, L in pairs], [('h', 0), ('e', 1), ('l', 2), ('o', 4)])


class VerdictTest(unittest.TestCase):
    @staticmethod
    def typing(mid, final, fw, per_tap, del_per_tap=(), ge2=0):
        bubbles = [{'linger_ms': v, 'cls': 'mid-word'} for v in mid] + [{'linger_ms': v, 'cls': 'word-final'} for v in final]
        return {'bubbles': bubbles, 'first_words_ms': fw,
                'space': {'per_tap': list(per_tap), 'stray': []},
                'del': {'per_tap': list(del_per_tap), 'stray': []},
                'stacking': {'ge2': ge2, 'ge3': 0, 'longest_frames': min(ge2, 1)}}

    def test_linger_per_class_and_the_config_that_fits_both(self):
        res = {'rec_typing': {('gboard', 'light'): self.typing([60, 62], [36], 90, [1, 2], [2, 2]),
                              ('frog', 'light'): self.typing([90, 92], [40], 110, [1, 1], [1, 1], ge2=3)}}
        v = M.verdicts(res)
        self.assertIn("LINGER (light): mid-word Gboard 61, Frog 91; word-final Gboard 36, Frog 40 ms "
                      "(gate: each class within 17 ms of Gboard's): FAIL", v)
        # on-screen linger = config: 48.5 sits 12.5 from both of Gboard's classes
        self.assertIn('LINGER CONFIG: Gboard mid-word 61, word-final 36 ms (both themes), Frog now mid-word 91, '
                      'word-final 40; on-screen linger = PreviewTiming.LINGER_MS, so 48 ms fits best (larger class error 12 ms)', v)
        self.assertIn("FIRST WORDS (light): Gboard 90, Frog 110 (gate: within 17 ms of Gboard's): FAIL", v)
        self.assertIn('SPACE PRESS (light): Gboard 1.5 frames/tap, Frog 1.0 (gate: within 0.3): FAIL; '
                      'stray pressed frames Gboard 0, Frog 0', v)
        self.assertIn('DELETE PRESS (both): Gboard 2.0 frames/tap, Frog 1.0 (gate: within 0.4): FAIL; '
                      'stray pressed frames Gboard 0, Frog 0', v)
        self.assertIn('STACKING typing (light): frames with >= 2 bubbles Gboard 0, Frog 3 (gate: Frog 0): FAIL', v)

    def test_linger_classes_too_far_apart_for_one_value(self):
        res = {'rec_typing': {(kb, 'dark'): self.typing([100], [40], 90, [1]) for kb in M.KBS}}
        line = next(l for l in M.verdicts(res) if l.startswith('LINGER CONFIG'))
        self.assertIn('so 70 ms fits best (larger class error 30 ms; no single value passes', line)

    def test_within_the_gates(self):
        res = {'rec_typing': {('gboard', 'dark'): self.typing([70], [45], 100, [1, 2], [2, 2]),
                              ('frog', 'dark'): self.typing([80], [50], 117, [1, 1, 2, 2], [2, 1, 2, 2])},
               'rec_rollover': {('gboard', 'dark'): {'stacking': {'ge2': 8, 'ge3': 0, 'longest_frames': 1}},
                                ('frog', 'dark'): {'stacking': {'ge2': 5, 'ge3': 0, 'longest_frames': 1}}},
               'rec_glide': {('gboard', 'dark'): {'strokes': [{'duration_ms': 690}, {'duration_ms': 717}]},
                             ('frog', 'dark'): {'strokes': [{'duration_ms': 700}, {'duration_ms': 683}]}},
               'rec_accent_cursor': {('gboard', 'dark'): {'panel_last_frame': 'words'},
                                     ('frog', 'dark'): {'panel_last_frame': 'words'}}}
        v = M.verdicts(res)
        self.assertTrue(v[0].startswith('LINGER (dark)') and v[0].endswith('pass'), v[0])
        self.assertIn("FIRST WORDS (dark): Gboard 100, Frog 117 (gate: within 17 ms of Gboard's): pass", v)
        self.assertTrue(any(l.startswith('SPACE PRESS (dark): Gboard 1.5 frames/tap, Frog 1.5') and 'pass' in l for l in v))
        self.assertTrue(any(l.startswith('DELETE PRESS (dark): Gboard 2.0 frames/tap, Frog 1.8') and 'pass' in l for l in v))
        self.assertTrue(any(l.startswith('STACKING rollover (dark)') and l.endswith('pass') for l in v))
        # STROKE is report only: Gboard itself misses 700 +- 17 ms
        self.assertIn('STROKE (dark): Gboard 690 717, Frog 700 683 ms first trail -> last growth (script 700 ms; report only)', v)
        self.assertIn('ACCENT CLOSE (dark): panel-last-frame Gboard words, Frog words: same', v)

    def test_rollover_stacks_like_gboard(self):
        # Gboard shows 2 bubbles in 8 frames, runs of 1 (r20c dark): Frog within 3 frames, runs <= 2, never 3
        for f, ok in (({'ge2': 0, 'ge3': 0, 'longest_frames': 0}, False),  # r20c: no stacking at all fails now
                      ({'ge2': 4, 'ge3': 0, 'longest_frames': 1}, False),  # 4 off
                      ({'ge2': 5, 'ge3': 0, 'longest_frames': 1}, True), ({'ge2': 11, 'ge3': 0, 'longest_frames': 2}, True),
                      ({'ge2': 12, 'ge3': 0, 'longest_frames': 1}, False), ({'ge2': 8, 'ge3': 0, 'longest_frames': 3}, False),
                      ({'ge2': 8, 'ge3': 1, 'longest_frames': 1}, False)):
            res = {'rec_rollover': {('gboard', 'light'): {'stacking': {'ge2': 8, 'ge3': 0, 'longest_frames': 1}},
                                    ('frog', 'light'): {'stacking': f}}}
            line = M.verdicts(res)[0]
            self.assertEqual(line.endswith('pass'), ok, (f, line))
        self.assertIn("(gate: Frog's frames with >= 2 within 3 of Gboard's, its longest run <= Gboard's + 1, never 3)", line)

    @staticmethod
    def stroke(previews, onset, hold, gap, dots, touch_from='preview'):
        return {'duration_ms': 700, 'touch_to_last_ms': 780, 'onset_previews': previews, 'onset_ms': onset,
                'touch_from': touch_from, 'dot_frames': list(range(dots)),
                'live': {'longest_hold_ms': hold, 'min_gap_ms': gap}}

    def test_onset_live_hold_and_detached_dot(self):
        G = {'strokes': [self.stroke(2, 87, 178, 121, 0), self.stroke(2, 86, 161, 89, 0)]}
        F = {'strokes': [self.stroke(2, 78, 245, 133, 8), self.stroke(0, 52, 338, 276, 16, 'script')]}
        v = M.verdicts({'rec_glide': {('gboard', 'light'): G, ('frog', 'light'): F}})
        self.assertIn("ONSET (light): stroke 1 Gboard 2 previews 87 ms, Frog 2 previews 78 ms; stroke 2 Gboard 2 previews "
                      "86 ms, Frog 0 previews 52 ms (touch from the script) touch -> trail (gate: Frog >= 2 preview frames, "
                      "touch -> trail within 17 ms of Gboard's): FAIL", v)
        self.assertIn("LIVE HOLD (light): longest hold Gboard 178/161, Frog 245/338 ms; shortest gap Gboard 121/89, "
                      "Frog 133/276 ms (gate: Frog's longest <= Gboard's longest + 17 = 195, shortest gap >= min(79, "
                      "Gboard's shortest) = 79): FAIL", v)
        self.assertIn('DETACHED DOT (light): frames per stroke Gboard 0/0, Frog 8/16 (gate: Frog 0): FAIL', v)
        F = {'strokes': [self.stroke(2, 80, 195, 100, 0), self.stroke(3, 90, 150, 79, 0)]}
        v = M.verdicts({'rec_glide': {('gboard', 'light'): G, ('frog', 'light'): F}})
        self.assertTrue(all(l.endswith('pass') for l in v if l.split(' (')[0] in ('ONSET', 'LIVE HOLD', 'DETACHED DOT')), v)

    def test_live_hold_is_relative_to_gboard(self):
        def line(g_hold, g_gap, f_hold, f_gap):
            G = {'strokes': [self.stroke(2, 87, h, p, 0) for h, p in zip(g_hold, g_gap)]}
            F = {'strokes': [self.stroke(2, 87, h, p, 0) for h, p in zip(f_hold, f_gap)]}
            v = M.verdicts({'rec_glide': {('gboard', 'dark'): G, ('frog', 'dark'): F}})
            return next(l for l in v if l.startswith('LIVE HOLD'))
        # r19c light: Gboard holds up to 292, so Frog's 239 passes; Gboard's 72 ms gap lowers the floor to 72
        self.assertTrue(line((292, 140), (74, 72), (239, 222), (72, 111)).endswith('pass'))
        self.assertIn('= 309, shortest gap >= min(79, Gboard\'s shortest) = 72', line((292, 140), (74, 72), (239, 222), (72, 111)))
        self.assertTrue(line((292, 140), (74, 72), (239, 222), (66, 111)).endswith('FAIL'))  # 66 < 72
        # r19c dark: Frog's 289 against Gboard's 237 + 17
        self.assertTrue(line((237, 161), (113, 82), (289, 248), (135, 122)).endswith('FAIL'))
        self.assertTrue(line((237, 161), (113, 82), (254, 248), (79, 122)).endswith('pass'))  # the floor is 79

    def test_undo_lines(self):
        G = {'drag_states': ['chip'], 'drag_chip': True, 'react_ms': 246.0, 'after_state': 'text', 'after_ms': 3.0,
             'after_extent': (487, 1571, 569, 1611), 'words_deleted': 1}
        F = {'drag_states': ['toolbar'], 'drag_chip': False, 'react_ms': 194.0, 'after_state': 'pill', 'after_ms': 503.0,
             'after_extent': None, 'words_deleted': 3}
        v = M.verdicts({'rec_undo_chip': {('gboard', 'light'): G, ('frog', 'light'): F}})
        self.assertEqual(v, [
            "UNDO DRAG (undo_chip light): Gboard chip from +246 ms, Frog toolbar from +194 ms (gate: chip in every drag frame "
            "from the strip's first change, that change within 17 ms of Gboard's): FAIL",
            "UNDO AFTER LIFT (undo_chip light): Gboard text x487-569 y1571-1611 at +3 ms, Frog pill at +503 ms "
            "(gate: text, extents within 2 px and delay within 17 ms of Gboard's): FAIL",
            'UNDO WORDS (undo_chip light): deleted Gboard 1, Frog 3 (gate: the same): FAIL'])
        F = dict(G, after_extent=(488, 1570, 571, 1611), after_ms=20.0, react_ms=260.0)
        v = M.verdicts({'rec_undo_chip_380': {('gboard', 'dark'): G, ('frog', 'dark'): F}})
        self.assertTrue(all(l.endswith('pass') for l in v), v)
        self.assertTrue(v[0].startswith('UNDO DRAG (undo_chip_380 dark)'))
        for late in (dict(F, after_ms=500.0), dict(F, react_ms=700.0), dict(F, react_ms=None)):
            v = M.verdicts({'rec_undo_chip': {('gboard', 'dark'): G, ('frog', 'dark'): late}})
            self.assertEqual([l.endswith('FAIL') for l in v], [late['react_ms'] != 260.0, late['after_ms'] != 20.0, False], v)


# rec_glide ---------------------------------------------------------------------------------------------

STEP = 0.035
T_TRAIL, T_LIFT = 16 * STEP, 36 * STEP  # the trail's first frame and the head's last move: 700 ms apart
X0, X1 = 100, 1000


def birth(x):
    return T_TRAIL + (T_LIFT - T_TRAIL) * (x - X0) / (X1 - X0)


def width(age_s):
    """The trail's known width by age: 30 px new, 1 px less every 50 ms."""
    return max(0, int(round(30 - 20 * age_s)))


def glide_state(t):
    # the touch lands on 'h' and slides onto 'g' before the trail shows: two preview frames
    k = int(round(t / STEP))
    st = {'bubbles': ['h'] if k == 14 else ['g'] if k == 15 else []}
    if t >= T_TRAIL - 1e-9:
        head = X0 + (X1 - X0) * min(1.0, (t - T_TRAIL) / (T_LIFT - T_TRAIL))
        st['trail'] = tuple((x, width(t - birth(x))) for x in range(X0, int(round(head)) + 1, 4))
        st['live'] = min(3, int(round((t - T_TRAIL) / STEP)) // 6)
    if t > T_LIFT + 1e-9:
        st['slots'] = True
        st['live'] = 9
        # codec-like flicker in a fading part of the screen: around the threshold, never new trail
        st['flicker'] = (230, 230, 250) if int(round(t / STEP)) % 2 else (225, 225, 255)
    return st


@needs_imaging
class GlideTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.r = M.analyse_glide(vfr(glide_state, grid(2.1, STEP)))

    def test_one_stroke_paced_700_ms(self):
        self.assertEqual(len(self.r['strokes']), 1)
        s = self.r['strokes'][0]
        self.assertAlmostEqual(s['first_trail_s'], T_TRAIL, places=6)
        self.assertAlmostEqual(s['last_growth_s'], T_LIFT, places=6)
        self.assertAlmostEqual(s['duration_ms'], 700, delta=1)
        self.assertAlmostEqual(s['last_to_slots_ms'], STEP * 1000, delta=1)
        self.assertAlmostEqual(s['touch_to_last_ms'], 700 + 2 * STEP * 1000, delta=1)

    def test_onset_previews(self):
        s = self.r['strokes'][0]
        self.assertEqual(s['onset_previews'], 2)
        self.assertEqual(s['onset_keys'], [['h'], ['g']])
        self.assertAlmostEqual(s['onset_ms'], 2 * STEP * 1000, delta=1)

    def test_live_word_states_and_head_key(self):
        states = self.r['live_states']
        self.assertEqual(len(states), 6)  # rest, four live words, the alternatives
        at = {round(st['t'] / STEP): st for st in states}
        self.assertEqual(sorted(at), [0, 16, 22, 28, 34, 37])
        self.assertEqual(at[28]['head'], 'h')  # new trail around x 600-640, y 1800

    def test_live_holds_while_the_trail_grows(self):
        # from the touch (frame 14): live words at frames 16, 22, 28, 34; the trail grows until 36
        live = self.r['strokes'][0]['live']
        self.assertEqual([round(v / (STEP * 1000)) for v in live['changes_ms']], [2, 8, 14, 20])
        self.assertAlmostEqual(live['min_gap_ms'], 6 * STEP * 1000, delta=1)
        self.assertAlmostEqual(live['longest_hold_ms'], 6 * STEP * 1000, delta=1)

    def test_a_continuous_trail_has_no_detached_dot(self):
        self.assertEqual(self.r['strokes'][0]['dot_frames'], [])
        self.assertEqual(self.r['strokes'][0]['touch_from'], 'preview')

    def test_trail_width_by_age(self):
        for x in ('600', '760'):
            buckets = self.r['trail_width'][x]
            self.assertIn('0', buckets)
            for b, st in buckets.items():
                b = int(b)
                # an age counts from the first frame showing the run, up to one frame after its birth
                lo = 30 - 20 * (b + 50 + STEP * 1000) / 1000 - 1
                hi = 30 - 20 * b / 1000 + 1
                self.assertTrue(lo <= st['median'] <= hi, (x, b, st, lo, hi))
            self.assertAlmostEqual(buckets['0']['median'], 30, delta=1)

    @staticmethod
    def recross(second):
        """A trail across x 600 at 0.2 s, narrowing (and dimming) with age, and a second pass over the same
        y at 0.5 s: second(age_s) -> (w, sig) of the new pass, drawn over the old one."""
        def state(t):
            bands = []
            if t >= 0.2:
                a = t - 0.2
                bands.append((width(a), max(0, int(round(100 - 120 * a)))))
            if t >= 0.5:
                bands.append(second(t - 0.5))
            return {'bands': tuple(bands)}
        return M.analyse_glide(vfr(state, grid(1.2, 1 / 60)), cols=(600,))['trail_width']['600']

    def test_trail_crossing_a_column_again_starts_at_age_0(self):
        # taller than the old run (30 px over 24): new trail, its ages from the second pass
        buckets = self.recross(lambda a: (width(a), 100))
        for b, st in buckets.items():
            b = int(b)
            lo = 30 - 20 * (b + 50 + 17) / 1000 - 1
            hi = 30 - 20 * b / 1000 + 1
            self.assertTrue(lo <= st['median'] <= hi, (b, st, lo, hi))
        self.assertEqual(buckets['0']['n'], 6)  # three frames of each pass

    def test_brighter_trail_over_a_fading_one_starts_at_age_0(self):
        # as tall as the old run (24 px) but bright where the old one has dimmed to 64: new trail
        buckets = self.recross(lambda a: (24, 100))
        self.assertEqual(buckets['0']['min'], 24)
        self.assertEqual(max(int(b) for b in buckets), 650)  # the second pass, 0.5 s .. 1.2 s
        old = M.analyse_glide(vfr(lambda t: {'bands': ((width(t - 0.2), max(0, int(round(100 - 120 * (t - 0.2))))),)
                                                       if t >= 0.2 else ()}, grid(1.2, 1 / 60)), cols=(600,))
        self.assertNotIn('0', {b for b, st in old['trail_width']['600'].items() if st['min'] <= 24})


def dotted_state(t):
    """glide_state with the fingertip drawn as a 34 px square 40 px ahead of the trail's head while the
    trail grows (Frog's detached dot)."""
    st = glide_state(t)
    if T_TRAIL - 1e-9 <= t <= T_LIFT - 4 * STEP:
        head = X0 + (X1 - X0) * (t - T_TRAIL) / (T_LIFT - T_TRAIL)
        x = int(round(head)) + 3 + 40
        st['rects'] = (((x, 1783, x + 33, 1816), TRAIL),)
    return st


@needs_imaging
class DetachedDotTest(unittest.TestCase):
    def test_dot_ahead_of_the_ribbon_flagged_in_every_growing_frame(self):
        fr = vfr(dotted_state, grid(2.1, STEP))
        s = M.analyse_glide(fr)['strokes'][0]
        drawn = [i for i, t in enumerate(fr.times) if T_TRAIL - 1e-9 <= t <= T_LIFT - 4 * STEP + 1e-9]
        self.assertEqual(s['dot_frames'], drawn)
        d = s['dots'][0]
        self.assertEqual((d['bbox'][2] - d['bbox'][0], d['bbox'][3] - d['bbox'][1]), (33, 33))
        self.assertGreaterEqual(d['gap'], 38)

    @staticmethod
    def arrays(dot_x, dot_born=100.0, ribbon_born=100.0, size=34):
        np = M._np()
        mask = np.zeros((300, 1080), dtype=bool)
        birth = np.full(mask.shape, -1e12)
        mask[100:130, 100:401] = True
        birth[100:130, 100:401] = ribbon_born
        if dot_x is not None:
            mask[98:98 + size, dot_x:dot_x + size] = True
            birth[98:98 + size, dot_x:dot_x + size] = dot_born
        return mask, birth

    def test_detached_dots_rules(self):
        mask, birth = self.arrays(420)  # 19 px right of the ribbon's end
        found = M.detached_dots(mask, birth, 110.0, G, y_off=1640)
        self.assertEqual(len(found), 1)
        self.assertEqual(found[0]['bbox'], (420, 1738, 453, 1771))
        self.assertAlmostEqual(found[0]['gap'], 19, delta=1)
        for kw, why in (({'dot_x': 404}, 'only 3 px from the ribbon'),
                        ({'dot_x': 402}, 'touching: one component'),
                        ({'dot_x': 700}, 'beyond dot_reach of the young ribbon'),
                        ({'dot_x': 420, 'dot_born': -500.0}, 'an old disc is no fingertip'),
                        ({'dot_x': 420, 'ribbon_born': -500.0}, 'no growing ribbon'),
                        ({'dot_x': 420, 'size': 60}, 'too big for a fingertip'),
                        ({'dot_x': None}, 'no dot')):
            mask, birth = self.arrays(**kw)
            self.assertEqual(M.detached_dots(mask, birth, 110.0, G), [], why)

    def test_components_are_8_connected(self):
        np = M._np()
        m = np.zeros((6, 8), dtype=bool)
        m[0, 0] = m[1, 1] = m[2, 2] = True  # a diagonal: one component
        m[0, 5:8] = True
        m[1:4, 6] = True  # a T: one component
        m[5, 0:2] = True  # apart
        comps = M.components(m)
        self.assertEqual([c['n'] for c in comps], [6, 3, 2])
        self.assertEqual(comps[0]['bbox'], (5, 0, 7, 3))
        self.assertEqual(comps[1]['bbox'], (0, 0, 2, 2))
        self.assertTrue((M.component_mask(comps[2], m.shape) == (np.arange(8)[None, :] < 2) & (np.arange(6)[:, None] == 5)).all())
        self.assertEqual(M.components(np.zeros((3, 3), dtype=bool)), [])


class LiveHoldsTest(unittest.TestCase):
    def test_changes_gaps_and_the_longest_hold(self):
        states = [{'t': t, 'frame': i} for i, t in enumerate((0.9, 1.10, 1.20, 1.65, 1.75))]
        states[3]['live'] = False  # the chip flashes in: ends the 1.20 hold, is no change
        r = M.live_holds(states, 1.0, 1.9)
        self.assertEqual([round(v) for v in r['changes_ms']], [100, 200, 750])
        self.assertEqual([round(v) for v in r['gaps_ms']], [100, 550])
        self.assertAlmostEqual(r['min_gap_ms'], 100)
        self.assertAlmostEqual(r['longest_hold_ms'], 450)  # 1.20 -> 1.65, not to 1.75
        self.assertAlmostEqual(r['longest_hold_at_ms'], 200)
        r = M.live_holds([{'t': 1.5, 'frame': 0}], 1.0, 1.9)
        self.assertEqual((r['min_gap_ms'], round(r['longest_hold_ms'])), (None, 400))  # held to the last growth
        self.assertIsNone(M.live_holds([], 1.0, 1.9)['longest_hold_ms'])



class StrokeClustersTest(unittest.TestCase):
    """Growth frames into strokes; with the script's touches, pieces split by a rest on a key merge."""
    # rec_glide-like: hello rests 175 ms on l, 700 ms from its lift to world's touch-down
    SCRIPT = [{'down_ms': 1000, 'up_ms': 1707, 'path': [(1000, 0, 0), (1300, 50, 0), (1475, 50, 0), (1707, 90, 0)]},
              {'down_ms': 2407, 'up_ms': 3114, 'path': [(2407, 0, 9), (3114, 90, 9)]}]

    def clusters(self, ms, touches=None):
        times = [v / 1000 for v in ms]
        return [[ms[i] for i in c] for c in M.stroke_clusters(list(range(len(ms))), times, M.GEOM, touches)]

    def test_the_longest_rest_of_a_path(self):
        self.assertEqual(M.longest_rest_ms(self.SCRIPT[0]['path']), 175)
        self.assertEqual(M.longest_rest_ms(self.SCRIPT[1]['path']), 0)
        self.assertEqual(M.longest_rest_ms(None), 0)

    def test_a_late_move_after_the_rest_stays_in_its_stroke(self):
        # r22c dark Frog: hello's trail stands 270 ms at l, its l -> o end comes in two frames, then world
        ms = [100, 117, 134, 300, 317, 587, 599, 1460, 1477, 1494]
        self.assertEqual(len(self.clusters(ms)), 3)  # without the script: three strokes
        self.assertEqual(self.clusters(ms, self.SCRIPT), [[100, 117, 134, 300, 317, 587, 599], [1460, 1477, 1494]])

    def test_strokes_the_script_has_stay_apart(self):
        ms = [100, 117, 134, 834, 851]  # as many strokes as the script: nothing merges
        self.assertEqual(self.clusters(ms, self.SCRIPT), [[100, 117, 134], [834, 851]])

    def test_a_gap_longer_than_the_rest_allows_is_kept(self):
        # 250 + 175 = 425 ms at most: a 450 ms gap is no rest, the recording keeps its three strokes
        ms = [100, 117, 567, 584, 1400, 1417]
        self.assertEqual(len(self.clusters(ms, self.SCRIPT)), 3)
        # nor more than the script's lift -> touch-down (700 ms) when a path rests longer
        long_rest = [dict(self.SCRIPT[0], path=[(1000, 0, 0), (1900, 0, 0)]), self.SCRIPT[1]]
        self.assertEqual(len(self.clusters([100, 117, 817, 834, 1600, 1617], long_rest)), 3)

TOUCHES = [{'down_ms': 1000, 'x': 100, 'y': 1800}, {'down_ms': 2000, 'x': 300, 'y': 1950}]


def two_strokes(t, preview2=True, noise=True):
    """Two strokes on the scripted clock (recording = script - 700 ms + 17 ms latency): the first along y
    1800 from x 100, the second along y 1950 from x 300, each 300 px long. Fresh ink far from the second
    touch (an ageing tail's codec noise) grows just before it, close enough to join its growth frames;
    the second touch shows a 'z' preview unless preview2 is off."""
    ms = t * 1000
    st = {}
    rects = []
    for k, (p, row_y) in enumerate(((TOUCHES[0], 1800), (TOUCHES[1], 1950))):
        on = p['down_ms'] - 700 + 17
        if k == 0 and on - 50 <= ms < on + 17:
            st['bubbles'] = ['g']
        if k == 1 and preview2 and on - 50 <= ms < on + 17:
            st['bubbles'] = ['z']
        if on + 34 <= ms:
            head = min(p['x'] + 0.8 * (ms - on - 34), p['x'] + 300)
            rects.append(((p['x'], row_y - 15, int(head), row_y + 15), TRAIL))
    if noise and 1200 <= ms < 1340:  # fresh ink 600 px from the second touch, growing until it shows
        rects.append(((900, 2050, 900 + int((ms - 1200) / 5), 2070), TRAIL))
    st['rects'] = tuple(rects)
    return st


@needs_imaging
class OnsetTest(unittest.TestCase):
    def test_touch_to_trail_counts_the_new_strokes_ribbon_only(self):
        r = M.analyse_glide(vfr(two_strokes, grid(2.2, 1 / 60)), touches=TOUCHES)
        s1, s2 = r['strokes']
        self.assertLess(s2['growth_first_s'], s2['first_trail_s'])  # the noise started the growth cluster
        self.assertAlmostEqual(s2['first_trail_s'], (2000 - 700 + 17 + 34) / 1000, delta=1 / 60)
        self.assertEqual(s2['touch_from'], 'preview')
        self.assertGreaterEqual(s2['onset_previews'], 2)
        self.assertAlmostEqual(s2['onset_ms'], s1['onset_ms'], delta=M.FRAME_MS)
        self.assertAlmostEqual(s2['onset_ms'], 84, delta=M.FRAME_MS)

    def test_a_touch_without_a_preview_comes_from_the_script(self):
        r = M.analyse_glide(vfr(lambda t: two_strokes(t, preview2=False, noise=False), grid(2.2, 1 / 60)), touches=TOUCHES)
        s1, s2 = r['strokes']
        self.assertEqual((s1['touch_from'], s2['touch_from']), ('preview', 'script'))
        self.assertEqual(s2['onset_previews'], 0)
        self.assertAlmostEqual(s2['touch_s'], s1['touch_s'] + 1.0, places=6)  # the scripted 1000 ms later
        self.assertAlmostEqual(s2['onset_ms'], s1['onset_ms'], delta=M.FRAME_MS)


# rec_rollover ------------------------------------------------------------------------------------------

@needs_imaging
class StackingTest(unittest.TestCase):
    def test_frames_with_0_1_2_3_bubbles(self):
        seq = [[], ['q'], ['e', 'q'], ['e', 'q', 't'], ['e', 't'], ['t'], ['a', 'p'], [], ['a']]
        fr = M.Frames([0.05 * k for k in range(len(seq))], images=[frame({'bubbles': b}) for b in seq])
        st = M.analyse_rollover(fr)['stacking']
        self.assertEqual(st['counts'], [0, 1, 2, 3, 2, 1, 2, 0, 1])
        self.assertEqual((st['ge2'], st['ge3'], st['max']), (4, 1, 3))
        self.assertEqual([(round(r['start_s'], 2), r['frames']) for r in st['runs']], [(0.1, 3), (0.3, 1)])
        self.assertEqual(st['longest_frames'], 3)
        self.assertAlmostEqual(st['longest_ms'], 150)

    def test_a_run_reaching_the_last_frame(self):
        st = M.stacking([0.0, 0.1, 0.2], [['a'], ['a', 'b'], ['a', 'b']])
        self.assertEqual(st['runs'], [{'start_s': 0.1, 'frames': 2, 'ms': 100.0}])


# rec_undo_chip -----------------------------------------------------------------------------------------

PALETTES = {  # background, chip / pill fill, ink, divider (light and dark, as r18c measures them)
    'light': ((236, 236, 239), (253, 253, 253), (25, 25, 28), (196, 196, 196)),
    'dark': ((28, 28, 30), (49, 49, 52), (224, 224, 226), (67, 67, 67)),
}
TEXT_BOX = (487, 1571, 569, 1611)
FIELD_WORDS = [(16, 124), (145, 240), (259, 329), (346, 426)]


def strip_rects(kind, theme):
    """A strip state as rectangles and lines: chip, pill, words, toolbar, text, empty."""
    bg, fill, ink, div = PALETTES[theme]
    r = [((0, 1520, 1079, 1640), bg)]
    if kind in ('chip', 'pill'):
        x0, x1 = (345, 734) if kind == 'chip' else (426, 652)
        r.append(((x0, 1533, x1, 1628), fill))
        if kind == 'chip':  # a clipboard: an outline with tall sides, a clip on top; then the label
            r += [((365, 1556, 368, 1605), ink), ((402, 1556, 405, 1605), ink), ((365, 1602, 405, 1605), ink),
                  ((375, 1550, 395, 1558), ink), ((430, 1565, 700, 1595), ink)]
        else:  # an undo arrow: a short tip at the left, a bar, a hook; then the label
            r += [((448, 1580, 452, 1584), ink), ((452, 1576, 456, 1588), ink), ((456, 1579, 486, 1585), ink),
                  ((482, 1585, 488, 1600), ink), ((512, 1565, 630, 1595), ink)]
    elif kind == 'words':
        r += [((390, 1545, 392, 1615), div), ((683, 1545, 685, 1615), div),
              ((200, 1565, 330, 1595), ink), ((480, 1565, 600, 1595), ink), ((760, 1565, 880, 1595), ink)]
    elif kind == 'toolbar':
        r += [((c - 25, 1555, c + 25, 1605), ink) for c in (225, 382, 539, 696, 853)]
    elif kind == 'text':
        r.append((TEXT_BOX, ink))
    return r


def field_rects(words, cursor_x=None):
    r = [((x0, 400, x1, 440), INK) for x0, x1 in words]
    if cursor_x is not None:
        r.append(((cursor_x, 395, cursor_x + 2, 450), INK))
    return r


def luma_of(rects):
    im = frame({'rects': tuple(rects)})
    return M._np().asarray(im.convert('L'), dtype='int16')


@needs_imaging
class StripStateTest(unittest.TestCase):
    def test_each_state_in_both_themes(self):
        for theme in PALETTES:
            for kind in ('chip', 'pill', 'words', 'toolbar', 'text', 'empty'):
                st = M.strip_state(luma_of(strip_rects(kind, theme)))
                self.assertEqual(st['state'], kind, (kind, theme))
            st = M.strip_state(luma_of(strip_rects('text', theme)))
            self.assertEqual(st['extent'], TEXT_BOX, theme)
            self.assertEqual(M.strip_state(luma_of(strip_rects('chip', theme)))['fill'], (345, 734))

    def test_off_centre_ink_is_other(self):
        bg, _, ink, _ = PALETTES['light']
        self.assertEqual(M.strip_state(luma_of([((0, 1520, 1079, 1640), bg), ((200, 1565, 300, 1595), ink)]))['state'], 'other')

    def test_field_words_and_words_deleted(self):
        before = M.field_words(luma_of(field_rects(FIELD_WORDS, cursor_x=440)))
        self.assertEqual(before, FIELD_WORDS)  # the cursor is no word
        after = M.field_words(luma_of(field_rects(FIELD_WORDS[:3], cursor_x=333)))
        self.assertEqual(after, [(16, 124), (145, 240), (259, 335)])  # the cursor joins the last word
        self.assertEqual(M.words_deleted(before, after), 1)
        self.assertEqual(M.words_deleted(before, M.field_words(luma_of(field_rects(FIELD_WORDS[:1])))), 3)
        self.assertEqual(M.words_deleted(before, []), 4)


UNDO_OFFSET = -500  # recording ms minus script ms


def undo_state(t, drag='chip', after='text', lift_ms=17, react_ms=200):
    """rec_undo_chip on the scripted clock: the typed words' bubbles, the strip (words; for the first
    react_ms of the drag still words, then `drag`; `after` from lift_ms after the lift), the field."""
    ms = t * 1000
    taps = M.scripted_taps('rec_undo_chip')
    swipe = taps[-1]
    bubbles = sorted(tp['key'] for tp in taps[:-1] if len(tp['key']) == 1
                     and tp['down_ms'] + UNDO_OFFSET + LATENCY_MS <= ms < tp['up_ms'] + UNDO_OFFSET + LATENCY_MS + 40)
    down, up = swipe['down_ms'] + UNDO_OFFSET + LATENCY_MS, swipe['up_ms'] + UNDO_OFFSET
    kind = 'words' if ms < down + react_ms else drag if ms < up + lift_ms else after
    words = FIELD_WORDS if ms < up + 100 else FIELD_WORDS[:3]
    # the finger moving on: a frame every 50 ms of the drag (Delete pressed, the selection growing)
    return {'bubbles': bubbles, 'del': 1 + int(ms - down) // 50 if down <= ms < up + LATENCY_MS else 0,
            'rects': tuple(strip_rects(kind, 'light') + field_rects(words))}


@needs_imaging
class UndoTest(unittest.TestCase):
    def test_gboard_like_chip_then_text(self):
        r = M.analyse_undo(vfr(undo_state, grid(6.0, 1 / 60)))
        self.assertEqual(r['align'], 'time')
        self.assertAlmostEqual(r['offset_ms'], UNDO_OFFSET + LATENCY_MS, delta=M.FRAME_MS)
        self.assertEqual(r['pre_state'], 'words')
        self.assertEqual([x['state'] for x in r['drag_runs']], ['words', 'chip'])
        self.assertEqual((r['drag_states'], r['drag_chip']), (['chip'], True))
        self.assertAlmostEqual(r['react_ms'], 200, delta=M.FRAME_MS)
        self.assertEqual(r['after_state'], 'text')
        self.assertAlmostEqual(r['after_ms'], 0, delta=M.FRAME_MS)
        self.assertEqual(tuple(r['after_extent']), TEXT_BOX)
        self.assertEqual(r['words_deleted'], 1)

    def test_frog_like_toolbar_then_a_late_pill(self):
        r = M.analyse_undo(vfr(lambda t: undo_state(t, 'toolbar', 'pill', 500), grid(6.0, 1 / 60)))
        self.assertEqual((r['drag_states'], r['drag_chip']), (['toolbar'], False))
        self.assertEqual(r['after_state'], 'pill')
        self.assertAlmostEqual(r['after_ms'], 500 - LATENCY_MS, delta=M.FRAME_MS)  # the clock carries the latency
        self.assertIsNone(r['after_extent'])
        res = {'rec_undo_chip': {('gboard', 'light'): M.analyse_undo(vfr(undo_state, grid(6.0, 1 / 60))),
                                 ('frog', 'light'): r}}
        text = M.report(res)
        self.assertRegex(text, r'UNDO DRAG \(undo_chip light\): Gboard chip from \+\d+ ms \(\d+ px of travel\), '
                               r'Frog toolbar from \+\d+ ms \(\d+ px of travel\)')
        self.assertIn('487-569 / 1571-1611', text)

    def undo_lines(self, frog_state):
        G = M.analyse_undo(vfr(undo_state, grid(6.0, 1 / 60)))
        F = M.analyse_undo(vfr(frog_state, grid(6.0, 1 / 60)))
        v = M.verdicts({'rec_undo_chip': {('gboard', 'light'): G, ('frog', 'light'): F}})
        return {l.split(' (')[0]: l for l in v}, F

    def test_the_same_strip_passes(self):
        v, _ = self.undo_lines(undo_state)
        self.assertTrue(all(l.endswith('pass') for k, l in v.items() if k not in ('LL GAP', 'FRAME GAPS')), v)  # report only

    def test_the_right_text_shown_late_fails(self):
        v, F = self.undo_lines(lambda t: undo_state(t, 'chip', 'text', 500))
        self.assertEqual(F['after_state'], 'text')
        self.assertEqual(tuple(F['after_extent']), TEXT_BOX)
        self.assertTrue(v['UNDO AFTER LIFT'].endswith('FAIL'), v['UNDO AFTER LIFT'])
        self.assertTrue(v['UNDO DRAG'].endswith('pass'), v['UNDO DRAG'])

    def test_a_chip_only_near_the_end_of_the_drag_fails(self):
        v, F = self.undo_lines(lambda t: undo_state(t, react_ms=700))
        self.assertEqual((F['drag_states'], F['drag_chip']), (['chip'], True))
        self.assertAlmostEqual(F['react_ms'], 700, delta=M.FRAME_MS)
        self.assertTrue(v['UNDO DRAG'].endswith('FAIL'), v['UNDO DRAG'])
        self.assertIn('Frog chip from %+.0f ms' % F['react_ms'], v['UNDO DRAG'])
        self.assertTrue(v['UNDO AFTER LIFT'].endswith('pass'), v['UNDO AFTER LIFT'])


# rec_accent_cursor ---------------------------------------------------------------------------------------

@needs_imaging
class AccentTest(unittest.TestCase):
    def run_case(self, chip_under_panel):
        def state(t):
            return {'panel': 0.2 <= t < 1.0, 'strip_chip': chip_under_panel if t < 1.0 else False}
        return M.analyse_accent(vfr(state, grid(1.5, 0.05)))

    def test_chip_under_the_closing_panel(self):
        r = self.run_case(True)
        self.assertEqual(r['panel_last_frame'], 'chip')
        self.assertAlmostEqual(r['panel_last_s'], 0.2, places=6)  # VFR: one frame for the whole panel

    def test_words_under_the_closing_panel(self):
        self.assertEqual(self.run_case(False)['panel_last_frame'], 'words')


@needs_imaging
class FramesTest(unittest.TestCase):
    def test_folder_frames_in_numeric_order_and_extraction_runs_once(self):
        with tempfile.TemporaryDirectory() as d:
            for n, v in ((1, 10), (2, 20), (10, 30)):
                Image.new('RGB', (8, 8), (v, v, v)).save(os.path.join(d, '%03d.png' % n if n < 10 else '%d.png' % n))
            with open(os.path.join(d, 'times.txt'), 'w') as f:
                f.write('0.000000\n0.033000\n0.050000,\n')
            self.assertEqual(M.extract('/nonexistent.mp4', d, ffmpeg='/nonexistent/ffmpeg'), d)
            fr = M.Frames.from_dir(d)
            self.assertEqual(fr.times, [0.0, 0.033, 0.05])
            self.assertEqual([int(fr.rgb(i)[0, 0, 0]) for i in range(3)], [10, 20, 30])

    def test_a_video_recorded_again_is_extracted_again(self):
        with tempfile.TemporaryDirectory() as root:
            video, d = os.path.join(root, 'rec.mp4'), os.path.join(root, 'frames')
            os.makedirs(d)
            with open(video, 'wb') as f:
                f.write(b'take 1')
            Image.new('RGB', (8, 8)).save(os.path.join(d, '001.png'))
            with open(os.path.join(d, 'times.txt'), 'w') as f:
                f.write('0.000000\n')
            with open(os.path.join(d, 'source.txt'), 'w') as f:
                f.write(M.video_stamp(video))
            self.assertEqual(M.extract(video, d, ffmpeg='/nonexistent/ffmpeg'), d)  # same take: kept
            st = os.stat(video)
            os.utime(video, ns=(st.st_atime_ns, st.st_mtime_ns + 5_000_000_000))  # recorded again
            with self.assertRaises(FileNotFoundError):  # it runs ffmpeg again
                M.extract(video, d, ffmpeg='/nonexistent/ffmpeg')
            self.assertFalse(os.path.exists(os.path.join(d, 'times.txt')))  # the old take is gone


# the text field: COMMIT LAG, DELETE HOLD ------------------------------------------------------------------

CHAR_PX, CHAR_W, FIELD_X0 = 14, 10, 16  # a synthetic glyph every 14 px, 10 px wide: words split at a space


def field_lines_rects(lines, cursor=True):
    """Text lines as rectangles: one block per glyph (a space draws nothing), line k at y 406 + 63 k, and
    the cursor (6 x 65 px) right after the last line's last glyph."""
    r = []
    for k, text in enumerate(lines):
        for i, c in enumerate(text):
            if c != ' ':
                x = FIELD_X0 + CHAR_PX * i
                r.append(((x, 406 + 63 * k, x + CHAR_W - 1, 446 + 63 * k), INK))
    if cursor:
        k = max(0, len(lines) - 1)
        x = FIELD_X0 + CHAR_PX * len(lines[k] if lines else '') + 2
        r.append(((x, 397 + 63 * k, x + 5, 461 + 63 * k), INK))
    return r


def edge_of(lines):
    """field_text's (line, edge) of synthetic lines (no trailing glyph is a space)."""
    k = len(lines) - 1
    n = len(lines[k].rstrip())
    return (k, FIELD_X0 + CHAR_PX * (n - 1) + CHAR_W - 1)


@needs_imaging
class FieldTextTest(unittest.TestCase):
    def test_last_line_and_its_edge_without_the_cursor(self):
        for lines in (['ab cd'], ['aaaa bbbb ', 'cccc dd ', 'eee'], ['aaaa ', 'b']):
            luma = luma_of(field_lines_rects(lines))
            self.assertEqual(M.field_text(luma), edge_of(lines), lines)
            self.assertEqual(M.field_text(luma_of(field_lines_rects(lines, cursor=False))), edge_of(lines), lines)
        self.assertIsNone(M.field_text(luma_of(field_lines_rects([]))))  # the cursor alone is no text
        ink = M._field_ink(luma_of(field_lines_rects(['aaaa bbbb ', 'cccc dd ', 'eee'])))
        self.assertEqual(M.field_word_count(ink), 5)

    def test_changes_skip_the_cursor_fringe_and_the_first_frame(self):
        states = [(0, 100), (0, 101), (0, 120), (0, 120), None, None, (1, 30), (1, 32)]
        ch = M.text_changes([0.1 * k for k in range(len(states))], states, offset_ms=50)
        self.assertEqual([(round(c['ms']), c['frame'], c['line'], c['edge']) for c in ch],
                         [(150, 2, 0, 120), (350, 4, None, None), (550, 6, 1, 30)])

    def test_commit_lags_pair_the_same_text(self):
        gb = [{'ms': 1000.0, 'line': 0, 'edge': 40}, {'ms': 1100.0, 'line': 0, 'edge': 70},
              {'ms': 1500.0, 'line': 0, 'edge': 40}, {'ms': 1600.0, 'line': 1, 'edge': 20}]
        fg = [{'ms': 1030.0, 'line': 0, 'edge': 41}, {'ms': 1160.0, 'line': 0, 'edge': 70},
              {'ms': 1480.0, 'line': 0, 'edge': 40},  # deleted back to 'h': Gboard's nearest change of that text
              {'ms': 1650.0, 'line': 0, 'edge': 20},  # another line: no pair
              {'ms': 1700.0, 'line': None, 'edge': None}]
        lags = M.commit_lags(gb, fg)
        self.assertEqual([round(p['lag_ms']) for p in lags], [30, 60, -20])
        self.assertEqual(M.commit_lags(gb, [{'ms': 1400.0, 'line': 0, 'edge': 70}]), [])  # 300 ms away

    def test_commit_lag_verdicts(self):
        def rec(ms, after, off=900.0):
            return {'clock_ms': off, 'field_changes': [{'ms': v, 'line': 0, 'edge': 20 + 30 * k} for k, v in enumerate(ms)],
                    'commit_after_bubble': after, 'bubbles': [], 'first_words_ms': None,
                    'stacking': {'ge2': 0, 'ge3': 0, 'longest_frames': 0}}
        # r20c rollover light: Gboard +71, Frog +67 after their own bubbles; the paired lag is reported only
        res = {'rec_rollover': {('gboard', 'light'): rec([1050, 1120, 1190], [70, 71, 72]),
                                ('frog', 'light'): rec([1100, 1180, 1230], [66, 67, 69])},
               'rec_typing': {('gboard', 'dark'): rec([1050, 1150, 1250], [30, 32, 40]),
                              ('frog', 'dark'): rec([1040, 1170, 1250], [50, 52, 60])}}
        v = M.verdicts(res)
        tail = " (report only); from the first bubble's clock the later bubbles drift Gboard -, Frog - ms"
        self.assertIn("COMMIT LAG (rollover light): a letter's commit after its own bubble Gboard +71, Frog +67 ms (medians; "
                      "gate: within 17 ms of Gboard's): pass; on the bubbles' median clocks Frog - Gboard median +50 ms "
                      "[+40..+60], 3 of 3 Frog changes paired" + tail, v)
        self.assertIn("COMMIT LAG (typing dark): a letter's commit after its own bubble Gboard +32, Frog +52 ms (medians; "
                      "gate: within 17 ms of Gboard's): FAIL; on the bubbles' median clocks Frog - Gboard median +0 ms "
                      "[-10..+20], 3 of 3 Frog changes paired" + tail, v)
        res['rec_typing'][('frog', 'dark')]['commit_after_bubble'] = [15]  # 17 ms early: the edge passes
        self.assertIn('): pass;', next(l for l in M.verdicts(res) if l.startswith('COMMIT LAG (typing')))
        res['rec_typing'][('frog', 'dark')]['commit_after_bubble'] = [14]
        self.assertIn('): FAIL;', next(l for l in M.verdicts(res) if l.startswith('COMMIT LAG (typing')))
        res['rec_typing'][('frog', 'dark')]['commit_after_bubble'] = None  # the counts differ: no median, no pass
        self.assertIn('Frog - ms (medians; gate: within 17 ms of Gboard\'s): FAIL',
                      next(l for l in M.verdicts(res) if l.startswith('COMMIT LAG (typing')))
        # Gboard's own changes do not map to its taps (two letters in one frame): n/a, not a Frog gap
        res['rec_typing'][('gboard', 'dark')]['commit_after_bubble'] = None
        self.assertIn("Gboard -, Frog - ms (medians; gate: within 17 ms of Gboard's): n/a (Gboard's changes do not map "
                      "to its taps);", next(l for l in M.verdicts(res) if l.startswith('COMMIT LAG (typing')))
        res['rec_typing'][('frog', 'dark')]['commit_after_bubble'] = [52]
        self.assertIn("Frog +52 ms (medians; gate: within 17 ms of Gboard's): n/a",
                      next(l for l in M.verdicts(res) if l.startswith('COMMIT LAG (typing')))
        res['rec_typing'][('gboard', 'dark')]['commit_after_bubble'] = [30, 32, 40]
        res['rec_typing'][('frog', 'dark')] = rec([1080, 1180, 1270], [30])
        self.assertEqual(M.commit_lag_summary(res)['rec_typing']['dark']['median'], 30)
        # the drift of each keyboard's later bubbles from the first bubble rides along
        res['rec_rollover'][('gboard', 'light')].update(bubble_drift=M.stats([-30, -26, -20]))
        res['rec_rollover'][('frog', 'light')].update(bubble_drift=M.stats([20, 30]))
        line = next(l for l in M.verdicts(res) if l.startswith('COMMIT LAG (rollover'))
        self.assertTrue(line.endswith("the later bubbles drift Gboard -26, Frog +25 ms"), line)
        # no pair on the clocks still gates the commit after the own bubble
        res['rec_rollover'][('frog', 'light')]['field_changes'] = []
        line = next(l for l in M.verdicts(res) if l.startswith('COMMIT LAG (rollover'))
        self.assertIn("pass; on the bubbles' median clocks no Frog change paired with Gboard's (3 and 0 changes)", line)

    def test_the_median_clock(self):
        letters = M.classify_letters([{'down_ms': 1000, 'key': 'h'}, {'down_ms': 1070, 'key': 'e'}, {'down_ms': 1140, 'key': 'y'}])
        pairs = [({'key': L['key'], 'start_ms': s}, L) for L, s in zip(letters, (1995, 2065, 2140))]
        self.assertEqual(M.first_offset(pairs), 995)
        self.assertEqual(M.median_offset(pairs), 995)
        pairs[0][0]['start_ms'] = 2025  # a slow first bubble: the first-bubble clock moves 30 ms, the median 5
        self.assertEqual(M.first_offset(pairs), 1025)
        self.assertEqual(M.median_offset(pairs), 1000)
        self.assertIsNone(M.median_offset([]))

    def test_bubble_drift_and_commit_after_the_own_bubble(self):
        taps = [{'down_ms': 1000, 'key': 'h'}, {'down_ms': 1070, 'key': 'e'}, {'down_ms': 1140, 'key': 'space'},
                {'down_ms': 1210, 'key': 'w'}, {'down_ms': 1280, 'key': 'del'}]
        letters = M.classify_letters(taps)
        starts = {'h': 600, 'e': 690, 'w': 845}  # the first on time (offset -400), then 20 and 35 ms late
        pairs = [({'key': L['key'], 'start_ms': starts[L['key']]}, L) for L in letters]
        off = M.first_offset(pairs)
        self.assertEqual(off, -400)
        self.assertEqual(M.bubble_drift(pairs, off), {'median': 27.5, 'min': 20, 'max': 35, 'n': 2})
        changes = [{'ms': v} for v in (1030, 1130, 1290, 1330)]  # h, e, w, Delete (the space moves no ink)
        self.assertEqual(M.commit_after_bubble(changes, taps, pairs, off), [30, 40, 45])
        self.assertIsNone(M.commit_after_bubble(changes[:3], taps, pairs, off))  # two letters in one frame
        self.assertIsNone(M.bubble_drift(pairs[:1], off))


ROLL_TAPS = [{'down_ms': 1000, 'up_ms': 1100, 'key': 'h'}, {'down_ms': 1070, 'up_ms': 1170, 'key': 'e'},
             {'down_ms': 1140, 'up_ms': 1240, 'key': 'space'}, {'down_ms': 1210, 'up_ms': 1310, 'key': 'w'}]
ROLL_OFFSET = -483  # recording ms minus script ms, the preview latency included
ROLL_COMMIT_MS = 30  # each letter reaches the field this long after its DOWN


def rollover_state(t):
    ms = t * 1000 - ROLL_OFFSET
    st = {'bubbles': sorted(tp['key'] for tp in ROLL_TAPS if len(tp['key']) == 1 and tp['down_ms'] <= ms < tp['up_ms'] + 40),
          'space': 1140 <= ms < 1240}
    typed = ''.join(' ' if tp['key'] == 'space' else tp['key'] for tp in ROLL_TAPS if ms >= tp['down_ms'] + ROLL_COMMIT_MS)
    st['rects'] = tuple(field_lines_rects([typed] if typed else []))
    return st


@needs_imaging
class RolloverTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.r = M.analyse_rollover(vfr(rollover_state, grid(1.2, 1 / 60)), taps=ROLL_TAPS)

    def test_clock_from_the_first_bubble(self):
        self.assertEqual(self.r['align'], 'time')
        self.assertAlmostEqual(self.r['first_offset_ms'], ROLL_OFFSET, delta=M.FRAME_MS)

    def test_field_changes_on_that_clock(self):
        ch = self.r['field_changes']
        self.assertEqual([(c['line'], c['edge']) for c in ch], [edge_of(['h']), edge_of(['he']), edge_of(['he w'])])
        for c, tap in zip(ch, (1000, 1070, 1210)):
            self.assertAlmostEqual(c['ms'], tap + ROLL_COMMIT_MS, delta=M.FRAME_MS + 1)
        self.assertAlmostEqual(self.r['bubble_drift']['median'], 0, delta=M.FRAME_MS + 1)
        self.assertEqual(len(self.r['commit_after_bubble']), 3)
        for v in self.r['commit_after_bubble']:
            self.assertAlmostEqual(v, ROLL_COMMIT_MS, delta=M.FRAME_MS + 1)

    def test_space_press_and_the_word_final_bubble(self):
        sp = self.r['space']
        self.assertEqual(len(sp['per_tap']), 1)
        self.assertAlmostEqual(sp['span_ms'][0], 100, delta=M.FRAME_MS + 1)
        self.assertGreaterEqual(sp['per_tap'][0], 2)  # variable frame rate: a frame per change only
        (wf,) = self.r['word_final_after_space']
        self.assertEqual(wf['key'], 'e')
        self.assertAlmostEqual(wf['ms'], 1170 + 40 - 1140, delta=M.FRAME_MS + 1)  # e's bubble ends 70 ms after it

    def test_rollover_space_verdict(self):
        def rec(per_tap, spans, wf):
            return {'stacking': {'ge2': 0, 'ge3': 0, 'longest_frames': 0},
                    'space': {'per_tap': per_tap, 'mean_per_tap': sum(per_tap) / len(per_tap), 'span_ms': spans},
                    'word_final_after_space': [{'key': k, 'ms': v} for k, v in wf]}
        G = rec([2, 2, 2, 2], [48, 66, 72, 58], [('e', 26), ('k', -16)])
        v = M.verdicts({'rec_rollover': {('gboard', 'light'): G, ('frog', 'light'): rec([7, 5, 6, 6], [185, 131, 138, 156], [('e', 76)])}})
        self.assertIn("ROLLOVER SPACE (light): pressed frames per space tap Gboard 2 2 2 2 (mean 2.0; 48 66 72 58 ms), "
                      "Frog 7 5 6 6 (mean 6.0; 185 131 138 156 ms) (gate: Frog's mean within 1 frame of Gboard's): FAIL; "
                      "word-final bubble after the space's DOWN Gboard e +26 k -16, Frog e +76 ms", v)
        v = M.verdicts({'rec_rollover': {('gboard', 'light'): G, ('frog', 'light'): rec([3, 3, 2, 3], [60] * 4, [])}})
        self.assertIn('(gate: Frog\'s mean within 1 frame of Gboard\'s): pass', next(l for l in v if l.startswith('ROLLOVER SPACE')))


class PressSpanTest(unittest.TestCase):
    def test_spans_sum_each_run_to_the_frame_after_it(self):
        times = [0.0, 0.02, 0.05, 0.1, 0.2, 0.3]
        self.assertEqual([round(v) for v in M.press_spans(times, [[0, 1], [3], [], [5], [0, 2]])], [50, 100, 0, 0, 70])

    def test_space_press_ms_line(self):
        def rec(spans):
            return {'space': {'per_tap': [1] * len(spans), 'stray': [], 'span_ms': spans, 'mean_span_ms': sum(spans) / len(spans)},
                    'bubbles': [], 'first_words_ms': None}
        v = M.verdicts({'rec_typing': {('gboard', 'light'): rec([66, 0, 44, 25, 20]), ('frog', 'light'): rec([57, 65, 62, 70, 46])}})
        self.assertIn('SPACE PRESS MS (light): pressed span per space tap Gboard 66 0 44 25 20 (mean 31), Frog 57 65 62 70 46 '
                      '(mean 60) ms (report only; SPACE PRESS gates the frames)', v)


DH_LINES = ['aaaa bbbb ', 'cccc dd ', 'eee']  # wrapped: a line's trailing space shows no ink
DH_PRESS, DH_FIRST, DH_LIFT = 1.0, 1.4, 2.18  # s


def delete_hold_state(t, cadence=0.05, lift=DH_LIFT, text_lines=DH_LINES):
    """Delete pressed from DH_PRESS to lift; the first character goes at DH_FIRST, then one every cadence
    s; the cursor blinks every 0.5 s before the press."""
    text = ''.join(text_lines)
    n = 0 if t < DH_FIRST else 1 + int((min(t, lift - 1e-9) - DH_FIRST) / cadence + 1e-9)
    left, lines = len(text) - min(n, len(text)), []
    for line in text_lines:
        lines.append(line[:max(0, left)])
        left -= len(line)
    while len(lines) > 1 and not lines[-1]:
        lines.pop()
    cursor = t >= DH_PRESS or int(t / 0.5) % 2 == 0
    return {'del': DH_PRESS <= t < lift, 'rects': tuple(field_lines_rects(lines, cursor))}


@needs_imaging
class DeleteHoldTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.r = M.analyse_delete_hold(vfr(delete_hold_state, grid(3.0, 0.01)))

    def test_press_changes_cadence_and_final_text(self):
        r = self.r
        self.assertAlmostEqual(r['press_s'], DH_PRESS, places=6)
        self.assertEqual(r['initial'], edge_of(DH_LINES))
        # 16 characters go (1.4 s, then one every 50 ms until 2.18 s): eee, ' ', dd, ' ', cccc, ' ', bbbb
        self.assertEqual(r['final'], edge_of(['aaaa bbbb '[:5]]))
        self.assertEqual(r['changes'], 13)  # the 3 spaces move no ink
        self.assertEqual(r['chars'], 16)
        self.assertEqual(r['words'], (5, 1))
        self.assertAlmostEqual(r['cadence_ms'], 50, delta=1)
        self.assertAlmostEqual(r['first_change_ms'], 400, delta=10)

    def test_delete_hold_verdict(self):
        F = M.analyse_delete_hold(vfr(lambda t: delete_hold_state(t, lift=DH_LIFT - 0.05), grid(3.0, 0.01)))
        self.assertEqual(F['chars'], 15)
        self.assertAlmostEqual(self.r['rate_ms'], 50, delta=1)
        # one character fewer at the same time per character: within Gboard's own 70 / 71 spread
        v = [l for l in M.verdicts({'rec_delete_hold': {('gboard', 'light'): self.r, ('frog', 'light'): F}})
             if not l.startswith('FRAME GAPS')]
        # the 'within 1' line is a report now; DELETE HOLD EXACT wants the same count
        self.assertEqual(v, ['DELETE HOLD (light): characters deleted Gboard 16, Frog 15; time per character Gboard %.2f, '
                             'Frog %.2f ms (median gap between changes 50.0 / 50.0); final text Gboard line 1 x67, Frog '
                             'line 1 x95 (not the same); changes 13 / 12; first change +400 / +400 ms after the press '
                             '(report only; characters deleted within 1 of Gboard\'s and time per character within 1 ms: '
                             'yes; DELETE HOLD EXACT gates)' % (self.r['rate_ms'], F['rate_ms']),
                             'DELETE HOLD EXACT (light): characters deleted Gboard 16, Frog 15; time per character Gboard '
                             '%.2f, Frog %.2f ms (gate: the same count, time per character within 0.3 ms): FAIL (count '
                             'only; time per character within 0.3 ms: see the Gboard-variable checks)'
                             % (self.r['rate_ms'], F['rate_ms'])])

        def exact(frog):
            v = M.verdicts({'rec_delete_hold': {('gboard', 'dark'): self.r, ('frog', 'dark'): frog}})
            return v[0], v[1]
        near, ex = exact(self.r)
        self.assertIn('(the same)', near)
        self.assertTrue(near.endswith('yes; DELETE HOLD EXACT gates)') and ex.endswith('pass'), (near, ex))
        # r20c: 71 against 70 at 50.68 against 51.11 ms fails on both counts
        r20c = dict(self.r, chars=71, rate_ms=50.68)
        ex = M.verdicts({'rec_delete_hold': {('gboard', 'dark'): dict(self.r, chars=70, rate_ms=51.11), ('frog', 'dark'): r20c}})[1]
        self.assertTrue(ex.endswith('FAIL (time per character and count)'), ex)
        self.assertTrue(exact(dict(self.r, rate_ms=self.r['rate_ms'] + 0.3))[1].endswith('pass'))  # the edge
        self.assertTrue(exact(dict(self.r, rate_ms=self.r['rate_ms'] - 0.31))[1].endswith('FAIL (time per character)'))
        slow, ex = exact(dict(self.r, rate_ms=self.r['rate_ms'] + 1.5))
        self.assertTrue(slow.endswith('no; DELETE HOLD EXACT gates)') and ex.endswith('FAIL (time per character)'))
        short, ex = exact(dict(self.r, chars=self.r['chars'] - 2))
        self.assertTrue(short.endswith('no; DELETE HOLD EXACT gates)') and ex.endswith('FAIL (count only; time per '
                                                                                        'character within 0.3 ms: see the '
                                                                                        'Gboard-variable checks)'))
        self.assertTrue(exact(dict(self.r, chars=self.r['chars'] + 1))[1].startswith('DELETE HOLD EXACT (dark)'))
        self.assertIn('): FAIL (count only;', exact(dict(self.r, chars=self.r['chars'] + 1))[1])  # one more: no longer the same
        self.assertTrue(exact(dict(self.r, rate_ms=None))[1].endswith('FAIL (time per character)'))  # no rate read

    def test_rate_per_character_not_the_median_gap(self):
        # 30 fps frames and a space every 5 characters: the visible gaps are 33, 67 and (over a hidden space)
        # 100 ms, so their median says nothing about the 50.5 ms per character; the span over the characters does
        lines = ['aaaa bbbb ' * 5, 'cccc dddd ' * 5, 'eeee ffff ' * 3 + 'gggg']
        cadence, lift = 0.0505, DH_FIRST + 0.0505 * 70 + 0.02  # 71 characters, the last one a letter
        r = M.analyse_delete_hold(vfr(lambda t: delete_hold_state(t, cadence, lift, lines), grid(6.0, 1 / 30)))
        self.assertEqual(r['chars'], 71)
        self.assertEqual(r['final'], edge_of([lines[0], 'cccc dddd ccc']))
        self.assertAlmostEqual(r['rate_ms'], 50.5, delta=0.5)
        self.assertGreater(abs(r['cadence_ms'] - 50.5), 1)
        self.assertEqual(M.delete_rate(1000.0, 1100.0, 3), 50.0)
        self.assertIsNone(M.delete_rate(1000.0, 1000.0, 1))


# post-lift strip, undo travel ------------------------------------------------------------------------------

EMOJI = (240, 180, 40)


@needs_imaging
class PostLiftStripTest(unittest.TestCase):
    def slots(self, rects):
        im = frame({'rects': tuple(rects)})
        np = M._np()
        return M.strip_slots(np.asarray(im, dtype='int16'), np.asarray(im.convert('L'), dtype='int16'))

    def test_slots_between_the_dividers_and_the_emoji(self):
        for theme in PALETTES:
            rects = strip_rects('words', theme)
            sl = self.slots(rects)
            self.assertEqual([s['w'] for s in sl], [131, 121, 121], theme)
            self.assertEqual([s['box'] for s in sl], [(200, 1565, 330, 1595), (480, 1565, 600, 1595), (760, 1565, 880, 1595)])
            self.assertFalse(any(s['emoji'] for s in sl))
            sl = self.slots(rects + [((480, 1565, 600, 1595), PALETTES[theme][0]), ((515, 1560, 565, 1600), EMOJI)])
            self.assertEqual([s['emoji'] for s in sl], [False, True, False], theme)
            self.assertEqual(M.slots_str(sl), '131 | emoji 51 | 121')
            sl = self.slots(rects[:5])  # the right slot empty
            self.assertEqual(M.slots_str(sl), '131 | 121 | -')
        self.assertEqual(len(self.slots(strip_rects('text', 'dark'))), 1)  # no divider: one slot

    def test_post_lift_line(self):
        def gl(*slots):
            return {'strokes': [{'duration_ms': 700, 'touch_to_last_ms': 780,
                                 'post_lift': {'slots': [{'box': (0, 0, w - 1, 0), 'w': w, 'emoji': e} for w, e in sl]}}
                                for sl in slots]}
        res = {'rec_glide': {('gboard', 'light'): gl([(99, False), (59, True), (99, False)]),
                             ('frog', 'light'): gl([(98, False), (60, True), (104, False)])},
               'glide_hello_world': {('gboard', 'light'): {'slots': []}}}
        v = [l for l in M.verdicts(res) if l.startswith('POST-LIFT')]
        self.assertEqual(v, ['POST-LIFT STRIP (light): stroke 1 Gboard 99 | emoji 59 | 99, Frog 98 | emoji 60 | 104; '
                             'still Gboard -, Frog - (ink width px per slot, left to right; the boxes are listed above '
                             'the verdicts; report only)'])

    def test_slot_boxes_listed_in_full(self):
        sl = [{'box': (188, 1558, 328, 1600), 'w': 141, 'emoji': False}, {'box': (507, 1552, 567, 1610), 'w': 61, 'emoji': True},
              {'box': None, 'w': 0, 'emoji': False}]
        self.assertEqual(M.slot_boxes_str(sl), '188-328/1558-1600 | emoji 507-567/1552-1610 | -')
        self.assertEqual(M.slot_boxes_str([]), '-')
        res = {'glide_hello_world': {('gboard', 'dark'): {'slots': sl}, ('frog', 'dark'): {'slots': sl[:2]}}}
        text = M.report(res)
        self.assertIn('glide_hello_world dark gboard (ink box per slot, x0-x1/y0-y1 px): 188-328/1558-1600 | '
                      'emoji 507-567/1552-1610 | -', text)
        self.assertIn('glide_hello_world dark frog (ink box per slot, x0-x1/y0-y1 px): 188-328/1558-1600 | '
                      'emoji 507-567/1552-1610', text)


@needs_imaging
class GlidePostLiftTest(unittest.TestCase):
    def test_the_strip_just_after_the_lift(self):
        s = M.analyse_glide(vfr(glide_state, grid(2.1, STEP)))['strokes'][0]
        pl = s['post_lift']
        # round 23: the first frame showing three slots after the last growth, not a fixed 100 ms probe
        self.assertEqual(pl['at'], 'three slots')
        self.assertEqual(pl['s'], s['slots_s'])
        self.assertAlmostEqual(pl['s'], T_LIFT + STEP, delta=1e-6)
        self.assertEqual(len(pl['slots']), 1)  # synthetic slots without dividers: one slot
        self.assertGreater(pl['slots'][0]['w'], 600)
        # LONE WORD AFTER LIFT's frames: from the last growth to the three-slot frame
        self.assertEqual(s['lift_frames_s'][0], s['last_growth_s'])
        self.assertEqual(s['lift_frames_s'][-1], s['slots_s'])

    def test_without_three_slots_the_probe_is_post_lift_ms_after_the_last_growth(self):
        s = M.analyse_glide(vfr(lambda t: dict(glide_state(t), slots=False), grid(2.1, STEP)))['strokes'][0]
        pl = s['post_lift']
        self.assertEqual(pl['at'], '100 ms')
        self.assertGreaterEqual(pl['s'], s['last_growth_s'] + 0.1 - STEP)
        self.assertLessEqual(pl['s'], s['last_growth_s'] + 0.1 + 1e-6)
        self.assertEqual(s['lift_frames_s'], [])


class SwipeTravelTest(unittest.TestCase):
    def test_travel_of_the_scripted_swipes(self):
        # 100 ms dwell, then 230 px over 500 ms: 0.46 px/ms
        self.assertEqual(M.swipe_travel('rec_undo_chip', {}, 50), 0.0)
        self.assertEqual(M.swipe_travel('rec_undo_chip', {}, 99), 0.0)
        self.assertAlmostEqual(M.swipe_travel('rec_undo_chip', {}, 252), 0.46 * 152, delta=4)  # a sample every ~8 ms
        self.assertAlmostEqual(M.swipe_travel('rec_undo_chip', {}, 700), 230, delta=0.5)
        self.assertAlmostEqual(M.swipe_travel('rec_undo_chip', {'swipe_px': 380}, 350), 0.76 * 250, delta=7)

    @needs_imaging
    def test_undo_reports_the_travel_at_the_first_change(self):
        r = M.analyse_undo(vfr(undo_state, grid(6.0, 1 / 60)))
        self.assertAlmostEqual(r['react_px'], 0.46 * (r['react_ms'] - 100), delta=4)
        line = next(l for l in M.verdicts({'rec_undo_chip': {(kb, 'light'): r for kb in M.KBS}}) if l.startswith('UNDO DRAG'))
        self.assertIn('Gboard chip from %+.0f ms (%.0f px of travel)' % (r['react_ms'], r['react_px']), line)


# one-handed key faces -------------------------------------------------------------------------------------

def faces_luma(rows, bg=31.0, face=52.0, glyph=227.0, dx=0.0, dark_glyph=False):
    """A keyboard still as luma: per row (top, bottom) faces [(left, right)] in fractional px (dx added to
    every x), the edge pixels partly covered, a bright glyph in each face's middle (more glyph than face
    along the centre column, as Frog's dark 'k'). dark_glyph: the glyph in the background's luma and 12 px
    wide instead (dark '?123' on a bright dark-theme face), splitting the middle scanline and the centre
    column."""
    np = M._np()
    im = np.full((H, W), bg)

    def cover(lo, hi, n):  # coverage of each pixel k in [k, k + 1) by [lo, hi)
        k = np.arange(n)
        return np.clip(np.minimum(k + 1, hi) - np.maximum(k, lo), 0, 1)
    for (t, b), faces in rows:
        cy = cover(t, b, H)
        for l, r in faces:
            cx = cover(l + dx, r + dx, W)
            im += np.outer(cy, cx) * (face - bg)
            m = int((l + r) / 2 + dx)
            if dark_glyph:
                c = int((t + b) / 2)
                im[c - 15:c + 15, m - 6:m + 6] = bg
            else:
                im[int(t) + 10:int(b) - 10, m - 3:m + 4] = glyph
    return im


# Gboard's dark one-handed rows 1 and 2 (r19c): faces 81.5 px wide every 93.6 px (more than 30 % of the
# width, so the rows are found)
OH_ROWS = [((1750.81, 1855.67), [(138.0, 219.57), (231.67, 313.14), (325.24, 406.76), (418.86, 500.33), (512.43, 594.0)]),
           ((1881.67, 1986.57), [(184.86, 266.33), (278.43, 360.0), (372.0, 453.57), (465.67, 547.14), (559.24, 640.76)])]


@needs_imaging
class OneHandedEdgesTest(unittest.TestCase):
    def test_fractional_edges_of_each_face(self):
        r = M.onehanded_faces(faces_luma(OH_ROWS))
        self.assertEqual(r['bg'], 31.0)
        self.assertEqual(len(r['rows']), 2)
        for row, ((t, b), faces) in zip(r['rows'], OH_ROWS):
            self.assertEqual(len(row['faces']), len(faces))
            for f, (l, rr) in zip(row['faces'], faces):
                self.assertAlmostEqual(f['x'][0], l, delta=0.02)
                self.assertAlmostEqual(f['x'][1], rr, delta=0.02)
                self.assertAlmostEqual(f['y'][0], t, delta=0.02)
                self.assertAlmostEqual(f['y'][1], b, delta=0.02)

    def test_edges_verdict(self):
        G = M.onehanded_faces(faces_luma(OH_ROWS))
        near = M.onehanded_faces(faces_luma(OH_ROWS, dx=0.1))
        whole = M.onehanded_faces(faces_luma([(tuple(round(v) for v in tb), [(round(l), round(r)) for l, r in f]) for tb, f in OH_ROWS]))
        line = M.verdicts({'panel_onehanded': {('gboard', 'dark'): G, ('frog', 'dark'): near}})[0]
        self.assertTrue(line.startswith('ONE-HANDED EDGES (dark): 40 edges of 10 faces compared, 0 over 0.15 px'), line)
        self.assertTrue(line.endswith('pass'), line)
        self.assertIn('Gboard rows y 1750.81-1855.67, 1881.67-1986.57', line)
        line = M.verdicts({'panel_onehanded': {('gboard', 'dark'): G, ('frog', 'dark'): whole}})[0]
        self.assertTrue(line.endswith('FAIL'), line)  # whole-pixel faces: up to 0.43 px off
        ds, unpaired = M.face_deltas(G, whole)
        self.assertEqual((len(ds), unpaired), (10, 0))
        self.assertAlmostEqual(max(abs(v) for d in ds for v in d['d']), 0.43, delta=0.03)

    def test_a_background_glyph_does_not_split_its_face(self):
        bright = dict(face=199.0, dark_glyph=True)  # wider than oh_gap, in the background's luma
        r = M.onehanded_faces(faces_luma(OH_ROWS, **bright))
        self.assertEqual(len(r['rows']), 2)
        for row, ((t, b), faces) in zip(r['rows'], OH_ROWS):
            self.assertEqual(len(row['faces']), len(faces))
            for f, (l, rr) in zip(row['faces'], faces):
                self.assertAlmostEqual(f['x'][0], l, delta=0.02)
                self.assertAlmostEqual(f['x'][1], rr, delta=0.02)
                self.assertAlmostEqual(f['y'][0], t, delta=0.02)
                self.assertAlmostEqual(f['y'][1], b, delta=0.02)
        near = M.onehanded_faces(faces_luma(OH_ROWS, dx=0.1, **bright))
        line = M.verdicts({'panel_onehanded': {('gboard', 'dark'): r, ('frog', 'dark'): near}})[0]
        self.assertIn('40 edges of 10 faces compared, 0 over 0.15 px', line)
        self.assertTrue(line.endswith('pass'), line)

    def test_an_unpaired_face_fails(self):
        G = M.onehanded_faces(faces_luma(OH_ROWS))
        missing = M.onehanded_faces(faces_luma([OH_ROWS[0], (OH_ROWS[1][0], OH_ROWS[1][1][:-1])]))
        moved = M.onehanded_faces(faces_luma([OH_ROWS[0], (OH_ROWS[1][0], OH_ROWS[1][1][:-1] + [(569.24, 650.76)])]))
        for F in (missing, moved):  # a key gone, or 10 px off: no partner within 6 px
            ds, unpaired = M.face_deltas(G, F)
            self.assertEqual((len(ds), unpaired), (9, 1 if F is missing else 2))
            line = M.verdicts({'panel_onehanded': {('gboard', 'dark'): G, ('frog', 'dark'): F}})[0]
            self.assertIn('0 over 0.15 px', line)
            self.assertTrue(line.endswith('FAIL'), line)
        ds, unpaired = M.face_deltas(G, {'rows': G['rows'][:1]})  # a row only Gboard has
        self.assertEqual((len(ds), unpaired), (5, 5))


    def test_row1_top_edge(self):
        G = M.onehanded_faces(faces_luma(OH_ROWS))
        down = [((t + 0.18, b), f) for (t, b), f in OH_ROWS[:1]] + OH_ROWS[1:]  # r20c: Frog 1751.00 against 1750.82

        def top(rows):
            return next(l for l in M.verdicts({'panel_onehanded': {('gboard', 'light'): G, ('frog', 'light'): M.onehanded_faces(faces_luma(rows))}})
                        if l.startswith('ONE-HANDED TOP'))
        line = top(down)
        self.assertTrue(line.startswith('ONE-HANDED TOP (light): row 1 top edge Gboard 1750.81, Frog 1750.99'), line)
        self.assertTrue(line.endswith('(median over its faces; gate: within 0.1 px): FAIL'), line)
        self.assertTrue(top([((t + 0.08, b), f) for (t, b), f in OH_ROWS[:1]] + OH_ROWS[1:]).endswith('pass'))
        self.assertTrue(top(OH_ROWS).endswith('pass'))


# round-21 gates ------------------------------------------------------------------------------------------

class RolloverOlderTest(unittest.TestCase):
    TAPS = [{'down_ms': 1000, 'up_ms': 1100, 'key': 'h'}, {'down_ms': 1070, 'up_ms': 1170, 'key': 'y'},
            {'down_ms': 1140, 'up_ms': 1240, 'key': 'b'}, {'down_ms': 1210, 'up_ms': 1310, 'key': 'e'}]

    def test_older_held_keys(self):
        self.assertEqual([a['key'] for a in M.older_held(self.TAPS, 1050)], [])  # h alone
        self.assertEqual([a['key'] for a in M.older_held(self.TAPS, 1080)], ['h'])  # y went down while h is held
        self.assertEqual([a['key'] for a in M.older_held(self.TAPS, 1150)], ['y'])
        self.assertEqual([a['key'] for a in M.older_held(self.TAPS + [{'down_ms': 1215, 'up_ms': 1300, 'key': 'space'}], 1230)],
                         ['b', 'e'])  # a space is no older key, but a newer one

    def test_faded_older_label_without_its_bubble(self):
        rest = {k: 100.0 for k in M.key_centres()}

        def frames(*specs):  # (script ms, faded keys, bubbles)
            times = [0.0] + [ms / 1000 for ms, _, _ in specs]
            contrasts = [rest] + [{k: 30.0 if k in fad else 100.0 for k in rest} for _, fad, _ in specs]
            keysets = [[]] + [sorted(b) for _, _, b in specs]
            return M.older_faces(times, contrasts, keysets, self.TAPS, 0.0)
        # h faded while its own bubble shows and before y's bubble draws: h is still the pressed key, not judged
        self.assertEqual(frames((1050, 'h', 'h'), (1080, 'h', 'h')), {'frames': 0, 'faded': []})
        # once y's bubble shows, Gboard shows h's label at rest under its lingering bubble: a dimmed h is a fault
        self.assertEqual(frames((1050, 'h', 'h'), (1080, 'h', 'hy')), {'frames': 1, 'faded': [{'ms': 1080.0, 'keys': 'h'}]})
        self.assertEqual(frames((1080, '', 'hy')), {'frames': 1, 'faded': []})  # the stacked older label at rest
        self.assertEqual(frames((1080, '', 'h')), {'frames': 0, 'faded': []})
        # y's bubble is the newer one only while h is older: y's own bubble does not judge y
        self.assertEqual(frames((1150, '', 'by'))['frames'], 1)  # y judged: b (newer) shows
        self.assertEqual(frames((1150, 'y', 'y')), {'frames': 0, 'faded': []})  # b's bubble not yet drawn
        # h faded after its bubble went, still held: a ghost press
        r = frames((1080, 'h', 'y'), (1090, 'h', ''))
        self.assertEqual(r, {'frames': 2, 'faded': [{'ms': 1080.0, 'keys': 'h'}, {'ms': 1090.0, 'keys': 'h'}]})
        # y (row 1) faded under h's bubble (row 2, 54 px away) is covered, not faded
        self.assertEqual(frames((1150, 'y', 'hb'))['faded'], [])
        self.assertEqual(M.bubble_covered(['h']), {'y', 'u'})
        self.assertEqual(M.bubble_covered(['e']), set())
        # b (row 3) is never judged: its bubble is not seen
        self.assertEqual(frames((1220, 'b', ''))['faded'], [])
        self.assertEqual(frames((1220, 'b', ''))['frames'], 0)

    def test_older_bubble_ends(self):
        letters = M.classify_letters(self.TAPS + [{'down_ms': 1400, 'up_ms': 1500, 'key': 'w'}])
        taps = self.TAPS + [{'down_ms': 1400, 'up_ms': 1500, 'key': 'w'}]
        life = {'h': (500, 90), 'y': (570, 130), 'e': (710, 70), 'w': (900, 100)}  # start, life on offset -500
        pairs = [({'key': L['key'], 'start_ms': life[L['key']][0], 'life_ms': life[L['key']][1], 'occluded': False}, L)
                 for L in letters if L['key'] in life]
        ends = M.older_bubble_ends(pairs, taps, -500.0)
        # h ends at 1090 (10 ms before its UP), y at 1200 (+30); e's next tap is 90 ms after its UP; w is last
        self.assertEqual([(a['key'], round(a['ms'])) for a in ends], [('h', -10), ('y', 30)])
        pairs[0][0]['occluded'] = True
        self.assertEqual([a['key'] for a in M.older_bubble_ends(pairs, taps, -500.0)], ['y'])

    @staticmethod
    def rec(ends, faded=(), wf=None):
        r = {'older_faces': {'frames': 20, 'faded': [{'ms': 1080.0, 'keys': k} for k in faded]},
             'older_bubble_ends': [{'key': 'abcdefg'[i], 'ms': v} for i, v in enumerate(ends)]}
        if wf is not None:
            r.update(space={'per_tap': [2, 2], 'span_ms': [60, 60]}, word_final_after_space=[{'key': k, 'ms': v} for k, v in wf])
        return r

    def test_older_face_and_bubble_end_verdicts(self):
        G = self.rec([3, 8, 16, 6, -10])  # median +6
        v = M.verdicts({'rec_rollover': {('gboard', 'light'): G, ('frog', 'light'): self.rec([-30, -33, -42, -23, -31], 'h')}})
        face = next(l for l in v if l.startswith('ROLLOVER OLDER FACE'))
        self.assertEqual(face, "ROLLOVER OLDER FACE (light): frames with an older held key's label faded (contrast < 0.6 of "
                               "rest) Gboard 0 of 20 (-), Frog 1 of 20 (h@1080) (gate: Frog 0): FAIL")
        end = next(l for l in v if l.startswith('ROLLOVER OLDER BUBBLE END'))
        self.assertEqual(end, "ROLLOVER OLDER BUBBLE END (light): an older key's bubble gone after its scripted UP Gboard "
                              "a+3 b+8 c+16 d+6 e-10 (median +6), Frog a-30 b-33 c-42 d-23 e-31 (median -31) ms (rows 1-2: "
                              "row-3 bubbles are not seen) (gate: Frog's median within 34 ms of Gboard's): FAIL")

        def end_ok(frog):
            v = M.verdicts({'rec_rollover': {('gboard', 'light'): G, ('frog', 'light'): self.rec(frog)}})
            return next(l for l in v if l.startswith('ROLLOVER OLDER BUBBLE END')).endswith('pass')
        self.assertTrue(end_ok([-28]))  # 34 ms: the edge
        self.assertFalse(end_ok([-29]))
        self.assertTrue(end_ok([40]))
        self.assertFalse(end_ok([]))  # no older bubble seen

    def test_word_final_bubble_after_the_space(self):
        def line(g, f):
            v = M.verdicts({'rec_rollover': {('gboard', 'dark'): self.rec([0], wf=g), ('frog', 'dark'): self.rec([0], wf=f)}})
            return next(l for l in v if l.startswith('ROLLOVER SPACE BUBBLE'))
        # r20c light: Gboard e +43 k +33, Frog e -18 k -38
        self.assertEqual(line([('e', 43), ('k', 33)], [('e', -18), ('k', -38)]),
                         "ROLLOVER SPACE BUBBLE (dark): word-final bubble after the space's DOWN (bubbles' median clock) "
                         "Gboard e +43 k +33 (median +38), Frog e -18 k -38 (median -28) ms (gate: Frog's median > 0 and "
                         "within 40 ms of Gboard's): FAIL")
        self.assertTrue(line([('e', 43), ('k', 33)], [('e', 10), ('k', 20)]).endswith('pass'))
        self.assertTrue(line([('e', 43), ('k', 33)], [('e', 70), ('k', 86)]).endswith('pass'))  # +78: 40 off
        self.assertTrue(line([('e', 43), ('k', 33)], [('e', 70), ('k', 88)]).endswith('FAIL'))
        self.assertTrue(line([('e', 17), ('k', -20)], [('e', 0), ('k', 0)]).endswith('FAIL'))  # 0 is not after the DOWN
        self.assertTrue(line([('e', 17), ('k', 134)], []).endswith('FAIL'))


@needs_imaging
class RolloverClockTest(unittest.TestCase):
    def test_older_bubbles_end_after_their_up(self):
        r = M.analyse_rollover(vfr(rollover_state, grid(1.2, 1 / 60)), taps=ROLL_TAPS)
        self.assertAlmostEqual(r['clock_ms'], ROLL_OFFSET, delta=M.FRAME_MS)
        # h and e are still held when the next key goes down; their bubbles stay 40 ms past their UP
        self.assertEqual([a['key'] for a in r['older_bubble_ends']], ['h', 'e'])
        for a in r['older_bubble_ends']:
            self.assertAlmostEqual(a['ms'], 40, delta=M.FRAME_MS + 1)
        self.assertEqual(r['older_faces']['faded'], [])  # the synthetic keys have no labels to fade

    def test_word_final_bubble_on_the_median_clock(self):
        # h's bubble draws 30 ms late: the first bubble's clock would put the space's DOWN 30 ms late and e's
        # bubble (gone 40 ms after its UP, 70 ms after the space's DOWN) only 40 ms after it
        def late_first(t):
            st = rollover_state(t)
            if t * 1000 - ROLL_OFFSET < 1030:
                st['bubbles'] = [k for k in st['bubbles'] if k != 'h']
            return st
        r = M.analyse_rollover(vfr(late_first, grid(1.2, 1 / 60)), taps=ROLL_TAPS)
        self.assertGreater(r['first_offset_ms'], ROLL_OFFSET + 20)
        self.assertAlmostEqual(r['clock_ms'], ROLL_OFFSET, delta=M.FRAME_MS)
        self.assertEqual([a['key'] for a in r['word_final_after_space']], ['e'])
        self.assertAlmostEqual(r['word_final_after_space'][0]['ms'], 70, delta=M.FRAME_MS + 1)


class LlGapTest(unittest.TestCase):
    TAPS = [{'down_ms': 1100, 'up_ms': 1140, 'key': 'e'}, {'down_ms': 1200, 'up_ms': 1240, 'key': 'l'},
            {'down_ms': 1300, 'up_ms': 1340, 'key': 'l'}, {'down_ms': 1400, 'up_ms': 1440, 'key': 'o'}]

    def test_frames_without_an_l_between_the_two_taps(self):
        times = [1.23, 1.26, 1.29, 1.31, 1.33]  # offset 0: 1230 before the first UP, 1330 after DOWN + a frame
        keysets = [['l'], ['l'], [], [], ['l']]
        r = M.ll_gap(times, keysets, [set()] * 5, self.TAPS, 0.0)
        self.assertEqual(r['window_ms'], (1240, 1317))
        self.assertEqual(r['frames'], 3)
        self.assertEqual([round(v) for v in r['gaps']], [1290, 1310])
        # a frame whose l columns a row-1 bubble masks cannot tell: no gap
        self.assertEqual([round(v) for v in M.ll_gap(times, keysets, [set()] * 2 + [{'l'}] + [set()] * 2, self.TAPS, 0.0)['gaps']], [1310])
        self.assertIsNone(M.ll_gap(times, keysets, [set()] * 5, self.TAPS, None))
        self.assertIsNone(M.ll_gap(times, keysets, [set()] * 5, self.TAPS[:2], 0.0))  # no 'll'

    def test_report_line(self):
        def rec(gaps, n=3):
            return {'ll_gap': {'window_ms': (1240, 1317), 'frames': n, 'gaps': gaps}}
        v = M.verdicts({'rec_undo_chip': {('gboard', 'light'): rec([]), ('frog', 'light'): rec([1290.4])}})
        self.assertIn('LL GAP (undo_chip light): frames without an l bubble between the two l taps (1240-1317 ms) Gboard 0 of 3, '
                      'Frog 1 of 3 (at 1290 ms) (report only)', v)


class LiveChangesTest(unittest.TestCase):
    @staticmethod
    def strokes(*changes):
        return {'strokes': [{'duration_ms': 700, 'touch_to_last_ms': 780, 'onset_previews': 2, 'onset_ms': 80,
                             'touch_from': 'preview', 'dot_frames': [],
                             'live': {'longest_hold_ms': 150, 'min_gap_ms': 80, 'changes_ms': list(c)}} for c in changes]}

    def line(self, g, f):
        v = M.verdicts({'rec_glide': {('gboard', 'light'): g, ('frog', 'light'): f}})
        return next(l for l in v if l.startswith('LIVE CHANGES'))

    def test_count_and_first_change(self):
        G = self.strokes((112, 164, 301, 437, 562), (114, 245, 350, 465, 620, 700))
        # r20c light: Frog 4 and 3 changes, first at 99 and 107
        self.assertEqual(self.line(G, self.strokes((99, 321, 392, 729), (107, 359, 569))),
                         "LIVE CHANGES (light): stroke 1 Gboard 5 (first 112), Frog 4 (first 99); stroke 2 Gboard 6 (first "
                         "114), Frog 3 (first 107) ms from the touch (gate: Frog's changes before the lift >= Gboard's - 1, "
                         "its first within 17 ms of Gboard's): FAIL")
        self.assertTrue(self.line(G, self.strokes((99, 200, 300, 400), (107, 200, 300, 400, 500))).endswith('pass'))
        self.assertTrue(self.line(G, self.strokes((129, 200, 300, 400), (97, 200, 300, 400, 500))).endswith('pass'))  # 17 ms
        self.assertTrue(self.line(G, self.strokes((130, 200, 300, 400), (107, 200, 300, 400, 500))).endswith('FAIL'))
        self.assertTrue(self.line(G, self.strokes((99, 200, 300, 400))).endswith('FAIL'))  # a stroke missing
        self.assertTrue(self.line(G, self.strokes((), (107, 200, 300, 400, 500))).endswith('FAIL'))  # no change


FL_ROWS = [((1586.35, 1675.18), list(zip((356.82, 428.18, 499.65, 571.0, 642.35, 713.82, 785.18, 856.65, 928.0, 999.35),
                                          (417.35, 488.82, 560.18, 631.65, 703.0, 774.35, 845.82, 917.18, 988.65, 1060.65)))),
           ((1696.82, 1785.65), [(392.82 + 71.36 * k, 452.82 + 71.36 * k) for k in range(9)])]  # Gboard's r20c card


def hint_luma(rows=FL_ROWS, ink=40.0, dx=0, dy=0, wide=0):
    """The floating card with a hint digit (a 6 x 14 px bar, wide px wider) near each top-row face's
    top-right corner."""
    lum = faces_luma(rows, bg=238.0, face=253.0, glyph=253.0)
    for l, _ in rows[0][1]:
        x0, y0 = int(l + 48) + dx, 1594 + dy
        lum[y0:y0 + 15, x0:x0 + 6 + wide] = ink
    return lum


@needs_imaging
class FloatingTest(unittest.TestCase):
    def test_faces_in_screen_px(self):
        r = M.floating_faces(faces_luma(FL_ROWS, bg=238.0, face=253.0, glyph=200.0))
        self.assertEqual(len(r['rows']), 2)
        for row, ((t, b), faces) in zip(r['rows'], FL_ROWS):
            self.assertEqual(len(row['faces']), len(faces))
            for f, (l, rr) in zip(row['faces'], faces):
                self.assertAlmostEqual(f['x'][0], l, delta=0.03)
                self.assertAlmostEqual(f['x'][1], rr, delta=0.03)
                self.assertAlmostEqual(f['y'][0], t, delta=0.03)
                self.assertAlmostEqual(f['y'][1], b, delta=0.03)

    def test_edges_verdict(self):
        G = M.floating_faces(faces_luma(FL_ROWS, bg=238.0, face=253.0, glyph=200.0))
        whole = M.floating_faces(faces_luma([(tuple(round(v) for v in tb), [(round(l), round(r)) for l, r in f])
                                             for tb, f in FL_ROWS], bg=238.0, face=253.0, glyph=200.0))
        near = M.floating_faces(faces_luma(FL_ROWS, bg=238.0, face=253.0, glyph=200.0, dx=0.1))

        def line(F):
            v = M.verdicts({'panel_floating': {('gboard', 'light'): {'faces': G, 'hints': []},
                                               ('frog', 'light'): {'faces': F, 'hints': []}}})
            return next(l for l in v if l.startswith('FLOATING EDGES'))
        self.assertTrue(line(near).endswith('pass'), line(near))
        self.assertIn('76 edges of 19 faces compared, 0 over 0.15 px', line(near))
        self.assertIn('median Frog - Gboard left +0.10, right +0.10, top +0.00, bottom +0.00 px', line(near))
        bad = line(whole)  # whole-pixel faces, as Frog's r20c card
        self.assertTrue(bad.endswith('FAIL'), bad)
        self.assertRegex(bad, r'compared, [1-9]\d* over 0.15 px')
        self.assertIn('top -0.35, bottom -0.18 px', bad)  # 1586.35-1675.18 drawn as 1586-1675

    def test_hints_ink_and_box(self):
        G = M.floating_hints(hint_luma(), [l for l, _ in FL_ROWS[0][1]])
        self.assertEqual(len(G), 10)
        self.assertEqual(G[0]['box'], (404, 409, 1594, 1608))
        self.assertAlmostEqual(G[0]['ink'], 6 * 15 * 213 / 255, delta=0.01)

        def line(lum):
            F = M.floating_hints(lum, [l for l, _ in FL_ROWS[0][1]])
            v = M.verdicts({'panel_floating': {('gboard', 'dark'): {'faces': {'rows': []}, 'hints': G},
                                               ('frog', 'dark'): {'faces': {'rows': []}, 'hints': F}}})
            return next(l for l in v if l.startswith('FLOATING HINTS'))
        same = line(hint_luma())
        self.assertTrue(same.startswith('FLOATING HINTS (dark): top-row hint ink Gboard %s, Frog %s; ' % ((' '.join(['75'] * 10),) * 2) +
                                        'boxes (x0-x1/y0-y1) Gboard 404-409/1594-1608'), same)
        self.assertTrue(same.endswith("(gate: every digit's ink within 6% and its box within 1 px of Gboard's): pass"), same)
        self.assertTrue(line(hint_luma(dx=1, dy=-1)).endswith('pass'))  # a pixel off: the edge
        self.assertTrue(line(hint_luma(dx=2)).endswith('FAIL'))
        self.assertTrue(line(hint_luma(ink=40 + 213 * 0.06)).endswith('pass'))  # 6 % less ink
        self.assertTrue(line(hint_luma(ink=40 + 213 * 0.07)).endswith('FAIL'))
        self.assertTrue(line(hint_luma(wide=1)).endswith('FAIL'))  # 1/6 more ink, the box a pixel wider
        self.assertTrue(line(faces_luma(FL_ROWS, bg=238.0, face=253.0, glyph=253.0)).endswith('FAIL'))  # no digits


def emoji_rgb(scale=1.0, dx=0.0, dy=0.0, bg=(255, 255, 255)):
    """Gaussian glyphs (sigma 12 px, a warm colour) every 100 px in the emoji band y 1360-2140."""
    np = M._np()
    a = np.empty((H, W, 3))
    a[:] = bg
    yy, xx = np.mgrid[1360:2140, 0:W]
    ink = np.zeros(yy.shape)
    for cy in range(1420, 2100, 100):
        for cx in range(60, W - 40, 100):
            ink = np.maximum(ink, np.exp(-((xx - cx - dx) ** 2 + (yy - cy - dy) ** 2) / (2 * (12 * scale) ** 2)))
    for c, v in enumerate((240, 160, 30)):
        a[1360:2140, :, c] = bg[c] + (v - bg[c]) * ink
    return Image.fromarray(np.round(a).astype('uint8'))


@needs_imaging
class StillGatesTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.g = emoji_rgb()

    def raster(self, im):
        np = M._np()
        return M.emoji_raster(np.asarray(self.g, dtype=np.int16), np.asarray(im, dtype=np.int16), M.GEOM['raster_y']['emoji'])

    def test_emoji_raster(self):
        same = self.raster(self.g)
        self.assertEqual(same['blobs'], 70)
        self.assertEqual((same['ratio'], same['dx'], same['dy']), (1.0, 0.0, 0.0))
        r = self.raster(emoji_rgb(scale=0.997, dx=-0.17, dy=0.08))  # r20c's emoji: 0.9967, dx -0.17
        self.assertAlmostEqual(r['ratio'], 0.997, delta=0.0005)
        self.assertAlmostEqual(r['dx'], -0.17, delta=0.02)
        self.assertAlmostEqual(r['dy'], 0.08, delta=0.02)

        def line(r):
            return M.verdicts({'emoji': {('gboard', 'light'): {}, ('frog', 'light'): {'raster': r}}})[0]
        self.assertTrue(line(r).startswith('EMOJI RASTER (emoji light): 70 glyphs, Frog / Gboard radius 0.99'), line(r))
        self.assertTrue(line(r).endswith('FAIL'))
        self.assertTrue(line(same).endswith('pass'))
        for k, v, ok in (('ratio', 1.001, True), ('ratio', 0.9989, False), ('dx', 0.05, True), ('dy', -0.06, False)):
            self.assertEqual(line(dict(same, **{k: v})).endswith('pass'), ok, (k, v))
        self.assertTrue(line({'blobs': 0, 'ratio': None, 'dx': None, 'dy': None}).endswith('FAIL'))

    def test_dilate(self):
        np = M._np()
        m = np.zeros((9, 9), dtype=bool)
        m[4, 4] = True
        d = M.dilate(m, 2)
        self.assertEqual(int(d.sum()), 25)
        self.assertTrue(d[2:7, 2:7].all())
        m[0, 8] = True
        self.assertTrue(M.dilate(m, 1)[1, 7])

    def test_host_cursor(self):
        np = M._np()
        lum = np.full((H, W), 135.0)
        self.assertEqual(M.host_cursor_rows(lum), 0)
        lum[400:441, 20:23] = 20  # a 41-row cursor
        self.assertEqual(M.host_cursor_rows(lum), 41)

        def line(g, f):
            return M.verdicts({'emoji_search': {('gboard', 'dark'): {'cursor_rows': g}, ('frog', 'dark'): {'cursor_rows': f}}})[0]
        self.assertEqual(line(39, 73), 'HOST CURSOR (emoji_search dark): ink rows in x 0-40, y 380-470 Gboard 39, Frog 73 '
                                       '(gate: Frog <= Gboard + 5): FAIL')
        self.assertTrue(line(39, 44).endswith('pass'))
        self.assertTrue(line(39, 45).endswith('FAIL'))

    def test_autofill_chip(self):
        np = M._np()

        def strip(*chips, ellipsis=False, pads=None, bullets=False):
            """Chips (x0, x1) on the strip: an icon at the left, then text ending pad px before the right edge
            (letters 30 px tall on a baseline at y 1595; bullets at mid-height; an ellipsis: three 6 px dots)."""
            lum = np.full((H, W), 238.0)
            for k, (x0, x1) in enumerate(chips):
                pad = (pads or [40] * len(chips))[k]
                lum[1545:1616, x0:x1 + 1] = 255.0
                lum[1570:1590, x0 + 30:x0 + 60] = 30.0  # the icon
                end = x1 + 1 - pad
                if bullets and k == 0:
                    for x in range(x0 + 90, end - 7, 20):
                        lum[1577:1584, x:x + 7] = 30.0
                    lum[1577:1584, end - 7:end] = 30.0
                    continue
                last = end - (40 if ellipsis and k == 1 else 0)
                for x in range(x0 + 90, last - 12, 16):
                    lum[1566:1596, x:x + 12] = 30.0
                lum[1566:1596, last - 12:last] = 30.0
                if ellipsis and k == 1:
                    for x in (end - 34, end - 20, end - 6):
                        lum[1590:1596, x:x + 6] = 30.0
            return lum
        self.assertEqual(M.autofill_chips(strip((146, 517), (542, 932))), [(146.0, 518.0), (542.0, 933.0)])
        lum = strip((70, 441), (466, 1009), bullets=True)
        texts = [M.autofill_text(lum, c) for c in M.autofill_chips(lum)]
        self.assertEqual([(t['pad'], t['ellipsis']) for t in texts], [(40.0, False), (40.0, False)])  # bullets are no ellipsis
        lum = strip((70, 441), (466, 1009), ellipsis=True, bullets=True)
        self.assertTrue(M.autofill_text(lum, M.autofill_chips(lum)[1])['ellipsis'])

        def line(lum, gboard=None):
            chips = M.autofill_chips(lum)
            recs = {('frog', 'light'): {'chips': chips, 'texts': [M.autofill_text(lum, c) for c in chips], 'width': W}}
            if gboard is not None:
                recs[('gboard', 'light')] = {'chips': M.autofill_chips(gboard)}
            return M.verdicts({'extras_autofill': recs})[0]
        # r21c: the login chip 466-1010 shows 'demo@frog.example' whole, both paddings 40, margins 70 / 70
        self.assertEqual(line(strip((70, 441), (466, 1009), bullets=True), strip((354, 725))),
                         "AUTOFILL CHIP (light): Frog's login chip x 466.00-1010.00 (544.0 px), text whole, right padding 40 px; "
                         "masked lead chip x 70.00-442.00, right padding 40 px; row margins 70 / 70 px (Gboard: no reference, "
                         "chips x 354.00-726.00) (gate: the login chip's text whole: no ellipsis and its ink ending >= the masked "
                         "chip's padding - 2 px before the pill's end; its right padding the masked chip's within 2 px; left and "
                         "right margins within 2 px): pass")
        self.assertIn('text truncated (ellipsis)', line(strip((70, 441), (466, 1009), ellipsis=True)))
        self.assertTrue(line(strip((70, 441), (466, 1009), ellipsis=True)).endswith('FAIL'))
        self.assertTrue(line(strip((70, 441), (466, 1009), pads=[40, 38])).endswith('pass'))  # 2 px: the edge
        self.assertTrue(line(strip((70, 441), (466, 1009), pads=[40, 37])).endswith('FAIL'))  # text too close to the end
        self.assertTrue(line(strip((70, 441), (466, 1009), pads=[40, 43])).endswith('FAIL'))  # padding unlike the masked chip's
        self.assertTrue(line(strip((70, 441), (466, 1011))).endswith('pass'))  # margins 70 / 68
        self.assertTrue(line(strip((70, 441), (466, 1012))).endswith('FAIL'))  # margins 70 / 67: off centre
        self.assertIn('after the masked lead chip none', line(strip((146, 900))))  # one chip only
        self.assertTrue(line(strip((146, 900))).endswith('FAIL'))

    def test_theme_title_and_thumb(self):
        np = M._np()
        lum = np.full((H, W), 238.0)
        lum[480:520, 190:216] = 30.0  # ink 190..215: centroid 202.5
        self.assertAlmostEqual(M.title_centroid(lum), 202.5, places=6)
        lum[480:520, 216] = 134.0  # half a column more: the centroid moves right by a fraction
        self.assertAlmostEqual(M.title_centroid(lum), (202.5 * 26 + 216 * 0.5) / 26.5, places=6)
        self.assertIsNone(M.title_centroid(np.full((H, W), 238.0)))
        rgb = np.zeros((H, W, 3), dtype=np.int16)
        rgb[600:700, 1070:1076] = (83, 90, 100)
        self.assertEqual(M.thumb_red(rgb), 83)

        def lines(gx, fx, fred, th='dark'):
            return M.verdicts({'theme_panel': {('gboard', th): {'title_x': gx, 'thumb_red': 83},
                                               ('frog', th): {'title_x': fx, 'thumb_red': fred}}})
        v = lines(202.80, 201.16, 41)
        self.assertEqual(v, ["THEME TITLE (dark): 'Theme' ink centroid x Gboard 202.80, Frog 201.16 (gate: within 0.3 px): FAIL",
                             'THEME THUMB (dark): largest red in x 1066-1080, y 585-1540 Gboard 83, Frog 41 (gate: Frog 48-116): FAIL'])
        v = lines(202.80, 202.50, 48)
        self.assertTrue(v[0].endswith('pass') and v[1].endswith('pass'), v)
        self.assertTrue(lines(202.80, 203.11, 116)[0].endswith('FAIL'))
        self.assertTrue(lines(202.80, 202.80, 117)[1].endswith('FAIL'))
        self.assertEqual(len(lines(202.80, 202.80, 41, 'light')), 1)  # the thumb is gated in dark only

    def test_panel_stills_reads_every_scene(self):
        np = M._np()
        blank = Image.new('RGB', (W, H), (238, 238, 238))
        stills = {(sc, kb, 'light'): blank for sc in M.PANEL_STILLS for kb in M.KBS}
        stills[('emoji', 'gboard', 'light')] = stills[('emoji', 'frog', 'light')] = self.g
        fl = Image.fromarray(np.round(hint_luma()).astype('uint8')).convert('RGB')
        stills[('panel_floating', 'gboard', 'light')] = stills[('panel_floating', 'frog', 'light')] = fl
        r = M.panel_stills(stills)
        self.assertEqual(set(r), set(M.PANEL_STILLS))
        self.assertEqual(r['emoji'][('frog', 'light')]['raster']['blobs'], 70)
        self.assertNotIn('raster', r['emoji'][('gboard', 'light')])
        self.assertEqual(len(r['panel_floating'][('frog', 'light')]['hints']), 10)
        self.assertEqual(r['emoji_search'][('frog', 'light')]['cursor_rows'], 0)
        self.assertEqual(r['extras_autofill'][('frog', 'light')]['chips'], [])
        self.assertIsNone(r['theme_panel'][('frog', 'light')]['title_x'])
        v = M.verdicts(r)
        self.assertTrue(any(l.startswith('FLOATING HINTS (light)') and l.endswith('pass') for l in v), v)
        self.assertTrue(any(l.startswith('EMOJI RASTER (emoji light)') and l.endswith('pass') for l in v), v)
        text = M.report(r)
        self.assertIn('Gboard-variable checks (judges: not gaps):', text)
        self.assertIn('- ACCENT CLOSE:', text)


# round-22 gates ------------------------------------------------------------------------------------------

class NewerBubbleLagTest(unittest.TestCase):
    # a rollover: each tap goes down 30 ms before the previous one lifts; b is a row-3 key
    TAPS = [{'down_ms': 1000, 'up_ms': 1100, 'key': 'h'}, {'down_ms': 1070, 'up_ms': 1170, 'key': 'w'},
            {'down_ms': 1140, 'up_ms': 1240, 'key': 'b'}, {'down_ms': 1210, 'up_ms': 1310, 'key': 'space'},
            {'down_ms': 1280, 'up_ms': 1380, 'key': 'e'}]

    def lag(self, *specs, occluded=None, taps=None):
        """specs: (script ms, pressed keys, bubbles of rows 1-2, row-3 bubbles); frame 0 at rest."""
        rest = {k: 100.0 for k in M.key_centres()}
        times = [0.0] + [ms / 1000 for ms, _, _, _ in specs]
        contrasts = [rest] + [{k: 30.0 if k in pr else 100.0 for k in rest} for _, pr, _, _ in specs]
        keysets = [[]] + [sorted(b) for _, _, b, _ in specs]
        row3 = [[]] + [sorted(r) for _, _, _, r in specs]
        occ = [set()] + [set((occluded or {}).get(ms, '')) for ms, _, _, _ in specs]
        return M.newer_bubble_lag(times, contrasts, keysets, occ, row3, taps or self.TAPS, 0.0)

    def test_pressed_newer_key_without_its_bubble(self):
        # w pressed at 1072 and 1088 with only h's bubble up; its bubble comes at 1105
        r = self.lag((1050, 'h', 'h', ''), (1072, 'hw', 'h', ''), (1088, 'w', 'h', ''), (1105, 'w', 'hw', ''), (1120, 'w', 'w', ''))
        self.assertEqual(r['pairs'], 3)  # h-w, w-b, space-e (the space is no newer key: it has no bubble)
        (a,) = r['lags']
        self.assertEqual((a['key'], a['frames']), ('w', [1.072, 1.088]))
        self.assertAlmostEqual(a['ms'], 33)  # the first lag frame to the frame showing its bubble

    def test_bubble_with_the_press_is_no_lag(self):
        self.assertEqual(self.lag((1072, 'w', 'hw', ''), (1150, 'b', 'w', 'b'))['lags'], [])  # b's bubble is a row-3 one
        # b pressed with no bubble at all until its UP: lag up to the frame after the last pressed one
        (a,) = self.lag((1150, 'b', 'w', ''), (1170, 'b', '', ''), (1190, '', '', ''))['lags']
        self.assertEqual((a['key'], a['frames']), ('b', [1.15, 1.17]))
        self.assertAlmostEqual(a['ms'], 40)

    def test_frames_that_cannot_tell(self):
        # y's label under h's bubble (row 2 under row 1) is covered; e's bubble hidden by a row-1 bubble's columns
        taps = [dict(t, key='y') if t['key'] == 'w' else t for t in self.TAPS]
        self.assertEqual(self.lag((1080, 'y', 'h', ''), taps=taps)['lags'], [])
        self.assertEqual(len(self.lag((1080, 'w', 'h', ''))['lags']), 1)
        self.assertEqual(self.lag((1290, 'e', 'w', ''), occluded={1290: 'e'})['lags'], [])
        # a row-3 bubble covers the row-2 label above it: j under n's bubble
        self.assertEqual(M.newer_bubble_lag([0, 1.010], [{'j': 100.0}, {'j': 30.0}], [[], []], [set(), set()], [[], ['n']],
                                            [{'down_ms': 980, 'up_ms': 1080, 'key': 'n'}, {'down_ms': 1000, 'up_ms': 1100, 'key': 'j'}],
                                            0.0)['lags'], [])
        # before the midpoint of the two DOWNs a pressed w is not this tap's
        self.assertEqual(self.lag((1030, 'w', 'h', ''))['lags'], [])

    @needs_imaging
    def test_row3_bubbles(self):
        np = M._np()
        base = np.full((H, W), 236, dtype='int16')
        lum = base.copy()
        x = M.key_centres()['n'][0]
        lum[1792:1830, x - 55:x + 55] = 253  # n's bubble over the row-2 key above it
        x = M.key_centres()['c'][0]
        lum[1795:1816, x - 50:x + 50] = 220  # a row-2 bubble's shadow: darker, no bubble
        self.assertEqual(M.row3_bubbles(lum, base), ['n'])
        dark = np.full((H, W), 28, dtype='int16')
        lum = dark.copy()
        lum[1792:1830, 400:510] = 49
        self.assertEqual(M.row3_bubbles(lum, dark), [M.key_in_row(455, 3)])

    def test_verdict(self):
        def rec(lags, pairs=20):
            return {'newer_bubble_lag': {'pairs': pairs, 'lags': [{'key': k, 'index': 1, 'frames': fs, 'ms': ms} for k, fs, ms in lags]}}
        G = rec([])
        v = M.verdicts({'rec_rollover': {('gboard', 'light'): G, ('frog', 'light'): rec([('r', [2.678], 16), ('o', [2.778], 22)])}})
        self.assertIn("NEWER BUBBLE LAG (light): frames where the newer key of a rollover pair shows its pressed face but no "
                      "bubble Gboard 0 frames (0 of 20 pairs, max - ms), Frog 2 frames (2 of 20 pairs, max 22 ms) at r@2.678 "
                      "o@2.778 (key@recording s; gate: Frog's frames <= Gboard's + 1): FAIL", v)
        v = M.verdicts({'rec_rollover': {('gboard', 'light'): G, ('frog', 'light'): rec([('r', [2.678], 16)])}})
        self.assertTrue(next(l for l in v if l.startswith('NEWER BUBBLE LAG')).endswith('pass'))


GLIDE_PATHS = [[(1000 + 8 * k, 100 + 6.4 * k, 1800) for k in range(48)], [(2000 + 8 * k, 300 + 6.4 * k, 1950) for k in range(48)]]


@needs_imaging
class GlideOnsetDetailTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        touches = [dict(t, up_ms=t['down_ms'] + 376, path=p) for t, p in zip(TOUCHES, GLIDE_PATHS)]
        cls.r = M.analyse_glide(vfr(lambda t: two_strokes(t, noise=False), grid(2.2, 1 / 60)), touches=touches)

    def test_preview_span_blank_and_touch_to_trail(self):
        # two_strokes: the preview shows from 50 ms before the touch's screen time to 17 ms after, the ribbon from
        # 34 ms after: span 67, blank 17, touch -> trail 84 (a frame each way)
        for s in self.r['strokes']:
            self.assertAlmostEqual(s['preview_span_ms'], 67, delta=M.FRAME_MS)
            self.assertAlmostEqual(s['blank_ms'], 17, delta=M.FRAME_MS)
            self.assertAlmostEqual(s['preview_span_ms'] + s['blank_ms'], s['onset_ms'], places=6)

    def test_first_ribbon_and_the_head_against_the_finger(self):
        s1, s2 = self.r['strokes']
        self.assertEqual(s1['ribbon_x'][0], 100)
        self.assertEqual(s2['ribbon_x'][0], 300)  # stroke 1's ribbon is still on screen: the frame before the touch is subtracted
        self.assertLess(s1['ribbon_x'][1], 120)
        for s in (s1, s2):
            # the finger is 84 ms (67 px at 0.8 px/ms) along when the first ribbon shows, the ribbon a frame's growth
            self.assertAlmostEqual(s['finger_arc'], 0.8 * s['onset_ms'], delta=1)
            self.assertLess(s['ribbon_head_arc'], 20)
            # the head trails the finger by the 84 ms from the preview to the ribbon all along
            self.assertAlmostEqual(s['head_lag_px'], 67, delta=14)
            self.assertAlmostEqual(s['head_lag_ms'], 84, delta=M.FRAME_MS)
            lo, hi = s['head_lag_range_px']
            self.assertLessEqual(lo, s['head_lag_iqr_px'][0])
            self.assertGreaterEqual(lo, -M.GEOM['head_ahead_px'])
            self.assertLess(hi - lo, 40)  # a steady lag: a narrow spread

    def test_project_on_path_keeps_the_window_around_the_finger(self):
        np = M._np()
        loop = [(k * 10, 100 + k * 10, 1800) for k in range(60)] + [(600 + k * 10, 700 - k * 10, 1800) for k in range(1, 60)]
        ys, xs = np.array([1800]), np.array([200])
        self.assertEqual(list(M.project_on_path(ys, xs, loop, 100)), [100.0])  # the way out, not the way back
        self.assertEqual(list(M.project_on_path(ys, xs, loop, 1080)), [1080.0])

    def test_head_lag_ignores_ink_at_a_corner_ahead_of_the_finger(self):
        # 'hello' turning back: out along y 1800 to x 500 (1 px/ms), back along y 1820. At 300 ms the finger is
        # at x 400 (arc 300), the trail's head at x 350 (lag 50 px); ink at the bend (x 486-500, y 1812) is
        # nearest the way back (arc about 420), which a 250 px window ahead read as a head 120 px ahead.
        np = M._np()

        class Fr:
            times = [0.0, 0.3]

            def rgb(self, i):
                return np.zeros((2412, 1080, 3), dtype=np.int16)
        path = [(k * 10, 100 + k * 10, 1800) for k in range(41)] + [(400 + k * 10, 500 - k * 10, 1820) for k in range(1, 41)]
        xs = np.concatenate([np.arange(250, 351), np.arange(250, 351), np.arange(486, 501), np.arange(486, 501)])
        ys = np.concatenate([np.full(101, 1800), np.full(101, 1801), np.full(15, 1812), np.full(15, 1813)])
        r = M.ribbon_head(Fr(), None, 0, 1, 0.0, path, {1: (ys, xs)})
        self.assertAlmostEqual(r['head_lag_px'], 50, delta=3)
        self.assertEqual(r['head_lag_frames'], 1)
        self.assertAlmostEqual(r['head_lag_range_px'][0], r['head_lag_px'])
        wide = dict(M.GEOM, head_ahead_px=250)
        self.assertLess(M.ribbon_head(Fr(), None, 0, 1, 0.0, path, {1: (ys, xs)}, g=wide)['head_lag_px'], -100)  # the old reading

    def test_detail_and_lone_word_lines(self):
        def rec(slots, up=(None, None)):
            return {'strokes': [{'onset_previews': 2, 'preview_span_ms': 61, 'blank_ms': 40, 'onset_ms': 101, 'ribbon_x': (524, 664),
                                 'ribbon_head_arc': 135, 'finger_arc': 234, 'head_lag_px': 235, 'head_lag_ms': 130,
                                 'last_to_slots_ms': v, 'up_to_slots_ms': u, 'duration_ms': 700, 'dot_frames': []}
                                for v, u in zip(slots, up)]}
        v = M.verdicts({'rec_glide': {('gboard', 'light'): rec([0, 44], (118, 86)), ('frog', 'light'): rec([0, 0], (32, 50))}})
        self.assertIn('GLIDE ONSET DETAIL (light): stroke 1 Gboard 2 previews, span 61 / blank 40 / touch -> trail 101 ms, first '
                      'ribbon x 524-664, head 135 vs finger 234 px, head lag 235 px (130 ms); Frog 2 previews', v[-2])
        r = rec([0, 0])
        r['strokes'][0].update(head_lag_iqr_px=(40, 120), head_lag_range_px=(-20, 180), head_lag_frames=14)
        v2 = M.verdicts({'rec_glide': {('gboard', 'light'): r, ('frog', 'light'): rec([0, 0])}})
        self.assertIn('head lag 235 px (130 ms, IQR 40..120, range -20..180 px, 14 frames); Frog', v2[-2])
        self.assertEqual(v[-1], "LONE WORD AFTER LIFT (light): last growth -> three slots Gboard 0/44 (median 22), Frog 0/0 (median 0) "
                                "ms; from the scripted UP Gboard 118/86, Frog 32/50 ms (gate: Frog's median within 25 ms of "
                                "Gboard's): pass")
        v = M.verdicts({'rec_glide': {('gboard', 'light'): rec([30, 44]), ('frog', 'light'): rec([0, 0])}})
        self.assertTrue(v[-1].endswith('FAIL'))  # 37 ms apart


@needs_imaging
class FirstWordsStateTest(unittest.TestCase):
    TAPS = [{'down_ms': 1000, 'up_ms': 1040, 'key': 'h'}, {'down_ms': 1100, 'up_ms': 1140, 'key': 'e'}]

    def run_(self, before='chip', words_at=1.2, taps=None):
        def state(t):
            kind = before if t < words_at else 'words'
            st = {'rects': tuple(strip_rects(kind, 'light'))}
            if 1.0 <= t < 1.1:
                st['bubbles'] = ['h']  # a row-2 bubble: below the strip
            return st
        fr = vfr(state, grid(1.6, 1 / 60))
        keysets = [M.bubble_keys(fr.luma(i), fr.luma(0)) for i in range(len(fr))]
        return M.first_words_state(fr, keysets, self.TAPS if taps is None else taps)

    def test_from_the_first_bubble_to_the_words(self):
        r = self.run_()
        self.assertEqual(r['from'], 'chip')
        self.assertAlmostEqual(r['first_bubble_s'], 1.0, delta=1 / 60)
        self.assertAlmostEqual(r['first_words_ms'], 200, delta=M.FRAME_MS)
        self.assertAlmostEqual(self.run_(before='empty')['first_words_ms'], 200, delta=M.FRAME_MS)  # idle

    def test_only_from_the_chip_or_idle_after_a_letter(self):
        self.assertIsNone(self.run_(before='toolbar')['first_words_ms'])
        self.assertEqual(self.run_(before='toolbar')['from'], 'toolbar')
        self.assertIsNone(self.run_(taps=[{'down_ms': 1000, 'up_ms': 1040, 'key': 'del'}])['from'])  # no letter first
        self.assertIsNone(self.run_(words_at=2.5)['first_words_ms'])  # not within first_words_max_ms

    def test_lines(self):
        def rec(ms, before='chip'):
            return {'first_words': {'from': before, 'first_bubble_s': 1.9, 'first_words_s': None, 'first_words_ms': ms}}
        v = M.verdicts({'rec_rollover': {('gboard', 'dark'): rec(140), ('frog', 'dark'): rec(91)},
                        'rec_undo_chip': {('gboard', 'light'): rec(106), ('frog', 'light'): rec(95)}})
        self.assertIn("FIRST WORDS (rollover dark): Gboard 140, Frog 91 ms from the first bubble to the strip's first frame with "
                      "words (strip before: Gboard chip, Frog chip; gate: within 17 ms of Gboard's): FAIL", v)
        self.assertTrue(next(l for l in v if l.startswith('FIRST WORDS (undo_chip light)')).endswith('pass'))
        v = M.verdicts({'rec_rollover': {('gboard', 'dark'): rec(None, 'toolbar'), ('frog', 'dark'): rec(None, 'toolbar')}})
        self.assertFalse(any(l.startswith('FIRST WORDS') for l in v))
        # one strip that does not start as the chip or empty is no reference for the other: no line, no FAIL
        for g_, f_ in ((rec(None, 'toolbar'), rec(91)), (rec(140), rec(None, 'words'))):
            v = M.verdicts({'rec_rollover': {('gboard', 'dark'): g_, ('frog', 'dark'): f_}})
            self.assertFalse(any(l.startswith('FIRST WORDS') for l in v), v)
        v = M.verdicts({'rec_rollover': {('gboard', 'dark'): rec(140, 'empty'), ('frog', 'dark'): rec(None)}})
        self.assertTrue(next(l for l in v if l.startswith('FIRST WORDS (rollover dark)')).endswith('FAIL'))  # no words in time


class PressEndTest(unittest.TestCase):
    def test_last_pressed_frame_after_the_up_and_the_span(self):
        taps = [{'down_ms': 1000, 'up_ms': 1040, 'key': 'del'}, {'down_ms': 1120, 'up_ms': 1160, 'key': 'del'},
                {'down_ms': 1240, 'up_ms': 1280, 'key': 'del'}]
        times = [k / 60 + 0.5 for k in range(60)]  # 60 Hz from 500 ms; the clock offset is -500
        clock = [t * 1000 + 500 for t in times]
        pressed = [i for i, c in enumerate(clock) if 1000 <= c <= 1090 or 1225 <= c <= 1250]
        ends, spans = M.press_ends(times, pressed, taps, -500.0, (25, 70))
        # tap 1 pressed to 1083 (UP + 43), tap 2's window starts at 1095: none; tap 3 from 1233 (DOWN - 7) to 1250
        self.assertAlmostEqual(ends[0], 43, delta=1)
        self.assertIsNone(ends[1])
        self.assertAlmostEqual(ends[2], -30, delta=M.FRAME_MS)
        self.assertAlmostEqual(spans[0], 100, delta=1)
        self.assertEqual(spans[1], 0.0)
        self.assertEqual(M.press_ends(times, pressed, taps, None, (25, 70)), ([], []))  # no clock

    def test_lines(self):
        def rec(ends, spans):
            return {'del': {'per_tap': [2] * len(ends), 'stray': [], 'end_ms': ends, 'tap_span_ms': spans},
                    'space': {'per_tap': [], 'stray': [], 'end_ms': [], 'tap_span_ms': []}, 'bubbles': [], 'first_words_ms': None}
        v = M.verdicts({'rec_typing': {('gboard', 'light'): rec([64, -14, -7, 3], [119, 33, 30, 41]),
                                       ('frog', 'light'): rec([55, 39, 40, None], [74, 78, 66, 0])}})
        self.assertIn('DELETE PRESS END (light): last pressed frame after the scripted UP per tap Gboard +64 -14 -7 +3 (span 119 33 30 '
                      '41), Frog +55 +39 +40 - (span 74 78 66 0) ms (taps own the frames from DOWN - 25 to UP + 70 ms; report only)', v)
        self.assertFalse(any(l.startswith('SPACE PRESS END') for l in v))


class PooledTest(unittest.TestCase):
    @staticmethod
    def results(g_del, f_del, g_onset=100, f_onset=95, g_fw=80):
        def typing(per_tap, fw):
            return {'del': {'per_tap': per_tap}, 'space': {'per_tap': [2, 2]}, 'bubbles': [], 'first_words_ms': fw}
        return {'rec_typing': {('gboard', 'light'): typing(g_del, g_fw), ('frog', 'light'): typing(f_del, 85)},
                'rec_glide': {('gboard', 'light'): {'strokes': [{'onset_ms': g_onset}]},
                              ('frog', 'light'): {'strokes': [{'onset_ms': f_onset}]}}}

    def test_pooled_verdict_and_gboard_variable(self):
        rounds = [('r19c', self.results([2, 2], [2, 3])), ('r20c', self.results([2, 3], [2, 2], g_onset=140)),
                  ('r21c', self.results([2, 2], [3, 3]))]
        lines, recs = M.pooled_verdicts(rounds)
        by = {(r['gate'], r['part']): r for r in recs}
        d = by[('DELETE PRESS', 'light')]
        self.assertEqual((d['now_verdict'], d['pooled_verdict']), ('FAIL', 'pass'))  # 2.0 vs 3.0 now; 2.17 vs 2.5 pooled
        self.assertAlmostEqual(d['pooled']['gboard'], 13 / 6)
        self.assertAlmostEqual(d['pooled']['frog'], 2.5)
        self.assertTrue(d['gboard_variable'])  # Gboard 2.0, 2.5, 2.0: 0.5 > 0.4
        self.assertIn("POOLED DELETE PRESS (light): r21c Gboard 2.00, Frog 3.00: FAIL; pooled over r19c r20c r21c Gboard 2.17, "
                      "Frog 2.50 (gate: within 0.40): pass; Gboard per round 2.00 2.50 2.00: Gboard-variable (moves 0.50 > 0.40)",
                      lines)
        o = by[('ONSET', 'light stroke 1')]
        self.assertTrue(o['gboard_variable'])  # 100, 140, 100
        self.assertEqual(o['pooled'], {'gboard': 100, 'frog': 95})
        self.assertEqual(by[('SPACE PRESS', 'both')]['gboard_spread'], 0)
        self.assertIn(('FIRST WORDS', 'light'), by)
        self.assertNotIn(('UNDO AFTER LIFT', 'undo_chip light'), by)  # not recorded

    def test_a_gate_with_more_conditions_than_its_timing(self):
        def rnd(previews, g_chars=70, f_chars=71, f_state='text'):
            r = self.results([2, 2], [2, 2])
            r['rec_glide'][('frog', 'light')]['strokes'][0]['onset_previews'] = previews
            r['rec_delete_hold'] = {('gboard', 'dark'): {'rate_ms': 51.10, 'chars': g_chars},
                                    ('frog', 'dark'): {'rate_ms': 51.00, 'chars': f_chars}}
            r['rec_undo_chip'] = {('gboard', 'light'): {'after_ms': 30, 'after_state': 'text', 'after_extent': (70, 300, 400, 340)},
                                  ('frog', 'light'): {'after_ms': 35, 'after_state': f_state, 'after_extent': (70, 300, 401, 340)}}
            return r
        lines, recs = M.pooled_verdicts([('r20c', rnd(2)), ('r21c', rnd(1, f_state='empty'))])
        by = {(r['gate'], r['part']): r for r in recs}
        o = by[('ONSET', 'light stroke 1')]
        self.assertEqual((o['component'], o['now_component_verdict'], o['pooled_component_verdict']), ('touch -> trail', 'pass', 'pass'))
        self.assertEqual((o['now_verdict'], o['pooled_verdict']), ('FAIL', 'FAIL'))  # Frog shows 1 preview frame
        line = next(l for l in lines if l.startswith('POOLED ONSET touch -> trail (light stroke 1)'))
        self.assertIn('r21c Gboard 100, Frog 95: FAIL; pooled over r20c r21c Gboard 100, Frog 95 (gate: within 17 and the '
                      "gate's other conditions): FAIL (r21c Frog 1 preview frame, the gate wants >= 2; the gate fails whatever "
                      'the timing)', line)
        d = by[('DELETE HOLD EXACT', 'dark')]
        self.assertEqual((d['now_component_verdict'], d['now_verdict'], d['pooled_verdict']), ('pass', 'FAIL', 'FAIL'))
        self.assertTrue(any(l.startswith('POOLED DELETE HOLD EXACT time per character (dark)') for l in lines))
        u = by[('UNDO AFTER LIFT', 'undo_chip light')]
        self.assertEqual((u['component'], u['now_component_verdict'], u['now_verdict']), ('delay', 'pass', 'FAIL'))
        self.assertIn('Frog shows empty after the lift', u['other_conditions'][0])
        # this round meets the other conditions: the verdicts are the timing's
        lines, recs = M.pooled_verdicts([('r20c', rnd(1)), ('r21c', rnd(2, f_chars=70))])
        by = {(r['gate'], r['part']): r for r in recs}
        self.assertEqual(by[('ONSET', 'light stroke 1')]['pooled_verdict'], 'pass')
        self.assertEqual(by[('DELETE HOLD EXACT', 'dark')]['now_verdict'], 'pass')
        self.assertEqual(by[('UNDO AFTER LIFT', 'undo_chip light')]['now_verdict'], 'pass')

    def test_a_history_round_that_fails_is_skipped(self):
        with tempfile.TemporaryDirectory() as d:
            bad = os.path.join(d, 'frames', 'rec_typing__gboard__light')
            os.makedirs(bad)
            with open(os.path.join(bad, 'times.txt'), 'w') as f:
                f.write('0.0\n')  # a time but no frame
            err = io.StringIO()
            stderr, sys.stderr = sys.stderr, err
            try:
                rounds, skipped = M.history_rounds([('r19c', 'frames', d)], 50, [540], 'ffmpeg', 'ffprobe')
            finally:
                sys.stderr = stderr
            self.assertEqual(rounds, [])
            self.assertEqual([l for l, _ in skipped], ['r19c'])
            self.assertIn('no frames', skipped[0][1])
            self.assertIn('round r19c skipped: ValueError', err.getvalue())

    def test_one_round(self):
        lines, recs = M.pooled_verdicts([('r21c', self.results([2, 2], [2, 2]))])
        self.assertTrue(all(l.endswith('one round') for l in lines), lines)

    def test_round_labels_and_history_sources(self):
        with tempfile.TemporaryDirectory() as d:
            cap = os.path.join(d, 'r19c')
            os.makedirs(os.path.join(cap, 'metrics'))
            open(os.path.join(cap, 'rec_typing__gboard__light.mp4'), 'w').close()
            out = os.path.join(d, 'p20', 'metrics')
            os.makedirs(os.path.join(out, 'frames'))
            self.assertEqual(M.history_source(cap), ('r19c', 'capdir', cap))
            self.assertEqual(M.history_source(out), ('p20', 'frames', out))
            self.assertEqual(M.history_source('r19c=' + out), ('r19c', 'frames', out))
            self.assertEqual(M.round_label(os.path.join(cap, 'metrics')), 'r19c')
            with self.assertRaises(SystemExit):
                M.history_source(os.path.join(cap, 'metrics'))  # neither recordings nor frames/


# round 23: ACCENT ONSET, STRIP TIMELINE, FRAME GAPS, the new pooled gates -------------------------------

PANEL_BLUE = (90, 120, 230)  # B - R = 140, B > 150: the long-press panel's blue
GRID_BLUE = (100, 130, 235)  # the strip's grid button: blue from frame 0 on, never new


def accent_state(t, panel_at=2.33, full_at=2.36):
    r = [((30, 1560, 90, 1600), GRID_BLUE)]
    if t >= 2.0:  # the 'e' bubble above the strip
        r.append(((200, 1495, 340, 1530), (90, 90, 90)))
    if t >= panel_at:  # the panel grows: a strip of it, then all of it
        r.append(((20, 1330, 680 if t >= full_at else 120, 1480), PANEL_BLUE))
    return {'rects': tuple(r)}


class AccentOnsetTest(unittest.TestCase):
    def test_counts(self):
        times = [round(k * 0.02, 6) for k in range(150)]
        bubble = [600 if t >= 2.0 else 0 for t in times]
        # blue before the bubble (a grid button that changed with the theme, say) is never the panel
        blue = [400 if t < 1.0 else 0 if t < 2.32 else 200 if t < 2.34 else 9100 if t < 2.36 else 10000 for t in times]
        o = M.accent_onset(times, bubble, blue)
        self.assertAlmostEqual(o['bubble_s'], 2.0)
        self.assertAlmostEqual(o['first_ms'], 320, places=6)
        self.assertAlmostEqual(o['full_ms'], 340, places=6)  # 9100 >= 0.9 * 10000
        # no bubble after acc_after_s: nothing
        self.assertIsNone(M.accent_onset(times, [600 if t < 1.0 else 0 for t in times], blue)['first_ms'])
        # fewer than acc_first_px new blue pixels is no panel
        self.assertIsNone(M.accent_onset(times, bubble, [min(v, 149) for v in blue])['first_ms'])

    @needs_imaging
    def test_frames_and_the_grid_button(self):
        r = M.analyse_accent(vfr(accent_state, grid(3.0, 1 / 60)))
        o = r['onset']
        self.assertAlmostEqual(o['bubble_s'], 2.0, delta=1 / 60)
        self.assertAlmostEqual(o['first_ms'], 330, delta=1000 / 60)
        self.assertAlmostEqual(o['full_ms'], 360, delta=1000 / 60)
        self.assertIn('frame_gaps', r)

    def test_verdict_line(self):
        def rec(first, full):
            return {'onset': {'bubble_s': 2.0, 'first_ms': first, 'full_ms': full}, 'panel_last_frame': 'words'}
        v = M.verdicts({'rec_accent_cursor': {('gboard', 'light'): rec(346, 366), ('frog', 'light'): rec(294, 327),
                                              ('gboard', 'dark'): rec(314, 335), ('frog', 'dark'): rec(309, 331)}})
        on = [l for l in v if l.startswith('ACCENT ONSET')]
        self.assertEqual(on[0], "ACCENT ONSET (light): the panel after the 'e' bubble (bubble Gboard 2.000, Frog 2.000 s) Gboard "
                                "first +346 full +366, Frog first +294 full +327 ms (gate: Frog's first within 10 ms of Gboard's; "
                                "the pooled medians decide): FAIL")
        self.assertTrue(on[1].endswith('pass'), on[1])


def word_state(t, delays=None, ink=INK, bubble_at=()):
    """The strip with the typed word growing: k letters (20 px blocks 10 px apart, centred in the left slot as the
    strip centres a word) from 1.0 + 0.1 k s, the k-th change late by delays[k] ms; a row-1 'o' bubble over the
    strip's right part at the times in bubble_at (start, end)."""
    delays = delays or {}
    k = sum(1 for n in range(1, 6) if t * 1000 >= 1000 + 100 * n + delays.get(n, 0))
    r = [((0, 1520, 1079, 1640), (236, 236, 239))]
    x = 260 - (30 * k - 10) // 2
    r += [((x + 30 * j, 1560, x + 30 * j + 19, 1590), ink) for j in range(k)]
    st = {'rects': tuple(r)}
    if any(a <= t < b for a, b in bubble_at):
        st['bubbles'] = ['o']
    return st


@needs_imaging
class StripTimelineTest(unittest.TestCase):
    @staticmethod
    def timeline(state, clock_ms=500.0):
        fr = vfr(state, grid(2.0, 1 / 60))
        tl = M.StripTimeline(fr.luma(0))
        for i in range(len(fr)):
            tl.add(fr.times[i], i, fr.luma(i))
        return tl.result(clock_ms)

    def test_states_and_bubbles(self):
        r = self.timeline(lambda t: word_state(t, bubble_at=((1.12, 1.18), (1.33, 1.41))))
        # frame 0 and the five words: a bubble coming and going over the strip is no state
        self.assertEqual(len(r['states']), 6)
        self.assertEqual(len(r['groups']), 6)
        self.assertAlmostEqual(r['states'][1]['script_s'], 1.1 - 0.5, delta=1 / 60)
        self.assertNotIn('_slot', M._public(r)['groups'][0])

    def test_pairs_by_the_typed_word_and_a_late_state(self):
        G = {'strip_timeline': self.timeline(word_state)}
        F = {'strip_timeline': self.timeline(lambda t: word_state(t, {3: 60}))}
        pairs = M.strip_timeline_pairs(G, F)
        self.assertEqual(len(pairs), 5)
        self.assertEqual([round(p['ms'] / (1000 / 60)) for p in pairs], [0, 0, 4, 0, 0])  # 60 ms: 3.6 frames
        v = M.verdicts({'rec_rollover': {('gboard', 'light'): G, ('frog', 'light'): F}})
        (line,) = [l for l in v if l.startswith('STRIP TIMELINE')]
        self.assertTrue(line.startswith('STRIP TIMELINE (rollover light): 5 word states paired of Gboard 5, Frog 5; '
                                        'Frog - Gboard median +0, worst +67 ms (Gboard 0.800 s); late > 50 ms: 0.800 +67'), line)
        self.assertTrue(line.endswith('; gate: none late): FAIL'), line)
        v = M.verdicts({'rec_rollover': {('gboard', 'light'): G, ('frog', 'light'): G}})
        self.assertTrue([l for l in v if l.startswith('STRIP TIMELINE')][0].endswith('pass'))

    def test_another_word_is_not_paired(self):
        G = {'strip_timeline': self.timeline(word_state)}
        # Frog's third word is wider by half (another word): it stays unpaired, the others pair in order
        def other(t):
            st = word_state(t)
            if 1.3 <= t < 1.4:
                st = dict(st, rects=st['rects'][:1] + (((175, 1560, 345, 1590), INK),))
            return st
        pairs = M.strip_timeline_pairs(G, {'strip_timeline': self.timeline(other)})
        self.assertEqual([round(p['gboard_s'], 2) for p in pairs], [0.6, 0.7, 0.9, 1.0])
        # no clock: no pairs
        self.assertIsNone(M.strip_timeline_pairs(G, {'strip_timeline': self.timeline(word_state, None)}))


class FrameGapsTest(unittest.TestCase):
    def test_gaps_while_something_animates(self):
        times = [0, 0.016, 0.074, 0.090, 0.300, 0.316, 0.380, 0.600]
        active = [None, 'bubble', None, None, 'trail', None, 'trail', None]
        gaps = M.frame_gaps(times, active, [250.0])
        self.assertEqual([(g['from_s'], round(g['ms']), g['why']) for g in gaps],
                         [(0.016, 58, 'bubble'), (0.316, 64, 'key'), (0.38, 220, 'trail')])
        # 0.090 -> 0.300 is within 300 ms after the event but longer than gap_rest_ms: the screen at rest
        self.assertEqual(len(M.frame_gaps(times, [None] * 8)), 0)

    def test_report_only_line(self):
        g = [{'from_s': 3.188, 'to_s': 3.246, 'ms': 58.0, 'why': 'bubble'}]
        v = M.verdicts({'rec_rollover': {('gboard', 'dark'): {'frame_gaps': []}, ('frog', 'dark'): {'frame_gaps': g}}})
        self.assertIn('FRAME GAPS (rollover dark): Gboard 0; Frog 1 (3.188->3.246 58 bubble) (frame intervals > 45 ms '
                      'while a bubble or a trail shows or within 300 ms after a touch event; recording s; report only)', v)

    @needs_imaging
    def test_typing_a_still_bubble(self):
        r = M.analyse_typing(vfr(typing_state, grid(2.0, 1 / 60)), taps=TAPS)
        # 'h' shows from 533 ms (517 on the 60 Hz grid's next frame); 'e' replaces it 100 ms later, no frame between
        self.assertIn('bubble', [g['why'] for g in r['frame_gaps'] if abs(g['from_s'] - 0.533) < 0.01])
        self.assertTrue(r['strip_timeline']['states'])


class PooledRound23Test(unittest.TestCase):
    @staticmethod
    def rnd(g_last, f_last, g_live, f_live, g_acc, f_acc):
        def glide(last, live):
            return {'strokes': [{'onset_ms': 80, 'last_to_slots_ms': a, 'up_to_slots_ms': None if a is None else a + 50,
                                 'live': {'changes_ms': c}} for a, c in zip(last, live)]}
        return {'rec_glide': {('gboard', 'light'): glide(g_last, g_live), ('frog', 'light'): glide(f_last, f_live)},
                'rec_accent_cursor': {('gboard', 'light'): {'onset': {'first_ms': g_acc, 'full_ms': g_acc + 20}},
                                      ('frog', 'light'): {'onset': {'first_ms': f_acc, 'full_ms': f_acc + 30}}}}

    def test_lone_word_live_changes_and_accent_onset(self):
        rounds = [('r21c', self.rnd([0, 44], [70, 80], [[100, 200], [90]], [[105, 210], [95]], 334, 343)),
                  ('r22c', self.rnd([65, 57], [80, 90], [[130, 200], [90]], [[100, 210], [95]], 360, 317)),
                  ('r22d', self.rnd([30, 21], [74, None], [[100, 200, 300], [90]], [[110], [95]], 346, 294))]
        lines, recs = M.pooled_verdicts(rounds)
        by = {(r['gate'], r['component'], r['part']): r for r in recs}
        lw = by[('LONE WORD AFTER LIFT', 'last growth -> three slots', 'light')]
        self.assertEqual(lw['pooled'], {'gboard': 37.0, 'frog': 80.0})
        self.assertTrue(lw['gboard_variable'])  # 22, 61, 25.5
        self.assertEqual(by[('LONE WORD AFTER LIFT', 'scripted UP -> three slots', 'both')]['pooled']['gboard'], 87.0)
        lc = by[('LIVE CHANGES', 'first change', 'light stroke 1')]
        self.assertEqual(lc['now_component_verdict'], 'pass')  # 110 against 100
        self.assertEqual(lc['now_verdict'], 'FAIL')  # 1 change against Gboard's 3: the count fails whatever the timing
        self.assertTrue(lc['gboard_variable'])  # 100, 130, 100
        acc = by[('ACCENT ONSET', 'first panel frame', 'both')]
        self.assertEqual(acc['pooled'], {'gboard': 346, 'frog': 317})
        self.assertIn('POOLED ACCENT ONSET first panel frame (both): r22d Gboard 346.0, Frog 294.0: FAIL; pooled over r21c r22c '
                      'r22d Gboard 346.0, Frog 317.0 (gate: within 10.0): FAIL; Gboard per round 334.0 360.0 346.0: '
                      'Gboard-variable (moves 26.0 > 10.0)', lines)
        # the full panel frame is pooled report only: no verdict, no Gboard-variable mark
        full = by[('ACCENT ONSET', 'full panel frame', 'both')]
        self.assertEqual(full['pooled'], {'gboard': 366, 'frog': 347})
        self.assertEqual((full['now_verdict'], full['pooled_verdict'], full['gboard_variable']),
                         ('report only', 'report only', False))
        self.assertIn('POOLED ACCENT ONSET full panel frame (both): r22d Gboard 366.0, Frog 324.0; pooled over r21c r22c '
                      'r22d Gboard 366.0, Frog 347.0 (report only); Gboard per round 354.0 380.0 366.0: moves 26.0', lines)


# round-24 sections ---------------------------------------------------------------------------------------

def emoji_arrays(kind=None, bubble=False, dx=0, bg=236):
    """A screen's (rgb, luma) as int16 arrays: the strip's background, an emoji in the centre slot ('heart': a warm
    disc with a dark spot, 'fox': an orange square with a white band, 'blue': the heart's disc in blue; dx moves it),
    and with bubble a row-1 bubble over the slot (grey in row1_band and over the whole slot; a pair (x0, x1): over
    those columns only, as a t or y bubble covers part of it)."""
    np = M._np()
    rgb = np.full((H, W, 3), bg, dtype='int16')
    yy, xx = np.mgrid[1548:1612, 480:600]
    if kind in ('heart', 'blue'):
        disc = (xx - 537 - dx) ** 2 + (yy - 1580) ** 2 <= 27 ** 2
        rgb[1548:1612, 480:600][disc] = (170, 100, 70) if kind == 'heart' else (60, 110, 220)
        rgb[1570:1580, 530 + dx:540 + dx] = (90, 40, 30)
    elif kind == 'fox':
        rgb[1555:1606, 510 + dx:565 + dx] = (240, 120, 20)
        rgb[1585:1592, 510 + dx:565 + dx] = (250, 250, 250)
    if bubble:
        a, b = (470, 610) if bubble is True else bubble
        rgb[1480:1612, a:b] = (200, 200, 200)
    luma = rgb.mean(2).astype('int16')
    return rgb, luma


def emoji_runs(seq, clock_ms=0.0):
    """EmojiMoments over (time s, kind, bubble) frames, frame 0 at rest."""
    base = emoji_arrays()
    em = M.EmojiMoments(base[1])
    for i, (t, kind, bubble) in enumerate(seq):
        rgb, luma = emoji_arrays(kind, bubble)
        em.add(t, i, rgb, luma)
    return em.result(clock_ms)


@needs_imaging
class EmojiMomentsTest(unittest.TestCase):
    def test_same_emoji_by_crop(self):
        a = M.emoji_crop(emoji_arrays('heart')[0])
        self.assertTrue(M.emoji_same(a, M.emoji_crop(emoji_arrays('heart', dx=2)[0]))[2])  # a shift within emoji_shift
        self.assertTrue(M.emoji_same(a, M.emoji_crop(emoji_arrays('heart', bg=28)[0]))[2])  # the dark theme's strip
        iou, rgb, same = M.emoji_same(a, M.emoji_crop(emoji_arrays('blue')[0]))
        self.assertGreater(iou, 0.95)  # the same shape in another colour
        self.assertFalse(same)
        self.assertFalse(M.emoji_same(a, M.emoji_crop(emoji_arrays('fox')[0]))[2])

    def test_runs_bridge_a_covering_bubble_and_split_at_another_emoji(self):
        r = emoji_runs([(0.0, None, False), (1.0, 'heart', False), (1.02, 'heart', True), (1.04, 'heart', False),
                        (1.06, None, False), (1.2, 'fox', False), (1.25, 'heart', False), (1.3, None, True), (1.4, None, False)],
                       clock_ms=500.0)
        self.assertEqual([(x['start_s'], x['end_s'], x['first'], x['last']) for x in r],
                         [(1.0, 1.04, 1, 3), (1.2, 1.2, 5, 5), (1.25, 1.25, 6, 6)])
        self.assertAlmostEqual(r[0]['script_start_s'], 0.5)
        self.assertEqual(r[0]['box'], (510, 1553, 564, 1607))
        self.assertNotIn('_crop', M._public(r)[0])
        self.assertIsNone(emoji_runs([(0.0, None, False), (1.0, 'fox', False)], None)[0]['script_start_s'])

    def test_a_partly_covering_bubble_still_splits_at_another_emoji(self):
        t_bubble = (470, 546)  # a t bubble: the box's columns up to x 554 covered, the emoji's right side visible
        # the heart under the bubble, then the fox under it: two runs; the heart again under it: a third
        r = emoji_runs([(0.0, None, False), (1.0, 'heart', False), (1.02, 'heart', t_bubble), (1.04, 'fox', t_bubble),
                        (1.06, 'fox', t_bubble), (1.08, 'heart', t_bubble)])
        self.assertEqual([(x['first'], x['last']) for x in r], [(1, 2), (3, 4), (5, 5)])
        # the emoji gone from the visible columns under the bubble ends the run; the next heart is a new one
        r = emoji_runs([(0.0, None, False), (1.0, 'heart', False), (1.02, None, t_bubble), (1.04, 'heart', False)])
        self.assertEqual([(x['first'], x['last']) for x in r], [(1, 1), (3, 3)])
        # too little of the emoji visible to tell (a bubble over most of it): the run bridges as under a full cover
        r = emoji_runs([(0.0, None, False), (1.0, 'heart', False), (1.02, None, (470, 560)), (1.04, 'fox', (470, 560)),
                        (1.06, 'heart', False)])
        self.assertEqual([(x['first'], x['last']) for x in r], [(1, 4)])

    def test_box_visible_columns(self):
        base = emoji_arrays()[1]
        self.assertTrue(M.emoji_box_visible(emoji_arrays('heart')[1], base).all())
        vis = M.emoji_box_visible(emoji_arrays('heart', (470, 546))[1], base)
        self.assertEqual((len(vis), int(vis.argmax()) + 480), (120, 554))  # 546 - 1 + tl_pad 8 covered
        self.assertTrue(M.emoji_box_covered(emoji_arrays('heart', (470, 546))[1], base))

    def test_pairs_and_the_gate(self):
        G = emoji_runs([(0.0, None, False), (1.0, 'heart', False), (1.1, None, False), (1.5, 'fox', False), (1.6, None, False)])
        F = emoji_runs([(0.0, None, False), (0.94, 'heart', False), (1.0, None, False), (1.55, 'fox', False), (1.6, None, False),
                        (2.0, 'heart', False), (2.1, None, False)], clock_ms=-10.0)
        pairs, lone, extra, clock = M.pair_emoji_runs(G, F)
        self.assertEqual(clock, 'script')
        self.assertEqual([(round(p['ms']), p['same']) for p in pairs], [(-50, True), (60, True)])
        self.assertEqual((lone, [x['start_s'] for x in extra]), ([], [2.0]))
        v = M._emoji_moment_verdicts({'rec_rollover': {('gboard', 'light'): {'emoji_runs': G}, ('frog', 'light'): {'emoji_runs': F}}})
        self.assertIn("EMOJI MOMENTS (rollover light): centre-slot emoji runs Gboard 2, Frog 3; 2 of 2 Gboard runs paired with "
                      "the same emoji within 100 ms (pairs Gboard / Frog start..end script s, Frog - Gboard ms, same emoji: "
                      "1.000..1.000 / 0.950..0.950 -50 yes, 1.500..1.500 / 1.560..1.560 +60 yes; Gboard unpaired: none; Frog's "
                      "extra runs: 2.010..2.010; gate: every Gboard run paired with a Frog run of the same emoji starting within "
                      "100 ms on the script clock): pass", v)
        # Frog's fox 120 ms late, its heart another emoji: paired, both fail the gate
        F2 = emoji_runs([(0.0, None, False), (1.0, 'blue', False), (1.1, None, False), (1.62, 'fox', False)])
        line = next(l for l in M._emoji_moment_verdicts({'rec_typing': {('gboard', 'dark'): {'emoji_runs': G}, ('frog', 'dark'): {'emoji_runs': F2}}})
                    if l.startswith('EMOJI MOMENTS'))
        self.assertIn('0 of 2 Gboard runs paired', line)
        self.assertIn('1.000..1.000 / 1.000..1.000 +0 no, 1.500..1.500 / 1.620..1.620 +120 yes', line)
        self.assertTrue(line.endswith('FAIL'), line)
        # a Gboard run with no Frog run near it
        line = next(l for l in M._emoji_moment_verdicts({'rec_glide': {('gboard', 'light'): {'emoji_runs': G}, ('frog', 'light'): {'emoji_runs': []}}})
                    if l.startswith('EMOJI MOMENTS'))
        self.assertIn('Gboard unpaired: 1.000..1.000 1.500..1.500', line)
        self.assertTrue(line.endswith('FAIL'))
        # only Frog shows one (no clock): nothing to match, its run listed as extra
        line = next(l for l in M._emoji_moment_verdicts({'rec_glide': {('gboard', 'dark'): {'emoji_runs': []},
                                                                       ('frog', 'dark'): {'emoji_runs': F2[:1]}}}))
        self.assertIn("Gboard unpaired: none; Frog's extra runs: 1.000..1.000", line)
        self.assertIn('runs Gboard 0, Frog 1; no Gboard reference (Gboard shows no emoji here, Frog\'s runs are not gated);', line)
        self.assertTrue(line.endswith('pass'), line)
        line = next(l for l in M._emoji_moment_verdicts({'rec_rollover': {('gboard', 'light'): {'emoji_runs': G}, ('frog', 'light'): {'emoji_runs': F}}}))
        self.assertNotIn('no Gboard reference', line)
        # no emoji on either: no line
        self.assertFalse([l for l in M._emoji_moment_verdicts({'rec_glide': {('gboard', 'light'): {'emoji_runs': []},
                                                               ('frog', 'light'): {'emoji_runs': []}}}) if l.startswith('EMOJI')])

    def test_the_emoji_suggest_still(self):
        a, b, c = (M.still_emoji(emoji_arrays(k)[0]) for k in ('heart', 'heart', 'fox'))
        self.assertIsNone(M.still_emoji(emoji_arrays()[0]))
        v = M._emoji_moment_verdicts({'emoji_suggest': {('gboard', 'light'): {'emoji_runs': [a]}, ('frog', 'light'): {'emoji_runs': [b]}}})
        self.assertIn('EMOJI MOMENTS (emoji_suggest light): centre-slot emoji Gboard x510-564 y1553-1607 (2189 px), Frog '
                      'x510-564 y1553-1607 (2189 px); same emoji yes (overlap 1.00, colour 0.0) (gate: Frog shows Gboard\'s '
                      'emoji): pass', v)
        v = M._emoji_moment_verdicts({'emoji_suggest': {('gboard', 'light'): {'emoji_runs': [a]}, ('frog', 'light'): {'emoji_runs': [c]}}})
        self.assertTrue(v[0].endswith('FAIL'), v)

    def test_analysers_keep_the_runs(self):
        r = M.analyse_rollover(vfr(rollover_state, grid(1.2, 1 / 60)), taps=ROLL_TAPS)
        self.assertEqual(r['emoji_runs'], [])


@needs_imaging
class NewerBubblePartTest(unittest.TestCase):
    TAPS = [{'down_ms': 1000, 'up_ms': 1100, 'key': 'u'}, {'down_ms': 1070, 'up_ms': 1170, 'key': 'i'},
            {'down_ms': 1140, 'up_ms': 1240, 'key': 'p'}, {'down_ms': 1210, 'up_ms': 1310, 'key': 's'}]

    @staticmethod
    def bands(*runs_):
        """bubble_bands' arrays with (row, x0, x1) column runs set."""
        np = M._np()
        out = [np.zeros(W, dtype=bool) for _ in range(3)]
        for row, a, b in runs_:
            out[row - 1][a:b + 1] = True
        return tuple(out)

    def lag(self, frames):
        """frames: (script ms, pressed keys, bubble_scan's keys, bands); frame 0 at rest."""
        rest = {k: 100.0 for k in M.key_centres()}
        times = [0.0] + [ms / 1000 for ms, _, _, _ in frames]
        contrasts = [rest] + [{k: 30.0 if k in pr else 100.0 for k in rest} for _, pr, _, _ in frames]
        keysets = [[]] + [list(k) for _, _, k, _ in frames]
        bands = [self.bands()] + [b for _, _, _, b in frames]
        n = len(times)
        return M.newer_bubble_lag(times, contrasts, keysets, [set()] * n, [[]] * n, self.TAPS, 0.0, bands=bands)

    def test_a_newer_bubble_half_under_the_older_one_counts(self):
        # r23c light: u's bubble x 647-751 and i's overlapping it read as one run 647-858, bubble_scan's key u
        frames = [(1080, 'ui', 'u', self.bands((1, 647, 858)))]
        self.assertEqual(self.lag(frames)['lags'], [])
        # without the bands (the round-23 reading) the pressed i is a lag frame
        r = M.newer_bubble_lag([0.0, 1.08], [{k: 100.0 for k in M.key_centres()}, {'u': 30.0, 'i': 30.0}], [[], ['u']],
                               [set(), set()], [[], []], self.TAPS, 0.0)
        self.assertEqual([a['key'] for a in r['lags']], ['i'])

    def test_a_rising_row2_bubble_counts(self):
        # s's bubble crossing row2_band 55 px wide, narrower than row2_min_w, beside p's bubble
        self.assertEqual(self.lag([(1230, 's', 'p', self.bands((1, 946, 1052), (2, 191, 246)))])['lags'], [])

    def test_a_pressed_key_without_a_bubble_is_still_lag(self):
        # i pressed, only u's bubble (its columns end before i's own)
        (a,) = self.lag([(1080, 'ui', 'u', self.bands((1, 647, 751))), (1100, 'i', '', self.bands()),
                         (1120, 'i', 'i', self.bands((1, 754, 858)))])['lags']
        self.assertEqual((a['key'], a['frames']), ('i', [1.08, 1.1]))
        self.assertAlmostEqual(a['ms'], 40)

    def test_bubbles_on_both_neighbours_are_not_the_key_s(self):
        # i (x 756-864) pressed, u's and o's bubbles up, i's not: r23c widths (104-112 px) reach at most i's edge
        b = self.bands((1, 650, 754), (1, 862, 966))
        self.assertFalse(M.bubble_part(b, 'i'))
        # even 160 px wide neighbours (48 % of i's columns between them) leave its middle third: still no bubble
        b = self.bands((1, 622, 782), (1, 838, 998))
        self.assertGreaterEqual(float(b[0][756:864].mean()), 0.4)
        self.assertFalse(M.bubble_part(b, 'i'))
        (a,) = self.lag([(1080, 'ui', 'uo', b), (1120, 'i', 'i', self.bands((1, 754, 858)))])['lags']
        self.assertEqual((a['key'], a['frames']), ('i', [1.08]))

    def test_bubble_part_and_bands(self):
        b = self.bands((1, 647, 858))
        self.assertTrue(M.bubble_part(b, 'u'))
        self.assertTrue(M.bubble_part(b, 'i'))
        self.assertFalse(M.bubble_part(b, 'o'))  # x 864-972: none of its columns
        self.assertFalse(M.bubble_part(self.bands((1, 750, 790)), 'i'))  # 35 of its 108 columns: under 0.4
        self.assertFalse(M.bubble_part(b, 'space'))

    @needs_imaging
    def test_bands_read_the_bubbles(self):
        np = M._np()
        base = np.full((H, W), 236, dtype='int16')
        lum = base.copy()
        lum[1500:1530, 647:859] = 253  # two touching row-1 bubbles
        lum[1640:1660, 191:247] = 253  # a row-2 bubble's narrow chord
        self.assertEqual(M.bubble_scan(lum, base)[0], ['u'])  # one run, one key; the chord is too narrow
        b = M.bubble_bands(lum, base)
        self.assertEqual([M.bubble_part(b, k) for k in 'uios'], [True, True, False, True])


@needs_imaging
class GlideTextAndCadenceTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        # the word reaches the field 50 ms after the last growth; three slots come a frame after the lift (glide_state);
        # from the lift on, every other frame interval is 70 ms (the frames fall on a coarser clock)
        def state(t):
            st = glide_state(t)
            if t >= T_LIFT + 0.05 - 1e-9:
                st = dict(st, rects=tuple(field_rects([(16, 124)])))
            return st
        times = [t for t in grid(2.1, STEP) if t <= T_LIFT + 1e-9 or int(round(t / STEP)) % 2 == 0]
        cls.s = M.analyse_glide(vfr(state, times))['strokes'][0]

    def test_text_then_three_slots(self):
        s = self.s
        self.assertAlmostEqual(s['text_s'], T_LIFT + 2 * STEP, delta=1e-6)  # the first frame from 50 ms on: 70 ms later
        self.assertGreater(s['text_s'], s['slots_s'] - 1e-9)

    def test_settled(self):
        self.assertAlmostEqual(self.s['settled_s'], self.s['slots_s'], delta=1e-6)  # the slots come whole
        # the alternatives fade in over two frames: three_slots passes on the first, the strip settles on the third
        def fade(t):
            st = glide_state(t)
            k = int(round((t - T_LIFT) / STEP))
            if 1 <= k <= 2:
                st = dict(st, slots_ink=(150, 150, 150) if k == 1 else (95, 95, 95))
            return st
        s = M.analyse_glide(vfr(fade, grid(2.1, STEP)))['strokes'][0]
        self.assertAlmostEqual(s['slots_s'], T_LIFT + STEP, delta=1e-6)
        self.assertAlmostEqual(s['settled_s'], T_LIFT + 3 * STEP, delta=1e-6)

    def test_cadence_before_and_after_the_lift(self):
        c = self.s['cadence']
        self.assertTrue(c['before_ms'])
        self.assertAlmostEqual(M._median(c['before_ms']), STEP * 1000, delta=1)
        self.assertTrue(c['after_ms'])
        self.assertTrue(all(v > 45 for v in c['after_ms'][1:]), c['after_ms'])

    def test_lines(self):
        def gl(text, slots, before, after, settled=None):
            return {'strokes': [{'text_s': text, 'slots_s': slots, 'settled_s': settled or slots,
                                 'cadence': {'before_ms': before, 'after_ms': after}}]}
        res = {'rec_glide': {('gboard', 'light'): gl(2.75, 2.75, [17, 33, 17], [17, 17]),
                             ('frog', 'light'): gl(2.637, 2.802, [17, 52, 17, 73], [53, 16, 61])}}
        v = M._glide_text_verdicts(res['rec_glide']) + M._glide_cadence_verdicts(res['rec_glide'])
        self.assertIn("GLIDE TEXT TO SLOTS (light): text -> three slots stroke 1 Gboard 2.750 -> 2.750 (+0), Frog 2.637 -> "
                      "2.802 (+165) (recording s and ms; text: the first frame whose field text changes from the stroke's first "
                      "trail frame on; three slots: the first three-slot frame from its last growth on, the frame the post-lift "
                      "strip s row reports; settled: the first frame from there whose strip the next frame no longer "
                      "changes, when later; negative ms: the word reaches the field after the slots show; report only)", v)
        # the word reaching the field a frame after the slots (the r23c recapture's Gboard stroke 2): a negative interval
        neg = M._glide_text_verdicts({('gboard', 'light'): gl(4.406, 4.279, [], []), ('frog', 'light'): gl(4.701, 4.938, [], [])})
        self.assertIn('stroke 1 Gboard 4.406 -> 4.279 (-127), Frog 4.701 -> 4.938 (+237)', neg[0])
        self.assertIn('GLIDE FRAME CADENCE (light): stroke 1 Gboard before the lift median 17, 0 of 3 over 45, after median 17, '
                      '0 of 2 over 45; Frog before the lift median 34, 2 of 4 over 45 (52 73), after median 53, 2 of 3 over 45 '
                      '(53 61) (frame intervals ms while the trail shows, split at the last growth frame; report only)', v)
        res['rec_glide'][('frog', 'light')] = gl(2.671, 2.802, [], [], settled=2.818)
        self.assertIn('Frog 2.671 -> 2.802 (+131; settled 2.818, +147) (recording s', M._glide_text_verdicts(res['rec_glide'])[0])


@needs_imaging
class ThumbTest(unittest.TestCase):
    @staticmethod
    def screen(y0, y1, colour, bg=(238, 237, 244), x0=1068, glyph=False, band=None):
        np = M._np()
        a = np.empty((H, W, 3), dtype='int16')
        a[:] = bg
        if band:  # the emoji panel's header band above its content (y 1240-1274), across the track too
            a[1240:1275] = band
        a[y0:y1 + 1, x0:1080] = colour
        if glyph:  # an emoji reaching the right edge's reference column, not the thumb
            a[1400:1440, 1040:1066] = (240, 160, 30)
        return a

    def test_scroll_thumb(self):
        t = M.scroll_thumb(self.screen(588, 1531, (150, 150, 158)), G['theme_track_y'])
        self.assertEqual(t, {'y': (588, 1531), 'x': (1068, 1079), 'rgb': (150, 150, 158)})
        t = M.scroll_thumb(self.screen(1275, 1301, (104, 105, 107), bg=(12, 14, 19), glyph=True), G['emoji_thumb_y'])
        self.assertEqual(t, {'y': (1275, 1301), 'x': (1068, 1079), 'rgb': (104, 105, 107)})
        # the header band (taller than the thumb, flat, unlike the content) is not the thumb
        t = M.scroll_thumb(self.screen(1276, 1301, (149, 149, 149), bg=(255, 255, 255), band=(238, 237, 244)), G['emoji_thumb_y'])
        self.assertEqual(t, {'y': (1276, 1301), 'x': (1068, 1079), 'rgb': (149, 149, 149)})
        self.assertIsNone(M.scroll_thumb(self.screen(0, 0, (238, 237, 244)), G['theme_track_y']))

    def test_theme_panel_thumb_and_the_offline_flag(self):
        res = M.panel_stills({('theme_panel', 'gboard', 'light'): Image.fromarray(self.screen(588, 2411, (162, 162, 170)).astype('uint8')),
                              ('theme_panel', 'frog', 'light'): Image.fromarray(self.screen(588, 1531, (150, 150, 158)).astype('uint8'))})
        v = [l for l in M.verdicts(res) if l.startswith('THEME PANEL THUMB')]
        self.assertEqual(v, ["THEME PANEL THUMB (light): Gboard y588-2411 x1068-1079 RGB 162,162,170 (100% of the track: Gboard "
                             "reference offline), Frog y588-1531 x1068-1079 RGB 150,150,158 (the track y588-2411; a Gboard thumb "
                             "over 95% of it: Gboard reference offline; report only, THEME THUMB gates Frog's dark red)"])
        res['theme_panel'][('gboard', 'light')]['thumb'] = res['theme_panel'][('frog', 'light')]['thumb']
        line = next(l for l in M.verdicts(res) if l.startswith('THEME PANEL THUMB'))
        self.assertIn('Gboard y588-1531 x1068-1079 RGB 150,150,158 (52% of the track), Frog', line)

    def test_emoji_thumb_gate(self):
        def res(fy0, fcol):
            return M.panel_stills({('emoji', 'gboard', 'dark'): Image.fromarray(self.screen(1276, 1301, (104, 105, 107), (12, 14, 19)).astype('uint8')),
                                   ('emoji', 'frog', 'dark'): Image.fromarray(self.screen(fy0, 1301, fcol, (12, 14, 19)).astype('uint8'))})
        v = [l for l in M.verdicts(res(1275, (104, 105, 107))) if l.startswith('EMOJI THUMB')]
        self.assertEqual(v, ["EMOJI THUMB (dark): Gboard y1276-1301 x1068-1079 RGB 104,105,107, Frog y1275-1301 x1068-1079 RGB "
                             "104,105,107 (gate: top, bottom, left and right within 0 px of Gboard's, the colour within 2 per "
                             "channel): FAIL (top 1275 vs 1276)"])
        self.assertTrue(next(l for l in M.verdicts(res(1276, (106, 103, 107))) if l.startswith('EMOJI THUMB')).endswith('pass'))
        line = next(l for l in M.verdicts(res(1276, (108, 105, 107))) if l.startswith('EMOJI THUMB'))
        self.assertTrue(line.endswith('FAIL (colour 108,105,107 vs 104,105,107)'), line)


@needs_imaging
class LateStripStateTest(unittest.TestCase):
    def test_late_state_identity(self):
        def timeline(state):
            fr = vfr(state, grid(2.0, 1 / 60))
            tl = M.StripTimeline(fr.luma(0))
            for i in range(len(fr)):
                tl.add(fr.times[i], i, fr.luma(i), fr.rgb(i))
            return tl.result(500.0)
        G = {'strip_timeline': timeline(word_state)}
        F = {'strip_timeline': timeline(lambda t: word_state(t, {3: 60}, bubble_at=((1.38, 1.45),)))}
        v = [l for l in M.verdicts({'rec_rollover': {('gboard', 'dark'): G, ('frog', 'dark'): F}}) if l.startswith('LATE STRIP')]
        self.assertEqual(len(v), 1, v)
        g3 = next(x for x in G['strip_timeline']['groups'] if abs(x['script_s'] - 0.8) < 0.01)
        f3 = next(x for x in F['strip_timeline']['groups'] if abs(x['script_s'] - 0.867) < 0.01)
        self.assertEqual(f3['clean'], f3['frame'])  # its first frame shows no bubble yet
        self.assertTrue(v[0].startswith('LATE STRIP STATE (rollover dark): Gboard 0.800 / Frog 0.867 script s (+67 ms): Gboard '
                                        'frame %d at 1.300 s, Frog frame %d at 1.367 s; slots Gboard %s (frame %d), Frog '
                                        % (g3['frame'], f3['frame'], M.slot_boxes_str(g3['slots']), g3['clean'])), v[0])
        self.assertIn('Frog 220-299/1560-1590 (frame %d)' % f3['frame'], v[0])  # the three letters' blocks, no bubble
        self.assertTrue(v[0].endswith("(ink box per slot x0-x1/y0-y1, read at the state's frame with the fewest bubble-covered "
                                      "columns; report only)"))
        # no late state: no line
        self.assertFalse([l for l in M.verdicts({'rec_rollover': {('gboard', 'dark'): G, ('frog', 'dark'): G}})
                          if l.startswith('LATE STRIP')])


class PooledRound24Test(unittest.TestCase):
    def test_pooled_rollover_space_bubble(self):
        def rnd(g, f):
            return {'rec_rollover': {('gboard', 'light'): {'word_final_after_space': [{'key': 'e', 'ms': v} for v in g]},
                                     ('frog', 'light'): {'word_final_after_space': [{'key': 'e', 'ms': v} for v in f]}}}
        rounds = [('r22d', rnd([36, 19], [40, 30])), ('r23c', rnd([71], [30, 17]))]
        lines, recs = M.pooled_verdicts(rounds)
        self.assertIn('POOLED ROLLOVER SPACE BUBBLE (light): r23c Gboard 71, Frog 24: FAIL; pooled over r22d r23c Gboard 36, '
                      'Frog 30 (gate: within 40 and the gate\'s other conditions): pass; Gboard per round 28 71: Gboard-variable '
                      '(moves 44 > 40)', lines)
        lines, _ = M.pooled_verdicts([('r22d', rnd([36, 19], [40, 30])), ('r23c', rnd([30], [-5, -10]))])
        line = next(l for l in lines if l.startswith('POOLED ROLLOVER SPACE BUBBLE (light)'))
        self.assertIn("(r23c Frog's median -8 ms, the gate wants > 0; the gate fails whatever the timing)", line)


# strip_trace ---------------------------------------------------------------------------------------------

T1, T2 = 1_000_000_000, 2_000_000_000


def ln(t0, ms, msg):
    return '12-10 10:00:00.000  1234  1250 D FrogStrip: t=%d ev=%s' % (t0 + int(round(ms * 1e6)), msg)


FIXTURE = '\n'.join([
    '--------- beginning of main',
    ln(T1, -50, 'field'),
    ln(T1, -50, 'prio thread=main nice=-2'),
    # first letter 1: a prefetch replaced by the strip's request, a learn task ahead of it
    ln(T1, 0, 'key kind=STANDARD'),
    ln(T1, 0.5, 'commit len=1'),
    ln(T1, 0.6, 'first since=1000'),
    ln(T1, 0.8, 'ask id=7 kind=prefetch typed=#1 ctx=none'),
    ln(T1, 2.0, 'ask id=8 kind=request typed=#1 ctx=set'),
    ln(T1, 2.0, 'coalesced id=7 by=8'),
    ln(T1, 11.0, 'task name=learn ms=9.00 cpu=8.00 wait=1.00'),
    ln(T1, 12.0, 'drain id=8 wait=10.00 age=10.00'),
    ln(T1, 20.0, 'done id=8 ms=8.00 cpu=5.00'),
    ln(T1, 30.0, 'deliver id=8 delay=10.00'),
    ln(T1, 30.5, 'offer step=wait typed=#1 answer=#1 until=1060'),
    ln(T1, 30.6, 'hold what=start'),
    ln(T1, 60.0, 'floor'),
    ln(T1, 60.2, 'offer step=show typed=#1 answer=#1'),
    ln(T1, 60.3, 'show typed=#1 answer=#1 stale=0'),
    ln(T1, 70.0, 'frame vsync=%d after=9.70' % (T1 + 70_000_000)),
    ln(T1, 100.0, 'key kind=STANDARD'),
    ln(T1, 100.4, 'commit len=2'),
    ln(T1, 100.5, 'ask id=9 kind=prefetch typed=#2 ctx=set'),
    ln(T1, 200.0, 'task name=save ms=5.00 cpu=5.00 wait=0.10'),
    # first letter 2: debug build (letters logged), nothing ahead of it
    ln(T2, 0, 'key kind=STANDARD'),
    ln(T2, 1.0, 'commit len=1'),
    ln(T2, 1.1, 'first since=2000'),
    ln(T2, 1.5, 'ask id=20 kind=prefetch typed=h ctx=none'),
    ln(T2, 3.5, 'drain id=20 wait=1.00 age=2.00'),
    ln(T2, 5.5, 'done id=20 ms=2.00 cpu=2.00'),
    ln(T2, 7.5, 'deliver id=20 delay=2.00'),
    ln(T2, 100.0, 'show typed=h answer=h stale=1'),
    ln(T2, 110.0, 'frame vsync=%d after=10.00' % (T2 + 110_000_000)),
    'garbage line without a trace',
]) + '\n'


class StripTraceTest(unittest.TestCase):
    def setUp(self):
        self.recs = S.first_letters(S.parse(FIXTURE.splitlines()))

    def test_parses_logcat_lines(self):
        e = S.parse_line(ln(T1, 12.0, 'drain id=8 wait=10.00 age=-'))
        self.assertEqual((e['t'], e['ev'], e['id'], S.num(e['wait']), S.num(e['age'])), (T1 + 12_000_000, 'drain', '8', 10.0, None))
        self.assertIsNone(S.parse_line('--------- beginning of main'))
        self.assertEqual(S.typed_len('#3'), 3)
        self.assertEqual(S.typed_len('hel'), 3)

    def test_first_letter_timeline(self):
        self.assertEqual(len(self.recs), 2)
        r = self.recs[0]
        self.assertEqual((r['ask_id'], r['ask_kind'], r['answer_id']), ('7', 'prefetch', '8'))
        self.assertAlmostEqual(r['commit'], 0.5)
        self.assertAlmostEqual(r['drain'], 12.0)
        self.assertAlmostEqual(r['drain_wait'], 10.0)
        self.assertAlmostEqual(r['done'], 20.0)
        self.assertAlmostEqual(r['starved'], 3.0)
        self.assertAlmostEqual(r['deliver_delay'], 10.0)
        self.assertAlmostEqual(r['show'], 60.3)
        self.assertAlmostEqual(r['vsync'], 70.0)
        self.assertEqual([(o['ev'], o['step']) for o in r['offers']], [('offer', 'wait'), ('hold', 'start'), ('floor', None), ('offer', 'show')])
        self.assertEqual([t['name'] for t in r['tasks']], ['learn'])  # save ran long after the answer
        self.assertAlmostEqual(r['tasks'][0]['start'], 2.0)
        self.assertTrue(self.recs[1]['show_stale'])

    def test_medians(self):
        m = S.medians(self.recs)
        self.assertAlmostEqual(m['commit'], 0.75)
        self.assertAlmostEqual(m['ask'], 1.15)
        self.assertAlmostEqual(m['drain_wait'], 5.5)
        self.assertAlmostEqual(m['starved'], 1.5)
        self.assertAlmostEqual(m['deliver_delay'], 6.0)
        self.assertAlmostEqual(m['show'], 80.15)
        self.assertAlmostEqual(m['vsync'], 90.0)

    def test_cli_report(self):
        with tempfile.NamedTemporaryFile('w', suffix='.log', delete=False) as f:
            f.write(FIXTURE)
        try:
            out = io.StringIO()
            old, sys.stdout = sys.stdout, out
            try:
                S.main([f.name])
            finally:
                sys.stdout = old
        finally:
            os.unlink(f.name)
        text = out.getvalue()
        self.assertIn('first letter 1 (key STANDARD', text)
        self.assertIn('done wall 8.00 cpu 5.00 starved 3.00', text)
        self.assertIn('learn 9.00 ms (wait 1.00, from 2.00)', text)
        self.assertIn('medians over 2 first letters', text)


TASK_FIXTURE = '\n'.join([
    ln(T1, -50, 'field'),
    ln(T1, -40, 'task name=prepare ms=30.00 cpu=29.00 wait=2.00'),  # old format: enqueued -72, started -70
    ln(T1, 0, 'key kind=STANDARD'),
    ln(T1, 0.8, 'ask id=7 kind=prefetch typed=#1 ctx=none'),
    ln(T1, 12.0, 'drain id=7 wait=11.00 age=11.00'),
    '12-10 10:00:00.000  1234  1250 D FrogStrip: task learn q=%.2f s=%.2f e=%.2f' % ((T1 / 1e6) + 1, (T1 / 1e6) + 2, (T1 / 1e6) + 11),
    ln(T2, -10, 'field'),
    ln(T2, 0, 'ask id=20 kind=prefetch typed=#1 ctx=none'),
    't=%d ev=task prefetch q=%.2f s=%.2f e=%.2f' % (T2 + 9_000_000, (T2 / 1e6) + 0.5, (T2 / 1e6) + 6.5, (T2 / 1e6) + 9),
    ln(T2, 20, 'task kind=learn q=%.2f s=%.2f e=%.2f' % ((T2 / 1e6) + 10, (T2 / 1e6) + 12, (T2 / 1e6) + 20)),
]) + '\n'


class StripTraceTaskTest(unittest.TestCase):
    def setUp(self):
        self.evs = S.parse(TASK_FIXTURE.splitlines())

    def test_both_task_formats(self):
        tasks = [e for e in self.evs if e['ev'] == 'task']
        self.assertEqual([t['name'] for t in tasks], ['prepare', 'learn', 'prefetch', 'learn'])
        old, new = tasks[0], tasks[1]
        self.assertEqual((old['q'], old['s'], old['e']), (T1 - 72_000_000, T1 - 70_000_000, T1 - 40_000_000))
        self.assertEqual((new['q'], new['s'], new['e'], new['t']), (T1 + 1_000_000, T1 + 2_000_000, T1 + 11_000_000, T1 + 11_000_000))
        self.assertEqual((S.num(new['ms']), S.num(new['wait'])), (9.0, 1.0))  # what the first letters' task lists read

    def test_first_question_wait_after_each_field(self):
        f1, f2 = S.fields(self.evs)
        self.assertEqual((f1['ask_id'], f1['queue_wait'], f1['wait_from']), ('7', 11.0, 'drain'))
        self.assertAlmostEqual(f1['ask'], 50.8)
        self.assertEqual([(t['kind'], round(t['q'], 2), round(t['s'], 2), round(t['e'], 2)) for t in f1['tasks']],
                         [('learn', 51.0, 52.0, 61.0)])  # prepare was enqueued before the field
        self.assertEqual((f2['ask_id'], f2['queue_wait'], f2['wait_from']), ('20', 6.0, 'task'))  # no drain line: the task's
        self.assertEqual([t['kind'] for t in f2['tasks']], ['prefetch', 'learn'])

    def test_kinds_and_the_report(self):
        k = S.task_kinds(self.evs)
        self.assertEqual(k['learn']['n'], 2)
        self.assertAlmostEqual(k['learn']['wait_median'], 1.5)
        self.assertAlmostEqual(k['learn']['run_max'], 9.0)
        text = S.fields_report(S.fields(self.evs), k)
        self.assertIn('field 1 (t=%d): first question id=7 kind=prefetch at 50.80 ms, queue wait 11.00 ms (from its drain)' % (T1 - 50_000_000), text)
        self.assertIn('  learn        enqueue    51.00  start    52.00  end    61.00  (wait 1.00, run 9.00)', text)
        self.assertIn('prepare n1 wait median 2.00 max 2.00, run median 30.00 max 30.00', text)


R22_TASK_FIXTURE = '\n'.join([
    ln(T1, -50, 'field'),
    # queued with the trace off: wait and enqueue unknown, it started after the field
    ln(T1, -10, 'task name=save ms=5.00 cpu=5.00 wait=- lane=idle queued=- start=%.2f end=%.2f' % (T1 / 1e6 - 15, T1 / 1e6 - 10)),
    ln(T1, 0, 'key kind=STANDARD'),
    ln(T1, 0.8, 'ask id=7 kind=prefetch typed=#1 ctx=none'),
    ln(T1, 12.0, 'drain id=7 wait=3.00 age=11.20 idle=2'),
    ln(T1, 30.0, 'task name=learn ms=9.00 cpu=8.00 wait=1.00 lane=idle queued=%.2f start=%.2f end=%.2f'
       % (T1 / 1e6 + 20, T1 / 1e6 + 21, T1 / 1e6 + 30)),
    ln(T1, 40.0, 'task name=learn ms=4.00 cpu=4.00 wait=3.00 lane=order queued=%.2f start=%.2f end=%.2f'
       % (T1 / 1e6 + 33, T1 / 1e6 + 36, T1 / 1e6 + 40)),
]) + '\n'


class StripTraceR22TaskTest(unittest.TestCase):
    """StripTrace.kt from round 22: `task name= ms= cpu= wait= [lane=] queued= start= end=`, wait and queued `-`
    for a task queued while the trace was off, and a drain's idle=<k>."""

    def setUp(self):
        self.evs = S.parse(R22_TASK_FIXTURE.splitlines())

    def test_queued_start_end_as_logged_and_an_unknown_wait(self):
        save, learn, _ = [e for e in self.evs if e['ev'] == 'task']
        self.assertIsNone(save['q'])
        self.assertEqual((save['s'], save['e']), (T1 - 15_000_000, T1 - 10_000_000))
        self.assertEqual((learn['q'], learn['s'], learn['e'], learn['lane']), (T1 + 20_000_000, T1 + 21_000_000, T1 + 30_000_000, 'idle'))

    def test_fields_kinds_and_report(self):
        (f,) = S.fields(self.evs)
        self.assertEqual((f['queue_wait'], f['wait_from'], f['idle_passed']), (3.0, 'drain', 2))
        self.assertEqual([(t['kind'], t['q'], t['wait'], t['lane']) for t in f['tasks']],
                         [('save', None, None, 'idle'), ('learn', 70.0, 1.0, 'idle'), ('learn', 83.0, 3.0, 'order')])
        k = S.task_kinds(self.evs)
        self.assertEqual((k['save']['n'], k['save']['n_wait'], k['save']['wait_median']), (1, 0, None))  # no 0.00 wait
        self.assertAlmostEqual(k['learn']['wait_median'], 2.0)
        text = S.fields_report([f], k)
        self.assertIn('queue wait 3.00 ms (from its drain), ahead of 2 idle tasks', text)
        self.assertIn('  save         enqueue        -  start    35.00  end    40.00  (wait -, run 5.00, lane idle)', text)
        self.assertIn('save n1 wait median - max - (0 of 1 known), run median 5.00 max 5.00', text)


GAP_FIXTURE = '\n'.join([
    ln(T1, -50, 'field'),
    ln(T1, -40, 'task name=prepare ms=20.00 cpu=18.00 wait=0.00 lane=order queued=%.2f start=%.2f end=%.2f'
       % ((T1 - 40_000_000) / 1e6, (T1 - 40_000_000) / 1e6, (T1 - 20_000_000) / 1e6)),
    ln(T1, 0, 'key kind=STANDARD'),
    ln(T1, 0.5, 'commit len=1'),
    ln(T1, 0.6, 'first since=1000'),
    ln(T1, 1.0, 'ask id=3 kind=request typed=#1 ctx=set'),
    ln(T1, 9.0, 'drain id=3 wait=8.00 age=8.00'),
    ln(T1, 12.0, 'done id=3 ms=3.00 cpu=3.00'),
    ln(T1, 70.0, 'deliver id=3 delay=58.00'),
    ln(T1, 70.0, 'frameGap ms=58.00 last=done'),  # the main thread missed the frames from 12 to 70 ms
    ln(T1, 71.0, 'show typed=#1 answer=#1 stale=0'),
    ln(T1, 80.0, 'frame vsync=%d after=9.00' % (T1 + 80_000_000)),
    ln(T1, 400.0, 'frameGap ms=40.00 last=frame'),  # later, outside the first letter's frame
]) + '\n'


class StripTraceFrameGapTest(unittest.TestCase):
    """StripTrace.kt from round 23: the main thread's frame watch writes `frameGap ms=<gap> last=<event>`; the
    tool shows each gap in its first letter's timeline and among its field's worker tasks, in time order."""

    def setUp(self):
        self.evs = S.parse(GAP_FIXTURE.splitlines())

    def test_a_gap_in_its_first_letter_and_its_field(self):
        (r,) = S.first_letters(self.evs)
        self.assertEqual(r['frame_gaps'], [{'start': 12.0, 'ms': 58.0, 'last': 'done'}])
        self.assertIn('  main-thread frame gaps: 58.00 ms from 12.00 (after done)', S.report([r]))
        (f,) = S.fields(self.evs)
        self.assertEqual([(g['at'], g['ms'], g['last']) for g in f['frame_gaps']], [(62.0, 58.0, 'done'), (410.0, 40.0, 'frame')])
        gaps = S.frame_gaps(self.evs)
        self.assertEqual((gaps['n'], gaps['median'], gaps['max']), (2, 49.0, 58.0))
        text = S.fields_report([f], S.task_kinds(self.evs), gaps)
        lines = text.splitlines()
        task = next(i for i, l in enumerate(lines) if l.startswith('  prepare'))
        gap = next(i for i, l in enumerate(lines) if l.startswith('  frameGap'))
        self.assertLess(task, gap)  # the task was queued at 10 ms, the gap starts at 62
        self.assertIn('  frameGap     at         62.00  gap 58.00 ms (after done)', text)
        self.assertIn('main-thread frame gaps > 32 ms: n2, median 49.00, max 58.00 ms', text)

    def test_main_prints_the_gaps(self):
        with tempfile.TemporaryDirectory() as d:
            path = os.path.join(d, 'strip.log')
            with open(path, 'w') as f:
                f.write(GAP_FIXTURE)
            out = io.StringIO()
            old, sys.stdout = sys.stdout, out
            try:
                S.main([path])
            finally:
                sys.stdout = old
        self.assertIn('gap 58.00 ms (after done)', out.getvalue())


# smoke check on real frames (optional) -------------------------------------------------------------------

R17C = os.environ.get('RECORDING_METRICS_R17C')


@needs_imaging
@unittest.skipUnless(R17C, 'set RECORDING_METRICS_R17C to an r17c OUTDIR/frames folder')
class R17cSmokeTest(unittest.TestCase):
    def fr(self, scene, kb, th):
        return M.Frames.from_dir(os.path.join(R17C, '%s__%s__%s' % (scene, kb, th)))

    def test_hand_measured_numbers(self):
        fw = {('gboard', 'light'): 111, ('gboard', 'dark'): 52, ('frog', 'light'): 138, ('frog', 'dark'): 130}
        space = {'gboard': 0, 'frog': 1}
        accent = {('gboard', 'light'): 'chip', ('gboard', 'dark'): 'words', ('frog', 'light'): 'words', ('frog', 'dark'): 'words'}
        for (kb, th), ms in fw.items():
            r = M.analyse_typing(self.fr('rec_typing', kb, th))
            self.assertAlmostEqual(r['first_words_ms'], ms, delta=1, msg=(kb, th))
            self.assertEqual(r['space']['total'], space[kb], (kb, th))
            self.assertEqual(M.analyse_accent(self.fr('rec_accent_cursor', kb, th))['panel_last_frame'], accent[(kb, th)])
            self.assertEqual(len(M.analyse_glide(self.fr('rec_glide', kb, th))['strokes']), 2, (kb, th))


R21C = os.environ.get('RECORDING_METRICS_R21C')
R21C_CAP = os.environ.get('RECORDING_METRICS_R21C_CAP')


@needs_imaging
@unittest.skipUnless(R21C, 'set RECORDING_METRICS_R21C to an r21c OUTDIR/frames folder (and RECORDING_METRICS_R21C_CAP to r21c)')
class R21cSmokeTest(unittest.TestCase):
    """The round-22 sections against the r21c numbers the planners measured by hand (a frame, 2 px)."""
    def fr(self, scene, kb, th):
        return M.Frames.from_dir(os.path.join(R21C, '%s__%s__%s' % (scene, kb, th)))

    def test_newer_bubble_lag(self):
        want = {'light': (2.678, 2.778, 2.844, 2.934), 'dark': (2.679, 2.745, 2.829)}
        for th, times in want.items():
            g = M.analyse_rollover(self.fr('rec_rollover', 'gboard', th))['newer_bubble_lag']
            f = M.analyse_rollover(self.fr('rec_rollover', 'frog', th))['newer_bubble_lag']
            self.assertEqual(g['lags'], [], th)
            self.assertTrue(11 <= len(f['lags']) <= 14, (th, len(f['lags'])))
            seen = [t for a in f['lags'] for t in a['frames']]
            for t in times:
                self.assertTrue(any(abs(t - v) <= 1 / 60 for v in seen), (th, t, seen))

    def test_glide_onset_detail_and_lone_word(self):
        want = {('gboard', 'light'): [(61, 40, 101, 0), (64, 20, 84, 44)], ('frog', 'light'): [(36, 25, 61, 0), (61, 31, 92, 0)],
                ('gboard', 'dark'): [(61, 21, 82, 32), (49, 14, 63, 0)], ('frog', 'dark'): [(29, 13, 42, 0), (61, 30, 91, 0)]}
        for (kb, th), strokes in want.items():
            r = M.analyse_glide(self.fr('rec_glide', kb, th))
            for s, (span, blank, onset, slots) in zip(r['strokes'], strokes):
                for got, exp in ((s['preview_span_ms'], span), (s['blank_ms'], blank), (s['onset_ms'], onset), (s['last_to_slots_ms'], slots)):
                    self.assertAlmostEqual(got, exp, delta=M.FRAME_MS, msg=(kb, th))
            if th == 'light':
                reach = {'gboard': (135, 234), 'frog': (168, 141)}[kb]
                self.assertAlmostEqual(r['strokes'][0]['ribbon_head_arc'], reach[0], delta=2)
                self.assertAlmostEqual(r['strokes'][0]['finger_arc'], reach[1], delta=2)

    def test_first_words(self):
        for th, (g, f) in {'light': (79, 170), 'dark': (82, 82)}.items():
            self.assertAlmostEqual(M.analyse_typing(self.fr('rec_typing', 'gboard', th))['first_words_ms'], g, delta=1)
            self.assertAlmostEqual(M.analyse_typing(self.fr('rec_typing', 'frog', th))['first_words_ms'], f, delta=1)

    @unittest.skipUnless(R21C_CAP, 'set RECORDING_METRICS_R21C_CAP to the r21c capture folder')
    def test_autofill_chip(self):
        for th in M.THEMES:
            with Image.open(os.path.join(R21C_CAP, 'extras_autofill__frog__%s.png' % th)) as im:
                r = M.panel_stills({('extras_autofill', 'frog', th): im.convert('RGB')})
            line = M.verdicts(r)[0]
            self.assertTrue(line.endswith('pass'), line)
            self.assertIn('x 466.00-1010.00 (544.0 px), text whole, right padding 40 px', line)


if __name__ == '__main__':
    unittest.main()
