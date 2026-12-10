#!/bin/bash
# 构建测试 App
set -e
cd "$(dirname "$0")"
ROOT="$(cd .. && pwd)"
export JAVA_HOME="$(cygpath -w "$ROOT/tools/jdk-17.0.21.1+2")"
export PATH="$ROOT/tools/jdk-17.0.21.1+2/bin:$PATH"
BT="$(cygpath -w "$ROOT/tools/android-14")"
AJAR="$(cygpath -w "$ROOT/tools/android-35/android.jar")"

rm -rf build && mkdir -p build/classes build/dex build/apk
python "$ROOT/scripts/gen_png.py" res/mipmap-hdpi/ic_launcher.png 144 >/dev/null

echo "[1/4] aapt2"
"$BT/aapt2.exe" compile --dir res -o build/res.zip
"$BT/aapt2.exe" link -o build/base.apk --manifest AndroidManifest.xml -I "$AJAR" \
    --min-sdk-version 29 --target-sdk-version 35 --version-code 1 --version-name 1.0 build/res.zip

echo "[2/4] javac"
find src -name '*.java' > build/src.txt
javac -nowarn -encoding UTF-8 -source 8 -target 8 -bootclasspath "$AJAR" -d build/classes @build/src.txt

echo "[3/4] d8"
"$BT/d8.bat" --release --min-api 29 --lib "$AJAR" --output build/dex $(find build/classes -name '*.class') >/dev/null

echo "[4/4] 打包签名"
python "$ROOT/scripts/pack_apk.py" build/base.apk build/test-unsigned.apk build/dex/classes.dex - >/dev/null
"$BT/zipalign.exe" -f -p 4 build/test-unsigned.apk build/test-aligned.apk
"$BT/apksigner.bat" sign --ks "$ROOT/tools/naticon.jks" --ks-pass pass:naticon123 \
    --key-pass pass:naticon123 --out NatIconTest.apk build/test-aligned.apk
ls -l NatIconTest.apk
