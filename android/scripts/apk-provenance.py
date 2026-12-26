#!/usr/bin/env python3
"""Record public artifact identity. Never reads or exports a signing key or user data."""
import hashlib
import json
import os
import pathlib
import re
import subprocess

root = pathlib.Path(__file__).resolve().parents[1]
apk = root / "app/build/outputs/apk/debug/app-debug.apk"
output = root / "app/build/evidence"
output.mkdir(parents=True, exist_ok=True)
sdk = pathlib.Path(os.environ["ANDROID_HOME"])
apksigner = sdk / "build-tools/37.0.0/apksigner"
aapt = sdk / "build-tools/37.0.0/aapt"
badging = subprocess.check_output([str(aapt), "dump", "badging", str(apk)], text=True)
permissions = subprocess.check_output([str(aapt), "dump", "permissions", str(apk)], text=True)
for permission in ["android.permission.INTERNET", "android.permission.REQUEST_INSTALL_PACKAGES", "android.permission.POST_NOTIFICATIONS", "android.permission.READ_EXTERNAL_STORAGE", "android.permission.WRITE_EXTERNAL_STORAGE"]:
    if permission in permissions:
        raise SystemExit("Unexpected native sandbox permission: " + permission)
if "name='es.codeoverdose.taskify.demo'" not in badging:
    raise SystemExit("Wrong sandbox package")
if "application-label:'Taskify · Prueba'" not in badging:
    raise SystemExit("Missing explicit demo label")
certificates = subprocess.check_output([str(apksigner), "verify", "--print-certs", str(apk)], text=True)
digest = hashlib.sha256(apk.read_bytes()).hexdigest()
metadata = {
    "schemaVersion": 1,
    "purpose": "local-demo-only-not-production",
    "applicationId": "es.codeoverdose.taskify.demo",
    "sourceSha": os.environ.get("SOURCE_SHA", "unrecorded"),
    "workflowRunUrl": os.environ.get("WORKFLOW_RUN_URL", ""),
    "apkSha256": digest,
    "signing": "ephemeral-ci-debug-key-not-a-stable-release-identity",
    "certificateSha256": [line.rsplit(": ", 1)[1].strip().lower() for line in certificates.splitlines() if "certificate SHA-256 digest:" in line],
    "versionCode": 2,
    "googleAuth": False,
    "firebaseProduction": False,
    "webSynchronization": False,
    "physicalAndroidTested": False,
    "minimumSdk": 26,
}
if not metadata["certificateSha256"] or any(not re.fullmatch(r"[a-f0-9]{64}", value) for value in metadata["certificateSha256"]):
    raise SystemExit("No verified signing certificate")
(output / "apk-provenance.json").write_text(json.dumps(metadata, indent=2) + "\n", encoding="utf-8")
(output / "SHA256SUMS.txt").write_text(digest + "  app-debug.apk\n", encoding="utf-8")
print("Native demo provenance recorded for " + metadata["sourceSha"])
