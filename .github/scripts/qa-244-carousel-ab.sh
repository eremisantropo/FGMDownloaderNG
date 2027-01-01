set -euo pipefail
pkg=com.fgm.downloaderng.localauthlabx
testpkg="$pkg.test"
runner="$testpkg/androidx.test.runner.AndroidJUnitRunner"
isolated='com.fgm.downloaderng.CarouselFromLinkTest#savesElevenPublicPhotosFromIndexedPost'
ordered='com.fgm.downloaderng.InstagramTransferTest,com.fgm.downloaderng.PublicEngineControlTest,com.fgm.downloaderng.CarouselFromLinkTest,com.fgm.downloaderng.AuthenticatedRouteFromLinkTest,com.fgm.downloaderng.WebMediaFromLinkTest,com.fgm.downloaderng.ThreadsNavigationFromLinkTest'
fresh() {
  adb uninstall "$testpkg" >/dev/null 2>&1 || true
  adb uninstall "$pkg" >/dev/null 2>&1 || true
  timeout 45s adb install -g "$1/app/build/outputs/apk/debug/app-debug.apk"
  timeout 45s adb install "$1/app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk"
}
trial() {
  local label="$1" klass="$2" expected="$3" rc=0 expectedLine
  if [[ "$expected" == 1 ]]; then expectedLine='OK (1 test)'; else expectedLine="OK ($expected tests)"; fi
  adb logcat -c
  timeout --kill-after=10s 260s adb shell am instrument -w -e class "$klass" "$runner" 2>&1 | tee "diagnostics/$label.txt" || rc=$?
  adb logcat -d -s FGM_CAROUSEL_QA:I FGM_QA:I > "diagnostics/$label-predicates.txt"
  cat "diagnostics/$label-predicates.txt"
  if [[ "$rc" == 0 ]] && grep -Fq "$expectedLine" "diagnostics/$label.txt"; then
    echo "QA_AB $label PASS" | tee -a diagnostics/outcomes.txt
  else
    echo "QA_AB $label FAIL rc=$rc" | tee -a diagnostics/outcomes.txt
  fi
}
for ref in 243 244; do
  if [[ "$ref" == 243 ]]; then root="$RUNNER_TEMP/qa243"; else root="$GITHUB_WORKSPACE"; fi
  fresh "$root"
  trial "${ref}-isolated" "$isolated" 1
  fresh "$root"
  trial "${ref}-ordered" "$ordered" 23
done
if grep -Fq 'QA_AB 244-isolated PASS' diagnostics/outcomes.txt && grep -Fq 'QA_AB 244-ordered PASS' diagnostics/outcomes.txt; then
  trial 244-session com.fgm.downloaderng.BrowserOfferSession244Test 2
  if grep -Fq 'QA_AB 244-session PASS' diagnostics/outcomes.txt; then
    grep -F 'OFFER244_EXPLICIT_401_ONE_CONFIRMED_SESSION_BYTES_IDENTICAL' diagnostics/244-session-predicates.txt
    grep -F 'OFFER244_403_NO_SESSION_RETRY' diagnostics/244-session-predicates.txt
    grep -F 'OFFER244_ONE_URL_NO_REDIRECTS_OR_PLATFORM_SESSION' diagnostics/244-session-predicates.txt
  fi
fi
cat diagnostics/outcomes.txt
if grep -Fq ' FAIL' diagnostics/outcomes.txt; then exit 1; fi
