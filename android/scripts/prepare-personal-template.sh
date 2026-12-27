#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/../.."
tools="$ANDROID_HOME/build-tools/37.0.0"
directory="android/taskifyPersonal/build/template-artifact"
mkdir -p "$directory"
shopt -s nullglob
apks=(android/taskifyPersonal/build/outputs/apk/personal/release/*-unsigned.apk)
test "${#apks[@]}" -eq 1
target="$directory/task0s-personal-template-unsigned.apk"
cp "${apks[0]}" "$target"
python3 android/scripts/personal-template.py verify-template --apk "$target" > "$directory/zip-boundary.json"
"$tools/aapt2" dump badging "$target" > "$directory/badging.txt"
grep -Eq "^package: name='es.codeoverdose.taskify' versionCode='12' versionName='0.9.6-locales'" "$directory/badging.txt"
grep -Fxq "application-label:'Task0s'" "$directory/badging.txt"
grep -Fq "uses-permission: name='android.permission.INTERNET'" "$directory/badging.txt"
grep -Fq "uses-permission: name='android.permission.POST_NOTIFICATIONS'" "$directory/badging.txt"
if grep -E 'uses-permission:.*(SCHEDULE_EXACT_ALARM|USE_EXACT_ALARM|USE_FULL_SCREEN_INTENT|FOREGROUND_SERVICE|REQUEST_IGNORE_BATTERY_OPTIMIZATIONS|com.google.android.c2dm.permission.RECEIVE)' "$directory/badging.txt"; then
    echo 'Unexpected reminder privilege'; exit 1
fi
if grep -q '^application-debuggable' "$directory/badging.txt"; then echo 'Unexpected debuggable template'; exit 1; fi
"$tools/aapt2" dump xmltree --file AndroidManifest.xml "$target" > "$directory/manifest.txt"
grep -Fq 'android:localeConfig' "$directory/manifest.txt"
grep -Eq "^locales:.*'es'" "$directory/badging.txt"
grep -Eq "^locales:.*'en'" "$directory/badging.txt"
grep -Eq "^locales:.*'fr'" "$directory/badging.txt"
if grep -Fq 'com.google.firebase.provider.FirebaseInitProvider' "$directory/manifest.txt"; then
    echo 'Unexpected automatic Firebase initialization'; exit 1
fi
if "$tools/apksigner" verify "$target" > /dev/null 2>&1; then
    echo 'Unexpected signed template'; exit 1
fi
(
    cd "$directory"
    sha256sum task0s-personal-template-unsigned.apk > SHA256SUMS.txt
)
python3 - "$directory" <<'PY'
import json, os, pathlib, sys
folder = pathlib.Path(sys.argv[1])
boundary = json.loads((folder / "zip-boundary.json").read_text())
assert boundary["configurationPresent"] is False and boundary["signingBlockPresent"] is False
result = {
    "sourceSha": os.environ["SOURCE_SHA"], "workflowRunUrl": os.environ["WORKFLOW_RUN_URL"],
    "packageName": "es.codeoverdose.taskify", "versionCode": 12, "versionName": "0.9.6-locales",
    "unsigned": True, "configurationAbsent": True, "debuggable": False, "autoInitProviderAbsent": True,
    "apkSha256": boundary["apkSha256"], "entries": boundary["entries"]
}
(folder / "template-provenance.json").write_text(json.dumps(result, indent=2) + "\n", encoding="utf-8")
PY
