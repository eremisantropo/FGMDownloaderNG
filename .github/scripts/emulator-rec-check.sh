#!/usr/bin/env bash
set -euo pipefail
app="$1"
timeout 20s adb shell am force-stop "$app"
timeout --kill-after=10s 120s adb shell am instrument -w -e class com.fgm.downloaderng.RecProjectionTest "$app.test/androidx.test.runner.AndroidJUnitRunner" 2>&1 | tee diagnostics/rec-projection.txt
grep -F 'OK (2 tests)' diagnostics/rec-projection.txt
if ! grep -Fq 'REC_MP4_VERIFIED' diagnostics/rec-projection.txt; then
    grep -F 'REC_HARDWARE_AVC_UNAVAILABLE' diagnostics/rec-projection.txt
    echo 'REC verification limited to consent denial; hardware AVC unavailable'
fi
