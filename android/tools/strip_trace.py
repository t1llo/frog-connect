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
floor, hold, show, frame.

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
and the worker tasks (name, ms, wait) that ran while the question was out (ask to done). Then medians
over all first letters. Python 3, standard library only.
"""
import argparse
import json
import re
import statistics
import sys

LINE_RE = re.compile(r'\bt=(\d+) ev=([A-Za-z]+)((?: [A-Za-z]+=\S*)*)\s*$')


def parse_line(line):
    """{'t': ns, 'ev': name, **fields} of one trace line (logcat prefix allowed), or None."""
    m = LINE_RE.search(line.rstrip('\r\n'))
    if not m:
        return None
    e = {'t': int(m.group(1)), 'ev': m.group(2)}
    for kv in m.group(3).split():
        k, _, v = kv.partition('=')
        e.setdefault(k, v)
    return e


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
        out.append(rec)
    return out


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
        lines.append('')
    m = medians(recs)
    lines.append('medians over %d first letters (ms from the key):' % len(recs))
    lines.append('  ' + '  '.join('%s %s' % (k, _f(m[k])) for k in MEDIAN_KEYS))
    return '\n'.join(lines)


def main(argv=None):
    ap = argparse.ArgumentParser(description="Lay out each first letter's strip timeline from `adb logcat -s FrogStrip` output.")
    ap.add_argument('log', help="the log file ('-' for stdin)")
    ap.add_argument('--json', action='store_true', help='print JSON (first letters and medians)')
    a = ap.parse_args(argv)
    if a.log == '-':
        lines = sys.stdin.readlines()
    else:
        with open(a.log, errors='replace') as f:
            lines = f.readlines()
    recs = first_letters(parse(lines))
    if a.json:
        print(json.dumps({'first_letters': recs, 'medians': medians(recs)}, indent=1))
    else:
        print(report(recs) if recs else 'no first letters in the log (is the trace on? see StripTrace.kt)')
    return 0


if __name__ == '__main__':
    sys.exit(main())
