#!/usr/bin/env python3
"""Absolute-time touch scripts for Android's `uinput` shell command, so Gboard and Frog Keyboard get
the very same touches at the very same times in the capture recordings.

Why
    keyboard_capture.py drives every touch with chained `adb shell input motionevent DOWN/MOVE/UP`
    commands and no time base. `input` injects each MotionEvent with
    InputManager.INJECT_INPUT_EVENT_MODE_WAIT_FOR_FINISH, so it returns only once the focused window
    (here the keyboard) has finished handling the event: see `injectMotionEvent` in
    frameworks/base services/core/java/com/android/server/input/InputShellCommand.java (AOSP commit
    1cdfff555f4a21f71ccc978290e2e212e2f8b168), which also stamps every event with downTime = eventTime
    = now. Each keyboard's own per-event cost therefore sets the stroke speed. On r16c dark the 'hello'
    glide stroke lasts 0.78 -> 1.70 s on Gboard (about 30 ms an event) but 0.78 -> 1.29 s on Frog (about
    16 ms an event), so trail segments, onset previews and live words land in different frames.

How
    This module lays every touch of a scene on one absolute timeline (ms from the device's
    registration) and writes it for `uinput` (frameworks/base/cmds/uinput, README.md at the same
    commit, blob 6138388b30c7d43c7d96be901e079e2871cb4e37), in the JSON command format that README
    documents: one `register`, then `delay` and `inject` commands, one JSON object per line.
    - `uinput` times every `delay` against a time base set when the device registers: an injection is
      scheduled for register time + the sum of the delays before it, and one that runs a few ms late
      does not push the later ones back, so nothing drifts. The tool's README says so in its `delay`
      section; Android 12 to 14 computed max(now, last) + delay instead, the same schedule while the
      parser runs ahead of the clock, which it does for files this small.
    - Commands sent while the input stack is still adding the device are dropped, so the first touch
      comes at least REGISTER_SETTLE_MS after `register`. The device goes away at end of file, so the
      script ends with a delay that keeps it until the scene's tail is over (`uinput` returns then).
    - Codes are numbers, not labels: the JSON parser takes labels like "EV_ABS" only from Android 15,
      numbers on every release that has the JSON format. `delay` durations are whole ms and must be > 0.
    - The README also lets `uinput` replay evemu recordings (one device per recording); the generated
      JSON form is used here because it carries the device description and needs no recorder.

    The device is one virtual DIRECT touchscreen (multi-touch protocol B, INPUT_PROP_DIRECT, slots,
    BTN_TOUCH, pressure and touch major) whose axes span the display's pixels, so InputReader maps a
    raw value straight to the same pixel `input tap` would use. It declares no keyboard keys, so no
    keyboard switches into a hardware-keyboard mode while it exists. Each frame holds the slot events
    of every contact that changes at that time, BTN_TOUCH 1 with the first contact and 0 when the last
    one lifts, then SYN_REPORT; a lift sets the slot's tracking id to -1 and keeps the last position.

Usage (no device needed to build; pushing and playing is the capture script's job)
    python3 android/tools/touchscript.py --list
    python3 android/tools/touchscript.py rec_glide > rec_glide.json
    python3 android/tools/touchscript.py rec_undo_chip --set swipe_px=260 > rec_undo_chip.json
    python3 android/tools/touchscript.py rec_glide --width 1080 --height 2412 --lead-in 1000
    adb push rec_glide.json /data/local/tmp/ && adb shell uinput /data/local/tmp/rec_glide.json
    python3 android/tools/keyboard_capture.py OUT --touch uinput --scenes rec_glide

Key centres are keyboard_capture.py's (1080 x 2412 px at 480 dpi, the keyboard at its default
height). Python 3, standard library only. Tests: python3 -m unittest discover -s android/tools -p 'test_touchscript.py'
"""
import argparse
import json
import math
import re
import sys

