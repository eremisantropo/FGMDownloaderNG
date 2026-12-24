#!/usr/bin/env bash
# Synthetic install/update check with a disposable signing key. Never touches a user device.
set -euo pipefail
dir="$1"
app=com.fgm.downloaderng.localauthlabxstable
trap 'rm -rf "$dir"' EXIT
[[ -f "$dir/test1.apk" && -f "$dir/test2.apk" ]]
timeout 60s adb install "$dir/test1.apk"
before="$(adb shell dumpsys package "$app")"
grep -q 'versionCode=1001 ' <<< "$before"
first_install="$(sed -n 's/^ *firstInstallTime=//p' <<< "$before")"
user_id="$(sed -n 's/^ *userId=//p' <<< "$before")"
[[ -n "$first_install" && -n "$user_id" ]]
timeout 30s adb shell am start -W -n "$app/com.fgm.downloaderng.MainActivity"
sleep 5
timeout 15s adb shell pidof "$app"
timeout 20s adb shell am force-stop "$app"
timeout 60s adb install -r "$dir/test2.apk"
after="$(adb shell dumpsys package "$app")"
grep -q 'versionCode=1002 ' <<< "$after"
[[ "$first_install" == "$(sed -n 's/^ *firstInstallTime=//p' <<< "$after")" ]]
[[ "$user_id" == "$(sed -n 's/^ *userId=//p' <<< "$after")" ]]
timeout 30s adb shell am start -W -n "$app/com.fgm.downloaderng.MainActivity"
sleep 5
timeout 15s adb shell pidof "$app"
echo SIGNED_RELEASE_INSTALL_AND_UPDATE_VERIFIED
timeout 30s adb uninstall "$app"
