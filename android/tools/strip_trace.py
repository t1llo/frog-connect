#!/usr/bin/env python3
"""Reads Frog Keyboard's strip trace (StripTrace.kt, logcat tag FrogStrip) and lays out, for every first
letter of a word, where its words lose their time between the key and the frame that shows them.

Why
    The first words come later on Frog than on Gboard (r14c-r17c rec_typing: Frog's median 130 ms from the
    first bubble to the words on the strip, Gboard's 92). The trace tells the parts apart: the worker
    queue ahead of the question, the worker starved of CPU (wall time above CPU time), the answer waiting
    for the main thread, the first letter's own hold, and the frame after the show.

usage
    adb shell setprop log.tag.FrogStrip DEBUG      # then focus a field (the trace starts with a field)
    adb logcat FrogStrip:D '*:S' > strip.log            # type, then stop logcat
    python3 android/tools/strip_trace.py strip.log [--json]

Input: logcat lines in any format that keeps the message, each message `t=<uptime ns> ev=<name> k=v ...`
(durations in ms with two decimals, `-` for one whose start was not stamped). Events, as StripTrace.kt
documents them: field, prio, key, commit, first, ask, coalesced, attach, drain, done, deliver, task, offer,
floor, hold, show, frame, frameGap; and, for --glide, glideUp, glideDecode, glideRead, glideEnd, lone, slots,
trailDraw, glideSel.

Per first letter (a `first` event; its key is the last `key` before it), all in ms from that key:
    commit        the key's text committed
    ask           the first question after the key (the one for the one-letter word, if any): kind, typed
    drain         the worker takes it (or the question that replaced it: coalesced, attach); wait = time
                  the worker spent on other tasks first
    done          computed: wall and CPU ms; starved = wall - CPU
    deliver       the answer reaches the main thread; delay after the worker posted it
    offer         each step of the first letter's wait (wait / show / showStale / pass), floor, hold
    show          the wait ends with words
    vsync         the next frame's vsync after the show (`frame` line)
and the worker tasks (name, ms, wait) that ran while the question was out (ask to done), and the main
thread's frame gaps (`frameGap`) from the key to the show's frame. Then medians over all first letters.

Frame gaps (round 23): `t=<ns> ev=frameGap ms=<gap> last=<event>`, written by the main thread's frame watch
when two consecutive frame callbacks are more than 32 ms apart (t: when the late one ran; last: the event
traced just before it). Each field's report lists them among its worker tasks, in time order, as
`frameGap  at <gap start> gap <ms> (after <event>)` in ms from the field start, and the log's count, median
and largest gap close the field report.

Worker tasks per field: after each `field` event, the first question's queue wait (its `drain` line's wait,
or for a question logged only as a task, its start - enqueue) and every worker task until the next field,
each as enqueue -> start -> end in ms from the field start; then, per task kind over the whole log, the
count and the median and largest queue wait and run time. Task lines come in any of these formats:
    t=<ns> ev=task name=<kind> ms=<wall> cpu=<ms> wait=<ms> [lane=<order|idle>] queued=<ms> start=<ms> end=<ms>
                                                               (round 22: enqueue, start, end as logged)
    t=<ns> ev=task name=<kind> ms=<wall> cpu=<ms> wait=<ms>    (end at t; start = end - ms; enqueue = start - wait)
    [t=<ns> ev=]task <kind> q=<ms> s=<ms> e=<ms>               (enqueue, start, end on the trace's clock, ms)
    t=<ns> ev=task kind=<kind> q=<ms> s=<ms> e=<ms>
queued, start, end, q, s and e are absolute times on the trace's own clock (System.nanoTime / 1e6, t's clock
in ms). A task queued while the trace was off logs `wait=-` and `queued=-`: its enqueue and wait are unknown
(printed '-', left out of the wait statistics) and it belongs to the field it started in. The lane (order:
kept in order with the questions; idle: housekeeping that runs only when no question waits) is printed with
each task, and a drain's idle=<k> (housekeeping tasks the question went ahead of) with the field's first
question.
Glide lifts (round 24, --glide): StripTrace.kt's glide-lift events, all on the main thread:
    glideUp up=<uptime ms of the stroke's last sample, '-' without> handled=<uptime ms> lag=<ms>
    glideDecode ms=<wall> cpu=<ms> n=<candidates>      the lift's final decode
    glideRead path=<mirror|editor|none> ms=<wall>      the text before the cursor at the lift
    glideEnd ms=<wall from glideUp> cpu=<ms>           onGlideEnd returns (commit and learn included)
    lone what=<lifted|alone|alts|end> reason=<frame|late|key|glide|cancel|field|swap|none>
    slots kind=<live|alone|alts> n=<filled slots>      then `frame vsync=<ns> after=<ms>` for its next frame
    trailDraw ms=<wall> pieces=<n> area=<px^2>         the overlay's trail draw (frames that draw some)
    glideSel ms=<wall>                                 onUpdateSelection near a lift
Per lift, in ms from the stroke's UP (its last sample; the handled lift when the stroke had no sample times):
the handled lag, the decode (wall, CPU, candidates), the read (path, wall), onGlideEnd's total, each `lone`
step, the first `slots kind=alone` and the first `slots kind=alts` after the lift with their frames' vsyncs
(the alternatives' vsync is the lift-to-three-slots time), every frameGap from UP - 300 to the alternatives
+ 200 with its `last=`, the trail draws from the touch (the last `key` before the UP) to the next touch or
the next lift's (count, median and largest wall, largest pieces and area) and the glideSel walls; then
medians over the lifts.
    python3 android/tools/strip_trace.py --glide glide.log [--json]
Python 3, standard library only.
"""
import argparse
import json
import re
import statistics
import sys

