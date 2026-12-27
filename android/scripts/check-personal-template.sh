#!/usr/bin/env bash
set -Eeuo pipefail
trap 'echo "Synthetic template probe failed at script line $LINENO" >&2' ERR
cd "$(dirname "$0")/../.."
tools="$ANDROID_HOME/build-tools/37.0.0"
package="es.codeoverdose.taskify"
template="android/taskifyPersonal/build/template-artifact/task0s-personal-template-unsigned.apk"
evidence="android/taskifyPersonal/build/evidence"
mkdir -p "$evidence"
work="$(mktemp -d "${RUNNER_TEMP:-/tmp}/task0s-synthetic-template.XXXXXX")"
chmod 700 "$work"
trap 'rm -rf "$work"' EXIT
helper="android/scripts/personal-template.py"
original_sha="$(sha256sum "$template" | cut -d ' ' -f1)"
python3 "$helper" verify-template --apk "$template" >/dev/null
# Only a synthetic throwaway certificate inside this ephemeral CI runner.
keytool -genkeypair -noprompt -storetype PKCS12 -keystore "$work/fixture.p12" \
    -storepass synthetic-ci-only -keypass synthetic-ci-only -alias synthetic-fixture \
    -keyalg RSA -keysize 2048 -validity 2 -dname 'CN=Task0s synthetic CI'
keytool -exportcert -keystore "$work/fixture.p12" -storepass synthetic-ci-only \
    -alias synthetic-fixture -file "$work/fixture.der"
fixture_sha="$(sha256sum "$work/fixture.der" | cut -d ' ' -f1)"
echo 'Synthetic certificate exported; preparing negative and matching assets'
python3 - "$work" "$fixture_sha" <<'PY'
import json, pathlib, sys
folder = pathlib.Path(sys.argv[1])
fields = {"schemaVersion": 1, "applicationId": "es.codeoverdose.taskify",
          "projectId": "synthetic-template", "projectNumber": "123456",
          "firebaseApplicationId": "1:123456:android:synthetic",
          "webOAuthClientId": "123456-synthetic.apps.googleusercontent.com",
          "apiKey": "synthetic-not-a-key-123456", "ownerFirebaseUid": "synthetic-firebase-owner",
          "ownerGoogleSubject": "synthetic-google-owner", "signingSha256": sys.argv[2]}
(folder / "matching.json").write_text(json.dumps(fields), encoding="utf-8")
fields["signingSha256"] = "00" * 32
(folder / "wrong.json").write_text(json.dumps(fields), encoding="utf-8")
(folder / "malformed.json").write_bytes(b'{"schemaVersion":1,"schemaVersion":1,')
PY
python3 "$helper" inject --template "$template" --template-sha256 "$original_sha" \
    --config "$work/matching.json" --out "$work/matching-unsigned.apk" >/dev/null
python3 "$helper" inject --template "$template" --template-sha256 "$original_sha" \
    --config "$work/wrong.json" --out "$work/wrong-unsigned.apk" >/dev/null
if python3 "$helper" inject --template "$template" --template-sha256 "$original_sha" \
    --config "$work/malformed.json" --out "$work/rejected.apk" >/dev/null 2>&1; then
    echo 'Malformed configuration unexpectedly accepted'; exit 1
fi
test ! -e "$work/rejected.apk"
echo 'Exact synthetic asset injection and malformed rejection passed'
# Explicit negative-fixture construction ONLY, never the private injection helper.
# The installed real runtime must independently reject even a correctly signed
# APK with a deliberately malformed asset.
python3 - "$template" "$work" <<'PY'
import pathlib, shutil, sys, zipfile
folder = pathlib.Path(sys.argv[2])
out = folder / "malformed-unsigned.apk"
shutil.copyfile(sys.argv[1], out)
with zipfile.ZipFile(out, "a") as archive:
    archive.writestr("assets/task0s/personal-config-v1.json", (folder / "malformed.json").read_bytes(),
                    compress_type=zipfile.ZIP_STORED)
PY

