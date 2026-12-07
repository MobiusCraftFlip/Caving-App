#!/usr/bin/env bash
# Runs the integration tests on an Android emulator:
#   1. the app's instrumented tests (app/src/androidTest): UI, storage and settings
#   2. the manager ↔ app tests (management_app/src/emulator_tests.rs), which drive the manager's
#      adb code and the app's own code against the same library
#   3. with CAVING_S3_TEST set, the cloud tests against that S3 server: the manager's and the
#      app's, and manager → S3 → app → S3 → manager end to end. For a throwaway server:
#        export CAVING_S3_TEST="$(tools/garage-test-server.sh start)"
#
# Start an emulator first (Android Studio's Device Manager, or `emulator -avd <name>`).
# The emulator is picked from ANDROID_SERIAL, or the only emulator-* in `adb devices`.
#
# These tests reinstall the app, clear its library and change device settings (a PIN lock,
# aeroplane mode), so they refuse to run on a phone unless CAVING_TEST_ALLOW_PHONE=1.
set -euo pipefail
cd "$(dirname "$0")/.."

adb_bin=adb
if ! command -v adb >/dev/null; then
    for sdk in "${ANDROID_HOME:-}" "${ANDROID_SDK_ROOT:-}" "$HOME/Android/Sdk" "$HOME/Library/Android/sdk"; do
        if [ -n "$sdk" ] && [ -x "$sdk/platform-tools/adb" ]; then adb_bin="$sdk/platform-tools/adb"; break; fi
    done
fi

serial="${ANDROID_SERIAL:-}"
if [ -z "$serial" ]; then
    emulators=$("$adb_bin" devices | awk '$1 ~ /^emulator-/ && $2 == "device" { print $1 }')
    count=$(printf '%s' "$emulators" | grep -c . || true)
    if [ "$count" -eq 0 ]; then echo "No emulator is running. Start one, or set ANDROID_SERIAL." >&2; exit 1; fi
    if [ "$count" -gt 1 ]; then echo "Several emulators are running; set ANDROID_SERIAL to one of: $emulators" >&2; exit 1; fi
    serial="$emulators"
fi
case "$serial" in
    emulator-*) ;;
    *)
        if [ "${CAVING_TEST_ALLOW_PHONE:-}" != 1 ]; then
            echo "$serial isn't an emulator. These tests reinstall the app and clear its library;" >&2
            echo "set CAVING_TEST_ALLOW_PHONE=1 to run them on a phone anyway." >&2
            exit 1
        fi
        ;;
esac
export ANDROID_SERIAL="$serial"   # Gradle's connected tests honour it, so only this device is used
adb() { command "$adb_bin" -s "$serial" "$@"; }
# At the end, even if a test failed: CaveModeTest's failure screenshots go into the reports folder
# (uploaded by CI), and the PIN it sets is cleared in case the test process crashed.
finish() {
    mkdir -p app/build/reports/androidTests/caving-test-screens
    adb pull /data/local/tmp/caving-test-screens/. app/build/reports/androidTests/caving-test-screens/ >/dev/null 2>&1 || true
    adb shell locksettings clear --old 1234 >/dev/null 2>&1 || true
}
trap finish EXIT
adb shell rm -rf /data/local/tmp/caving-test-screens >/dev/null 2>&1 || true

echo "== Testing on $serial (Android $(adb shell getprop ro.build.version.release | tr -d '\r'))"
adb wait-for-device
until [ "$(adb shell getprop sys.boot_completed | tr -d '\r')" = 1 ]; do sleep 2; done
# Animations make UI tests slow and flaky.
for a in window_animation_scale transition_animation_scale animator_duration_scale; do
    adb shell settings put global "$a" 0
done

echo "== App: instrumented tests"
# Leaves the app and its test APK installed for the manager's tests below (Gradle would
# otherwise uninstall both, and they'd have to be installed again).
./gradlew --no-daemon connectedDebugAndroidTest -Pandroid.injected.androidTest.leaveApksInstalledAfterRun=true

echo "== Manager and app together"
# The app creates its library folder the first time it runs.
adb shell am start -W -n com.caving.app/.MainActivity >/dev/null
sleep 2
adb shell am force-stop com.caving.app
(cd management_app && CAVING_TEST_SERIAL="$serial" cargo test --locked emulator_ -- --ignored --test-threads=1)

if [ -n "${CAVING_S3_TEST:-}" ]; then
    echo "== Cloud: manager and app against the S3 server"
    (cd management_app && cargo test --locked -- --ignored --test-threads=1 cloud_round_trip real_server_requests_and_errors)
    ./gradlew --no-daemon testDebugUnitTest --tests 'com.caving.app.sync.SyncTest' --rerun
else
    echo "== Cloud tests skipped: set CAVING_S3_TEST (see tools/garage-test-server.sh)"
fi

echo "== All integration tests passed"
