#!/usr/bin/env bash
# 生成自用签名密钥（仅首次需要；已存在则跳过）
# 密码默认 signallock，可用 SIGNALLOCK_STORE_PASS / SIGNALLOCK_KEY_PASS 覆盖（两者需一致）
set -euo pipefail
cd "$(dirname "$0")/.."

KS="keystore/signallock.jks"
if [ -f "$KS" ]; then
    echo "已存在：$KS（跳过生成）"
    exit 0
fi
mkdir -p keystore
JAVA_HOME="${JAVA_HOME:-$HOME/jdk17}"
"$JAVA_HOME/bin/keytool" -genkeypair -keystore "$KS" -alias signallock \
    -keyalg RSA -keysize 4096 -validity 10000 \
    -storepass "${SIGNALLOCK_STORE_PASS:-signallock}" \
    -keypass "${SIGNALLOCK_KEY_PASS:-signallock}" \
    -dname "CN=SignalLock, OU=Personal, O=SignalLock, L=Beijing, ST=Beijing, C=CN"
echo "已生成：$KS"
