#!/usr/bin/env python3
"""Measures the uinput recordings of Gboard and Frog Keyboard the same way every round.

From r18 the lead records the rec_* scenes with absolute-time uinput touches (touchscript.py), so both
keyboards get identical timelines and their frames compare one for one. This tool turns those recordings
into the numbers the open decisions and the judging rest on:

    rec_typing         preview linger by key position, the first words' latency on the strip, pressed frames
                       and ms per Space and Delete tap, stacked preview bubbles, the field text's changes
                       (commit lag against Gboard), and a contact sheet of the first word
    rec_glide          stroke pacing, onset previews and touch -> trail (the preview's span, the blank, the first
                       ribbon's reach against the finger, the head's lag), live-word states with the trail's
                       head key and their holds, detached fingertip dots, trail width by age, the strip's slots
                       just after each lift (with the glide_hello_world still's) and when the alternatives come
    rec_accent_cursor  whether the strip shows the clip chip or words in the long-press panel's last frame, and
                       the panel's first and full frame after the 'e' bubble (ACCENT ONSET)
    rec_rollover       preview bubbles on screen at once while two thumbs overlap, the field text's changes
                       (commit lag), the held space's pressed frames and the word-final bubbles after it, the
                       older keys' faces and bubbles, the newer key pressed before its bubble, the first words
    rec_undo_chip      the strip's state during a swipe from Delete and after the lift, the swipe's travel at
                       its first change, the words it deleted and the first words (rec_undo_chip_380: a 380 px
                       swipe)
    rec_delete_hold    the text Delete deletes while held: changes, time per character, characters, final text
    panel_onehanded    (still, read with rec_glide) the key faces' fractional edges
    panel_floating     (still, read with rec_glide) the floating card's face edges and its top row's hint digits
    emoji, emoji_search, skin_tone
                       (stills, read with rec_glide) Frog's emoji raster against Gboard's (scale and shift);
                       emoji_search also the host field's cursor
    extras_autofill    (still, read with rec_glide) the strip's autofill chips and their text
    theme_panel        (still, read with rec_glide) the title's ink centroid and the scrollbar thumb's red
    from round 23      rec_typing and rec_rollover: the strip's states paired by the typed word against Gboard's
                       (STRIP TIMELINE); every rec_*: long frame intervals while something animates (FRAME GAPS);
                       rec_glide: the strip probed in the first three-slot frame after each lift and the frames
                       from the last growth to it

usage: recording_metrics.py CAPDIR [--scenes rec_typing,rec_glide,...] [--out OUTDIR]
                            [--hold-ms 40] [--trail-cols 600,760] [--json] [--ffmpeg PATH] [--ffprobe PATH]
                            [--history [LABEL=]DIR ...]

CAPDIR holds <scene>__<gboard|frog>__<light|dark>.mp4 (keyboard_capture.py's names) and, for the stills,
<scene>__<gboard|frog>__<light|dark>.png. Each recording's
frames are extracted once, into OUTDIR/frames/<scene>__<kb>__<theme>/NNN.png with times.txt holding each
frame's pts in seconds: screenrecord writes variable frame rate (a frame only when the screen changes), so
every time here comes from the pts, never from a frame count. OUTDIR (default CAPDIR/metrics) also gets
metrics.json, metrics.txt (the table printed) and the contact sheets typing_first_word.png and
glide_live_words.png. See docs/gboard-parity.md, 'Measuring recordings', for the metrics and the gates.
--history adds earlier rounds (capture roots, extracted into DIR/metrics/frames as a run on DIR would, or
metrics folders holding frames/): the noisy gates get a pooled verdict over every round and a
'Gboard-variable' mark when Gboard's own value moves between rounds by more than the gate's tolerance.
A round that cannot be read is skipped (reported on stderr and in the pooled block); this round's outputs
are written before the earlier rounds are read.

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
    'first_words_max_ms': 1000,  # FIRST WORDS outside rec_typing: words on the strip at most this after the first bubble
    # Key-preview bubbles. A row-1 key's bubble reaches above the strip, so a thin band there sees only
    # bubbles; a row-2 key's bubble crosses the strip's lower edge. Columns where |luma - frame 0| > diff
    # in at least min_rows rows of the band, runs at least min_w px wide (gaps up to run_gap px joined).
    'bubble_diff': 10,
    'row1_band': (1508, 1518), 'row1_min_rows': 8, 'row1_min_w': 40,
    'row2_band': (1648, 1654), 'row2_min_rows': 4, 'row2_min_w': 60,
    'row2_skip_px': 10,  # row-2 columns this close to a row-1 bubble belong to that bubble
    'run_gap': 2,
    # A row-3 key's bubble (NEWER BUBBLE LAG only; bubble_scan does not see it) sits over the row-2 key
    # above it and fills the gap between rows 1 and 2: columns where luma - frame 0 > bubble_diff (the
    # bubble is brighter than the gap in both themes; a row-2 bubble's shadow there is darker) in at least
    # row3_min_rows rows of row3_band, runs at least row3_min_w px wide.
    'row3_band': (1806, 1816), 'row3_min_rows': 8, 'row3_min_w': 60,
    # NEWER BUBBLE LAG also counts a newer key's bubble that an older or adjacent bubble partly covers or that
    # is still rising into its band (bubble_scan merges two touching row-1 bubbles into one run and reads one
    # key; a rising row-2 bubble crosses row2_band narrower than row2_min_w): at least nbl_part_frac of the
    # key's own columns (its centre +- half a key pitch) pass its row's band test (bubble_bands), and as many of
    # its middle third (its centre +- a sixth of a pitch), which only its own bubble reaches (r23c: a bubble is
    # 104-112 px wide in the bands, so a neighbour's ends 0-11 px inside the key's columns).
    'nbl_part_frac': 0.4,
    # Key centres: letters, x of the first key, y; one key every key_pitch px.
    'rows': {1: ('qwertyuiop', 54, 1714), 2: ('asdfghjkl', 108, 1876), 3: ('zxcvbnm', 216, 2038)},
    'key_pitch': 108,
    # The space bar's sample pixel; a press differs from frame 0 by more than space_diff in a channel.
    # Light: rest (253,253,253), pressed (222,224,230). Dark: rest (47,49,53), pressed (63,68,76).
    'space_px': (520, 2200), 'space_diff': 6,
    # A space tap owns the pressed frames from its DOWN - before to DOWN + after (ms, on the aligned clock).
    'space_window_ms': (50, 200),
    # PRESS END (Space and Delete, report only): a tap's pressed frames from DOWN - before to UP + after
    'press_end_window_ms': (25, 70),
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
    # GLIDE ONSET DETAIL (report only): ink is projected onto the scripted path's samples within head_window
    # (px of arc behind, ahead of the finger) and nearer than ribbon_near_px (the first ribbon, against the
    # frame before the touch) or head_near_px (a frame's new trail pixels). The head is the farthest arc of
    # the first ribbon, and the head_pct percentile of a frame's new pixels when it has more than
    # head_fresh_min of them and more than head_min_px near the path; the stroke's head lag is the median
    # over its frames with the first and last head_trim of them left out, printed with its spread. A frame's
    # head looks at most head_ahead_px (about a frame of finger travel) ahead of the finger, not head_window's
    # 250: at a corner ('hello', 'world' turning back) ink near the bend projects onto the next segment and
    # reads as a head up to 250 px ahead of the finger (r21c: lags of -247 px inside a stroke).
    'head_window': (500, 250), 'ribbon_near_px': 30, 'head_near_px': 12, 'head_fresh_min': 200,
    'head_min_px': 100, 'head_pct': 98, 'head_trim': 0.2, 'head_ahead_px': 40,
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
    # Delete's sample patch (x, y, half size): off the icon, inside the key. A press differs from frame 0
    # by more than space_diff in a channel of the patch's mean. Light rest (215,223,244), pressed about
    # +27; dark rest (63,68,76), pressed about +77 (r18c, both keyboards).
    'del_px': (945, 2065), 'del_half': 4,
    # The strip's states (rec_undo_chip). Between the grid button and the right button: strip_x. The
    # background is the median luma of the side regions strip_bg_cols over the rows strip_bg_y.
    'strip_x': (150, 950), 'strip_bg_cols': ((150, 330), (750, 950)), 'strip_bg_y': (1535, 1625),
    # A chip or pill fill: in both rows fill_rows |luma - bg| in (fill_min, fill_max) (light 253 on 236,
    # dark 49 on 28), a run of at least fill_min_w px (a key-preview bubble is about 147 px wide).
    'fill_rows': (1540, 1620), 'fill_min': 8, 'fill_max': 60, 'fill_min_w': 180,
    # Ink: |luma - the background (or the fill)| > strip_ink in strip_ink_y. Ink columns closer than
    # cluster_gap px form one cluster (a word, a toolbar icon); icon_gap splits a fill's icon from its label.
    'strip_ink_y': (1545, 1615), 'strip_ink': 40, 'cluster_gap': 20, 'icon_gap': 10,
    # A divider: a run of at most divider_max_w columns where |luma - bg| > divider_diff in at least
    # divider_frac of the rows divider_y (light 196 on 236, dark 67 on 28; a glyph's stem is shorter).
    'divider_y': (1548, 1612), 'divider_diff': 28, 'divider_frac': 0.9, 'divider_max_w': 6,
    # The clip icon: the fill's first ink cluster, whose leftmost clip_edge_px columns hold ink over at
    # least clip_edge_frac of the icon's height (the clipboard's side; an undo arrow's tip is short).
    'clip_edge_px': 4, 'clip_edge_frac': 0.6,
    # A toolbar: at least toolbar_min_icons clusters, none wider than toolbar_icon_max_w. Text: ink whose
    # centre is within text_centre_tol px of the strip's centre.
    'toolbar_min_icons': 4, 'toolbar_icon_max_w': 90, 'text_centre_tol': 40,
    # The text field's text line: ink is |luma - the band's median| > field_ink; words are separated by
    # at least field_gap empty columns; a lone run narrower than field_min_w is the cursor.
    'field_box': (0, 380, 1080, 480), 'field_ink': 60, 'field_gap': 12, 'field_min_w': 8,
    # Detached fingertip dot (rec_glide): connected components of the trail mask. A dot candidate is a
    # component whose bbox is dot_size px on each side with an aspect (w / h) in dot_aspect, at least
    # dot_fill of the bbox filled and dot_young of it born within young_ms; flagged when it is at least
    # dot_gap px from the ribbon (the largest component not shaped like a dot with at least trail_new_px
    # young pixels) and within dot_reach px of the ribbon's young pixels (its growing end).
    'dot_size': (25, 45), 'dot_aspect': (0.7, 1.4), 'dot_fill': 0.6, 'dot_young': 0.5, 'young_ms': 50,
    'dot_gap': 6, 'dot_reach': 216,
    # The text field's text, every line (rec_delete_hold's text wraps to three): ink |luma - the band's
    # median| > field_ink in field_text_y. The cursor is a column run of ink at least cursor_min_h px tall
    # (65-73 px; no glyph reaches 50) and is left out. Ink rows split into clusters at gaps of more than
    # field_line_gap rows; a cluster's line is round((its centre - field_line0_y) / field_line_px). The
    # text's state is the last line and its rightmost ink; it changes when the line does or the edge moves
    # by more than field_edge_tol px (the cursor's fringe moves it 1 px while it blinks).
    'field_text_y': (385, 588), 'field_line0_y': 430, 'field_line_px': 63, 'field_line_gap': 3,
    'cursor_min_h': 50, 'field_edge_tol': 2,
    'lag_window_ms': 250,  # COMMIT LAG pairs a Frog change with a Gboard change at most this far apart
    # rec_rollover's space taps own the pressed frames from DOWN - before to DOWN + after (held 100 ms)
    'rollover_space_window_ms': (50, 300),
    # Post-lift strip (rec_glide, glide_hello_world): the frame showing post_lift_ms after a stroke's last
    # growth; a slot holds an emoji when at least emoji_min_px of its pixels have a chroma (max - min
    # channel) above emoji_chroma (text ink is grey).
    'post_lift_ms': 100, 'emoji_chroma': 60, 'emoji_min_px': 50,
    # One-handed key faces (panel_onehanded stills): below oh_y0 the background is the most common luma;
    # key rows are runs (>= oh_row_min px) of rows where more than oh_row_frac of the pixels differ from it
    # by > oh_diff. Along a row's middle scanline (and a column through each face's centre) a face is a
    # run of such pixels >= oh_min_w long, gaps up to oh_gap px joined (a glyph's antialiasing crosses the
    # background's luma); its fractional edges add the partial coverage (luma - bg) / (face - bg) of the
    # pixels outside its fully covered (>= 0.95) part. A face is a run on any of the scanlines at oh_scan_y
    # of the row's height (columns at oh_scan_x of the face's width for its top and bottom): a dark glyph
    # on a bright dark-theme face (?123, Enter) crosses the background's luma on the middle line only.
    'oh_y0': 1735, 'oh_diff': 6, 'oh_row_frac': 0.3, 'oh_row_min': 40, 'oh_min_w': 20, 'oh_gap': 4,
    'oh_scan_y': (0.25, 0.5, 0.75), 'oh_scan_x': (0.1, 0.5, 0.9),
    # rec_rollover's older keys: a held key's label is faded when the luma range of the (2 half) px square
    # around its centre falls below old_face_frac of frame 0's (the label's contrast on its face).
    'old_face_half': 22, 'old_face_frac': 0.6,
    # panel_floating (still): the floating card's keys are read as panel_onehanded's in this crop (x0, y0,
    # x1, y1); a top-row key's hint digit is the ink |luma - the face| > fl_hint_ink in x left + fl_hint_dx,
    # y fl_hint_y (left: Gboard's top-row face edges), the face's luma read at (left of the first face +
    # fl_hint_bg_dx, fl_hint_bg_y).
    'fl_crop': (240, 1560, 1080, 2080),
    'fl_hint_dx': (38, 60), 'fl_hint_y': (1588, 1612), 'fl_hint_ink': 40, 'fl_hint_bg_dx': 30, 'fl_hint_bg_y': 1600,
    # Emoji raster (stills emoji, emoji_search, skin_tone): the band (y0, y1) of emoji per scene; Gboard's
    # glyph blobs are |RGB - the band's most common colour| > raster_diff in a channel, dilated raster_dilate
    # px, 8-connected, raster_blob px on each side.
    'raster_y': {'emoji': (1360, 2140), 'emoji_search': (1100, 1360), 'skin_tone': (925, 1300)},
    'raster_diff': 24, 'raster_dilate': 6, 'raster_blob': (40, 200),
    # The host app's cursor (emoji_search): rows of ink (|luma - the box's median| > field_ink) in this box.
    'cursor_box': (0, 380, 40, 470),
    # Autofill chips (extras_autofill): runs >= af_min_w px of columns that differ from the strip's
    # background (the median of af_bg_box, the strip's left end, left of every button) by > oh_diff in any
    # of the rows af_rows; their fractional edges are read on row af_edge_y as the one-handed faces' are.
    'af_bg_box': (0, 1555, 12, 1605), 'af_rows': (1560, 1580, 1600), 'af_edge_y': 1580, 'af_min_w': 180,
    # A chip's text (AUTOFILL CHIP): ink |luma - the chip's fill (the median of its inner box)| > strip_ink and
    # > half the box's largest difference, in strip_ink_y, af_inset px inside its edges; clusters split at
    # empty columns. An ellipsis: the last three
    # clusters at most af_dot_px wide and tall, their bottoms within 2 px of the text's baseline (the median
    # bottom of the taller clusters before them: letters; the masked chip's bullets have none).
    'af_inset': 4, 'af_dot_px': 10,
    # theme_panel: the title's ink (|luma - the box's most common luma| > title_floor) and the scrollbar's
    # thumb (its largest red value in thumb_box).
    'title_box': (40, 440, 400, 580), 'title_floor': 10, 'thumb_box': (1066, 585, 1080, 1540),
    # ACCENT ONSET (rec_accent_cursor): the 'e' bubble is the first frame after acc_after_s with more than
    # acc_bubble_px pixels in acc_bubble_box whose |RGB - frame 0| summed over the channels > acc_bubble_diff;
    # the panel's pixels are panel blue (B - R > acc_blue_br and B > acc_blue_b) and differ from frame 0 by
    # more than acc_blue_diff summed, in acc_panel_box (the 'differs' test keeps the strip's blue grid button
    # out). The panel's first frame: at least acc_first_px of them after the bubble; full: acc_full_frac of
    # the recording's largest count.
    'acc_after_s': 1.2, 'acc_bubble_box': (200, 1500, 340, 1525), 'acc_bubble_diff': 40, 'acc_bubble_px': 500,
    'acc_panel_box': (0, 1300, 700, 1720), 'acc_blue_br': 45, 'acc_blue_b': 150, 'acc_blue_diff': 60,
    'acc_first_px': 150, 'acc_full_frac': 0.9,
    # STRIP TIMELINE (rec_rollover, rec_typing): the strip's band tl_box (x 140-1000 leaves the grid and the
    # right button out; y below the row-1 bubbles' band and above a row-2 bubble's top at about 1596) minus
    # the columns a row-1 bubble covers (|luma - frame 0| > bubble_diff anywhere in row1_band, widened by
    # tl_pad px). Consecutive frames whose band differs by at most tl_diff (mean |luma diff| over the columns
    # neither frame covers) are one state. States pair across the keyboards by the typed word in the left
    # slot (tl_slot): its ink (|luma - the slot's median| > strip_ink) overlaps the other's with an
    # intersection over union of at least tl_iou (the best of x shifts up to tl_shift px), over at least
    # tl_min_cols columns neither covers (r22d: the same word 0.68-0.89, another word 0.26-0.59, one-letter
    # words up to 0.71: the scripted order decides those). Consecutive states with the same left slot are
    # one; a pair is at most tl_max_ms apart.
    'tl_box': (140, 1535, 1000, 1592), 'tl_pad': 8, 'tl_diff': 2.0,
    'tl_slot': (150, 1545, 370, 1592), 'tl_iou': 0.65, 'tl_shift': 2, 'tl_min_cols': 60, 'tl_max_ms': 300,
    # FRAME GAPS (every rec_*): an interval between two frames longer than gap_ms while something animates:
    # a preview bubble in the frame before it, a glide trail (more than trail_new_px trail pixels) in it, or
    # the interval within gap_after_key_ms after a scripted touch event (DOWN, move or UP). Without a trail,
    # an interval longer than gap_rest_ms is the screen at rest (a held key's still bubble, a response that
    # is over; screenrecord writes no frame then), not a stall: a fading trail changes every frame.
    'gap_ms': 45, 'gap_after_key_ms': 300, 'gap_rest_ms': 150,
    # EMOJI MOMENTS (rec_typing, rec_rollover, rec_glide, rec_undo_chip*, the emoji_suggest still): the strip's
    # centre slot emoji_box shows an emoji when at least emoji_slot_px of its pixels have a chroma (max - min
    # channel) above emoji_chroma (both keyboards draw it at about x 507-567, y 1552-1610; a word is grey).
    # A frame without one whose box a row-1 bubble covers (|luma - frame 0| > bubble_diff in row1_band over
    # the box's columns +- tl_pad) does not end a run. Two crops show the same emoji when their chroma masks
    # overlap with an intersection over union of at least emoji_iou (the best of shifts up to emoji_shift px)
    # and the overlap's mean |RGB difference| is at most emoji_rgb (r23c rollover: the same emoji 0.87-0.99
    # and 2-9, another 0.26-0.81 and 20-126). Runs pair across the keyboards at most emoji_pair_ms apart.
    # Under a bubble the run's emoji is still compared in the box columns no bubble covers: when the run's
    # crop has at least emoji_part_px emoji pixels there, the run ends if the frame keeps under emoji_part_gone
    # of them, or if both have that many and the visible parts are not alike (emoji_part_iou, emoji_rgb).
    'emoji_box': (480, 1548, 600, 1612), 'emoji_slot_px': 200, 'emoji_iou': 0.85, 'emoji_rgb': 15,
    'emoji_shift': 3, 'emoji_pair_ms': 300, 'emoji_part_px': 100, 'emoji_part_gone': 0.25, 'emoji_part_iou': 0.6,
    # THEME PANEL THUMB (theme_panel) and EMOJI THUMB (emoji): a scrollbar thumb's rows are the rows of its
    # box whose core columns thumb_core_x are flat (each channel's range at most thumb_flat) and differ from
    # both the same row's colour at thumb_ref_x and that column's most common colour by more than thumb_diff in
    # a channel; the longest run of them. Its x extent: the columns of thumb_scan_x differing from the row's
    # colour at thumb_ref_x in its middle row; its colour: the median of its core. The theme track spans theme_track_y; a Gboard thumb over
    # thumb_offline_frac of it is the reference offline (r23c: 588-2411, the panel's content not loaded).
    'thumb_ref_x': 1060, 'thumb_scan_x': (1061, 1080), 'thumb_core_x': (1070, 1079), 'thumb_flat': 4, 'thumb_diff': 12,
    'theme_track_y': (588, 2412), 'thumb_offline_frac': 0.95, 'emoji_thumb_y': (1240, 2140),
}

FRAME_MS = 17  # one 60 Hz frame: the tolerance of every gate below
STROKE_MS = 700  # rec_glide's stroke length (touchscript.rec_glide dur_ms)
KBS = ('gboard', 'frog')
THEMES = ('light', 'dark')
SCENES = ('rec_typing', 'rec_glide', 'rec_accent_cursor', 'rec_rollover', 'rec_undo_chip', 'rec_undo_chip_380',
          'rec_delete_hold')
STILLS = ('glide_hello_world',)  # <scene>__<kb>__<theme>.png in CAPDIR, read with rec_glide
EDGE_STILLS = ('panel_onehanded',)  # stills whose key faces ONE-HANDED EDGES compares, read with rec_glide too
# stills the round-21 gates read (with rec_glide too): FLOATING EDGES and HINTS, EMOJI RASTER, HOST CURSOR,
# AUTOFILL CHIP, THEME TITLE and THUMB
EMOJI_STILLS = ('emoji_suggest',)  # stills whose centre-slot emoji EMOJI MOMENTS compares, read with rec_glide
PANEL_STILLS = ('panel_floating', 'emoji', 'emoji_search', 'skin_tone', 'extras_autofill', 'theme_panel')
# The undo scenes and their touchscript parameters (rec_undo_chip_380: the 3-word swipe of Gboard's thresholds)
UNDO_SCENES = {'rec_undo_chip': {}, 'rec_undo_chip_380': {'swipe_px': 380}}
# FIRST WORDS outside rec_typing: the recordings whose first touch is a letter tap (first_words_state)
FIRST_WORDS_SCENES = ('rec_rollover',) + tuple(UNDO_SCENES)
FIRST_WORDS_FROM = ('chip', 'empty')  # the strip states FIRST WORDS starts from (first_words_state)
CLASSES = ('mid-word', 'word-final', 'burst-final', 'repeat')
LINGER_CLASSES = ('mid-word', 'word-final')  # the classes the LINGER gate compares (enough taps per class)
LINGER_TOL_MS = FRAME_MS
PRESS_TOL = {'space': 0.3, 'del': 0.4}  # PRESS gates: |mean pressed frames per tap - Gboard's|
CHANGE_MIN_MS = 79  # LIVE HOLD: Frog's shortest gap >= min(this, Gboard's shortest)
ROLLOVER_SPACE_TOL = 1.0  # ROLLOVER SPACE: |mean pressed frames per space tap - Gboard's|
CADENCE_TOL_MS = 1.0  # DELETE HOLD: |time per character - Gboard's| (delete_rate)
CHARS_TOL = 1  # DELETE HOLD: |characters deleted - Gboard's|; Gboard deletes 70 or 71 in its own 4 s holds (r18c, r19c)
EDGE_TOL_PX = 0.15  # ONE-HANDED EDGES, FLOATING EDGES: |Frog's fractional key-face edge - Gboard's|
TOP_TOL_PX = 0.1  # ONE-HANDED TOP: |Frog's row-1 top edge - Gboard's|
STACK_TOL = 3  # STACKING rollover: |Frog's frames with >= 2 bubbles - Gboard's|
STACK_RUN_TOL = 1  # STACKING rollover: Frog's longest run <= Gboard's + this
OLDER_END_TOL_MS = 2 * FRAME_MS  # ROLLOVER OLDER BUBBLE END: |Frog's median - Gboard's|
NEWER_LAG_TOL = 1  # NEWER BUBBLE LAG: Frog's frames <= Gboard's + this
LONE_WORD_TOL_MS = 25  # LONE WORD AFTER LIFT: |Frog's median last growth -> three slots - Gboard's|
WORD_FINAL_TOL_MS = 40  # ROLLOVER SPACE BUBBLE: |Frog's median - Gboard's|, and Frog's > 0
AFTER_BUBBLE_TOL_MS = FRAME_MS  # COMMIT LAG: |Frog's commit-after-own-bubble median - Gboard's|
RATE_EXACT_MS = 0.3  # DELETE HOLD EXACT: |time per character - Gboard's|
LIVE_COUNT_TOL = 1  # LIVE CHANGES: Frog's changes >= Gboard's - this
HINT_INK_TOL = 0.06  # FLOATING HINTS: |Frog's ink / Gboard's - 1|
HINT_BOX_TOL_PX = 1  # FLOATING HINTS: every side of the ink box
RASTER_RATIO_TOL = 0.001  # EMOJI RASTER: |radius ratio - 1|
RASTER_SHIFT_TOL_PX = 0.05  # EMOJI RASTER: |dx|, |dy|
CURSOR_TOL_ROWS = 5  # HOST CURSOR: Frog's ink rows <= Gboard's + this
AF_TOL_PX = 2  # AUTOFILL CHIP: the login chip's right padding against the masked chip's, the row's two margins
TITLE_TOL_PX = 0.3  # THEME TITLE: |Frog's ink centroid x - Gboard's|
THUMB_RED = (48, 116)  # THEME THUMB (dark): Frog's largest red value in thumb_box (Gboard 83 on r20c)
TEXT_TOL_PX = 2  # UNDO AFTER LIFT: the text's extents against Gboard's
ACCENT_ONSET_TOL_MS = 10  # ACCENT ONSET: |Frog's panel first frame after the bubble - Gboard's|
TIMELINE_LATE_MS = 50  # STRIP TIMELINE: a paired state more than this after Gboard's is late
EMOJI_TOL_MS = 100  # EMOJI MOMENTS: |Frog's run start - Gboard's| on the script clock
EMOJI_THUMB_TOL_PX = 0  # EMOJI THUMB: |top|, |bottom|, |x0|, |x1| against Gboard's
EMOJI_THUMB_TOL_RGB = 2  # EMOJI THUMB: |colour - Gboard's| per channel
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


def stacking(times, keysets):
    """Preview bubbles on screen at once: per frame the number of bubbles (bubble_scan's keys), the
    frames with 2 or more and with 3 or more, and the runs of consecutive frames with 2 or more: how
    many, and the longest in frames and in ms (from its first frame to the first frame after it; a run
    reaching the last frame ends there)."""
    counts = [len(k) for k in keysets]
    runs_, start = [], None
    for i, n in enumerate(counts + [0]):
        if n >= 2 and start is None:
            start = i
        elif n < 2 and start is not None:
            end = min(i, len(times) - 1)
            runs_.append({'start_s': times[start], 'frames': i - start, 'ms': (times[end] - times[start]) * 1000})
            start = None
    longest = max(runs_, key=lambda r: (r['frames'], r['ms']), default=None)
    return {'counts': counts, 'ge2': sum(1 for n in counts if n >= 2), 'ge3': sum(1 for n in counts if n >= 3),
            'max': max(counts, default=0), 'runs': runs_,
            'longest_frames': longest['frames'] if longest else 0, 'longest_ms': longest['ms'] if longest else 0.0}


def script_events_ms(recipe, **params):
    """Every scripted touch event of the recipe (each contact's DOWN, moves and UP), ms on the uinput clock,
    sorted: FRAME GAPS' key events."""
    s = TS.build(recipe, **params)
    return sorted(a[0] for c in s.contacts for a in c.actions)


def frame_gaps(times, active, events_ms=(), g=GEOM):
    """FRAME GAPS: the intervals between consecutive frames (times, s) longer than gap_ms while something
    animates: active[i] is truthy (its value, 'bubble' or 'trail', names why) for the frame the interval starts
    with, or the interval overlaps [event, event + gap_after_key_ms] of a touch event (events_ms, ms on the
    recording's clock; why 'key'). screenrecord writes a frame only when the screen changes, so a long
    interval on a still screen is no stall: hence the animation test, and without a trail an interval longer
    than gap_rest_ms is left out as the screen at rest. Dicts from_s, to_s, ms, why."""
    import bisect
    ev = sorted(events_ms or ())
    after = g['gap_after_key_ms']
    out = []
    for i in range(1, len(times)):
        ms = (times[i] - times[i - 1]) * 1000
        if ms <= g['gap_ms']:
            continue
        why = active[i - 1] if i - 1 < len(active) else None
        if not why and ev:
            a, b = times[i - 1] * 1000, times[i] * 1000
            k = bisect.bisect_left(ev, a - after)
            if k < len(ev) and ev[k] <= b:
                why = 'key'
        if why and (why == 'trail' or ms <= g['gap_rest_ms']):
            out.append({'from_s': times[i - 1], 'to_s': times[i], 'ms': ms, 'why': why})
    return out


class StripTimeline:
    """STRIP TIMELINE: the strip's states, fed a frame at a time (add) by an analyser's own pass over the
    frames. A state starts with a frame whose tl_box band differs from the previous frame's by more than
    tl_diff over the columns no row-1 bubble covers in either. Each state keeps its left slot (tl_slot) from
    its frame with the fewest covered columns, for pairing (slot_groups, pair_slot_groups), and that frame's index
    (clean) and, when add is given the frame's RGB, its strip_slots (LATE STRIP STATE)."""

    def __init__(self, luma0, g=GEOM):
        self.luma0, self.g = luma0, g
        self.states = []
        self._prev = None

    def covered(self, luma):
        """The tl_box columns a row-1 bubble covers (bool array)."""
        np = _np()
        g = self.g
        y0, y1 = g['row1_band']
        x0, _, x1, _ = g['tl_box']
        m = (np.abs(luma[y0:y1, x0:x1] - self.luma0[y0:y1, x0:x1]) > g['bubble_diff']).any(0)
        if g['tl_pad'] and m.any():
            m = np.convolve(m.astype(np.int32), np.ones(2 * g['tl_pad'] + 1, dtype=np.int32), 'same') > 0
        return m

    def add(self, t, frame, luma, rgb=None):
        np = _np()
        g = self.g
        x0, y0, x1, y1 = g['tl_box']
        band = luma[y0:y1, x0:x1]
        cov = self.covered(luma)
        new = self._prev is None
        if not new:
            pb, pc = self._prev
            ok = ~(cov | pc)
            new = bool(ok.any()) and float(np.abs(band[:, ok] - pb[:, ok]).mean()) > g['tl_diff']
        sx0, sy0, sx1, sy1 = g['tl_slot']
        scov = cov[sx0 - x0:sx1 - x0]
        if new or int(scov.sum()) < int(self.states[-1]['_cov'].sum()):
            slot = luma[sy0:sy1, sx0:sx1]
            ink = np.abs(slot - float(np.median(slot))) > g['strip_ink']
            slots = None if rgb is None else strip_slots(rgb, luma, g)
            if new:
                self.states.append({'t': t, 'frame': frame, '_slot': ink, '_cov': scov.copy(), 'clean': frame, 'slots': slots})
            else:
                self.states[-1].update(_slot=ink, _cov=scov.copy(), clean=frame, slots=slots)
        self._prev = (band, cov)

    def result(self, clock_ms):
        """{'states': [{t, frame, script_s}], 'groups': slot_groups'} with script_s = t - clock (None without
        a clock)."""
        for s in self.states:
            s['script_s'] = None if clock_ms is None else s['t'] - clock_ms / 1000
        return {'states': [{k: v for k, v in s.items() if not k.startswith('_')} for s in self.states],
                'groups': slot_groups(self.states, self.g)}


def slot_match(a, b, g=GEOM):
    """How well two states' left-slot ink (StripTimeline's _slot, bool) overlaps: the intersection over union
    over the columns neither covers (_cov), the best of x shifts up to tl_shift px (1.0 for two empty slots);
    None when fewer than tl_min_cols columns are left."""
    np = _np()
    A, B, ca, cb = a['_slot'], b['_slot'], a['_cov'], b['_cov']
    w = A.shape[1]
    best = None
    for dx in range(-g['tl_shift'], g['tl_shift'] + 1):
        Bs, cs = np.zeros_like(B), np.ones_like(cb)  # B moved right by dx; vacated columns count as covered
        if dx >= 0:
            Bs[:, dx:], cs[dx:] = B[:, :w - dx], cb[:w - dx]
        else:
            Bs[:, :dx], cs[:dx] = B[:, -dx:], cb[-dx:]
        ok = ~(ca | cs)
        if int(ok.sum()) < g['tl_min_cols']:
            continue
        u = int((A | Bs)[:, ok].sum())
        v = 1.0 if u == 0 else int((A & Bs)[:, ok].sum()) / u
        best = v if best is None else max(best, v)
    return best


def _same_slot(a, b, g=GEOM):
    v = slot_match(a, b, g)
    return v is not None and v >= g['tl_iou']


def slot_groups(states, g=GEOM):
    """Consecutive states whose left slots match (slot_match >= tl_iou) as one: the typed word changes once
    per letter, whatever else the strip does. Dicts t, script_s, frame (the group's first state), states (its
    count), _slot and _cov (its cleanest view), clean and slots (that view's frame and its strip_slots, None when
    not read)."""
    out = []
    for s in states:
        if out:
            if _same_slot(out[-1], s, g):
                out[-1]['states'] += 1
                if int(s['_cov'].sum()) < int(out[-1]['_cov'].sum()):
                    out[-1].update(_slot=s['_slot'], _cov=s['_cov'], clean=s.get('clean'), slots=s.get('slots'))
                continue
        out.append({'t': s['t'], 'script_s': s.get('script_s'), 'frame': s['frame'], 'states': 1,
                    '_slot': s['_slot'], '_cov': s['_cov'], 'clean': s.get('clean'), 'slots': s.get('slots')})
    return out


def pair_slot_groups(ga, gb, g=GEOM):
    """The longest in-order pairing of two keyboards' slot groups (slot_groups) whose left slots match (the
    same typed word) and whose script times are at most tl_max_ms apart, in the scripted keys' order. The group holding frame 0 (the strip before the first key)
    is left out. [(index in ga, index in gb)]."""
    a = [k for k, s in enumerate(ga) if s['frame'] != 0]
    b = [k for k, s in enumerate(gb) if s['frame'] != 0]
    n, m = len(a), len(b)
    def near(x, y):
        return x.get('script_s') is None or y.get('script_s') is None or abs(x['script_s'] - y['script_s']) * 1000 <= g['tl_max_ms']
    same = [[near(ga[i], gb[j]) and _same_slot(ga[i], gb[j], g) for j in b] for i in a]
    L = [[0] * (m + 1) for _ in range(n + 1)]
    for i in range(n - 1, -1, -1):
        for j in range(m - 1, -1, -1):
            L[i][j] = max(L[i + 1][j], L[i][j + 1], L[i + 1][j + 1] + 1 if same[i][j] else 0)
    pairs, i, j = [], 0, 0
    while i < n and j < m:
        if same[i][j] and L[i][j] == L[i + 1][j + 1] + 1:
            pairs.append((a[i], b[j]))
            i, j = i + 1, j + 1
        elif L[i + 1][j] >= L[i][j + 1]:
            i += 1
        else:
            j += 1
    return pairs


# EMOJI MOMENTS --------------------------------------------------------------------------------------

def emoji_crop(rgb, g=GEOM):
    """The strip's centre slot (emoji_box) as (RGB crop, chroma mask): chroma above emoji_chroma."""
    x0, y0, x1, y1 = g['emoji_box']
    c = rgb[y0:y1, x0:x1]
    return c, (c.max(2) - c.min(2)) > g['emoji_chroma']


def emoji_same(a, b, g=GEOM):
    """How alike two centre-slot crops (emoji_crop's) are: (the best intersection over union of their chroma
    masks over shifts up to emoji_shift px, the mean largest-channel |RGB difference| over that overlap), and
    whether that is the same emoji (emoji_iou, emoji_rgb)."""
    np = _np()
    (ca, ma), (cb, mb) = a, b
    h, w = ma.shape
    k = g['emoji_shift']
    best = (0.0, None)
    for dy in range(-k, k + 1):
        for dx in range(-k, k + 1):
            # b moved by (dx, dy): compare a[y, x] with b[y - dy, x - dx] over the rows and columns both have
            ya, yb = (dy, 0) if dy >= 0 else (0, -dy)
            xa, xb = (dx, 0) if dx >= 0 else (0, -dx)
            hh, ww = h - abs(dy), w - abs(dx)
            A, B = ma[ya:ya + hh, xa:xa + ww], mb[yb:yb + hh, xb:xb + ww]
            u = int((A | B).sum()) + int(ma.sum()) - int(A.sum()) + int(mb.sum()) - int(B.sum())
            inter = A & B
            iou = int(inter.sum()) / u if u else 0.0
            if iou > best[0]:
                pa, pb = ca[ya:ya + hh, xa:xa + ww][inter], cb[yb:yb + hh, xb:xb + ww][inter]
                best = (iou, float(np.abs(pa.astype(np.int32) - pb).max(1).mean()))
    iou, rgb = best
    return iou, rgb, rgb is not None and iou >= g['emoji_iou'] and rgb <= g['emoji_rgb']


def emoji_box_covered(luma, luma0, g=GEOM):
    """Whether a row-1 bubble covers the centre slot: |luma - frame 0| > bubble_diff in row1_band over the
    emoji_box's columns +- tl_pad."""
    np = _np()
    x0, _, x1, _ = g['emoji_box']
    y0, y1 = g['row1_band']
    a, b = max(0, x0 - g['tl_pad']), x1 + g['tl_pad']
    return bool((np.abs(luma[y0:y1, a:b] - luma0[y0:y1, a:b]) > g['bubble_diff']).any())


def emoji_box_visible(luma, luma0, g=GEOM):
    """The emoji_box columns no row-1 bubble covers (bool array over the box's width): those with no column within
    tl_pad px where |luma - frame 0| > bubble_diff in row1_band. All True exactly when emoji_box_covered is False."""
    np = _np()
    x0, _, x1, _ = g['emoji_box']
    y0, y1 = g['row1_band']
    p = g['tl_pad']
    a, b = max(0, x0 - p), x1 + p
    hit = (np.abs(luma[y0:y1, a:b] - luma0[y0:y1, a:b]) > g['bubble_diff']).any(0).astype(np.int32)
    if p:
        hit = np.convolve(hit, np.ones(2 * p + 1, dtype=np.int32), 'same')
    return hit[x0 - a:x0 - a + (x1 - x0)] == 0


def emoji_part_differs(run_crop, crop, visible, g=GEOM):
    """Whether a frame under a bubble shows another emoji than a run's crop (emoji_crop's), judged in the visible
    columns only: the run's crop has at least emoji_part_px emoji pixels there and the frame keeps under
    emoji_part_gone of them, or both have that many and their visible parts are not alike (emoji_same with
    emoji_part_iou for emoji_iou). False when too little of the run's emoji shows to tell."""
    (ca, ma), (cb, mb) = run_crop, crop
    ma, mb = ma & visible[None, :], mb & visible[None, :]
    na, nb = int(ma.sum()), int(mb.sum())
    if na < g['emoji_part_px']:
        return False
    if nb < g['emoji_part_gone'] * na:
        return True
    if nb < g['emoji_part_px']:
        return False
    iou, rgb, _ = emoji_same((ca, ma), (cb, mb), g)
    return not (rgb is not None and iou >= g['emoji_part_iou'] and rgb <= g['emoji_rgb'])


class EmojiMoments:
    """EMOJI MOMENTS: the runs of frames whose strip centre slot shows an emoji, fed a frame at a time (add) by an
    analyser's own pass. A run ends at a frame without one that no row-1 bubble covers, or at a frame showing
    another emoji (emoji_same); under a row-1 bubble it ends only when the columns the bubble leaves show the
    run's emoji gone or another one (emoji_part_differs: t and y bubbles cover part of the slot all through a
    rollover). Each run keeps the crop of its frame with the most emoji pixels for pairing (pair_emoji_runs)."""

    def __init__(self, luma0, g=GEOM):
        self.luma0, self.g = luma0, g
        self.runs = []
        self._open = None

    def add(self, t, frame, rgb, luma):
        crop, mask = emoji_crop(rgb, self.g)
        n = int(mask.sum())
        run = self._open
        if n < self.g['emoji_slot_px']:
            if run is not None:
                vis = emoji_box_visible(luma, self.luma0, self.g)
                if vis.all() or emoji_part_differs(run['_crop'], (crop, mask), vis, self.g):
                    self._open = None
            return
        ys, xs = mask.nonzero()
        x0, y0 = self.g['emoji_box'][:2]
        box = (int(xs.min()) + x0, int(ys.min()) + y0, int(xs.max()) + x0, int(ys.max()) + y0)
        if run is not None and (abs(n - run['px']) > 0.02 * run['px'] or max(abs(a - b) for a, b in zip(box, run['box'])) > 2):
            # not the run's pixels: another emoji, unless a bubble over the slot explains it (then the columns it
            # leaves tell)
            vis = emoji_box_visible(luma, self.luma0, self.g)
            if vis.all():
                if not emoji_same(run['_crop'], (crop, mask), self.g)[2]:
                    run = None
            elif emoji_part_differs(run['_crop'], (crop, mask), vis, self.g):
                run = None
        if run is None:
            run = {'start_s': t, 'first': frame, 'px': -1}
            self.runs.append(run)
            self._open = run
        run.update(end_s=t, last=frame)
        if n > run['px']:
            run.update(px=n, box=box, _crop=(crop.copy(), mask.copy()))

    def result(self, clock_ms):
        """The runs: dicts start_s, end_s (recording s; first and last frame showing it), first, last (frame indices),
        px and box (its most complete frame's emoji pixels and their x0, y0, x1, y1), script_start_s and
        script_end_s (on the clock, None without one), _crop."""
        for r in self.runs:
            off = None if clock_ms is None else clock_ms / 1000
            r['script_start_s'] = None if off is None else r['start_s'] - off
            r['script_end_s'] = None if off is None else r['end_s'] - off
        return list(self.runs)


def still_emoji(rgb, g=GEOM):
    """EMOJI MOMENTS for a still (emoji_suggest): its centre-slot emoji as a run without times (EmojiMoments.result's
    dict with start_s None), or None without one."""
    crop, mask = emoji_crop(rgb, g)
    n = int(mask.sum())
    if n < g['emoji_slot_px']:
        return None
    ys, xs = mask.nonzero()
    x0, y0 = g['emoji_box'][:2]
    return {'start_s': None, 'end_s': None, 'px': n, 'script_start_s': None, 'script_end_s': None,
            'box': (int(xs.min()) + x0, int(ys.min()) + y0, int(xs.max()) + x0, int(ys.max()) + y0), '_crop': (crop, mask)}


def pair_emoji_runs(gb, fg, g=GEOM):
    """EMOJI MOMENTS' pairs: each of Gboard's runs in time order with the unpaired Frog run starting at most
    emoji_pair_ms from it, one showing the same emoji (emoji_same) before any other, then the nearest. Times
    are the script clock's when both have one, else the recordings'. Returns (pairs: dicts gboard, frog
    (the runs), ms (Frog's start - Gboard's), same, iou, rgb; Gboard's unpaired runs, Frog's unpaired runs,
    the clock: 'script' or 'recording')."""
    clocked = all(r.get('script_start_s') is not None for r in list(gb) + list(fg))
    key = 'script_start_s' if clocked else 'start_s'
    used, pairs, lone = set(), [], []
    for a in gb:
        cands = []
        for j, b in enumerate(fg):
            if j in used or a[key] is None or b[key] is None:
                continue
            ms = (b[key] - a[key]) * 1000
            if abs(ms) <= g['emoji_pair_ms']:
                iou, rgb, same = emoji_same(a['_crop'], b['_crop'], g)
                cands.append((not same, abs(ms), j, ms, iou, rgb, same))
        if not cands:
            lone.append(a)
            continue
        _, _, j, ms, iou, rgb, same = min(cands)
        used.add(j)
        pairs.append({'gboard': a, 'frog': fg[j], 'ms': ms, 'same': same, 'iou': iou, 'rgb': rgb})
    return pairs, lone, [b for j, b in enumerate(fg) if j not in used], 'script' if clocked else 'recording'


# scrollbar thumbs ---------------------------------------------------------------------------------------

def scroll_thumb(rgb, y_range, g=GEOM):
    """A scrollbar thumb at the screen's right edge between y_range (y0, y1): dict y (its first and last row), x
    (its first and last column) and rgb (its core's median colour), or None. Rows: the core columns thumb_core_x
    flat (each channel's range <= thumb_flat) and differing by more than thumb_diff in a channel both from the
    same row's colour at thumb_ref_x (what is beside the track: a header band above the content is not a thumb)
    and from the background (that column's most common colour: a glyph reaching it is not one either); the
    longest run of them. Columns: those of thumb_scan_x differing from the row's colour at thumb_ref_x in its
    middle row."""
    np = _np()
    y0, y1 = y_range
    ref = np.asarray(rgb[y0:y1, g['thumb_ref_x']], dtype=np.int32)
    vals, counts = np.unique(ref, axis=0, return_counts=True)
    bg = vals[counts.argmax()]
    c0, c1 = g['thumb_core_x']
    core = np.asarray(rgb[y0:y1, c0:c1], dtype=np.int32)
    flat = (core.max(1) - core.min(1)).max(1) <= g['thumb_flat']
    differs = ((np.abs(core - ref[:, None, :]).max(2) > g['thumb_diff']).all(1)
               & (np.abs(core - bg).max(2) > g['thumb_diff']).all(1))
    rs = runs(flat & differs, 1, 1)
    if not rs:
        return None
    a, b = max(rs, key=lambda r: r[1] - r[0])
    mid = a + (b - a) // 2
    s0, s1 = g['thumb_scan_x']
    xs = np.nonzero(np.abs(np.asarray(rgb[y0 + mid, s0:s1], dtype=np.int32) - ref[mid]).max(1) > g['thumb_diff'])[0]
    med = np.median(core[a:b + 1].reshape(-1, 3), axis=0)
    return {'y': (a + y0, b + y0), 'x': (int(xs.min()) + s0, int(xs.max()) + s0) if len(xs) else None,
            'rgb': tuple(int(round(v)) for v in med)}


def patch_diff(rgb, ref, xy, half):
    """The largest channel difference between the mean colour of the (2 half + 1)-px patch at xy and ref."""
    np = _np()
    x, y = xy
    v = rgb[y - half:y + half + 1, x - half:x + half + 1].reshape(-1, 3).mean(0)
    return float(np.abs(v - ref).max()), tuple(int(round(c)) for c in v)


def press_per_tap(times, pressed, key_taps, mode, offset, window, between=None):
    """press_frames' counts: (frames per tap, the stray pressed frames)."""
    per_tap, stray = press_frames(times, pressed, key_taps, mode, offset, window, between)
    return [len(p) for p in per_tap], stray


def press_spans(times, per_tap):
    """Each tap's visible pressed time in ms: per run of consecutive pressed frames, from its first frame
    to the frame after it (the frame that shows the key released; the video's last frame ends a run
    there), summed. 0 for a tap with no pressed frame."""
    out = []
    for idx in per_tap:
        if not idx:
            out.append(0.0)
            continue
        ms = 0.0
        for a, b in runs_of_indices(idx):
            end = times[b + 1] if b + 1 < len(times) else times[b]
            ms += (end - times[a]) * 1000
        out.append(ms)
    return out


def press_ends(times, pressed, key_taps, offset, window):
    """PRESS END per tap of one key (report only): its pressed frames from DOWN - before to UP + after (script
    ms on the clock `offset`; short enough that the next tap's press is not counted), the last one's time
    minus the scripted UP (ms; None for a tap with no pressed frame) and the visible span (press_spans').
    Returns (ends, spans); empty without a clock."""
    if offset is None:
        return [], []
    before, after = window
    per_tap = [[i for i in pressed if t['down_ms'] - before <= times[i] * 1000 - offset <= t['up_ms'] + after]
               for t in key_taps]
    ends = [None if not idx else times[idx[-1]] * 1000 - offset - t['up_ms'] for idx, t in zip(per_tap, key_taps)]
    return ends, press_spans(times, per_tap)


def runs_of_indices(idx):
    """(first, last) of each run of consecutive integers in a sorted list."""
    out = []
    for i in idx:
        if out and i == out[-1][1] + 1:
            out[-1][1] = i
        else:
            out.append([i, i])
    return [tuple(r) for r in out]


def press_frames(times, pressed, key_taps, mode, offset, window, between=None):
    """Pressed frames (indices) shared out to the taps of one key. On the scripted clock ('time') a tap
    owns the pressed frames from DOWN + offset - before to DOWN + offset + after, cut at the midpoint of
    its DOWN and the neighbouring taps' of the same key (the offset comes from the preview bubbles, so it
    carries their latency, and a press without a preview may show a little earlier or later than that);
    in the in-order fallback ('order') `between` gives each tap's (lo, hi) ms.
    A frame belongs to one tap at most. Returns (each tap's frame indices, the stray pressed frames)."""
    before, after = window
    per_tap, owned = [], set()
    for k, t in enumerate(key_taps if mode != 'none' else ()):
        if mode == 'time':
            lo, hi = t['down_ms'] + offset - before, t['down_ms'] + offset + after
            if k > 0:
                lo = max(lo, (key_taps[k - 1]['down_ms'] + t['down_ms']) / 2 + offset)
            if k + 1 < len(key_taps):
                hi = min(hi, (t['down_ms'] + key_taps[k + 1]['down_ms']) / 2 + offset)
        else:
            lo, hi = between(t)
        mine = []
        for i in pressed:
            if i not in owned and lo <= times[i] * 1000 < hi:
                mine.append(i)
                owned.add(i)
        per_tap.append(mine)
    return per_tap, [i for i in pressed if i not in owned]


def _mean(vs):
    return sum(vs) / len(vs) if vs else None


# connected components ----------------------------------------------------------------------------------

def components(mask):
    """8-connected components of a 2-D bool mask, from its row runs and a union-find over the runs that
    touch in neighbouring rows (numpy only). Returns a list of dicts: n (pixels), bbox (x0, y0, x1, y1
    inclusive) and runs [(y, x0, x1)], largest first."""
    np = _np()
    h, w = mask.shape
    pad = np.zeros((h, w + 2), dtype=np.int8)
    pad[:, 1:-1] = mask
    d = np.diff(pad, axis=1)
    ys, xs = np.nonzero(d == 1)
    _, xe = np.nonzero(d == -1)  # run [xs, xe - 1]; both in row-major order, so they pair up
    if not len(ys):
        return []
    rs = list(zip(ys.tolist(), xs.tolist(), (xe - 1).tolist()))
    parent = list(range(len(rs)))

    def find(a):
        while parent[a] != a:
            parent[a] = parent[parent[a]]
            a = parent[a]
        return a
    # first run index of every row
    row_start = {}
    for k, (y, _, _) in enumerate(rs):
        row_start.setdefault(y, k)
    for k, (y, a, b) in enumerate(rs):
        j = row_start.get(y - 1)
        if j is None:
            continue
        while j < len(rs) and rs[j][0] == y - 1:
            _, c, e = rs[j]
            if c <= b + 1 and a <= e + 1:  # 8-connected: diagonal neighbours touch
                ra, rb = find(k), find(j)
                if ra != rb:
                    parent[ra] = rb
            elif c > b + 1:
                break
            j += 1
    groups = collections.defaultdict(list)
    for k in range(len(rs)):
        groups[find(k)].append(rs[k])
    out = []
    for runs_ in groups.values():
        n = sum(b - a + 1 for _, a, b in runs_)
        out.append({'n': n, 'runs': runs_,
                    'bbox': (min(a for _, a, _ in runs_), min(y for y, _, _ in runs_),
                             max(b for _, _, b in runs_), max(y for y, _, _ in runs_))})
    out.sort(key=lambda c: -c['n'])
    return out


def component_mask(comp, shape):
    np = _np()
    m = np.zeros(shape, dtype=bool)
    for y, a, b in comp['runs']:
        m[y, a:b + 1] = True
    return m


# the text field ----------------------------------------------------------------------------------------

def field_text(luma, g=GEOM):
    """The field's text as (line, right edge): the last line holding ink (0 is the first) and its
    rightmost ink column, the cursor left out (a column run of ink at least cursor_min_h tall). None when
    the field shows no text."""
    return _field_state(_field_ink(luma, g), g)


def _field_ink(luma, g=GEOM):
    """The field's ink in field_text_y, the cursor's run cleared."""
    np = _np()
    y0, y1 = g['field_text_y']
    band = luma[y0:y1]
    ink = np.abs(band - float(np.median(band))) > g['field_ink']
    hmin = g['cursor_min_h']
    for x in np.nonzero(ink.sum(0) >= hmin)[0]:  # a few columns at most: the cursor's
        col = np.concatenate(([0], ink[:, x].astype(np.int8), [0]))
        d = np.diff(col)
        s, e = np.nonzero(d == 1)[0], np.nonzero(d == -1)[0]
        k = int(np.argmax(e - s))
        if e[k] - s[k] >= hmin:
            ink[s[k]:e[k], x] = False
    return ink


def _field_lines(ink, g=GEOM):
    """{line: its ink rows} of the field's ink (_field_ink)."""
    np = _np()
    rows = np.nonzero(ink.any(1))[0]
    if not len(rows):
        return {}
    y0 = g['field_text_y'][0]
    out = {}
    for p in np.split(rows, np.nonzero(np.diff(rows) > g['field_line_gap'])[0] + 1):
        n = max(0, int(round(((p[0] + p[-1]) / 2 + y0 - g['field_line0_y']) / g['field_line_px'])))
        out[n] = np.concatenate([out[n], p]) if n in out else p
    return out


def _field_state(ink, g=GEOM):
    lines = _field_lines(ink, g)
    if not lines:
        return None
    top = max(lines)
    xs = _np().nonzero(ink[lines[top]].any(0))[0]
    return (top, int(xs.max()))


def field_word_count(ink, g=GEOM):
    """The words on every line of the field's ink (_field_ink): runs split at field_gap or more empty
    columns, runs narrower than field_min_w left out."""
    return sum(1 for rows in _field_lines(ink, g).values()
               for a, b in runs(ink[rows].any(0), 1, g['field_gap']) if b - a + 1 >= g['field_min_w'])


def text_changes(times, states, offset_ms=0.0, tol=GEOM['field_edge_tol']):
    """The field text's changes (field_text states per frame): dicts ms (recording ms - offset_ms), frame,
    line and edge (None when the field empties), from frame 1 on: a new line, or the edge moving by more
    than tol px from the frame before."""
    return [{'ms': times[i] * 1000 - offset_ms, 'frame': i,
             'line': states[i][0] if states[i] else None, 'edge': states[i][1] if states[i] else None}
            for i in range(1, len(states)) if _changed(states[i - 1], states[i], tol)]


def _changed(prev, st, tol):
    if prev is None and st is None:
        return False
    return prev is None or st is None or st[0] != prev[0] or abs(st[1] - prev[1]) > tol


def commit_lags(gb, fg, tol=GEOM['field_edge_tol'], window_ms=GEOM['lag_window_ms']):
    """Pairs each of Frog's text changes (text_changes, on the scripted clock) with Gboard's change to the
    same text: the same line, the edge within tol px, nearest in time and at most window_ms away. Returns
    dicts line, edge, gboard_ms, frog_ms, lag_ms (Frog - Gboard)."""
    out = []
    for c in fg:
        if c['line'] is None:
            continue
        near = [d for d in gb if d['line'] == c['line'] and abs(d['edge'] - c['edge']) <= tol
                and abs(c['ms'] - d['ms']) <= window_ms]
        if near:
            d = min(near, key=lambda d: abs(c['ms'] - d['ms']))
            out.append({'line': c['line'], 'edge': c['edge'], 'gboard_ms': d['ms'], 'frog_ms': c['ms'],
                        'lag_ms': c['ms'] - d['ms']})
    return out


def first_offset(pairs):
    """The clock offset of the earliest bubble matched to a scripted letter (recording ms - script ms):
    the keyboard's first touch, before any backlog. None without pairs."""
    if not pairs:
        return None
    b, L = min(pairs, key=lambda p: p[0]['start_ms'])
    return b['start_ms'] - L['down_ms']


def median_offset(pairs):
    """The clock offset over every bubble matched to a scripted letter (the median of recording ms - script
    ms): the keyboard's usual preview latency, which neither a slow first bubble nor one late bubble moves.
    COMMIT LAG's clock. None without pairs."""
    return statistics.median(p[0]['start_ms'] - p[1]['down_ms'] for p in pairs) if pairs else None


def bubble_drift(pairs, offset):
    """How far the later bubbles start from their scripted DOWN on the clock `offset` (first_offset's):
    stats of bubble start - (DOWN + offset) over every matched bubble but the earliest (whose residual is 0
    by construction). A keyboard whose whole touch pipeline falls behind during a burst drifts late; one
    whose first bubble was slow drifts early. None without later bubbles."""
    later = sorted(pairs, key=lambda p: p[0]['start_ms'])[1:]
    return stats([b['start_ms'] - (L['down_ms'] + offset) for b, L in later])


def commit_after_bubble(changes, taps, pairs, offset):
    """Each letter's field change minus its own bubble's start (ms, both in the same recording: no clock
    between keyboards). The changes (text_changes on the clock `offset`) map in order to the taps that
    move the text's ink (letters and Delete; a space moves none), so only when their counts agree; a
    letter without a matched bubble is left out. None when the counts differ (two letters committed in
    one frame, an auto-correction's extra change)."""
    text = [i for i, t in enumerate(taps) if len(t['key']) == 1 or t['key'] == 'del']
    if not changes or len(changes) != len(text):
        return None
    start = {L['index']: b['start_ms'] for b, L in pairs}
    return [c['ms'] + offset - start[i] for c, i in zip(changes, text) if i in start]


def ll_gap(times, keysets, occluded, taps, offset, key='l'):
    """The frames between two taps of the same key in a row ('ll' of hello) that show no bubble for it:
    from the first tap's UP to a frame after the second's DOWN on the clock `offset` (recording ms - script
    ms, the bubbles' median: a bubble due at DOWN may come a frame late), frames whose bubble_scan keys
    lack `key` (a frame where a row-1 bubble masks its columns cannot tell, and is not counted). Returns
    dict window_ms, frames (in the window), gaps (their ms) or None when the script has no such pair or
    there is no clock."""
    if offset is None:
        return None
    pair = next(((a, b) for a, b in zip(taps, taps[1:]) if a['key'] == key and b['key'] == key), None)
    if pair is None:
        return None
    lo, hi = pair[0]['up_ms'], pair[1]['down_ms'] + FRAME_MS
    inside = [i for i, t in enumerate(times) if lo <= t * 1000 - offset < hi]
    return {'window_ms': (lo, hi), 'frames': len(inside),
            'gaps': [times[i] * 1000 - offset for i in inside if key not in keysets[i] and key not in occluded[i]]}


def key_contrast(luma, g=GEOM):
    """Each letter key's label contrast: the luma range of the (2 old_face_half) px square around its
    centre (the label on its face; a faded or missing label lowers it). {letter: range}."""
    h = g['old_face_half']
    out = {}
    for k, (x, y) in key_centres(g).items():
        p = luma[y - h:y + h, x - h:x + h]
        out[k] = float(p.max() - p.min())
    return out


def older_held(taps, t):
    """The letter taps held at script ms t (DOWN <= t < UP) after a newer tap's DOWN (rollover: the older
    finger is still down when the next key goes down)."""
    return [a for a in taps if len(a['key']) == 1 and a['down_ms'] <= t < a['up_ms']
            and any(a['down_ms'] < b['down_ms'] <= t for b in taps)]


def bubble_covered(keys, g=GEOM):
    """The keys whose label a shown bubble (bubble_scan's keys) draws over: a row-2 key's bubble covers the
    row-1 keys less than a key pitch away in x (a row-1 key's bubble is above the keyboard)."""
    kc = key_centres(g)
    letters1 = g['rows'][1][0]
    return {k for b in keys if b in g['rows'][2][0] for k in letters1 if abs(kc[k][0] - kc[b][0]) < g['key_pitch']}


def older_faces(times, contrasts, keysets, taps, offset, g=GEOM):
    """ROLLOVER OLDER FACE: per frame (on the clock `offset`) the older held keys (older_held) of rows 1-2,
    judged once a newer tap's bubble shows (the newer press has rendered: Gboard then shows the older key's
    label at rest even while the older bubble lingers, so a label still dimmed under a stacked bubble is a
    fault) or once the key's own bubble has gone (a key that looks pressed after its bubble went). A judged
    key is faded when its label contrast (key_contrast) is below old_face_frac of frame 0's; keys another
    bubble draws over (bubble_covered) are not judged. Before a newer bubble shows, a key with its bubble
    up is still the pressed one on both keyboards and is not judged. Row-3 keys are left out: bubble_scan
    does not see their bubbles. Returns dict frames (frames with a judged older held key) and faded (dicts
    ms, keys)."""
    base = contrasts[0]
    seen = set(g['rows'][1][0]) | set(g['rows'][2][0])
    n, faded = 0, []
    for i, t in enumerate(times):
        ms = t * 1000 - offset
        shown = set(keysets[i])
        covered = bubble_covered(keysets[i], g)
        judged = []
        for a in older_held(taps, ms):
            if a['key'] not in seen or a['key'] in covered:
                continue
            newer = any(a['down_ms'] < b['down_ms'] <= ms and b['key'] in shown for b in taps)
            if newer or a['key'] not in shown:
                judged.append(a['key'])
        if not judged:
            continue
        n += 1
        keys = ''.join(k for k in judged if contrasts[i][k] < g['old_face_frac'] * base[k])
        if keys:
            faded.append({'ms': ms, 'keys': keys})
    return {'frames': n, 'faded': faded}


def older_bubble_ends(pairs, taps, offset):
    """ROLLOVER OLDER BUBBLE END: for every letter whose next tap goes down while it is still held, its
    bubble's first missing frame minus its scripted UP (ms, on the clock `offset`). Bubbles whose end a
    row-1 bubble may hide are left out, as are row-3 keys (bubble_scan does not see them). Dicts key,
    index, ms, in script order."""
    out = []
    for b, L in pairs:
        i = L['index']
        if i + 1 >= len(taps) or taps[i + 1]['down_ms'] >= L['up_ms'] or b.get('occluded'):
            continue
        out.append({'key': L['key'], 'index': i, 'ms': b['start_ms'] + b['life_ms'] - offset - L['up_ms']})
    return sorted(out, key=lambda a: a['index'])


def row3_bubbles(luma, luma0, g=GEOM):
    """The row-3 keys whose preview bubble shows (over the row-2 key above it): runs of row3_band columns
    brighter than frame 0 by more than bubble_diff in at least row3_min_rows rows. Sorted list."""
    y0, y1 = g['row3_band']
    m = ((luma[y0:y1] - luma0[y0:y1]) > g['bubble_diff']).sum(0) >= g['row3_min_rows']
    return sorted({key_in_row((a + b) / 2, 3, g) for a, b in runs(m, g['row3_min_w'], g['run_gap'])})


def bubble_bands(luma, luma0, g=GEOM):
    """The columns each row's bubble band test passes (bool arrays over the frame's width): row 1 and row 2 as
    bubble_scan reads them before its runs (|luma - frame 0| > bubble_diff in min_rows rows of the band), row 3
    as row3_bubbles (brighter only). NEWER BUBBLE LAG's partly covered bubbles (bubble_part)."""
    np = _np()
    d = g['bubble_diff']
    out = []
    for band, rows in (('row1_band', 'row1_min_rows'), ('row2_band', 'row2_min_rows')):
        y0, y1 = g[band]
        out.append((np.abs(luma[y0:y1] - luma0[y0:y1]) > d).sum(0) >= g[rows])
    y0, y1 = g['row3_band']
    out.append(((luma[y0:y1] - luma0[y0:y1]) > d).sum(0) >= g['row3_min_rows'])
    return tuple(out)


def bubble_part(bands, key, g=GEOM):
    """Whether key's bubble shows at least in part: nbl_part_frac or more of its own columns (its centre +- half a
    key pitch) and of their middle third (its centre +- a sixth of a pitch) pass its row's band test (bubble_bands).
    A neighbour's bubble is about a key pitch wide and reaches at most the edge of them, never the middle third, so
    bubbles on both neighbours of a key without its own do not count; an older bubble over the newer one leaves
    the newer one's middle and far side."""
    for row, (letters, x0, _) in g['rows'].items():
        if key in letters:
            cx = x0 + g['key_pitch'] * letters.index(key)
            half, third = g['key_pitch'] // 2, g['key_pitch'] // 6
            m = bands[row - 1][max(0, cx - half):cx + half]
            c = bands[row - 1][max(0, cx - third):cx + third]
            return bool(len(m)) and float(m.mean()) >= g['nbl_part_frac'] and bool(len(c)) and float(c.mean()) >= g['nbl_part_frac']
    return False


def newer_bubble_lag(times, contrasts, keysets, occluded, row3, taps, offset, g=GEOM, bands=None):
    """NEWER BUBBLE LAG: in a rollover, the frames where the newer key of a pair (a letter going down while
    the previous tap is still held) shows its pressed face (its label contrast below old_face_frac of frame
    0's, as ROLLOVER OLDER FACE reads it) but no bubble of its own yet. Each newer tap is looked at from the
    midpoint of its DOWN and the previous DOWN to its UP (script ms on the clock `offset`), up to the first
    frame showing its bubble (bubble_scan's keys for rows 1-2, row3_bubbles' for row 3; with bands, a frame's
    bubble_bands, also its bubble in part, bubble_part: r23c light Frog's i bubble half under the older u
    bubble, its s bubble rising beside p). Frames where its
    label is under another bubble (bubble_covered, and a row-3 bubble over the row-2 keys within a key
    pitch) or where a row-1 bubble hides its row-2 bubble (occluded) cannot tell and are left out.
    Returns dicts key, index, frames (the lag frames' times, s) and ms (the first lag frame to the frame
    showing its bubble, or to the frame after the last lag frame when none shows), for the pairs with lag
    frames; and the number of pairs looked at."""
    kc = key_centres(g)
    row2 = g['rows'][2][0]
    base = contrasts[0]
    clock = [t * 1000 - offset for t in times]
    out, looked = [], 0
    for j in range(1, len(taps)):
        a, b = taps[j - 1], taps[j]
        if len(b['key']) != 1 or b['key'] not in kc or not a['down_ms'] < b['down_ms'] < a['up_ms']:
            continue
        looked += 1
        k = b['key']
        lo, hi = (a['down_ms'] + b['down_ms']) / 2, b['up_ms']
        lag, shown_at, after_last = [], None, None
        for i, t in enumerate(clock):
            if t < lo:
                continue
            if t >= hi:
                break
            shown = set(keysets[i]) | set(row3[i])
            if k in shown:
                shown_at = i
                break
            covered = bubble_covered(keysets[i], g) | {c for r in row3[i] for c in row2
                                                        if abs(kc[c][0] - kc[r][0]) < g['key_pitch']}
            if k in covered or k in occluded[i]:
                continue
            if bands is not None and bubble_part(bands[i], k, g):
                shown_at = i
                break
            if contrasts[i][k] < g['old_face_frac'] * base[k]:
                lag.append(i)
                after_last = i + 1 if i + 1 < len(times) else i
        if not lag:
            continue
        end = shown_at if shown_at is not None else after_last
        out.append({'key': k, 'index': j, 'frames': [times[i] for i in lag], 'ms': (times[end] - times[lag[0]]) * 1000})
    return {'pairs': looked, 'lags': out}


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


def _tap_events(taps, clock_ms):
    """FRAME GAPS' key events of scripted taps: each DOWN and UP on the recording's clock (ms; none without
    a clock)."""
    if clock_ms is None:
        return []
    return sorted(v + clock_ms for t in taps for v in (t['down_ms'], t['up_ms']))


def analyse_typing(fr, hold_ms=TS.TAP_DOWN_MS, g=GEOM, taps=None):
    """rec_typing: bubbles and their lingers by class, first words, space press. One pass over the frames."""
    np = _np()
    taps = scripted_taps('rec_typing') if taps is None else taps
    luma0, rgb0 = fr.luma(0), fr.rgb(0)
    sx, sy = g['space_px']
    ref = rgb0[sy, sx].copy()
    dh = g['del_half']
    dx, dy = g['del_px']
    del_ref = rgb0[dy - dh:dy + dh + 1, dx - dh:dx + dh + 1].reshape(-1, 3).mean(0)
    cx0, cy0, cx1, cy1 = g['chip_box']
    keysets, hidden, chip, space, dele, field = [], [], [], [], [], []
    tl = StripTimeline(luma0, g)
    em = EmojiMoments(luma0, g)
    for i in range(len(fr)):
        luma, rgb = fr.luma(i), fr.rgb(i)
        tl.add(fr.times[i], i, luma, rgb)
        em.add(fr.times[i], i, rgb, luma)
        keys, occ = bubble_scan(luma, luma0, g)
        keysets.append(keys)
        hidden.append(occ)
        field.append(field_text(luma, g))
        chip.append(float(np.abs(luma[cy0:cy1, cx0:cx1] - luma0[cy0:cy1, cx0:cx1]).mean()))
        space.append((int(np.abs(rgb[sy, sx] - ref).max()), tuple(int(v) for v in rgb[sy, sx])))
        dele.append(patch_diff(rgb, del_ref, g['del_px'], dh))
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

    starts = {L['index']: b['start_ms'] for b, L in pairs}

    def between(t):  # the in-order fallback: between its neighbours' bubbles
        k = taps.index(t)
        lo = max((v for idx, v in starts.items() if idx < k), default=None)
        hi = min((v for idx, v in starts.items() if idx > k), default=None)
        lo = -1e9 if lo is None else lo
        hi = 1e9 if hi is None else hi + 1  # a burst may show the key and the next letter in one frame
        return lo, hi
    # without bubbles no tap can own a frame: all stray
    pressed = [i for i, (d, _) in enumerate(space) if d > g['space_diff']]
    space_frames, stray_i = press_frames(times, pressed, [t for t in taps if t['key'] == 'space'], mode, offset,
                                         g['space_window_ms'], between)
    per_tap = [len(p) for p in space_frames]
    spans = press_spans(times, space_frames)
    stray = [{'t': times[i], 'rgb': space[i][1]} for i in stray_i]
    off1 = first_offset(pairs)
    clock = median_offset(pairs)
    changes = text_changes(times, field, clock or 0.0, g['field_edge_tol'])
    del_pressed = [i for i, (d, _) in enumerate(dele) if d > g['space_diff']]
    del_per_tap, del_stray = press_per_tap(times, del_pressed, [t for t in taps if t['key'] == 'del'], mode, offset,
                                           g['space_window_ms'], between)
    clocked = offset if mode == 'time' else None
    win = g['press_end_window_ms']
    space_end, space_tap_ms = press_ends(times, pressed, [t for t in taps if t['key'] == 'space'], clocked, win)
    del_end, del_tap_ms = press_ends(times, del_pressed, [t for t in taps if t['key'] == 'del'], clocked, win)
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
                  'median_per_tap': statistics.median(per_tap) if per_tap else None,
                  'mean_per_tap': _mean(per_tap), 'stray': stray, 'total': len(pressed),
                  'span_ms': spans, 'mean_span_ms': _mean(spans), 'end_ms': space_end, 'tap_span_ms': space_tap_ms},
        'del': {'rest_rgb': tuple(int(round(v)) for v in del_ref), 'frames': [times[i] for i in del_pressed],
                'per_tap': del_per_tap, 'mean_per_tap': _mean(del_per_tap),
                'stray': [{'t': times[i], 'rgb': dele[i][1]} for i in del_stray], 'total': len(del_pressed),
                'end_ms': del_end, 'tap_span_ms': del_tap_ms},
        'stacking': stacking(times, keysets),
        # the field text's changes on the bubbles' median clock (COMMIT LAG); the later bubbles' drift
        # from the first bubble's clock
        'first_offset_ms': off1,
        'clock_ms': clock,
        'field_changes': changes,
        'bubble_drift': None if off1 is None else bubble_drift(pairs, off1),
        'commit_after_bubble': None if clock is None else commit_after_bubble(changes, taps, pairs, clock),
        'll_gap': ll_gap(times, keysets, hidden, taps, clock if mode == 'time' else None),  # no scripted clock: omitted
        # STRIP TIMELINE and FRAME GAPS: on the bubbles' median clock (none in the in-order fallback)
        'strip_timeline': tl.result(clock if mode == 'time' else None),
        'emoji_runs': em.result(clock if mode == 'time' else None),
        'frame_gaps': frame_gaps(times, ['bubble' if k else None for k in keysets],
                                 _tap_events(taps, clock if mode == 'time' else None), g),
    }


