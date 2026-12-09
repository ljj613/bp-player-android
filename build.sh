#!/bin/sh
# BP PLAYER —— 无 Gradle 的命令行构建脚本
#
# 依赖：
#   - Android SDK：build-tools 34.0.0、platforms/android-34/android.jar
#   - JDK 17（javac / jar）
#   - d8（build-tools 自带 d8 也可，脚本优先用 $D8_JAR）
#
# 用法：
#   ./build.sh                 # 按下面的默认值构建
#   ANDROID_HOME=/path/to/sdk ./build.sh
#   KS=/path/to/my.jks KS_PASS=xxx KS_ALIAS=xxx ./build.sh
#
# 首次构建前请自己生成签名（不要用仓库里的任何密钥）：
#   keytool -genkeypair -keystore my.jks -alias mykey -keyalg RSA -keysize 2048 \
#           -validity 10000 -storepass 你的密码 -keypass 你的密码 \
#           -dname "CN=BP Player"
set -e

# ------------------------------------------------------------------ 可配置项
ANDROID_HOME="${ANDROID_HOME:-/opt/android-sdk}"
BUILD_TOOLS="${BUILD_TOOLS:-34.0.0}"
BT="$ANDROID_HOME/build-tools/$BUILD_TOOLS"
ANDROID_JAR="${ANDROID_JAR:-$ANDROID_HOME/platforms/android-34/android.jar}"
D8_JAR="${D8_JAR:-}"           # 留空则尝试用 $BT/d8
ROOT="$(cd "$(dirname "$0")" && pwd)"
OUT="${OUT:-$ROOT/out}"

VCODE="${VCODE:-367}"
VNAME="${VNAME:-2.71.13-Du}"

KS="${KS:-$ROOT/keystore/my.jks}"
case "$KS" in /*) ;; *) KS="$PWD/$KS" ;; esac   # 后面会 cd 到 out/，先转绝对路径
KS_PASS="${KS_PASS:-}"
KS_KEY_PASS="${KS_KEY_PASS:-$KS_PASS}"
KS_ALIAS="${KS_ALIAS:-mykey}"

# aapt2 / zipalign 是 x86-64 二进制；在非 x86 主机上可以用 qemu 跑
QEMU="${QEMU:-}"
if [ -n "$QEMU" ] && [ -x "$(command -v $QEMU 2>/dev/null)" ]; then :; else QEMU=""; fi
run_bt() { if [ -n "$QEMU" ]; then $QEMU "$@"; else "$@"; fi; }

MANIFEST="$ROOT/AndroidManifest.xml"
SRC="$ROOT/src"

echo "== 0. 环境检查"
for f in "$BT/aapt2" "$ANDROID_JAR" "$MANIFEST" "$SRC"; do
  [ -e "$f" ] || { echo "缺少：$f"; exit 1; }
done
if [ -z "$KS_PASS" ]; then
  echo "未提供签名信息（KS / KS_PASS）。只想产出未签名包时请自行跳过第 6 步。"
fi

sed -i.bak "s/android:versionCode=\"[0-9]*\"/android:versionCode=\"$VCODE\"/" "$MANIFEST"
sed -i.bak "s/android:versionName=\"[^\"]*\"/android:versionName=\"$VNAME\"/" "$MANIFEST"
rm -f "$MANIFEST.bak"

rm -rf "$OUT"
mkdir -p "$OUT/classes" "$OUT/dex" "$OUT/res" "$OUT/gen"

echo "== 1. aapt2 compile（资源）"
run_bt "$BT/aapt2" compile --dir "$ROOT/res" -o "$OUT/res"

echo "== 2. aapt2 link"
run_bt "$BT/aapt2" link \
  -I "$ANDROID_JAR" \
  --manifest "$MANIFEST" \
  --java "$OUT/gen" \
  --min-sdk-version 26 --target-sdk-version 34 \
  --version-code "$VCODE" --version-name "$VNAME" \
  --custom-package com.yamada.embypocket \
  -A "$ROOT/assets" \
  -o "$OUT/base.apk" \
  "$OUT/res"/*.flat \
  --auto-add-overlay

echo "== 3. javac"
find "$SRC" -name '*.java' > "$OUT/sources.txt"
echo "$OUT/gen/com/yamada/embypocket/R.java" >> "$OUT/sources.txt"
CP="$ANDROID_JAR"
for j in "$ROOT"/libs/*.jar; do CP="$CP:$j"; done
javac -source 8 -target 8 -classpath "$CP" \
  -encoding UTF-8 -nowarn -d "$OUT/classes" @"$OUT/sources.txt"

echo "== 4. d8"
(cd "$OUT/classes" && jar cf "$OUT/app.jar" .)
D8_CMD=""
if [ -n "$D8_JAR" ]; then
  D8_CMD="java -cp $D8_JAR com.android.tools.r8.D8"
elif [ -x "$BT/d8" ]; then
  D8_CMD="$BT/d8"
else
  echo "找不到 d8：请设置 D8_JAR（例如 ~/.gradle/.../r8.jar）"; exit 1
fi
set -- --min-api 26 --lib "$ANDROID_JAR" --output "$OUT/dex" "$OUT/app.jar"
for j in "$ROOT"/libs/*.jar; do set -- "$@" "$j"; done
$D8_CMD "$@"

echo "== 5. 打包"
cd "$OUT"
cp base.apk unsigned.apk
rm -rf stage
mkdir -p stage/lib/arm64-v8a
cp dex/*.dex stage/
if [ -d "$ROOT/lib/arm64-v8a" ]; then
  cp "$ROOT"/lib/arm64-v8a/*.so stage/lib/arm64-v8a/
else
  rmdir stage/lib/arm64-v8a stage/lib 2>/dev/null || true
fi
cd stage
if [ -d lib ]; then
  zip -q -X -r ../unsigned.apk ./*.dex lib
else
  zip -q -X ../unsigned.apk ./*.dex
fi

echo "== 6. zipalign + 签名"
cd "$OUT"
run_bt "$BT/zipalign" -f -p 4 unsigned.apk aligned.apk
if [ -n "$KS_PASS" ] && [ -f "$KS" ]; then
  java -jar "$BT/lib/apksigner.jar" sign --ks "$KS" \
    --ks-pass "pass:$KS_PASS" --key-pass "pass:$KS_KEY_PASS" --ks-key-alias "$KS_ALIAS" \
    --out "BP-PLAYER-$VNAME.apk" aligned.apk
  java -jar "$BT/lib/apksigner.jar" verify --print-certs "BP-PLAYER-$VNAME.apk" | head -4
  echo "产物：$OUT/BP-PLAYER-$VNAME.apk"
else
  cp aligned.apk "BP-PLAYER-$VNAME-unsigned.apk"
  echo "未签名产物：$OUT/BP-PLAYER-$VNAME-unsigned.apk"
fi
echo DONE
