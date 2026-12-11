#!/usr/bin/env python3
"""Tests for touchscript.py. Run: python3 -m unittest discover -s android/tools -p 'test_touchscript.py'

Most checks replay the JSON lines the way the kernel and InputReader would read them (Replay below),
so they test what uinput gets, not the builder's own bookkeeping."""
import json
import os
import subprocess
import sys
import unittest

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import touchscript as T  # noqa: E402

TOOL = os.path.join(os.path.dirname(os.path.abspath(__file__)), 'touchscript.py')


def reference_glide_path(word, steps=6):
    """keyboard_capture.glide_path's point list, copied verbatim (the oracle for glide_points)."""
    pts = [T.KEYS[c] for c in word]
    seq = []
    for (x0, y0), (x1, y1) in zip(pts, pts[1:]):
        for k in range(steps):
            t = k / steps
            seq.append((int(x0 + (x1 - x0) * t), int(y0 + (y1 - y0) * t)))
    seq.append(pts[-1])
    return seq


class Replay:
    """Plays uinput JSON lines into a protocol B slot table, one snapshot per SYN_REPORT, and collects
    each contact (a tracking id from going down to -1) with its (t, x, y) path."""

    def __init__(self, text):
        self.lines = text.splitlines()
        self.cmds = [json.loads(line) for line in self.lines]
        self.register = self.cmds[0]
        self.t = 0
        self.delays = []
        self.reports = []  # (t, {slot: (tracking id, x, y, pressure, major)}, btn_touch)
        self.contacts = []  # dicts: slot, id, down, up, path [(t, x, y)]
        slots = {s: {'id': -1, 'x': 0, 'y': 0, 'p': 0, 'm': 0} for s in range(T.SLOTS)}
        slot, btn, open_by_slot = 0, 0, {}
        for c in self.cmds[1:]:
            if c['command'] == 'delay':
                self.delays.append(c['duration'])
                self.t += c['duration']
                continue
            assert c['command'] == 'inject', c
            ev = c['events']
            assert len(ev) % 3 == 0
            before = {s: dict(v) for s, v in slots.items()}
            for typ, code, value in zip(ev[0::3], ev[1::3], ev[2::3]):
                if typ == T.EV_ABS and code == T.ABS_MT_SLOT:
                    slot = value
                elif typ == T.EV_ABS:
                    key = {T.ABS_MT_TRACKING_ID: 'id', T.ABS_MT_POSITION_X: 'x', T.ABS_MT_POSITION_Y: 'y',
                           T.ABS_MT_PRESSURE: 'p', T.ABS_MT_TOUCH_MAJOR: 'm'}[code]
                    slots[slot][key] = value
                elif typ == T.EV_KEY:
                    assert code == T.BTN_TOUCH
                    btn = value
                else:
                    assert (typ, code, value) == (T.EV_SYN, T.SYN_REPORT, 0)
                    for s, v in slots.items():
                        was = before[s]['id']
                        if was != -1 and v['id'] != was:
                            open_by_slot.pop(s)['up'] = self.t
                        if v['id'] != -1 and v['id'] != was:
                            open_by_slot[s] = {'slot': s, 'id': v['id'], 'down': self.t, 'up': None, 'path': []}
                            self.contacts.append(open_by_slot[s])
                        if s in open_by_slot:
                            path = open_by_slot[s]['path']
                            if not path or path[-1][1:] != (v['x'], v['y']):
                                path.append((self.t, v['x'], v['y']))
                    self.reports.append((self.t, {s: (v['id'], v['x'], v['y'], v['p'], v['m'])
                                                  for s, v in slots.items() if v['id'] != -1}, btn))
                    before = {s: dict(v) for s, v in slots.items()}
            assert ev[-3:] == [T.EV_SYN, T.SYN_REPORT, 0], 'every inject ends with its SYN_REPORT'


def replay(name, **kw):
    s = T.build(name, **kw)
    return s, Replay(s.json_lines())


