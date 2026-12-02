#!/bin/sh
set -e
HERE=$(cd "$(dirname "$0")" && pwd)
cd "$HERE"
ANDROID_HOME=${ANDROID_HOME:?set ANDROID_HOME}
HMGAPI_SDK=${HMGAPI_SDK:?set HMGAPI_SDK}
HMGAPI_KEY=${HMGAPI_KEY:?set HMGAPI_KEY}
KEY_DIR=$(dirname "$HMGAPI_KEY")

# 1. Locate Android NDK r25c+ and SDK build-tools
if [ -z "${NDK:-}" ]; then
    if [ -d "$ANDROID_HOME/ndk" ]; then
        NDK=$(ls -d "$ANDROID_HOME/ndk"/* 2>/dev/null | sort -V | tail -1)
    elif [ -d "$HOME/ndk/android-ndk-r25c" ]; then
        NDK="$HOME/ndk/android-ndk-r25c"
    fi
fi
[ -x "$NDK/toolchains/llvm/prebuilt/linux-x86_64/bin/armv7a-linux-androideabi19-clang" ] || {
    echo "build-hmgapi.sh: Android NDK armv7a-linux-androideabi19-clang not found under NDK=$NDK" >&2
    exit 1
}
export NDK

BT=$(ls -d "$ANDROID_HOME/build-tools"/* 2>/dev/null | sort -V | tail -1)
if [ -f "$ANDROID_HOME/platforms/android-19/android.jar" ]; then
    ANDROID_JAR="$ANDROID_HOME/platforms/android-19/android.jar"
else
    ANDROID_JAR=$(ls "$ANDROID_HOME"/platforms/android-*/android.jar | sort -V | tail -1)
fi

echo "== 1. Building EQ Engine ARMv7 native libraries & helpers =="
sh "$HERE/native/build.sh"

echo "== 2. Building & signing EQEngine.apk (API 19) =="
W="$HERE/build-hmg"
rm -rf "$W"
mkdir -p "$W/classes" "$W/dex" "$W/res" "$HERE/eq-engine/app" "$HERE/eq-engine/lib" "$HERE/eq-engine/conf" "$HERE/eq-engine/bin"

python3 "$HERE/tests/meta/check_meta.py" "$HERE/pkg/NEMESIS.data"
python3 "$HERE/tests/lang/check_lang.py" "$HERE"
python3 "$HERE/tools/loudness/iso226_presets.py" --check "$HERE/app/src/com/eqengine/app/Loudness.java"
"$BT/aapt2" compile --dir "$HERE/app/res" -o "$W/res/res.zip"
"$BT/aapt2" link -I "$ANDROID_JAR" --manifest "$HERE/app/AndroidManifest.xml" \
    --min-sdk-version 19 --target-sdk-version 19 --no-auto-version \
    --java "$W/gen" -o "$W/base.apk" "$W/res/res.zip"
javac --release 8 -encoding UTF-8 -Xlint:-options -nowarn -cp "$ANDROID_JAR" -d "$W/classes" \
    $(find "$HERE/app/src" "$W/gen" -name '*.java' | sort)
"$BT/d8" --release --min-api 19 --lib "$ANDROID_JAR" --output "$W/dex" \
    $(find "$W/classes" -name '*.class' | sort)
cp "$W/base.apk" "$W/unsigned.apk"
(cd "$W/dex" && zip -q -X "$W/unsigned.apk" classes.dex)
"$BT/zipalign" -f 4 "$W/unsigned.apk" "$W/aligned.apk"

APP_KEY=${EQ_APP_KEY:-$KEY_DIR/eq-engine-app.p12}
if [ ! -f "$APP_KEY" ]; then
    umask 077
    keytool -genkeypair -keystore "$APP_KEY" -storetype pkcs12 \
        -storepass example -keypass example -alias app \
        -keyalg RSA -keysize 2048 -validity 15000 \
        -dname "CN=EQ Engine Gen5W" >/dev/null 2>&1
    umask 022
fi
"$BT/apksigner" sign --ks "$APP_KEY" --ks-pass pass:example --min-sdk-version 9 \
    --v2-signing-enabled false --v3-signing-enabled false \
    --out "$HERE/eq-engine/app/EQEngine.apk" "$W/aligned.apk" 2>/dev/null

