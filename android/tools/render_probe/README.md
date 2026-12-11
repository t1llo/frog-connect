# Render probe

Checks glyph moves in the key labels without a device. `RenderProbeTest.kt` draws `KeyboardView`
scenes (docked, one-handed and floating; letters, shift, URL, symbols and pad pages; light and dark)
with Robolectric's native graphics at 1080 px and 480 dpi, which matched device captures pixel for
pixel. `glyph_moves.py` then compares two runs and reports, per changed region, the whole-pixel
move and whether it is exact.

It is not part of the build or of CI: Robolectric and its Android runtime are a large download that
the unit tests do not otherwise need. `render.sh` adds Robolectric (`robolectric.patch`) and the
probe for one run and takes both out again.

## Use

From `android/`, with `JAVA_HOME` and `ANDROID_HOME` set as for the build:

```sh
# render the base commit (a separate worktree is simplest), then the change
tools/render_probe/render.sh /tmp/render-base      # on the base commit
tools/render_probe/render.sh /tmp/render-head      # on the change
python3 tools/render_probe/glyph_moves.py /tmp/render-base /tmp/render-head
python3 tools/render_probe/glyph_moves.py /tmp/render-base /tmp/render-head panel_floating
```

On the r17c captures the docked keyboard's top is at y 1671 and the strip's at y 1515 (rest_password).

A label change is right when each glyph it means to move shows its intended move as `EXACT`,
and every other scene and theme prints `identical`. The coordinates are those of the rendered
view, not the screen: add the keyboard's top (and, one-handed or floating, its left) to compare
with a device capture.

Add a scene by adding a `render(...)` line to `RenderProbeTest.scenes`; `renderStrip(...)` draws the
suggestion strip (`Strip`) alone instead, as wide as the keyboard it sits on (the `*strip_password`
scenes: the password field's number row docked, one-handed and floating, and docked with the "2" held
down; `strip_toolbar` is the idle bar).

With `PROBE_CAPS` set to a capture folder (`PROBE_CAPS=<captures>/r17c tools/render_probe/render.sh OUT`),
the run also writes `row3_vector2.txt`: symbols page 2's third-row ?123 "2" as drawn, against Frog's own
vector 2 (VectorDigits) searched over size, x scale, outline and centre in its place, each scored against
Gboard's `symbols2__gboard__<theme>.png` (IoU at 60 and 100, ink, ink box; C141b).

`RenderProbeTest.panels` also draws the emoji panel (`emoji_panel`), the emoji search (`emoji_search`)
and the Theme page (`theme_page`, the Compose screen in a bare activity), with the bundled faces, as
on a device without Google Sans Text. `text_edges.py` prints the left ink edges of the text r18 fitted
there (the section label, the pill's "Search" hint, the bar's ABC, "Search emoji" and "Theme") against
Gboard's device edges, and the right ink edge of the label, the hint and the title, and exits non-zero
when one is further off than its fit allows:

```sh
python3 tools/render_probe/text_edges.py /tmp/render-head
```

The run also fails if a one-handed key's edge column is not anti-aliased, or a docked one is
(`checkFillEdges`, C130 r20: one-handed faces are painted at fractional edges, docked ones on whole pixels).
It also fails if a floating corner hint's ink is more than 6 % off Gboard's r20c panel_floating, or its
box off Gboard's rows 1594-1608/1609 (`checkFloatingHints`, R21-05b), and `rowOneTopOverTheStrip`
draws the service's stack (the strip over a body holding the key view and a panel, with
`allowKeysToPaintAbove`): floating and one-handed, row 1's anti-aliased top must cover part of the
strip's last pixel row, docked none, no other strip row may change and an open panel must not reach
the strip (C130 r21, `stack_*` PNGs and `row1_top.txt`).

The `fresh_*` scenes draw the process's first input view (`setFirstInputView(true)`), whose docked
bottom-row ?123 is smaller in both themes; every other area and page keeps its labels. The run fails if
`refit_to_fresh` or `refit_to_normal` (a laid-out keyboard whose first-input-view flag changes) is not
byte-identical to `fresh_rest_text` or `rest_text`: a flag change must refit the labels.
