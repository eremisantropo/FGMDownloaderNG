#!/usr/bin/env bash
set -euo pipefail
app="$1"
run_test() {
    local method="$1" marker="$2"
    timeout 20s adb shell am force-stop "$app"
    timeout --kill-after=10s 100s adb shell am instrument -w -e class "com.fgm.downloaderng.RecProjectionTest#$method" "$app.test/androidx.test.runner.AndroidJUnitRunner" 2>&1 | tee "diagnostics/rec-$method.txt" || return 1
    grep -F 'OK (1 test)' "diagnostics/rec-$method.txt" || return 1
    grep -F "$marker" "diagnostics/rec-$method.txt"
}
diagnostics() {
    timeout 12s adb exec-out screencap -p > "diagnostics/rec-$1.png" || true
    timeout 12s adb shell uiautomator dump /sdcard/rec-diagnostic.xml || true
    timeout 10s adb pull /sdcard/rec-diagnostic.xml "diagnostics/rec-$1.xml" || true
    timeout 10s adb logcat -d > "diagnostics/rec-$1-logcat.txt" || true
}
failed=0
for spec in \
    'browserRecButtonConsentAndDenialAfterRecreation REC_BROWSER_BUTTON_CONSENT_DENIED_AND_RETURNED_TWICE' \
    'browserRecButtonAcceptStopAndPublishVideo REC_MP4_VERIFIED' \
    'consentStopAndPlayableMp4WithInternalAudio REC_MP4_VERIFIED'
do
    read -r method marker <<< "$spec"
    if ! run_test "$method" "$marker"; then
        diagnostics "$method"
        failed=1
    fi
done
exit "$failed"