def first_words_state(fr, keysets, taps, g=GEOM):
    """FIRST WORDS in a recording other than rec_typing whose first touch is a letter tap: from the first
    frame showing a bubble to the first frame whose strip (strip_state) shows words (one or more dividers),
    at most first_words_max_ms later. A row-1 bubble over the strip moves rec_typing's chip_box (its first
    key, h, is in row 2), so the dividers decide here. Only when frame 0's strip is the clip chip or empty
    (idle): dict from (frame 0's state), first_bubble_s, first_words_s and first_words_ms (None without
    words)."""
    times = fr.times
    out = {'from': None, 'first_bubble_s': None, 'first_words_s': None, 'first_words_ms': None}
    if not taps or len(taps[0]['key']) != 1:
        return out
    out['from'] = strip_state(fr.luma(0), g)['state']
    fb = next((i for i, k in enumerate(keysets) if k), None)
    if fb is None or out['from'] not in FIRST_WORDS_FROM:
        return out
    out['first_bubble_s'] = times[fb]
    for i in range(fb, len(fr)):
        if (times[i] - times[fb]) * 1000 > g['first_words_max_ms']:
            break
        if strip_state(fr.luma(i), g)['state'] == 'words':
            out['first_words_s'] = times[i]
            out['first_words_ms'] = (times[i] - times[fb]) * 1000
            break
    return out


