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
# resource ID to the generated locale-config resource table entry and every
# actual versioned compiled XML value, rather than guessing source paths.
"$tools/aapt2" dump resources "$target" > "$directory/resources.txt"
python3 - "$directory" "$target" <<'PY2'
import json, pathlib, re, sys, zipfile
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
values = re.findall(r'^[ \t]*\(([^)\r\n]*)\)[ \t]+\(file\)[ \t]+(res/[^\s]+\.xml)(?:[ \t]+type=XML)?', block, flags=re.M)
variants = [(qualifier or "default", path) for qualifier, path in values]
# AAPT2 emits both an older-compatible and a newer API resource when
# defaultLocale was introduced. Prove ALL file values, not just one chosen path.
assert sorted(path for _, path in variants) == sorted(paths), (variants, paths)
assert len(variants) >= 2 and len({q for q, _ in variants}) == len(variants), variants
assert len(set(paths)) == len(paths), paths
assert sum(q == "default" for q, _ in variants) == 1, variants
assert all(q == "default" or re.fullmatch(r"v[0-9]+", q) for q, _ in variants), variants
assert any(q != "default" and int(q[1:]) >= 35 for q, _ in variants), variants
with zipfile.ZipFile(sys.argv[2]) as apk:
    assert all(apk.namelist().count(path) == 1 for path in paths), paths
print("Verified manifest locale-config reference " + resource_id + ": " + repr(variants))
(folder / "locale-variants.json").write_text(json.dumps({"resourceId":resource_id, "variants":variants}), encoding="utf-8")
(folder / "locale-variants.tsv").write_text("".join(f"{i}\t{q}\t{path}\n" for i, (q, path) in enumerate(variants)), encoding="utf-8")
PY2
while IFS=$'\t' read -r index qualifier locale_xml; do
    "$tools/aapt2" dump xmltree --file "$locale_xml" "$target" > "$directory/locale-config-$index.txt"
done < "$directory/locale-variants.tsv"
# Keep the safe actual locale-only dump even on a strict assertion failure.
# Do not copy release manifest/configuration or the full resource table.
locale_evidence="android/taskifyPersonal/build/evidence/locale-binary"
mkdir -p "$locale_evidence"
cp "$directory/locale-variants.json" "$directory"/locale-config-*.txt "$locale_evidence/"
python3 - "$directory" "$locale_evidence" <<'PY2'
import json, pathlib, re, sys
folder = pathlib.Path(sys.argv[1])
evidence = pathlib.Path(sys.argv[2])
manifest_link = json.loads((folder / "locale-variants.json").read_text())
badging = (folder / "badging.txt").read_text()
line = next(line for line in badging.splitlines() if line.startswith("locales:"))
(evidence / "packaged-locales.txt").write_text(line + "\n", encoding="utf-8")
verified = []
namespace = r'(?:http://schemas\.android\.com/apk/res/)?android:'
for index, (qualifier, path) in enumerate(manifest_link["variants"]):
    config = (folder / f"locale-config-{index}.txt").read_text()
    tags = re.findall(r'A:\s+' + namespace + r'name(?:\([^)]+\))?="([^"]+)"', config)
    assert sorted(tags) == ["en", "es", "fr"], (qualifier, tags)
    defaults = re.findall(r'A:\s+' + namespace + r'defaultLocale(?:\([^)]+\))?="([^"]+)"', config)
    # LocaleConfig.getDefaultLocale() is nullable, even on API 35+.
    # AGP may intentionally omit this optional metadata in a versioned XML
    # (Android 15 locale mitigation). No variant may declare another default.
    assert defaults in ([], ["es"]), (qualifier, defaults)
    verified.append({"configuration":qualifier, "binaryXmlPath":path, "declaredLocaleTags":sorted(tags),
                     "defaultLocale":defaults[0] if defaults else None})
# Require actual Spanish default metadata in at least one generated value;
# this does not assert that every Android API reports a non-null default.
assert any(value["defaultLocale"] == "es" for value in verified), verified
packaged = set(re.findall(r"'([^']+)'", line)) - {"--_--"}
assert packaged == {"es", "en", "fr"}, packaged
proof = {"generatedCompiledLocaleConfig": True, "manifestReferenceVerified": True,
         "resourceId":manifest_link["resourceId"], "variants":verified, "declaredLocaleTags":["en","es","fr"],
         "packagedLocales":sorted(packaged)}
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
