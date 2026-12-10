#!/bin/bash
# 类原生图标适配 构建脚本：aapt2(资源) -> javac -> d8 -> 组包 -> zipalign -> 签名
set -e
cd "$(dirname "$0")"

# Windows(MSYS/Git Bash) 需要 -w 路径与 .exe/.bat 后缀；Linux/macOS 不需要
if command -v cygpath >/dev/null 2>&1; then
    W() { cygpath -w "$1"; }
else
    W() { echo "$1"; }
fi
case "$(uname -s)" in
    MINGW*|MSYS*|CYGWIN*) EXT=".exe"; BEXT=".bat" ;;
    *)                    EXT="";     BEXT=""     ;;
esac

export JAVA_HOME="$(W "$(pwd)/tools/jdk-17.0.21.1+2")"
export PATH="$(pwd)/tools/jdk-17.0.21.1+2/bin:$PATH"
BT="$(W "$(pwd)/tools/android-14")"
AJAR="$(W "$(pwd)/tools/android-35/android.jar")"
XPAPI="$(W "$(pwd)/tools/xposed-api-82.jar")"
OUT_NAME="类原生图标适配.apk"

rm -rf build && mkdir -p build/classes build/dex build/apk build/gen

echo "[1/5] aapt2 编译资源"
"$BT/aapt2$EXT" compile --dir res -o build/res.zip
"$BT/aapt2$EXT" link -o build/apk/base.apk \
    --manifest AndroidManifest.xml \
    -I "$AJAR" \
    --min-sdk-version 29 --target-sdk-version 35 \
    --version-code 130 --version-name 1.3.0 \
    --java build/gen \
    --auto-add-overlay \
    build/res.zip

echo "[2/5] javac"
find src build/gen -name '*.java' > build/sources.txt
javac -nowarn -encoding UTF-8 -source 8 -target 8 -bootclasspath "$AJAR" -classpath "$XPAPI" \
      -d build/classes @build/sources.txt

echo "[3/5] d8"
"$BT/d8$BEXT" --release --min-api 29 --lib "$AJAR" --output build/dex \
    $(find build/classes -name '*.class') >/dev/null

echo "[4/5] 组装"
python scripts/pack_apk.py build/apk/base.apk build/unsigned.apk build/dex/classes.dex assets/xposed_init

echo "[5/5] 对齐与签名"
if [ ! -f tools/naticon.jks ]; then
  keytool -genkeypair -keystore tools/naticon.jks -alias naticon -storepass naticon123 \
      -keypass naticon123 -dname "CN=HunXiao, O=YUXU, C=CN" -keyalg RSA -keysize 2048 \
      -validity 10000 -storetype JKS >/dev/null 2>&1
fi
"$BT/zipalign$EXT" -f -p 4 build/unsigned.apk build/aligned.apk
"$BT/apksigner$BEXT" sign --ks tools/naticon.jks --ks-pass pass:naticon123 \
    --key-pass pass:naticon123 --out "$OUT_NAME" build/aligned.apk

ls -l "$OUT_NAME"
echo "构建完成"
