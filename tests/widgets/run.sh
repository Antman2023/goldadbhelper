#!/usr/bin/env bash
# Use a disposable emulator. Reuses only the local UI test identity, never a release key.
set -euo pipefail
cd "$(dirname "$0")/../.."
: "${ANDROID_HOME:?Set ANDROID_HOME to the Android SDK directory}"
: "${ANDROID_SERIAL:?Specify a disposable Android emulator with ANDROID_SERIAL=emulator-...}"
[[ $ANDROID_SERIAL =~ ^emulator-[0-9]+$ ]] || { echo 'Use a disposable Android emulator.' >&2; exit 2; }
build=${BUILD_DIR:-build}
directory=${WIDGET_TEST_DIR:-build/widget-tests}
bt="$ANDROID_HOME/build-tools/35.0.0"
platform="$ANDROID_HOME/platforms/android-35/android.jar"
adb=("${ADB:-$ANDROID_HOME/platform-tools/adb}" -P "${ANDROID_ADB_SERVER_PORT:-5037}" -s "$ANDROID_SERIAL")
targets=("$build"/outputs/*-unsigned.apk)
if [[ ${#targets[@]} != 1 || ! -f ${targets[0]} || ! -d $build/classes ]]; then
    echo 'Build one unsigned app with APK_SIGNING_MODE=unsigned bash tools/build-apk.sh first.' >&2
    exit 2
fi
mkdir -p "$directory"
work=$(mktemp -d "$directory/run.XXXXXX")
trap 'rm -rf -- "$work"' EXIT
mkdir "$work/classes" "$work/dex"
java -m jdk.compiler/com.sun.tools.javac.Main -source 8 -target 8 -Xlint:-options \
    -bootclasspath "$platform" -cp "$build/classes:$bt/core-lambda-stubs.jar" \
    -d "$work/classes" tests/widgets/WidgetTests.java
"$bt/d8" --min-api 19 --lib "$platform" --classpath "$build/classes" \
    --desugared-lib third_party/desugar/desugar.json --output "$work/dex" \
    "$work/classes/io/github/devicebridge/android/"*.class
"$bt/aapt2" link -o "$work/widgets.apk" -I "$platform" --manifest tests/widgets/AndroidManifest.xml
zip -qj "$work/widgets.apk" "$work/dex/classes.dex"
"$bt/zipalign" -f 4 "$work/widgets.apk" "$work/aligned.apk"
key="$directory/widget-tests.keystore"
if [[ ! -f $key ]]; then
    keytool -genkeypair -keystore "$key" -alias widgets -keyalg RSA -keysize 2048 -validity 3650 \
        -storepass android -keypass android -dname 'CN=GoldenBeetle Disposable UI Tests'
fi
sign_test_apk() {
    "$bt/apksigner" sign --ks "$key" --ks-pass pass:android --key-pass pass:android \
        --v4-signing-enabled false --out "$2" "$1"
}
sign_test_apk "${targets[0]}" "$work/target.apk"
sign_test_apk "$work/aligned.apk" "$work/test.apk"
[[ $("${adb[@]}" shell getprop ro.kernel.qemu | tr -d '\r') == 1 ]] || { echo 'Expected an emulator.' >&2; exit 2; }
"${adb[@]}" install -r "$work/target.apk"
"${adb[@]}" install -r "$work/test.apk"
"${adb[@]}" shell am instrument -w io.github.devicebridge.widgettests/io.github.devicebridge.android.WidgetTests \
    | tee "$work/result"
grep -q 'result=WIDGETS_PASSED' "$work/result"