LINE_RE = re.compile(r'\bt=(\d+) ev=([A-Za-z]+)((?: [A-Za-z]+=\S*)*)\s*$')


# a worker task as enqueue / start / end (ms on the trace's clock), with or without the `t=<ns> ev=` prefix
TASK_RE = re.compile(r'(?:\bt=(\d+) ev=)?\btask ([A-Za-z_][\w.-]*) q=([\d.]+) s=([\d.]+) e=([\d.]+)\s*$')
# the kinds of a question when the trace logs questions as tasks too
QUESTION_KINDS = ('ask', 'question', 'request', 'prefetch', 'suggest')


def parse_line(line):
    """{'t': ns, 'ev': name, **fields} of one trace line (logcat prefix allowed), or None. A task line gets
    q, s and e (enqueue, start, end in ns), from either format (see the module's doc)."""
    line = line.rstrip('\r\n')
    m = TASK_RE.search(line)
    if m:
        q, st, en = (int(round(float(v) * 1e6)) for v in m.group(3, 4, 5))
        return _task(m.group(2), q, st, en)
    m = LINE_RE.search(line)
    if not m:
        return None
    e = {'t': int(m.group(1)), 'ev': m.group(2)}
    for kv in m.group(3).split():
        k, _, v = kv.partition('=')
        e.setdefault(k, v)
    if e['ev'] == 'task':
        if all(num(e.get(k)) is not None for k in ('q', 's', 'e')):
            return dict(_task(e.get('kind') or e.get('name'), *(int(round(num(e[k]) * 1e6)) for k in ('q', 's', 'e'))),
                        **{k: v for k, v in e.items() if k not in ('t', 'ev', 'q', 's', 'e', 'ms', 'wait')})
        if num(e.get('start')) is not None and num(e.get('end')) is not None:  # round 22: queued / start / end logged
            e['s'], e['e'] = int(round(num(e['start']) * 1e6)), int(round(num(e['end']) * 1e6))
            q = num(e.get('queued'))
            e['q'] = None if q is None else int(round(q * 1e6))  # queued=-: queued with the trace off
            return e
        ms, wait = num(e.get('ms')) or 0.0, num(e.get('wait'))
        e['e'] = e['t']
        e['s'] = e['t'] - int(round(ms * 1e6))
        e['q'] = None if wait is None else e['s'] - int(round(wait * 1e6))  # wait=-: queued with the trace off
    return e


