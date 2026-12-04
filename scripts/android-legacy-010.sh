#!/usr/bin/env bash
set -euo pipefail

cd "$(dirname "$0")/.."
if [[ "${GITHUB_ACTIONS:-}" != true || "${RUNNER_ENVIRONMENT:-}" != github-hosted ]]; then
    printf 'The published-preview check requires a disposable GitHub-hosted emulator.\n' >&2
    exit 2
fi
fixture="${RUNNER_TEMP:?}/yanledger-preview-010"
evidence="$PWD/android-evidence"
mkdir -p "$evidence"

case "${1:-}" in
    download)
        mkdir -p "$fixture"
        if ! expired="$(gh api "/repos/${GITHUB_REPOSITORY:?}/actions/artifacts/15811153921" --jq '.expired' 2>"$fixture/artifact-error")"; then
            if ! grep -q 'HTTP 404' "$fixture/artifact-error"; then
                cat "$fixture/artifact-error" >&2
                exit 1
            fi
            expired=true
        fi
        if [[ "$expired" == true ]]; then
            printf 'The published 0.1.0 APK artifact is unavailable. This optional check was skipped.\n' |
                tee "$evidence/legacy-010-unavailable.txt"
            exit 0
        fi
        gh run download 47272446192 --repo "$GITHUB_REPOSITORY" --name yanledger-android-debug --dir "$fixture"
        apk="$fixture/android/app/build/outputs/apk/debug/app-debug.apk"
        printf '%s  %s\n' e4a6c271fde65d06c61d81fec1c8b17ced2d5a88b975148cdb796798ed704b8d "$apk" |
            sha256sum -c | tee "$evidence/legacy-010-published-apk.txt"
        ;;
    exercise)
        if [[ -f "$evidence/legacy-010-unavailable.txt" ]]; then exit 0; fi
        app=io.github.unlastingr.yanledger
        apks="$PWD/android/app/build/outputs/apk"
        apk="$fixture/android/app/build/outputs/apk/debug/app-debug.apk"
        test -s "$apk"
        adb -e uninstall "$app.test"
        adb -e uninstall "$app"
        adb -e install "$apk"
        sample='微信支付
支付成功
状态：支付成功
支付金额：￥7.50
交易方向：支出
交易时间：2026-12-04 10:29:12
交易单号：CI-PREVIEW-010-001
商户：首版模拟茶室'
        adb -e shell "am start -W -a android.intent.action.SEND -t text/plain -n $app/.MainActivity --es android.intent.extra.TEXT '$sample'"

        tap_label() {
            local label="$1"
            local location=""
            for attempt in $(seq 1 10); do
                timeout 10 adb -e shell uiautomator dump /sdcard/yanledger-010.xml >/dev/null || true
                adb -e exec-out cat /sdcard/yanledger-010.xml > "$fixture/view.xml" 2>/dev/null || true
                location="$(python3 - "$fixture/view.xml" "$label" <<'PY'
import re
import sys
import xml.etree.ElementTree as xml

try:
    tree = xml.parse(sys.argv[1])
except xml.ParseError:
    raise SystemExit(0)
for node in tree.iter("node"):
    if node.get("text") == sys.argv[2] and node.get("enabled") == "true":
        bounds = [int(x) for x in re.findall(r"\d+", node.get("bounds", ""))]
        if len(bounds) == 4 and bounds[2] > bounds[0] and bounds[3] > bounds[1]:
            left, top, right, bottom = bounds
            print((left + right) // 2, (top + bottom) // 2)
            break
PY
)"
                if [[ -n "$location" ]]; then
                    read -r x y <<< "$location"
                    adb -e shell input tap "$x" "$y"
                    return
                fi
                if [[ "$label" == 确认入账 && "$attempt" -ge 3 ]]; then
                    adb -e shell input swipe 150 500 150 260 240
                fi
                sleep 1
            done
            cp "$fixture/view.xml" "$evidence/legacy-010-ui-failure.xml"
            printf 'The 0.1.0 UI did not display %s\n' "$label" >&2
            return 1
        }

        tap_label '核对草稿'
        tap_label '确认入账'
        for attempt in $(seq 1 10); do
            timeout 10 adb -e shell uiautomator dump /sdcard/yanledger-010.xml >/dev/null
            adb -e exec-out cat /sdcard/yanledger-010.xml > "$evidence/legacy-010-ui-before.xml"
            if grep -q '首版模拟茶室' "$evidence/legacy-010-ui-before.xml" &&
                grep -q '−7.50' "$evidence/legacy-010-ui-before.xml"; then break; fi
            sleep 1
        done
        grep -q '首版模拟茶室' "$evidence/legacy-010-ui-before.xml"
        grep -q '−7.50' "$evidence/legacy-010-ui-before.xml"
        adb -e shell am force-stop "$app"
        adb -e exec-out run-as "$app" cat databases/yanledger.db > "$fixture/preview.db"
        if adb -e shell run-as "$app" test -s databases/yanledger.db-wal; then
            adb -e exec-out run-as "$app" cat databases/yanledger.db-wal > "$fixture/preview.db-wal"
        fi
        python3 scripts/ledger-debug-export.py "$fixture/preview.db" "$fixture/yanledger-0.1.0-ci.json" |
            tee "$evidence/legacy-010-export.txt"
        python3 -c 'import sys,json; [r] = json.load(open(sys.argv[1]))["records"]; assert r["entry"]["amountMinor"]==750 and r["entry"]["note"]=="首版模拟茶室"'             "$fixture/yanledger-0.1.0-ci.json"
        if adb -e install -r "$apks/standard/debug/app-standard-debug.apk" > "$evidence/legacy-010-different-signing.txt" 2>&1; then
            printf 'Android unexpectedly accepted a different signing certificate.\n' >&2
            exit 1
        fi
        grep -q 'INSTALL_FAILED_UPDATE_INCOMPATIBLE' "$evidence/legacy-010-different-signing.txt"

        # The emulator and its fictional data are disposable. The export was checked before uninstalling.
        adb -e uninstall "$app"
        adb -e install "$apks/standard/debug/app-standard-debug.apk"
        adb -e install "$apks/androidTest/standard/debug/app-standard-debug-androidTest.apk"
        adb -e push "$fixture/yanledger-0.1.0-ci.json" /data/local/tmp/yanledger-0.1.0-ci.json
        timeout 90 adb -e shell am instrument -w -r -e class "$app.LedgerSmoke#restoresPublishedFirstPreviewThroughPicker" \
            "$app.test/androidx.test.runner.AndroidJUnitRunner" | tee "$evidence/legacy-010-import.txt"
        grep -q 'OK (1 test)' "$evidence/legacy-010-import.txt"
        adb -e pull /sdcard/Download/yanledger-evidence/legacy-010-import-verified.png "$evidence/legacy-010-import-verified.png"
        ;;
    *) exit 2 ;;
esac
