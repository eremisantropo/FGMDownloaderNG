#!/usr/bin/env bash
set -euo pipefail
app="$1"
runner="$app.test/androidx.test.runner.AndroidJUnitRunner"
r=com.fgm.downloaderng.LocalAuthRouteTest
p=com.fgm.downloaderng.LocalWebSessionTest
for spec in "$r" "$p#independentlyReadsParentAndApiScopes" "$p#saveSyntheticSession" "$p#checkAfterRestart"; do
  timeout 25s adb shell am force-stop "$app"
  timeout --kill-after=10s 100s adb shell am instrument -w -e class "$spec" "$runner" 2>&1 | tee "diagnostics/local-${spec##*.}.txt"
  grep -F 'OK (1 test)' "diagnostics/local-${spec##*.}.txt"
done
