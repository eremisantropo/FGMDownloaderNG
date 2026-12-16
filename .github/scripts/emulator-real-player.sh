#!/usr/bin/env bash
set -euo pipefail
app="$1"
for case_name in exactInstagramReel publicXControl; do
  timeout 25s adb shell am force-stop "$app"
  timeout --kill-after=10s 100s adb shell am instrument -w -e class "com.fgm.downloaderng.LivePlayerObservationTest#${case_name}" "$app.test/androidx.test.runner.AndroidJUnitRunner" 2>&1 | tee "diagnostics/${case_name}.txt"
  grep -F 'OK (1 test)' "diagnostics/${case_name}.txt"
done
