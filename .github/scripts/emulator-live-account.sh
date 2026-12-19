#!/usr/bin/env bash
set -euo pipefail
APPLICATION="$1"
timeout 40s adb shell uiautomator dump /sdcard/window.xml
timeout 45s adb pull /sdcard/window.xml diagnostics/account-home.xml
python3 -c 'import xml.etree.ElementTree as E,re,subprocess; n=next(n for n in E.parse("diagnostics/account-home.xml").iter("node") if n.get("content-desc")=="Account"); a,b,c,d=map(int,re.findall(r"\d+",n.get("bounds"))); subprocess.check_call(["adb","shell","input","tap",str((a+c)//2),str((b+d)//2)],timeout=20)'
sleep 2
timeout 40s adb shell uiautomator dump /sdcard/window.xml
timeout 45s adb pull /sdcard/window.xml diagnostics/accounts.xml
python3 -c 'import xml.etree.ElementTree as E,re,subprocess; n=next(n for n in E.parse("diagnostics/accounts.xml").iter("node") if "Accedi a X" in n.get("text","")); a,b,c,d=map(int,re.findall(r"\d+",n.get("bounds"))); subprocess.check_call(["adb","shell","input","tap",str((a+c)//2),str((b+d)//2)],timeout=20)'
sleep 20
timeout 12s adb exec-out screencap -p > diagnostics/x-browser.png || rm -f diagnostics/x-browser.png
adb shell input keyevent 4
sleep 3
timeout 12s adb exec-out screencap -p > diagnostics/after-x.png || rm -f diagnostics/after-x.png
timeout 45s adb shell am start -W -n "${APPLICATION}/com.fgm.downloaderng.MainActivity"
timeout 40s adb shell uiautomator dump /sdcard/window.xml
timeout 45s adb pull /sdcard/window.xml diagnostics/account-home-reopen.xml
python3 -c 'import xml.etree.ElementTree as E,re,subprocess; n=next(n for n in E.parse("diagnostics/account-home-reopen.xml").iter("node") if n.get("content-desc")=="Account"); a,b,c,d=map(int,re.findall(r"\d+",n.get("bounds"))); subprocess.check_call(["adb","shell","input","tap",str((a+c)//2),str((b+d)//2)],timeout=20)'
sleep 2
timeout 40s adb shell uiautomator dump /sdcard/window.xml
timeout 45s adb pull /sdcard/window.xml diagnostics/accounts-reopen.xml
python3 -c 'import xml.etree.ElementTree as E,re,subprocess; n=next(n for n in E.parse("diagnostics/accounts-reopen.xml").iter("node") if "Accedi a X" in n.get("text","")); a,b,c,d=map(int,re.findall(r"\d+",n.get("bounds"))); subprocess.check_call(["adb","shell","input","tap",str((a+c)//2),str((b+d)//2)],timeout=20)'
sleep 20
timeout 30s adb exec-out screencap -p > diagnostics/x-browser-reopened.png || rm -f diagnostics/x-browser-reopened.png
adb shell input keyevent 4
sleep 3
timeout 12s adb exec-out screencap -p > diagnostics/after-x-reopened.png || rm -f diagnostics/after-x-reopened.png
