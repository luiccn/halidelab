#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "$0")" && pwd)"
BUILD_DIR="$SCRIPT_DIR/build"
APP_BUNDLE="$BUILD_DIR/HalideLab.app"
CONTENTS="$APP_BUNDLE/Contents"

rm -rf "$APP_BUNDLE"
mkdir -p "$CONTENTS/MacOS" "$CONTENTS/Resources"

echo "Compiling HalideLab macOS (arm64, SwiftUI + Metal GPU + CoreImage RAW)..."
swiftc -O -swift-version 5 \
  -parse-as-library \
  -framework SwiftUI \
  -framework AppKit \
  -framework Metal \
  -framework CoreImage \
  -framework CoreGraphics \
  -framework ImageIO \
  -framework UniformTypeIdentifiers \
  "$SCRIPT_DIR/Sources/FilmModels.swift" \
  "$SCRIPT_DIR/Sources/SilverHalideEngine.swift" \
  "$SCRIPT_DIR/Sources/MetalHalideEngine.swift" \
  "$SCRIPT_DIR/Sources/DarkroomViewModel.swift" \
  "$SCRIPT_DIR/Sources/ContentView.swift" \
  "$SCRIPT_DIR/Sources/HalideLabApp.swift" \
  -o "$CONTENTS/MacOS/HalideLab"

cp "$SCRIPT_DIR/Info.plist" "$CONTENTS/Info.plist"
cp "$SCRIPT_DIR/../shared/film_stocks.json" "$CONTENTS/Resources/film_stocks.json"

# Generate darkroom aperture AppIcon.icns directly (native macOS ic10 PNG-in-ICNS container)
swift - "$CONTENTS/Resources/AppIcon.icns" <<'SWIFT_ICON'
import Foundation
import CoreGraphics
import ImageIO
import UniformTypeIdentifiers

let outUrl = URL(fileURLWithPath: CommandLine.arguments[1])
let sz = 1024
let cs = CGColorSpace(name: CGColorSpace.sRGB)!
let ctx = CGContext(data: nil, width: sz, height: sz, bitsPerComponent: 8, bytesPerRow: sz * 4, space: cs, bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue)!
let f = CGFloat(sz)

let bgRect = CGRect(x: f * 0.06, y: f * 0.06, width: f * 0.88, height: f * 0.88)
let bgPath = CGPath(roundedRect: bgRect, cornerWidth: f * 0.20, cornerHeight: f * 0.20, transform: nil)
ctx.addPath(bgPath)
ctx.setFillColor(red: 0.04, green: 0.04, blue: 0.05, alpha: 1.0)
ctx.fillPath()

ctx.setStrokeColor(red: 0.85, green: 0.27, blue: 0.24, alpha: 1.0)
ctx.setLineWidth(f * 0.045)
ctx.strokeEllipse(in: CGRect(x: f * 0.19, y: f * 0.19, width: f * 0.62, height: f * 0.62))

ctx.setStrokeColor(red: 0.92, green: 0.54, blue: 0.24, alpha: 1.0)
ctx.setLineWidth(f * 0.055)
ctx.strokeEllipse(in: CGRect(x: f * 0.30, y: f * 0.30, width: f * 0.40, height: f * 0.40))

let cx = f * 0.5, cy = f * 0.5, r = f * 0.13
let hex = CGMutablePath()
for i in 0..<6 {
  let a = CGFloat(i) * .pi / 3.0 - .pi / 2.0
  let pt = CGPoint(x: cx + cos(a) * r, y: cy + sin(a) * r)
  if i == 0 { hex.move(to: pt) } else { hex.addLine(to: pt) }
}
hex.closeSubpath()
ctx.addPath(hex)
ctx.setFillColor(red: 0.95, green: 0.93, blue: 0.89, alpha: 1.0)
ctx.fillPath()

let cg = ctx.makeImage()!
let pngData = NSMutableData()
let dest = CGImageDestinationCreateWithData(pngData as CFMutableData, UTType.png.identifier as CFString, 1, nil)!
CGImageDestinationAddImage(dest, cg, nil)
CGImageDestinationFinalize(dest)

let chunkLen = UInt32(8 + pngData.length).bigEndian
let totalLen = UInt32(8 + 8 + pngData.length).bigEndian
var icns = Data("icns".utf8)
icns.append(Data(bytes: [totalLen], count: 4))
icns.append(Data("ic10".utf8))
icns.append(Data(bytes: [chunkLen], count: 4))
icns.append(pngData as Data)
try icns.write(to: outUrl)
SWIFT_ICON

codesign --force --deep --sign - "$APP_BUNDLE" >/dev/null 2>&1 || true

echo "Built $APP_BUNDLE successfully!"
