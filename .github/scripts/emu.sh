#!/usr/bin/env bash
# Runs inside the emulator step. Collects everything in out/ and exits non-zero if anything failed.
set -u
mkdir -p out
R=out/results.txt
fail=0
step() { echo "== $*" | tee -a "$R"; }

adb shell wm size 1080x2340
adb shell wm density 450
adb shell settings put global stay_on_while_plugged_in 7
adb shell settings put secure immersive_mode_confirmations confirmed
adb shell input keyevent 82
# A software-rendered emulator can report its own launcher as not responding and cover the app.
# Hide those dialogs (a PureCam ANR or crash is still found in logcat below) and let boot settle.
adb shell settings put global hide_error_dialogs 1
adb shell pm disable-user --user 0 com.google.android.googlequicksearchbox >/dev/null || true
adb shell input keyevent HOME
sleep 45

# streamed, so it is complete even if the emulator dies
adb logcat -v time > out/logcat_live.txt 2>&1 &
(while sleep 5; do date +%T; free -m | sed -n 2p; ps -eo rss,etimes,comm --sort=-rss | head -4; done) > out/host_memory.txt 2>&1 &
step "release (shrunk) build smoke test"
adb install -r apk/release-x86_64.apk >/dev/null || fail=1
python3 -I .github/scripts/smoke.py 2>&1 | tee -a "$R"
if [ "${PIPESTATUS[0]}" != 0 ]; then step "FAILURES (release build), instrumented tests skipped"; exit 1; fi
adb uninstall io.github.purecam >/dev/null

adb install -r -g app/build/outputs/apk/debug/app-debug.apk >/dev/null || fail=1
adb install -r -g app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk >/dev/null || fail=1

run() { # class tag
  step "instrumented $1 $2"
  adb logcat -c
  timeout 1000 adb shell am instrument -w -e class "io.github.purecam.$1" ${2:+-e tag $2} \
    io.github.purecam.test/androidx.test.runner.AndroidJUnitRunner > out/instr_$1$2.txt 2>&1 || echo "timed out or failed: $1 $2" >> out/instr_$1$2.txt
  adb logcat -d > out/logcat_$1$2.txt
  grep -E "^OK|^FAILURES|^Tests run|^[0-9]+\) |Error in|AssertionError|timed out|not on screen|Exception:|Process crashed|INSTRUMENTATION_RESULT" out/instr_$1$2.txt | head -60 | tee -a "$R"
  grep -q "^OK (" out/instr_$1$2.txt || fail=1
  if grep -E -A12 "FATAL EXCEPTION|ANR in io.github.purecam" out/logcat_$1$2.txt | head -60 | tee -a "$R" | grep -q .; then fail=1; fi
}
run EmulatorTest ""
mkdir -p out/photos && adb pull /sdcard/DCIM/PureCam/. out/photos/ >/dev/null; rm -f out/photos/*.mp4 out/photos/*.dng
run S21LayoutTest ""
adb shell settings put system font_scale 1.3
run S21LayoutTest _large
adb shell settings put system font_scale 1.0

adb pull /sdcard/Android/data/io.github.purecam/files/shots/. out/ >/dev/null || fail=1
step "test notes"
cat out/notes*.txt | grep -v "^zoom " | tee -a "$R"
step "zoom requests (S21 layout)"
grep -h "PureCamZoom" out/logcat_S21LayoutTest.txt | head -80 > out/zoom_requests.txt
echo "$(wc -l < out/zoom_requests.txt) lines in zoom_requests.txt" | tee -a "$R"
[ $fail = 0 ] && step "ALL PASSED" || step "FAILURES"
exit $fail