sign() {
    local source="$1" base="$2"
    echo "Align synthetic $base APK"
    "$tools/zipalign" -P 16 -f 4 "$source" "$work/$base-aligned.apk"
    echo "Sign synthetic $base APK with throwaway certificate"
    "$tools/apksigner" sign --ks "$work/fixture.p12" --ks-key-alias synthetic-fixture \
        --ks-pass pass:synthetic-ci-only --key-pass pass:synthetic-ci-only \
        --v1-signing-enabled false --v2-signing-enabled true --v3-signing-enabled true \
        --v4-signing-enabled false --out "$work/$base-signed.apk" "$work/$base-aligned.apk"
    echo "Verify alignment and certificate for synthetic $base APK"
    if ! "$tools/zipalign" -c -P 16 4 "$work/$base-signed.apk"; then
        "$tools/zipalign" -c -P 16 -v 4 "$work/$base-signed.apk" || true
        echo 'Signed fixture lost required alignment'; return 1
    fi
    "$tools/apksigner" verify --verbose --print-certs "$work/$base-signed.apk" > "$work/$base-certs.txt"
    # Logs are only the synthetic certificate, never private keys or real metadata.
    python3 - "$work/$base-certs.txt" "$fixture_sha" <<'PY'
import pathlib, re, sys
report = pathlib.Path(sys.argv[1]).read_text(encoding="utf-8")
certs = [re.sub(r"[^0-9a-fA-F]", "", line.rsplit(": ", 1)[1]).lower()
         for line in report.splitlines() if "certificate SHA-256 digest:" in line]
if certs != [sys.argv[2].lower()]:
    print("Synthetic certificate mismatch; verifier report:\n" + report)
    raise SystemExit(1)
PY
    # Verify each supported platform interval cryptographically instead of assuming
    # a verifier checking the newest platform will mark every older scheme used.
    "$tools/apksigner" verify --verbose --min-sdk-version 26 --max-sdk-version 27 "$work/$base-signed.apk" > "$work/$base-v2.txt"
    "$tools/apksigner" verify --verbose --min-sdk-version 28 --max-sdk-version 37 "$work/$base-signed.apk" > "$work/$base-v3.txt"
    if ! grep -Fq 'Verified using v2 scheme (APK Signature Scheme v2): true' "$work/$base-v2.txt" ||
        ! grep -Fq 'Verified using v3 scheme (APK Signature Scheme v3): true' "$work/$base-v3.txt" ||
        ! grep -Fq 'Verified using v1 scheme (JAR signing): false' "$work/$base-certs.txt"; then
        cat "$work/$base-v2.txt" "$work/$base-v3.txt" "$work/$base-certs.txt"
        echo 'Expected v2/v3-only verification not observed'; return 1
    fi
    test ! -e "$work/$base-signed.apk.idsig"
    echo "Synthetic $base signature verified"
}

sign "$template" absent
for mode in malformed wrong matching; do sign "$work/$mode-unsigned.apk" "$mode"; done
for mode in wrong matching; do
    python3 "$helper" verify --template "$template" --template-sha256 "$original_sha" \
        --config "$work/$mode.json" --apk "$work/$mode-aligned.apk" >/dev/null
    python3 "$helper" verify --template "$template" --template-sha256 "$original_sha" \
        --config "$work/$mode.json" --apk "$work/$mode-signed.apk" --signed >/dev/null
done
# Verify that negative fixture align/sign did not alter code, manifest or resources either.
python3 - "$helper" "$template" "$work" <<'PY'
import importlib.util, pathlib, sys
spec = importlib.util.spec_from_file_location("template_helper", sys.argv[1]); m = importlib.util.module_from_spec(spec)
sys.modules[spec.name] = m; spec.loader.exec_module(m)
source = m.inspect(sys.argv[2]); directory = pathlib.Path(sys.argv[3])
for kind in ("aligned", "signed"):
    absent = m.inspect(directory / ("absent-" + kind + ".apk"), signed=kind == "signed")
    assert absent.entries == source.entries
    malformed = m.inspect(directory / ("malformed-" + kind + ".apk"), signed=kind == "signed", config_expected=True)
    m.compare(source, malformed, (directory / "malformed.json").read_bytes())
PY

