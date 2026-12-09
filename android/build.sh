#!/bin/bash
# 大肥猪 APK 构建脚本（不依赖 Gradle，直接用 aapt2 / javac / d8 / apksigner）
set -euo pipefail
cd "$(dirname "$0")"

SDK="${ANDROID_SDK_ROOT:-$HOME/Android}"
BT="$SDK/build-tools/35.0.0"
PLATFORM="$SDK/platforms/android-35/android.jar"
KS="keystore/dafeizhu.jks"
OUT="dist"
APK="$OUT/大肥猪.apk"
JAR="libs/xz-1.10.jar"
# 自带的播放内核（ExoPlayer / media3）：整包 dex 进去，不依赖系统解析器
M3=$(ls libs/media3/*.jar | tr '\n' ':')
CP="$PLATFORM:$JAR:${M3%:}"

rm -rf build "$APK"
mkdir -p build/compiled build/classes build/dex build/lib "$OUT"

echo "› 编译资源"
"$BT/aapt2" compile --dir res -o build/compiled/res.zip

echo "› 链接清单"
"$BT/aapt2" link \
  -o build/base.apk \
  -I "$PLATFORM" \
  --manifest AndroidManifest.xml \
  --min-sdk-version 24 \
  --target-sdk-version 28 \
  --version-code 331 \
  --version-name 5.03 \
  --auto-add-overlay \
  build/compiled/res.zip

echo "› 编译 Java"
javac --release 8 -encoding UTF-8 \
  -classpath "$CP" \
  -d build/classes \
  $(find java -name '*.java')

echo "› dex"
"$BT/d8" --lib "$PLATFORM" --min-api 24 --output build/dex \
  build/classes/com/wuwu/dafeizhu/*.class "$JAR" libs/media3/*.jar

echo "› 打包"
cp build/base.apk build/unsigned.apk
( cd build && zip -q -j unsigned.apk dex/*.dex )
# assets 里的 rootfs 已是 xz，lib 里的 so 交给系统解压：都不要 deflate
( cd . && zip -q -0 -r build/unsigned.apk assets )
( cd . && zip -q -0 -r build/unsigned.apk lib )

echo "› 对齐"
"$BT/zipalign" -f 4 build/unsigned.apk build/aligned.apk

if [ ! -f "$KS" ]; then
  echo "› 生成签名（仅本机使用）"
  keytool -genkeypair -v -keystore "$KS" -alias dafeizhu \
    -keyalg RSA -keysize 2048 -validity 10000 \
    -storepass android -keypass android \
    -dname "CN=Dafeizhu, OU=Personal, O=Wuwu, L=Hangzhou, ST=Zhejiang, C=CN" >/dev/null 2>&1
fi

echo "› 签名"
"$BT/apksigner" sign \
  --ks "$KS" --ks-key-alias dafeizhu \
  --ks-pass pass:android --key-pass pass:android \
  --out "$APK" build/aligned.apk

"$BT/apksigner" verify --print-certs "$APK" | head -5
echo "✓ $APK"
ls -lh "$APK"