# Linux evdev codes (include/uapi/linux/input-event-codes.h).
EV_SYN, EV_KEY, EV_ABS = 0x00, 0x01, 0x03
SYN_REPORT = 0
BTN_TOUCH = 0x14A
ABS_MT_SLOT = 0x2F
ABS_MT_TOUCH_MAJOR = 0x30
ABS_MT_POSITION_X = 0x35
ABS_MT_POSITION_Y = 0x36
ABS_MT_TRACKING_ID = 0x39
ABS_MT_PRESSURE = 0x3A
INPUT_PROP_DIRECT = 0x01
# uinput's configuration control codes (the n of _IOW('U', n, int); Event.UinputControlCode in cmds/uinput)
UI_SET_EVBIT, UI_SET_KEYBIT, UI_SET_ABSBIT, UI_SET_PROPBIT = 100, 101, 103, 110

DEVICE_ID = 1
DEVICE_NAME = 'Touchscript touchscreen'  # a name no input device configuration (.idc) file matches
VENDOR_ID, PRODUCT_ID = 0x1209, 0x0001  # pid.codes' shared test ids, not any real touchscreen's
BUS = 'usb'  # Android 12 to 14 accept only "usb" or "bluetooth"; InputReader then falls back to the built-in display
SLOTS = 10
TRACKING_ID_MAX = 65535
PRESSURE_MAX = 255
TOUCH_MAJOR_MAX = 255
PRESSURE = 128  # any value above 0 reads as touching (0 would make InputReader report a hover)
TOUCH_MAJOR = 20  # px across: a fingertip, well below palm-rejection sizes
WIDTH, HEIGHT = 1080, 2412  # the capture emulator's display
REGISTER_SETTLE_MS = 600  # InputReader must have added the device before the first touch
LEAD_IN_MS = 1000  # register -> first touch in the recipes

# keyboard_capture.py's key centres (1080 x 2412 px at 480 dpi, the keyboard at its default height)
R1, R2, R3, R4 = 1726, 1877, 2033, 2188
KEYS = {}
for _i, _c in enumerate('qwertyuiop'):
    KEYS[_c] = (58 + _i * 107, R1)
for _i, _c in enumerate('asdfghjkl'):
    KEYS[_c] = (112 + _i * 107, R2)
for _i, _c in enumerate('zxcvbnm'):
    KEYS[_c] = (218 + _i * 107, R3)
KEYS.update({'shift': (84, R3), 'del': (993, R3), 'sym': (84, R4), 'comma': (218, R4), 'emoji': (325, R4),
             'space': (592, R4), 'period': (859, R4), 'enter': (993, R4)})

TAP_DOWN_MS = 40
# rec_typing's and rec_undo_chip's tap pace, DOWN to DOWN. `input tap` chains ran about 10-12 ms a tap
# (r16c rec_typing, both keyboards: four-tap words 293-358 ms apart with 250 ms sleeps), faster than any
# thumb and so fast that several taps landed in one 60 Hz frame. 100 ms (about 120 wpm) puts each tap's
# DOWN and UP in their own frames (40 ms down, 60 ms up) and still lets a preview linger into the next
# tap; fast overlapping typing has its own scene (rec_rollover).
TAP_GAP_MS = 100


def _round(v):
    return int(math.floor(v + 0.5))


def key_for(ch):
    """The key centre that types `ch` (letters, space, '.' and ',')."""
    named = {' ': 'space', '.': 'period', ',': 'comma'}
    return KEYS[named.get(ch, ch.lower())]


def glide_points(word_or_points, steps_per_segment=6):
    """keyboard_capture.glide_path's points: the key centres of the word (or the given points) with
    `steps_per_segment` linear steps per pair, truncated to whole pixels, then the last centre."""
    if isinstance(word_or_points, str):
        pts = [KEYS[c] for c in word_or_points.lower()]
    else:
        pts = [(int(x), int(y)) for x, y in word_or_points]
    if len(pts) < 2:
        raise ValueError('a glide needs at least two points')
    if steps_per_segment < 1:
        raise ValueError('steps_per_segment must be at least 1')
    seq = []
    for (x0, y0), (x1, y1) in zip(pts, pts[1:]):
        for k in range(steps_per_segment):
            t = k / steps_per_segment
            seq.append((int(x0 + (x1 - x0) * t), int(y0 + (y1 - y0) * t)))
    seq.append(pts[-1])
    return seq