# Stage native libraries, md5 manifests, audio_effects.conf, and hardened scripts into eq-engine/
cp "$HERE/native/out/libeqengine.so" \
   "$HERE/native/out/libaudio-resampler.so" \
   "$HERE/native/out/eqe_drvwatch.so" \
   "$HERE/native/out/eqe_cpwatch.so" \
   "$HERE/eq-engine/lib/"
for so in libaudio-resampler eqe_drvwatch eqe_cpwatch; do
    set -- $(md5sum "$HERE/native/out/${so}.so")
    echo "$1" > "$HERE/eq-engine/conf/${so}.md5"
done
cp "$HERE/pkg/conf/audio_effects.conf" "$HERE/eq-engine/conf/"
cp "$HERE/pkg/bin/boot.sh" "$HERE/pkg/bin/act.sh" \
   "$HERE/native/out/alsactl_dump" "$HERE/native/out/eqe_lab" \
   "$HERE/eq-engine/bin/"
chmod 755 "$HERE/eq-engine/bin/"* "$HERE/eq-engine/open.sh"

# Deterministic mod_stamp across staged payload so boot.sh fast-paths normal boots in <15ms
STAMP=$(cd "$HERE/eq-engine" && sha256sum lib/*.so conf/* bin/* | sha256sum | cut -d' ' -f1)
echo "0.8.4-$STAMP" > "$HERE/eq-engine/lib/mod_stamp"

if [ ! -f "$HERE/car-files/audio_effects.conf" ]; then
    mkdir -p "$HERE/car-files"
    python3 - "$HERE/pkg/conf/audio_effects.conf" "$HERE/car-files/audio_effects.conf" <<'PY'
import hashlib, pathlib, sys
ours = pathlib.Path(sys.argv[1]).read_bytes().splitlines(True)
stock = b"".join(ours[:8] + ours[12:69] + ours[74:])
assert hashlib.md5(stock).hexdigest() == "4d98c1b38bd1d9eaf929d9b616c0d118"
pathlib.Path(sys.argv[2]).write_bytes(stock)
PY
fi

echo "== 3. Running EQ Engine ASan/UBSan C filter, VHQ resampler, CarPlay watch & shell suites =="
export ASAN_OPTIONS=detect_leaks=0
sh "$HERE/vhq/host/run.sh"
gcc -std=gnu11 -O1 -g -fsanitize=address,undefined -fno-sanitize-recover=undefined -fno-omit-frame-pointer \
    -I"$HERE/tests" "$HERE/tests/host_test.c" -o "$W/host_test" -ldl -lpthread -lm
"$W/host_test"
sh "$HERE/native/cpwtest/run.sh"
EQE_CAR="$HERE/car-files" bash "$HERE/tests/boot/run.sh" dash
sh "$HERE/test-hmgapi.sh"

echo "== 4. Checking HMG-API points, head-unit shell commands & signing eq-engine 0.8.4 =="
python3 "$HMGAPI_SDK/bin/check-points.py" "$HERE/eq-engine"
sh "$HMGAPI_SDK/bin/check-scripts.sh" "$HERE/eq-engine"
PKG_OUT=$(OUT="$HERE/out" sh "$HMGAPI_SDK/bin/mkmodpkg.sh" "$HERE/eq-engine" "$HMGAPI_KEY")
echo "$PKG_OUT"
SIGNED_ZIP=$(echo "$PKG_OUT" | tail -1)
OUT="$HERE/out" sh "$HMGAPI_SDK/bin/mknemesismod.sh" "$SIGNED_ZIP"

mkdir -p "$HERE/dist"
cp "$SIGNED_ZIP" "$HERE/dist/eq-engine-v0.8.4.hmgapi.zip"
cp "$HERE/out/dist/eq-engine-0.8.4-nemesis-package.zip" "$HERE/dist/eq-engine-v0.8.4-nemesis-package.zip"
python3 - "$HERE/eq-engine/open.sh" "$HERE/dist/eq-engine-v0.8.4-nemesis-package.zip" <<'PY'
import sys, zipfile
open_bytes = open(sys.argv[1], "rb").read()
pkg = sys.argv[2]
with zipfile.ZipFile(pkg, "r") as z:
    items = [(i, z.read(i)) for i in z.infolist()]
with zipfile.ZipFile(pkg, "w") as z:
    for info, data in items:
        z.writestr(info, open_bytes if info.filename == "bin/open.sh" else data)
PY
