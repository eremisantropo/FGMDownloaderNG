#!/usr/bin/env bash
set -euo pipefail
app="$1"
fixture=.github/scripts/emulator-session-fixture.py
python3 "$fixture" >diagnostics/session-fixture.log 2>&1 &
fixture_pid=$!
trap 'curl -fsS http://127.0.0.1:8765/events | tee diagnostics/session-events.txt || true; kill "$fixture_pid" 2>/dev/null || true; adb reverse --remove tcp:8765 >/dev/null 2>&1 || true; adb reverse --remove tcp:8766 >/dev/null 2>&1 || true' EXIT
for i in {1..15}; do
  if curl -fsS http://127.0.0.1:8765/events >/dev/null; then break; fi
  sleep 1
done
# Independent unauthenticated control cannot download.
test "$(curl -s -o /dev/null -w '%{http_code}' http://127.0.0.1:8765/download)" = 401
adb reverse tcp:8765 tcp:8765
adb reverse tcp:8766 tcp:8766
klass=com.fgm.downloaderng.PersistentBrowserSessionTest
timeout --kill-after=10s 100s adb shell am instrument -w -e class "${klass}#phaseOneSignsInToSyntheticSite" "$app.test/androidx.test.runner.AndroidJUnitRunner" 2>&1 | tee diagnostics/session-phase-one.txt
grep -F 'OK (1 test)' diagnostics/session-phase-one.txt
curl -fsS http://127.0.0.1:8765/events | grep -Fx 'ready signed'
adb shell am force-stop "$app"
if adb shell pidof "$app" | grep -Eq '[0-9]'; then echo 'Process did not stop'; exit 1; fi
timeout --kill-after=10s 120s adb shell am instrument -w -e class "${klass}#phaseTwoSavesAfterRestartWithoutSignIn" "$app.test/androidx.test.runner.AndroidJUnitRunner" 2>&1 | tee diagnostics/session-phase-two.txt
grep -F 'OK (1 test)' diagnostics/session-phase-two.txt
first_pid="$(sed -n 's/.*FGM persistence first PID: \([0-9][0-9]*\).*/\1/p' diagnostics/session-phase-one.txt | head -1)"
second_pid="$(sed -n 's/.*FGM persistence second PID: \([0-9][0-9]*\).*/\1/p' diagnostics/session-phase-two.txt | head -1)"
test -n "$first_pid" && test -n "$second_pid" && test "$first_pid" != "$second_pid"
curl -fsS http://127.0.0.1:8765/events | tee diagnostics/session-events.txt
test "$(grep -c '^signin$' diagnostics/session-events.txt)" = 1
grep -Fx 'account signed' diagnostics/session-events.txt
grep -Fx 'download signed' diagnostics/session-events.txt
# A separate process opens the same authenticated tab context with a plain inline MP4.
test "$(curl -s -o /dev/null -w '%{http_code}' http://127.0.0.1:8765/inline.mp4)" = 401
adb shell am force-stop "$app"
timeout --kill-after=10s 100s adb shell am instrument -w -e class "${klass}#phaseThreeTestsInlineMp4Transfer" "$app.test/androidx.test.runner.AndroidJUnitRunner" 2>&1 | tee diagnostics/session-inline.txt
grep -F 'OK (1 test)' diagnostics/session-inline.txt
grep -F 'FGM saved 1993 verified bytes and decoded a frame' diagnostics/session-inline.txt
curl -fsS http://127.0.0.1:8765/events | tee diagnostics/session-events.txt
grep -Fx 'inline.mp4 signed' diagnostics/session-events.txt
grep -Fx 'inline-decoded signed' diagnostics/session-events.txt
test "$(grep -c '^signin$' diagnostics/session-events.txt)" = 1
for test_method in phaseFourTestsCrossOriginMp4Transfer phaseFiveTestsCrossOriginClearHlsTransfer; do
  adb shell am force-stop "$app"
  timeout --kill-after=10s 100s adb shell am instrument -w -e class "${klass}#${test_method}" "$app.test/androidx.test.runner.AndroidJUnitRunner" 2>&1 | tee "diagnostics/${test_method}.txt"
  grep -F 'OK (1 test)' "diagnostics/${test_method}.txt"
  grep -F 'FGM saved 1993 verified bytes and decoded a frame' "diagnostics/${test_method}.txt"
done
curl -fsS http://127.0.0.1:8765/events | tee diagnostics/session-events.txt
for resource in no-cors.mp4 denied.mp4 permitted.mp4 index.m3u8 init.mp4 index0.m4s index1.m4s; do
  grep -Fx "cdn /${resource} no credentials" diagnostics/session-events.txt
done
grep -Fx 'cdn-decoded signed' diagnostics/session-events.txt
grep -Fx 'cdn-hls-decoded signed' diagnostics/session-events.txt
! grep -F 'cdn credential unexpectedly present' diagnostics/session-events.txt
test "$(grep -c '^signin$' diagnostics/session-events.txt)" = 1

# After another process stop, explicitly requesting a download should save an offered attachment once.
adb shell am force-stop "$app"
timeout --kill-after=10s 100s adb shell am instrument -w -e class "${klass}#phaseSixDirectAttachmentAfterExplicitDownload" "$app.test/androidx.test.runner.AndroidJUnitRunner" 2>&1 | tee diagnostics/session-direct-attachment.txt
grep -F 'OK (1 test)' diagnostics/session-direct-attachment.txt
grep -F 'FGM saved 1993 verified bytes and decoded a frame' diagnostics/session-direct-attachment.txt
