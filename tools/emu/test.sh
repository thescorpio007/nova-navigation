#!/usr/bin/env bash
# Nova Lite emulator smoke test. Usage: test.sh <apk>. Writes screenshots and report to ./emu-out
APK="$1"; PKG=${PKG:-com.nova.navigation}; ACT=com.nova.navigation; OUT=emu-out; mkdir -p $OUT; R=$OUT/report.txt; : > $R
FAIL=0
say(){ echo "$*" | tee -a $R; }
shot(){ adb exec-out screencap -p > "$OUT/$1.png" 2>/dev/null; }
alive(){ [ -n "$(adb shell pidof $PKG 2>/dev/null | tr -d '\r')" ] || adb shell ps 2>/dev/null | grep -q "$PKG"; }
crashes(){ adb logcat -d -b crash 2>/dev/null | grep -c "FATAL EXCEPTION"; }
check(){ # $1 = step name
  sleep 2; shot "$1"
  if ! alive; then say "FAIL $1: app not running"; FAIL=1; adb shell am start -n $PKG/$ACT.MainActivity >/dev/null 2>&1; sleep 6; else say "ok   $1"; fi
}
SDK=$(adb shell getprop ro.build.version.sdk | tr -d '\r')
if [ "${SDK:-30}" -ge 23 ]; then IO=$(adb install -r -g "$APK" 2>&1); else IO=$(adb install -r "$APK" 2>&1); fi
say "install (Android API $SDK): $(echo "$IO" | tail -2 | tr '\n' ' ')"
adb shell pm list packages $PKG | grep -q "$PKG" || { say "FAIL install: package not on the device"; exit 0; }
for p in ACCESS_FINE_LOCATION ACCESS_COARSE_LOCATION POST_NOTIFICATIONS RECORD_AUDIO BLUETOOTH_CONNECT BLUETOOTH_SCAN; do adb shell pm grant $PKG android.permission.$p >/dev/null 2>&1; done
adb shell settings put global window_animation_scale 0; adb shell settings put global transition_animation_scale 0; adb shell settings put global animator_duration_scale 0
adb logcat -c
adb shell am start -n $PKG/$ACT.MainActivity >/dev/null 2>&1; sleep 40; check 01-start
# search panel
SZ=$(adb shell wm size | grep -o "[0-9]*x[0-9]*" | tail -1); SW=${SZ%x*}; SH=${SZ#*x}
python3 tools/emu/ui.py edit || { adb shell input tap $((SW*30/100)) $((SH*93/100)); sleep 2; python3 tools/emu/ui.py edit; } && { sleep 2; check 02-search-open; python3 tools/emu/ui.py has "Search" && say "ok   Enter button present" || { say "FAIL Enter button not found"; FAIL=1; }; adb shell input text "Dubai"; sleep 2; check 03-typed; python3 tools/emu/ui.py has "Clear" && say "ok   Clear button present" || { say "FAIL Clear button not found"; FAIL=1; }; adb shell input keyevent 4; adb shell input keyevent 4; sleep 1; } || say "note: search box not found"
# Ask AI
python3 tools/emu/ui.py tap "^AI$|Ask|\U0001F916" && { sleep 3; check 04-ask-ai; python3 tools/emu/ui.py edit && { sleep 1; adb shell input text "hello"; sleep 1; shot 05-ask-typed; }; adb shell input keyevent 4; adb shell input keyevent 4; sleep 1; } || say "note: Ask AI button not found"
# menu and settings
python3 tools/emu/ui.py tap "\u2630|Menu" && { sleep 2; check 06-menu; python3 tools/emu/ui.py tap "Settings" && { sleep 3; check 07-settings
  for i in $(seq 1 12); do
    L=$(python3 tools/emu/ui.py rows | grep -v " ✕$\| ←$\|Search settings" | sed -n "${i}p"); [ -z "$L" ] && break
    X=$(echo $L | cut -d' ' -f2); Y=$(echo $L | cut -d' ' -f3); N=$(echo $L | cut -d' ' -f4-)
    adb shell input tap $X $Y; sleep 2; check "08-settings-row-$i"; say "     opened: $N"
    adb shell input keyevent 4; sleep 1
    alive || { adb shell am start -n $PKG/$ACT.SettingsActivity >/dev/null 2>&1; sleep 4; }
  done; }; } || say "note: menu button not found"
adb shell am start -n $PKG/$ACT.MainActivity >/dev/null 2>&1; sleep 4
# monkey stress, 400 events, crashes and ANRs are counted from logcat
adb shell monkey -p $PKG --pct-nav 0 --pct-majornav 0 --pct-appswitch 0 --throttle 300 --ignore-security-exceptions --pct-syskeys 0 -s 214 400 > $OUT/monkey.txt 2>&1
sleep 3; shot 09-after-monkey
grep -q "Events injected: 400" $OUT/monkey.txt && say "ok   monkey finished" || { say "FAIL monkey stopped early"; tail -5 $OUT/monkey.txt | tee -a $R; FAIL=1; }
adb logcat -d > $OUT/logcat.txt 2>&1
C=$(grep -c "FATAL EXCEPTION" $OUT/logcat.txt); A=$(grep -c "ANR in $PKG" $OUT/logcat.txt)
say "crashes: $C  anr: $A"
grep -A12 "FATAL EXCEPTION" $OUT/logcat.txt | head -60 > $OUT/crash.txt
[ "$C" != "0" ] && FAIL=1
[ "$A" != "0" ] && FAIL=1
say "RESULT: $([ $FAIL = 0 ] && echo PASS || echo FAIL)"
exit 0