class JsonLinesTest(unittest.TestCase):
    def test_every_line_parses_as_one_command(self):
        for name in T.RECIPES:
            text = T.build(name).json_lines()
            self.assertTrue(text.endswith('\n'))
            for line in text.splitlines():
                cmd = json.loads(line)
                self.assertIsInstance(cmd, dict)
                self.assertEqual(cmd['id'], T.DEVICE_ID)
                self.assertIn(cmd['command'], ('register', 'delay', 'inject'))
            first = json.loads(text.splitlines()[0])
            self.assertEqual(first['command'], 'register', name)
            self.assertEqual(sum(json.loads(line)['command'] == 'register' for line in text.splitlines()), 1)

    def test_codes_are_numbers(self):
        # labels need Android 15's parser; numbers work on every release with the JSON format
        for line in T.build('rec_undo_chip').json_lines().splitlines():
            cmd = json.loads(line)
            for v in cmd.get('events', []):
                self.assertIsInstance(v, int)
            for item in cmd.get('configuration', []):
                self.assertIsInstance(item['type'], int)
                self.assertTrue(all(isinstance(v, int) for v in item['data']))


class RegisterTest(unittest.TestCase):
    def test_direct_multitouch_screen(self):
        reg = T.register_command()
        conf = reg['configuration']
        self.assertEqual(conf[0]['type'], T.UI_SET_EVBIT, 'the README wants UI_SET_EVBIT first')
        by_type = {c['type']: c['data'] for c in conf}
        self.assertEqual(set(by_type[T.UI_SET_EVBIT]), {T.EV_KEY, T.EV_ABS, T.EV_SYN})
        self.assertEqual(by_type[T.UI_SET_KEYBIT], [T.BTN_TOUCH])
        self.assertEqual(set(by_type[T.UI_SET_ABSBIT]),
                         {T.ABS_MT_SLOT, T.ABS_MT_TRACKING_ID, T.ABS_MT_POSITION_X, T.ABS_MT_POSITION_Y,
                          T.ABS_MT_PRESSURE, T.ABS_MT_TOUCH_MAJOR})
        self.assertEqual(by_type[T.UI_SET_PROPBIT], [T.INPUT_PROP_DIRECT])
        self.assertEqual((T.UI_SET_PROPBIT, T.INPUT_PROP_DIRECT), (110, 1))
        for c in conf:
            self.assertEqual(list(c), ['type', 'data'], "'type' must come before 'data'")
        self.assertIn(reg['bus'], ('usb', 'bluetooth'), 'Android 12 to 14 accept only these')
        # no keyboard keys: nothing may switch to a hardware-keyboard mode
        self.assertTrue(all(code >= 0x100 for code in by_type[T.UI_SET_KEYBIT]))

    def test_abs_ranges(self):
        ranges = {a['code']: (a['info']['minimum'], a['info']['maximum'])
                  for a in T.register_command()['abs_info']}
        self.assertEqual(ranges, {
            T.ABS_MT_POSITION_X: (0, 1079), T.ABS_MT_POSITION_Y: (0, 2411), T.ABS_MT_SLOT: (0, 9),
            T.ABS_MT_TRACKING_ID: (0, 65535), T.ABS_MT_PRESSURE: (0, 255), T.ABS_MT_TOUCH_MAJOR: (0, 255)})
        big = {a['code']: a['info']['maximum'] for a in T.register_command(1440, 3120)['abs_info']}
        self.assertEqual((big[T.ABS_MT_POSITION_X], big[T.ABS_MT_POSITION_Y]), (1439, 3119))
        for a in T.register_command()['abs_info']:
            self.assertEqual(set(a['info']), {'value', 'minimum', 'maximum', 'fuzz', 'flat', 'resolution'})


class TimelineTest(unittest.TestCase):
    def test_delays_positive_and_sum_to_the_timeline(self):
        for name in T.RECIPES:
            s, r = replay(name)
            self.assertTrue(all(isinstance(d, int) and d > 0 for d in r.delays), name)  # uinput rejects <= 0
            self.assertEqual(sum(r.delays), s.duration_ms(), name)
            times = [t for t, _, _ in r.reports]
            self.assertEqual(times, sorted(times), name)
            self.assertEqual(len(times), len(set(times)), f'{name}: one report per time')
            self.assertEqual(times, [f.t for f in s.frames()], name)
            self.assertGreaterEqual(times[0], T.REGISTER_SETTLE_MS, name)
            self.assertEqual(times[0], T.LEAD_IN_MS if name != 'rec_delete_hold' else T.LEAD_IN_MS + 500)
            self.assertGreater(s.duration_ms(), times[-1], f'{name}: the device stays for the tail')

    def test_lead_in(self):
        _, r = replay('rec_glide', lead_in_ms=1500)
        self.assertEqual(r.reports[0][0], 1500)
        with self.assertRaises(ValueError):
            T.build('rec_glide', lead_in_ms=T.REGISTER_SETTLE_MS - 1)


