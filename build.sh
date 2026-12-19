#!/bin/bash
set -e
export JAVA_HOME=${JAVA_HOME:-/usr/lib/jvm/java-17-openjdk-amd64}
[ -x "$JAVA_HOME/bin/javac" ] || JAVA_HOME=$HOME/jdk17
export PATH=$JAVA_HOME/bin:$PATH
SDK=${ANDROID_SDK_ROOT:-${ANDROID_HOME:-$HOME/android-sdk}}
BT=$SDK/build-tools/34.0.0
AJAR=$SDK/platforms/android-34/android.jar
cd "$(dirname "$0")"
# Chiave Groq dal Secret GitHub GROQ_API_KEY: asset generato, mai nel repo
# (.gitignore). Senza env (build locale) il file resta vuoto: la chiave si
# cambia solo dal Secret GitHub, non dall'app.
if [ -n "${GROQ_API_KEY:-}" ]; then
  printf 'GROQ_API_KEY=%s\n' "$GROQ_API_KEY" > assets/groq.properties
else
  printf 'GROQ_API_KEY=\n' > assets/groq.properties
fi
# 3.5.3 e non 3.5.4: con la 3.5.4 D8 (build-tools 34) crasha su una classe pdf417
ZXING=libs/zxing-core-3.5.3.jar
if [ ! -f "$ZXING" ]; then echo "Manca $ZXING (ZXing core da Maven Central)"; exit 1; fi
rm -rf build && mkdir -p build/classes
$BT/aapt2 compile --dir res -o build/res.zip
$BT/aapt2 link -o build/base.apk -I $AJAR --manifest AndroidManifest.xml \
  --min-sdk-version 26 --target-sdk-version 34 \
  --version-code "${GITHUB_RUN_NUMBER:-1}" --version-name "2.${GITHUB_RUN_NUMBER:-0}" -R build/res.zip --auto-add-overlay -A assets
javac -encoding UTF-8 -source 17 -target 17 -cp $AJAR:$ZXING -d build/classes src/com/energino/calorie/*.java
$BT/d8 --lib $AJAR --output build build/classes/com/energino/calorie/*.class $ZXING
cd build && zip -q base.apk classes.dex && cd ..
$BT/zipalign -f 4 build/base.apk build/aligned.apk
# In CI la chiave deve arrivare dal secret: con una nuova l'APK non si installerebbe sopra
if [ -n "${CI:-}" ] && [ ! -s energino.keystore ]; then
  echo "::error::Manca il secret KEYSTORE_BASE64"
  exit 1
fi
if [ ! -f energino.keystore ]; then
  keytool -genkeypair -keystore energino.keystore -alias energino -keyalg RSA -keysize 2048 \
    -validity 10000 -storepass energino -keypass energino -dname "CN=Energino Verdino"
fi
$BT/apksigner sign --ks energino.keystore --ks-pass pass:energino --key-pass pass:energino \
  --out energino-calorie.apk build/aligned.apk
ls -la energino-calorie.apk