def glide_samples(points, t0, dur_ms, sample_ms=8):
    """(t, x, y) samples along `points` from t0 to t0 + dur_ms, evenly spaced in time, every step
    between two points taking the same time (glide_path's intent: one event per point, evenly spread).
    Each step is cut into the whole number of samples that comes closest to `sample_ms`, so every
    point (every key centre) is itself a sample; times are rounded to whole ms."""
    steps = len(points) - 1
    if steps < 1:
        raise ValueError('a glide needs at least two points')
    if dur_ms <= 0 or sample_ms < 1:
        raise ValueError('dur_ms must be > 0 and sample_ms >= 1')
    per_step = max(1, _round(dur_ms / steps / sample_ms))
    n = steps * per_step
    if dur_ms / n < 1:
        raise ValueError(f'{n} samples in {dur_ms} ms come closer than 1 ms')
    out = []
    for j in range(n + 1):
        i, k = divmod(j, per_step)
        if i == steps:
            x, y = points[-1]
        else:
            (x0, y0), (x1, y1) = points[i], points[i + 1]
            x, y = _round(x0 + (x1 - x0) * k / per_step), _round(y0 + (y1 - y0) * k / per_step)
        out.append((t0 + _round(j * dur_ms / n), x, y))
    return out


def register_command(width=WIDTH, height=HEIGHT):
    """uinput's `register` for one DIRECT multi-touch screen whose axes span width x height pixels."""
    def axis(code, maximum):
        return {'code': code, 'info': {'value': 0, 'minimum': 0, 'maximum': maximum,
                                       'fuzz': 0, 'flat': 0, 'resolution': 0}}
    return {
        'id': DEVICE_ID, 'command': 'register', 'name': DEVICE_NAME,
        'vid': VENDOR_ID, 'pid': PRODUCT_ID, 'bus': BUS,
        # 'type' before 'data' in every entry (the parser reads them in order); UI_SET_EVBIT first
        'configuration': [
            {'type': UI_SET_EVBIT, 'data': [EV_KEY, EV_ABS, EV_SYN]},
            {'type': UI_SET_KEYBIT, 'data': [BTN_TOUCH]},
            {'type': UI_SET_ABSBIT, 'data': [ABS_MT_SLOT, ABS_MT_TRACKING_ID, ABS_MT_POSITION_X,
                                             ABS_MT_POSITION_Y, ABS_MT_PRESSURE, ABS_MT_TOUCH_MAJOR]},
            {'type': UI_SET_PROPBIT, 'data': [INPUT_PROP_DIRECT]},
        ],
        'abs_info': [
            axis(ABS_MT_SLOT, SLOTS - 1),
            axis(ABS_MT_TRACKING_ID, TRACKING_ID_MAX),
            axis(ABS_MT_POSITION_X, width - 1),
            axis(ABS_MT_POSITION_Y, height - 1),
            axis(ABS_MT_PRESSURE, PRESSURE_MAX),
            axis(ABS_MT_TOUCH_MAJOR, TOUCH_MAJOR_MAX),
        ],
    }


class Contact:
    """One finger from press to lift: its (t, kind, x, y) actions in time order."""
    __slots__ = ('index', 'slot', 'actions')

    def __init__(self, index, slot):
        self.index, self.slot, self.actions = index, slot, []

    @property
    def lifted(self):
        return bool(self.actions) and self.actions[-1][1] == 'up'


class Frame:
    """One evdev report: ms from registration and its flat (type, code, value) triples, SYN_REPORT last."""
    __slots__ = ('t', 'events')

    def __init__(self, t, events):
        self.t, self.events = t, events

    def __repr__(self):
        return f'Frame({self.t}, {self.events})'


_ORDER = {'up': 0, 'move': 1, 'down': 2}  # within one frame: lifts free their slots before presses take one