def _task(kind, q, s, e):
    """A task event from enqueue / start / end ns: the old format's fields too (name, ms, wait), so the first
    letters' task lists read both."""
    return {'t': e, 'ev': 'task', 'name': kind, 'ms': '%.2f' % ((e - s) / 1e6), 'wait': '%.2f' % ((s - q) / 1e6),
            'q': q, 's': s, 'e': e}


def parse(lines):
    """The trace events of a log, in time order (stable for equal times)."""
    evs = [e for e in (parse_line(l) for l in lines) if e]
    for n, e in enumerate(evs):
        e['_n'] = n
    evs.sort(key=lambda e: (e['t'], e['_n']))
    return evs


def num(v):
    """A logged duration or count: float, None for '-' or a missing value."""
    if v is None or v in ('-', ''):
        return None
    try:
        return float(v)
    except ValueError:
        return None


def typed_len(v):
    """The length of a logged word: '#3' (release builds log only the count) or the letters."""
    if v is None:
        return None
    return int(v[1:]) if v.startswith('#') and v[1:].isdigit() else len(v)


def _ms(e, t0):
    return None if e is None else (e['t'] - t0) / 1e6


def first_letters(evs):
    """One dict per first letter: its timeline in ms from its key event and the worker tasks that ran
    while its question was out."""
    firsts = [i for i, e in enumerate(evs) if e['ev'] == 'first']
    out = []
    for n, fi in enumerate(firsts):
        key = next((evs[j] for j in range(fi, -1, -1) if evs[j]['ev'] == 'key'), None)
        t0 = key['t'] if key else evs[fi]['t']
        start = evs.index(key) if key else fi
        # the window runs to the next first letter's key (the words may come after the second letter's key)
        if n + 1 < len(firsts):
            nk = next((j for j in range(firsts[n + 1], -1, -1) if evs[j]['ev'] == 'key'), firsts[n + 1])
            end = max(nk, fi + 1)
        else:
            end = len(evs)
        win = evs[start:end]

        def find(ev, after=None, cond=lambda e: True):
            for e in win:
                if e['ev'] == ev and (after is None or e['t'] >= after['t']) and cond(e):
                    return e
            return None

        commit = find('commit')
        asks = [e for e in win if e['ev'] == 'ask']
        ask = next((e for e in asks if typed_len(e.get('typed')) == 1), asks[0] if asks else None)
        ids = set()
        if ask is not None:
            ids.add(ask.get('id'))
            changed = True
            while changed:  # questions that replaced this one (newest wins) or that it joined
                changed = False
                for e in win:
                    if e['ev'] == 'coalesced' and e.get('id') in ids and e.get('by') not in ids:
                        ids.add(e.get('by'))
                        changed = True
        drain = find('drain', ask, lambda e: e.get('id') in ids) if ask else None
        done = find('done', ask, lambda e: e.get('id') in ids) if ask else None
        deliver = find('deliver', ask, lambda e: e.get('id') in ids) if ask else None
        attach = find('attach', ask, lambda e: e.get('id') in ids) if ask else None
        show = find('show')
        frame = find('frame', show) if show else None
        offers = [e for e in win if e['ev'] in ('offer', 'floor', 'hold') and (show is None or e['t'] <= show['t'])]
        rec = {
            'key_t': t0,
            'key_kind': key.get('kind') if key else None,
            'commit': _ms(commit, t0),
            'ask': _ms(ask, t0),
            'ask_id': ask.get('id') if ask else None,
            'ask_kind': ask.get('kind') if ask else None,
            'ask_typed': ask.get('typed') if ask else None,
            'answer_id': (done or drain or {}).get('id'),
            'attached': attach is not None,
            'drain': _ms(drain, t0),
            'drain_wait': num(drain.get('wait')) if drain else None,
            'done': _ms(done, t0),
            'wall': num(done.get('ms')) if done else None,
            'cpu': num(done.get('cpu')) if done else None,
            'deliver': _ms(deliver, t0),
            'deliver_delay': num(deliver.get('delay')) if deliver else None,
            'offers': [{'ms': _ms(e, t0), 'ev': e['ev'], 'step': e.get('step') or e.get('what')} for e in offers],
            'show': _ms(show, t0),
            'show_stale': show.get('stale') == '1' if show else None,
            'vsync': None if frame is None or num(frame.get('vsync')) is None else (int(frame['vsync']) - t0) / 1e6,
        }
        rec['starved'] = None if rec['wall'] is None or rec['cpu'] is None else rec['wall'] - rec['cpu']
        # worker tasks that overlap the question: [ask, done] (or [ask, show] with no done line)
        q0 = ask['t'] if ask else t0
        q1 = done['t'] if done else (show['t'] if show else None)
        tasks = []
        if q1 is not None:
            for e in evs:
                if e['ev'] != 'task':
                    continue
                ms = num(e.get('ms')) or 0.0
                t_start = e['t'] - ms * 1e6
                if t_start < q1 and e['t'] > q0:
                    tasks.append({'name': e.get('name'), 'ms': ms, 'wait': num(e.get('wait')),
                                  'start': (t_start - t0) / 1e6})
        rec['tasks'] = tasks
        # main-thread frame gaps from the key to the show's frame (or the window's end without a show)
        g1 = frame['t'] if frame else (show['t'] if show else (evs[end - 1]['t'] if end > start else t0))
        rec['frame_gaps'] = [{'start': (gap_start(e) - t0) / 1e6, 'ms': num(e.get('ms')), 'last': e.get('last')}
                             for e in win if e['ev'] == 'frameGap' and e['t'] >= t0 and gap_start(e) <= g1]
        out.append(rec)
    return out