class ContactTest(unittest.TestCase):
    def test_every_contact_goes_down_and_lifts(self):
        for name in T.RECIPES:
            s, r = replay(name)
            self.assertEqual(len(r.contacts), len(s.contacts), name)
            for c in r.contacts:
                self.assertIsNotNone(c['up'], f'{name}: contact {c} never lifts')
                self.assertGreater(c['up'], c['down'])
            self.assertEqual(r.reports[-1][1], {}, f'{name}: nothing left down')

    def test_btn_touch_pressure_ids_and_range(self):
        for name in T.RECIPES:
            _, r = replay(name)
            prev_down = 0
            for t, down, btn in r.reports:
                self.assertEqual(btn, 1 if down else 0, f'{name} at {t}: BTN_TOUCH follows the contacts')
                ids = [v[0] for v in down.values()]
                self.assertEqual(len(ids), len(set(ids)), f'{name} at {t}: tracking ids unique while down')
                for tid, x, y, p, m in down.values():
                    self.assertTrue(0 <= tid <= T.TRACKING_ID_MAX)
                    self.assertTrue(0 <= x < T.WIDTH and 0 <= y < T.HEIGHT, (name, t, x, y))
                    self.assertGreater(p, 0, 'pressure 0 would read as a hover')
                    self.assertGreater(m, 0)
                prev_down = len(down)
            self.assertEqual(prev_down, 0)

    def test_btn_touch_only_on_first_down_and_last_lift(self):
        _, r = replay('rec_rollover')
        changes = [(t, btn) for (t, _, btn), (_, _, b0) in zip(r.reports, [(0, {}, 0)] + r.reports) if btn != b0]
        self.assertEqual([b for _, b in changes], [1, 0])

    def test_lift_sets_tracking_id_minus_one(self):
        s = T.TouchScript()
        s.tap(100, 200, 700)
        lift = s.frames()[-1].events
        self.assertEqual(lift, (T.EV_ABS, T.ABS_MT_SLOT, 0, T.EV_ABS, T.ABS_MT_TRACKING_ID, -1,
                                T.EV_KEY, T.BTN_TOUCH, 0, T.EV_SYN, T.SYN_REPORT, 0))


