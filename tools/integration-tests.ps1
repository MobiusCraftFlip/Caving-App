# Runs the integration tests on an Android emulator (Windows; tools/integration-tests.sh is the
# same for Linux and macOS):
#   1. the app's instrumented tests (app/src/androidTest): UI, storage and settings
#   2. the manager <-> app tests (management_app/src/emulator_tests.rs)
#   3. with CAVING_S3_TEST set, the cloud tests against that S3 server (the manager's, the app's,
#      and end to end); tools/garage-test-server.sh starts a throwaway one (needs Docker and bash)
#
# Start an emulator first (Android Studio's Device Manager). The emulator is picked from
# ANDROID_SERIAL, or the only emulator-* in `adb devices`.
#
# These tests reinstall the app, clear its library and change device settings (a PIN lock,
# aeroplane mode), so they refuse to run on a phone unless CAVING_TEST_ALLOW_PHONE=1.
$ErrorActionPreference = "Stop"
Set-Location (Join-Path $PSScriptRoot "..")

function Check($what) { if ($LASTEXITCODE -ne 0) { throw "$what failed (exit $LASTEXITCODE)" } }

$adb = (Get-Command adb -ErrorAction SilentlyContinue).Source
if (-not $adb) {
    foreach ($sdk in @($env:ANDROID_HOME, $env:ANDROID_SDK_ROOT, (Join-Path $env:LOCALAPPDATA "Android\Sdk"))) {
        if ($sdk -and (Test-Path (Join-Path $sdk "platform-tools\adb.exe"))) { $adb = Join-Path $sdk "platform-tools\adb.exe"; break }
    }
}
if (-not $adb) { throw "adb not found: install Android Studio's platform-tools or put adb on PATH" }

$serial = $env:ANDROID_SERIAL
if (-not $serial) {
    $emulators = @(& $adb devices | Where-Object { $_ -match '^(emulator-\S+)\s+device$' } | ForEach-Object { $Matches[1] })
    if ($emulators.Count -eq 0) { throw "No emulator is running. Start one, or set ANDROID_SERIAL." }
    if ($emulators.Count -gt 1) { throw "Several emulators are running; set ANDROID_SERIAL to one of: $($emulators -join ', ')" }
    $serial = $emulators[0]
}
if (-not $serial.StartsWith("emulator-") -and $env:CAVING_TEST_ALLOW_PHONE -ne "1") {
    throw "$serial isn't an emulator. These tests reinstall the app and clear its library; set CAVING_TEST_ALLOW_PHONE=1 to run them on a phone anyway."
}
$env:ANDROID_SERIAL = $serial   # Gradle's connected tests honour it, so only this device is used
function Dev { & $adb -s $serial @args }

Dev wait-for-device
while ((Dev shell getprop sys.boot_completed).Trim() -ne "1") { Start-Sleep 2 }
Write-Host "== Testing on $serial (Android $((Dev shell getprop ro.build.version.release).Trim()))"
# Animations make UI tests slow and flaky.
foreach ($a in "window_animation_scale", "transition_animation_scale", "animator_duration_scale") { Dev shell settings put global $a 0 }

Write-Host "== App: instrumented tests"
# Leaves the app and its test APK installed for the manager's tests below.
.\gradlew.bat --no-daemon connectedDebugAndroidTest "-Pandroid.injected.androidTest.leaveApksInstalledAfterRun=true"; Check "Instrumented tests"

Write-Host "== Manager and app together"
# The app creates its library folder the first time it runs.
Dev shell am start -W -n com.caving.app/.MainActivity | Out-Null
Start-Sleep 2
Dev shell am force-stop com.caving.app
try {
    Push-Location management_app
    . .\qt-env.ps1
    $env:CAVING_TEST_SERIAL = $serial
    cargo test --locked emulator_ -- --ignored --test-threads=1; Check "Manager emulator tests"
    if ($env:CAVING_S3_TEST) {
        Write-Host "== Cloud: manager and app against the S3 server"
        cargo test --locked -- --ignored --test-threads=1 cloud_round_trip real_server_requests_and_errors; Check "Manager cloud tests"
        Pop-Location
        .\gradlew.bat --no-daemon testDebugUnitTest --tests "com.caving.app.sync.SyncTest" --rerun; Check "App cloud tests"
    } else {
        Pop-Location
        Write-Host "== Cloud tests skipped: set CAVING_S3_TEST (see tools/garage-test-server.sh)"
    }
} finally {
    # CaveModeTest sets a PIN and removes it itself; make sure, even if the test process crashed.
    Dev shell locksettings clear --old 1234 | Out-Null
}

Write-Host "== All integration tests passed"