def gap_start(e):
    """A frameGap's start (ns): its line's time minus the gap (the line is written in the late frame)."""
    return e['t'] - int(round((num(e.get('ms')) or 0.0) * 1e6))


def frame_gaps(evs):
    """The log's frameGap events: count, median and largest gap (ms), and each gap's ms and last event."""
    gs = [e for e in evs if e['ev'] == 'frameGap' and num(e.get('ms')) is not None]
    ms = [num(e['ms']) for e in gs]
    return {'n': len(gs), 'median': statistics.median(ms) if ms else None, 'max': max(ms) if ms else None,
            'gaps': [{'t': e['t'], 'ms': num(e['ms']), 'last': e.get('last')} for e in gs]}


def fields(evs):
    """One dict per `field` event: its time (ns), the first question after it (id, kind, ms from the field
    start) and that question's queue wait (its drain's wait; for a question logged only as a task, start -
    enqueue), and the worker tasks enqueued until the next field (kind, q, s, e in ms from the field start,
    wait, run)."""
    starts = [i for i, e in enumerate(evs) if e['ev'] == 'field']
    out = []
    for n, fi in enumerate(starts):
        t0 = evs[fi]['t']
        end = starts[n + 1] if n + 1 < len(starts) else len(evs)
        t1 = evs[end]['t'] if end < len(evs) else None
        win = evs[fi:end]
        ask = next((e for e in win if e['ev'] == 'ask'), None)
        wait, how = None, None
        if ask is not None:
            ids = {ask.get('id')}
            for e in win:
                if e['ev'] == 'coalesced' and e.get('id') in ids:
                    ids.add(e.get('by'))
            drain = next((e for e in win if e['ev'] == 'drain' and e['t'] >= ask['t'] and e.get('id') in ids), None)
            if drain is not None and num(drain.get('wait')) is not None:
                wait, how = num(drain.get('wait')), 'drain'
            else:
                task = next((e for e in evs if e['ev'] == 'task' and e.get('name') in QUESTION_KINDS
                             and _task_at(e) >= ask['t'] - 1_000_000 and (t1 is None or _task_at(e) < t1)), None)
                if task is not None and task['q'] is not None:
                    wait, how = (task['s'] - task['q']) / 1e6, 'task'
        idle = num(drain.get('idle')) if ask is not None and drain is not None else None
        tasks = sorted((e for e in evs if e['ev'] == 'task' and _task_at(e) >= t0 and (t1 is None or _task_at(e) < t1)),
                       key=lambda e: (_task_at(e), e['s']))
        gaps = [e for e in win if e['ev'] == 'frameGap']
        out.append({
            'field_t': t0,
            'ask_id': ask.get('id') if ask else None, 'ask_kind': ask.get('kind') if ask else None,
            'ask': _ms(ask, t0), 'queue_wait': wait, 'wait_from': how,
            'idle_passed': None if idle is None else int(idle),
            'tasks': [{'kind': e.get('name'), 'lane': e.get('lane'),
                       'q': None if e['q'] is None else (e['q'] - t0) / 1e6, 's': (e['s'] - t0) / 1e6, 'e': (e['e'] - t0) / 1e6,
                       'wait': None if e['q'] is None else (e['s'] - e['q']) / 1e6, 'run': (e['e'] - e['s']) / 1e6}
                      for e in tasks],
            'frame_gaps': [{'at': (gap_start(e) - t0) / 1e6, 'ms': num(e.get('ms')), 'last': e.get('last')} for e in gaps],
        })
    return out