class PrimitiveTest(unittest.TestCase):
    def test_tap_taps_hold(self):
        s = T.TouchScript()
        self.assertEqual(s.tap(10, 20, 700), 740)
        self.assertEqual(s.taps([(1, 1), (2, 2), (3, 3)], 1000, 100), 1240)
        self.assertEqual(s.hold(5, 5, 2000, 900), 2900)
        r = Replay(s.json_lines())
        self.assertEqual([(c['down'], c['up']) for c in r.contacts],
                         [(700, 740), (1000, 1040), (1100, 1140), (1200, 1240), (2000, 2900)])

    def test_press_move_lift(self):
        s = T.TouchScript()
        c = s.press(100, 100, 700)
        s.move(c, 150, 90, 800)
        s.move(c, 150, 90, 850)  # unchanged: no report
        s.lift(c, 900)
        r = Replay(s.json_lines())
        self.assertEqual(r.contacts[0]['path'], [(700, 100, 100), (800, 150, 90)])
        self.assertEqual([t for t, _, _ in r.reports], [700, 800, 900])

    def test_rejects_bad_scripts(self):
        s = T.TouchScript()
        c = s.press(1, 1, 700)
        with self.assertRaises(ValueError):
            s.move(c, 2, 2, 700)  # not after the press
        s.lift(c, 710)
        with self.assertRaises(ValueError):
            s.move(c, 2, 2, 720)  # after the lift
        with self.assertRaises(ValueError):
            s.lift(c, 730)
        with self.assertRaises(ValueError):
            s.press(T.WIDTH, 5, 800)
        with self.assertRaises(ValueError):
            s.press(5, -1, 800)
        with self.assertRaises(ValueError):
            s.taps([(1, 1)], 800, 40, down_ms=40)
        with self.assertRaises(ValueError):
            s.press(1, 1, 900, slot=T.SLOTS)
        early = T.TouchScript()
        early.tap(1, 1, T.REGISTER_SETTLE_MS - 1)
        with self.assertRaises(ValueError):
            early.frames()
        open_ = T.TouchScript()
        open_.press(1, 1, 700)
        with self.assertRaises(ValueError):
            open_.frames()
        busy = T.TouchScript()
        busy.hold(1, 1, 700, 100)
        busy.press(2, 2, 750, slot=0)
        with self.assertRaises(ValueError):
            busy.frames()
        many = T.TouchScript()
        for i in range(T.SLOTS + 1):
            many.hold(10 + i, 10, 700 + i, 100)
        with self.assertRaises(ValueError):
            many.frames()

    def test_simultaneous_lift_and_press_use_different_slots(self):
        s = T.TouchScript()
        s.hold(10, 10, 700, 100)
        s.hold(20, 20, 800, 100)
        frame = s.frames()[1]
        self.assertEqual(frame.t, 800)
        self.assertEqual(frame.events[:6], (T.EV_ABS, T.ABS_MT_SLOT, 0, T.EV_ABS, T.ABS_MT_TRACKING_ID, -1))
        self.assertEqual(frame.events[6:9], (T.EV_ABS, T.ABS_MT_SLOT, 1))
        self.assertNotIn(T.BTN_TOUCH, frame.events[1::3][:-1], 'still touching: no BTN_TOUCH change')

    def test_width_height_bound_coordinates(self):
        with self.assertRaises(ValueError):
            T.build('rec_glide', width=720, height=1600).frames()
        T.build('rec_glide', width=1440, height=3120).frames()


