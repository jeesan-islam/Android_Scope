# PC version: things to fix or improve

Nothing here has been changed yet. All line numbers refer to `PC App/Scope Viewer.html`.

## High priority (wrong results)

| # | What you notice | Where | Suggested fix | Checked by |
|---|---|---|---|---|
| 1 | Choosing a broken or unsupported file leaves a blank page; only a refresh helps. | `loadImageFile`, line 4459 | On error, show the file picker again. | Tested |
| 2 | Compare → Overlay: image B's vectorscope is rotated 180°, so its colours appear on the opposite side. | `overlayScopeB`, line 5236 | Rotate by 180° before drawing, as `displayVectorscope` does. | Tested |
| 3 | Compare → Diff overlay: the vectorscope difference is rotated 180° too. | line 5574 | Same fix as 2. | Code review |
| 4 | Compare → Difference gives a wrong picture when A and B have different widths (for example, only part of the waveform is filled). Different pixel counts also count as "difference". | `buildOffscreensDiff`, line 5267 | Resample B to A's width and scale by pixel count, like `buildDiffFrames` in the Android app. | Tested |
| 12 | Shift+1–5 does not save a preset slot (Shift turns `1` into `!`), although the in-app help says it does. | Keyboard handler, line 7574 | Check `e.code` (`Digit1`–`Digit5`) instead of `e.key`. | Code review |

## Medium priority (readability)

| # | What you notice | Where | Suggested fix | Checked by |
|---|---|---|---|---|
| 5 | Waveform and Parade are very faint on photos with large flat areas (black background, sky). Same cause as the old vectorscope problem. | `buildWaveformOffscreen` (line 3418), `buildParadeOffscreen` (line 3679) and the other waveform builders | Use a logarithmic brightness scale with a minimum level. | Tested |

## Low priority (polish and upkeep)

| # | What you notice | Suggested fix | Checked by |
|---|---|---|---|
| 6 | In fullscreen, the small zoom badges sit on top of the Close button. | Move the badges. | Tested |
| 7 | The "Loaded …" message covers the top-right buttons for a few seconds. | Show it at the bottom of the window. | Tested |
| 8 | Pinned sample points are saved and can reappear on a different photo. | Clear pins when a new image is loaded. | Code review |
| 9 | The Android app has a 2× vectorscope zoom; the PC version does not. | Port it. | Code review |
| 10 | Very large photos keep a full copy in memory and build waveforms at full image width. A 24 MP test image loaded in about 2 s, so this is not urgent. | Limit the waveform width, as the Android app does. | Speed tested |
| 11 | The whole PC app is one file of about 8,000 lines with no automated tests. | Keep the single file for users, but build it from smaller source files and add tests for the scope maths. | Code review |

Suggested order: 1, 2 and 3, 4, then 5.