echo 'Aligned and signed synthetic APK contents verified; entering offline device probes'
# A real nondebuggable release launcher, always OFFLINE in this synthetic
# experiment. Never click the Google chooser or operate on production data.
adb shell cmd connectivity airplane-mode enable
adb shell svc wifi disable
adb shell svc data disable
test "$(adb shell settings get global airplane_mode_on | tr -d '\r')" = 1
if adb shell pm path "$package.test" | grep -q '^package:'; then adb uninstall "$package.test"; fi
if adb shell pm path "$package" | grep -q '^package:'; then adb uninstall "$package"; fi
first_install() {
    adb shell dumpsys package "$package" | tr -d '\r' | awk '/firstInstallTime=/{if(!found){print;found=1}}'
}
assert_state() {
    local expected="$1" name="$2" locale="${3:-es}"
    adb shell am force-stop "$package"
    adb shell am start -W -n "$package/es.codeoverdose.taskify.personal.PersonalActivity" >/dev/null
    for _ in $(seq 1 20); do
        if adb shell uiautomator dump /sdcard/task0s-template-probe.xml >/dev/null 2>&1 &&
            adb exec-out cat /sdcard/task0s-template-probe.xml > "$work/current.xml" &&
            python3 - "$work/current.xml" "$expected" "$locale" <<'PY'
import sys, xml.etree.ElementTree as ET
root = ET.parse(sys.argv[1]).getroot()
texts = {value for node in root.iter() for value in (node.get("text"), node.get("content-desc")) if value}
labels = {
    "es": ("CONFIGURACIÓN NO VERIFICADA", "Conexión no disponible", "CUENTA GOOGLE · ACCESO PERSONAL",
           "Sin sesión iniciada", "Continuar con Google", ("Pendientes", "Completadas", "Historial", "Nueva tarea", "Añadir tarea")),
    "fr": ("CONFIGURATION NON VÉRIFIÉE", "Connexion indisponible", "COMPTE GOOGLE · ACCÈS PERSONNEL",
           "Non connecté", "Continuer avec Google", ("À faire", "Terminées", "Historique", "Nouvelle tâche", "Ajouter une tâche")),
}
badge, title, accepted, signed_out, login, forbidden = labels[sys.argv[3]]
closed = badge in texts and title in texts
ready = accepted in texts and signed_out in texts and login in texts
assert not any(text in texts for text in forbidden)
if sys.argv[2] == "closed":
    assert closed and not ready and login not in texts
else:
    assert ready and not closed
PY
        then
            # A real accessibility dump was confirmed before capture of the rendered frame.
            adb exec-out screencap -p > "$evidence/synthetic-personal-template-$name.png"
            test -s "$evidence/synthetic-personal-template-$name.png"
            return
        fi
        sleep 1
    done
    echo "Expected synthetic $name launcher state not observed"; return 1
}
adb install "$work/absent-signed.apk"
adb shell cmd locale set-app-locales "$package" --user 0 --locales es
adb shell cmd locale get-app-locales "$package" --user 0 | grep -F " [es]"
adb shell dumpsys package "$package" | grep 'versionCode=12 '
initial="$(first_install)"
test -n "$initial"
assert_state closed absent
for mode in malformed wrong; do
    adb install -r "$work/$mode-signed.apk"
    assert_state closed "$mode"
done
adb install -r "$work/matching-signed.apk"
assert_state ready matching
test "$(first_install)" = "$initial"
adb shell cmd locale set-app-locales "$package" --user 0 --locales fr
adb shell cmd locale get-app-locales "$package" --user 0 | grep -F " [fr]"
assert_state ready matching-fr fr

# Compile a separate synthetic version 13, never modify an APK manifest or the
# copied, verified version-12 public artifact. No test behavior is in the runtime.
gradle -p android --no-daemon :taskifyPersonal:assemblePersonalRelease \
    -PtaskifyPersonalTemplate=true -PtaskifyPersonalTemplateUpgradeProbe=13
shopt -s nullglob
v13=(android/taskifyPersonal/build/outputs/apk/personal/release/*-unsigned.apk)
test "${#v13[@]}" -eq 1
cp "${v13[0]}" "$work/v13-template.apk"
"$tools/aapt2" dump badging "$work/v13-template.apk" | grep -E "^package: name='es.codeoverdose.taskify' versionCode='13'"
v13sha="$(sha256sum "$work/v13-template.apk" | cut -d ' ' -f1)"
python3 "$helper" inject --template "$work/v13-template.apk" --template-sha256 "$v13sha" \
    --config "$work/matching.json" --out "$work/v13-unsigned.apk" >/dev/null
sign "$work/v13-unsigned.apk" v13
python3 "$helper" verify --template "$work/v13-template.apk" --template-sha256 "$v13sha" \
    --config "$work/matching.json" --apk "$work/v13-aligned.apk" >/dev/null
python3 "$helper" verify --template "$work/v13-template.apk" --template-sha256 "$v13sha" \
    --config "$work/matching.json" --apk "$work/v13-signed.apk" --signed >/dev/null
adb install -r "$work/v13-signed.apk"
adb shell dumpsys package "$package" | grep 'versionCode=13 '
test "$(first_install)" = "$initial"
adb shell cmd locale get-app-locales "$package" --user 0 | grep -F " [fr]"
assert_state ready upgraded-fr fr
adb shell cmd locale set-app-locales "$package" --user 0 --locales es
assert_state ready upgraded
test "$(sha256sum "$template" | cut -d ' ' -f1)" = "$original_sha"
printf '%s\n' '{"offline":true,"absentClosed":true,"malformedClosed":true,"wrongSignerClosed":true,"matchingReadyWithoutLogin":true,"signerMatched":true,"onlyV2V3":true,"entriesPreserved":true,"version12To13SameInstall":true,"localePreferenceRetained":true,"otherPreferencesNotExercised":true,"publicTemplateUnchanged":true}' \
    > "$evidence/synthetic-personal-template-contract.json"
adb shell am force-stop "$package"
adb uninstall "$package"
adb shell rm -f /sdcard/task0s-template-probe.xml
