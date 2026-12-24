#!/usr/bin/env bash
set -euo pipefail

echo "=== Wrist BlackBox v1.0.0 Release Bundle Builder ==="

for var in WBB_KEYSTORE_PATH WBB_KEYSTORE_PASSWORD WBB_KEY_ALIAS WBB_KEY_PASSWORD; do
  if [[ -z "${!var:-}" ]]; then
    echo "ERROR: Missing required environment variable: $var"
    exit 1
  fi
done

if [[ ! -f "$WBB_KEYSTORE_PATH" ]]; then
  echo "ERROR: Keystore not found at $WBB_KEYSTORE_PATH"
  exit 1
fi

echo "[1/3] Running core unit tests..."
./gradlew :core:test --no-daemon

echo "[2/3] Building signed Wear OS release AAB..."
./gradlew :wear:bundleRelease --no-daemon

echo "[3/3] Building signed Mobile release AAB..."
./gradlew :mobile:bundleRelease --no-daemon

echo "=== Build Complete ==="
echo "Wear AAB:   wear/build/outputs/bundle/release/wear-release.aab"
echo "Mobile AAB: mobile/build/outputs/bundle/release/mobile-release.aab"
