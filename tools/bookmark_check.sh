#!/usr/bin/env bash
# The built-in browser's bookmarks: add by address, open with one tap, star on a
# page, kept after a restart, remove. Exits 1 when something is wrong.
#   bash tools/bookmark_check.sh <app.apk> <output-dir>
APK="$1"; OUT="${2:-shots}"; PKG=com.vibecoder.vibedownloader; mkdir -p "$OUT"; bad=0
shot() { adb exec-out screencap -p > "$OUT/bookmark-$1.png"; python3 tools/ui_tap.py --dump > "$OUT/bookmark-$1.txt" 2>&1 || true; }
tap() { python3 tools/ui_tap.py "$1" || { echo "FAIL could not tap: $1"; bad=1; }; sleep "${2:-2}"; }
want() { # want <yes|no> <label> <what>
  local got=no
  for i in 1 2 3 4 5 6 7 8; do got=no; python3 tools/ui_tap.py --exists "$2" >/dev/null 2>&1 && got=yes; [ "$got" = "$1" ] && break; sleep 1; done
  if [ "$got" = "$1" ]; then echo "PASS $3"; else echo "FAIL $3"; bad=1; fi
}
restart() { adb shell am force-stop $PKG; adb shell am start -n "$PKG/.MainActivity" >/dev/null; sleep 4; tap "Browser"; }
adb wait-for-device; adb logcat -c; adb install -r -g "$APK" 2>&1 | tail -1
restart; shot home-empty
tap "Add site"; adb shell input text "notasite"; sleep 1; tap "Save"
want yes "Type a web address" "a wrong address is explained"
shot dialog
for i in 1 2 3 4 5 6 7 8; do adb shell input keyevent 67; done
adb shell input text "example.com"; sleep 1; tap "Save"
want yes "example.com" "the new bookmark is on the first page"
shot home-one
tap "example.com" 6
want yes "Remove bookmark" "one tap opened the site and the star is filled"
shot page
adb shell dumpsys input_method | grep -q "mInputShown=true" && { echo "FAIL the keyboard stayed open over the page"; bad=1; } || echo "PASS no keyboard over the page"
tap "https://example.com" 2; shot address; tap "Clear address" 1; adb shell input text "https://www.iana.org/"; adb shell input keyevent 66; sleep 8
shot other-site; want yes "Bookmark this page" "another site has an empty star"
tap "Bookmark this page"; want yes "Remove bookmark" "the star adds the open page"
restart
want yes "example.com" "bookmarks are kept after a restart"
shot home-two
tap "Internet Assigned" 6; want yes "Remove bookmark" "the starred page opens from its square"
tap "Remove bookmark"; want yes "Bookmark this page" "the star removes it again"
restart
want no "Internet Assigned" "the removed bookmark is gone"
want yes "example.com" "the other bookmark stayed"
adb logcat -d | grep -q "FATAL EXCEPTION" && { echo "FAIL crash"; bad=1; }
[ $bad = 0 ] && echo "ALL PASS bookmarks"
exit $bad
