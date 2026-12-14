#!/bin/bash
set -euo pipefail
cd "$(dirname "$0")"
: "${ANDROID_JAR:?set ANDROID_JAR}" "${BUILD_TOOLS:?set BUILD_TOOLS}" "${KEYSTORE:?set KEYSTORE}" "${PASS:?set PASS}"
export PATH="$BUILD_TOOLS:$PATH"
VM=${VM:-/tmp/vm}
KERNEL=${KERNEL:-/tmp/guestkernel}
GUEST=${GUEST:-/tmp/guestfs}
ARMGUEST=${ARMGUEST:-/tmp/armfs9}
UML=${UML:-/tmp/uml9}
LAUNCHER=${LAUNCHER:-/tmp/launch9}
WORK=$(mktemp -d)
trap 'rm -rf "$WORK"' EXIT
mkdir -p "$WORK"/{gen,classes,assets,lib/arm64-v8a}
cp "$VM/fw.bin" "$KERNEL/Image" "$GUEST/root.gz" "$WORK/assets"
(cd "$WORK/assets" && sha256sum Image fw.bin root.gz > components.sha256)
cp "$ARMGUEST/root.gz" "$WORK/assets/arm.gz"
(cd "$WORK/assets" && sha256sum arm.gz | cut -d ' ' -f 1 > arm.sha256)
# Avoid signing an old 8.0 guest or accidentally including a radio test image.
python3 vm/check_images.py "$WORK/assets/root.gz" "$WORK/assets/arm.gz"
cp -r licenses "$WORK/assets/"
python3 vm/uml9/check-elf.py "$UML/libuml.so" "$UML/libstub.so" "$LAUNCHER/liblaunch.so"
cp "$UML/libuml.so" "$UML/libstub.so" "$LAUNCHER/liblaunch.so" "$WORK/lib/arm64-v8a/"
cp "$VM/libguest.so" "$VM/libphone.so" "$WORK/lib/arm64-v8a/"
aapt2 compile --dir res -o "$WORK/res.zip"
aapt2 link -I "$ANDROID_JAR" --manifest AndroidManifest.xml -A "$WORK/assets" --java "$WORK/gen" -o "$WORK/base.apk" "$WORK/res.zip"
javac -encoding UTF-8 -source 8 -target 8 -bootclasspath "$ANDROID_JAR" -cp "$BUILD_TOOLS/core-lambda-stubs.jar" -d "$WORK/classes" src/dev/ikihat/mobile/*.java "$WORK/gen"/dev/ikihat/mobile/R.java
d8 --lib "$ANDROID_JAR" --min-api 29 --output "$WORK" "$WORK/classes"/dev/ikihat/mobile/*.class
(cd "$WORK" && zip -q base.apk classes.dex lib/arm64-v8a/*.so)
zipalign -f -P 16 4 "$WORK/base.apk" "$WORK/aligned.apk"
apksigner sign --ks "$KEYSTORE" --ks-pass env:PASS --v4-signing-enabled false --out ../IkiHat-10.apk "$WORK/aligned.apk"
apksigner verify --verbose ../IkiHat-10.apk
aapt dump badging ../IkiHat-10.apk | head -26