def _task_at(e):
    """When a task joins a field: its enqueue, or its start when it was queued with the trace off."""
    return e['s'] if e['q'] is None else e['q']


def task_kinds(evs):
    """Per task kind over the whole log: n and the median and largest queue wait and run time (ms)."""
    by = {}
    for e in evs:
        if e['ev'] == 'task':
            by.setdefault(e.get('name'), []).append((None if e['q'] is None else (e['s'] - e['q']) / 1e6, (e['e'] - e['s']) / 1e6))
    out = {}
    for k, v in sorted(by.items(), key=lambda kv: str(kv[0])):
        ws = [w for w, _ in v if w is not None]  # an unknown wait (queued with the trace off) is no 0
        out[k] = {'n': len(v), 'n_wait': len(ws), 'wait_median': statistics.median(ws) if ws else None,
                  'wait_max': max(ws) if ws else None,
                  'run_median': statistics.median(r for _, r in v), 'run_max': max(r for _, r in v)}
    return out


def fields_report(fs, kinds, gaps=None):
    lines = []
    for n, f in enumerate(fs, 1):
        if f['ask'] is None:
            lines.append('field %d (t=%d): no question' % (n, f['field_t']))
        else:
            lines.append('field %d (t=%d): first question id=%s kind=%s at %s ms, queue wait %s ms%s%s'
                         % (n, f['field_t'], f['ask_id'], f['ask_kind'], _f(f['ask']), _f(f['queue_wait']),
                            '' if f['wait_from'] is None else ' (from its %s)' % f['wait_from'],
                            '' if f.get('idle_passed') is None else ', ahead of %d idle task%s'
                            % (f['idle_passed'], '' if f['idle_passed'] == 1 else 's')))
        rows = []  # (ms from the field start, line): the tasks by enqueue (start when unknown), the gaps by start
        for t in f['tasks']:
            rows.append((t['s'] if t['q'] is None else t['q'], '  %-12s enqueue %8s  start %8s  end %8s  (wait %s, run %s%s)'
                         % (t['kind'], _f(t['q']), _f(t['s']), _f(t['e']), _f(t['wait']), _f(t['run']),
                            ', lane %s' % t['lane'] if t.get('lane') else '')))
        for gp in f.get('frame_gaps', ()):
            rows.append((gp['at'], '  %-12s at      %8s  gap %s ms (after %s)' % ('frameGap', _f(gp['at']), _f(gp['ms']), gp['last'] or '?')))
        lines += [l for _, l in sorted(rows, key=lambda r: r[0])]
    if kinds:
        lines.append('worker tasks per kind (ms): ' + '; '.join(
            '%s n%d wait median %s max %s%s, run median %s max %s'
            % (k, v['n'], _f(v['wait_median']), _f(v['wait_max']),
               '' if v.get('n_wait', v['n']) == v['n'] else ' (%d of %d known)' % (v['n_wait'], v['n']),
               _f(v['run_median']), _f(v['run_max']))
            for k, v in kinds.items()))
    if gaps and gaps['n']:
        lines.append('main-thread frame gaps > 32 ms: n%d, median %s, max %s ms' % (gaps['n'], _f(gaps['median']), _f(gaps['max'])))
    return '\n'.join(lines)


MEDIAN_KEYS = ('commit', 'ask', 'drain', 'drain_wait', 'done', 'wall', 'cpu', 'starved', 'deliver',
               'deliver_delay', 'show', 'vsync')


