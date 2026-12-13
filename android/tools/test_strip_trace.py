"""Tests for strip_trace.py's --glide section (round 24) on a synthetic log written here.
Run: python3 android/tools/test_strip_trace.py   (or python3 -m unittest discover -s android/tools -p 'test_*.py')

The log is what StripTrace.kt writes for two glides (logcat's threadtime prefix on each line): a stroke whose
lift is handled 4 ms after its last sample, decoded and committed on the main thread, its word alone on the
strip for one frame and its three slots in the next, with frame gaps, trail draws and selection updates
around it; then a second stroke with no sample times whose first rebuild came late (the three slots at once).
Every glide-lift event appears: glideUp, glideDecode, glideRead, glideEnd, lone, slots, frame, trailDraw,
glideSel, plus key and frameGap. Python 3, standard library only.
"""
import io
import json
import os
import sys
import unittest
from contextlib import redirect_stdout

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import strip_trace as S  # noqa: E402

MS = 1_000_000  # ns per ms


def line(t_ms, ev, **kv):
    """One FrogStrip logcat line at uptime t_ms (ms), as StripTrace writes it, behind a threadtime prefix."""
    body = 't=%d ev=%s' % (int(round(t_ms * MS)), ev) + ''.join(' %s=%s' % (k, v) for k, v in kv.items())
    return '12-14 10:00:00.000  4242  4242 D FrogStrip: %s\n' % body


def synthetic_log():
    """Two glides: stroke 1 (UP at 2650 ms, on time) and stroke 2 (no sample times, a late first rebuild)."""
    out = [line(1000.0, 'field'), line(1000.0, 'prio', thread='main', nice=-2)]
    # stroke 1: touch at 1900, trail draws every 16.67 ms from 2000 to 2700 (a 50 ms gap among them)
    out.append(line(1900.0, 'key', kind='STANDARD'))
    t = 2000.0
    k = 0
    while t < 2700.0:
        out.append(line(t + 0.5, 'trailDraw', ms='%.2f' % (0.30 + 0.01 * (k % 5)), pieces=40 + k, area=100000 + 1000 * k))
        t += 16.67 if k != 10 else 50.0
        k += 1
    out.append(line(2400.0, 'frameGap', ms='50.00', last='trailDraw'))
    out.append(line(2500.0, 'slots', kind='live', n=1))
    out.append(line(2508.0, 'frame', vsync=int(2508.0 * MS), after='8.00'))
    # the lift: last sample 2650, handled 2654; decode 6.2 ms, read from the mirror, committed by 2663
    out.append(line(2654.0, 'glideUp', up=2650, handled=2654, lag=4))
    out.append(line(2660.2, 'glideDecode', ms='6.20', cpu='6.00', n=8))
    out.append(line(2660.4, 'glideRead', path='mirror', ms='0.10'))
    out.append(line(2662.0, 'lone', what='lifted', reason='none'))
    out.append(line(2663.0, 'glideEnd', ms='9.00', cpu='8.50'))
    out.append(line(2664.0, 'glideSel', ms='0.85'))
    out.append(line(2667.5, 'lone', what='alone', reason='none'))
    out.append(line(2667.6, 'slots', kind='alone', n=1))
    out.append(line(2667.8, 'frame', vsync=int(2667.0 * MS), after='-0.60'))
    out.append(line(2684.0, 'lone', what='alts', reason='frame'))
    out.append(line(2684.1, 'slots', kind='alts', n=3))
    out.append(line(2684.3, 'frame', vsync=int(2683.7 * MS), after='-0.40'))
    out.append(line(2760.0, 'frameGap', ms='61.00', last='trailDraw'))
    out.append(line(2790.0, 'glideSel', ms='0.40'))
    # a gap long before the lift and one long after: not this lift's
    out.append(line(1500.0, 'frameGap', ms='40.00', last='key'))
    # stroke 2: touch at 3400; no sample times; first rebuild 30 ms after the handled lift: the three slots at once
    out.append(line(3400.0, 'key', kind='STANDARD'))
    out.append(line(3420.0, 'lone', what='end', reason='key'))
    out.append(line(3500.0, 'trailDraw', ms='0.90', pieces=12, area=50000))
    out.append(line(3520.0, 'trailDraw', ms='1.10', pieces=30, area=70000))
    out.append(line(4100.0, 'glideUp', up='-', handled=4100, lag='-'))
    out.append(line(4125.0, 'glideDecode', ms='24.00', cpu='20.00', n=5))
    out.append(line(4125.5, 'glideRead', path='editor', ms='3.50'))
    out.append(line(4126.0, 'lone', what='lifted', reason='none'))
    out.append(line(4129.0, 'glideEnd', ms='29.00', cpu='24.00'))
    out.append(line(4131.0, 'lone', what='alts', reason='late'))
    out.append(line(4131.1, 'slots', kind='alts', n=3))
    out.append(line(4133.0, 'frame', vsync=int(4133.0 * MS), after='1.90'))
    out.append(line(4180.0, 'frameGap', ms='45.00', last='glideEnd'))
    out.append(line(4900.0, 'frameGap', ms='70.00', last='key'))
    return out


