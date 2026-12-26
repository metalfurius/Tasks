#!/usr/bin/env python3
import hashlib
import importlib.util
import io
import json
import pathlib
import struct
import sys
import tempfile
import unittest
import warnings
import zipfile
import zlib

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
            "classes.dex", "assets/é.txt", "META-INF/SIGNER.RSA", "META-INF/MANIFEST.MF", tool.ASSET,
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

    def test_raw_unicode_name_with_mixed_encoding_flags_is_not_two_paths(self):
        path = self.directory / "mixed-encoding.apk"
        self.make(path, [("assets/é", b"first"), ("assets/é", b"second")])
        raw = bytearray(path.read_bytes())
        with zipfile.ZipFile(path) as archive:
            offset = archive.infolist()[-1].header_offset
        flags = struct.unpack_from("<H", raw, offset + 6)[0]
        struct.pack_into("<H", raw, offset + 6, flags & ~0x800)
        end = raw.rfind(b"PK\x05\x06")
        pos = struct.unpack_from("<I", raw, end + 16)[0]
        for _ in range(4):
            pos += 46 + sum(struct.unpack_from("<3H", raw, pos + 28))
        flags = struct.unpack_from("<H", raw, pos + 8)[0]
        struct.pack_into("<H", raw, pos + 8, flags & ~0x800)
        path.write_bytes(raw)
        with self.assertRaises(tool.Rejected):
            tool.inspect(path)

    def test_unicode_path_override_extra_rejected(self):
        path = self.directory / "path-extra.apk"
        self.make(path)
        with zipfile.ZipFile(path, "a") as archive:
            entry = zipfile.ZipInfo("assets/safe")
            entry.extra = struct.pack("<HH", 0x7075, 0)
            archive.writestr(entry, b"not a canonical path")
        with self.assertRaises(tool.Rejected):
            tool.inspect(path)

    def test_valid_large_bounded_deflate_with_data_descriptor(self):
        class NonSeekable(io.BytesIO):
            def seekable(self):
                return False
            def seek(self, *args):
                raise io.UnsupportedOperation("nonseekable")
        buffer = NonSeekable()
        payload = b"synthetic block" * 140_000
        with zipfile.ZipFile(buffer, "w") as archive:
            archive.writestr("AndroidManifest.xml", b"synthetic manifest")
            archive.writestr("classes.dex", payload, compress_type=zipfile.ZIP_DEFLATED)
        path = self.directory / "descriptor.apk"
        path.write_bytes(buffer.getvalue())
        actual = tool.inspect(path)
        self.assertEqual(actual.entries["classes.dex"].size, len(payload))
        self.assertEqual(actual.entries["classes.dex"].digest, hashlib.sha256(payload).hexdigest())

    def test_raw_deflate_expansion_eof_and_trailing_are_verified(self):
        original = self.directory / "deflate.apk"
        payload = b"helloWORLD" * 100
        with zipfile.ZipFile(original, "w") as archive:
            archive.writestr("AndroidManifest.xml", b"synthetic manifest")
            archive.writestr("classes.dex", payload, compress_type=zipfile.ZIP_DEFLATED)
        with zipfile.ZipFile(original) as archive:
            info = archive.getinfo("classes.dex")
            offset, packed = info.header_offset, info.compress_size
        raw = bytearray(original.read_bytes())
        eocd = raw.rfind(b"PK\x05\x06")
        central = struct.unpack_from("<I", raw, eocd + 16)[0]
        second = central + 46 + sum(struct.unpack_from("<3H", raw, central + 28))
        self.assertEqual(raw[second:second + 4], b"PK\x01\x02")
        bad = self.directory / "deflate-invalid.apk"
        # Forge size/CRC of only a prefix while keeping the larger raw stream.
        # ZipExtFile truncates according to untrusted declared file_size; the
        # independent direct raw decoder must reject the actual extra output.
        forged = bytearray(raw)
        prefix = payload[:5]
        struct.pack_into("<I", forged, offset + 14, zlib.crc32(prefix))
        struct.pack_into("<I", forged, offset + 22, len(prefix))
        struct.pack_into("<I", forged, second + 16, zlib.crc32(prefix))
        struct.pack_into("<I", forged, second + 24, len(prefix))
        bad.write_bytes(forged)
        with self.assertRaises(tool.Rejected):
            tool.inspect(bad)
        # Last compressed entry immediately precedes the central directory. Add
        # trailing packed bytes, or truncate its stream, updating all ZIP sizes.
        for delta in (1, -1):
            modified = bytearray(raw[:central] + b"\x00" + raw[central:] if delta == 1
                                 else raw[:central - 1] + raw[central:])
            struct.pack_into("<I", modified, offset + 18, packed + delta)
            struct.pack_into("<I", modified, second + delta + 20, packed + delta)
            struct.pack_into("<I", modified, eocd + delta + 16, central + delta)
            bad.write_bytes(modified)
            with self.assertRaises(tool.Rejected):
                tool.inspect(bad)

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
