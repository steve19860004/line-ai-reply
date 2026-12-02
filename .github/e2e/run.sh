#!/usr/bin/env bash
# 在模擬器上跑「假 LINE」自動測試，回覆率必須 100% 才算通過。
set -x
APP=app/build/outputs/apk/debug/app-debug.apk
FAKE=fakeline/build/outputs/apk/debug/fakeline-debug.apk

adb install -r -g "$FAKE"
adb install -r "$APP"
adb shell pm grant jp.naver.line.android android.permission.POST_NOTIFICATIONS || true
adb shell pm grant tw.local.lineai android.permission.POST_NOTIFICATIONS || true

# 寫入測試設定：全自動送出、假 AI 伺服器、延遲 1 秒
adb push .github/e2e/lineai.xml /data/local/tmp/lineai.xml
adb shell chmod 644 /data/local/tmp/lineai.xml
adb shell run-as tw.local.lineai mkdir -p shared_prefs
adb shell run-as tw.local.lineai cp /data/local/tmp/lineai.xml shared_prefs/lineai.xml

# 開通知讀取權限（等同手動到設定打勾）
adb shell cmd notification allow_listener tw.local.lineai/tw.local.lineai.core.LineListener
# 開無障礙備援、螢幕保持亮著不鎖
adb shell settings put secure enabled_accessibility_services tw.local.lineai/tw.local.lineai.core.LineA11y
adb shell settings put secure accessibility_enabled 1
adb shell svc power stayon true
adb shell input keyevent KEYCODE_WAKEUP
adb shell wm dismiss-keyguard
sleep 10

adb logcat -c
adb shell am start -n jp.naver.line.android/.SimActivity

for i in $(seq 1 200); do
  if adb logcat -d -s FAKELINE:* | grep -q "DONE"; then break; fi
  sleep 2
done

adb logcat -d -s FAKELINE:* > fakeline.log
adb logcat -d -s LINEAI:* > lineai.log
echo "======== 假 LINE 結果 ========"
cat fakeline.log
echo "======== LINE AI 回覆 事件 ========"
cat lineai.log
grep -q "PASS" fakeline.log || exit 1
# 每一則都要拿到 LINE 的送出確認，不能有「沒有確認送出」
if grep -q "改通知你手動送" lineai.log; then echo "有回覆沒送成功"; exit 1; fi
grep -q "用無障礙送出" lineai.log || { echo "無障礙備援沒被測到"; exit 1; }
grep -q "已經在對話裡了，不重送" lineai.log || { echo "不重送的情況沒被測到"; exit 1; }
grep -c "LINE 已確認送出" lineai.log