class GlideLiftsTest(unittest.TestCase):
    def setUp(self):
        self.evs = S.parse(synthetic_log())
        self.lifts = S.glide_lifts(self.evs)

    def test_every_new_event_parses(self):
        names = {e['ev'] for e in self.evs}
        for ev in ('glideUp', 'glideDecode', 'glideRead', 'glideEnd', 'lone', 'slots', 'frame', 'trailDraw', 'glideSel',
                   'key', 'frameGap'):
            self.assertIn(ev, names)
        lone = next(e for e in self.evs if e['ev'] == 'lone')
        self.assertEqual(('lifted', 'none'), (lone['what'], lone['reason']))

    def test_one_record_per_lift(self):
        self.assertEqual(2, len(self.lifts))

    def test_stroke_one_from_its_up(self):
        r = self.lifts[0]
        self.assertTrue(r['up_known'])
        self.assertEqual(2650 * MS, r['up_t'])
        self.assertAlmostEqual(-750.0, r['touch'])
        self.assertAlmostEqual(4.0, r['handled'])
        self.assertEqual(4.0, r['lag'])
        self.assertEqual((6.2, 6.0, 8), (r['decode_ms'], r['decode_cpu'], r['candidates']))
        self.assertEqual(('mirror', 0.1), (r['read_path'], r['read_ms']))
        self.assertAlmostEqual(13.0, r['end'])
        self.assertEqual((9.0, 8.5), (r['end_ms'], r['end_cpu']))
        self.assertEqual([('lifted', 'none'), ('alone', 'none'), ('alts', 'frame')], [(s['what'], s['reason']) for s in r['lone'][:3]])
        self.assertAlmostEqual(17.6, r['alone'], places=3)
        self.assertAlmostEqual(17.0, r['alone_vsync'], places=3)
        self.assertAlmostEqual(34.1, r['alts'], places=3)
        self.assertAlmostEqual(33.7, r['alts_vsync'], places=3)
        # gaps from UP - 300 to the alternatives' vsync + 200: the 50 ms one at 2350 and the 61 ms one at 2699
        self.assertEqual([(-300.0, 50.0, 'trailDraw'), (49.0, 61.0, 'trailDraw')],
                         [(round(g['start'], 3), g['ms'], g['last']) for g in r['frame_gaps']])
        # trail draws from the touch to the next touch
        self.assertGreater(r['trail_draws'], 30)
        self.assertAlmostEqual(0.34, r['trail_max'] - 0.0, places=3)
        self.assertEqual(40 + r['trail_draws'] - 1, r['trail_pieces_max'])
        self.assertEqual([0.85, 0.4], r['sel_ms'])

    def test_stroke_two_without_sample_times_counts_from_the_handled_lift(self):
        r = self.lifts[1]
        self.assertFalse(r['up_known'])
        self.assertEqual(4100 * MS, r['up_t'])
        self.assertEqual(0.0, r['handled'])
        self.assertIsNone(r['lag'])
        self.assertEqual(('editor', 3.5), (r['read_path'], r['read_ms']))
        self.assertEqual([('lifted', 'none'), ('alts', 'late')], [(s['what'], s['reason']) for s in r['lone']])
        self.assertIsNone(r['alone'])
        self.assertAlmostEqual(33.0, r['alts_vsync'], places=3)
        self.assertEqual([45.0], [g['ms'] for g in r['frame_gaps']])
        self.assertEqual(2, r['trail_draws'])
        self.assertEqual((1.0, 1.1, 30, 70000), (r['trail_median'], r['trail_max'], r['trail_pieces_max'], r['trail_area_max']))
        self.assertEqual([], r['sel_ms'])
        # stroke 2's touch ended stroke 1's lone word: logged in stroke 1's window, not a step of lift 2
        self.assertEqual([('end', 'key')], [(s['what'], s['reason']) for s in self.lifts[0]['lone'][3:]])

    def test_medians(self):
        m = S.glide_medians(self.lifts)
        self.assertEqual(4.0, m['lag'])
        self.assertAlmostEqual((33.7 + 33.0) / 2, m['alts_vsync'], places=3)
        self.assertAlmostEqual(17.0, m['alone_vsync'], places=3)
        self.assertEqual((6.2 + 24.0) / 2, m['decode_ms'])

    def test_report_and_json_from_the_command_line(self):
        path = os.path.join(os.environ.get('TMPDIR', '/tmp'), 'strip_trace_glide_test_%d.log' % os.getpid())
        with open(path, 'w') as f:
            f.writelines(synthetic_log())
        try:
            buf = io.StringIO()
            with redirect_stdout(buf):
                self.assertEqual(0, S.main(['--glide', path]))
            text = buf.getvalue()
            self.assertIn('glide lift 1 (UP at t=%d)' % (2650 * MS), text)
            self.assertIn('slots alts (three slots), frame vsync 33.70', text)
            self.assertIn('lone alts (late)', text)
            self.assertIn('frameGap 61.00 ms (after trailDraw)', text)
            self.assertIn('read path=editor wall 3.50 ms', text)
            self.assertIn('medians over 2 glide lifts', text)
            buf = io.StringIO()
            with redirect_stdout(buf):
                self.assertEqual(0, S.main(['--glide', '--json', path]))
            data = json.loads(buf.getvalue())
            self.assertEqual(2, len(data['glide_lifts']))
            self.assertIn('alts_vsync', data['glide_medians'])
            # without --glide the other sections are as they were: no first letters here, the field report
            buf = io.StringIO()
            with redirect_stdout(buf):
                self.assertEqual(0, S.main([path]))
            self.assertIn('no first letters in the log', buf.getvalue())
        finally:
            os.remove(path)

    def test_a_log_without_lifts(self):
        self.assertEqual([], S.glide_lifts(S.parse([line(1.0, 'field')])))
        self.assertIn('no glide lifts', S.glide_report([]))


if __name__ == '__main__':
    unittest.main()
