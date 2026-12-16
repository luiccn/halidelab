#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "$0")" && pwd)"
ROOT_DIR="$(cd "$SCRIPT_DIR/.." && pwd)"
BIN_PATH="$SCRIPT_DIR/build/halidelab_parity_test"

mkdir -p "$SCRIPT_DIR/build"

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
  "$SCRIPT_DIR/Tests/ParityTest.swift" \
  -o "$BIN_PATH"

cd "$ROOT_DIR"
if [[ "${1:-}" == "--generate" ]]; then
  "$BIN_PATH" --generate "$ROOT_DIR/shared/golden_parity.json"
else
  "$BIN_PATH" "$ROOT_DIR/shared/golden_parity.json"
fi
