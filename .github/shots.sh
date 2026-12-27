set -x
P=tw.local.lineai
adb install -r -g app/build/outputs/apk/debug/app-debug.apk
adb shell settings put system system_locales zh-Hant-TW
adb shell cmd locale set-app-locales $P --locales zh-Hant-TW
L=$(grep -o 'tw.local.lineai[A-Za-z.]*LineListener' -r app/src/main | head -1)
adb shell cmd notification allow_listener $P/$P.core.LineListener
adb shell appops set $P SYSTEM_ALERT_WINDOW allow
adb shell settings put global sysui_demo_allowed 1
adb shell am broadcast -a com.android.systemui.demo -e command enter
adb shell am broadcast -a com.android.systemui.demo -e command clock -e hhmm 1000
adb shell am broadcast -a com.android.systemui.demo -e command notifications -e visible false
adb shell am broadcast -a com.android.systemui.demo -e command battery -e level 100 -e plugged false
adb shell am start -W -n $P/.ui.MainActivity
sleep 8
mkdir -p shots
for i in $(seq -w 1 22); do
  adb exec-out screencap -p > shots/$i.png
  adb shell input swipe 540 1900 540 900 1500
  sleep 2
done
exit 0
