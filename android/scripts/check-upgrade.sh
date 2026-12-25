#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
mkdir -p app/build/evidence
package="es.codeoverdose.taskify.demo"
runner="$package.test/androidx.test.runner.AndroidJUnitRunner"
instrument() {
  local phase="$1"
  adb shell am instrument -w -e class "$package.UpgradeSmokeTest" -e phase "$phase" "$runner" | tee "app/build/evidence/upgrade-$phase.txt"
  grep -F 'OK (1 test)' "app/build/evidence/upgrade-$phase.txt"
  if grep -E 'FAILURES|INSTRUMENTATION_FAILED|INSTRUMENTATION_ABORTED' "app/build/evidence/upgrade-$phase.txt"; then exit 1; fi
}
# Preserve the required synthetic UI screenshot before clearing the sandbox.
adb pull "/sdcard/Android/data/$package/files/evidence" app/build/evidence/ui
test -s app/build/evidence/ui/native-task-journey.png
# Instrumentation UI tests have finished; use a clean synthetic sandbox for this two-version test.
adb shell pm clear "$package"
instrument seed
adb shell am force-stop "$package"
gradle --no-daemon :app:assembleDebug -PdemoVersionCode=2
adb install -r app/build/outputs/apk/debug/app-debug.apk
instrument verify
adb shell dumpsys package "$package" | grep 'versionCode=2 '
