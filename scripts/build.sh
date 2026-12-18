#!/usr/bin/env bash
# 一键构建签名 Release APK，并复制到 dist/SignalLock-v<version>.apk
# 用法：JAVA_HOME=... ANDROID_HOME=... GRADLE=... scripts/build.sh
set -euo pipefail
cd "$(dirname "$0")/.."

export JAVA_HOME="${JAVA_HOME:-$HOME/jdk17}"
export ANDROID_HOME="${ANDROID_HOME:-$HOME/android-sdk}"
GRADLE="${GRADLE:-gradle}"

[ -f keystore/signallock.jks ] || scripts/gen-keystore.sh
scripts/build-native.sh
"$GRADLE" --no-daemon -p . :app:assembleRelease

VERSION="$(grep -oE 'versionName = "[^"]+"' app/build.gradle.kts | head -1 | cut -d'"' -f2)"
mkdir -p dist
cp app/build/outputs/apk/release/app-release.apk "dist/SignalLock-v${VERSION}.apk"
echo "已生成 dist/SignalLock-v${VERSION}.apk"