def analyse_rollover(fr, g=GEOM, taps=None):
    """rec_rollover: the preview bubbles on screen at once, per frame (stacking); on the first bubble's
    clock, the space bar's pressed frames per space tap; on the bubbles' median clock, how long each
    word-final bubble stays after the next space's DOWN, the field text's changes, the older held keys'
    faded labels and when the older bubbles end after their UP. One pass."""
    np = _np()
    taps = scripted_taps('rec_rollover') if taps is None else taps
    luma0, rgb0 = fr.luma(0), fr.rgb(0)
    sx, sy = g['space_px']
    ref = rgb0[sy, sx].copy()
    keysets, hidden, field, pressed, contrast, row3, bands = [], [], [], [], [], [], []
    tl = StripTimeline(luma0, g)
    em = EmojiMoments(luma0, g)
    for i in range(len(fr)):
        luma, rgb = fr.luma(i), fr.rgb(i)
        tl.add(fr.times[i], i, luma, rgb)
        em.add(fr.times[i], i, rgb, luma)
        keys, occ = bubble_scan(luma, luma0, g)
        keysets.append(keys)
        hidden.append(occ)
        row3.append(row3_bubbles(luma, luma0, g))
        bands.append(bubble_bands(luma, luma0, g))
        field.append(field_text(luma, g))
        contrast.append(key_contrast(luma, g))
        if int(np.abs(rgb[sy, sx] - ref).max()) > g['space_diff']:
            pressed.append(i)
    times = fr.times
    out = {'frames': len(fr), 'stacking': stacking(times, keysets)}
    bubbles = bubble_lifetimes(times, keysets, hidden)
    letters = classify_letters(taps)
    _, pairs = align_bubbles(bubbles, letters)
    off = first_offset(pairs)
    active = ['bubble' if k else None for k in keysets]
    if off is None:
        return dict(out, align='none', space={'frames': [times[i] for i in pressed]},
                    strip_timeline=tl.result(None), emoji_runs=em.result(None), frame_gaps=frame_gaps(times, active, (), g))
    spaces = [t for t in taps if t['key'] == 'space']
    frames, stray = press_frames(times, pressed, spaces, 'time', off, g['rollover_space_window_ms'])
    # the word-final bubbles on the median clock, as older_bubble_ends: a late first bubble would put the
    # space's DOWN early and every word-final bubble's end too soon after it
    clock = median_offset(pairs)
    after = []
    for b, L in pairs:
        nxt = taps[L['index'] + 1] if L['index'] + 1 < len(taps) else None
        if nxt and nxt['key'] == 'space' and not b['occluded']:
            after.append({'key': L['key'], 'index': L['index'], 'ms': b['start_ms'] + b['life_ms'] - (nxt['down_ms'] + clock)})
    after.sort(key=lambda a: a['index'])
    changes = text_changes(times, field, clock, g['field_edge_tol'])
    return dict(out, align='time', first_offset_ms=off, clock_ms=clock, matched=len(pairs), field_changes=changes,
                bubble_drift=bubble_drift(pairs, off), commit_after_bubble=commit_after_bubble(changes, taps, pairs, clock),
                older_faces=older_faces(times, contrast, keysets, taps, clock, g),
                older_bubble_ends=older_bubble_ends(pairs, taps, clock),
                newer_bubble_lag=newer_bubble_lag(times, contrast, keysets, hidden, row3, taps, clock, g, bands),
                first_words=first_words_state(fr, keysets, taps, g),
                space={'frames': [times[i] for i in pressed],
                       'down_ms': [(times[p[0]] * 1000 - off) if p else None for p in frames],
                       'per_tap': [len(p) for p in frames], 'mean_per_tap': _mean([len(p) for p in frames]),
                       'span_ms': press_spans(times, frames), 'stray': [times[i] for i in stray]},
                word_final_after_space=after,
                strip_timeline=tl.result(clock), emoji_runs=em.result(clock),
                frame_gaps=frame_gaps(times, active, _tap_events(taps, clock), g))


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


def scripted_strokes(recipe='rec_glide', **params):
    """The recipe's strokes from touchscript: dicts down_ms, up_ms, x, y (the touch-down point) and path (every
    sample's (ms, x, y), what the finger tells the keyboard), in order."""
    s = TS.build(recipe, **params)
    out = [{'down_ms': c.actions[0][0], 'up_ms': c.actions[-1][0], 'x': c.actions[0][2], 'y': c.actions[0][3],
            'path': [(a[0], a[2], a[3]) for a in c.actions]}
           for c in s.contacts if len(c.actions) > 2]
    return sorted(out, key=lambda c: c['down_ms'])


def path_arcs(path):
    """A scripted path's samples as numpy arrays: ms, x, y and the arc length (px) from its first sample."""
    np = _np()
    a = np.asarray(path, dtype=float)
    arc = np.concatenate([[0.0], np.cumsum(np.hypot(np.diff(a[:, 1]), np.diff(a[:, 2])))])
    return a[:, 0], a[:, 1], a[:, 2], arc


def finger_arc(path, ms):
    """How far along its path (px of arc) the scripted finger is ms after its DOWN."""
    np = _np()
    t, _, _, arc = path_arcs(path)
    return float(np.interp(t[0] + ms, t, arc))


def project_on_path(ys, xs, path, centre_arc, g=GEOM, max_d=None):
    """The arc length (px) of the nearest path sample for each ink pixel (screen ys, xs) within max_d px of
    the path (default head_near_px), the samples restricted to head_window around centre_arc (the finger's
    arc: a stroke that crosses itself, like 'world', must not project ink onto its other pass). numpy array."""
    np = _np()
    _, px, py, arc = path_arcs(path)
    back, ahead = g['head_window']
    keep = (arc >= centre_arc - back) & (arc <= centre_arc + ahead)
    if not keep.any() or not len(xs):
        return np.zeros(0)
    px, py, arc = px[keep], py[keep], arc[keep]
    d2 = (np.asarray(xs, dtype=float)[:, None] - px[None, :]) ** 2 + (np.asarray(ys, dtype=float)[:, None] - py[None, :]) ** 2
    near = d2.argmin(1)
    lim = (g['head_near_px'] if max_d is None else max_d) ** 2
    return arc[near[d2[np.arange(len(near)), near] < lim]]


GAP_CAP_PX = 60  # detached_dots measures a dot's gap to the ribbon up to this far


def detached_dots(mask, birth_ms, t_ms, g=GEOM, y_off=0):
    """Fingertip dots drawn apart from the trail in one frame: components of the trail mask of a dot's
    size and shape (dot_size, dot_aspect, dot_fill), mostly young (dot_young of their pixels born within
    young_ms), at least dot_gap px from the ribbon (the largest other component with at least
    trail_new_px young pixels) and within dot_reach px of the ribbon's young pixels, its growing end.
    birth_ms: per pixel, when it last turned on from below trail_new_from. Returns dicts bbox (screen
    px), centre, gap (px, capped at GAP_CAP_PX) and reach (px)."""
    np = _np()
    young = mask & (t_ms - birth_ms <= g['young_ms'])
    comps = components(mask)
    if len(comps) < 2:
        return []
    lo, hi = g['dot_size']
    alo, ahi = g['dot_aspect']

    def nyoung(c):
        return int(sum(int(young[y, a:b + 1].sum()) for y, a, b in c['runs']))

    def dot_shaped(c):
        x0, y0, x1, y1 = c['bbox']
        w, h = x1 - x0 + 1, y1 - y0 + 1
        return lo <= w <= hi and lo <= h <= hi and alo <= w / h <= ahi and c['n'] >= g['dot_fill'] * w * h
    ribbon = next((c for c in comps if not dot_shaped(c) and nyoung(c) >= g['trail_new_px']), None)
    if ribbon is None:
        return []
    rmask = component_mask(ribbon, mask.shape)
    ryy, rxx = np.nonzero(rmask & young)
    out = []
    for c in comps:
        if c is ribbon or not dot_shaped(c) or nyoung(c) < g['dot_young'] * c['n']:
            continue
        x0, y0, x1, y1 = c['bbox']
        cy = np.concatenate([np.full(b - a + 1, y) for y, a, b in c['runs']])
        cx = np.concatenate([np.arange(a, b + 1) for _, a, b in c['runs']])
        mx, my = float(cx.mean()), float(cy.mean())
        reach = float(np.sqrt(((rxx - mx) ** 2 + (ryy - my) ** 2).min())) if len(rxx) else None
        if reach is None or reach > g['dot_reach']:
            continue
        # the gap: from the dot's outline (its row ends, top and bottom rows) to the ribbon nearby
        pad = GAP_CAP_PX
        ey = [y for y, a, b in c['runs'] for _ in (a, b)] + [y for y, a, b in c['runs'] if y in (y0, y1) for _ in range(a, b + 1)]
        ex = [v for _, a, b in c['runs'] for v in (a, b)] + [x for y, a, b in c['runs'] if y in (y0, y1) for x in range(a, b + 1)]
        ey, ex = np.asarray(ey), np.asarray(ex)
        wy0, wx0 = max(0, y0 - pad), max(0, x0 - pad)
        wy, wx = np.nonzero(rmask[wy0:y1 + pad + 1, wx0:x1 + pad + 1])
        gap = float(pad)
        if len(wy):
            d2 = (wx[:, None] + wx0 - ex[None, :]) ** 2 + (wy[:, None] + wy0 - ey[None, :]) ** 2
            gap = min(gap, float(np.sqrt(d2.min())))
        if gap < g['dot_gap']:
            continue
        out.append({'bbox': (x0, y0 + y_off, x1, y1 + y_off), 'centre': (round(mx), round(my) + y_off),
                    'gap': round(gap, 1), 'reach': round(reach, 1)})
    return out


def ribbon_head(fr, touch, first, last, touch_s, path, fresh_px, g=GEOM):
    """GLIDE ONSET DETAIL for one stroke (report only): the first ribbon (its first trail frame against the
    frame before the touch: the previous stroke's tail is still fading) and its x-extent, its head's arc
    along the scripted path against the finger's arc then (the finger at touch_s + the frame's ms on the
    script), and the head's lag behind the finger while it moves (px, and ms at the path's mean speed).
    Without a scripted path only the x-extent."""
    np = _np()
    out = {'ribbon_x': None, 'ribbon_head_arc': None, 'finger_arc': None, 'head_lag_px': None, 'head_lag_ms': None,
           'head_lag_frames': 0, 'head_lag_iqr_px': None, 'head_lag_range_px': None}
    ty0, ty1 = g['trail_y']
    before = max(0, (first if touch is None else touch) - 1)
    rb, rf = fr.rgb(before)[ty0:ty1], fr.rgb(first)[ty0:ty1]
    mask = ((rf[:, :, 2] - rf[:, :, 0]) - (rb[:, :, 2] - rb[:, :, 0])) > g['trail_sig']
    cols = np.nonzero(mask.sum(0) >= g['trail_min_run'])[0]
    if len(cols):
        out['ribbon_x'] = (int(cols.min()), int(cols.max()))
    if not path or len(path) < 2:
        return out
    times = fr.times
    farc = finger_arc(path, (times[first] - touch_s) * 1000)
    ys, xs = np.nonzero(mask)
    arcs = project_on_path(ys + ty0, xs, path, farc, g, g['ribbon_near_px'])
    out['finger_arc'] = farc
    out['ribbon_head_arc'] = float(arcs.max()) if len(arcs) else None
    t, _, _, arc = path_arcs(path)
    speed = float(arc[-1] / (t[-1] - t[0])) if t[-1] > t[0] else None
    lags = []
    ahead = g['head_ahead_px']
    gh = dict(g, head_window=(g['head_window'][0], ahead))  # a frame's head: about a frame of travel ahead at most
    for j in range(first, last + 1):
        ms = (times[j] - touch_s) * 1000
        if j not in fresh_px or ms > t[-1] - t[0]:  # only while the finger moves: after it stops the trail catches up
            continue
        f = finger_arc(path, ms)
        a = project_on_path(fresh_px[j][0], fresh_px[j][1], path, f, gh)
        if len(a) > g['head_min_px']:
            lag = f - float(np.percentile(a, g['head_pct']))
            if lag >= -ahead:
                lags.append(lag)
    if lags:
        cut = int(len(lags) * g['head_trim']) if len(lags) > 5 else 0
        mid = lags[cut:len(lags) - cut] or lags
        out['head_lag_px'] = statistics.median(mid)
        out['head_lag_ms'] = None if not speed else out['head_lag_px'] / speed
        out['head_lag_frames'] = len(lags)
        q1, q3 = np.percentile(lags, [25, 75])
        out['head_lag_iqr_px'] = (float(q1), float(q3))
        out['head_lag_range_px'] = (float(min(lags)), float(max(lags)))
    return out


def live_holds(states, t0, t1):
    """The live word's changes while a stroke's trail grows (states with t0 <= t <= t1, s). A state whose
    'live' is False shows no new live word (a preview bubble over the strip, the clip chip flashing in):
    it ends the hold before it but is no change. Returns the change times in ms from t0, the gaps
    between consecutive changes and the shortest, and the longest hold: from a change to the next state
    (or to t1). The time before the first change (the previous stroke's words) is no hold."""
    win = [st for st in states if t0 <= st['t'] <= t1]
    ms = [(st['t'] - t0) * 1000 for st in win if st.get('live', True)]
    gaps = [b - a for a, b in zip(ms, ms[1:])]
    holds = []
    for k, st in enumerate(win):
        if not st.get('live', True):
            continue
        end = win[k + 1]['t'] if k + 1 < len(win) else t1
        holds.append(((end - st['t']) * 1000, (st['t'] - t0) * 1000))
    top = max(holds, default=None)
    return {'changes_ms': ms, 'gaps_ms': gaps, 'min_gap_ms': min(gaps) if gaps else None,
            'longest_hold_ms': top[0] if top else None, 'longest_hold_at_ms': top[1] if top else None}


def longest_rest_ms(path):
    """The longest time (ms) a scripted path's finger stays on one point: rec_glide's hello rests 175 ms on
    l. 0 for a path of fewer than two samples."""
    best, since = 0, None
    for k, (ms, x, y) in enumerate(path or ()):
        if k == 0 or (x, y) != (path[k - 1][1], path[k - 1][2]):
            since = ms
        best = max(best, ms - since)
    return best


def stroke_clusters(growth, times, g=GEOM, touches=()):
    """The strokes of a glide recording: growth frames (indices into times, s) no more than stroke_gap_ms
    apart, at least stroke_min_frames of them. When that finds more strokes than touches (the scripted
    ones), the closest neighbours merge while their gap is within stroke_gap_ms plus the longest rest the
    script makes on a key (the finger resting there draws nothing, and a keyboard that draws the move after
    it late opens a gap no lift made) and shorter than the script's shortest time between a lift and the
    next touch-down. r22c dark Frog: the trail stood 270 ms after hello's 175 ms rest on l, and the l -> o
    end of hello read as a stroke of its own, world as stroke 3."""
    clusters = []
    for i in growth:
        if clusters and (times[i] - times[clusters[-1][-1]]) * 1000 <= g['stroke_gap_ms']:
            clusters[-1].append(i)
        else:
            clusters.append([i])
    clusters = [c for c in clusters if len(c) >= g['stroke_min_frames']]
    touches = list(touches or ())
    if not touches or len(clusters) <= len(touches):
        return clusters
    limit = g['stroke_gap_ms'] + max(longest_rest_ms(t.get('path')) for t in touches)
    apart = [b['down_ms'] - a['up_ms'] for a, b in zip(touches, touches[1:]) if 'down_ms' in b and 'up_ms' in a]
    if apart:
        limit = min(limit, min(apart) - 1)
    while len(clusters) > len(touches):
        gaps = [(times[b[0]] - times[a[-1]]) * 1000 for a, b in zip(clusters, clusters[1:])]
        k = min(range(len(gaps)), key=gaps.__getitem__)
        if gaps[k] > limit:
            break
        clusters[k:k + 2] = [clusters[k] + clusters[k + 1]]
    return clusters


