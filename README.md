# Scope Viewer

See what is really in your photo. Scope Viewer shows the video-style scopes that editors and colorists use: **Histogram, Vectorscope, Waveform, RGB Parade and RGB Waveform**.

It runs on a **PC** (a single web page) and on **Android** (an app). Everything is processed on your own device; photos are never uploaded.

![Scope Viewer on PC](docs/images/pc-overview.png)

## Quick start

### PC
1. Download this project (green **Code** button → **Download ZIP**) and unzip it.
2. Open the **PC App** folder.
3. Double-click **Scope Viewer.html**. It opens in your browser (Chrome or Edge recommended).
4. Drag in a photo.

No installation and no internet connection needed.

### Android (Android 10 or newer)
1. Copy **Android App/Scope Viewer.apk** to your phone.
2. Tap it and allow "Install unknown apps" if asked.
3. Open **Scope Viewer** and tap **Open photo**, or use **Share → Scope Viewer** from your gallery.

The included APK is signed with a debug key. It is meant for personal installation, not for the Play Store.

## What the scopes tell you

| Scope | Answers |
|---|---|
| Histogram | How much of the photo is dark, mid or bright? Is anything clipped? |
| Vectorscope | Which colours are present and how strong are they? Are skin tones on the skin-tone line? |
| Waveform | How bright is each part of the picture, from left to right? |
| RGB Parade | Are red, green and blue balanced? Is there a colour cast? |
| RGB Waveform | The same three channels laid on top of each other. |

![Vectorscope](docs/images/pc-vectorscope.png)

## Features

**Both PC and Android**
- Pixel inspector, image information, EXIF data and statistics
- A/B comparison of two photos (overlay, difference, difference overlay)
- Zebra, false colour, composition guides, rotate and flip
- Qualifier: pick a pixel and see where it lands on every scope
- **Colour** menu: read the photo as sRGB or Display P3
- **Luma** menu: Rec.709, Rec.601, Rec.2020 or P3 brightness weights
- **Grid** and **Trace** brightness sliders (25–300%): the fixed lines and targets, and what is drawn from your photo
- Scope colour themes, layouts, saved presets and PNG export

**Android only:** Share-to-open and 2× vectorscope zoom.

**PC only:** keyboard shortcuts and CSV export of the histogram.

## Keyboard shortcuts (PC)

Press **?** in the app for the full list.

| Key | Action |
|---|---|
| N | New image |
| B / D | Compare two images / change compare mode |
| T / V | Change app theme / scope background |
| W | Change layout |
| L, M, P | Histogram: log scale, luma, parade |
| Z, I, U | Histogram: zones, percentiles, cumulative curve |
| S / X | Histogram: snapshot / export CSV |
| F | Waveform false colour |
| K | Vectorscope gamut outline |
| O, E, G | Preview: false colour, zebra, guides |
| R, H, J | Preview: rotate, flip horizontally, flip vertically |
| Q / C | Qualifier / clear markers |
| 1–5 | Load a preset slot |
| Mouse wheel, drag, double-click | Zoom, move, reset a scope |
| Esc | Close windows and reset zoom |

## Folder guide

| Folder or file | What it is |
|---|---|
| `PC App/` | The PC version and its instructions |
| `Android App/` | The APK and install instructions |
| `Android App/source/` | Android source code (developers only) |
| `Sample Images/` | Test pictures you can try |
| `IMPROVEMENTS.md` | Known issues and ideas |

## For developers

- **PC:** all code is in `PC App/Scope Viewer.html`. Edit it and refresh the browser.
- **Android:** Kotlin and Jetpack Compose; the device needs OpenGL ES 3.1. Open `Android App/source` in Android Studio, or run:

```
cd "Android App/source"
./gradlew assembleRelease
```

The new APK is written to `app/build/outputs/apk/release/`.

## Privacy

Both versions work offline. No accounts, no tracking, no uploads.
