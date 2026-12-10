"""Tests for recording_metrics.py and strip_trace.py on synthetic recordings and logs written here.
Run: python3 -m unittest discover -s android/tools -p 'test_*.py'

The recording tests need Pillow and numpy and are skipped without them; strip_trace's need neither.
Frames are drawn at the capture's full 1080 x 2412 with the tool's own GEOM, variable frame rate like
screenrecord's (a frame only when something changes), so the tool sees what it sees on a device.

Optional smoke check on real frames (never committed): run recording_metrics.py once on a capture, then
RECORDING_METRICS_R17C=OUTDIR/frames python3 -m unittest discover -s android/tools -p 'test_recording_metrics.py'
checks the r17c numbers the planners measured by hand."""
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
            d.rectangle((bx0 + 40, by0 + 15, bx1 - 40, by1 - 15), fill=INK)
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
        {'down_ms': 1600, 'up_ms': 1640, 'key': 'w'}]  # burst-final, row 1
OFFSET_MS = -500  # the recording's clock minus the script's
LATENCY_MS = 17  # touch to screen
LINGER_MS = 60


def typing_state(t):
    ms = t * 1000
    st = {'bubbles': [], 'space': False, 'words': ms >= 650}
    for tap in TAPS:
        on = tap['down_ms'] + OFFSET_MS + LATENCY_MS
        if tap['key'] == 'space':
            st['space'] |= on <= ms < tap['up_ms'] + OFFSET_MS + LATENCY_MS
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
        self.assertIn('Gboard mid-word %.0f ms' % h, M.verdicts(res)[0])  # h's linger only, not l's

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

    def test_in_order_fallback_for_bursts(self):
        letters = M.classify_letters([{'down_ms': 100 * i, 'up_ms': 100 * i + 40, 'key': c} for i, c in enumerate('hello')])
        bubbles = [{'key': 'e', 'start_ms': 100.0}, {'key': 'h', 'start_ms': 100.0},
                   {'key': 'l', 'start_ms': 150.0}, {'key': 'o', 'start_ms': 200.0}]
        pairs = M.align_in_order(bubbles, letters)
        self.assertEqual([(b['key'], L['index']) for b, L in pairs], [('h', 0), ('e', 1), ('l', 2), ('o', 4)])


class VerdictTest(unittest.TestCase):
    @staticmethod
    def typing(mid, final, fw, per_tap):
        bubbles = [{'linger_ms': v, 'cls': 'mid-word'} for v in mid] + [{'linger_ms': v, 'cls': 'word-final'} for v in final]
        return {'bubbles': bubbles, 'first_words_ms': fw,
                'space': {'median_per_tap': per_tap, 'stray': []}}

    def test_linger_first_words_space(self):
        res = {'rec_typing': {('gboard', 'light'): self.typing([60, 62], [100], 90, 0),
                              ('frog', 'light'): self.typing([90, 92], [92], 110, 1)}}
        v = M.verdicts(res)
        self.assertIn('LINGER: Gboard mid-word 61 ms, Frog 91 ms -> set PreviewTiming.LINGER_MS to 61 when |X-Y| > 17: '
                      'set PreviewTiming.LINGER_MS to 61', v)
        self.assertIn('LINGER: position rule: Gboard word-final 100 ms vs mid-word 61 ms', v)
        self.assertIn('FIRST WORDS (light): Gboard 90, Frog 110 (gate: Y <= X + 17): FAIL', v)
        self.assertTrue(any(l.startswith('SPACE PRESS (light): Gboard 0 frames/tap, Frog 1') and 'FAIL' in l for l in v))

    def test_within_the_gates(self):
        res = {'rec_typing': {('gboard', 'dark'): self.typing([70], [75], 100, 0),
                              ('frog', 'dark'): self.typing([80], [80], 117, 0)},
               'rec_glide': {('gboard', 'dark'): {'strokes': [{'duration_ms': 690}, {'duration_ms': 717}]},
                             ('frog', 'dark'): {'strokes': [{'duration_ms': 700}, {'duration_ms': 683}]}},
               'rec_accent_cursor': {('gboard', 'dark'): {'panel_last_frame': 'words'},
                                     ('frog', 'dark'): {'panel_last_frame': 'words'}}}
        v = M.verdicts(res)
        self.assertIn('keep PreviewTiming.LINGER_MS', v[0])
        self.assertFalse(any('position rule' in l for l in v))
        self.assertIn('FIRST WORDS (dark): Gboard 100, Frog 117 (gate: Y <= X + 17): pass', v)
        self.assertTrue(any(l.startswith('STROKE (dark)') and l.endswith('pass') for l in v))
        self.assertIn('ACCENT CLOSE (dark): panel-last-frame Gboard words, Frog words: same', v)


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


if __name__ == '__main__':
    unittest.main()
