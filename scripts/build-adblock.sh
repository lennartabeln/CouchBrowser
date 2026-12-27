#!/usr/bin/env bash
# Builds the adblock-rust JNI library for Android TV ABIs and copies the .so
# files into app/src/main/jniLibs (which is gitignored and packaged by Gradle).
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"

if ! command -v cargo >/dev/null 2>&1; then
    if [ -x "$HOME/.cargo/bin/cargo" ]; then
        export PATH="$HOME/.cargo/bin:$PATH"
    else
        for toolchain_bin in "$HOME"/.rustup/toolchains/*/bin; do
            if [ -x "$toolchain_bin/cargo" ]; then
                export PATH="$toolchain_bin:$PATH"
                break
            fi
        done
    fi
fi
if ! command -v cargo-ndk >/dev/null 2>&1 && [ -d "$HOME/.cargo/bin" ]; then
    export PATH="$HOME/.cargo/bin:$PATH"
fi

NDK="${ANDROID_NDK_HOME:-${ANDROID_NDK_ROOT:-}}"
if [ -z "$NDK" ] && [ -f "$ROOT/local.properties" ]; then
    SDK_DIR="$(sed -n 's/^sdk\.dir=//p' "$ROOT/local.properties" | head -n 1)"
    if [ -n "$SDK_DIR" ] && [ -d "$SDK_DIR/ndk" ]; then
        NDK="$SDK_DIR/ndk/$(ls -1 "$SDK_DIR/ndk" | sort -V | tail -n 1)"
    fi
fi
if [ -z "$NDK" ]; then
    for base in "${ANDROID_HOME:-}" "${ANDROID_SDK_ROOT:-}" "$HOME/Library/Android/sdk" "/opt/android-sdk" "/usr/local/lib/android/sdk"; do
        [ -n "$base" ] || continue
        if [ -d "$base/ndk" ]; then
            NDK="$base/ndk/$(ls -1 "$base/ndk" | sort -V | tail -n 1)"
            break
        fi
    done
fi
if [ -z "$NDK" ] || [ ! -d "$NDK" ]; then
    echo "error: Android NDK not found. Set ANDROID_NDK_HOME or install an NDK under ANDROID_HOME/ndk." >&2
    exit 1
fi
export ANDROID_NDK_HOME="$NDK"
export ANDROID_NDK_ROOT="$NDK"

TARGETS="${ADBLOCK_ABIS:-arm64-v8a armeabi-v7a x86_64}"
TARGET_ARGS=()
for abi in $TARGETS; do
    TARGET_ARGS+=(-t "$abi")
done

OUT="$ROOT/app/src/main/jniLibs"
mkdir -p "$OUT"
cd "$ROOT/adblock-jni"
cargo ndk -P 23 "${TARGET_ARGS[@]}" -o "$OUT" build --release --locked

echo "Built adblock JNI libraries into $OUT:"
find "$OUT" -name 'libadblock_jni.so' -print
