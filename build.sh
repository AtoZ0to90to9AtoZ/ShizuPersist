#!/bin/sh
# Build ShizuPersist without Gradle. Needs the Android SDK (build-tools 34+, an android-30+ platform) and a JDK.
#   ANDROID_SDK=/path/to/sdk BT_VER=37.0.0 PLATFORM=android-37.0 ./build.sh [keystore] [ks-pass-file]
set -e
SDK=${ANDROID_SDK:?set ANDROID_SDK}; BT=$SDK/build-tools/${BT_VER:-37.0.0}; J=$SDK/platforms/${PLATFORM:-android-37.0}/android.jar
cd "$(dirname "$0")/app"; rm -rf out; mkdir -p out/cls out/gen
$BT/aapt2 compile --dir res -o out/res.zip
$BT/aapt2 link -o out/u.apk -I $J --manifest AndroidManifest.xml --java out/gen out/res.zip
javac -source 11 -target 11 -nowarn -cp $J -d out/cls $(find src out/gen -name "*.java")
$BT/d8 --min-api 30 --lib $J --output out $(find out/cls -name "*.class")
cp out/u.apk out/a.apk; (cd out && zip -q a.apk classes.dex)
$BT/zipalign -f 4 out/a.apk out/aligned.apk
if [ -n "$1" ]; then $BT/apksigner sign --ks "$1" --ks-pass "file:$2" --out ../ShizuPersist.apk out/aligned.apk; echo "signed: ShizuPersist.apk"; else echo "unsigned: app/out/aligned.apk (sign it with apksigner)"; fi
