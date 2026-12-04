#!/usr/bin/env bash
set -euo pipefail

cd "$(dirname "$0")/.."
evidence="$PWD/android-evidence"
mkdir -p "$evidence"
app=io.github.unlastingr.yanledger
runner="$app.test/androidx.test.runner.AndroidJUnitRunner"
image='system-images;android-35;google_apis;x86_64'
emulator_pid=

collect() {
    local result=$?
    if [[ -n "$emulator_pid" ]]; then
        if [[ "$result" != 0 ]]; then
            timeout 10 adb -e exec-out screencap -p > "$evidence/failure-screen.png" 2>/dev/null || true
        fi
        timeout 15 adb -e logcat -d -t 1500 > "$evidence/logcat.txt" 2>&1 || true
        timeout 15 adb -e pull /sdcard/Download/yanledger-evidence "$evidence/screens" >/dev/null 2>&1 || true
        timeout 10 adb -e emu kill >/dev/null 2>&1 || kill "$emulator_pid" 2>/dev/null || true
    fi
    exit "$result"
}
trap collect EXIT

# This step runs on a GitHub-hosted runner. Local execution requires an already
# usable KVM device and never makes permission changes on the host.
if [[ "${GITHUB_ACTIONS:-}" == true && ! -w /dev/kvm ]]; then
    sudo chmod a+rw /dev/kvm
fi
test -r /dev/kvm && test -w /dev/kvm
emulator -accel-check | tee "$evidence/kvm.txt"
export ANDROID_AVD_HOME="$(mktemp -d "${RUNNER_TEMP:-${TMPDIR:-/tmp}}/yanledger-avd.XXXXXX")"
avd_path="$ANDROID_AVD_HOME/yanledger-ci.avd"
printf 'no\n' | avdmanager create avd --force --name yanledger-ci --package "$image" --path "$avd_path"
test -s "$avd_path/config.ini"
# Keep the emulator and SDK manager on the same AVD path even on runner images
# where the two Android tools use different user configuration directories.
printf 'avd.ini.encoding=UTF-8\npath=%s\ntarget=android-35\n' "$avd_path" > "$ANDROID_AVD_HOME/yanledger-ci.ini"
emulator -list-avds | tee "$evidence/avd-list.txt" | grep -Fx yanledger-ci
emulator -avd yanledger-ci -accel on -no-window -no-audio -no-boot-anim \
    -no-snapshot -gpu swiftshader_indirect > "$evidence/emulator.txt" 2>&1 &
emulator_pid=$!
timeout 100 adb -e wait-for-device
for attempt in $(seq 1 45); do
    if [[ "$(timeout 5 adb -e shell getprop sys.boot_completed | tr -d '\r')" == 1 ]]; then
        break
    fi
    kill -0 "$emulator_pid"
    sleep 2
done
test "$(timeout 5 adb -e shell getprop sys.boot_completed | tr -d '\r')" = 1
adb -e shell wm dismiss-keyguard
adb -e install android/app/build/outputs/apk/debug/app-debug.apk
adb -e install android/app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
adb -e shell cmd connectivity airplane-mode enable
adb -e shell svc wifi disable
adb -e shell svc data disable
test "$(adb -e shell settings get global airplane_mode_on | tr -d '\r')" = 1

run_test() {
    local class=$1
    local output="$evidence/${class//#/-}.txt"
    timeout 90 adb -e shell am instrument -w -r -e class "$app.$class" "$runner" | tee "$output"
    grep -q 'OK (1 test)' "$output" && grep -q 'INSTRUMENTATION_CODE: -1' "$output"
}

run_test 'LedgerSmoke#offlineCreateAndConfirm'
adb -e shell am force-stop "$app"
run_test 'LedgerSmoke#entriesPersistAfterForceStop'
adb -e shell am force-stop "$app"
run_test 'LedgerSmoke#rulesUpdateAndRollbackWithoutRestart'
adb -e shell am force-stop "$app"
run_test 'LedgerSmoke#settledOrderDetailsThroughAndroidShare'
run_test 'DraftStoreTest#confirmationAtomicAndSameAmountNotDropped'