class GlideTest(unittest.TestCase):
    def test_same_points_as_glide_path(self):
        for word in ('hello', 'world', 'the', 'quick'):
            self.assertEqual(T.glide_points(word), reference_glide_path(word))

    def test_samples_even_in_time_and_through_every_key_centre(self):
        for word, dur in (('hello', 700), ('world', 700), ('hello', 600), ('quick', 333)):
            pts = T.glide_points(word)
            samples = T.glide_samples(pts, 1000, dur, sample_ms=8)
            times = [t for t, _, _ in samples]
            self.assertEqual((times[0], times[-1]), (1000, 1000 + dur))
            n = len(samples) - 1
            gaps = {b - a for a, b in zip(times, times[1:])}
            self.assertTrue(gaps <= {dur // n, -(-dur // n)}, (word, dur, gaps))
            for j, t in enumerate(times):
                self.assertLessEqual(abs(t - (1000 + j * dur / n)), 0.5)
            self.assertLessEqual(abs(dur / n - 8), 4, 'about sample_ms apart')
            # every glide_path point is a sample, at its share of the stroke; so is every key centre
            per_step = n // (len(pts) - 1)
            self.assertEqual([samples[i * per_step][1:] for i in range(len(pts))], pts)
            xy = [p[1:] for p in samples]
            centres = [T.KEYS[c] for c in word]
            k = 0
            for p in xy:
                if k < len(centres) and p == centres[k]:
                    k += 1
            self.assertEqual(k, len(centres), f'{word}: passes every key centre in order')

    def test_rec_glide_timing(self):
        _, r = replay('rec_glide')
        hello, world = r.contacts
        self.assertEqual(hello['down'], T.LEAD_IN_MS)
        self.assertEqual(hello['path'][-1], (T.LEAD_IN_MS + 700, *T.KEYS['o']), 'reaches the last key at 700 ms')
        self.assertEqual(world['down'], hello['up'] + 700)
        self.assertEqual(world['path'][-1][0], world['down'] + 700)
        self.assertEqual(hello['path'][0][1:], T.KEYS['h'])
        self.assertEqual(world['path'][0][1:], T.KEYS['w'])
        self.assertLessEqual(hello['up'] - (T.LEAD_IN_MS + 700), 8, 'lift one sample after the last key')
        # the 'll' dwell sends nothing (a still finger), the rest a report every 7-8 ms
        gaps = [b[0] - a[0] for a, b in zip(hello['path'], hello['path'][1:])]
        self.assertEqual(sorted(set(gaps))[:2], [7, 8])

    def test_points_glide(self):
        s = T.TouchScript()
        end = s.glide([(100, 100), (300, 100)], 700, 120, steps_per_segment=2)
        path = Replay(s.json_lines()).contacts[0]['path']
        self.assertEqual((path[0], path[-1][1:]), ((700, 100, 100), (300, 100)))
        self.assertEqual(path[-1][0], 820)
        self.assertGreater(end, 820)


class RolloverTest(unittest.TestCase):
    def test_alternating_slots_and_overlap(self):
        text = 'the quick brown fox jumps'
        _, r = replay('rec_rollover')
        self.assertEqual(len(r.contacts), len(text))
        for i, (c, ch) in enumerate(zip(r.contacts, text)):
            self.assertEqual(c['slot'], i % 2)
            self.assertEqual(c['down'], T.LEAD_IN_MS + 70 * i)
            self.assertEqual(c['up'], c['down'] + 100)
            self.assertEqual(c['path'][0][1:], T.key_for(ch))
        for a, b in zip(r.contacts, r.contacts[1:]):
            self.assertEqual(a['up'] - b['down'], 30, 'the next key goes down 30 ms before the lift')
        most = 0
        for t, down, _ in r.reports:
            most = max(most, len(down))
            inside = any(b['down'] <= t < a['up'] for a, b in zip(r.contacts, r.contacts[1:]))
            self.assertEqual(len(down), 2 if inside else 1 if down else 0, t)
        self.assertEqual(most, 2)

    def test_rejects_three_fingers(self):
        with self.assertRaises(ValueError):
            T.TouchScript().rollover('abc', 700, 50, 50)


class RecipeTest(unittest.TestCase):
    def test_typing(self):
        _, r = replay('rec_typing')
        cs = r.contacts
        words = ['hello ', 'how ', 'are ', 'you ', 'teh ', 'helo']
        typed = ''.join(words)
        self.assertEqual(len(cs), len(typed) + 4 + len('world'))
        for c, ch in zip(cs, typed + '\b' * 4 + 'world'):
            self.assertEqual(c['path'][0][1:], T.KEYS['del'] if ch == '\b' else T.key_for(ch))
            self.assertEqual(c['up'] - c['down'], T.TAP_DOWN_MS)
        i = 0
        for w in words:
            word = cs[i:i + len(w)]
            self.assertEqual([c['down'] - word[0]['down'] for c in word], [T.TAP_GAP_MS * k for k in range(len(w))])
            if i + len(w) < len(typed):
                self.assertEqual(cs[i + len(w)]['down'] - word[-1]['up'], 250)
            i += len(w)
        dels = cs[len(typed):len(typed) + 4]
        self.assertEqual(dels[0]['down'] - cs[len(typed) - 1]['up'], 250 + 600)
        self.assertEqual([b['down'] - a['down'] for a, b in zip(dels, dels[1:])], [120] * 3)
        # keyboard_capture's taps(gap=.12) sleeps after the last Delete too, then .4: 520 ms in all
        self.assertEqual(cs[len(typed) + 4]['down'] - dels[-1]['up'], 120 + 400)

    def test_accent_cursor(self):
        _, r = replay('rec_accent_cursor')
        e, space = r.contacts
        ex, ey = T.KEYS['e']
        t0 = T.LEAD_IN_MS
        self.assertEqual(e['path'], [(t0, ex, ey), (t0 + 900, ex + 100, ey - 150)])
        self.assertEqual(e['up'], t0 + 1400)
        sx, sy = T.KEYS['space']
        self.assertEqual(space['down'], e['up'] + 600)
        self.assertEqual(space['path'], [(space['down'], sx, sy)] +
                         [(space['down'] + 300 + 80 * (k - 1), sx - 40 * k, sy) for k in range(1, 8)])
        self.assertEqual(space['up'], space['down'] + 300 + 7 * 80)

    def test_delete_hold(self):
        s, r = replay('rec_delete_hold')
        (c,) = r.contacts
        self.assertEqual((c['down'], c['up']), (T.LEAD_IN_MS + 500, T.LEAD_IN_MS + 4500))
        self.assertEqual(c['path'], [(c['down'], *T.KEYS['del'])])
        self.assertEqual(s.duration_ms(), c['up'] + 800)

    def test_undo_chip(self):
        _, r = replay('rec_undo_chip', swipe_px=250)
        typed = 'hello how are you '
        self.assertEqual(len(r.contacts), len(typed) + 1)
        swipe = r.contacts[-1]
        dx, dy = T.KEYS['del']
        self.assertEqual(swipe['path'][0][1:], (dx, dy))
        self.assertEqual(swipe['path'][-1][1:], (dx - 250, dy))
        xs = [x for _, x, _ in swipe['path']]
        self.assertEqual(xs, sorted(xs, reverse=True), 'only ever moves left')
        self.assertTrue(all(y == dy for _, _, y in swipe['path']))
        self.assertEqual(swipe['path'][1][0] - swipe['down'], 100 + 8, 'dwells before moving')
        self.assertEqual(swipe['up'] - swipe['path'][-1][0], 300, 'stays on the selection, then lifts')
        self.assertEqual(swipe['down'] - r.contacts[-2]['up'], 250 + 600)
        self.assertEqual(T.build('undo_chip').json_lines(), T.build('rec_undo_chip').json_lines())


class CliTest(unittest.TestCase):
    def run_tool(self, *args):
        return subprocess.run([sys.executable, TOOL, *args], capture_output=True, text=True)

    def test_recipe_to_stdout(self):
        p = self.run_tool('rec_glide')
        self.assertEqual(p.returncode, 0, p.stderr)
        self.assertEqual(p.stdout, T.build('rec_glide').json_lines())

    def test_list(self):
        p = self.run_tool('--list')
        self.assertEqual(p.returncode, 0, p.stderr)
        names = [line.split()[0] for line in p.stdout.splitlines()]
        self.assertEqual(names, list(T.RECIPES))

    def test_size_lead_in_and_set(self):
        p = self.run_tool('rec_delete_hold', '--width', '1440', '--height', '3120', '--lead-in', '700',
                          '--set', 'hold_ms=1000')
        self.assertEqual(p.returncode, 0, p.stderr)
        r = Replay(p.stdout)
        ranges = {a['code']: a['info']['maximum'] for a in r.register['abs_info']}
        self.assertEqual((ranges[T.ABS_MT_POSITION_X], ranges[T.ABS_MT_POSITION_Y]), (1439, 3119))
        self.assertEqual((r.contacts[0]['down'], r.contacts[0]['up']), (1200, 2200))

    def test_set_swipe_px_380(self):
        # rec_undo_chip_380: --set swipe_px=380 moves the finger 380 px left of Delete, the timings unchanged
        p = self.run_tool('rec_undo_chip', '--set', 'swipe_px=380')
        self.assertEqual(p.returncode, 0, p.stderr)
        swipe = Replay(p.stdout).contacts[-1]
        dx, dy = T.KEYS['del']
        self.assertEqual(swipe['path'][0][1:], (dx, dy))
        self.assertEqual(swipe['path'][-1][1:], (dx - 380, dy))
        self.assertEqual(swipe['path'][0][1] - swipe['path'][-1][1], 380)
        default = replay('rec_undo_chip')[1].contacts[-1]
        self.assertEqual((swipe['down'], swipe['up']), (default['down'], default['up']))
        self.assertEqual(default['path'][0][1] - default['path'][-1][1], 230)

    def test_errors(self):
        for args in (('nope',), ('rec_glide', '--set', 'bogus=1'), ('rec_glide', '--width', '500'),
                     ('rec_glide', '--lead-in', '100'), ('--list', '--width', '500'), ()):
            p = self.run_tool(*args)
            self.assertEqual(p.returncode, 2, args)
            self.assertEqual(p.stdout, '', args)


if __name__ == '__main__':
    unittest.main()
