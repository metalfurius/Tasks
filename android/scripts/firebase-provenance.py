#!/usr/bin/env python3
"""Inspect only public APK metadata; never read signing keys or real account data."""
import hashlib
import json
import os
import pathlib
import re
import subprocess

root = pathlib.Path(__file__).resolve().parents[1]
apk = root / "firebaseSandbox/build/outputs/apk/debug/firebaseSandbox-debug.apk"
output = root / "firebaseSandbox/build/evidence"
output.mkdir(parents=True, exist_ok=True)
sdk = pathlib.Path(os.environ["ANDROID_HOME"]) / "build-tools/37.0.0"
badging = subprocess.check_output([str(sdk / "aapt"), "dump", "badging", str(apk)], text=True)
permissions = subprocess.check_output([str(sdk / "aapt"), "dump", "permissions", str(apk)], text=True)
if "name='es.codeoverdose.taskify.emulator'" not in badging or "application-label:'Taskify · Emulador'" not in badging:
    raise SystemExit("Unexpected emulator-only APK identity")
if "android.permission.INTERNET" not in permissions:
    raise SystemExit("Missing local-emulator transport permission")
for permission in ["POST_NOTIFICATIONS", "REQUEST_INSTALL_PACKAGES", "READ_EXTERNAL_STORAGE", "WRITE_EXTERNAL_STORAGE", "READ_CONTACTS", "ACCESS_FINE_LOCATION", "CAMERA", "RECORD_AUDIO"]:
    if "android.permission." + permission in permissions:
        raise SystemExit("Unexpected permission in emulator sandbox")
certificates = subprocess.check_output([str(sdk / "apksigner"), "verify", "--print-certs", str(apk)], text=True)
fingerprints = [line.rsplit(": ", 1)[1].strip().lower() for line in certificates.splitlines() if "certificate SHA-256 digest:" in line]
if not fingerprints or any(not re.fullmatch(r"[a-f0-9]{64}", value) for value in fingerprints):
    raise SystemExit("Unverified or malformed public signing certificate")
digest = hashlib.sha256(apk.read_bytes()).hexdigest()
metadata = {
    "schemaVersion": 1,
    "purpose": "firebase-local-emulator-only-not-production",
    "applicationId": "es.codeoverdose.taskify.emulator",
    "sourceSha": os.environ["SOURCE_SHA"],
    "workflowRunUrl": os.environ["WORKFLOW_RUN_URL"],
    "apkSha256": digest,
    "signing": "ephemeral-ci-debug-key-not-stable-release-identity",
    "certificateSha256": fingerprints,
    "versionCode": 1, "minimumSdk": 26, "androidRuntimeTested": 36,
    "googleAuth": False, "firebaseProduction": False, "physicalAndroidTested": False,
    "emulatedFirebaseProject": "demo-taskify-native",
    "network": "fixed-emulator-host-10.0.2.2-auth9099-firestore8080",
}
(output / "apk-provenance.json").write_text(json.dumps(metadata, indent=2) + "\n", encoding="utf-8")
(output / "SHA256SUMS.txt").write_text(digest + "  firebaseSandbox-debug.apk\n", encoding="utf-8")
print("Firebase emulator APK public provenance recorded")
