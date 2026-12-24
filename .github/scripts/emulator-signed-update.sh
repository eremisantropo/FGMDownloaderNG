#!/usr/bin/env bash
# Synthetic install/update check with a disposable signing key. Never touches a user device.
set -euo pipefail
dir="$1"
app=com.fgm.downloaderng.localauthlabxstable
trap 'rm -rf "$dir"' EXIT
fail() { printf 'SIGNED_UPDATE_FAILURE: %s\n' "$1" >&2; exit 1; }
package_id() {
  local data="$1" id
  id="$(sed -nE 's/^[[:space:]]*appId=([0-9]+)[[:space:]]*$/\1/p' <<< "$data" | sort -u)"
  if [[ -z "$id" ]]; then
    id="$(sed -nE 's/^[[:space:]]*userId=([0-9]+)[[:space:]]*$/\1/p' <<< "$data" | sort -u)"
  fi
  [[ "$id" =~ ^[0-9]+$ ]] || return 1
  printf '%s\n' "$id"
}
# Android 15+ uses appId, older package dumps used userId.
[[ "$(package_id $'  appId=12345\n  versionCode=1001 minSdk=29')" == 12345 ]] || fail parser-api35
[[ "$(package_id $'  userId=12345\n  versionCode=1001 minSdk=29')" == 12345 ]] || fail parser-legacy
[[ -f "$dir/test1.apk" && -f "$dir/test2.apk" ]] || fail missing-fixtures
echo SIGNED_UPDATE_INSTALL_FIRST
timeout 60s adb install -g "$dir/test1.apk"
before="$(adb shell dumpsys package "$app" | tr -d '\r')"
grep -Eq 'versionCode=1001([[:space:]]|$)' <<< "$before" || fail first-version
first_install="$(sed -n 's/^ *firstInstallTime=//p' <<< "$before")"
user_id="$(package_id "$before")" || fail first-package-id
[[ -n "$first_install" ]] || fail first-install-time
echo SIGNED_UPDATE_FIRST_IDENTITY_VERIFIED
timeout 30s adb shell am start -W -n "$app/com.fgm.downloaderng.MainActivity"
sleep 5
timeout 15s adb shell pidof "$app"
timeout 20s adb shell am force-stop "$app"
echo SIGNED_UPDATE_INSTALL_SECOND
timeout 60s adb install -r -g "$dir/test2.apk"
after="$(adb shell dumpsys package "$app" | tr -d '\r')"
grep -Eq 'versionCode=1002([[:space:]]|$)' <<< "$after" || fail second-version
[[ "$first_install" == "$(sed -n 's/^ *firstInstallTime=//p' <<< "$after")" ]] || fail first-install-time-changed
[[ "$user_id" == "$(package_id "$after")" ]] || fail package-id-changed
echo SIGNED_UPDATE_SECOND_IDENTITY_VERIFIED
timeout 30s adb shell am start -W -n "$app/com.fgm.downloaderng.MainActivity"
sleep 5
timeout 15s adb shell pidof "$app"
echo SIGNED_RELEASE_INSTALL_AND_UPDATE_VERIFIED
timeout 30s adb uninstall "$app"
