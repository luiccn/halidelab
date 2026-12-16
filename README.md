# HalideLab

**Physics-based silver halide film camera & darkroom for Android** (Kotlin · Jetpack Compose · Camera2 RAW DNG).

Starts from linear 12/14-bit RAW negatives (`DNG`) and simulates the optical and chemical physics of analog film on-device: spectral emulsion sensitivity, remjet-less red/amber halation backscatter, 3-population silver halide crystal development, Eberhard edge micro-contrast, Hurter & Driffield (H&D) sensitometric characteristic curves, and virtual film scanning.

> **[Explore the Interactive Physics Engine Guide](https://luiccn.github.io/halidelab/)** · **[Real Fujifilm X-T4 RAW 10-Film Showcase](https://luiccn.github.io/halidelab/#showcase)** — live browser simulator, side-by-side split-wipe comparator, remjet-less halation diagram, H&D curve plotter, and grain microscope.

---

## Features

- **10 Physically Modeled Film Stocks** across 4 emulsion families:
  - **Cinema (No Remjet):** `Liminal 640T` (3200K tungsten + crimson halation), `Impossible 640T` (pushed +1.5 high-halation tungsten)
  - **Color Negative:** `Kodak Portra 400` (fine T-grain, wide pastel portrait latitude), `Kodak Gold 200` (warm sunlit honey-amber), `Fuji Superia 400` (4th cyan-green layer)
  - **Slide Reversal (E-6):** `Fujichrome Velvia 50` (ISO 50 hyper-chroma landscape slide), `Ektachrome E100` (crisp cool-neutral slide)
  - **Black & White Silver Gelatin:** `Kodak Tri-X 400` (gritty cubic grain + warm fiber tone), `Ilford HP5 Plus` (wide-latitude documentary silver), `Technoir BW` (ISO 800 selenium-cooled cinema monochrome)
- **Native Camera2 RAW (DNG) Capture & Multi-Lens Zoom:**
  - Discovers rear logical multi-cameras & physical sub-lenses (`0.6×` ultrawide, `1×` main, `2×`, `3.2×` telephoto, `5×`) with 35mm-equivalent focal lengths, pinch-to-zoom, tap-to-focus & spot metering, long-press AE/AF lock, Auto EV wheel, and Manual ISO + Shutter Speed.
- **Bring Your Own Negatives & Light Table:**
  - Import `.dng` / RAW or standard photographs from Photos/Files; built-in 14-bit HDR synthetic neon street test negative (`TEST RAW`).
  - Keep originals alongside developed photographs, press-and-hold to compare linear RAW vs. developed film.
- **Background Darkroom Queue:**
  - Keep shooting while frames progressively develop strip-by-strip; tap a developing frame for **Fast Develop**, check ETA, pause/resume queue, and resume automatically across app restarts.
- **Interactive Grain Microscope (`4×`–`24×`):**
  - Explore simulated silver halide crystals & CMY dye clouds up close across highlights, midtones, and shadows with live Zone / grain diameter (`μm`) / density telemetry and dye-layer channel inspection.
- **Non-Destructive Editing & Pro Exports:**
  - Edit exposure EV, film stock, scan density, contrast, warmth, tint, halation, and grain—re-develop in place or **Develop New Copy**.
  - Export full-resolution **JPEG**, **Share**, uncompressed **32-bit IEEE 754 float TIFF**, or untouched **original RAW (.dng)**.

## Building

### Android App
Requires **JDK 17** and **Android SDK Platform 36** (`minSdk = 29`).

```bash
./gradlew assembleDebug testDebugUnitTest
```

Install onto a connected Android device via ADB:

```bash
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

### macOS Native App (Fujifilm `.RAF` / `.DNG` Darkroom)
Native SwiftUI + CoreImage (`CIRAWFilter`) desktop app in [`macos/`](./macos) supporting drag-and-drop Fujifilm X-Trans `.RAF`, `.DNG`, `.ARW`, `.CR3`, and `.NEF` files with live Split-Wipe comparison, Grain Microscope, full-resolution JPEG / 32-bit float TIFF export, and batch processing.

Requires macOS 14+ with Xcode Command Line Tools (`swiftc`):

```bash
./macos/build_app.sh
open macos/build/HalideLab.app
```

---

## Single Source of Truth & Cross-Platform Parity

All 10 calibrated film stocks are defined once in [`shared/film_stocks.json`](./shared/film_stocks.json) and consumed directly by all three targets:

- **Android (Kotlin):** Bundled directly into APK assets via Gradle `sourceSets.main.assets` and loaded by `FilmStockCatalog`.
- **macOS (Swift):** Copied into `HalideLab.app/Contents/Resources/film_stocks.json` by `macos/build_app.sh` and loaded by `FilmStock`.
- **Web Simulator (GitHub Pages):** Loaded dynamically from [`docs/film_stocks.json`](./docs/film_stocks.json).

To guarantee the Kotlin and Swift physics engines never drift, [`shared/golden_parity.json`](./shared/golden_parity.json) stores deterministic linear-float and 8-bit sRGB outputs across all 10 film stocks and 8 exposure/color/slider test vectors (240 channels). Verify everything in one command:

```bash
./scripts/verify_sync.sh
```

To regenerate golden vectors after intentionally changing a film stock or curve formula:

```bash
cp shared/film_stocks.json docs/film_stocks.json
./macos/run_parity_test.sh --generate
./scripts/verify_sync.sh
```
