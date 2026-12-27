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
# Release resources have shortened ZIP paths. Bind the manifest's actual
# resource ID to the generated locale-config resource table entry and its
# unique compiled XML file, rather than guessing a source resource path.
"$tools/aapt2" dump resources "$target" > "$directory/resources.txt"
locale_xml="$(python3 - "$directory" "$target" <<'PY2'
import pathlib, re, sys, zipfile
folder = pathlib.Path(sys.argv[1])
table = (folder / "resources.txt").read_text()
manifest = (folder / "manifest.txt").read_text()
blocks = re.split(r'(?=^\s*resource\s+0x[0-9a-fA-F]+\s+)', table, flags=re.M)
matches = []
for block in blocks:
    header = re.match(r'\s*resource\s+(0x[0-9a-fA-F]+)\s+(?:[\w.]+:)?xml/_generated_res_locale_config(?:\s|$)', block)
    if header:
        matches.append((header.group(1).lower(), block))
assert len(matches) == 1, "Expected one generated locale-config resource"
resource_id, block = matches[0]
references = re.findall(
    r'A:\s+(?:http://schemas\.android\.com/apk/res/)?android:localeConfig(?:\([^)]+\))?\s*=\s*(?:@|\(type\s+0x0?1\)\s*)(0x[0-9a-fA-F]+)',
    manifest,
)
assert [ref.lower() for ref in references] == [resource_id], (resource_id, references)
paths = re.findall(r'\(file\)\s+(res/[^\s]+\.xml)(?:\s+type=XML)?', block)
assert len(paths) == 1, paths
with zipfile.ZipFile(sys.argv[2]) as apk:
    assert apk.namelist().count(paths[0]) == 1, paths
print(paths[0])
PY2
)"
"$tools/aapt2" dump xmltree --file "$locale_xml" "$target" > "$directory/locale-config.txt"
mkdir -p android/taskifyPersonal/build/evidence
python3 - "$directory" "$locale_xml" <<'PY2'
import json, pathlib, re, sys
folder = pathlib.Path(sys.argv[1])
config = (folder / "locale-config.txt").read_text()
tags = re.findall(r'A:\s+(?:http://schemas\.android\.com/apk/res/)?android:name(?:\([^)]+\))?="([^"]+)"', config)
assert sorted(tags) == ["en", "es", "fr"], tags
badging = (folder / "badging.txt").read_text()
line = next(line for line in badging.splitlines() if line.startswith("locales:"))
packaged = set(re.findall(r"'([^']+)'", line)) - {"--_--"}
assert packaged == {"es", "en", "fr"}, packaged
proof = {"generatedCompiledLocaleConfig": True, "manifestReferenceVerified": True,
         "binaryXmlPath": sys.argv[2], "declaredLocaleTags": sorted(tags), "packagedLocales": sorted(packaged)}
pathlib.Path("android/taskifyPersonal/build/evidence/locale-template-config-contract.json").write_text(
    json.dumps(proof, indent=2) + "\n", encoding="utf-8")
PY2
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
