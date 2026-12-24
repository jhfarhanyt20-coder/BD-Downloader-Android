#!/usr/bin/env bash
# A finished file deleted outside the app must leave the Downloads list by itself,
# and the other files must stay. Exits 1 when that is not so.
#   bash tools/delete_check.sh <app.apk> <output-dir>
APK="$1"; OUT="${2:-shots}"
PKG=com.vibecoder.vibedownloader; DIR=/sdcard/Download/VibeDownloader
mkdir -p "$OUT"; bad=0
shot() { adb exec-out screencap -p > "$OUT/delete-$1.png"; python3 tools/ui_tap.py --dump > "$OUT/delete-$1.txt" 2>&1 || true; }
listed() { python3 tools/ui_tap.py --exists "$1" >/dev/null 2>&1; }
want() { # want <yes|no> <file> <what>
  local got=no
  for i in 1 2 3 4 5 6 7 8; do got=no; listed "$2" && got=yes; [ "$got" = "$1" ] && break; sleep 1; done
  if [ "$got" = "$1" ]; then echo "PASS $3"; else echo "FAIL $3"; bad=1; fi
}
get() { adb shell am start -a android.intent.action.SEND -t text/plain --es android.intent.extra.TEXT "$1" -n "$PKG/.ShareActivity" >/dev/null; sleep 6; python3 tools/ui_tap.py "Download"; sleep 5; }
front() { adb shell am start -n "$PKG/.MainActivity" >/dev/null; sleep 3; }

adb wait-for-device; adb logcat -c
adb install -r -g "$APK" 2>&1 | tail -1
API=$(adb shell getprop ro.build.version.sdk | tr -d '\r')
front; adb shell input keyevent KEYCODE_HOME; sleep 2
get "https://proof.ovh.net/files/1Mb.dat"
get "https://proof.ovh.net/files/10Mb.dat"
shot third-start; get "https://github.com/jhfarhanyt20-coder/BD-Downloader-Android/releases/latest/download/latest.json"
sleep 12
adb shell ls -la $DIR
front; python3 tools/ui_tap.py "Downloads"; sleep 2; shot before
want yes 1Mb.dat "1Mb.dat is in the list"
want yes 10Mb.dat "10Mb.dat is in the list"
want yes latest.json "latest.json is in the list"

echo "== deleted while the list is open"
adb shell rm $DIR/1Mb.dat
# Android 10 does not announce this kind of delete: the app sees it when it comes back
[ "$API" -lt 30 ] && { adb shell input keyevent KEYCODE_HOME; sleep 1; front; }
want no 1Mb.dat "the deleted file left the list"
want yes 10Mb.dat "the other file stayed"
shot after-one

echo "== deleted while the app is in the background"
adb shell input keyevent KEYCODE_HOME; sleep 1
adb shell rm $DIR/latest.json; sleep 3; front
want no latest.json "the second deleted file left the list"
want yes 10Mb.dat "the kept file is still there"
shot after-two

echo "== the app is closed and opened again"
adb shell am force-stop $PKG; front; python3 tools/ui_tap.py "Downloads"; sleep 3
want yes 10Mb.dat "the kept file is still there after a restart"
want no 1Mb.dat "the deleted file did not come back"
adb shell am force-stop $PKG; adb shell rm $DIR/10Mb.dat; front; python3 tools/ui_tap.py "Downloads"
want no 10Mb.dat "a file deleted while the app was closed left the list"
shot after-all
adb logcat -d -v time | grep -E "FATAL|AndroidRuntime|VibeDownloader" > "$OUT/delete-log.txt"
grep -q "FATAL EXCEPTION" "$OUT/delete-log.txt" && { echo "FAIL crash"; bad=1; }
grep "files" "$OUT/delete-log.txt" | tail -12
[ $bad = 0 ] && echo "ALL PASS (Android API $API)"
exit $bad