class TouchScript:
    """Touches on one timeline in ms from the device's registration. Build with the primitives, then
    `frames()`, `commands()` or `json_lines()`. `end_ms` (default: the last frame) is when the device
    goes away; recipes set it to the end of their tail."""

    def __init__(self, width=WIDTH, height=HEIGHT):
        if width < 1 or height < 1:
            raise ValueError('width and height must be positive')
        self.width, self.height = width, height
        self.contacts = []
        self.end_ms = None

    # primitives -------------------------------------------------------------------------------------
    def _point(self, x, y):
        x, y = _round(x), _round(y)
        if not (0 <= x < self.width and 0 <= y < self.height):
            raise ValueError(f'({x}, {y}) is outside the {self.width} x {self.height} screen')
        return x, y

    def _add(self, contact, t, kind, x, y):
        t = _round(t)
        if contact.lifted:
            raise ValueError(f'contact {contact.index} has already lifted')
        if contact.actions and t <= contact.actions[-1][0]:
            raise ValueError(f'contact {contact.index}: {kind} at {t} ms is not after {contact.actions[-1][0]} ms')
        contact.actions.append((t, kind, x, y))

    def press(self, x, y, t, slot=None):
        """A finger goes down at (x, y) at t ms; returns the contact for move() and lift(). `slot` pins
        the multi-touch slot (else the lowest free one)."""
        if slot is not None and not 0 <= slot < SLOTS:
            raise ValueError(f'slot {slot} is outside 0..{SLOTS - 1}')
        c = Contact(len(self.contacts), slot)
        self._add(c, t, 'down', *self._point(x, y))
        self.contacts.append(c)
        return c

    def move(self, contact, x, y, t):
        self._add(contact, t, 'move', *self._point(x, y))

    def lift(self, contact, t):
        """The finger leaves at t ms where it last was (evdev lifts carry no position); returns t."""
        _, _, x, y = contact.actions[-1]
        self._add(contact, t, 'up', x, y)
        return contact.actions[-1][0]

    def hold(self, x, y, t, ms):
        """Press at t, lift ms later; returns the lift time."""
        c = self.press(x, y, t)
        return self.lift(c, t + ms)

    def tap(self, x, y, t, down_ms=TAP_DOWN_MS):
        return self.hold(x, y, t, down_ms)

    def taps(self, points, t0, gap_ms, down_ms=TAP_DOWN_MS):
        """One tap every gap_ms (DOWN to DOWN) from t0; returns the last lift time."""
        if gap_ms <= down_ms:
            raise ValueError('gap_ms must be longer than down_ms (overlapping taps are rollover())')
        end = t0
        for i, (x, y) in enumerate(points):
            end = self.tap(x, y, t0 + i * gap_ms, down_ms)
        return end

    def glide(self, word_or_points, t0, dur_ms, steps_per_segment=6, sample_ms=8):
        """A stroke through glide_path's points: DOWN on the first at t0, samples every ~sample_ms
        evenly in time, the last point reached at t0 + dur_ms, the lift one sample later. Returns the
        lift time."""
        samples = glide_samples(glide_points(word_or_points, steps_per_segment), t0, dur_ms, sample_ms)
        t, x, y = samples[0]
        c = self.press(x, y, t)
        for t, x, y in samples[1:]:
            self.move(c, x, y, t)
        return self.lift(c, t + samples[1][0] - samples[0][0])

    def swipe(self, x0, y0, x1, y1, t0, dur_ms, sample_ms=8, dwell_ms=0, end_dwell_ms=0):
        """Press at (x0, y0) at t0, stay dwell_ms, move in a straight line to (x1, y1) over dur_ms
        (samples every ~sample_ms), stay end_dwell_ms, lift. Returns the lift time."""
        start = t0 + dwell_ms
        samples = glide_samples([(x0, y0), (x1, y1)], start, dur_ms, sample_ms)
        c = self.press(x0, y0, t0)
        for t, x, y in samples[1:]:
            self.move(c, x, y, t)
        gap = samples[1][0] - samples[0][0]
        return self.lift(c, start + dur_ms + max(end_dwell_ms, gap))

    def rollover(self, text, t0, interval_ms, overlap_ms):
        """Fast typing where each key goes down overlap_ms before the previous one lifts (each held
        interval_ms + overlap_ms), on slots 0 and 1 in turn. Returns the last lift time."""
        if not 0 <= overlap_ms < interval_ms:
            raise ValueError('rollover needs 0 <= overlap_ms < interval_ms (two fingers at most)')
        end = t0
        for i, ch in enumerate(text):
            x, y = key_for(ch)
            t = t0 + i * interval_ms
            end = self.lift(self.press(x, y, t, slot=i % 2), t + interval_ms + overlap_ms)
        return end

    # output -----------------------------------------------------------------------------------------
    def frames(self):
        """The evdev reports, one per distinct action time, in time order."""
        acts = []
        for c in self.contacts:
            if not c.lifted:
                raise ValueError(f'contact {c.index} never lifts')
            for t, kind, x, y in c.actions:
                acts.append((t, _ORDER[kind], c.index, kind, x, y))
        acts.sort()
        slot_of, pos, frames = {}, {}, []
        next_id = 1
        i = 0
        while i < len(acts):
            t = acts[i][0]
            if t < REGISTER_SETTLE_MS:
                raise ValueError(f'a touch at {t} ms comes before the device is ready ({REGISTER_SETTLE_MS} ms)')
            down_before, freed, ev = len(slot_of), set(), []
            while i < len(acts) and acts[i][0] == t:
                _, _, idx, kind, x, y = acts[i]
                i += 1
                if kind == 'up':
                    slot = slot_of.pop(idx)
                    freed.add(slot)
                    ev += [EV_ABS, ABS_MT_SLOT, slot, EV_ABS, ABS_MT_TRACKING_ID, -1]
                elif kind == 'move':
                    if pos[idx] == (x, y):
                        continue  # the kernel drops unchanged values anyway
                    pos[idx] = (x, y)
                    ev += [EV_ABS, ABS_MT_SLOT, slot_of[idx], EV_ABS, ABS_MT_POSITION_X, x, EV_ABS, ABS_MT_POSITION_Y, y]
                else:
                    busy = set(slot_of.values()) | freed
                    slot = self.contacts[idx].slot
                    if slot is None:
                        free = [s for s in range(SLOTS) if s not in busy]
                        if not free:
                            raise ValueError(f'more than {SLOTS} fingers down at {t} ms')
                        slot = free[0]
                    elif slot in busy:
                        raise ValueError(f'slot {slot} is still in use at {t} ms')
                    slot_of[idx], pos[idx] = slot, (x, y)
                    ev += [EV_ABS, ABS_MT_SLOT, slot, EV_ABS, ABS_MT_TRACKING_ID, next_id,
                           EV_ABS, ABS_MT_POSITION_X, x, EV_ABS, ABS_MT_POSITION_Y, y,
                           EV_ABS, ABS_MT_PRESSURE, PRESSURE, EV_ABS, ABS_MT_TOUCH_MAJOR, TOUCH_MAJOR]
                    next_id = next_id % TRACKING_ID_MAX + 1
            if not down_before and slot_of:
                ev += [EV_KEY, BTN_TOUCH, 1]
            elif down_before and not slot_of:
                ev += [EV_KEY, BTN_TOUCH, 0]
            if ev:
                frames.append(Frame(t, tuple(ev + [EV_SYN, SYN_REPORT, 0])))
        return frames

    def duration_ms(self, frames=None):
        """When the device goes away: end_ms, else the last frame."""
        frames = self.frames() if frames is None else frames
        last = frames[-1].t if frames else 0
        if self.end_ms is not None and self.end_ms < last:
            raise ValueError(f'end_ms {self.end_ms} is before the last frame at {last} ms')
        return last if self.end_ms is None else int(self.end_ms)

    def commands(self):
        """register, then delay + inject per frame (each delay the gap on the absolute timeline), then
        a last delay that keeps the device until end_ms."""
        frames = self.frames()
        cmds = [register_command(self.width, self.height)]
        prev = 0
        for f in frames:
            cmds.append({'id': DEVICE_ID, 'command': 'delay', 'duration': f.t - prev})
            cmds.append({'id': DEVICE_ID, 'command': 'inject', 'events': list(f.events)})
            prev = f.t
        end = self.duration_ms(frames)
        if end > prev:
            cmds.append({'id': DEVICE_ID, 'command': 'delay', 'duration': end - prev})
        return cmds

    def json_lines(self):
        return ''.join(json.dumps(c, separators=(',', ':')) + '\n' for c in self.commands())


