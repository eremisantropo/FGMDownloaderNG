#!/usr/bin/env bash
set -euo pipefail
app="$1"
status=0
for case_name in exactInstagramReel publicXControl; do
  timeout 25s adb shell am force-stop "$app"
  adb logcat -c
  if ! timeout --kill-after=10s 100s adb shell am instrument -w -e class "com.fgm.downloaderng.LivePlayerObservationTest#${case_name}" "$app.test/androidx.test.runner.AndroidJUnitRunner" 2>&1 | tee "diagnostics/${case_name}.txt"; then
    status=1
  fi
  if ! grep -F 'OK (1 test)' "diagnostics/${case_name}.txt"; then status=1; fi
  timeout 10s adb shell dumpsys activity activities | grep -E 'topResumedActivity|mResumedActivity|GeckoLoginActivity' > "diagnostics/${case_name}-activity.txt" || true
  timeout 10s adb logcat -d -s FGMPlayerProbe:I LifecycleMonitor:V ActivityScenario:V > "diagnostics/${case_name}-lifecycle.txt" || true
done
exit "$status"
