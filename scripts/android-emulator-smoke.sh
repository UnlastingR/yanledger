#!/usr/bin/env bash
set -euo pipefail

cd "$(dirname "$0")/.."
evidence="$PWD/android-evidence"
mkdir -p "$evidence"
app=io.github.unlastingr.yanledger
target="$app"
baseline="upgrade-fixture/android/app/build/outputs/apk"
apks="android/app/build/outputs/apk"
standard="$apks/standard/debug/app-standard-debug.apk"
self_hosted="$apks/selfHosted/debug/app-selfHosted-debug.apk"
build_tools="$ANDROID_HOME/build-tools/35.0.0"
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
adb -e shell wm size 320x640
adb -e shell wm density 160
adb -e shell cmd connectivity airplane-mode enable
adb -e shell svc wifi disable
adb -e shell svc data disable
test "$(adb -e shell settings get global airplane_mode_on | tr -d '\r')" = 1

run_test() {
    local class=$1
    local output="$evidence/${2:-${class//#/-}}.txt"
    timeout 90 adb -e shell am instrument -w -r -e class "$app.$class" \
        "$target.test/androidx.test.runner.AndroidJUnitRunner" | tee "$output"
    grep -q 'OK (1 test)' "$output" && grep -q 'INSTRUMENTATION_CODE: -1' "$output"
}

certificate() {
    "$build_tools/apksigner" verify --print-certs "$1" | sed -n 's/^Signer #1 certificate SHA-256 digest: //p'
}
old_cert="$(certificate "$baseline/debug/app-debug.apk")"
new_cert="$(certificate "$standard")"
isolated_cert="$(keytool -exportcert -keystore "$ANDROID_USER_HOME/debug.keystore" \
    -storepass android -alias androiddebugkey | sha256sum | cut -d ' ' -f 1)"
{
    printf '0.1.1 certificate SHA-256: %s\n0.1.4 certificate SHA-256: %s\n' "$old_cert" "$new_cert"
    "$build_tools/aapt" dump badging "$baseline/debug/app-debug.apk" | sed -n '1p'
    "$build_tools/aapt" dump badging "$standard" | sed -n '1p'
    printf 'APK file SHA-256 (separate from certificate fingerprints):\n'
    sha256sum "$standard" "$self_hosted"
} | tee "$evidence/apk-signing.txt"
test -n "$old_cert"
test "$old_cert" = "$new_cert"
test "$new_cert" = "$isolated_cert"
grep -q "name='$app' versionCode='2'" "$evidence/apk-signing.txt"
grep -q "name='$app' versionCode='5'" "$evidence/apk-signing.txt"
"$build_tools/aapt" dump permissions "$standard" | tee "$evidence/standard-permissions.txt"
"$build_tools/aapt" dump permissions "$self_hosted" | tee "$evidence/self-hosted-permissions.txt"
sms_permissions='android\.permission\.(READ_SMS|RECEIVE_SMS|SEND_SMS|RECEIVE_MMS|RECEIVE_WAP_PUSH)'
if grep -E "$sms_permissions" "$evidence/standard-permissions.txt"; then
    printf 'The standard APK declares an SMS permission.\n' >&2
    exit 1
fi
test "$(grep -E "$sms_permissions" "$evidence/self-hosted-permissions.txt" | wc -l)" -eq 1
grep -q 'android.permission.RECEIVE_SMS' "$evidence/self-hosted-permissions.txt"

adb -e install "$baseline/debug/app-debug.apk"
adb -e install "$baseline/androidTest/debug/app-debug-androidTest.apk"
run_test 'LedgerSmoke#offlineCreateAndConfirm' 'upgrade-01-baseline-ledger'
sample='微信支付
支付成功
状态：支付成功
支付金额：￥23.50
交易方向：支出
交易时间：2026-12-04 10:11:12
交易单号：CI-UPGRADE-REVIEW-001
商户：升级前草稿'
adb -e shell "am start -W -a android.intent.action.SEND -t text/plain -n $app/.MainActivity --es android.intent.extra.TEXT '$sample'"
for attempt in $(seq 1 10); do
    adb -e shell uiautomator dump /sdcard/yanledger-upgrade.xml >/dev/null
    adb -e exec-out cat /sdcard/yanledger-upgrade.xml > "$evidence/upgrade-02-pending-before.xml"
    if grep -q '升级前草稿' "$evidence/upgrade-02-pending-before.xml"; then break; fi
    sleep 1
done
grep -q '升级前草稿' "$evidence/upgrade-02-pending-before.xml"
adb -e shell am force-stop "$app"

# Ordinary run-as access to a debuggable APK on this disposable emulator.
legacy="$(mktemp -d "$RUNNER_TEMP/yanledger-legacy.XXXXXX")"
adb -e exec-out run-as "$app" cat databases/yanledger.db > "$legacy/yanledger.db"
if adb -e shell run-as "$app" test -s databases/yanledger.db-wal; then
    adb -e exec-out run-as "$app" cat databases/yanledger.db-wal > "$legacy/yanledger.db-wal"
