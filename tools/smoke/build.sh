#!/usr/bin/env bash
# Rebuild the smoke-test ELF fixtures using the NDK clang.
# Run from anywhere; paths are resolved relative to this script.
set -euo pipefail

SDK="${ANDROID_SDK_ROOT:-/opt/__my_files__/apps/android-sdk}"
NDK="$SDK/ndk/27.3.13750724"
CLANG="$NDK/toolchains/llvm/prebuilt/linux-x86_64/bin/clang"

here="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
out="$here/../../app/src/main/assets/smoke"
mkdir -p "$out"

# arm64 (AArch64) static, raw-syscall, entry _start.
"$CLANG" --target=aarch64-linux-android21 -nostdlib -static -Wl,-e,_start \
    "$here/hello_arm64.s" -o "$out/hello_arm64"

echo "Built: $out/hello_arm64"
file "$out/hello_arm64" 2>/dev/null || true