def medians(recs):
    out = {}
    for k in MEDIAN_KEYS:
        vs = [r[k] for r in recs if r.get(k) is not None]
        out[k] = statistics.median(vs) if vs else None
    return out


def _f(v):
    return '-' if v is None else '%.2f' % v


def report(recs):
    lines = []
    for n, r in enumerate(recs, 1):
        lines.append('first letter %d (key %s at t=%d)' % (n, r['key_kind'] or '?', r['key_t']))
        lines.append('  %8s  commit' % _f(r['commit']))
        if r['ask'] is not None:
            lines.append('  %8s  ask id=%s kind=%s typed=%s' % (_f(r['ask']), r['ask_id'], r['ask_kind'], r['ask_typed']))
        if r['answer_id'] is not None and r['answer_id'] != r['ask_id']:
            lines.append('            answered as id=%s%s' % (r['answer_id'], ' (attached)' if r['attached'] else ''))
        if r['drain'] is not None:
            lines.append('  %8s  drain (waited %s ms in the queue)' % (_f(r['drain']), _f(r['drain_wait'])))
        if r['done'] is not None:
            lines.append('  %8s  done wall %s cpu %s starved %s' % (_f(r['done']), _f(r['wall']), _f(r['cpu']), _f(r['starved'])))
        if r['deliver'] is not None:
            lines.append('  %8s  deliver (main thread %s ms after the post)' % (_f(r['deliver']), _f(r['deliver_delay'])))
        for o in r['offers']:
            lines.append('  %8s  %s %s' % (_f(o['ms']), o['ev'], o['step'] or ''))
        lines.append('  %8s  show%s' % (_f(r['show']), ' (stale)' if r['show_stale'] else ''))
        lines.append('  %8s  next vsync' % _f(r['vsync']))
        if r['tasks']:
            lines.append('  worker tasks while the question was out: ' + ', '.join(
                '%s %s ms (wait %s, from %s)' % (t['name'], _f(t['ms']), _f(t['wait']), _f(t['start'])) for t in r['tasks']))
        if r.get('frame_gaps'):
            lines.append('  main-thread frame gaps: ' + ', '.join(
                '%s ms from %s (after %s)' % (_f(g['ms']), _f(g['start']), g['last'] or '?') for g in r['frame_gaps']))
        lines.append('')
    m = medians(recs)
    lines.append('medians over %d first letters (ms from the key):' % len(recs))
    lines.append('  ' + '  '.join('%s %s' % (k, _f(m[k])) for k in MEDIAN_KEYS))
    return '\n'.join(lines)


# ---- glide lifts (round 24) ----------------------------------------------------------------------------

GLIDE_GAP_BEFORE_MS = 300.0   # frameGaps listed from this long before the UP
GLIDE_GAP_AFTER_MS = 200.0    # ... to this long after the alternatives (or the lift's window end)


def _uptime_ns(v):
    """An uptime-ms field ('-' or missing: None) as ns on the trace's clock."""
    x = num(v)
    return None if x is None else int(round(x * 1e6))


def _rel(t, t0):
    return None if t is None or t0 is None else (t - t0) / 1e6


