# Clipboard tile font

`instance_tile_font.py` builds `app/src/main/res/font/frog_sans_tile.ttf` (Frog Tile Sans), the
clipboard panel's clip text (tips and the My Mac page keep Frog Sans Book), from the same pinned Google
Sans Flex variable font as the key fonts (google/fonts, `ofl/googlesansflex`, SIL Open Font
License 1.1, no Reserved Font Name; licence in `app/src/main/assets/licenses/GoogleSansFlex-OFL.txt`).

```
pip install fonttools pillow numpy scipy uharfbuzz
python3 tools/tile_font/instance_tile_font.py build 'GoogleSansFlex[ROND,opsz,slnt,wdth,wght].ttf'
python3 tools/tile_font/instance_tile_font.py check 'GoogleSansFlex[ROND,opsz,slnt,wdth,wght].ttf' CAPTURES
python3 tools/tile_font/instance_tile_font.py fit 'GoogleSansFlex[ROND,opsz,slnt,wdth,wght].ttf' CAPTURES
python3 tools/tile_font/instance_tile_font.py pairs app/src/main/res/font/frog_sans_book.ttf app/src/main/res/font/frog_sans_tile.ttf
```

A rebuild is byte-for-byte identical to the checked-in file. `CAPTURES` holds
`clipboard__<gboard|frog>__<light|dark>.png` at 1080 px (3 px = 1 dp), the Frog ones drawn with
`frog_sans_book.ttf` (the r07c captures).

| File | Family | Base location (wght / wdth / opsz) | Size | Draws |
| --- | --- | --- | --- | --- |
| `frog_sans_tile.ttf` | Frog Tile Sans | 325 / 86 / 15, per-glyph changes | 111,488 bytes | the clipboard panel's clip text |

Why: Gboard's tile text (Google Sans Text) is not one Flex location. Drawn at Frog's 14.8 sp (44.4 px)
in Frog Sans Book, the demo clips' words were up to 3 px and 5 % ink off Gboard's, and no size,
letter spacing or word spacing brought them under 2.4 px. Against Gboard at this size:

- capitals and figures stand 2 px lower: 0.94 high about the baseline, at wght 365 to keep their ink;
- ascenders (b d f h k l) stand 1 px higher (+45 units above 1150), 't' 1 px lower;
- descenders (g j p q y) end 1 px higher ('g' half a px);
- 'm' is 2-3 px narrower (wdth 78) and '4' 2 px narrower (wght 385, wdth 70);
- the word space is about 1 px wider, and a few glyphs sit up to a pixel left or right: side
  bearings fitted on every glyph's ink edges (bounded ridge least squares, quarter-pixel steps).

The fit sees only the three demo clips, so its side bearings are bounded: none ends more than half
a pixel closer to its ink than the book face's (its shape changes included) or more than a pixel
further, so no pair of glyphs sits more than a pixel tighter than in the book face. `pairs` checks
every ordered pair of letters, figures and common punctuation (5,756 with ink on a shared scanline),
shaped with kerning: none touches or comes under half a pixel apart that did not in the book face;
'Yj' comes closest to that (1.5 px apart in the book face, 1.0 px here). Sentences outside the demo
clips set 0.0 % to 1.0 % wider than in the book face.

The full table is `GLYPHS` in the script. The font keeps the book's vertical metrics, so line heights
and the panel's card heights do not move; ClipPanel draws a clip's text 1 px higher
(`ClipPanelModel.CLIP_TEXT_RAISE_DP`), where Gboard's baselines are.

`fit` predicts geometrically and differentially (from each captured Frog glyph, a box moves by the
change of its outline bounds at 44.4 px, later glyphs by the change of the advances, and the ink
scales with the outline area), but the device places glyphs on whole pixels, so its fit was then
checked and corrected on the emulator: 'c' keeps the book's shape (fit's wdth 98 inked 1.5-2 px wide),
and 'M', 'g', 't', '5' and '/' were respaced a quarter to three quarters of a pixel, within the same
bounds. Word ink boxes against Gboard's r07c capture, measured on the 360 dp emulator (dL dT dR dB in
px, ink; the per-word table is in the commit that made this table):

| | Frog Sans Book (r07c), max | Frog Tile Sans (r8 device capture), max |
| --- | --- | --- |
| light | 3 px ('https://example.com', '5pm', 'room' right edge), 4.9 % ('Call') | 1 px, 2.7 % ('back') |
| dark | 2 px, 5.0 % ('Call') | 1 px, 2.4 % ('/docs') |

A device with Google Sans Text uses that instead (`clipTileFace`).
