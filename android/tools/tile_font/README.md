# Clipboard tile font

`instance_tile_font.py` builds `app/src/main/res/font/frog_sans_tile.ttf` (Frog Tile Sans), the
clipboard panel's tile text (clips and tips, also on the My Mac page), from the same pinned Google
Sans Flex variable font as the key fonts (google/fonts, `ofl/googlesansflex`, SIL Open Font
License 1.1, no Reserved Font Name; licence in `app/src/main/assets/licenses/GoogleSansFlex-OFL.txt`).

```
pip install fonttools pillow numpy
python3 tools/tile_font/instance_tile_font.py build 'GoogleSansFlex[ROND,opsz,slnt,wdth,wght].ttf'
python3 tools/tile_font/instance_tile_font.py check 'GoogleSansFlex[ROND,opsz,slnt,wdth,wght].ttf' CAPTURES
python3 tools/tile_font/instance_tile_font.py fit 'GoogleSansFlex[ROND,opsz,slnt,wdth,wght].ttf' CAPTURES
```

A rebuild is byte-for-byte identical to the checked-in file. `CAPTURES` holds
`clipboard__<gboard|frog>__<light|dark>.png` at 1080 px (3 px = 1 dp), the Frog ones drawn with
`frog_sans_book.ttf` (the r07c captures).

| File | Family | Base location (wght / wdth / opsz) | Size | Draws |
| --- | --- | --- | --- | --- |
| `frog_sans_tile.ttf` | Frog Tile Sans | 325 / 86 / 15, per-glyph changes | 111,488 bytes | clipboard tile text |

Why: Gboard's tile text (Google Sans Text) is not one Flex location. Drawn at Frog's 14.8 sp (44.4 px)
in Frog Sans Book, the demo clips' words were up to 3 px and 5 % ink off Gboard's, and no size,
letter spacing or word spacing brought them under 2.4 px. Against Gboard at this size:

- capitals and figures stand 2 px lower: 0.94 high about the baseline, at wght 365 to keep their ink;
- ascenders (b d f h k l) stand 1 px higher (+45 units above 1150), 't' 1 px lower;
- descenders (g j p q y) end 1 px higher ('g' half a px);
- 'm' is 2-3 px narrower (wdth 78) and '4' 2 px narrower (wght 385, wdth 70);
- the word space is about 1 px wider, and a few glyphs sit up to 1.5 px left or right: side
  bearings fitted on every glyph's ink edges (ridge least squares, quarter-pixel steps).

The full table is `GLYPHS` in the script. The font keeps the book's vertical metrics, so line heights
and the panel's card heights do not move; ClipPanel draws a clip's text 1 px higher
(`ClipPanelModel.CLIP_TEXT_RAISE_DP`), where Gboard's baselines are.

Prediction is geometric and differential: from each captured Frog glyph, a box moves by the change
of its outline bounds at 44.4 px, later glyphs by the change of the advances, and the ink scales with
the outline area. `check` on r07c, word ink boxes against Gboard (dL dT dR dB in px, ink):

| | before, max | after (predicted), max |
| --- | --- | --- |
| light | 3 px ('https://example.com', '5pm', 'room' right edge), 5.1 % ('Call') | 1.1 px ('room' right edge), 2.0 % |
| dark | 2 px, 5.0 % ('Call') | 1.0 px, 2.4 % ('4') |

A device with Google Sans Text uses that instead (`clipTileFace`).