def analyse_glide(fr, g=GEOM, cols=None, touches=None):
    """rec_glide: strokes (pacing, onset previews, live-word holds, detached dots), live-word states,
    trail width by age. One pass. touches: the strokes' touch-down points (scripted_strokes' dicts with
    x, y); by default rec_glide's, used when the recording shows as many strokes."""
    np = _np()
    cols = tuple(cols or g['trail_cols'])
    touches_scripted = touches is None
    touches = scripted_strokes('rec_glide') if touches is None else touches
    ty0, ty1 = g['trail_y']
    lx0, ly0, lx1, ly1 = g['live_box']
    half = g['trail_col_half']
    rgb0, luma0 = fr.rgb(0), fr.luma(0)
    br0 = rgb0[ty0:ty1, :, 2] - rgb0[ty0:ty1, :, 0]
    times = fr.times
    yy, xx = np.mgrid[ty0:ty1, 0:br0.shape[1]]
    discs = [((xx - p['x']) ** 2 + (yy - p['y']) ** 2) <= g['key_pitch'] ** 2 for p in touches]
    birth = np.full(br0.shape, -1e12)
    per = []
    prev_sig = prev_head = prev_live = last_head = clean_live = None
    prev_covered = False
    states = []
    tracks = {x: [] for x in cols}
    samples = {x: [] for x in cols}
    fresh_px = {}  # frame -> (ys, xs) of its new trail pixels (screen px), for the head lag
    em = EmojiMoments(luma0, g)
    bx0, by0, bx1, by1 = g['tl_box']
    prev_band = None
    for i in range(len(fr)):
        rgb, luma = fr.rgb(i), fr.luma(i)
        reg = rgb[ty0:ty1]
        br = reg[:, :, 2] - reg[:, :, 0]
        sig = br - br0
        mask = sig > g['trail_sig']
        fresh = mask if prev_sig is None else mask & (prev_sig < g['trail_new_from'])
        new = 0 if prev_sig is None else int(fresh.sum())
        if new > g['head_fresh_min']:
            fy, fx = np.nonzero(fresh)
            fresh_px[i] = (fy + ty0, fx)
        t_ms = times[i] * 1000
        birth[fresh] = t_ms
        head_mask = (br > g['head_sig']) & (reg[:, :, 2] > g['head_b'])
        head = None
        if prev_head is not None:
            ys, xs = np.nonzero(head_mask & ~prev_head)
            if len(xs) > g['head_new_px']:
                head = last_head = nearest_key(float(xs.mean()), float(ys.mean()) + ty0, g)
        prev_sig, prev_head = sig, head_mask
        live = luma[ly0:ly1, lx0:lx1]
        keys = bubble_keys(luma, luma0, g)
        chip = strip_is_chip(rgb, g)
        # a preview bubble over the strip's centre hides the live word; the frame it leaves shows a new
        # word only when it differs from the last frame before the bubble
        covered = any(abs(key_centres(g)[k][0] - (lx0 + lx1) / 2) < (lx1 - lx0) / 2 + g['key_pitch'] / 2 for k in keys)
        if prev_live is None or float(np.abs(live - prev_live).mean()) > g['live_diff']:
            word = not covered and not chip and (not prev_covered or clean_live is None
                                                 or float(np.abs(live - clean_live).mean()) > g['live_diff'])
            # the head: this frame's, else the last one seen (a state often changes a frame after its key)
            states.append({'t': times[i], 'frame': i, 'head': head or last_head, 'head_now': head is not None,
                           'trail_px': int(mask.sum()), 'live': word})
        prev_live, prev_covered = live, covered
        if not covered:
            clean_live = live
        em.add(times[i], i, rgb, luma)
        band = luma[by0:by1, bx0:bx1]
        per.append({'trail_px': int(mask.sum()), 'new': new, 'keys': keys,
                    'slots3': three_slots(luma, g), 'field': field_text(luma, g),
                    'strip_d': 0.0 if prev_band is None else float(np.abs(band - prev_band).mean()),
                    'near': [(int((fresh & d).sum()), int((mask & d).sum())) for d in discs],
                    'dots': detached_dots(mask, birth, t_ms, g, ty0)})
        prev_band = band
        for x in cols:
            col = sig[:, max(0, x - half):x + half + 1].mean(1)
            kept = []
            for y, h in trail_runs(col, g):
                yc = y + h / 2
                peak = float(col[y - ty0:y - ty0 + h].max())
                near = [tr for tr in tracks[x] if abs(tr['y'] - yc) <= g['trail_track_px'] and not tr.get('used')]
                born = t_ms
                if near:
                    tr = min(near, key=lambda tr: abs(tr['y'] - yc))
                    tr['used'] = True
                    fresh_run = (t_ms - tr['birth'] >= g['trail_fresh_min_age_ms']
                                 and (h - tr['h'] > g['trail_fresh_grow_px'] or peak - tr['peak'] > g['trail_fresh_rise']))
                    if not fresh_run:
                        born = tr['birth']
                kept.append({'y': yc, 'birth': born, 'h': h, 'peak': peak})
                samples[x].append((t_ms - born, h))
            tracks[x] = kept

    # strokes: clusters of growth frames
    growth = [i for i in range(1, len(per)) if per[i]['new'] > g['trail_new_px']]
    clusters = stroke_clusters(growth, times, g, touches)
    scripted = len(clusters) == len(touches)
    strokes = []
    boundary = 0
    for k, c in enumerate(clusters):
        first, last = c[0], c[-1]
        cluster_first = first
        if scripted:
            # the new stroke's ribbon: fresh ink within a key of its touch-down point, with the trail
            # still growing in the next frames (the previous stroke's ageing tail is never fresh)
            for i in range(boundary + 1, last + 1):
                if per[i]['near'][k][0] >= g['trail_new_px'] and any(
                        per[j]['new'] > g['trail_new_px'] for j in range(i + 1, min(i + 4, len(per)))):
                    first = i
                    break
        nxt = clusters[k + 1][0] if k + 1 < len(clusters) else len(per)
        # the alternatives may come in the last growth frame itself (the trail's last bit drawn late)
        slots = next((i for i in range(last, nxt) if per[i]['slots3']), None)
        # the first touch: the earliest frame showing a preview within onset_window_ms before the first
        # trail frame and after the previous stroke (the first trail frame itself when none does)
        touch = None
        for i in range(first - 1, boundary, -1):
            if (times[first] - times[i]) * 1000 > g['onset_window_ms']:
                break
            if per[i]['keys']:
                touch = i
        onset = [] if touch is None else [i for i in range(touch, first) if per[i]['keys']]
        # the preview's visible span: from the touch to the first frame without it (the first trail frame
        # when it lasts that long); the blank: from there to the first trail frame
        gone = None if touch is None else next((i for i in range(touch + 1, first + 1) if not per[i]['keys']), first)
        dots = [(i, d) for i in range(first, last + 1) for d in (per[i]['dots'] or ())]
        touch_s = None if touch is None else times[touch]
        strokes.append({
            'touch_s': touch_s, 'touch_from': 'preview' if touch is not None else None,
            'first_trail_s': times[first], 'last_growth_s': times[last],
            'growth_first_s': times[cluster_first],
            'slots_s': None if slots is None else times[slots],
            'duration_ms': (times[last] - times[first]) * 1000,
            'last_to_slots_ms': None if slots is None else (times[slots] - times[last]) * 1000,
            'onset_previews': len(onset),
            'onset_keys': [per[i]['keys'] for i in onset],
            'preview_span_ms': None if touch is None else (times[gone] - times[touch]) * 1000,
            'blank_ms': None if touch is None else (times[first] - times[gone]) * 1000,
            '_touch_i': touch, '_first_i': first, '_last_i': last, '_slots_i': slots,
            'dot_frames': sorted({i for i, _ in dots}),
            'dots': [dict(d, frame=i, t=times[i]) for i, d in dots],
            # the alternatives: the first three-slot frame after the live word (the previous stroke's
            # alternatives may still show when this one starts)
            '_alts': next((i for i in range(first, last + 1) if per[i]['slots3']
                           and any(not per[j]['slots3'] for j in range(first, i))), None),
        })
        # GLIDE TEXT TO SLOTS: the first frame from the first trail frame on whose field text changes (the glided
        # word committed; not from the last growth frame: the r23c recapture's Frog commits while its trail still
        # grows, and the text may come after the three slots: Gboard's stroke 2 there, a frame later), and the first frame from the three-slot frame on whose strip band (tl_box) the next frame
        # changes by at most tl_diff (the alternatives settled: three_slots may pass on a frame they fade in on); GLIDE
        # FRAME CADENCE: the frame intervals while the trail shows (more than trail_new_px
        # trail pixels in the interval's first frame), from the first trail frame to the last growth frame and
        # from there until the trail has gone or the next stroke starts
        text = next((i for i in range(max(1, first), nxt) if _changed(per[i - 1]['field'], per[i]['field'], g['field_edge_tol'])), None)
        before, after = [], []
        for i in range(first, min(nxt, len(per)) - 1):
            if per[i]['trail_px'] <= g['trail_new_px']:
                if i >= last:
                    break
                continue
            (before if i < last else after).append((times[i + 1] - times[i]) * 1000)
        settled = None if slots is None else next((i for i in range(slots, len(per))
                                                   if i + 1 >= len(per) or per[i + 1]['strip_d'] <= g['tl_diff']), None)
        strokes[-1].update(text_s=None if text is None else times[text], text_frame=text,
                           slots_frame=slots, settled_s=None if settled is None else times[settled],
                           cadence={'before_ms': before, 'after_ms': after})
        boundary = slots if slots is not None else last
    # A stroke whose touch shows no preview (Frog's light 'world' in r18c) takes its touch from the
    # script: the touch-down time on the clock of the strokes that do show one (preview latency included).
    offs = [s['touch_s'] * 1000 - touches[k]['down_ms'] for k, s in enumerate(strokes) if scripted and s['touch_s'] is not None]
    for k, s in enumerate(strokes):
        if s['touch_s'] is None:
            if offs:
                s['touch_s'], s['touch_from'] = (touches[k]['down_ms'] + statistics.median(offs)) / 1000, 'script'
            else:
                s['touch_s'], s['touch_from'] = s['first_trail_s'], 'trail'
        alts = s.pop('_alts')
        s['touch_to_last_ms'] = (s['last_growth_s'] - s['touch_s']) * 1000
        s['onset_ms'] = (s['first_trail_s'] - s['touch_s']) * 1000
        # the live word while the trail grows: up to the last growth frame or the frame before the
        # alternatives (three slots), whichever comes first
        end = s['last_growth_s'] if alts is None else times[max(0, alts - 1)]
        s['live'] = live_holds(states, s['touch_s'], end)
        # the strip just after the lift: the first frame showing three slots after the last growth (r23: a
        # fixed post_lift_ms probe landed before Frog's alternatives, on its lone word), else the frame
        # showing post_lift_ms after the last growth
        si = s['_slots_i']
        if si is None:
            t = s['last_growth_s'] + g['post_lift_ms'] / 1000
            i = max((j for j in range(len(fr)) if times[j] <= t + 1e-9), default=0)
        else:
            i = si
        s['post_lift'] = {'s': times[i], 'frame': i, 'slots': strip_slots(fr.rgb(i), fr.luma(i), g),
                          'at': 'three slots' if si is not None else '%d ms' % g['post_lift_ms']}
        # LONE WORD AFTER LIFT's frames: every frame time from the last growth to the three-slot frame
        s['lift_frames_s'] = [] if si is None else [times[j] for j in range(s['_last_i'], si + 1)]
        # LONE WORD AFTER LIFT: the alternatives (three slots) after the scripted UP, on the touches' clock
        s['up_to_slots_ms'] = None
        if scripted and offs and s['slots_s'] is not None:
            s['up_to_slots_ms'] = s['slots_s'] * 1000 - (touches[k]['up_ms'] + statistics.median(offs))
        ti, fi, li = s.pop('_touch_i'), s.pop('_first_i'), s.pop('_last_i')
        s.pop('_slots_i')
        path = touches[k].get('path') if scripted else None
        s.update(ribbon_head(fr, ti, fi, li, s['touch_s'], path, fresh_px, g))
    # FRAME GAPS: a preview bubble or the trail in the interval's first frame, or a touch event on the
    # touches' clock (the strokes' preview touches against the script)
    active = ['bubble' if p['keys'] else 'trail' if p['trail_px'] > g['trail_new_px'] else None for p in per]
    events = []
    if offs:
        ev = script_events_ms('rec_glide') if touches_scripted else sorted(a[0] for t in touches for a in t.get('path') or ())
        events = [e + statistics.median(offs) for e in ev]
    return {
        'frames': len(fr),
        'strokes': strokes,
        'emoji_runs': em.result(statistics.median(offs) if offs else None),
        'frame_gaps': frame_gaps(times, active, events, g),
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


def accent_onset(times, bubble_px, blue_px, g=GEOM):
    """ACCENT ONSET from the per-frame counts (acc_* in GEOM): the 'e' bubble's first frame after acc_after_s
    with more than acc_bubble_px changed pixels; the long-press panel's first frame after it with at least
    acc_first_px panel-blue pixels new since frame 0 and its full frame, the first with acc_full_frac of the
    largest count from there on. Dict bubble_s, first_s, full_s, first_ms, full_ms (ms after the bubble), None
    where not found."""
    out = {'bubble_s': None, 'first_s': None, 'full_s': None, 'first_ms': None, 'full_ms': None}
    n = len(times)
    b = next((i for i in range(n) if times[i] > g['acc_after_s'] and bubble_px[i] > g['acc_bubble_px']), None)
    if b is None:
        return out
    out['bubble_s'] = times[b]
    first = next((i for i in range(b + 1, n) if blue_px[i] >= g['acc_first_px']), None)
    if first is None:
        return out
    top = max(blue_px[first:])
    full = next(i for i in range(first, n) if blue_px[i] >= g['acc_full_frac'] * top)
    out.update(first_s=times[first], full_s=times[full], first_ms=(times[first] - times[b]) * 1000,
               full_ms=(times[full] - times[b]) * 1000)
    return out


def analyse_accent(fr, g=GEOM):
    """rec_accent_cursor: the last frame where the long-press panel still shows (its region differs from
    the video's last frame), and whether the strip shows the chip or words in it; the panel's onset after
    the 'e' bubble (accent_onset) and FRAME GAPS on the bubble's clock."""
    np = _np()
    x0, y0, x1, y1 = g['panel_box']
    last = fr.rgb(len(fr) - 1)[y0:y1, x0:x1].copy()
    rgb0, luma0 = fr.rgb(0), fr.luma(0)
    bx0, by0, bx1, by1 = g['acc_bubble_box']
    px0, py0, px1, py1 = g['acc_panel_box']
    ref_b, ref_p = rgb0[by0:by1, bx0:bx1], rgb0[py0:py1, px0:px1]
    panel = None
    bubble_px, blue_px, active = [], [], []
    for i in range(len(fr)):
        rgb = fr.rgb(i)
        if float(np.abs(rgb[y0:y1, x0:x1] - last).mean()) > g['panel_diff']:
            panel = i
        bubble_px.append(int((np.abs(rgb[by0:by1, bx0:bx1] - ref_b).sum(2) > g['acc_bubble_diff']).sum()))
        p = rgb[py0:py1, px0:px1]
        blue_px.append(int(((p[:, :, 2] - p[:, :, 0] > g['acc_blue_br']) & (p[:, :, 2] > g['acc_blue_b'])
                            & (np.abs(p - ref_p).sum(2) > g['acc_blue_diff'])).sum()))
        active.append('bubble' if bubble_keys(fr.luma(i), luma0, g) else None)
    onset = accent_onset(fr.times, bubble_px, blue_px, g)
    events = []
    if onset['bubble_s'] is not None:  # the bubble shows at e's DOWN (plus the preview's latency)
        ev = script_events_ms('rec_accent_cursor')
        events = [e - ev[0] + onset['bubble_s'] * 1000 for e in ev]
    out = {'frames': len(fr), 'onset': onset, 'frame_gaps': frame_gaps(fr.times, active, events, g)}
    if panel is None:
        return dict(out, panel_last_s=None, panel_last_frame=None)
    return dict(out, panel_last_s=fr.times[panel], panel_last_frame='chip' if strip_is_chip(fr.rgb(panel), g) else 'words')


# one-handed key faces ---------------------------------------------------------------------------------

def face_edges(line, bg, g=GEOM, spans=None):
    """Fractional (start, end) of the key faces along a 1-D luma line (start inclusive, end exclusive, in
    px). The faces are `spans` ((first, last) index runs, face_spans' across several lines), each trimmed
    to the line's own pixels with |luma - bg| > oh_diff; without spans, the line's own runs of those at
    least oh_min_w long (gaps up to oh_gap joined). A face's luma is the median of the 5 px just inside
    each end of its run (a glyph never reaches them); each end adds the coverage (luma - bg) / (face - bg),
    clipped to 0..1, of the pixels between the face's fully covered (>= 0.95) part and the background."""
    np = _np()
    line = np.asarray(line, dtype=float)
    n = len(line)
    diff = np.abs(line - bg) > g['oh_diff']
    out = []
    for a0, b0 in runs(diff, g['oh_min_w'], g['oh_gap']) if spans is None else spans:
        own = np.nonzero(diff[a0:b0 + 1])[0]
        if not len(own):
            continue
        a, b = a0 + int(own[0]), a0 + int(own[-1])
        face = float(np.median(np.concatenate([line[a + 2:a + 7], line[b - 6:b - 1]])))  # by its ends: no glyph there
        if abs(face - bg) <= g['oh_diff']:
            continue
        cov = np.clip((line[max(0, a - 1):min(n, b + 2)] - bg) / (face - bg), 0, 1)
        o = max(0, a - 1)  # cov[k] is pixel o + k
        full = np.nonzero(cov >= 0.95)[0]
        if not len(full):
            continue
        f, l = int(full[0]), int(full[-1])
        out.append((o + f - float(cov[:f].sum()), o + l + 1 + float(cov[l + 1:].sum())))
    return out


def face_spans(lines, bg, g=GEOM):
    """The key faces across several parallel luma lines through one row (or one face): runs at least
    oh_min_w long (gaps up to oh_gap joined) of positions where any line has |luma - bg| > oh_diff. A
    glyph or icon drawn in the background's luma (dark '?123' on a bright face) splits a single scanline
    but not all of them, so it cannot split its face; the gaps between keys are background on every line."""
    np = _np()
    mask = (np.abs(np.asarray(lines, dtype=float) - bg) > g['oh_diff']).any(0)
    return runs(mask, g['oh_min_w'], g['oh_gap'])


def onehanded_faces(luma, g=GEOM):
    """The key faces of a keyboard still: the background luma and per key row its coarse rows (y0, y1)
    and its faces, dicts x (left, right) along the row's middle scanline and y (top, bottom) along a
    column through the face's centre (None when that column does not find one face across the row). The
    faces come from face_spans over the scanlines at oh_scan_y of the row's height (the columns at
    oh_scan_x of the face's width for y), so a glyph cannot split a face; the edges are read on the middle
    scanline (the centre column)."""
    np = _np()
    y0 = g['oh_y0']
    reg = luma[y0:].astype(float)
    vals, counts = np.unique(reg[::3, ::3].astype(int), return_counts=True)
    bg = float(vals[counts.argmax()])
    prof = (np.abs(reg - bg) > g['oh_diff']).mean(1) > g['oh_row_frac']
    rows = []
    for a, b in runs(prof, g['oh_row_min'], 1):
        a, b = a + y0, b + y0
        mid = (a + b) // 2
        spans = face_spans([luma[int(a + f * (b - a))] for f in g['oh_scan_y']], bg, g)
        faces = []
        for l, r in face_edges(luma[mid], bg, g, spans):
            x = int((l + r) / 2)
            lo = max(0, a - 10)
            cols = [luma[lo:b + 11, min(luma.shape[1] - 1, int(l + f * (r - l)))] for f in g['oh_scan_x']]
            ys = [(p + lo, q + lo) for p, q in face_edges(luma[lo:b + 11, x], bg, g, face_spans(cols, bg, g))
                  if p + lo < b and q + lo > a]
            faces.append({'x': (round(l, 2), round(r, 2)), 'y': (round(ys[0][0], 2), round(ys[0][1], 2)) if len(ys) == 1 else None})
        rows.append({'rows': (a, b), 'faces': faces})
    return {'bg': bg, 'rows': rows}


def face_deltas(gb, fg, max_px=6):
    """Frog's face edges minus Gboard's (onehanded_faces of each): rows in order; within a row each Gboard
    face paired with Frog's face whose centre is nearest among those with both ends within max_px. Returns
    (dicts row, face (Gboard's x), d (left, right, top, bottom: Frog - Gboard; None where a column found no
    face), the unpaired count: faces of either keyboard without a partner, and every face of a row only
    one keyboard has). An unpaired face is a key that is missing, extra or more than max_px off."""
    out, unpaired = [], 0
    for k, (gr, fr_) in enumerate(zip(gb['rows'], fg['rows'])):
        used = set()
        for a in gr['faces']:
            ca = sum(a['x']) / 2
            cands = [(abs(sum(b['x']) / 2 - ca), j) for j, b in enumerate(fr_['faces']) if j not in used
                     and abs(b['x'][0] - a['x'][0]) <= max_px and abs(b['x'][1] - a['x'][1]) <= max_px]
            dist, j = min(cands, default=(None, None))
            if dist is None:
                unpaired += 1
                continue
            used.add(j)
            b = fr_['faces'][j]
            d = [b['x'][0] - a['x'][0], b['x'][1] - a['x'][1]]
            d += [b['y'][0] - a['y'][0], b['y'][1] - a['y'][1]] if a['y'] and b['y'] else [None, None]
            out.append({'row': k, 'face': a['x'], 'd': d})
        unpaired += len(fr_['faces']) - len(used)
    longer = gb['rows'] if len(gb['rows']) > len(fg['rows']) else fg['rows']
    unpaired += sum(len(r['faces']) for r in longer[min(len(gb['rows']), len(fg['rows'])):])
    return out, unpaired


def floating_faces(luma, g=GEOM):
    """The floating card's key faces (panel_floating): onehanded_faces of the fl_crop crop (no oh_y0 cut),
    every edge moved back to screen px."""
    x0, y0, x1, y1 = g['fl_crop']
    r = onehanded_faces(luma[y0:y1, x0:x1], dict(g, oh_y0=0))

    def mv(v, d):
        return None if v is None else (round(v[0] + d, 2), round(v[1] + d, 2))
    return {'bg': r['bg'], 'rows': [{'rows': (row['rows'][0] + y0, row['rows'][1] + y0),
                                     'faces': [{'x': mv(f['x'], x0), 'y': mv(f['y'], y0)} for f in row['faces']]}
                                    for row in r['rows']]}


def floating_hints(luma, lefts, g=GEOM):
    """The hint digit of each top-row key of the floating card: per face left edge (Gboard's, so both
    keyboards are read in the same boxes), the ink (sum of |luma - the face's luma| / 255) and the box
    (x0, x1, y0, y1 inclusive) of the pixels > fl_hint_ink in x left + fl_hint_dx, y fl_hint_y; the box is
    None without such a pixel. Dicts ink, box, in the faces' order."""
    np = _np()
    if not lefts:
        return []
    bg = float(luma[g['fl_hint_bg_y'], int(lefts[0]) + g['fl_hint_bg_dx']])
    a, b = g['fl_hint_dx']
    y0, y1 = g['fl_hint_y']
    out = []
    for left in lefts:
        x0, x1 = int(left + a), int(left + b)
        d = np.abs(np.asarray(luma[y0:y1, x0:x1], dtype=float) - bg)
        ys, xs = np.nonzero(d > g['fl_hint_ink'])
        box = None if not len(xs) else (int(xs.min()) + x0, int(xs.max()) + x0, int(ys.min()) + y0, int(ys.max()) + y0)
        out.append({'ink': float(d.sum()) / 255, 'box': box})
    return out


def dilate(mask, r):
    """A 2-D bool mask grown by r px in x and in y (a (2r + 1)-px square), from running sums (numpy only)."""
    np = _np()
    m = np.asarray(mask, dtype=bool)
    for ax in (0, 1):
        pad = [(r + 1, r) if a == ax else (0, 0) for a in (0, 1)]
        c = np.cumsum(np.pad(m.astype(np.int32), pad), axis=ax)
        n = m.shape[ax]
        hi = np.take(c, np.arange(2 * r + 1, 2 * r + 1 + n), axis=ax)
        lo = np.take(c, np.arange(0, n), axis=ax)
        m = (hi - lo) > 0
    return m


def _moments(a, box):
    """The weighted radius (second moment about the centroid) and the centroid (x, y) of a glyph in box
    (x0, y0, x1, y1 inclusive) of an RGB array: weights |RGB - the background| (the median of the box's top
    and bottom rows), the largest channel."""
    np = _np()
    x0, y0, x1, y1 = box
    p = a[y0:y1 + 1, x0:x1 + 1]
    bg = np.median(np.concatenate([p[0], p[-1]]), axis=0)
    w = np.abs(p - bg).max(2)
    t = float(w.sum())
    if t <= 0:
        return None
    yy, xx = np.mgrid[y0:y1 + 1, x0:x1 + 1]
    cx, cy = float((w * xx).sum()) / t, float((w * yy).sum()) / t
    return float(np.sqrt((w * ((xx - cx) ** 2 + (yy - cy) ** 2)).sum() / t)), cx, cy


def emoji_raster(gb, fg, band, g=GEOM):
    """Frog's emoji raster against Gboard's in one still (both RGB arrays, the same screen): Gboard's glyph
    blobs in the band (y0, y1) are the 8-connected components (components) of |RGB - the band's most common
    colour| > raster_diff, dilated raster_dilate px, between raster_blob px on each side; each blob's box is
    read on both keyboards (_moments), so a glyph pairs with the one drawn at its place. Returns dict blobs,
    ratio (the median of Frog's radius / Gboard's), dx and dy (the medians of Frog's centroid - Gboard's, px);
    None for each without blobs."""
    np = _np()
    y0, y1 = band
    a = np.asarray(gb, dtype=float)[y0:y1]
    b = np.asarray(fg, dtype=float)[y0:y1]
    q = a[::2, ::2].reshape(-1, 3).astype(int)
    vals, counts = np.unique(q, axis=0, return_counts=True)
    bg = vals[counts.argmax()]
    mask = dilate(np.abs(a - bg).max(2) > g['raster_diff'], g['raster_dilate'])
    lo, hi = g['raster_blob']
    rs, dx, dy = [], [], []
    for c in components(mask):
        x0, by0, x1, by1 = c['bbox']
        if not (lo <= x1 - x0 + 1 <= hi and lo <= by1 - by0 + 1 <= hi):
            continue
        ma, mb = _moments(a, c['bbox']), _moments(b, c['bbox'])
        if not ma or not mb or ma[0] <= 0:
            continue
        rs.append(mb[0] / ma[0])
        dx.append(mb[1] - ma[1])
        dy.append(mb[2] - ma[2])
    med = statistics.median
    return {'blobs': len(rs), 'ratio': med(rs) if rs else None, 'dx': med(dx) if dx else None, 'dy': med(dy) if dy else None}


def host_cursor_rows(luma, g=GEOM):
    """The host field's cursor (emoji_search): the rows of cursor_box holding ink, |luma - the box's
    median| > field_ink."""
    np = _np()
    x0, y0, x1, y1 = g['cursor_box']
    b = np.asarray(luma[y0:y1, x0:x1], dtype=float)
    return int((np.abs(b - float(np.median(b))) > g['field_ink']).any(1).sum())


def autofill_chips(luma, g=GEOM):
    """The strip's chips (extras_autofill), left to right: (left, right) fractional edges (face_edges on
    row af_edge_y) of the runs >= af_min_w px of columns differing from the strip's background (the median
    of af_bg_box) by > oh_diff in any of the rows af_rows (an icon or a label inside a chip cannot split
    it; the gaps between chips are background on every row)."""
    np = _np()
    x0, y0, x1, y1 = g['af_bg_box']
    bg = float(np.median(luma[y0:y1, x0:x1]))
    lines = [np.asarray(luma[y], dtype=float) for y in g['af_rows']]
    spans = [sp for sp in face_spans(lines, bg, g) if sp[1] - sp[0] + 1 >= g['af_min_w']]
    return [(round(l, 2), round(r, 2)) for l, r in face_edges(luma[g['af_edge_y']], bg, g, spans)]


def autofill_text(luma, chip, g=GEOM):
    """The text of one autofill chip ((left, right) edges, autofill_chips'): dict ink_right (the last ink
    column + 1, px), pad (the chip's right edge - ink_right) and ellipsis (the text ends in three baseline
    dots). None without ink."""
    np = _np()
    l, r = chip
    x0, x1 = int(np.ceil(l)) + g['af_inset'], int(np.floor(r)) - g['af_inset']
    iy0, iy1 = g['strip_ink_y']
    box = np.asarray(luma[iy0:iy1, x0:x1], dtype=float)
    if box.size == 0:
        return None
    d = np.abs(box - float(np.median(box)))
    ink = d > max(g['strip_ink'], 0.5 * float(d.max()))  # half the text's contrast, as ink_extent
    cl = runs(ink.any(0), 1, 0)
    if not cl:
        return None
    ink_right = cl[-1][1] + x0 + 1
    shapes = []
    for a, b in cl:
        rows = np.nonzero(ink[:, a:b + 1].any(1))[0]
        shapes.append((b - a + 1, int(rows.max() - rows.min() + 1), int(rows.max())))
    ellipsis = False
    dot = g['af_dot_px']
    letters = [bot for _, h, bot in shapes[:-3] if h > dot]
    if len(shapes) >= 4 and letters:
        base = statistics.median(letters)
        ellipsis = all(w <= dot and h <= dot and abs(bot - base) <= 2 for w, h, bot in shapes[-3:])
    return {'ink_right': int(ink_right), 'pad': round(r - ink_right, 2), 'ellipsis': ellipsis}


def title_centroid(luma, g=GEOM):
    """The theme panel's title: the ink centroid x of title_box, weights |luma - the box's most common
    luma| above title_floor. None without ink."""
    np = _np()
    x0, y0, x1, y1 = g['title_box']
    b = np.asarray(luma[y0:y1, x0:x1], dtype=float)
    vals, counts = np.unique(b.astype(int), return_counts=True)
    w = np.abs(b - float(vals[counts.argmax()]))
    w[w <= g['title_floor']] = 0
    t = float(w.sum())
    return None if t <= 0 else float((w.sum(0) * np.arange(x0, x1)).sum()) / t


def thumb_red(rgb, g=GEOM):
    """The theme panel's scrollbar thumb: the largest red value in thumb_box."""
    x0, y0, x1, y1 = g['thumb_box']
    return int(rgb[y0:y1, x0:x1, 0].max())


def panel_stills(stills, g=GEOM):
    """The round-21 stills: stills {(scene, kb, theme): PIL image} (PANEL_STILLS). Returns {scene: {(kb,
    theme): record}}: panel_floating faces (floating_faces) and hints (floating_hints in Gboard's top-row
    boxes); emoji, emoji_search and skin_tone the blob count on Gboard and Frog's raster against Gboard's
    (emoji_raster, in Frog's record); emoji_search also the host cursor's rows; extras_autofill the chips;
    theme_panel the title's centroid and the thumb's red; from round 24 emoji and theme_panel the scrollbar
    thumb (scroll_thumb)."""
    np = _np()
    out = {}
    images = {k: np.asarray(im.convert('RGB'), dtype=np.int16) for k, im in stills.items()}
    lum = {k: np.asarray(im.convert('L'), dtype=float) for k, im in stills.items()}
    for th in THEMES:
        def has(scene, kb):
            return (scene, kb, th) in images
        if has('panel_floating', 'gboard'):
            faces = {kb: floating_faces(lum[('panel_floating', kb, th)], g) for kb in KBS if has('panel_floating', kb)}
            top = faces['gboard']['rows'][0]['faces'] if faces['gboard']['rows'] else []
            lefts = [f['x'][0] for f in top]
            for kb, fc in faces.items():
                out.setdefault('panel_floating', {})[(kb, th)] = {
                    'faces': fc, 'hints': floating_hints(lum[('panel_floating', kb, th)], lefts, g)}
        for scene in ('emoji', 'emoji_search', 'skin_tone'):
            for kb in KBS:
                if not has(scene, kb):
                    continue
                rec = out.setdefault(scene, {}).setdefault((kb, th), {})
                if kb == 'frog' and has(scene, 'gboard'):
                    rec['raster'] = emoji_raster(images[(scene, 'gboard', th)], images[(scene, 'frog', th)], g['raster_y'][scene], g)
                if scene == 'emoji_search':
                    rec['cursor_rows'] = host_cursor_rows(lum[(scene, kb, th)], g)
                if scene == 'emoji':
                    rec['thumb'] = scroll_thumb(images[(scene, kb, th)], g['emoji_thumb_y'], g)
        for kb in KBS:
            if has('extras_autofill', kb):
                lu = lum[('extras_autofill', kb, th)]
                chips = autofill_chips(lu, g)
                out.setdefault('extras_autofill', {})[(kb, th)] = {
                    'chips': chips, 'texts': [autofill_text(lu, c, g) for c in chips], 'width': int(lu.shape[1])}
            if has('theme_panel', kb):
                out.setdefault('theme_panel', {})[(kb, th)] = {'title_x': title_centroid(lum[('theme_panel', kb, th)], g),
                                                               'thumb_red': thumb_red(images[('theme_panel', kb, th)], g),
                                                               'thumb': scroll_thumb(images[('theme_panel', kb, th)], g['theme_track_y'], g)}
    return out


# rec_delete_hold ------------------------------------------------------------------------------------

def analyse_delete_hold(fr, g=GEOM):
    """rec_delete_hold: Delete held 4 s in a field whose text wraps. The press is the first frame whose
    Delete patch (del_px) differs from frame 0 by more than space_diff; the text's changes (text_changes,
    every line); the characters deleted: the changes plus a space for every change but the last that
    removes a word (field_word_count drops), as deleting the space before it moves no ink; the repeat's
    time per character (delete_rate, rate_ms) and, secondary, the median interval between visible changes
    (cadence_ms); the final text (line, edge)."""
    rgb0 = fr.rgb(0)
    dh = g['del_half']
    dx, dy = g['del_px']
    ref = rgb0[dy - dh:dy + dh + 1, dx - dh:dx + dh + 1].reshape(-1, 3).mean(0)
    press, states, words = None, [], []
    for i in range(len(fr)):  # (FRAME GAPS: no bubble shows here; its key events are Delete's DOWN and UP)
        if press is None and i and patch_diff(fr.rgb(i), ref, g['del_px'], dh)[0] > g['space_diff']:
            press = i
        ink = _field_ink(fr.luma(i), g)
        states.append(_field_state(ink, g))
        words.append(field_word_count(ink, g))
    times = fr.times
    ch = text_changes(times, states, 0.0, g['field_edge_tol'])
    if press is not None:  # the cursor's blink before the press is no change of the text
        ch = [c for c in ch if c['ms'] >= times[press] * 1000]
    gaps = [b['ms'] - a['ms'] for a, b in zip(ch, ch[1:])]
    cadence = statistics.median(gaps) if gaps else None
    # a change that takes a word's last letter leaves the space before it, which the next step deletes
    # without moving the ink (a wrapped line's trailing space too)
    # (the change after it proves that space went; a word taken by the last change may keep its space)
    hidden = sum(1 for c in ch[:-1] if words[c['frame']] < words[c['frame'] - 1])
    chars = len(ch) + hidden
    final = states[-1]
    return {
        'frames': len(fr),
        'press_s': None if press is None else times[press],
        'initial': states[0], 'final': final,
        'changes': len(ch), 'change_ms': [c['ms'] for c in ch],
        'first_change_ms': None if press is None or not ch else ch[0]['ms'] - times[press] * 1000,
        'last_change_s': ch[-1]['ms'] / 1000 if ch else None,
        'cadence_ms': cadence, 'rate_ms': delete_rate(ch[0]['ms'], ch[-1]['ms'], chars) if ch else None,
        'chars': chars, 'words': (words[0], words[-1]),
        # FRAME GAPS on the press's clock: the scripted DOWN at the first pressed frame
        'frame_gaps': frame_gaps(times, [None] * len(times), _delete_events(times[press] * 1000) if press is not None else (), g),
    }


def _delete_events(press_ms):
    """rec_delete_hold's touch events on the recording's clock, its DOWN put at press_ms."""
    ev = script_events_ms('rec_delete_hold')
    return [e - ev[0] + press_ms for e in ev]


def delete_rate(first_ms, last_ms, chars):
    """The repeat's time per character: from the first change to the last over the characters deleted
    between them (chars - 1: the first change deletes one), hidden spaces included. A median of the gaps
    between visible changes mixes one-character gaps with the two-character gaps over a hidden space and
    sits a frame's jitter from the rate; this spans the whole hold. None for fewer than 2 characters."""
    return (last_ms - first_ms) / (chars - 1) if chars >= 2 else None


# rec_undo_chip --------------------------------------------------------------------------------------

def strip_bg(luma, g=GEOM):
    """The strip's background luma: the median of its side regions (left of and right of the chip)."""
    np = _np()
    y0, y1 = g['strip_bg_y']
    return float(np.median(np.concatenate([luma[y0:y1, a:b].ravel() for a, b in g['strip_bg_cols']])))


def ink_extent(luma, bg, x0, y0, x1, y1, frac=0.5, g=GEOM):
    """The ink's extent (x0, y0, x1, y1, inclusive) in a box: pixels whose |luma - bg| exceeds frac of the
    box's largest difference (half the text's contrast, the same rule in light and dark). None when the
    box holds no ink above strip_ink."""
    np = _np()
    d = np.abs(luma[y0:y1, x0:x1] - bg)
    top = float(d.max()) if d.size else 0.0
    if top <= g['strip_ink']:
        return None
    ys, xs = np.nonzero(d > frac * top)
    return (int(xs.min()) + x0, int(ys.min()) + y0, int(xs.max()) + x0, int(ys.max()) + y0)


def strip_state(luma, g=GEOM):
    """What the strip shows between its buttons: dict state and details.
    'chip'     a fill (chip_fill: x0, x1) whose first ink cluster is the clip icon (tall sides)
    'pill'     a fill without the clip icon (Frog's Undo pill: its arrow is short at the left)
    'words'    one or more dividers (three_slots' words between them)
    'toolbar'  toolbar_min_icons or more narrow ink clusters, no dividers
    'text'     ink centred in the strip, no dividers, no fill: extent (x0, y0, x1, y1)
    'other'    ink that is none of these; 'empty' no ink."""
    np = _np()
    x0, x1 = g['strip_x']
    bg = strip_bg(luma, g)
    fa, fb = g['fill_rows']
    d = np.abs(luma[[fa, fb], x0:x1] - bg)
    fill = ((d > g['fill_min']) & (d < g['fill_max'])).all(0)
    fruns = runs(fill, g['fill_min_w'], 4)
    iy0, iy1 = g['strip_ink_y']
    if fruns:
        a, b = max(fruns, key=lambda r: r[1] - r[0])
        fx0, fx1 = a + x0, b + x0
        fill_l = float(np.median(luma[fa, fx0:fx1 + 1]))
        ink = np.abs(luma[iy0:iy1, fx0:fx1 + 1] - fill_l) > g['strip_ink']
        cl = runs(ink.any(0), 1, g['icon_gap'])
        clip = False
        if cl:
            ca, cb = cl[0]
            rows = np.nonzero(ink[:, ca:cb + 1].any(1))[0]
            edge = np.nonzero(ink[:, ca:ca + g['clip_edge_px']].any(1))[0]
            h = rows.max() - rows.min() + 1
            clip = len(edge) > 0 and (edge.max() - edge.min() + 1) >= g['clip_edge_frac'] * h
        return {'state': 'chip' if clip else 'pill', 'fill': (fx0, fx1), 'bg': bg}
    dividers = strip_dividers(luma, bg, g)
    if dividers:
        return {'state': 'words', 'dividers': len(dividers), 'bg': bg}
    ink = np.abs(luma[iy0:iy1, x0:x1] - bg) > g['strip_ink']
    clusters = [(a + x0, b + x0) for a, b in runs(ink.any(0), 1, g['cluster_gap'])]
    if not clusters:
        return {'state': 'empty', 'bg': bg}
    if len(clusters) >= g['toolbar_min_icons'] and all(b - a + 1 <= g['toolbar_icon_max_w'] for a, b in clusters):
        return {'state': 'toolbar', 'icons': len(clusters), 'bg': bg}
    sy0, sy1 = g['strip_bg_y']
    ext = ink_extent(luma, bg, x0, sy0, x1, sy1, g=g)
    if ext and abs((ext[0] + ext[2]) / 2 - (x0 + x1) / 2) <= g['text_centre_tol']:
        return {'state': 'text', 'extent': ext, 'bg': bg}
    return {'state': 'other', 'bg': bg}


def strip_dividers(luma, bg, g=GEOM):
    """The strip's dividers between strip_x: (x0, x1) of each run of at most divider_max_w columns where
    |luma - bg| > divider_diff in at least divider_frac of the rows divider_y."""
    np = _np()
    x0, x1 = g['strip_x']
    dy0, dy1 = g['divider_y']
    col = (np.abs(luma[dy0:dy1, x0:x1] - bg) > g['divider_diff']).mean(0) >= g['divider_frac']
    return [(a + x0, b + x0) for a, b in runs(col, 1, 1) if b - a + 1 <= g['divider_max_w']]


def strip_slots(rgb, luma, g=GEOM):
    """The strip's slots between its dividers (one slot when it has none), left to right: dicts x (the
    slot's x0, x1), box (the ink's x0, y0, x1, y1 inclusive, |luma - bg| > strip_ink in strip_ink_y; None
    for an empty slot), w (the ink's width, 0 when empty) and emoji (emoji_min_px or more pixels with a
    chroma above emoji_chroma). Widths and the slot count, not OCR: the frames are for eyes."""
    np = _np()
    x0, x1 = g['strip_x']
    bg = strip_bg(luma, g)
    iy0, iy1 = g['strip_ink_y']
    edges = [x0]
    for a, b in strip_dividers(luma, bg, g):
        edges += [a, b + 1]
    edges.append(x1)
    out = []
    for a, b in zip(edges[::2], edges[1::2]):
        if b <= a:
            continue
        ink = np.abs(luma[iy0:iy1, a:b] - bg) > g['strip_ink']
        reg = rgb[iy0:iy1, a:b]
        emoji = int(((reg.max(2) - reg.min(2)) > g['emoji_chroma']).sum()) >= g['emoji_min_px']
        ys, xs = np.nonzero(ink)
        box = None if not len(xs) else (int(xs.min()) + a, int(ys.min()) + iy0, int(xs.max()) + a, int(ys.max()) + iy0)
        out.append({'x': (a, b - 1), 'box': box, 'w': 0 if box is None else box[2] - box[0] + 1, 'emoji': emoji})
    return out


def slots_str(slots):
    """'93 | emoji 38 | 97': each slot's ink width, 'emoji' before an emoji's, '-' for an empty slot."""
    if not slots:
        return '-'
    return ' | '.join(('emoji %d' % s['w'] if s['emoji'] else '%d' % s['w']) if s['box'] else '-' for s in slots)


def slot_boxes_str(slots):
    """'200-330/1565-1595 | emoji 480-600/1560-1600 | -': each slot's ink box, x0-x1/y0-y1 inclusive."""
    if not slots:
        return '-'
    return ' | '.join(('emoji ' if s['emoji'] else '') + '%d-%d/%d-%d' % (s['box'][0], s['box'][2], s['box'][1], s['box'][3])
                      if s['box'] else '-' for s in slots)


def field_words(luma, g=GEOM):
    """The text field's text line: the (x0, x1) of each word, words split by at least field_gap empty
    columns, a lone run narrower than field_min_w (the cursor) left out."""
    np = _np()
    x0, y0, x1, y1 = g['field_box']
    band = luma[y0:y1, x0:x1]
    ink = (np.abs(band - float(np.median(band))) > g['field_ink']).any(0)
    words = runs(ink, 1, g['field_gap'])  # split where field_gap or more columns are empty
    return [(a + x0, b + x0) for a, b in words if b - a + 1 >= g['field_min_w']]


def words_deleted(before, after):
    """How many of the before line's words (field_words) the after line no longer reaches: the words
    starting right of the after line's last ink (all of them when the after line is empty)."""
    end = max((b for _, b in after), default=-1)
    return sum(1 for a, _ in before if a > end)


def _runs_of(states, times, t0):
    """Consecutive frames with the same state: dicts state, from_ms (from t0), frames."""
    out = []
    for st, t in zip(states, times):
        if out and out[-1]['state'] == st:
            out[-1]['frames'] += 1
        else:
            out.append({'state': st, 'from_ms': round((t - t0) * 1000), 'frames': 1})
    return out


def swipe_travel(recipe='rec_undo_chip', params=None, ms=0.0):
    """How far (px, along x) the recipe's swipe (its last contact that moves) has gone ms after its DOWN:
    the position of touchscript's last sample at or before then (what the keyboard has been told; a
    sample every ~8 ms)."""
    s = TS.build(recipe, **(params or {}))
    acts = [c for c in s.contacts if len(c.actions) > 2][-1].actions
    t = acts[0][0] + ms
    x = acts[0][2]
    for ta, _, xa, _ in acts:
        if ta > t:
            break
        x = xa
    return float(abs(acts[0][2] - x))


def analyse_undo(fr, g=GEOM, recipe='rec_undo_chip', params=None, taps=None):
    """rec_undo_chip: the strip from the scripted Delete down through the drag to the lift + 2 s, the
    first state after the lift, and the words the swipe deleted from the field. The clock comes from the
    typed words' bubbles (align_bubbles, or the in-order match when the recording is not on the clock)."""
    scripted = taps is None
    taps = scripted_taps(recipe, **(params or {})) if taps is None else taps
    swipe = [t for t in taps if t['key'] == 'del'][-1]
    letters = classify_letters(taps)
    luma0 = fr.luma(0)
    keysets, hidden = [], []
    em = EmojiMoments(luma0, g)
    for i in range(len(fr)):
        keys, occ = bubble_scan(fr.luma(i), luma0, g)
        keysets.append(keys)
        hidden.append(occ)
        em.add(fr.times[i], i, fr.rgb(i), fr.luma(i))
    times = fr.times
    bubbles = bubble_lifetimes(times, keysets, hidden)
    offset, pairs = align_bubbles(bubbles, letters)
    mode = 'time'
    if offset is None or len(pairs) < 0.6 * min(len(bubbles), len(letters)):
        mode, pairs = 'order', align_in_order(bubbles, letters)
        offset = statistics.median(b['start_ms'] - L['down_ms'] for b, L in pairs) if pairs else None
    active = ['bubble' if k else None for k in keysets]
    if offset is None:
        return {'frames': len(fr), 'align': 'none', 'frame_gaps': frame_gaps(times, active, (), g), 'emoji_runs': em.result(None)}
    # the swipe's moves are key events too (script_events_ms); a test's taps have DOWN and UP only
    events = ([e + offset for e in script_events_ms(recipe, **(params or {}))] if scripted
              else _tap_events(taps, offset))
    down, up = swipe['down_ms'] + offset, swipe['up_ms'] + offset
    ms = [t * 1000 for t in times]
    pre = max((i for i in range(len(fr)) if ms[i] < down), default=0)
    span = [i for i in range(len(fr)) if pre <= i and ms[i] <= up + 2000]
    st = {i: strip_state(fr.luma(i), g) for i in span}
    # offset carries the preview's latency; a keyboard may answer the lift a few ms sooner, so the frame
    # within one frame before the lift on that clock counts as after it
    lift = up - FRAME_MS
    drag = [i for i in span if down <= ms[i] < lift]
    after = [i for i in span if ms[i] >= lift]
    last_drag = st[drag[-1]]['state'] if drag else st[pre]['state']
    # the drag's state: from the strip's first change after the touch (the strip as it was before
    # shows until the keyboard reacts), or every drag frame when it never changes
    changed = [i for i in drag if st[i]['state'] != st[pre]['state']]
    react = [i for i in drag if i >= changed[0]] if changed else drag
    # the lift's state: the first frame after it that differs from the drag's last state; after_ms
    # is its delay, gated against Gboard's so a late reaction fails even when the state is right
    first_after = next((i for i in after if st[i]['state'] != last_drag), None)
    one_s = max((i for i in range(len(fr)) if ms[i] <= up + 1000), default=len(fr) - 1)
    before_w, after_w = field_words(fr.luma(pre), g), field_words(fr.luma(one_s), g)
    fa = st[first_after] if first_after is not None else None
    return {
        'frames': len(fr), 'align': mode, 'offset_ms': offset, 'down_s': down / 1000, 'up_s': up / 1000,
        'pre_state': st[pre]['state'],
        'drag_runs': _runs_of([st[i]['state'] for i in drag], [times[i] for i in drag], down / 1000),
        'drag_states': sorted({st[i]['state'] for i in react}),
        'drag_chip': bool(react) and all(st[i]['state'] == 'chip' for i in react),
        'react_ms': ms[changed[0]] - down if changed else None,
        'react_px': swipe_travel(recipe, params, ms[changed[0]] - down) if changed else None,
        'after_runs': _runs_of([st[i]['state'] for i in after], [times[i] for i in after], up / 1000),
        'after_extents': sorted({st[i]['extent'] for i in after if st[i]['state'] == 'text'}),
        'after_state': fa['state'] if fa else None,
        'after_s': times[first_after] if fa else None,
        'after_ms': ms[first_after] - up if fa else None,
        'after_extent': fa.get('extent') if fa else None,
        'field_before': before_w, 'field_after': after_w,
        'words_deleted': words_deleted(before_w, after_w),
        'll_gap': ll_gap(times, keysets, hidden, taps, median_offset(pairs) if mode == 'time' else offset),
        'first_words': first_words_state(fr, keysets, taps, g),
        'frame_gaps': frame_gaps(times, active, events, g),
        'emoji_runs': em.result(offset),
    }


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


def _lingers(cls):
    return lambda r: [b['linger_ms'] for b in r['bubbles'] if b.get('cls') == cls and not b.get('occluded')]


def _linger_verdicts(ty):
    """LINGER per theme (each class within LINGER_TOL_MS of Gboard's) and LINGER CONFIG: Frog's word-final
    linger shows its on-screen linger is about its configured one (its mid-word one also holds the
    overlap with the next bubble), so the value that best fits Gboard's classes is the one with the
    smallest larger class error: the midpoint of Gboard's two class medians (both themes pooled)."""
    lines = []
    for th in THEMES:
        G, F = ty.get(('gboard', th)), ty.get(('frog', th))
        if not G or not F:
            continue
        parts, ok, any_ = [], True, False
        for cls in LINGER_CLASSES:
            xs, ys = _lingers(cls)(G), _lingers(cls)(F)
            X = statistics.median(xs) if xs else None
            Y = statistics.median(ys) if ys else None
            parts.append('%s Gboard %s, Frog %s' % (cls, _f(X), _f(Y)))
            if X is not None and Y is not None:
                any_ = True
                ok &= abs(Y - X) <= LINGER_TOL_MS
        if any_:
            lines.append('LINGER (%s): %s ms (gate: each class within %d ms of Gboard\'s): %s'
                         % (th, '; '.join(parts), LINGER_TOL_MS, 'pass' if ok else 'FAIL'))
    X = {cls: _pooled(ty, 'gboard', _lingers(cls)) for cls in LINGER_CLASSES}
    if all(v is not None for v in X.values()):
        lo, hi = min(X.values()), max(X.values())
        best = (lo + hi) / 2
        err = (hi - lo) / 2
        Y = {cls: _pooled(ty, 'frog', _lingers(cls)) for cls in LINGER_CLASSES}
        lines.append('LINGER CONFIG: Gboard %s ms (both themes), Frog now %s; on-screen linger = PreviewTiming.LINGER_MS, '
                     'so %.0f ms fits best (larger class error %.0f ms%s)'
                     % (', '.join('%s %.0f' % (c, v) for c, v in X.items()),
                        ', '.join('%s %s' % (c, _f(v)) for c, v in Y.items()), best, err,
                        '' if err <= LINGER_TOL_MS else '; no single value passes: lingers differ by key position'))
    return lines


def _press_verdicts(ty):
    lines = []
    for key, label in (('space', 'SPACE PRESS'), ('del', 'DELETE PRESS')):
        tol = PRESS_TOL[key]
        per = {}
        for kb in KBS:
            for th in THEMES:
                r = ty.get((kb, th))
                if r and key in r:
                    per[(kb, th)] = r[key]['per_tap']
        for th in THEMES + ('both',):
            ths = THEMES if th == 'both' else (th,)
            m = {kb: _mean([v for t in ths for v in per.get((kb, t), [])]) for kb in KBS}
            if m['gboard'] is None or m['frog'] is None:
                continue
            stray = {kb: sum(len(ty[(kb, t)][key]['stray']) for t in ths if (kb, t) in ty and key in ty[(kb, t)]) for kb in KBS}
            ok = abs(m['frog'] - m['gboard']) <= tol + 1e-9
            lines.append('%s (%s): Gboard %.1f frames/tap, Frog %.1f (gate: within %.1f): %s; stray pressed frames Gboard %d, Frog %d'
                         % (label, th, m['gboard'], m['frog'], tol, 'pass' if ok else 'FAIL', stray['gboard'], stray['frog']))
    return lines


def _stack_verdicts(results):
    lines = []
    for scene in ('rec_typing', 'rec_rollover'):
        recs = results.get(scene, {})
        for th in THEMES:
            G, F = recs.get(('gboard', th)), recs.get(('frog', th))
            if not G or not F or 'stacking' not in G or 'stacking' not in F:
                continue
            g_, f_ = G['stacking'], F['stacking']
            if scene == 'rec_typing':
                lines.append('STACKING typing (%s): frames with >= 2 bubbles Gboard %d, Frog %d (gate: Frog 0): %s'
                             % (th, g_['ge2'], f_['ge2'], 'pass' if f_['ge2'] == 0 else 'FAIL'))
            else:
                # Gboard shows two bubbles at once in a rollover (an older key's bubble until the newer one's
                # shows): Frog must too, about as often, in runs no longer than Gboard's + 1, never three
                ok = (abs(f_['ge2'] - g_['ge2']) <= STACK_TOL and f_['longest_frames'] <= g_['longest_frames'] + STACK_RUN_TOL
                      and f_['ge3'] == 0)
                lines.append('STACKING rollover (%s): >= 2 bubbles in %d frames (longest run %d) and 3 in %d on Gboard, '
                             '%d (longest %d) and %d on Frog (gate: Frog\'s frames with >= 2 within %d of Gboard\'s, its '
                             'longest run <= Gboard\'s + %d, never 3): %s'
                             % (th, g_['ge2'], g_['longest_frames'], g_['ge3'], f_['ge2'], f_['longest_frames'], f_['ge3'],
                                STACK_TOL, STACK_RUN_TOL, 'pass' if ok else 'FAIL'))
    return lines


def _glide_verdicts(gl):
    lines = []
    for th in THEMES:
        parts = []
        for kb in KBS:
            r = gl.get((kb, th))
            if not r:
                continue
            ds = [s['duration_ms'] for s in r['strokes']]
            touch = ' '.join('%.0f' % s['touch_to_last_ms'] for s in r['strokes'] if 'touch_to_last_ms' in s)
            parts.append('%s %s%s' % (kb.capitalize(), ' '.join('%.0f' % d for d in ds) or 'none',
                                      ' (from the touch %s)' % touch if touch else ''))
        if parts:
            # report only: Gboard itself misses 700 +- 17 (r19c light 709/661, dark 661/722)
            lines.append('STROKE (%s): %s ms first trail -> last growth (script %d ms; report only)'
                         % (th, ', '.join(parts), STROKE_MS))
        G, F = gl.get(('gboard', th)), gl.get(('frog', th))
        if not G or not F or 'live' not in (F['strokes'] or [{}])[0]:
            continue
        gs, fs = G['strokes'], F['strokes']
        ok = len(gs) == len(fs) and bool(fs)
        desc = []
        for k in range(max(len(gs), len(fs))):
            a = gs[k] if k < len(gs) else None
            b = fs[k] if k < len(fs) else None
            if a and b:
                ok &= b['onset_previews'] >= 2 and abs(b['onset_ms'] - a['onset_ms']) <= FRAME_MS
            desc.append('stroke %d Gboard %s, Frog %s' % (k + 1, '-' if not a else '%d previews %.0f ms' % (a['onset_previews'], a['onset_ms']),
                                                      '-' if not b else '%d previews %.0f ms%s' % (b['onset_previews'], b['onset_ms'], '' if b['touch_from'] == 'preview' else ' (touch from the %s)' % b['touch_from'])))
        lines.append('ONSET (%s): %s touch -> trail (gate: Frog >= 2 preview frames, touch -> trail within %d ms of Gboard\'s): %s'
                     % (th, '; '.join(desc), FRAME_MS, 'pass' if ok else 'FAIL'))
        hold = {kb: [s['live']['longest_hold_ms'] for s in r['strokes'] if s['live']['longest_hold_ms'] is not None] for kb, r in (('gboard', G), ('frog', F))}
        gap = {kb: [s['live']['min_gap_ms'] for s in r['strokes'] if s['live']['min_gap_ms'] is not None] for kb, r in (('gboard', G), ('frog', F))}
        # relative to Gboard: Frog's longest hold <= Gboard's longest + a frame, its shortest gap >=
        # min(CHANGE_MIN_MS, Gboard's shortest)
        hold_max = max(hold['gboard']) + FRAME_MS if hold['gboard'] else None
        gap_min = min([CHANGE_MIN_MS] + gap['gboard'])
        ok = (bool(hold['frog']) and hold_max is not None and max(hold['frog']) <= hold_max
              and (not gap['frog'] or min(gap['frog']) >= gap_min))
        lines.append('LIVE HOLD (%s): longest hold Gboard %s, Frog %s ms; shortest gap Gboard %s, Frog %s ms '
                     '(gate: Frog\'s longest <= Gboard\'s longest + %d = %s, shortest gap >= min(%d, Gboard\'s shortest) = %d): %s'
                     % (th, '/'.join('%.0f' % v for v in hold['gboard']) or '-', '/'.join('%.0f' % v for v in hold['frog']) or '-',
                        '/'.join('%.0f' % v for v in gap['gboard']) or '-', '/'.join('%.0f' % v for v in gap['frog']) or '-',
                        FRAME_MS, _f(hold_max), CHANGE_MIN_MS, gap_min, 'pass' if ok else 'FAIL'))
        lines.append(_live_changes_line(th, gs, fs))
        n = {kb: [len(s['dot_frames']) for s in r['strokes']] for kb, r in (('gboard', G), ('frog', F))}
        lines.append('DETACHED DOT (%s): frames per stroke Gboard %s, Frog %s (gate: Frog 0): %s'
                     % (th, '/'.join(map(str, n['gboard'])), '/'.join(map(str, n['frog'])), 'pass' if not sum(n['frog']) else 'FAIL'))
    return lines


def _glide_detail_verdicts(gl):
    """GLIDE ONSET DETAIL (report only) and LONE WORD AFTER LIFT (Frog's median last growth -> three slots
    within LONE_WORD_TOL_MS of Gboard's)."""
    lines = []
    for th in THEMES:
        G, F = gl.get(('gboard', th)), gl.get(('frog', th))
        if not G or not F or 'preview_span_ms' not in ((G['strokes'] or [{}])[0]):
            continue

        def detail(st):
            x = st.get('ribbon_x')
            iqr, rng = st.get('head_lag_iqr_px'), st.get('head_lag_range_px')
            spread = '' if not iqr or not rng else ', IQR %.0f..%.0f, range %.0f..%.0f px, %d frames' % (
                tuple(iqr) + tuple(rng) + (st.get('head_lag_frames', 0),))
            return ('%d previews, span %s / blank %s / touch -> trail %s ms, first ribbon x %s, head %s vs finger %s px, '
                    'head lag %s px (%s ms%s)' % (st['onset_previews'], _f(st['preview_span_ms']), _f(st['blank_ms']),
                                                  _f(st['onset_ms']), '-' if not x else '%d-%d' % tuple(x), _f(st.get('ribbon_head_arc')),
                                                  _f(st.get('finger_arc')), _f(st.get('head_lag_px')), _f(st.get('head_lag_ms')),
                                                  spread))
        parts = []
        for k in range(max(len(G['strokes']), len(F['strokes']))):
            a = G['strokes'][k] if k < len(G['strokes']) else None
            b = F['strokes'][k] if k < len(F['strokes']) else None
            parts.append('stroke %d Gboard %s; Frog %s' % (k + 1, detail(a) if a else '-', detail(b) if b else '-'))
        lines.append('GLIDE ONSET DETAIL (%s): %s (preview span: the touch to the first frame without it; blank: from there '
                     'to the first trail frame; head and finger: px of arc along the scripted path at the first trail '
                     'frame; report only)' % (th, ' | '.join(parts)))

        def ms(r, key):
            return [s_.get(key) for s_ in r['strokes']]
        gm, fm = _median(ms(G, 'last_to_slots_ms')), _median(ms(F, 'last_to_slots_ms'))
        ok = gm is not None and fm is not None and abs(fm - gm) <= LONE_WORD_TOL_MS
        lines.append('LONE WORD AFTER LIFT (%s): last growth -> three slots Gboard %s (median %s), Frog %s (median %s) ms; '
                     'from the scripted UP Gboard %s, Frog %s ms (gate: Frog\'s median within %d ms of Gboard\'s): %s'
                     % (th, '/'.join(_f(v) for v in ms(G, 'last_to_slots_ms')), _f(gm),
                        '/'.join(_f(v) for v in ms(F, 'last_to_slots_ms')), _f(fm),
                        '/'.join(_f(v) for v in ms(G, 'up_to_slots_ms')), '/'.join(_f(v) for v in ms(F, 'up_to_slots_ms')),
                        LONE_WORD_TOL_MS, 'pass' if ok else 'FAIL'))
    return lines


def _live_changes_line(th, gs, fs):
    """LIVE CHANGES: per stroke, Frog's live-word changes before the lift >= Gboard's - LIVE_COUNT_TOL and
    its first change within FRAME_MS of Gboard's (ms from the touch)."""
    ok, desc = len(gs) == len(fs) and bool(fs), []
    for k in range(max(len(gs), len(fs))):
        a = (gs[k] if k < len(gs) else {}).get('live') or {}
        b = (fs[k] if k < len(fs) else {}).get('live') or {}
        ca, cb = a.get('changes_ms') or [], b.get('changes_ms') or []
        ok &= bool(ca) and bool(cb) and len(cb) >= len(ca) - LIVE_COUNT_TOL and abs(cb[0] - ca[0]) <= FRAME_MS
        desc.append('stroke %d Gboard %d (first %s), Frog %d (first %s)'
                    % (k + 1, len(ca), _f(ca[0] if ca else None), len(cb), _f(cb[0] if cb else None)))
    return ('LIVE CHANGES (%s): %s ms from the touch (gate: Frog\'s changes before the lift >= Gboard\'s - %d, its first '
            'within %d ms of Gboard\'s): %s' % (th, '; '.join(desc), LIVE_COUNT_TOL, FRAME_MS, 'pass' if ok else 'FAIL'))


def _undo_verdicts(results):
    lines = []
    for scene in UNDO_SCENES:
        recs = results.get(scene, {})
        for th in THEMES:
            G, F = recs.get(('gboard', th)), recs.get(('frog', th))
            if not G or not F or 'drag_states' not in G or 'drag_states' not in F:
                continue
            tag = '%s %s' % (scene[len('rec_'):], th)

            def drag(r):
                px = r.get('react_px')
                return '%s from %s%s' % ('+'.join(r['drag_states']) or '-',
                                         'never' if r.get('react_ms') is None else '%+.0f ms' % r['react_ms'],
                                         '' if px is None else ' (%.0f px of travel)' % px)
            gr, frr = G.get('react_ms'), F.get('react_ms')
            in_time = (gr is None) == (frr is None) and (gr is None or abs(frr - gr) <= FRAME_MS)
            lines.append('UNDO DRAG (%s): Gboard %s, Frog %s (gate: chip in every drag frame from the strip\'s first change, '
                         'that change within %d ms of Gboard\'s): %s'
                         % (tag, drag(G), drag(F), FRAME_MS, 'pass' if F['drag_chip'] and in_time else 'FAIL'))

            def after(r):
                if not r['after_state']:
                    return 'no change'
                e = r['after_extent']
                return '%s%s at %+.0f ms' % (r['after_state'], '' if not e else ' x%d-%d y%d-%d' % (e[0], e[2], e[1], e[3]), r['after_ms'])
            ge, fe = G['after_extent'], F['after_extent']
            ok = (F['after_state'] == 'text' and ge is not None and fe is not None
                  and all(abs(a - b) <= TEXT_TOL_PX for a, b in zip(ge, fe))
                  and G['after_ms'] is not None and abs(F['after_ms'] - G['after_ms']) <= FRAME_MS)
            lines.append('UNDO AFTER LIFT (%s): Gboard %s, Frog %s (gate: text, extents within %d px and delay within %d ms of Gboard\'s): %s'
                         % (tag, after(G), after(F), TEXT_TOL_PX, FRAME_MS, 'pass' if ok else 'FAIL'))
            lines.append('UNDO WORDS (%s): deleted Gboard %d, Frog %d (gate: the same): %s'
                         % (tag, G['words_deleted'], F['words_deleted'], 'pass' if G['words_deleted'] == F['words_deleted'] else 'FAIL'))
    return lines


def _sgn(v):
    return '-' if v is None else '%+.0f' % v


def commit_lag_summary(results):
    """COMMIT LAG per scene and theme: commit_lags of Gboard's and Frog's field changes, each on its
    bubbles' median clock: {scene: {theme: dict(stats of lag_ms, pairs, gboard, frog, drift, after_bubble)}}."""
    out = {}
    for scene in ('rec_rollover', 'rec_typing'):
        recs = results.get(scene, {})
        for th in THEMES:
            G, F = recs.get(('gboard', th)), recs.get(('frog', th))
            if (not G or not F or G.get('clock_ms') is None or F.get('clock_ms') is None
                    or 'field_changes' not in G or 'field_changes' not in F):
                continue
            pairs = commit_lags(G['field_changes'], F['field_changes'])
            out.setdefault(scene, {})[th] = dict(
                stats([p['lag_ms'] for p in pairs]) or {}, pairs=pairs,
                gboard=len(G['field_changes']), frog=len(F['field_changes']),
                drift={kb: (r.get('bubble_drift') or {}).get('median') for kb, r in (('gboard', G), ('frog', F))},
                after_bubble={kb: (stats(r.get('commit_after_bubble') or ()) or {}).get('median') for kb, r in (('gboard', G), ('frog', F))})
    return out


def _lag_verdicts(results):
    """COMMIT LAG gates a letter's commit after its own bubble (both in one recording, so no clock between
    keyboards): Frog's median within AFTER_BUBBLE_TOL_MS of Gboard's; n/a when Gboard's own changes do not
    map to its taps (commit_after_bubble None: two letters in one frame), FAIL when only Frog's do not. The paired Frog - Gboard lag on the
    bubbles' median clocks and the later bubbles' drift from the first bubble's clock are reported."""
    lines = []
    for scene, recs in commit_lag_summary(results).items():
        for th, c in recs.items():
            ab, dr = c.get('after_bubble', {}), c.get('drift', {})
            ga, fa = ab.get('gboard'), ab.get('frog')
            if ga is None:  # Gboard's own changes do not map to its taps: nothing to hold Frog to
                verdict = 'n/a (Gboard\'s changes do not map to its taps)'
            else:
                verdict = 'pass' if fa is not None and abs(fa - ga) <= AFTER_BUBBLE_TOL_MS else 'FAIL'
            lag = ('Frog - Gboard median %+.0f ms [%+.0f..%+.0f], %d of %d Frog changes paired'
                   % (c['median'], c['min'], c['max'], c['n'], c['frog'])) if 'median' in c else \
                'no Frog change paired with Gboard\'s (%d and %d changes)' % (c['gboard'], c['frog'])
            lines.append('COMMIT LAG (%s %s): a letter\'s commit after its own bubble Gboard %s, Frog %s ms (medians; gate: '
                         'within %d ms of Gboard\'s): %s; on the bubbles\' median clocks %s (report only); from the first '
                         'bubble\'s clock the later bubbles drift Gboard %s, Frog %s ms'
                         % (scene[len('rec_'):], th, _sgn(ga), _sgn(fa), AFTER_BUBBLE_TOL_MS, verdict, lag,
                            _sgn(dr.get('gboard')), _sgn(dr.get('frog'))))
    return lines


def _rollover_space_verdicts(ro):
    lines = []
    for th in THEMES:
        G, F = ro.get(('gboard', th)), ro.get(('frog', th))
        if not G or not F or 'per_tap' not in G.get('space', {}) or 'per_tap' not in F.get('space', {}):
            continue
        g_, f_ = G['space'], F['space']
        gm, fm = _mean(g_['per_tap']), _mean(f_['per_tap'])
        ok = gm is not None and fm is not None and abs(fm - gm) <= ROLLOVER_SPACE_TOL + 1e-9

        def desc(sp):
            return '%s (mean %s; %s ms)' % (' '.join(map(str, sp['per_tap'])) or '-', _f(_mean(sp['per_tap']), '%.1f'),
                                            ' '.join('%.0f' % v for v in sp.get('span_ms', ())) or '-')

        def wf(r):
            return ' '.join('%s %+.0f' % (a['key'], a['ms']) for a in r.get('word_final_after_space', ())) or '-'
        lines.append('ROLLOVER SPACE (%s): pressed frames per space tap Gboard %s, Frog %s (gate: Frog\'s mean within %.0f '
                     'frame of Gboard\'s): %s; word-final bubble after the space\'s DOWN Gboard %s, Frog %s ms'
                     % (th, desc(g_), desc(f_), ROLLOVER_SPACE_TOL, 'pass' if ok else 'FAIL', wf(G), wf(F)))
        if 'word_final_after_space' not in G or 'word_final_after_space' not in F:
            continue
        gm = _median([a['ms'] for a in G['word_final_after_space']])
        fm = _median([a['ms'] for a in F['word_final_after_space']])
        ok = gm is not None and fm is not None and fm > 0 and abs(fm - gm) <= WORD_FINAL_TOL_MS
        lines.append('ROLLOVER SPACE BUBBLE (%s): word-final bubble after the space\'s DOWN (bubbles\' median clock) '
                     'Gboard %s (median %s), Frog %s (median %s) ms (gate: Frog\'s median > 0 and within %d ms of Gboard\'s): %s'
                     % (th, wf(G), _sgn(gm), wf(F), _sgn(fm), WORD_FINAL_TOL_MS, 'pass' if ok else 'FAIL'))
    return lines


def _median(vs):
    vs = [v for v in vs if v is not None]
    return statistics.median(vs) if vs else None


def _rollover_older_verdicts(ro):
    lines = []
    for th in THEMES:
        G, F = ro.get(('gboard', th)), ro.get(('frog', th))
        if not G or not F or 'older_faces' not in G or 'older_faces' not in F:
            continue
        g_, f_ = G['older_faces'], F['older_faces']

        def faded(o):
            return ' '.join('%s@%.0f' % (a['keys'], a['ms']) for a in o['faded']) or '-'
        lines.append('ROLLOVER OLDER FACE (%s): frames with an older held key\'s label faded (contrast < %.1f of rest) '
                     'Gboard %d of %d (%s), Frog %d of %d (%s) (gate: Frog 0): %s'
                     % (th, GEOM['old_face_frac'], len(g_['faded']), g_['frames'], faded(g_), len(f_['faded']),
                        f_['frames'], faded(f_), 'pass' if not f_['faded'] else 'FAIL'))

        def ends(r):
            return ' '.join('%s%+.0f' % (a['key'], a['ms']) for a in r['older_bubble_ends']) or '-'
        gm = _median([a['ms'] for a in G['older_bubble_ends']])
        fm = _median([a['ms'] for a in F['older_bubble_ends']])
        ok = gm is not None and fm is not None and abs(fm - gm) <= OLDER_END_TOL_MS
        lines.append('ROLLOVER OLDER BUBBLE END (%s): an older key\'s bubble gone after its scripted UP Gboard %s (median %s), '
                     'Frog %s (median %s) ms (rows 1-2: row-3 bubbles are not seen) (gate: Frog\'s median within %d ms of '
                     'Gboard\'s): %s' % (th, ends(G), _sgn(gm), ends(F), _sgn(fm), OLDER_END_TOL_MS, 'pass' if ok else 'FAIL'))
    return lines


def _first_words_verdicts(results):
    """FIRST WORDS in the recordings other than rec_typing (first_words_state): within FRAME_MS of Gboard's.
    Only when both strips start as the clip chip or empty: one that starts on the toolbar or with words is no
    reference (and no gap) for the other."""
    lines = []
    for scene in FIRST_WORDS_SCENES:
        recs = results.get(scene, {})
        for th in THEMES:
            G, F = (recs.get(('gboard', th)) or {}).get('first_words'), (recs.get(('frog', th)) or {}).get('first_words')
            if not G or not F or G['from'] not in FIRST_WORDS_FROM or F['from'] not in FIRST_WORDS_FROM:
                continue
            X, Y = G['first_words_ms'], F['first_words_ms']
            if X is None and Y is None:
                continue
            ok = X is not None and Y is not None and abs(Y - X) <= FRAME_MS
            lines.append('FIRST WORDS (%s %s): Gboard %s, Frog %s ms from the first bubble to the strip\'s first frame with '
                         'words (strip before: Gboard %s, Frog %s; gate: within %d ms of Gboard\'s): %s'
                         % (scene[len('rec_'):], th, _f(X), _f(Y), G['from'], F['from'], FRAME_MS, 'pass' if ok else 'FAIL'))
    return lines


def _newer_lag_verdicts(ro):
    """NEWER BUBBLE LAG: Frog's frames with a newer key pressed but no bubble <= Gboard's + NEWER_LAG_TOL."""
    lines = []
    for th in THEMES:
        G, F = ro.get(('gboard', th)), ro.get(('frog', th))
        if not G or not F or 'newer_bubble_lag' not in G or 'newer_bubble_lag' not in F:
            continue
        n = {kb: sum(len(l['frames']) for l in r['newer_bubble_lag']['lags']) for kb, r in (('gboard', G), ('frog', F))}

        def desc(r):
            lags = r['newer_bubble_lag']['lags']
            return '%d frames (%d of %d pairs, max %s ms)%s' % (
                sum(len(l['frames']) for l in lags), len(lags), r['newer_bubble_lag']['pairs'],
                _f(max((l['ms'] for l in lags), default=None)),
                '' if not lags else ' at ' + ' '.join('%s@%s' % (a['key'], ','.join('%.3f' % t for t in a['frames']))
                                                      for a in lags))
        lines.append('NEWER BUBBLE LAG (%s): frames where the newer key of a rollover pair shows its pressed face but no bubble '
                     'Gboard %s, Frog %s (key@recording s; gate: Frog\'s frames <= Gboard\'s + %d): %s'
                     % (th, desc(G), desc(F), NEWER_LAG_TOL, 'pass' if n['frog'] <= n['gboard'] + NEWER_LAG_TOL else 'FAIL'))
    return lines


def _ll_gap_verdicts(results):
    lines = []
    for scene in ('rec_typing',) + tuple(UNDO_SCENES):
        recs = results.get(scene, {})
        for th in THEMES:
            G, F = recs.get(('gboard', th)), recs.get(('frog', th))
            if not G or not F or not G.get('ll_gap') or not F.get('ll_gap'):
                continue
            lo, hi = G['ll_gap']['window_ms']

            def desc(r):
                gp = r['ll_gap']['gaps']
                return '%d of %d%s' % (len(gp), r['ll_gap']['frames'], '' if not gp else ' (at %s ms)' % ' '.join('%.0f' % v for v in gp))
            lines.append('LL GAP (%s %s): frames without an l bubble between the two l taps (%d-%d ms) Gboard %s, Frog %s '
                         '(report only)' % (scene[len('rec_'):], th, lo, hi, desc(G), desc(F)))
    return lines


def _space_ms_verdicts(ty):
    lines = []
    for th in THEMES:
        G, F = ty.get(('gboard', th)), ty.get(('frog', th))
        if not G or not F or 'span_ms' not in G.get('space', {}) or 'span_ms' not in F.get('space', {}):
            continue
        lines.append('SPACE PRESS MS (%s): pressed span per space tap Gboard %s (mean %s), Frog %s (mean %s) ms '
                     '(report only; SPACE PRESS gates the frames)'
                     % (th, ' '.join('%.0f' % v for v in G['space']['span_ms']) or '-', _f(G['space']['mean_span_ms']),
                        ' '.join('%.0f' % v for v in F['space']['span_ms']) or '-', _f(F['space']['mean_span_ms'])))
    return lines


def _press_end_verdicts(ty):
    """DELETE PRESS END and SPACE PRESS END (report only): per tap, the last pressed frame after the scripted UP
    and the visible span, both in ms (press_ends)."""
    lines = []
    for key, label in (('del', 'DELETE PRESS END'), ('space', 'SPACE PRESS END')):
        for th in THEMES:
            G, F = ty.get(('gboard', th)), ty.get(('frog', th))
            if not G or not F or 'end_ms' not in G.get(key, {}) or 'end_ms' not in F.get(key, {}):
                continue
            if not G[key]['end_ms'] and not F[key]['end_ms']:
                continue

            def desc(r):
                return '%s (span %s)' % (' '.join(_sgn(v) for v in r[key]['end_ms']) or '-',
                                         ' '.join('%.0f' % v for v in r[key]['tap_span_ms']) or '-')
            lines.append('%s (%s): last pressed frame after the scripted UP per tap Gboard %s, Frog %s ms (taps own the '
                         'frames from DOWN - %d to UP + %d ms; report only)'
                         % (label, th, desc(G), desc(F), GEOM['press_end_window_ms'][0], GEOM['press_end_window_ms'][1]))
    return lines


def _text_str(t, short=False):
    """A field_text state for people: its line counted from 1 and its right edge."""
    return 'empty' if t is None else ('L%d x%d' if short else 'line %d x%d') % (t[0] + 1, t[1])


def _delete_hold_verdicts(dh):
    lines = []
    for th in THEMES:
        G, F = dh.get(('gboard', th)), dh.get(('frog', th))
        if not G or not F:
            continue
        gf, ff = G['final'], F['final']
        same = (gf is None and ff is None) or (gf is not None and ff is not None and gf[0] == ff[0]
                                               and abs(gf[1] - ff[1]) <= TEXT_TOL_PX)
        gr, fr_ = G.get('rate_ms'), F.get('rate_ms')
        near = abs(F['chars'] - G['chars']) <= CHARS_TOL and gr is not None and fr_ is not None and \
            abs(fr_ - gr) <= CADENCE_TOL_MS + 1e-9
        lines.append('DELETE HOLD (%s): characters deleted Gboard %d, Frog %d; time per character Gboard %s, Frog %s ms '
                     '(median gap between changes %s / %s); final text Gboard %s, Frog %s (%s); changes %d / %d; first '
                     'change %s / %s ms after the press (report only; characters deleted within %d of Gboard\'s and time '
                     'per character within %.0f ms: %s; DELETE HOLD EXACT gates)'
                     % (th, G['chars'], F['chars'], _f(gr, '%.2f'), _f(fr_, '%.2f'), _f(G['cadence_ms'], '%.1f'),
                        _f(F['cadence_ms'], '%.1f'), _text_str(gf), _text_str(ff), 'the same' if same else 'not the same',
                        G['changes'], F['changes'], _sgn(G['first_change_ms']), _sgn(F['first_change_ms']), CHARS_TOL,
                        CADENCE_TOL_MS, 'yes' if near else 'no'))
        count_ok = F['chars'] == G['chars']
        rate_ok = gr is not None and fr_ is not None and abs(fr_ - gr) <= RATE_EXACT_MS + 1e-9
        if count_ok and rate_ok:
            verdict = 'pass'
        elif rate_ok:  # the period matches: a one-character difference may be Gboard varying (NOT_GAPS)
            verdict = 'FAIL (count only; time per character within %.1f ms: see the Gboard-variable checks)' % RATE_EXACT_MS
        else:
            verdict = 'FAIL (time per character%s)' % ('' if count_ok else ' and count')
        lines.append('DELETE HOLD EXACT (%s): characters deleted Gboard %d, Frog %d; time per character Gboard %s, Frog %s ms '
                     '(gate: the same count, time per character within %.1f ms): %s'
                     % (th, G['chars'], F['chars'], _f(gr, '%.2f'), _f(fr_, '%.2f'), RATE_EXACT_MS, verdict))
    return lines


def _post_lift_verdicts(gl, still):
    lines = []
    for th in THEMES:
        G, F = gl.get(('gboard', th)), gl.get(('frog', th))
        parts = []
        if G and F:
            for k in range(max(len(G['strokes']), len(F['strokes']))):
                a = G['strokes'][k] if k < len(G['strokes']) else {}
                b = F['strokes'][k] if k < len(F['strokes']) else {}
                if 'post_lift' not in a and 'post_lift' not in b:
                    continue
                parts.append('stroke %d Gboard %s, Frog %s' % (k + 1, slots_str((a.get('post_lift') or {}).get('slots')),
                                                               slots_str((b.get('post_lift') or {}).get('slots'))))
        sg, sf = still.get(('gboard', th)), still.get(('frog', th))
        if sg or sf:
            parts.append('still Gboard %s, Frog %s' % (slots_str((sg or {}).get('slots')), slots_str((sf or {}).get('slots'))))
        if parts:
            lines.append('POST-LIFT STRIP (%s): %s (ink width px per slot, left to right; the boxes are listed above the '
                         'verdicts; report only)' % (th, '; '.join(parts)))
    return lines


def _accent_onset_verdicts(ac):
    """ACCENT ONSET: the long-press panel's first frame (and full frame) after the 'e' bubble; Frog's first within
    ACCENT_ONSET_TOL_MS of Gboard's. The pooled medians over rounds decide (POOLED ACCENT ONSET)."""
    lines = []
    for th in THEMES:
        G, F = (ac.get((kb, th)) or {} for kb in KBS)
        if 'onset' not in G or 'onset' not in F:
            continue
        a, b = G['onset'], F['onset']
        ok = a['first_ms'] is not None and b['first_ms'] is not None and abs(b['first_ms'] - a['first_ms']) <= ACCENT_ONSET_TOL_MS
        lines.append('ACCENT ONSET (%s): the panel after the \'e\' bubble (bubble Gboard %s, Frog %s s) Gboard first %s full %s, '
                     'Frog first %s full %s ms (gate: Frog\'s first within %d ms of Gboard\'s; the pooled medians decide): %s'
                     % (th, _f(a['bubble_s'], '%.3f'), _f(b['bubble_s'], '%.3f'), _f(a['first_ms'], '%+.0f'), _f(a['full_ms'], '%+.0f'),
                        _f(b['first_ms'], '%+.0f'), _f(b['full_ms'], '%+.0f'), ACCENT_ONSET_TOL_MS, 'pass' if ok else 'FAIL'))
    return lines


def strip_timeline_pairs(G, F, g=GEOM):
    """STRIP TIMELINE's pairs of two recordings' results (their strip_timeline): dicts gboard_s, frog_s (script
    clock, s), ms (Frog - Gboard), gboard_group and frog_group (slot_groups'), in the scripted keys' order; None when
    either has no clock."""
    tg, tf = (r.get('strip_timeline') or {} for r in (G, F))
    ga, gb = tg.get('groups') or [], tf.get('groups') or []
    if not ga or not gb or ga[0].get('script_s') is None or gb[0].get('script_s') is None:
        return None
    if not all('_slot' in x for x in ga + gb):
        return None  # read back from metrics.json: the slot images are not kept there
    return [{'gboard_s': ga[i]['script_s'], 'frog_s': gb[j]['script_s'], 'ms': (gb[j]['script_s'] - ga[i]['script_s']) * 1000,
             'gboard_group': ga[i], 'frog_group': gb[j]}
            for i, j in pair_slot_groups(ga, gb, g)]


def _strip_timeline_verdicts(results):
    """STRIP TIMELINE (rec_rollover, rec_typing): the strip's states paired by the typed word in the left slot, on
    the bubbles' median clock: Frog - Gboard per pair, the median and the worst; gate: no pair more than
    TIMELINE_LATE_MS late."""
    lines = []
    for scene in ('rec_rollover', 'rec_typing'):
        recs = results.get(scene, {})
        for th in THEMES:
            G, F = recs.get(('gboard', th)), recs.get(('frog', th))
            if not G or not F:
                continue
            pairs = strip_timeline_pairs(G, F)
            if pairs is None:
                continue
            ng, nf = (len([x for x in (r.get('strip_timeline') or {}).get('groups', ()) if x['frame']]) for r in (G, F))
            ms = [p['ms'] for p in pairs]
            worst = max(pairs, key=lambda p: p['ms'], default=None)
            late = [p for p in pairs if p['ms'] > TIMELINE_LATE_MS]
            lines.append('STRIP TIMELINE (%s %s): %d word states paired of Gboard %d, Frog %d; Frog - Gboard median %s, worst %s ms%s; '
                         'late > %d ms: %s (pairs Gboard/Frog script s and ms: %s; gate: none late): %s'
                         % (scene[len('rec_'):], th, len(pairs), ng, nf, _f(_median(ms), '%+.0f'),
                            '-' if worst is None else '%+.0f' % worst['ms'],
                            '' if worst is None else ' (Gboard %.3f s)' % worst['gboard_s'], TIMELINE_LATE_MS,
                            ' '.join('%.3f %+.0f' % (p['gboard_s'], p['ms']) for p in late) or 'none',
                            ' '.join('%.3f/%.3f %+.0f' % (p['gboard_s'], p['frog_s'], p['ms']) for p in pairs) or '-',
                            'pass' if pairs and not late else 'FAIL'))
    return lines


def _frame_gap_verdicts(results):
    """FRAME GAPS (report only): per rec_* recording, the frame intervals longer than gap_ms while something
    animates, with their times (recording s) and why."""
    lines = []
    for scene in SCENES:
        recs = results.get(scene, {})
        for th in THEMES:
            parts = []
            for kb in KBS:
                r = recs.get((kb, th))
                if r is None or 'frame_gaps' not in r:
                    continue
                gs = r['frame_gaps']
                parts.append('%s %d%s' % (kb.capitalize(), len(gs), '' if not gs else ' (%s)' % ', '.join(
                    '%.3f->%.3f %.0f %s' % (x['from_s'], x['to_s'], x['ms'], x['why']) for x in gs)))
            if parts:
                lines.append('FRAME GAPS (%s %s): %s (frame intervals > %d ms while a bubble or a trail shows or within %d ms '
                             'after a touch event; recording s; report only)'
                             % (scene[len('rec_'):], th, '; '.join(parts), GEOM['gap_ms'], GEOM['gap_after_key_ms']))
    return lines


def _edge_verdicts(st):
    lines = []
    for th in THEMES:
        G, F = st.get(('gboard', th)), st.get(('frog', th))
        if not G or not F:
            continue
        ds, unpaired = face_deltas(G, F)
        vals = [(abs(v), r) for r in ds for v in r['d'] if v is not None]
        unread = sum(1 for r in ds if r['d'][2] is None)
        top = max(vals, key=lambda v: v[0], default=None)
        over = sum(1 for v, _ in vals if v > EDGE_TOL_PX + 1e-9)
        rows = ', '.join('%.2f-%.2f' % r['faces'][len(r['faces']) // 2]['y'] for r in G['rows']
                         if r['faces'] and r['faces'][len(r['faces']) // 2]['y'])
        ok = vals and not over and not unpaired and not unread
        lines.append('ONE-HANDED EDGES (%s): %d edges of %d faces compared, %d over %.2f px, largest |Frog - Gboard| %s%s; '
                     '%d faces unpaired, %d without a top and bottom; Gboard rows y %s (gate: every face paired, within '
                     '%.2f px of Gboard\'s at all four edges): %s'
                     % (th, len(vals), len(ds), over, EDGE_TOL_PX, '-' if not top else '%.2f px' % top[0],
                        '' if not top else ' (row %d, Gboard face x %.2f-%.2f)' % (top[1]['row'] + 1, top[1]['face'][0], top[1]['face'][1]),
                        unpaired, unread, rows or '-', EDGE_TOL_PX, 'pass' if ok else 'FAIL'))
        gt, ft = _row1_top(G), _row1_top(F)
        ok = gt is not None and ft is not None and abs(ft - gt) <= TOP_TOL_PX + 1e-9
        lines.append('ONE-HANDED TOP (%s): row 1 top edge Gboard %s, Frog %s (median over its faces; gate: within %.1f px): %s'
                     % (th, _f(gt, '%.2f'), _f(ft, '%.2f'), TOP_TOL_PX, 'pass' if ok else 'FAIL'))
    return lines


def _row1_top(r):
    return _median([f['y'][0] for f in r['rows'][0]['faces'] if f['y']]) if r.get('rows') else None


EDGES = ('left', 'right', 'top', 'bottom')


def _floating_verdicts(fl):
    lines = []
    for th in THEMES:
        G, F = fl.get(('gboard', th)), fl.get(('frog', th))
        if not G or not F:
            continue
        ds, unpaired = face_deltas(G['faces'], F['faces'])
        vals = [abs(v) for r in ds for v in r['d'] if v is not None]
        unread = sum(1 for r in ds if r['d'][2] is None)
        over = sum(1 for v in vals if v > EDGE_TOL_PX + 1e-9)
        med = ', '.join('%s %s' % (e, _f(_median([r['d'][k] for r in ds]), '%+.2f')) for k, e in enumerate(EDGES))
        ok = bool(vals) and not over and not unpaired and not unread
        lines.append('FLOATING EDGES (%s): %d edges of %d faces compared, %d over %.2f px, largest |Frog - Gboard| %s; median '
                     'Frog - Gboard %s px; %d faces unpaired, %d without a top and bottom (gate: every face paired, every '
                     'edge within %.2f px of Gboard\'s): %s'
                     % (th, len(vals), len(ds), over, EDGE_TOL_PX, _f(max(vals, default=None), '%.2f px'), med, unpaired,
                        unread, EDGE_TOL_PX, 'pass' if ok else 'FAIL'))
        gh, fh = G['hints'], F['hints']
        ok = bool(gh) and len(gh) == len(fh)
        for a, b in zip(gh, fh):
            ok &= (a['box'] is not None and b['box'] is not None and a['ink'] > 0
                   and abs(b['ink'] / a['ink'] - 1) <= HINT_INK_TOL + 1e-9
                   and all(abs(p - q) <= HINT_BOX_TOL_PX for p, q in zip(a['box'], b['box'])))
        lines.append('FLOATING HINTS (%s): top-row hint ink Gboard %s, Frog %s; boxes (x0-x1/y0-y1) Gboard %s, Frog %s '
                     '(gate: every digit\'s ink within %.0f%% and its box within %d px of Gboard\'s): %s'
                     % (th, _hint_inks(gh), _hint_inks(fh), _hint_boxes(gh), _hint_boxes(fh), HINT_INK_TOL * 100,
                        HINT_BOX_TOL_PX, 'pass' if ok else 'FAIL'))
    return lines


def _hint_inks(hs):
    return ' '.join('%.0f' % h['ink'] for h in hs) or '-'


def _hint_boxes(hs):
    return ' '.join('-' if not h['box'] else '%d-%d/%d-%d' % h['box'] for h in hs) or '-'


def _autofill_line(th, F, G):
    """AUTOFILL CHIP: Frog's login chip (the chip after the masked lead chip) passes when its text is whole (no
    ellipsis, its ink ending at least the masked chip's right padding - AF_TOL_PX before the pill's end), its
    right padding is the masked chip's within AF_TOL_PX and the row is centred (left and right margins within
    AF_TOL_PX). Gboard shows no login chip: no reference."""
    def cs(r):
        return ' '.join('%.2f-%.2f' % tuple(c) for c in r['chips']) or '-'
    chips, texts = F['chips'], F.get('texts') or [None] * len(F['chips'])
    gb = 'Gboard: no reference%s' % ('' if not G else ', chips x %s' % cs(G))
    if len(chips) < 2 or texts[0] is None or texts[1] is None:
        return ('AUTOFILL CHIP (%s): Frog\'s login chip after the masked lead chip none (chips x %s; %s) (gate: the login '
                'chip\'s text whole, its right padding the masked chip\'s within %d px, the row centred within %d px): FAIL'
                % (th, cs(F), gb, AF_TOL_PX, AF_TOL_PX))
    (ml, mr), (ll, lr) = chips[0], chips[1]
    m, t = texts[0], texts[1]
    left, right = chips[0][0], F.get('width', GEOM['size'][0]) - chips[-1][1]
    whole = not t['ellipsis'] and t['pad'] >= m['pad'] - AF_TOL_PX - 1e-9
    same_pad = abs(t['pad'] - m['pad']) <= AF_TOL_PX + 1e-9
    centred = abs(left - right) <= AF_TOL_PX + 1e-9
    return ('AUTOFILL CHIP (%s): Frog\'s login chip x %.2f-%.2f (%.1f px), text %s, right padding %.0f px; masked lead chip x '
            '%.2f-%.2f, right padding %.0f px; row margins %.0f / %.0f px (%s) (gate: the login chip\'s text whole: no '
            'ellipsis and its ink ending >= the masked chip\'s padding - %d px before the pill\'s end; its right padding the '
            'masked chip\'s within %d px; left and right margins within %d px): %s'
            % (th, ll, lr, lr - ll, 'truncated (ellipsis)' if t['ellipsis'] else 'whole', t['pad'], ml, mr, m['pad'], left, right,
               gb, AF_TOL_PX, AF_TOL_PX, AF_TOL_PX, 'pass' if whole and same_pad and centred else 'FAIL'))


def _still_verdicts(results):
    """EMOJI RASTER, HOST CURSOR, AUTOFILL CHIP, THEME TITLE, THEME THUMB."""
    lines = []
    for scene in ('emoji', 'emoji_search', 'skin_tone'):
        for th in THEMES:
            F = results.get(scene, {}).get(('frog', th)) or {}
            r = F.get('raster')
            if not r:
                continue
            ok = (r['ratio'] is not None and abs(r['ratio'] - 1) <= RASTER_RATIO_TOL + 1e-12
                  and abs(r['dx']) <= RASTER_SHIFT_TOL_PX + 1e-12 and abs(r['dy']) <= RASTER_SHIFT_TOL_PX + 1e-12)
            lines.append('EMOJI RASTER (%s %s): %d glyphs, Frog / Gboard radius %s, shift dx %s dy %s px (medians; gate: '
                         'ratio within 1 +- %.3f, |dx| and |dy| <= %.2f px): %s'
                         % (scene, th, r['blobs'], _f(r['ratio'], '%.4f'), _f(r['dx'], '%+.2f'), _f(r['dy'], '%+.2f'),
                            RASTER_RATIO_TOL, RASTER_SHIFT_TOL_PX, 'pass' if ok else 'FAIL'))
    es = results.get('emoji_search', {})
    for th in THEMES:
        G, F = es.get(('gboard', th)) or {}, es.get(('frog', th)) or {}
        if 'cursor_rows' in G and 'cursor_rows' in F:
            ok = F['cursor_rows'] <= G['cursor_rows'] + CURSOR_TOL_ROWS
            lines.append('HOST CURSOR (emoji_search %s): ink rows in x %d-%d, y %d-%d Gboard %d, Frog %d (gate: Frog <= '
                         'Gboard + %d): %s' % ((th,) + tuple(GEOM['cursor_box'][k] for k in (0, 2, 1, 3)) +
                                              (G['cursor_rows'], F['cursor_rows'], CURSOR_TOL_ROWS, 'pass' if ok else 'FAIL')))
    af = results.get('extras_autofill', {})
    for th in THEMES:
        F = af.get(('frog', th))
        if not F:
            continue
        lines.append(_autofill_line(th, F, af.get(('gboard', th))))
    tp = results.get('theme_panel', {})
    for th in THEMES:
        G, F = tp.get(('gboard', th)), tp.get(('frog', th))
        if not G or not F:
            continue
        ok = G['title_x'] is not None and F['title_x'] is not None and abs(F['title_x'] - G['title_x']) <= TITLE_TOL_PX + 1e-9
        lines.append('THEME TITLE (%s): \'Theme\' ink centroid x Gboard %s, Frog %s (gate: within %.1f px): %s'
                     % (th, _f(G['title_x'], '%.2f'), _f(F['title_x'], '%.2f'), TITLE_TOL_PX, 'pass' if ok else 'FAIL'))
        if th == 'dark':
            lo, hi = THUMB_RED
            ok = lo <= F['thumb_red'] <= hi
            lines.append('THEME THUMB (dark): largest red in x %d-%d, y %d-%d Gboard %d, Frog %d (gate: Frog %d-%d): %s'
                         % ((GEOM['thumb_box'][0], GEOM['thumb_box'][2], GEOM['thumb_box'][1], GEOM['thumb_box'][3],
                             G['thumb_red'], F['thumb_red'], lo, hi, 'pass' if ok else 'FAIL')))
    return lines


# round 24 ---------------------------------------------------------------------------------------------------

EMOJI_SCENES = ('rec_typing', 'rec_rollover', 'rec_glide') + tuple(UNDO_SCENES)


def _emoji_run_str(r, clock):
    a, b = (r['script_start_s'], r['script_end_s']) if clock == 'script' else (r['start_s'], r['end_s'])
    return '%.3f..%.3f' % (a, b)


def _emoji_moment_verdicts(results):
    """EMOJI MOMENTS: the runs of frames whose strip centre slot shows an emoji (EmojiMoments), Frog's paired with
    Gboard's by time and crop (pair_emoji_runs); gate: every Gboard run has a Frog run of the same emoji starting
    within EMOJI_TOL_MS on the script clock. The emoji_suggest still: the same emoji."""
    lines = []
    for scene in EMOJI_SCENES:
        recs = results.get(scene, {})
        for th in THEMES:
            G, F = recs.get(('gboard', th)), recs.get(('frog', th))
            if not G or not F or 'emoji_runs' not in G or 'emoji_runs' not in F:
                continue
            gr, fr_ = G['emoji_runs'], F['emoji_runs']
            if not gr and not fr_:
                continue
            if not all('_crop' in r for r in gr + fr_):
                continue  # read back from metrics.json: the crops are not kept there
            pairs, lone, extra, clock = pair_emoji_runs(gr, fr_)
            good = [p for p in pairs if p['same'] and abs(p['ms']) <= EMOJI_TOL_MS + 1e-9]
            ok = len(good) == len(gr) and (clock == 'script' or not gr)  # no Gboard run: nothing to match
            unit = 'script s' if clock == 'script' else 'recording s, no script clock'
            # Frog's runs with none of Gboard's: the gate has nothing to hold them to, said so in the line (r23c recapture
            # dark: Gboard's strip shows no emoji at all)
            noref = '; no Gboard reference (Gboard shows no emoji here, Frog\'s runs are not gated)' if not gr else ''
            lines.append('EMOJI MOMENTS (%s %s): centre-slot emoji runs Gboard %d, Frog %d%s; %d of %d Gboard runs paired with the '
                         'same emoji within %d ms (pairs Gboard / Frog start..end %s, Frog - Gboard ms, same emoji: %s; Gboard '
                         'unpaired: %s; Frog\'s extra runs: %s; gate: every Gboard run paired with a Frog run of the same emoji '
                         'starting within %d ms on the script clock): %s'
                         % (scene[len('rec_'):], th, len(gr), len(fr_), noref, len(good), len(gr), EMOJI_TOL_MS, unit,
                            ', '.join('%s / %s %+.0f %s' % (_emoji_run_str(p['gboard'], clock), _emoji_run_str(p['frog'], clock),
                                                             p['ms'], 'yes' if p['same'] else 'no') for p in pairs) or '-',
                            ' '.join(_emoji_run_str(r, clock) for r in lone) or 'none',
                            ' '.join(_emoji_run_str(r, clock) for r in extra) or 'none', EMOJI_TOL_MS, 'pass' if ok else 'FAIL'))
    for still in EMOJI_STILLS:
        recs = results.get(still, {})
        for th in THEMES:
            G, F = recs.get(('gboard', th)), recs.get(('frog', th))
            if not G or not F or not all('_crop' in r for r in G.get('emoji_runs', ()) + F.get('emoji_runs', ())):
                continue
            a, b = (r['emoji_runs'][0] if r.get('emoji_runs') else None for r in (G, F))

            def box(r):
                return 'none' if r is None else 'x%d-%d y%d-%d (%d px)' % (r['box'][0], r['box'][2], r['box'][1], r['box'][3], r['px'])
            if a is not None and b is not None:
                iou, rgb, same = emoji_same(a['_crop'], b['_crop'])
                how = 'same emoji %s (overlap %.2f, colour %s)' % ('yes' if same else 'no', iou, _f(rgb, '%.1f'))
            else:
                same = a is None and b is None
                how = 'same emoji %s' % ('n/a' if same else 'no')
            lines.append('EMOJI MOMENTS (%s %s): centre-slot emoji Gboard %s, Frog %s; %s (gate: Frog shows Gboard\'s emoji): %s'
                         % (still, th, box(a), box(b), how, 'pass' if same else 'FAIL'))
    return lines


def _timeline_late_verdicts(results):
    """LATE STRIP STATE (report only): for each STRIP TIMELINE pair more than TIMELINE_LATE_MS late, both states'
    first frames (index, recording s) and their slots' ink boxes, read at each state's frame with the fewest
    bubble-covered columns."""
    lines = []
    for scene in ('rec_rollover', 'rec_typing'):
        recs = results.get(scene, {})
        for th in THEMES:
            G, F = recs.get(('gboard', th)), recs.get(('frog', th))
            if not G or not F:
                continue
            for p in strip_timeline_pairs(G, F) or ():
                if p['ms'] <= TIMELINE_LATE_MS:
                    continue
                a, b = p['gboard_group'], p['frog_group']

                def slots(x):
                    return '-' if x.get('slots') is None else '%s (frame %d)' % (slot_boxes_str(x['slots']), x['clean'])
                lines.append('LATE STRIP STATE (%s %s): Gboard %.3f / Frog %.3f script s (%+.0f ms): Gboard frame %d at %.3f s, '
                             'Frog frame %d at %.3f s; slots Gboard %s, Frog %s (ink box per slot x0-x1/y0-y1, read at the '
                             'state\'s frame with the fewest bubble-covered columns; report only)'
                             % (scene[len('rec_'):], th, p['gboard_s'], p['frog_s'], p['ms'], a['frame'], a['t'], b['frame'], b['t'],
                                slots(a), slots(b)))
    return lines


def _glide_text_verdicts(gl):
    """GLIDE TEXT TO SLOTS (report only): per stroke, the first frame whose field text changes after its first trail
    frame (the glided word in the app) to the first three-slot frame after its last growth (the post-lift strip s)."""
    lines = []
    for th in THEMES:
        G, F = gl.get(('gboard', th)), gl.get(('frog', th))
        if not G or not F:
            continue
        if not any('text_s' in st for r in (G, F) for st in r['strokes']):
            continue
        parts = []
        for k in range(max(len(G['strokes']), len(F['strokes']))):
            def desc(r):
                st = r['strokes'][k] if k < len(r['strokes']) else {}
                a, b = st.get('text_s'), st.get('slots_s')
                if 'text_s' not in st:
                    return '-'
                ms = '-' if a is None or b is None else '%+.0f' % ((b - a) * 1000)
                c = st.get('settled_s')
                if c is None or b is None or abs(c - b) < 1e-9:
                    return '%s -> %s (%s)' % (_f(a, '%.3f'), _f(b, '%.3f'), ms)
                return '%s -> %s (%s; settled %.3f, %s)' % (_f(a, '%.3f'), _f(b, '%.3f'), ms, c,
                                                            '-' if a is None else '%+.0f' % ((c - a) * 1000))
            parts.append('stroke %d Gboard %s, Frog %s' % (k + 1, desc(G), desc(F)))
        if parts:
            lines.append('GLIDE TEXT TO SLOTS (%s): text -> three slots %s (recording s and ms; text: the first frame whose field '
                         'text changes from the stroke\'s first trail frame on; three slots: the first three-slot frame from its '
                         'last growth on, the frame the post-lift strip s row reports; settled: the first frame from there '
                         'whose strip the next frame no longer changes, when later; negative ms: the word reaches the field '
                         'after the slots show; report only)' % (th, '; '.join(parts)))
    return lines


def _cadence_str(ms):
    over = [v for v in ms if v > GEOM['gap_ms']]
    return 'median %s, %d of %d over %d%s' % (_f(_median(ms)), len(over), len(ms), GEOM['gap_ms'],
                                              '' if not over else ' (%s)' % ' '.join('%.0f' % v for v in over))


def _glide_cadence_verdicts(gl):
    """GLIDE FRAME CADENCE (report only): per stroke, the frame intervals while the trail shows, before and after
    the last growth frame: their median and those over gap_ms."""
    lines = []
    for th in THEMES:
        G, F = gl.get(('gboard', th)), gl.get(('frog', th))
        if not G or not F:
            continue
        if not any('cadence' in st for r in (G, F) for st in r['strokes']):
            continue
        parts = []
        for k in range(max(len(G['strokes']), len(F['strokes']))):
            def desc(r):
                c = (r['strokes'][k] if k < len(r['strokes']) else {}).get('cadence')
                if not c:
                    return '-'
                return 'before the lift %s, after %s' % (_cadence_str(c['before_ms']), _cadence_str(c['after_ms']))
            parts.append('stroke %d Gboard %s; Frog %s' % (k + 1, desc(G), desc(F)))
        if parts:
            lines.append('GLIDE FRAME CADENCE (%s): %s (frame intervals ms while the trail shows, split at the last growth '
                         'frame; report only)' % (th, ' | '.join(parts)))
    return lines


def _thumb_str(t):
    if not t:
        return 'none'
    return 'y%d-%d x%s RGB %s' % (t['y'][0], t['y'][1], '-' if t['x'] is None else '%d-%d' % t['x'], ','.join(map(str, t['rgb'])))


def _thumb_verdicts(results):
    """THEME PANEL THUMB (report only; Gboard's reference flagged offline when its thumb spans thumb_offline_frac of the
    track) and EMOJI THUMB (gate: Frog's thumb at Gboard's rows and columns within EMOJI_THUMB_TOL_PX, its colour
    within EMOJI_THUMB_TOL_RGB per channel)."""
    lines = []
    tp = results.get('theme_panel', {})
    ty0, ty1 = GEOM['theme_track_y']
    for th in THEMES:
        G, F = tp.get(('gboard', th)), tp.get(('frog', th))
        if not G or not F or 'thumb' not in G or 'thumb' not in F:
            continue
        gt = G['thumb']
        frac = None if not gt else (gt['y'][1] - gt['y'][0] + 1) / (ty1 - ty0)
        offline = frac is not None and frac >= GEOM['thumb_offline_frac']
        lines.append('THEME PANEL THUMB (%s): Gboard %s%s, Frog %s (the track y%d-%d; a Gboard thumb over %.0f%% of it: '
                     'Gboard reference offline; report only, THEME THUMB gates Frog\'s dark red)'
                     % (th, _thumb_str(gt), '' if frac is None else ' (%.0f%% of the track%s)' % (
                         100 * frac, ': Gboard reference offline' if offline else ''),
                        _thumb_str(F['thumb']), ty0, ty1 - 1, 100 * GEOM['thumb_offline_frac']))
    em = results.get('emoji', {})
    for th in THEMES:
        G, F = em.get(('gboard', th)), em.get(('frog', th))
        if not G or not F or 'thumb' not in G or 'thumb' not in F:
            continue
        a, b = G['thumb'], F['thumb']
        why = []
        if not a or not b or a['x'] is None or b['x'] is None:
            why.append('no thumb')
        else:
            for name, u, v in (('top', a['y'][0], b['y'][0]), ('bottom', a['y'][1], b['y'][1]),
                               ('left', a['x'][0], b['x'][0]), ('right', a['x'][1], b['x'][1])):
                if abs(u - v) > EMOJI_THUMB_TOL_PX:
                    why.append('%s %d vs %d' % (name, v, u))
            if max(abs(u - v) for u, v in zip(a['rgb'], b['rgb'])) > EMOJI_THUMB_TOL_RGB:
                why.append('colour %s vs %s' % (','.join(map(str, b['rgb'])), ','.join(map(str, a['rgb']))))
        lines.append('EMOJI THUMB (%s): Gboard %s, Frog %s (gate: top, bottom, left and right within %d px of Gboard\'s, the '
                     'colour within %d per channel): %s' % (th, _thumb_str(a), _thumb_str(b), EMOJI_THUMB_TOL_PX, EMOJI_THUMB_TOL_RGB,
                                                            'pass' if not why else 'FAIL (%s)' % '; '.join(why)))
    return lines


def verdicts(results):
    """The decision lines: LINGER, LINGER CONFIG, FIRST WORDS, SPACE PRESS, DELETE PRESS, SPACE PRESS MS,
    LL GAP, STACKING, COMMIT LAG, ROLLOVER SPACE, ROLLOVER SPACE BUBBLE, ROLLOVER OLDER FACE, ROLLOVER
    OLDER BUBBLE END, STROKE, ONSET, LIVE HOLD, LIVE CHANGES, DETACHED DOT, POST-LIFT STRIP, ACCENT CLOSE,
    UNDO DRAG, UNDO AFTER LIFT, UNDO WORDS, DELETE HOLD, DELETE HOLD EXACT, ONE-HANDED EDGES, ONE-HANDED
    TOP, FLOATING EDGES, FLOATING HINTS, EMOJI RASTER, HOST CURSOR, AUTOFILL CHIP, THEME TITLE, THEME THUMB;
    from round 22 FIRST WORDS in every recording that starts with a letter, DELETE PRESS END, SPACE PRESS
    END, NEWER BUBBLE LAG, GLIDE ONSET DETAIL and LONE WORD AFTER LIFT. SPACE PRESS MS, DELETE PRESS END,
    SPACE PRESS END, LL GAP, STROKE, GLIDE ONSET DETAIL, POST-LIFT STRIP and DELETE HOLD are report only. From
    round 23, last: ACCENT ONSET, STRIP TIMELINE and FRAME GAPS (report only). From round 24, after them: EMOJI
    MOMENTS, LATE STRIP STATE, GLIDE TEXT TO SLOTS, GLIDE FRAME CADENCE, THEME PANEL THUMB (report only but
    EMOJI MOMENTS) and EMOJI THUMB."""
    lines = []
    ty = results.get('rec_typing', {})
    if ty:
        lines += _linger_verdicts(ty)
        for th in THEMES:
            G, F = ty.get(('gboard', th)), ty.get(('frog', th))
            if not G or not F:
                continue
            X, Y = G['first_words_ms'], F['first_words_ms']
            if X is not None and Y is not None:
                lines.append('FIRST WORDS (%s): Gboard %.0f, Frog %.0f (gate: within %d ms of Gboard\'s): %s'
                             % (th, X, Y, FRAME_MS, 'pass' if abs(Y - X) <= FRAME_MS else 'FAIL'))
    lines += _first_words_verdicts(results)
    if ty:
        lines += _press_verdicts(ty)
        lines += _space_ms_verdicts(ty)
        lines += _press_end_verdicts(ty)
    lines += _ll_gap_verdicts(results)
    lines += _stack_verdicts(results)
    lines += _lag_verdicts(results)
    lines += _rollover_space_verdicts(results.get('rec_rollover', {}))
    lines += _rollover_older_verdicts(results.get('rec_rollover', {}))
    lines += _newer_lag_verdicts(results.get('rec_rollover', {}))
    lines += _glide_verdicts(results.get('rec_glide', {}))
    lines += _glide_detail_verdicts(results.get('rec_glide', {}))
    lines += _post_lift_verdicts(results.get('rec_glide', {}), results.get('glide_hello_world', {}))
    ac = results.get('rec_accent_cursor', {})
    for th in THEMES:
        G, F = ac.get(('gboard', th)), ac.get(('frog', th))
        if G and F:
            a, b = G['panel_last_frame'], F['panel_last_frame']
            lines.append('ACCENT CLOSE (%s): panel-last-frame Gboard %s, Frog %s: %s' % (th, a, b, 'same' if a == b else 'DIFFER'))
    lines += _undo_verdicts(results)
    lines += _delete_hold_verdicts(results.get('rec_delete_hold', {}))
    for still in EDGE_STILLS:
        lines += _edge_verdicts(results.get(still, {}))
    lines += _floating_verdicts(results.get('panel_floating', {}))
    lines += _still_verdicts(results)
    lines += _accent_onset_verdicts(results.get('rec_accent_cursor', {}))
    lines += _strip_timeline_verdicts(results)
    lines += _frame_gap_verdicts(results)
    lines += _emoji_moment_verdicts(results)
    lines += _timeline_late_verdicts(results)
    lines += _glide_text_verdicts(results.get('rec_glide', {}))
    lines += _glide_cadence_verdicts(results.get('rec_glide', {}))
    lines += _thumb_verdicts(results)
    return lines


# pooling over rounds -------------------------------------------------------------------------------------

def _per_tap(key):
    return lambda r: list(r.get(key, {}).get('per_tap') or ())


def _first_words_of(scene):
    def fn(r):
        v = r.get('first_words_ms') if scene == 'rec_typing' else (r.get('first_words') or {}).get('first_words_ms')
        return [] if v is None else [v]
    return fn


def _onset_previews_cond(k):
    """ONSET's other condition: Frog shows >= 2 preview frames on stroke k (None: not measured)."""
    def cond(G, F):
        fs = F.get('strokes') or ()
        if k >= len(fs) or fs[k].get('onset_previews') is None:
            return None
        n = fs[k]['onset_previews']
        return None if n >= 2 else 'Frog %d preview frame%s, the gate wants >= 2' % (n, '' if n == 1 else 's')
    return cond


def _undo_text_cond(G, F):
    """UNDO AFTER LIFT's other conditions: Frog's field shows text after the lift, its extents within TEXT_TOL_PX
    of Gboard's."""
    if 'after_state' not in F:
        return None
    if F['after_state'] != 'text':
        return 'Frog shows %s after the lift, the gate wants text' % (F['after_state'] or 'no change')
    ge, fe = G.get('after_extent'), F.get('after_extent')
    if ge is None or fe is None or any(abs(a - b) > TEXT_TOL_PX for a, b in zip(ge, fe)):
        return 'text extents not within %d px of Gboard\'s' % TEXT_TOL_PX
    return None


def _delete_count_cond(G, F):
    """DELETE HOLD EXACT's other condition: the same count of characters deleted."""
    if 'chars' not in G or 'chars' not in F or F['chars'] == G['chars']:
        return None
    return 'characters deleted Gboard %d, Frog %d, the gate wants the same' % (G['chars'], F['chars'])


def _live_count_cond(k):
    """LIVE CHANGES' other condition on stroke k: Frog's live-word changes before the lift >= Gboard's -
    LIVE_COUNT_TOL (None: it holds or is not measured)."""
    def cond(G, F):
        a, b = (((r.get('strokes') or ())[k] if k < len(r.get('strokes') or ()) else {}).get('live') for r in (G, F))
        if not a or not b:
            return None
        ca, cb = len(a.get('changes_ms') or ()), len(b.get('changes_ms') or ())
        return None if cb >= ca - LIVE_COUNT_TOL else 'stroke %d Frog %d changes, Gboard %d' % (k + 1, cb, ca)
    return cond


def _space_bubble_cond(G, F):
    """ROLLOVER SPACE BUBBLE's other condition: Frog's median word-final bubble after the space's DOWN is > 0."""
    fm = _median([a['ms'] for a in F.get('word_final_after_space', ())])
    return None if fm is None or fm > 0 else 'Frog\'s median %+.0f ms, the gate wants > 0' % fm


def _stroke_values(key):
    """A glide result's per-stroke values of key (None left out)."""
    return lambda r: [s_[key] for s_ in r.get('strokes', ()) if s_.get(key) is not None]


def _live_first(k):
    def fn(r):
        st = r.get('strokes') or ()
        ch = ((st[k].get('live') or {}).get('changes_ms') or ()) if k < len(st) else ()
        return [ch[0]] if ch else []
    return fn


def _noisy_specs():
    """The gates whose Gboard value moves from run to run: (gate, part, scene, themes, samples(result) -> list,
    reduce, tolerance, format, component, cond); tolerance None: report only, pooled without a verdict. A part pools the samples of its themes; the timing component
    compares Frog's reduced samples with Gboard's within the tolerance, as this round's gate does. component
    names the part of a gate that is pooled when the gate has more conditions (ONSET: touch -> trail; UNDO
    AFTER LIFT: the delay; DELETE HOLD EXACT: the time per character), and cond(G, F) checks those other,
    deterministic conditions on this round's results (None when they hold, else why not): the gate's verdict
    for this round and pooled is the component's verdict and cond's."""
    out = []
    for key, gate in (('del', 'DELETE PRESS'), ('space', 'SPACE PRESS')):
        for th in THEMES + ('both',):
            out.append((gate, th, 'rec_typing', THEMES if th == 'both' else (th,), _per_tap(key), _mean, PRESS_TOL[key], '%.2f',
                        None, None))
    for th in THEMES:
        for cls in LINGER_CLASSES:
            out.append(('LINGER', '%s %s' % (th, cls), 'rec_typing', (th,), _lingers(cls), _median, LINGER_TOL_MS, '%.0f',
                        None, None))
    for th in THEMES:
        for k in range(2):
            out.append(('ONSET', '%s stroke %d' % (th, k + 1), 'rec_glide', (th,),
                        lambda r, k=k: [r['strokes'][k]['onset_ms']] if k < len(r.get('strokes', ())) else [],
                        _median, FRAME_MS, '%.0f', 'touch -> trail', _onset_previews_cond(k)))
    for scene in UNDO_SCENES:
        for th in THEMES:
            out.append(('UNDO AFTER LIFT', '%s %s' % (scene[len('rec_'):], th), scene, (th,),
                        lambda r: [] if r.get('after_ms') is None else [r['after_ms']], _median, FRAME_MS, '%.0f',
                        'delay', _undo_text_cond))
    for th in THEMES:
        out.append(('DELETE HOLD EXACT', th, 'rec_delete_hold', (th,),
                    lambda r: [] if r.get('rate_ms') is None else [r['rate_ms']], _mean, RATE_EXACT_MS, '%.2f',
                    'time per character', _delete_count_cond))
    for th in THEMES:
        out.append(('OLDER BUBBLE END', th, 'rec_rollover', (th,), lambda r: [a['ms'] for a in r.get('older_bubble_ends', ())],
                    _median, OLDER_END_TOL_MS, '%.0f', None, None))
    for scene in ('rec_typing',) + FIRST_WORDS_SCENES:
        for th in THEMES:
            part = th if scene == 'rec_typing' else '%s %s' % (scene[len('rec_'):], th)
            out.append(('FIRST WORDS', part, scene, (th,), _first_words_of(scene), _median, FRAME_MS, '%.0f', None, None))
    # round 23: LONE WORD AFTER LIFT (its gated last growth -> three slots, and from the scripted UP), LIVE CHANGES'
    # first change (its count is the other condition), ACCENT ONSET's first panel frame; each theme and both
    parts = tuple((th, (th,)) for th in THEMES) + (('both', THEMES),)
    for part, ths in parts:
        out.append(('LONE WORD AFTER LIFT', part, 'rec_glide', ths, _stroke_values('last_to_slots_ms'), _median,
                    LONE_WORD_TOL_MS, '%.0f', 'last growth -> three slots', None))
        out.append(('LONE WORD AFTER LIFT', part, 'rec_glide', ths, _stroke_values('up_to_slots_ms'), _median,
                    LONE_WORD_TOL_MS, '%.0f', 'scripted UP -> three slots', None))
    for th in THEMES:
        for k in range(2):
            out.append(('LIVE CHANGES', '%s stroke %d' % (th, k + 1), 'rec_glide', (th,), _live_first(k), _median,
                        FRAME_MS, '%.0f', 'first change', _live_count_cond(k)))
    for part, ths in parts:
        out.append(('ACCENT ONSET', part, 'rec_accent_cursor', ths,
                    lambda r: [] if (r.get('onset') or {}).get('first_ms') is None else [r['onset']['first_ms']],
                    _median, ACCENT_ONSET_TOL_MS, '%.1f', 'first panel frame', None))
    for part, ths in parts:
        # the full panel frame: report only (the gate is the first frame), pooled so its medians come from the tool
        out.append(('ACCENT ONSET', part, 'rec_accent_cursor', ths,
                    lambda r: [] if (r.get('onset') or {}).get('full_ms') is None else [r['onset']['full_ms']],
                    _median, None, '%.1f', 'full panel frame', None))
    # round 24: ROLLOVER SPACE BUBBLE, its median word-final bubble after the space's DOWN (Frog's > 0 the other condition)
    for part, ths in parts:
        out.append(('ROLLOVER SPACE BUBBLE', part, 'rec_rollover', ths,
                    lambda r: [a['ms'] for a in r.get('word_final_after_space', ())], _median, WORD_FINAL_TOL_MS, '%.0f',
                    None, _space_bubble_cond))
    return out


def pooled_verdicts(rounds):
    """rounds: [(label, results)], this round last. For every noisy gate (_noisy_specs) this round's verdict and
    the pooled one over all rounds (each keyboard's samples of every round together), and whether Gboard
    itself is variable: its value moves between rounds by more than the gate's tolerance. A gate with more
    conditions than its timing names the pooled component in its line, and both verdicts also need this
    round's other conditions (cond): pooling evens out Gboard's timing noise, not a deterministic miss.
    Returns (lines, records)."""
    lines, recs = [], []
    for gate, part, scene, ths, fn, reduce_, tol, fmt, component, cond in _noisy_specs():
        per = []  # (label, {kb: samples})
        for label, results in rounds:
            sc = results.get(scene, {})
            got = {kb: [v for th in ths for v in (fn(sc[(kb, th)]) if (kb, th) in sc else [])] for kb in KBS}
            if got['gboard'] or got['frog']:
                per.append((label, got))
        if not per or per[-1][0] != rounds[-1][0]:
            continue  # nothing this round

        def verdict(g_, f_):
            if tol is None:
                return 'report only'
            if g_ is None or f_ is None:
                return 'n/a'
            return 'pass' if abs(f_ - g_) <= tol + 1e-9 else 'FAIL'
        now = {kb: reduce_(per[-1][1][kb]) for kb in KBS}
        pool = {kb: reduce_([v for _, got in per for v in got[kb]]) for kb in KBS}
        sc = rounds[-1][1].get(scene, {})
        misses = [] if cond is None else [m for th in ths if ('gboard', th) in sc and ('frog', th) in sc
                                          for m in (cond(sc[('gboard', th)], sc[('frog', th)]),) if m]
        gb = [(label, reduce_(got['gboard'])) for label, got in per if got['gboard']]
        vals = [v for _, v in gb]
        spread = max(vals) - min(vals) if len(vals) > 1 else None
        variable = spread is not None and tol is not None and spread > tol + 1e-9
        def with_cond(v):
            return 'FAIL' if misses and v != 'n/a' else v
        rec = {'gate': gate, 'part': part, 'component': component, 'tolerance': tol, 'rounds': [label for label, _ in per],
               'now': now, 'now_component_verdict': verdict(now['gboard'], now['frog']),
               'pooled': pool, 'pooled_component_verdict': verdict(pool['gboard'], pool['frog']),
               'other_conditions': misses,
               'gboard_per_round': dict(gb), 'gboard_spread': spread, 'gboard_variable': variable}
        rec['now_verdict'] = with_cond(rec['now_component_verdict'])
        rec['pooled_verdict'] = with_cond(rec['pooled_component_verdict'])
        recs.append(rec)
        name = gate if component is None else '%s %s' % (gate, component)
        miss = '' if not misses else ' (%s %s; the gate fails whatever the timing)' % (per[-1][0], '; '.join(misses))
        if tol is None:
            lines.append('POOLED %s (%s): %s Gboard %s, Frog %s; pooled over %s Gboard %s, Frog %s (report only); '
                         'Gboard per round %s: %s'
                         % (name, part, per[-1][0], _f(now['gboard'], fmt), _f(now['frog'], fmt), ' '.join(rec['rounds']),
                            _f(pool['gboard'], fmt), _f(pool['frog'], fmt), ' '.join(_f(v, fmt) for v in vals) or '-',
                            'moves %s' % (fmt % spread) if spread is not None else 'one round'))
            continue
        lines.append('POOLED %s (%s): %s Gboard %s, Frog %s: %s; pooled over %s Gboard %s, Frog %s (gate: within %s%s): %s%s; '
                     'Gboard per round %s: %s'
                     % (name, part, per[-1][0], _f(now['gboard'], fmt), _f(now['frog'], fmt), rec['now_verdict'],
                        ' '.join(rec['rounds']), _f(pool['gboard'], fmt), _f(pool['frog'], fmt), fmt % tol,
                        '' if cond is None else ' and the gate\'s other conditions', rec['pooled_verdict'], miss,
                        ' '.join(_f(v, fmt) for v in vals) or '-',
                        'Gboard-variable (moves %s > %s)' % (fmt % spread, fmt % tol) if variable else
                        ('steady' if spread is not None else 'one round')))
    return lines, recs


# Checks where Gboard varies from run to run (or by design), which the judges must not read as Frog's gaps.
NOT_GAPS = (
    'ACCENT CLOSE: Gboard\'s own panel-last-frame strip is the chip in some runs and words in others (r17c light chip, '
    'dark words; r20c light words, dark chip), so a DIFFER there is Gboard varying, not a gap',
    'the post-lift right slot: Gboard leaves its right slot empty in some runs (r19c and r20c dark \'world\') and fills '
    'it in others, so a Frog word there is no gap',
    'the middle live words: which words Gboard shows mid-stroke changes from run to run; LIVE CHANGES and LIVE HOLD gate '
    'the count and timing, not the words',
    'the delete count when Gboard\'s own period is unchanged: Gboard deletes 70 or 71 characters in its own 4 s holds at '
    'the same time per character (a 50 ms step at the hold\'s end), so a one-character difference with the same period '
    'is Gboard varying',
)


def _runs_str(rs):
    return ' '.join('%s%d' % (r['state'][:4], r['frames']) for r in rs) or '-'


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
                 ('  mean', lambda r: _f(r['space'].get('mean_per_tap'), '%.1f')),
                 ('space pressed ms per tap', lambda r: ' '.join('%.0f' % v for v in r['space'].get('span_ms', ())) or '-'),
                 ('  mean ms', lambda r: _f(r['space'].get('mean_span_ms'))),
                 ('space stray frames', lambda r: ' '.join('%.3f' % s['t'] for s in r['space']['stray']) or '0'),
                 ('Delete frames per tap', lambda r: (' '.join(map(str, r['del']['per_tap'])) or '-') if 'del' in r else 'n/a'),
                 ('  mean', lambda r: _f(r['del']['mean_per_tap'], '%.1f') if 'del' in r else 'n/a'),
                 ('Delete stray frames', lambda r: (' '.join('%.3f' % s['t'] for s in r['del']['stray']) or '0') if 'del' in r else 'n/a'),
                 ('frames >=2 / >=3 bubbles', lambda r: '%d / %d' % (r['stacking']['ge2'], r['stacking']['ge3']) if 'stacking' in r else 'n/a'),
                 ('  >=2 runs, longest', lambda r: '%d, %d fr %.0f ms' % (len(r['stacking']['runs']), r['stacking']['longest_frames'],
                                                                     r['stacking']['longest_ms']) if 'stacking' in r else 'n/a'),
                 ('first bubble offset ms', lambda r: _f(r.get('first_offset_ms'))),
                 ('median clock offset ms', lambda r: _f(r.get('clock_ms'))),
                 ('field text changes', lambda r: str(len(r.get('field_changes', ())))),
                 ('  later bubbles drift ms', lambda r: _st(r.get('bubble_drift'))),
                 ('  commit after bubble ms', lambda r: _st(stats(r.get('commit_after_bubble') or ()))),
                 ('ll gap frames', lambda r: '-' if not r.get('ll_gap') else '%d of %d' % (len(r['ll_gap']['gaps']), r['ll_gap']['frames']))]
        out += _table('rec_typing (lifetimes ms: median [min..max] n; linger = life - hold)', rows, ty) + ['']
    ro = results.get('rec_rollover')
    if ro:
        out += _table('rec_rollover (preview bubbles on screen at once)', [
            ('frames', lambda r: str(r['frames'])),
            ('frames >=2 / >=3 bubbles', lambda r: '%d / %d' % (r['stacking']['ge2'], r['stacking']['ge3'])),
            ('most bubbles in a frame', lambda r: str(r['stacking']['max'])),
            ('>=2 runs', lambda r: str(len(r['stacking']['runs']))),
            ('  longest run', lambda r: '%d fr %.0f ms' % (r['stacking']['longest_frames'], r['stacking']['longest_ms'])),
            ('  run lengths (frames)', lambda r: (' '.join(str(x['frames']) for x in r['stacking']['runs']) or '-')[:23]),
            ('first bubble offset ms', lambda r: _f(r.get('first_offset_ms'))),
            ('field text changes', lambda r: str(len(r.get('field_changes', ())))),
            ('  later bubbles drift ms', lambda r: _st(r.get('bubble_drift'))),
            ('  commit after bubble ms', lambda r: _st(stats(r.get('commit_after_bubble') or ()))),
            ('space frames per tap', lambda r: ' '.join(map(str, r['space'].get('per_tap', ()))) or '-'),
            ('  pressed ms per tap', lambda r: ' '.join('%.0f' % v for v in r['space'].get('span_ms', ())) or '-'),
            ('  first pressed ms', lambda r: ' '.join(_f(v) for v in r['space'].get('down_ms', ())) or '-'),
            ('word-final after space ms', lambda r: ' '.join('%s%+.0f' % (a['key'], a['ms']) for a in r.get('word_final_after_space', ())) or '-'),
            ('median clock offset ms', lambda r: _f(r.get('clock_ms'))),
            ('older faded label frames', lambda r: '%d of %d' % (len(r['older_faces']['faded']), r['older_faces']['frames'])
             if 'older_faces' in r else '-'),
            ('older bubble end - UP ms', lambda r: _st(stats([a['ms'] for a in r.get('older_bubble_ends', ())]))),
            ('first words ms', lambda r: _f((r.get('first_words') or {}).get('first_words_ms'))),
            ('newer bubble lag frames', lambda r: '-' if 'newer_bubble_lag' not in r else '%d (%d pairs, max %s ms)' % (
                sum(len(l['frames']) for l in r['newer_bubble_lag']['lags']), len(r['newer_bubble_lag']['lags']),
                _f(max((l['ms'] for l in r['newer_bubble_lag']['lags']), default=None))))],
            ro) + ['']
        for th in THEMES:
            for kb in KBS:
                r = ro.get((kb, th)) or {}
                if r.get('older_bubble_ends'):
                    out.append('older bubble end after its UP, %s %s (key ms, script order): %s'
                               % (th, kb, ' '.join('%s%+.0f' % (a['key'], a['ms']) for a in r['older_bubble_ends'])))
        out.append('')
    lags = commit_lag_summary(results)
    for scene, recs in lags.items():
        for th, c in recs.items():
            out.append('commit lag %s %s (line:edge Frog - Gboard ms): %s' % (
                scene[len('rec_'):], th, ' '.join('%d:%d %+.0f' % (p['line'] + 1, p['edge'], p['lag_ms']) for p in c['pairs']) or '-'))
    if lags:
        out.append('')
    gl = results.get('rec_glide')
    if gl:
        rows = [('frames', lambda r: str(r['frames'])), ('strokes', lambda r: str(len(r['strokes'])))]
        for k in range(max(len(r['strokes']) for r in gl.values())):
            def s(r, k=k):
                return r['strokes'][k] if k < len(r['strokes']) else None
            rows += [
                ('stroke %d touch/trail s' % (k + 1), lambda r, s=s: '-' if not s(r) else '%.3f/%.3f' % (s(r)['touch_s'], s(r)['first_trail_s'])),
                ('  touch from', lambda r, s=s: '-' if not s(r) else s(r).get('touch_from') or 'preview'),
                ('  trail -> last growth ms', lambda r, s=s: '-' if not s(r) else '%.0f' % s(r)['duration_ms']),
                ('  touch -> last growth ms', lambda r, s=s: '-' if not s(r) else '%.0f' % s(r)['touch_to_last_ms']),
                ('  last growth -> 3 slots ms', lambda r, s=s: '-' if not s(r) else _f(s(r)['last_to_slots_ms'])),
                ('  onset previews', lambda r, s=s: '-' if not s(r) else '%d %s' % (s(r)['onset_previews'], ''.join(''.join(k) for k in s(r)['onset_keys']))),
                ('  touch -> trail ms', lambda r, s=s: '-' if not s(r) else _f(s(r)['onset_ms'])),
                ('  preview span / blank ms', lambda r, s=s: '-' if not s(r) or 'preview_span_ms' not in s(r) else '%s / %s' % (
                    _f(s(r)['preview_span_ms']), _f(s(r)['blank_ms']))),
                ('  first ribbon x px', lambda r, s=s: '-' if not s(r) or not s(r).get('ribbon_x')
                 else '%d-%d' % tuple(s(r)['ribbon_x'])),
                ('  ribbon head / finger px', lambda r, s=s: '-' if not s(r) or 'finger_arc' not in s(r) else '%s / %s' % (
                    _f(s(r)['ribbon_head_arc']), _f(s(r)['finger_arc']))),
                ('  head lag px / ms', lambda r, s=s: '-' if not s(r) or 'head_lag_px' not in s(r) else '%s / %s' % (
                    _f(s(r)['head_lag_px']), _f(s(r)['head_lag_ms']))),
                ('  head lag IQR px (n)', lambda r, s=s: '-' if not s(r) or not s(r).get('head_lag_iqr_px') else '%.0f..%.0f (%d)' % (
                    tuple(s(r)['head_lag_iqr_px']) + (s(r)['head_lag_frames'],))),
                ('  scripted UP -> 3 slots ms', lambda r, s=s: '-' if not s(r) else _f(s(r).get('up_to_slots_ms'))),
                ('  live changes ms', lambda r, s=s: '-' if not s(r) or 'live' not in s(r) else (' '.join('%.0f' % v for v in s(r)['live']['changes_ms']) or '-')[:23]),
                ('  live min gap / hold ms', lambda r, s=s: '-' if not s(r) or 'live' not in s(r) else '%s / %s @%s' % (
                    _f(s(r)['live']['min_gap_ms']), _f(s(r)['live']['longest_hold_ms']), _f(s(r)['live']['longest_hold_at_ms']))),
                ('  detached dot frames', lambda r, s=s: '-' if not s(r) or 'dot_frames' not in s(r) else '%d %s' % (
                    len(s(r)['dot_frames']), _frames_str(s(r)['dot_frames']))[:23]),
                ('  post-lift strip s', lambda r, s=s: '-' if not s(r) or 'post_lift' not in s(r) else '%.3f' % s(r)['post_lift']['s']),
                ('  post-lift slot widths', lambda r, s=s: '-' if not s(r) or 'post_lift' not in s(r) else slots_str(s(r)['post_lift']['slots'])[:23]),
            ]
        rows.append(('live-word states', lambda r: str(len(r['live_states']))))
        rows.append(('  head keys', lambda r: ''.join(st['head'] or '.' for st in r['live_states'])[:22]))
        out += _table('rec_glide (frames are 0-based indices)', rows, gl)
        for th in THEMES:
            for kb in KBS:
                for k, s_ in enumerate((gl.get((kb, th)) or {}).get('strokes', ())):
                    if 'post_lift' in s_:
                        out.append('post-lift strip %s %s stroke %d (ink box per slot, x0-x1/y0-y1 px): %s'
                                   % (th, kb, k + 1, slot_boxes_str(s_['post_lift']['slots'])))
        for th in THEMES:
            for kb in KBS:
                for k, s_ in enumerate((gl.get((kb, th)) or {}).get('strokes', ())):
                    if 'lift_frames_s' in s_:
                        fs = s_['lift_frames_s']
                        out.append('lone word frames %s %s stroke %d (last growth -> three slots, s; ms between): %s'
                                   % (th, kb, k + 1, '-' if not fs else ' '.join(
                                       ['%.3f' % fs[0]] + ['(%.0f) %.3f' % ((b - a) * 1000, b) for a, b in zip(fs, fs[1:])])))
        out.append('')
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
    for scene in UNDO_SCENES:
        un = results.get(scene)
        if not un:
            continue

        def ok(fn):
            return lambda r: fn(r) if 'drag_runs' in r else 'no clock'
        out += _table('%s (strip states: chip, pill, words, toolbar, text, other, empty; ms from the Delete down / the lift)' % scene, [
            ('frames', lambda r: str(r['frames'])),
            ('aligned by / clock offset ms', lambda r: '%s %s' % (r['align'], _f(r.get('offset_ms')))),
            ('Delete down / lift s', ok(lambda r: '%.3f / %.3f' % (r['down_s'], r['up_s']))),
            ('strip before the touch', ok(lambda r: r['pre_state'])),
            ('drag runs (state frames)', ok(lambda r: _runs_str(r['drag_runs'])[:23])),
            ('  first change ms', ok(lambda r: _f(r.get('react_ms'), '%+.0f'))),
            ('  chip from first change', ok(lambda r: 'yes' if r['drag_chip'] else 'no')),
            ('  travel at first change px', ok(lambda r: _f(r.get('react_px')))),
            ('after-lift runs, 2 s', ok(lambda r: _runs_str(r['after_runs'])[:23])),
            ('first change after lift', ok(lambda r: '-' if not r['after_state'] else '%s %+.0f ms' % (r['after_state'], r['after_ms']))),
            ('  text extent x / y', ok(lambda r: '-' if not r['after_extent'] else '%d-%d / %d-%d' % (
                r['after_extent'][0], r['after_extent'][2], r['after_extent'][1], r['after_extent'][3]))),
            ('field words before/after', ok(lambda r: '%d / %d' % (len(r['field_before']), len(r['field_after'])))),
            ('words deleted', ok(lambda r: str(r['words_deleted']))),
            ('first words ms', ok(lambda r: _f((r.get('first_words') or {}).get('first_words_ms'))))], un) + ['']
    dh = results.get('rec_delete_hold')
    if dh:
        out += _table('rec_delete_hold (text: last line and its right ink edge, px; ms from the press)', [
            ('frames', lambda r: str(r['frames'])),
            ('Delete press s', lambda r: _f(r['press_s'], '%.3f')),
            ('text before / final', lambda r: '%s / %s' % (_text_str(r['initial'], True), _text_str(r['final'], True))),
            ('text changes', lambda r: str(r['changes'])),
            ('  first change ms', lambda r: _sgn(r['first_change_ms'])),
            ('  last change s', lambda r: _f(r['last_change_s'], '%.3f')),
            ('ms per character', lambda r: _f(r.get('rate_ms'), '%.2f')),
            ('  median gap ms', lambda r: _f(r['cadence_ms'], '%.1f')),
            ('characters deleted', lambda r: str(r['chars'])),
            ('words before / final', lambda r: '%d / %d' % tuple(r['words']))], dh) + ['']
    st = results.get('glide_hello_world')
    if st:
        out += _table('glide_hello_world still (strip slots: ink width px; emoji)', [
            ('slot widths', lambda r: slots_str(r['slots'])[:23])], st)
        for th in THEMES:
            for kb in KBS:
                if (kb, th) in st:
                    out.append('glide_hello_world %s %s (ink box per slot, x0-x1/y0-y1 px): %s'
                               % (th, kb, slot_boxes_str(st[(kb, th)]['slots'])))
        out.append('')
    for still in EDGE_STILLS:
        oh = results.get(still)
        if not oh:
            continue
        for th in THEMES:
            for kb in KBS:
                r = oh.get((kb, th))
                if not r:
                    continue
                out.append('%s %s %s (key faces: x left-right along each row, then y top-bottom of its middle face)' % (still, kb, th))
                for k, row in enumerate(r['rows']):
                    mid = row['faces'][len(row['faces']) // 2] if row['faces'] else None
                    out.append('  row %d: %s; y %s' % (k + 1, ' '.join('%.2f-%.2f' % f['x'] for f in row['faces']) or '-',
                                                     '-' if not mid or not mid['y'] else '%.2f-%.2f' % mid['y']))
        out.append('')
    out += verdicts(results)
    out += ['', 'Gboard-variable checks (judges: not gaps):'] + ['- ' + n for n in NOT_GAPS]
    return '\n'.join(out)


def _frames_str(frames):
    """'15-20 54-60' for consecutive frame indices."""
    parts = []
    for i in frames:
        if parts and i == parts[-1][1] + 1:
            parts[-1][1] = i
        else:
            parts.append([i, i])
    return ' '.join('%d' % a if a == b else '%d-%d' % (a, b) for a, b in parts)


def _public(v):
    """v without the keys starting with '_' (STRIP TIMELINE's slot images), at any depth."""
    if isinstance(v, dict):
        return {k: _public(x) for k, x in v.items() if not (isinstance(k, str) and k.startswith('_'))}
    if isinstance(v, (list, tuple)):
        return [_public(x) for x in v]
    return v


def _json_ready(results):
    return {scene: {'%s__%s' % k: _public(v) for k, v in recs.items()} for scene, recs in results.items()}


def find_tool(name, given):
    found = given or shutil.which(name)
    if not found:
        for d in ('/opt/homebrew/bin', '/usr/local/bin'):
            if os.path.exists(os.path.join(d, name)):
                return os.path.join(d, name)
        raise SystemExit(f'{name} not found: put it on PATH or pass --{name}')
    return found


# the scenes the noisy gates read (pooled_verdicts): an earlier round is analysed for these only
HISTORY_SCENES = ('rec_typing', 'rec_glide', 'rec_rollover', 'rec_delete_hold', 'rec_accent_cursor') + tuple(UNDO_SCENES)


def recordings_in(capdir, scenes):
    """{(scene, kb, theme): path} of the recordings of `scenes` in capdir."""
    vids = {}
    for n in sorted(os.listdir(capdir)):
        m = NAME_RE.match(n)
        if m and m['scene'] in scenes:
            vids[(m['scene'], m['kb'], m['theme'])] = os.path.join(capdir, n)
    return vids


def _analyser(scene, hold_ms, cols):
    if scene in UNDO_SCENES:
        return lambda f, params=UNDO_SCENES[scene]: analyse_undo(f, params=params)
    return {'rec_typing': lambda f: analyse_typing(f, hold_ms),
            'rec_glide': lambda f: analyse_glide(f, cols=cols),
            'rec_accent_cursor': analyse_accent,
            'rec_rollover': analyse_rollover,
            'rec_delete_hold': analyse_delete_hold}[scene]


def analyse_recordings(vids, frames_dir, hold_ms, cols, ffmpeg, ffprobe):
    """Each recording's frames extracted once into frames_dir/<scene>__<kb>__<theme> (extract) and analysed:
    ({scene: {(kb, theme): result}}, {(scene, kb, theme): Frames})."""
    results, frames = {}, {}
    for (scene, kb, th), path in vids.items():
        d = extract(path, os.path.join(frames_dir, '%s__%s__%s' % (scene, kb, th)), ffmpeg, ffprobe)
        fr = Frames.from_dir(d, name='%s %s %s' % (scene, kb, th))
        frames[(scene, kb, th)] = fr
        results.setdefault(scene, {})[(kb, th)] = _analyser(scene, hold_ms, cols)(fr)
    return results, frames


def analyse_frame_dirs(out, scenes, hold_ms, cols):
    """The results of a metrics folder's extracted frames (out/frames/<scene>__<kb>__<theme>/ with times.txt),
    for an earlier round whose recordings are gone."""
    results = {}
    for n in sorted(os.listdir(os.path.join(out, 'frames'))):
        m = re.fullmatch(r'(?P<scene>.+)__(?P<kb>gboard|frog)__(?P<theme>light|dark)', n)
        d = os.path.join(out, 'frames', n)
        if m and m['scene'] in scenes and os.path.exists(os.path.join(d, 'times.txt')):
            fr = Frames.from_dir(d, name='%s %s %s' % (m['scene'], m['kb'], m['theme']))
            results.setdefault(m['scene'], {})[(m['kb'], m['theme'])] = _analyser(m['scene'], hold_ms, cols)(fr)
    return results


def round_label(path):
    """A round's name from its folder: the folder's name (its parent's for a 'metrics' folder)."""
    p = os.path.normpath(os.path.abspath(path))
    base = os.path.basename(p)
    return os.path.basename(os.path.dirname(p)) if base == 'metrics' else base


def history_source(arg):
    """--history's DIR or LABEL=DIR: (label, 'capdir' when it holds recordings, else 'frames' for a metrics
    folder with frames/, path). SystemExit when it is neither."""
    label, sep, path = arg.partition('=')
    if not sep or not os.path.isdir(path):
        label, path = None, arg
    if not os.path.isdir(path):
        raise SystemExit('--history: no folder %s' % path)
    label = label or round_label(path)
    if recordings_in(path, HISTORY_SCENES):
        return label, 'capdir', path
    if os.path.isdir(os.path.join(path, 'frames')):
        return label, 'frames', path
    raise SystemExit('--history: %s holds neither recordings nor frames/' % path)


def main(argv=None):
    ap = argparse.ArgumentParser(description='Measure Gboard and Frog recordings (%s).' % ', '.join(SCENES))
    ap.add_argument('capdir', help='folder with <scene>__<gboard|frog>__<light|dark>.mp4')
    ap.add_argument('--scenes', default=','.join(SCENES), help='comma-separated (default: %(default)s)')
    ap.add_argument('--out', help='output folder (default CAPDIR/metrics)')
    ap.add_argument('--hold-ms', type=float, default=TS.TAP_DOWN_MS, help='tap DOWN to UP, ms (default %(default)s)')
    ap.add_argument('--trail-cols', default=','.join(map(str, GEOM['trail_cols'])), help='trail width columns, px (default %(default)s)')
    ap.add_argument('--json', action='store_true', help='print metrics.json instead of the table')
    ap.add_argument('--ffmpeg', help='ffmpeg binary (default: on PATH)')
    ap.add_argument('--ffprobe', help='ffprobe binary (default: on PATH)')
    ap.add_argument('--history', nargs='+', metavar='DIR',
                    help='earlier rounds for the noisy gates\' pooled verdicts: capture roots (their frames extracted into '
                         'DIR/metrics/frames, as a run on DIR would) or metrics folders holding frames/; LABEL=DIR names a round')
    a = ap.parse_args(argv)
    scenes = [s for s in a.scenes.split(',') if s]
    bad = [s for s in scenes if s not in SCENES]
    if bad:
        ap.error('unknown scene(s) %s (have: %s)' % (', '.join(bad), ', '.join(SCENES)))
    cols = [int(v) for v in a.trail_cols.split(',') if v]
    out = a.out or os.path.join(a.capdir, 'metrics')
    os.makedirs(out, exist_ok=True)
    vids = recordings_in(a.capdir, scenes)
    if not vids:
        ap.error('no recordings of %s in %s' % (', '.join(scenes), a.capdir))
    _np(), _pil()  # before any extraction
    ffmpeg, ffprobe = find_tool('ffmpeg', a.ffmpeg), find_tool('ffprobe', a.ffprobe)
    history = [history_source(h) for h in a.history or ()]
    results, frames = analyse_recordings(vids, os.path.join(out, 'frames'), a.hold_ms, cols, ffmpeg, ffprobe)
    if 'rec_glide' in scenes:  # the stills of the glide scene: the strip after 'hello world'
        Image, _ = _pil()
        for still in STILLS:
            for kb in KBS:
                for th in THEMES:
                    path = os.path.join(a.capdir, '%s__%s__%s.png' % (still, kb, th))
                    if os.path.exists(path):
                        with Image.open(path) as im:
                            fr = Frames([0.0], images=[im.convert('RGB')], name=os.path.basename(path))
                        results.setdefault(still, {})[(kb, th)] = {'slots': strip_slots(fr.rgb(0), fr.luma(0))}
        for still in EMOJI_STILLS:
            for kb in KBS:
                for th in THEMES:
                    path = os.path.join(a.capdir, '%s__%s__%s.png' % (still, kb, th))
                    if os.path.exists(path):
                        with Image.open(path) as im:
                            rgb = _np().asarray(im.convert('RGB'), dtype=_np().int16)
                        results.setdefault(still, {})[(kb, th)] = {'emoji_runs': [r for r in (still_emoji(rgb),) if r]}
        for still in EDGE_STILLS:
            for kb in KBS:
                for th in THEMES:
                    path = os.path.join(a.capdir, '%s__%s__%s.png' % (still, kb, th))
                    if os.path.exists(path):
                        with Image.open(path) as im:
                            luma = _np().asarray(im.convert('L'), dtype=float)
                        results.setdefault(still, {})[(kb, th)] = onehanded_faces(luma)
        stills = {}
        for still in PANEL_STILLS:
            for kb in KBS:
                for th in THEMES:
                    path = os.path.join(a.capdir, '%s__%s__%s.png' % (still, kb, th))
                    if os.path.exists(path):
                        with Image.open(path) as im:
                            stills[(still, kb, th)] = im.convert('RGB')
        results.update(panel_stills(stills))
    order = [(kb, th) for th in THEMES for kb in KBS]
    if 'rec_typing' in results:
        rows = [('%s %s' % k, frames[('rec_typing',) + k], results['rec_typing'][k]['first_bubble_s'])
                for k in order if k in results['rec_typing']]
        typing_sheet(rows, os.path.join(out, 'typing_first_word.png'))
    if 'rec_glide' in results:
        rows = [('%s %s' % k, frames[('rec_glide',) + k], results['rec_glide'][k]['live_states'])
                for k in order if k in results['rec_glide']]
        live_words_sheet(rows, os.path.join(out, 'glide_live_words.png'))
    data = dict(_json_ready(results), verdicts=verdicts(results), hold_ms=a.hold_ms, geometry=GEOM,
                commit_lag=commit_lag_summary(results))
    text = report(results)

    def write():
        with open(os.path.join(out, 'metrics.json'), 'w') as f:
            json.dump(data, f, indent=1, default=list)
        with open(os.path.join(out, 'metrics.txt'), 'w') as f:
            f.write(text + '\n')
    write()  # this round's results first: an earlier round that fails must not lose them
    if history:
        rounds, skipped = history_rounds(history, a.hold_ms, cols, ffmpeg, ffprobe)
        rounds.append((round_label(a.capdir), results))
        plines, precs = pooled_verdicts(rounds)
        plines = ['round %s skipped: %s' % s_ for s_ in skipped] + plines
        data['pooled'] = precs
        data['pooled_verdicts'] = plines
        data['pooled_skipped'] = [{'round': l, 'error': e} for l, e in skipped]
        text += ('\n\nPooled over rounds (noisy gates; a Gboard-variable gate moves on Gboard itself by more than its '
                 'tolerance):\n' + '\n'.join(plines))
        write()
    print(json.dumps(data, indent=1, default=list) if a.json else text)
    return 0


def history_rounds(history, hold_ms, cols, ffmpeg, ffprobe):
    """The results of --history's rounds ((label, kind, path), history_source): ([(label, results)], skipped),
    skipped listing (label, error) for each round that could not be read (an mp4 ffmpeg cannot decode, a
    frames folder without frames), reported on stderr; the other rounds still pool."""
    rounds, skipped = [], []
    for label, kind, path in history:
        try:
            if kind == 'capdir':
                hv = recordings_in(path, HISTORY_SCENES)
                hres, _ = analyse_recordings(hv, os.path.join(path, 'metrics', 'frames'), hold_ms, cols, ffmpeg, ffprobe)
            else:
                hres = analyse_frame_dirs(path, HISTORY_SCENES, hold_ms, cols)
        except (subprocess.CalledProcessError, OSError, ValueError) as e:
            msg = '%s: %s' % (type(e).__name__, str(e).strip().splitlines()[0] if str(e).strip() else '')
            print('round %s skipped: %s' % (label, msg), file=sys.stderr)
            skipped.append((label, msg))
            continue
        rounds.append((label, hres))
    return rounds, skipped


if __name__ == '__main__':
    sys.exit(main())
