#!/usr/bin/env bash
# 使用 Android NDK 交叉编译 arm64 原生组件（libsignallock.so，可执行 PIE）
# 用法：ANDROID_HOME=/path/to/android-sdk scripts/build-native.sh
set -euo pipefail
cd "$(dirname "$0")/.."

ANDROID_HOME="${ANDROID_HOME:-$HOME/android-sdk}"
if [ -n "${ANDROID_NDK_HOME:-}" ]; then
    NDK_DIR="$ANDROID_NDK_HOME"
else
    NDK_DIR="$(ls -d "$ANDROID_HOME"/ndk/* 2>/dev/null | sort -V | tail -1)"
fi
if [ -z "${NDK_DIR:-}" ] || [ ! -d "$NDK_DIR" ]; then
    echo "未找到 Android NDK，请设置 ANDROID_NDK_HOME 或安装到 \$ANDROID_HOME/ndk/" >&2
    exit 1
fi

CC="$NDK_DIR/toolchains/llvm/prebuilt/linux-x86_64/bin/aarch64-linux-android34-clang"
OUT="app/src/main/jniLibs/arm64-v8a/libsignallock.so"
mkdir -p "$(dirname "$OUT")"

"$CC" -O2 -Wall -Wextra -Wno-unused-parameter -fPIE -pie \
    -Wl,-z,max-page-size=16384 \
    -o "$OUT" app/src/main/cpp/signallock.c

file "$OUT"