# recipes: each lays a scene from t (the lead-in) and returns when the device may go (after the tail) --

def _words(text):
    return re.findall(r'\S+\s*|\s+', text)


def _type_words(s, words, t, tap_gap_ms, down_ms, word_gap_ms):
    """Each word's keys as taps tap_gap_ms apart, word_gap_ms from a word's last lift to the next word
    (keyboard_capture's type_word + sleep .25). Returns the last lift time."""
    end = t
    for w in words:
        end = s.taps([key_for(ch) for ch in w], t, tap_gap_ms, down_ms)
        t = end + word_gap_ms
    return end


def rec_glide(s, t, first='hello', second='world', dur_ms=700, pause_ms=700, tail_ms=1000):
    """keyboard_capture's r_glide: 'hello' over 700 ms, 700 ms, 'world' over 700 ms, 1 s."""
    t = s.glide(first, t, dur_ms)
    t = s.glide(second, t + pause_ms, dur_ms)
    return t + tail_ms


def glide_hello_world(s, t, first='hello', second='world', dur_ms=600, pause_ms=600, tail_ms=800):
    """The still scene s_glide: 'hello' over 600 ms (glide_path's default), 600 ms, 'world', 800 ms."""
    return rec_glide(s, t, first, second, dur_ms, pause_ms, tail_ms)


