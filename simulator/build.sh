#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")"
SDK="${ANDROID_HOME:-/opt/android-sdk}"
BT="$SDK/build-tools/35.0.0"
JAR="$SDK/platforms/android-36/android.jar"
rm -rf build/classes build/dex
mkdir -p build/classes build/dex
javac -source 8 -target 8 -classpath "$JAR" -d build/classes src/MainActivity.java src/Packets.java
"$BT/d8" --min-api 28 --lib "$JAR" --output build/dex $(find build/classes -name '*.class')
"$BT/aapt2" link -I "$JAR" --manifest AndroidManifest.xml -o build/base.apk
(cd build/dex && zip -q ../base.apk classes.dex)
"$BT/zipalign" -f 4 build/base.apk build/aligned.apk
if [[ ! -f build/simulator.keystore ]]; then
keytool -genkeypair -keystore build/simulator.keystore -storepass android -keypass android -alias probe -keyalg RSA -keysize 2048 -validity 3650 -dname "CN=Switch HID Simulator Debug" >/dev/null
fi
"$BT/apksigner" sign --ks build/simulator.keystore --ks-key-alias probe --ks-pass pass:android --key-pass pass:android --out build/Switch-HID-Simulator-0.2.apk build/aligned.apk
"$BT/apksigner" verify --verbose build/Switch-HID-Simulator-0.2.apk
