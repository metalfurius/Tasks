#!/usr/bin/env python3
import hashlib
import importlib.util
import json
import pathlib
import struct
import sys
import tempfile
import unittest
import warnings
import zipfile

SPEC = importlib.util.spec_from_file_location("personal_template", pathlib.Path(__file__).with_name("personal-template.py"))
tool = importlib.util.module_from_spec(SPEC)
sys.modules[SPEC.name] = tool
SPEC.loader.exec_module(tool)


class PersonalTemplateTests(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.directory = pathlib.Path(self.temp.name)
        self.template = self.directory / "pristine.apk"
        self.config = self.directory / "config.json"
        self.make(self.template)
        self.fields = {
            "schemaVersion": 1, "applicationId": "es.codeoverdose.taskify", "projectId": "synthetic-template",
            "projectNumber": "123456", "firebaseApplicationId": "1:123456:android:synthetic",
            "webOAuthClientId": "123456-synthetic.apps.googleusercontent.com", "apiKey": "synthetic-not-a-key-123456",
            "ownerFirebaseUid": "synthetic-firebase-owner", "ownerGoogleSubject": "synthetic-google-owner",
            "signingSha256": "ab" * 32,
        }
        self.config.write_text(json.dumps(self.fields), encoding="utf-8")

    def tearDown(self):
        self.temp.cleanup()

    def make(self, path, extras=()):
        with warnings.catch_warnings():
            warnings.simplefilter("ignore", UserWarning)
            with zipfile.ZipFile(path, "w") as z:
                z.writestr("AndroidManifest.xml", b"synthetic manifest", compress_type=zipfile.ZIP_STORED)
                z.writestr("classes.dex", b"synthetic dex" * 12, compress_type=zipfile.ZIP_DEFLATED)
                z.writestr("res/drawable/icon.xml", b"synthetic vector")
                for name, data in extras:
                    z.writestr(name, data)

    def signed_block(self, path):
        # A fake structural block only. The actual CI separately verifies real
        # throwaway signatures with Android's apksigner and installs the binaries.
        data = path.read_bytes()
        end = data.rfind(b"PK\x05\x06")
        central = struct.unpack_from("<I", data, end + 16)[0]
        payload = struct.pack("<QI", 4, 0x7109871A)
        size = len(payload) + 24
        block = struct.pack("<Q", size) + payload + struct.pack("<Q", size) + tool.APK_MAGIC
        out = bytearray(data[:central] + block + data[central:])
        struct.pack_into("<I", out, end + len(block) + 16, central + len(block))
        path.write_bytes(out)

    def test_exact_asset_injection_and_signed_structure_comparison(self):
        original = tool.inspect(self.template)
        out = self.directory / "private.apk"
        after = tool.inject(self.template, hashlib.sha256(original.raw).hexdigest(), self.config, out)
        self.assertEqual(after.asset, self.config.read_bytes())
        self.assertEqual(original.raw[:original.central_offset], after.raw[:original.central_offset])
        self.assertEqual(set(after.entries), set(original.entries) | {tool.ASSET})
        tool.compare(original, after, self.config.read_bytes())
        self.assertEqual(out.stat().st_mode & 0o777, 0o600)
        with self.assertRaises(tool.Rejected):
            tool.inspect(out)
        self.signed_block(out)
        with self.assertRaises(tool.Rejected):
            tool.inspect(out, config_expected=True)
        signed = tool.inspect(out, signed=True, config_expected=True)
        tool.compare(original, signed, self.config.read_bytes())
        with self.assertRaises(tool.Rejected):
            tool.inject(self.template, hashlib.sha256(original.raw).hexdigest(), self.config, out)

    def test_bad_paths_duplicate_v1_or_existing_config_rejected(self):
        for entry in (
            "../escape", "/absolute", "C:drive", "assets\\hidden", "assets//empty", "assets/./dot",
            "classes.dex", "META-INF/SIGNER.RSA", "META-INF/MANIFEST.MF", tool.ASSET,
        ):
            with self.subTest(entry=entry):
                path = self.directory / "bad.apk"
                self.make(path, [(entry, b"bad")])
                with self.assertRaises(tool.Rejected):
                    tool.inspect(path)
        path = self.directory / "symlink.apk"
        self.make(path)
        with zipfile.ZipFile(path, "a") as archive:
            info = zipfile.ZipInfo("symlink")
            info.create_system = 3
            info.external_attr = 0o120777 << 16
            archive.writestr(info, "../bad")
        with self.assertRaises(tool.Rejected):
            tool.inspect(path)

    def test_crc_local_name_and_hidden_record_inconsistency_rejected(self):
        raw = bytearray(self.template.read_bytes())
        raw[30] ^= 1  # raw name must match central name
        bad = self.directory / "mismatch.apk"
        bad.write_bytes(raw)
        with self.assertRaises(tool.Rejected):
            tool.inspect(bad)
        raw = bytearray(self.template.read_bytes())
        nlen, xlen = struct.unpack_from("<2H", raw, 26)
        raw[30 + nlen + xlen] ^= 1  # data CRC
        bad.write_bytes(raw)
        with self.assertRaises((tool.Rejected, zipfile.BadZipFile)):
            tool.inspect(bad)
        raw = bytearray(self.template.read_bytes())
        end = raw.rfind(b"PK\x05\x06")
        central = struct.unpack_from("<I", raw, end + 16)[0]
        extra = b"PK\x03\x04hidden local orphan"
        modified = raw[:central] + extra + raw[central:]
        struct.pack_into("<I", modified, end + len(extra) + 16, central + len(extra))
        bad.write_bytes(modified)
        with self.assertRaises(tool.Rejected):
            tool.inspect(bad)
        self.signed_block(self.template)
        with self.assertRaises(tool.Rejected):
            tool.inspect(self.template)

    def test_configuration_strict_and_failed_injection_leaves_no_output(self):
        valid = self.config.read_text(encoding="utf-8")
        for bad in (valid + "{}", valid[:-1] + ',"projectId":"other"}',
                    valid.replace('"schemaVersion": 1', '"schemaVersion": 1.0'),
                    valid.replace('"schemaVersion": 1', '"schemaVersion": true'),
                    valid.replace("synthetic-template", "\\uD800"), "\ufeff" + valid,
                    valid.replace('"projectId":', "projectId:"),
                    valid[:-1] + ",}"):
            self.config.write_text(bad, encoding="utf-8")
            with self.assertRaises(tool.Rejected):
                tool.config_bytes(self.config)
        self.config.write_bytes(b"\xc0\xaf")
        with self.assertRaises(tool.Rejected):
            tool.config_bytes(self.config)
        output = self.directory / "must-not-exist.apk"
        with self.assertRaises(tool.Rejected):
            tool.inject(self.template, "00" * 32, self.config, output)
        self.assertFalse(output.exists())

    def test_changed_existing_entry_not_accepted_even_if_valid_zip(self):
        original = tool.inspect(self.template)
        altered = self.directory / "altered.apk"
        with zipfile.ZipFile(altered, "w") as z:
            z.writestr("AndroidManifest.xml", b"modified manifest", compress_type=zipfile.ZIP_STORED)
            z.writestr("classes.dex", b"synthetic dex" * 12, compress_type=zipfile.ZIP_DEFLATED)
            z.writestr("res/drawable/icon.xml", b"synthetic vector")
            z.writestr(tool.ASSET, self.config.read_bytes(), compress_type=zipfile.ZIP_STORED)
        with self.assertRaises(tool.Rejected):
            tool.compare(original, tool.inspect(altered, config_expected=True), self.config.read_bytes())


if __name__ == "__main__":
    unittest.main()