TYPING_WORDS = 'hello how are you teh helo'


def rec_typing(s, t, words=TYPING_WORDS, tap_gap_ms=TAP_GAP_MS, down_ms=TAP_DOWN_MS, word_gap_ms=250,
               pause_ms=600, deletes=4, delete_gap_ms=120, after_delete_ms=520, last='world', tail_ms=1500):
    """keyboard_capture's r_typing: 'hello ', 'how ', 'are ', 'you ', 'teh ', 'helo' with 250 ms after
    each word and 600 ms more after the last; Delete x4 at 120 ms; 400 ms; 'world'. Its taps(gap=.12)
    also sleeps 120 ms after the last Delete, so 'world' starts 520 ms after that Delete's lift."""
    end = _type_words(s, _words(words), t, tap_gap_ms, down_ms, word_gap_ms)
    end = s.taps([KEYS['del']] * deletes, end + word_gap_ms + pause_ms, delete_gap_ms, down_ms)
    end = s.taps([key_for(ch) for ch in last], end + after_delete_ms, tap_gap_ms, down_ms)
    return end + tail_ms


def rec_accent_cursor(s, t, hold_ms=900, slide_dx=100, slide_dy=-150, slide_hold_ms=500, gap_ms=600,
                      space_hold_ms=300, drag_steps=7, drag_dx=-40, drag_step_ms=80, tail_ms=1000):
    """keyboard_capture's r_accent: 'e' down 900 ms, one move +100/-150, 500 ms, lift; 600 ms; space
    down 300 ms, 7 moves of -40 px every 80 ms, lift 80 ms after the last."""
    x, y = KEYS['e']
    c = s.press(x, y, t)
    s.move(c, x + slide_dx, y + slide_dy, t + hold_ms)
    t = s.lift(c, t + hold_ms + slide_hold_ms) + gap_ms
    x, y = KEYS['space']
    c = s.press(x, y, t)
    t += space_hold_ms
    for k in range(1, drag_steps + 1):
        s.move(c, x + drag_dx * k, y, t)
        t += drag_step_ms
    return s.lift(c, t) + tail_ms


def rec_delete_hold(s, t, wait_ms=500, hold_ms=4000, tail_ms=800):
    """keyboard_capture's r_delete_hold (field with a long text): 500 ms, Delete down 4 s, lift, 800 ms."""
    x, y = KEYS['del']
    return s.hold(x, y, t + wait_ms, hold_ms) + tail_ms


def rec_rollover(s, t, text='the quick brown fox jumps', interval_ms=70, overlap_ms=30, tail_ms=1500):
    """Fast two-thumb typing: a key every 70 ms, each going down 30 ms before the previous one lifts."""
    return s.rollover(text, t, interval_ms, overlap_ms) + tail_ms


