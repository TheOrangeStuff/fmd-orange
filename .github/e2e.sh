#!/bin/sh
# Runs on the emulator host, from the repository root. Expects the dev and release APKs in apks/.
set -eux
adb install -g apks/dev.apk
adb install apks/test.apk
adb shell appops set io.github.theorangestuff.fmdorange.dev SYSTEM_ALERT_WINDOW allow
adb logcat -c
adb shell am instrument -w -e serverUrl http://10.0.2.2:8080 \
  io.github.theorangestuff.fmdorange.dev.test/androidx.test.runner.AndroidJUnitRunner | tee instrument.txt
mkdir -p out
adb logcat -d > out/logcat.txt
adb pull /sdcard/Android/data/io.github.theorangestuff.fmdorange.dev/files out/ || true
grep -q '^OK (' instrument.txt

# The minified release build must at least start and stay alive
adb install -g apks/release.apk
adb shell am start -W -n io.github.theorangestuff.fmdorange/de.nulide.findmydevice.ui.MainActivity
sleep 6
adb exec-out screencap -p > out/release.png
adb shell pidof io.github.theorangestuff.fmdorange
adb shell dumpsys activity activities | grep -m1 'ResumedActivity.*ui.MainActivity'
