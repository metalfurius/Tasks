#!/usr/bin/env python3
"""Check the unconfigured test APK; upload only public evidence, never the APK/key/config."""
import hashlib
import json
import os
import pathlib
import re
import subprocess

root = pathlib.Path(__file__).resolve().parents[1]
apk = root / "taskify/build/outputs/apk/debug/taskify-debug.apk"
output = root / "taskify/build/evidence"
output.mkdir(parents=True, exist_ok=True)
sdk = pathlib.Path(os.environ["ANDROID_HOME"]) / "build-tools/37.0.0"
badging = subprocess.check_output([str(sdk / "aapt"), "dump", "badging", str(apk)], text=True)
permissions = subprocess.check_output([str(sdk / "aapt"), "dump", "permissions", str(apk)], text=True)
manifest = subprocess.check_output([str(sdk / "aapt"), "dump", "xmltree", str(apk), "AndroidManifest.xml"], text=True)
resources = subprocess.check_output([str(sdk / "aapt"), "dump", "resources", str(apk)], text=True)
if ("name='es.codeoverdose.taskify'" not in badging or "application-label:'Taskify · Candidato'" not in badging
        or "versionName='0.3-candidate-unconfigured'" not in badging):
    raise SystemExit("Unexpected candidate APK identity")
for permission in ["INTERNET", "GET_ACCOUNTS", "ACCESS_NETWORK_STATE", "POST_NOTIFICATIONS", "REQUEST_INSTALL_PACKAGES", "READ_EXTERNAL_STORAGE", "WRITE_EXTERNAL_STORAGE", "READ_CONTACTS", "ACCESS_FINE_LOCATION", "CAMERA", "RECORD_AUDIO"]:
    if "android.permission." + permission in permissions:
        raise SystemExit("Unexpected permission in the unconfigured candidate")
if "FirebaseInitProvider" in manifest or "firebaseinitprovider" in manifest:
    raise SystemExit("Candidate must not auto-initialize Firebase")
for name in ["google_app_id", "default_web_client_id", "gcm_defaultSenderId", "google_api_key", "google_storage_bucket"]:
    if re.search(r"\b" + re.escape(name) + r"\b", resources):
        raise SystemExit("Candidate contains a Firebase/Google configuration resource")
certs = subprocess.check_output([str(sdk / "apksigner"), "verify", "--print-certs", str(apk)], text=True)
fingerprints = [line.rsplit(": ", 1)[1].strip().lower() for line in certs.splitlines() if "certificate SHA-256 digest:" in line]
if not fingerprints or any(not re.fullmatch(r"[a-f0-9]{64}", value) for value in fingerprints):
    raise SystemExit("Unverified or malformed candidate signing certificate")
if not (output / "candidate-unconfigured.png").is_file():
    raise SystemExit("Missing actual candidate launcher screenshot")
metadata = {
    "schemaVersion": 1,
    "purpose": "unconfigured-candidate-debug-only-not-user-release",
    "applicationId": "es.codeoverdose.taskify",
    "sourceSha": os.environ["SOURCE_SHA"],
    "workflowRunUrl": os.environ["WORKFLOW_RUN_URL"],
    "apkSha256": hashlib.sha256(apk.read_bytes()).hexdigest(),
    "certificateSha256": fingerprints,
    "signing": "ephemeral-ci-debug-key-not-stable-release-identity",
    "candidateConfigured": False, "firebaseProduction": False, "googleAuth": False,
    "internetPermission": False, "productionReleaseVariant": False, "apkPublished": False,
    "androidRuntimeTested": 36, "minimumSdk": 26, "physicalAndroidTested": False,
}
(output / "candidate-provenance.json").write_text(json.dumps(metadata, indent=2) + "\n", encoding="utf-8")
print("Unconfigured native candidate verified; only evidence is published.")
