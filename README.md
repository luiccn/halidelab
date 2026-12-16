# HalideLab

**Physics-based silver halide film camera & RAW darkroom for Android and macOS** (Kotlin · Jetpack Compose · Camera2 RAW DNG · SwiftUI · Metal GPU Compute · CoreImage RAW).

Starts from scene-referred 32-bit linear RAW negatives (`DNG`, Fujifilm `.RAF`, `.ARW`, `.CR3`, `.NEF`) and simulates the optical and chemical physics of analog film on-device: optical lens filters (`85B`, `Y8`, `O21`, `R25`, `G11`), spectral emulsion sensitivity, 3-pass exponential remjet-less halation backscatter, per-layer gelatin MTF optical diffusion, Eberhard edge micro-contrast, resolution-independent physical film-frame silver halide crystal grain (`Half-Frame`, `35mm`, `Medium Format 6×7`), chemical Push/Pull processing (`-1` to `+3` stops), datasheet-calibrated two-stage Negative H&D × RA-4/Silver Print & E-6 Slide sensitometry, and subtractive CMY optical-density DIR couplers.

> **[Explore the Interactive Physics Engine Guide](https://luiccn.github.io/halidelab/)** · **[Real Fujifilm X-T4 RAW 15-Film Showcase](https://luiccn.github.io/halidelab/#showcase)** — live browser simulator, side-by-side split-wipe comparator, remjet-less halation diagram, H&D curve plotter, and grain microscope.

---

## Features

- **15 Datasheet-Calibrated Film Stocks** across 4 emulsion families (defined once in [`shared/film_stocks.json`](./shared/film_stocks.json)):
  - **Cinema (ECN-2):** `Liminal 640T` (3200K tungsten + crimson halation), `Impossible 640T` (pushed +1.5 high-halation tungsten), `Kodak Vision3 250D` (5500K daylight cinema +5-stop latitude)
  - **Color Negative (C-41 · RA-4):** `Kodak Portra 400`, `Kodak Ektar 100` (PGI 25 ultra-fine), `Kodak Gold 200`, `Fuji Pro 400H` (4th cyan pastel layer), `Fuji Superia 400`
  - **Slide Reversal (E-6):** `Fujichrome Velvia 50` (ISO 50 hyper-chroma), `Ektachrome E100` (RMS 8 crisp neutral)
  - **Black & White Silver Gelatin:** `Kodak Double-X 5222` (cinema B&W), `Kodak Tri-X 400`, `Ilford HP5 Plus`, `Technoir BW` (ISO 800 selenium), `Ilford Delta 3200` (nocturnal tabular grain)
- **Android Camera2 RAW (DNG) + Live 60fps GPU Film Viewfinder:**
  - Real-time AGSL `RuntimeShader` film emulation right in the viewfinder (Android 13+) with `LIVE FILM` / `RAW VIEW` toggle, `3×3` / Golden Ratio grid, and accelerometer Electronic Horizon Spirit Level.
  - Logical multi-camera zoom & physical lens discovery (`0.6×`, `1×`, `2×`, `3.2×`, `5×`), tiled & strip Bayer DNG decoding with dual-illuminant `ColorMatrix1/2` interpolation, tap focus/metering, AE/AF lock, manual ISO + shutter.
  - Background darkroom queue, Grain Microscope (`4×`–`24×`), non-destructive Push/Pull, Optical Filters, Film Format, and JPEG / 32-bit float TIFF / untouched RAW exports.
- **macOS Native Metal GPU Darkroom (`HalideLab.app`):**
  - Apple Silicon **Metal GPU Compute Engine** (`5–8ms` per preview frame, real-time 120fps sliders) with automatic CPU fallback.
  - Drag-and-drop Fujifilm `.RAF`, `.DNG`, `.ARW`, `.CR3`, `.NEF` files or folders, per-negative `.halide.json` sidecar recipes, Live RGB Histogram, Highlight/Halation clipping overlay, `Fit/100%/200%` pan-zoom, Split-Wipe, Grain Microscope, keyboard shortcuts, and GPS-stripped EXIF + ICC-tagged **JPEG**, **16-bit sRGB TIFF**, and **32-bit Linear Float TIFF** single/batch exports.

---

## Building

### Android App
Requires **JDK 17** and **Android SDK Platform 36** (`minSdk = 29`).

```bash
./gradlew assembleDebug testDebugUnitTest
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

### macOS Native App (Metal GPU + CoreImage RAW)
Requires macOS 14+ with Xcode Command Line Tools (`swiftc`):

```bash
./macos/build_app.sh
open macos/build/HalideLab.app
```

---

## Single Source of Truth & Cross-Platform Parity

All 15 calibrated film stocks live in [`shared/film_stocks.json`](./shared/film_stocks.json) and feed **Android (Kotlin)**, **macOS (Swift + Metal GPU)**, and **GitHub Pages (JS)**.

[`shared/golden_parity.json`](./shared/golden_parity.json) locks the engines together across **15 stocks × 10 pixel vectors (450 channels)** plus **4 full `16×16` end-to-end HDR frames (3,072 channels)** covering 3-pass halation, gelatin MTF, Eberhard adjacency, physical format grain, push/pull, optical filters, and subtractive CMY DIR couplers — verified to **`< 5 × 10⁻⁷` linear float delta** and **0-diff 8-bit sRGB** across Kotlin JVM, Swift CPU, and Apple Silicon Metal GPU:

```bash
./scripts/verify_sync.sh
```

To regenerate golden vectors after intentionally updating a stock or curve:

```bash
cp shared/film_stocks.json docs/film_stocks.json
./macos/run_parity_test.sh --generate
./scripts/verify_sync.sh
```