def glide_lifts(evs):
    """One dict per `glideUp` event: the lift's timeline in ms from the stroke's UP (see the module's doc)."""
    ups = [i for i, e in enumerate(evs) if e['ev'] == 'glideUp']
    out = []
    for n, ui in enumerate(ups):
        u = evs[ui]
        up_ns = _uptime_ns(u.get('up'))
        handled_ns = _uptime_ns(u.get('handled'))
        t0 = up_ns if up_ns is not None else (handled_ns if handled_ns is not None else u['t'])
        end = ups[n + 1] if n + 1 < len(ups) else len(evs)
        prev = ups[n - 1] if n > 0 else -1
        win = evs[ui:end]

        def first(ev, after=None, cond=lambda e: True):
            for e in win:
                if e['ev'] == ev and (after is None or e['t'] >= after['t']) and cond(e):
                    return e
            return None

        def frame_after(e):
            if e is None:
                return None
            f = first('frame', e)
            return None if f is None or num(f.get('vsync')) is None else int(f['vsync'])

        decode, read, done = first('glideDecode'), first('glideRead'), first('glideEnd')
        alone = first('slots', cond=lambda e: e.get('kind') == 'alone')
        alts = first('slots', cond=lambda e: e.get('kind') == 'alts')
        alone_v, alts_v = frame_after(alone), frame_after(alts)
        # the touch: the last key down between the previous lift and this one
        touch = next((evs[j] for j in range(ui, prev, -1) if evs[j]['ev'] == 'key'), None)
        nxt = next((e for e in evs[ui:] if e['ev'] == 'key'), None)
        stop = nxt['t'] if nxt is not None else (evs[end]['t'] if end < len(evs) else None)
        lo = t0 - GLIDE_GAP_BEFORE_MS * 1e6
        hi_ref = alts_v if alts_v is not None else (alts['t'] if alts else (evs[end - 1]['t'] if end > ui else t0))
        hi = hi_ref + GLIDE_GAP_AFTER_MS * 1e6
        gaps = [{'start': _rel(gap_start(e), t0), 'ms': num(e.get('ms')), 'last': e.get('last')}
                for e in evs if e['ev'] == 'frameGap' and e['t'] >= lo and gap_start(e) <= hi]
        t_from = touch['t'] if touch is not None else (evs[prev]['t'] if prev >= 0 else None)
        draws = [e for e in evs if e['ev'] == 'trailDraw' and (t_from is None or e['t'] >= t_from)
                 and (stop is None or e['t'] < stop)]
        dms = [num(e.get('ms')) for e in draws if num(e.get('ms')) is not None]
        sels = [num(e.get('ms')) for e in evs if e['ev'] == 'glideSel' and e['t'] >= u['t'] and (stop is None or e['t'] < stop)]
        out.append({
            'up_t': t0,
            'up_known': up_ns is not None,
            'touch': _rel(touch['t'], t0) if touch is not None else None,
            'handled': _rel(handled_ns, t0) if up_ns is not None else 0.0,
            'lag': num(u.get('lag')),
            'decode_ms': num(decode.get('ms')) if decode else None,
            'decode_cpu': num(decode.get('cpu')) if decode else None,
            'candidates': int(decode['n']) if decode and str(decode.get('n', '')).isdigit() else None,
            'read_path': read.get('path') if read else None,
            'read_ms': num(read.get('ms')) if read else None,
            'end': _rel(done['t'], t0) if done else None,
            'end_ms': num(done.get('ms')) if done else None,
            'end_cpu': num(done.get('cpu')) if done else None,
            'lone': [{'ms': _rel(e['t'], t0), 'what': e.get('what'), 'reason': e.get('reason')} for e in win if e['ev'] == 'lone'],
            'alone': _rel(alone['t'], t0) if alone else None,
            'alone_vsync': _rel(alone_v, t0),
            'alts': _rel(alts['t'], t0) if alts else None,
            'alts_vsync': _rel(alts_v, t0),
            'frame_gaps': gaps,
            'trail_draws': len(draws),
            'trail_median': statistics.median(dms) if dms else None,
            'trail_max': max(dms) if dms else None,
            'trail_pieces_max': max((int(num(e.get('pieces')) or 0) for e in draws), default=None),
            'trail_area_max': max((int(num(e.get('area')) or 0) for e in draws), default=None),
            'sel_ms': [v for v in sels if v is not None],
        })
    return out


GLIDE_MEDIAN_KEYS = ('lag', 'decode_ms', 'decode_cpu', 'read_ms', 'end_ms', 'end_cpu', 'alone_vsync', 'alts_vsync',
                     'trail_median', 'trail_max')


def glide_medians(lifts):
    out = {}
    for k in GLIDE_MEDIAN_KEYS:
        vs = [r[k] for r in lifts if r.get(k) is not None]
        out[k] = statistics.median(vs) if vs else None
    return out