def rec_undo_chip(s, t, text='hello how are you ', tap_gap_ms=TAP_GAP_MS, down_ms=TAP_DOWN_MS,
                  word_gap_ms=250, pause_ms=600, start_x=KEYS['del'][0], start_y=KEYS['del'][1],
                  swipe_px=230, end_y=None, dwell_ms=100, swipe_ms=500, end_dwell_ms=300, tail_ms=2000):
    """Type 'hello how are you ', then swipe left from Delete and lift: Gboard selects words as the
    finger goes, deletes them on the lift and shows the deleted text in the strip. Gboard 15.1's
    measured word thresholds for this 500 ms swipe (r19, emulator): 1 word in (140, 170] px, 2 in
    (260, 300], 3 in (360, 380], 4 in (460, 500], 5 in (500, 600]. The default swipe_px 230 deletes one
    word on Gboard; --set swipe_px=380 (the rec_undo_chip_380 scene) deletes three."""
    end = _type_words(s, _words(text), t, tap_gap_ms, down_ms, word_gap_ms)
    t = end + word_gap_ms + pause_ms
    y1 = start_y if end_y is None else end_y
    return s.swipe(start_x, start_y, start_x - swipe_px, y1, t, swipe_ms, dwell_ms=dwell_ms,
                   end_dwell_ms=end_dwell_ms) + tail_ms


RECIPES = {
    'rec_glide': rec_glide,
    'glide_hello_world': glide_hello_world,
    'rec_typing': rec_typing,
    'rec_accent_cursor': rec_accent_cursor,
    'rec_delete_hold': rec_delete_hold,
    'rec_rollover': rec_rollover,
    'rec_undo_chip': rec_undo_chip,
}
ALIASES = {'undo_chip': 'rec_undo_chip', 'rollover': 'rec_rollover'}


def build(name, width=WIDTH, height=HEIGHT, lead_in_ms=LEAD_IN_MS, **params):
    """The TouchScript of recipe `name`, its first touch lead_in_ms after registration."""
    name = ALIASES.get(name, name)
    if name not in RECIPES:
        raise KeyError(f'no recipe {name!r} (have: {", ".join(RECIPES)})')
    if lead_in_ms < REGISTER_SETTLE_MS:
        raise ValueError(f'lead_in_ms must be at least {REGISTER_SETTLE_MS} (device registration)')
    s = TouchScript(width, height)
    s.end_ms = RECIPES[name](s, lead_in_ms, **params)
    return s


def _parse_set(items):
    params = {}
    for item in items:
        key, sep, value = item.partition('=')
        if not sep or not key:
            raise ValueError(f'--set wants NAME=VALUE, got {item!r}')
        try:
            params[key] = int(value, 0)
        except ValueError:
            params[key] = value
    return params


def main(argv=None):
    ap = argparse.ArgumentParser(description='Write an absolute-time uinput touch script (JSON lines) to stdout.')
    ap.add_argument('recipe', nargs='?', help='one of --list')
    ap.add_argument('--list', action='store_true', help='list the recipes and their lengths')
    ap.add_argument('--width', type=int, default=WIDTH, help=f'display width in px (default {WIDTH})')
    ap.add_argument('--height', type=int, default=HEIGHT, help=f'display height in px (default {HEIGHT})')
    ap.add_argument('--lead-in', type=int, default=LEAD_IN_MS, dest='lead_in',
                    help=f'ms from registration to the first touch (default {LEAD_IN_MS}, at least {REGISTER_SETTLE_MS})')
    ap.add_argument('--set', action='append', default=[], metavar='NAME=VALUE',
                    help="override a recipe parameter, e.g. --set dur_ms=650 (repeatable)")
    a = ap.parse_args(argv)
    if not a.list and not a.recipe:
        ap.error('name a recipe (see --list)')
    try:
        if a.list:
            rows = []
            for name, fn in RECIPES.items():
                length = build(name, a.width, a.height, a.lead_in).duration_ms() / 1000
                rows.append(f"{name:18} {length:5.2f} s  {' '.join((fn.__doc__ or '').split())}\n")
            out = ''.join(rows)
        else:
            out = build(a.recipe, a.width, a.height, a.lead_in, **_parse_set(a.set)).json_lines()
    except (KeyError, ValueError, TypeError) as e:
        ap.error(str(e.args[0]) if isinstance(e, KeyError) and e.args else str(e))
    sys.stdout.write(out)
    return 0


if __name__ == '__main__':
    sys.exit(main())
