#!/usr/bin/env bash
# Sign a release APK locally (Linux / macOS / WSL).
#
# Why this exists: the release signing key lives ONLY on the maintainer's machine.
# CI builds `app-release-unsigned.apk`; you sign it here and upload the signed APK
# (plus SHA256SUMS.txt) to a GitHub Release.
#
# Usage:
#   ./tools/sign-release.sh \
#       --apk OpenGBox-app/app/build/outputs/apk/release/app-release-unsigned.apk \
#       --keystore ~/keys/opengbox-release.jks --alias opengbox \
#       [--out-dir dist] [--sdk-root "$ANDROID_SDK_ROOT"]
#
# Passwords are read from the terminal (no echo) unless exported:
#   OPENGBOX_STORE_PASSWORD / OPENGBOX_KEY_PASSWORD
set -euo pipefail

APK=""
KEYSTORE=""
ALIAS=""
OUT_DIR=""
SDK_ROOT="${ANDROID_SDK_ROOT:-${ANDROID_HOME:-}}"

while [ $# -gt 0 ]; do
  case "$1" in
    --apk) APK="$2"; shift 2 ;;
    --keystore) KEYSTORE="$2"; shift 2 ;;
    --alias) ALIAS="$2"; shift 2 ;;
    --out-dir) OUT_DIR="$2"; shift 2 ;;
    --sdk-root) SDK_ROOT="$2"; shift 2 ;;
    -h|--help) sed -n '2,20p' "$0"; exit 0 ;;
    *) echo "unknown argument: $1" >&2; exit 2 ;;
  esac
done

die() { echo "ERROR: $*" >&2; exit 1; }

[ -n "$APK" ] || die "--apk is required"
[ -n "$KEYSTORE" ] || die "--keystore is required"
[ -n "$ALIAS" ] || die "--alias is required"
[ -f "$APK" ] || die "APK not found: $APK"
[ -f "$KEYSTORE" ] || die "keystore not found: $KEYSTORE"

if [ -z "$OUT_DIR" ]; then OUT_DIR="$(dirname "$APK")/signed"; fi
mkdir -p "$OUT_DIR"

if [ -z "$SDK_ROOT" ]; then
  for c in "$HOME/Android/Sdk" "$HOME/Library/Android/sdk" /usr/local/lib/android/sdk; do
    [ -d "$c" ] && SDK_ROOT="$c" && break
  done
fi
[ -n "$SDK_ROOT" ] || die "Android SDK not found; pass --sdk-root or set ANDROID_SDK_ROOT"

BUILD_TOOLS="$(ls -1d "$SDK_ROOT"/build-tools/* 2>/dev/null | sort -V | tail -n1)"
[ -n "$BUILD_TOOLS" ] || die "no build-tools under $SDK_ROOT"
APKSIGNER="$BUILD_TOOLS/apksigner"
[ -x "$APKSIGNER" ] || die "apksigner not found in $BUILD_TOOLS"

BASE="$(basename "$APK" .apk)"; BASE="${BASE//-unsigned/}"
SIGNED="$OUT_DIR/${BASE}-signed.apk"
rm -f "$SIGNED"

STORE_PASS="${OPENGBOX_STORE_PASSWORD:-}"
KEY_PASS="${OPENGBOX_KEY_PASSWORD:-}"
if [ -z "$STORE_PASS" ]; then
  read -r -s -p "Keystore password: " STORE_PASS; echo
fi
[ -n "$KEY_PASS" ] || KEY_PASS="$STORE_PASS"

# passwords via temp files (command-line args are visible in `ps`)
PASS_DIR="$(mktemp -d)"; trap 'rm -rf "$PASS_DIR"' EXIT
printf '%s' "$STORE_PASS" > "$PASS_DIR/store"
printf '%s' "$KEY_PASS" > "$PASS_DIR/key"

echo "apksigner : $APKSIGNER"
"$APKSIGNER" sign \
  --ks "$KEYSTORE" --ks-key-alias "$ALIAS" \
  --ks-pass "file:$PASS_DIR/store" --key-pass "file:$PASS_DIR/key" \
  --out "$SIGNED" "$APK"

echo
echo "verifying signature ..."
"$APKSIGNER" verify --print-certs "$SIGNED"

# checksum file (name only, so users can `cd` into the folder and run sha256sum -c)
NAME="$(basename "$SIGNED")"
if command -v sha256sum >/dev/null 2>&1; then
  ( cd "$OUT_DIR" && sha256sum "$NAME" > SHA256SUMS.txt )
else
  ( cd "$OUT_DIR" && shasum -a 256 "$NAME" > SHA256SUMS.txt )
fi

echo
echo "signed APK : $SIGNED ($(du -h "$SIGNED" | cut -f1))"
echo "checksums  : $OUT_DIR/SHA256SUMS.txt"
echo
echo "upload to GitHub Release:"
echo "  gh release upload <tag> \"$SIGNED\" \"$OUT_DIR/SHA256SUMS.txt\" --clobber"
echo
echo "reminder: keep the keystore and its password backed up offline."