fi
python3 scripts/ledger-debug-export.py "$legacy/yanledger.db" "$legacy/yanledger-legacy-ci.json"

adb -e install -r "$standard" | tee "$evidence/upgrade-03-install-in-place.txt"
adb -e install -r "$apks/androidTest/standard/debug/app-standard-debug-androidTest.apk"
run_test 'LedgerSmoke#retainsConfirmedEntryAndPendingDraftAfterUpgrade' 'upgrade-04-data-after'

# Clear synthetic data only after verifying the in-place upgrade.
adb -e shell pm clear "$app"
adb -e push "$legacy/yanledger-legacy-ci.json" /data/local/tmp/yanledger-legacy-ci.json
legacy_import_result=0
run_test 'LedgerSmoke#restoresLegacyDebugExportThroughPicker' 'upgrade-05-debug-export-import' || legacy_import_result=$?
if [[ "$legacy_import_result" != 0 ]]; then
    timeout 10 adb -e exec-out screencap -p > "$evidence/legacy-import-failure.png" || true
fi
adb -e shell pm clear "$app"

run_test 'LedgerSmoke#offlineCreateAndConfirm'
adb -e shell am force-stop "$app"
run_test 'LedgerSmoke#entriesPersistAfterForceStop'
adb -e shell am force-stop "$app"
run_test 'LedgerSmoke#rulesUpdateAndRollbackWithoutRestart'
adb -e shell am force-stop "$app"
run_test 'LedgerSmoke#settledOrderDetailsThroughAndroidShare'
run_test 'LedgerSmoke#recordsConsecutivelyWithoutLeavingTheEditor'
run_test 'DraftStoreTest#confirmationAtomicAndSameAmountNotDropped'
android_rules_result=0
run_test 'RuleAndArchiveTest#signedHttpsRuleChangesTheRunningAndroidRecognizer' || android_rules_result=$?
run_test 'RuleAndArchiveTest#archivePreservesAccountAndTransferAndRejectsCollisionsAtomically'
run_test 'RuleAndArchiveTest#messagingAndGroupedNotificationsCannotBecomeTransactions'
adb -e reverse tcp:8787 tcp:8787
adb -e push "${RUNNER_TEMP:?}/yanledger-sync-fixture/tls-fullchain.pem" /data/local/tmp/yanledger-test-ca.pem
run_test 'RealSyncTest#twoClientsRecoverFromLostReplyAndResolveAgainstRealPostgres'
run_test 'SyncSettingsSmoke#configIsOptInSealedAndCanBeClearedWithoutLosingLedger'

target="$app.selfhosted"
adb -e shell cmd connectivity airplane-mode disable
adb -e install "$self_hosted"
adb -e install "$apks/androidTest/selfHosted/debug/app-selfHosted-debug-androidTest.apk"
run_test 'SelfHostedSmoke#optsInThroughAndroidPermissionUi'
if grep -q 'smsAuthorization=granted' "$evidence/SelfHostedSmoke-optsInThroughAndroidPermissionUi.txt"; then
    # Instrumentation must be running before delivery. Starting it force-stops the target app.
    run_test 'SelfHostedSmoke#onlyAllowedTransactionBecomesAnAutomaticDraft' &
    delivery_test=$!
    delivery_log="$evidence/SelfHostedSmoke-onlyAllowedTransactionBecomesAnAutomaticDraft.txt"
    for attempt in $(seq 1 25); do
        if grep -qs 'smsDelivery=ready' "$delivery_log"; then break; fi
        kill -0 "$delivery_test"
        sleep 1
    done
    grep -q 'smsDelivery=ready' "$delivery_log"
    # Use the emulator's telephony console and Android's real protected broadcast.
    adb -e emu sms send 5550101 '【工商银行】尾号0101 2026-12-04 08:28 支出CNY 17.20元。'
    adb -e emu sms send 5550100 '【工商银行】尾号0101 2026-12-04 08:29 支出CNY 17.30元。验证码000000'
    adb -e emu sms send 5550100 '【工商银行】尾号0101 2026-12-04 08:30 支出CNY 18.20元。'
    wait "$delivery_test"
    run_test 'SelfHostedSmoke#keepsManualSharingWithAutomaticSmsDisabled'
else
    grep -q 'smsAuthorization=unavailable' "$evidence/SelfHostedSmoke-optsInThroughAndroidPermissionUi.txt"
    printf 'Android runtime authorization was unavailable; SMS delivery was not exercised.\n' | tee "$evidence/sms-delivery-unverified.txt"
fi

test "$legacy_import_result" -eq 0
test "$android_rules_result" -eq 0
bash scripts/android-legacy-010.sh exercise

# Reopen a clean synthetic ledger on a standard-width Android viewport.
target="$app"
adb -e shell wm size 412x892
adb -e shell pm clear "$app"
run_test 'LedgerSmoke#capturesTheSameWorkflowAt412dp'