def glide_report(lifts, gaps=None):
    if not lifts:
        return 'no glide lifts in the log (is the trace on? see StripTrace.kt; glideUp lines come from round 24 builds)'
    lines = []
    for n, r in enumerate(lifts, 1):
        lines.append('glide lift %d (UP at t=%d%s)' % (n, r['up_t'], '' if r['up_known'] else ', no sample times: from the handled lift'))
        if r['touch'] is not None:
            lines.append('  %9s  touch (key down)' % _f(r['touch']))
        lines.append('  %9s  handled (lag %s ms)' % (_f(r['handled']), _f(r['lag'])))
        if r['decode_ms'] is not None:
            lines.append('             decode wall %s cpu %s ms, %s candidates' % (_f(r['decode_ms']), _f(r['decode_cpu']), r['candidates']))
        if r['read_path'] is not None:
            lines.append('             read path=%s wall %s ms' % (r['read_path'], _f(r['read_ms'])))
        if r['end'] is not None:
            lines.append('  %9s  glideEnd (onGlideEnd wall %s cpu %s ms)' % (_f(r['end']), _f(r['end_ms']), _f(r['end_cpu'])))
        for s in r['lone']:
            lines.append('  %9s  lone %s (%s)' % (_f(s['ms']), s['what'], s['reason']))
        if r['alone'] is not None:
            lines.append('  %9s  slots alone, frame vsync %s' % (_f(r['alone']), _f(r['alone_vsync'])))
        lines.append('  %9s  slots alts (three slots), frame vsync %s' % (_f(r['alts']), _f(r['alts_vsync'])))
        for g in r['frame_gaps']:
            lines.append('  %9s  frameGap %s ms (after %s)' % (_f(g['start']), _f(g['ms']), g['last'] or '?'))
        lines.append('             trailDraw n%d median %s max %s ms (pieces max %s, layer max %s px^2)'
                     % (r['trail_draws'], _f(r['trail_median']), _f(r['trail_max']),
                        '-' if r['trail_pieces_max'] is None else r['trail_pieces_max'],
                        '-' if r['trail_area_max'] is None else r['trail_area_max']))
        if r['sel_ms']:
            lines.append('             glideSel ' + ', '.join(_f(v) for v in r['sel_ms']) + ' ms')
        lines.append('')
    m = glide_medians(lifts)
    lines.append('medians over %d glide lifts (ms; vsyncs from the UP):' % len(lifts))
    lines.append('  ' + '  '.join('%s %s' % (k, _f(m[k])) for k in GLIDE_MEDIAN_KEYS))
    if gaps and gaps['n']:
        lines.append('main-thread frame gaps > 32 ms in the log: n%d, median %s, max %s ms' % (gaps['n'], _f(gaps['median']), _f(gaps['max'])))
    return '\n'.join(lines)


def main(argv=None):
    ap = argparse.ArgumentParser(description="Lay out each first letter's strip timeline from `adb logcat -s FrogStrip` output.")
    ap.add_argument('log', help="the log file ('-' for stdin)")
    ap.add_argument('--json', action='store_true', help='print JSON (first letters and medians)')
    ap.add_argument('--glide', action='store_true', help="lay out each glide's lift instead (round 24 events)")
    a = ap.parse_args(argv)
    if a.log == '-':
        lines = sys.stdin.readlines()
    else:
        with open(a.log, errors='replace') as f:
            lines = f.readlines()
    evs = parse(lines)
    if a.glide:
        lifts = glide_lifts(evs)
        if a.json:
            print(json.dumps({'glide_lifts': lifts, 'glide_medians': glide_medians(lifts), 'frame_gaps': frame_gaps(evs)}, indent=1))
        else:
            print(glide_report(lifts, frame_gaps(evs)))
        return 0
    recs = first_letters(evs)
    fs, kinds, gaps = fields(evs), task_kinds(evs), frame_gaps(evs)
    if a.json:
        print(json.dumps({'first_letters': recs, 'medians': medians(recs), 'fields': fs, 'task_kinds': kinds,
                          'frame_gaps': gaps}, indent=1))
    else:
        out = [report(recs) if recs else 'no first letters in the log (is the trace on? see StripTrace.kt)']
        if fs or kinds or gaps['n']:
            out += ['', fields_report(fs, kinds, gaps)]
        print('\n'.join(out))
    return 0


if __name__ == '__main__':
    sys.exit(main())
