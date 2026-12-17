#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "$0")/.." && pwd)"
cd "$ROOT_DIR"

echo "================================================================"
echo " HalideLab Cross-Platform Sync & Golden Parity Verification"
echo "================================================================"

echo "[1/3] Checking shared/film_stocks.json <-> docs/film_stocks.json sync..."
if ! cmp -s "$ROOT_DIR/shared/film_stocks.json" "$ROOT_DIR/docs/film_stocks.json"; then
  echo "ERROR: docs/film_stocks.json is out of sync with shared/film_stocks.json!"
  echo "Run: cp shared/film_stocks.json docs/film_stocks.json"
  exit 1
fi
STOCK_COUNT=$(python3 -c 'import json; d=json.load(open("shared/film_stocks.json")); print(len(d["stocks"]))')
echo "OK: shared/film_stocks.json and docs/film_stocks.json are byte-identical ($STOCK_COUNT stocks)."

echo ""
echo "[2/3] Running macOS Swift Golden Parity Test..."
"$ROOT_DIR/macos/run_parity_test.sh"

echo ""
echo "[3/3] Running Android Kotlin & Web Engine Unit + Golden Parity Tests..."
if [[ -z "${JAVA_HOME:-}" && -d "/opt/homebrew/opt/openjdk@17/libexec/openjdk.jdk/Contents/Home" ]]; then
  export JAVA_HOME="/opt/homebrew/opt/openjdk@17/libexec/openjdk.jdk/Contents/Home"
fi
"$ROOT_DIR/gradlew" -p "$ROOT_DIR" :app:testDebugUnitTest :web-engine:jvmTest --rerun-tasks

echo ""
echo "================================================================"
echo " ALL CHECKS PASSED: Android + macOS + Web are in 100% parity!"
echo "================================================================"
