#!/usr/bin/env python3
"""Offline, bounded APK asset injection. This is NOT an APK signing tool.

Only an exact, unsigned, unconfigured monolithic template is accepted. The
private signer must independently run zipalign and apksigner, and verify the
installed identity/certificate/version. Never upload a configured output.
"""
import argparse
import dataclasses
import hashlib
import json
import os
import pathlib
import re
import stat
import struct
import sys
import zipfile
import zlib

ASSET = "assets/task0s/personal-config-v1.json"
MAX_CONFIG = 16_384
MAX_APK = 128 * 1024 * 1024
MAX_ENTRY = 96 * 1024 * 1024
MAX_TOTAL = 512 * 1024 * 1024
MAX_ENTRIES = 8192
APK_MAGIC = b"APK Sig Block 42"
SIGNATURE_IDS = {0x7109871A, 0xF05368C0, 0x1B93AD61}
FIELDS = {"schemaVersion", "applicationId", "projectId", "projectNumber", "firebaseApplicationId",
          "webOAuthClientId", "apiKey", "ownerFirebaseUid", "ownerGoogleSubject", "signingSha256"}


class Rejected(ValueError):
    pass


def require(condition, reason):
    if not condition:
        raise Rejected(reason)


def sha(data):
    return hashlib.sha256(data).hexdigest()


def bounded(path, limit):
    with open(path, "rb") as stream:
        data = stream.read(limit + 1)
    require(0 < len(data) <= limit, "Input size outside supported bound")
    return data


def config_bytes(path):
    data = bounded(path, MAX_CONFIG)

    def unique(pairs):
        result = {}
        for key, value in pairs:
            require(key not in result, "Duplicate configuration field")
            result[key] = value
        return result

    try:
        obj = json.loads(data.decode("utf-8", errors="strict"), object_pairs_hook=unique,
                         parse_float=lambda _: None, parse_constant=lambda _: None)
        require(type(obj) is dict and set(obj) == FIELDS and type(obj["schemaVersion"]) is int
                and obj["schemaVersion"] == 1, "Invalid configuration schema")
        fields = {key: value for key, value in obj.items() if key != "schemaVersion"}
        require(all(type(value) is str and value and all("!" <= c <= "~" for c in value)
                    for value in fields.values()), "Invalid configuration types")
        project, number = fields["projectId"], fields["projectNumber"]
        require(fields["applicationId"] == "es.codeoverdose.taskify"
                and re.fullmatch(r"[a-z][a-z0-9-]{4,28}[a-z0-9]", project) and not project.startswith("demo-")
                and re.fullmatch(r"[0-9]{1,30}", number)
                and re.fullmatch(r"1:" + number + r":android:[A-Za-z0-9]+", fields["firebaseApplicationId"])
                and re.fullmatch(number + r"-[A-Za-z0-9_-]+\.apps\.googleusercontent\.com", fields["webOAuthClientId"])
                and re.fullmatch(r"[A-Za-z0-9_-]{20,256}", fields["apiKey"])
                and 1 <= len(fields["ownerFirebaseUid"]) <= 128
                and 1 <= len(fields["ownerGoogleSubject"]) <= 256
                and re.fullmatch(r"[A-Fa-f0-9]{64}", fields["signingSha256"]),
                "Registration fields do not match")
    except (UnicodeError, ValueError, TypeError, KeyError):
        # Do not echo parser or private metadata, including exception chaining.
        raise Rejected("Invalid private configuration") from None
    return data


def safe_name(raw, flags):
    # Android's ZIP reader addresses raw path bytes; do not permit a CP437 /
    # UTF-8 alias or Unicode extra metadata to create a second logical name.
    require(raw and all(0x21 <= byte <= 0x7E for byte in raw) and b"\\" not in raw,
            "Unsafe or noncanonical ZIP entry name")
    name = raw.decode("ascii")
    stem = name.rstrip("/")
    require(stem and not name.startswith("/") and not re.match(r"^[A-Za-z]:", name)
            and all(part not in ("", ".", "..") for part in stem.split("/"))
            and not name.endswith("//"), "Unsafe ZIP entry path")
    return name


def extra_ok(extra):
    pos = 0
    last_nonzero = len(extra.rstrip(b"\x00"))
    while pos < len(extra):
        # Some zipalign versions use zero padding instead of a final TLV.
        if pos >= last_nonzero:
            return
        require(len(extra) - pos >= 4, "Malformed ZIP extra field")
        tag, length = struct.unpack_from("<HH", extra, pos)
        pos += 4
        require(tag not in (0x0001, 0x7075, 0x000D, 0x756E) and pos + length <= len(extra),
                "ZIP64, path override, Unix link or invalid extra field")
        pos += length


def v1_file(name):
    upper = name.upper()
    return upper.startswith("META-INF/") and (
        upper == "META-INF/MANIFEST.MF" or
        re.search(r"\.(SF|RSA|DSA|EC)$", upper) is not None or
        upper.split("/")[-1].startswith("SIG-"))


@dataclasses.dataclass(frozen=True)
class Entry:
    method: int
    size: int
    digest: str


@dataclasses.dataclass
class Archive:
    raw: bytes
    entries: dict
    central_offset: int
    signed_block: bool
    asset: bytes | None


def signing_start(raw, central, signed):
    if central < 24 or raw[central - 16:central] != APK_MAGIC:
        require(not signed, "Expected APK signing block absent")
        return central
    require(signed, "Template or unsigned intermediate already contains a signing block")
    size = struct.unpack_from("<Q", raw, central - 24)[0]
    require(24 <= size <= central - 8, "Invalid APK signing block size")
    start = central - size - 8
    require(struct.unpack_from("<Q", raw, start)[0] == size, "APK signing block size mismatch")
    pos, end = start + 8, central - 24
    ids = set()
    while pos < end:
        require(end - pos >= 8, "Malformed APK signing block")
        length = struct.unpack_from("<Q", raw, pos)[0]
        pos += 8
        require(4 <= length <= end - pos, "Malformed APK signing block entry")
        identifier = struct.unpack_from("<I", raw, pos)[0]
        require(identifier not in ids, "Duplicate APK signing block ID")
        ids.add(identifier)
        pos += length
    require(pos == end and bool(ids & SIGNATURE_IDS), "APK v2/v3 signing block absent")
    # Structural evidence only. apksigner verifies the actual cryptographic signature.
    return start


def digest_payload(raw, begin, end, method, expected_size, expected_crc, capture):
    """Validate every actual expanded byte of the exact packed range.

    ZipExtFile trusts its declared _left and can truncate an over-expanding
    DEFLATE stream to a forged prefix. Never derive the entry digest from it.
    Require the bounded raw stream itself to be complete and exact.
    """
    digest = hashlib.sha256()
    length = crc = 0
    asset = bytearray() if capture else None

    def update(chunk):
        nonlocal length, crc
        length += len(chunk)
        require(length <= expected_size and length <= MAX_ENTRY, "ZIP expansion exceeds entry bounds")
        digest.update(chunk)
        crc = zlib.crc32(chunk, crc)
        if asset is not None:
            require(length <= MAX_CONFIG, "Personal configuration asset too large")
            asset.extend(chunk)

    def limit():
        return min(131_072, expected_size - length + 1)

    if method == zipfile.ZIP_STORED:
        for offset in range(begin, end, 131_072):
            update(raw[offset:min(offset + 131_072, end)])
    else:
        decoder = zlib.decompressobj(-zlib.MAX_WBITS)
        try:
            for offset in range(begin, end, 131_072):
                require(not decoder.eof, "Trailing bytes after DEFLATE stream")
                chunk = raw[offset:min(offset + 131_072, end)]
                while chunk:
                    expanded = decoder.decompress(chunk, limit())
                    update(expanded)
                    require(not decoder.unused_data, "Trailing bytes after DEFLATE stream")
                    tail = decoder.unconsumed_tail
                    require(len(tail) < len(chunk) or expanded, "DEFLATE stream made no progress")
                    chunk = tail
            # A decoder may still have bounded output buffered after input. Drain
            # only via max_length; flush() is not an expansion bound.
            while not decoder.eof:
                expanded = decoder.decompress(b"", limit())
                update(expanded)
                require(not decoder.unused_data and not decoder.unconsumed_tail,
                        "Trailing or unconsumed DEFLATE data")
                if not expanded:
                    break
        except zlib.error:
            raise Rejected("Invalid raw DEFLATE stream") from None
        require(decoder.eof and not decoder.unused_data and not decoder.unconsumed_tail,
                "Incomplete or trailing DEFLATE stream")
    require(length == expected_size and crc & 0xFFFFFFFF == expected_crc,
            "ZIP contents do not match CRC/size")
    return Entry(method, length, digest.hexdigest()), bytes(asset) if asset is not None else None


def inspect(path, *, signed=False, config_expected=False, expected_sha=None):
    raw = bounded(path, MAX_APK)
    if expected_sha is not None:
        require(re.fullmatch(r"[0-9a-fA-F]{64}", expected_sha) and sha(raw) == expected_sha.lower(),
                "Unsigned template SHA-256 mismatch")
    # Require a single conventional, exact end-of-central-directory record.
    eocd = raw.rfind(b"PK\x05\x06", max(0, len(raw) - 65_557))
    require(eocd >= 0 and eocd + 22 <= len(raw), "Missing ZIP end record")
    sig, disk, central_disk, per_disk, count, central_size, central, comment_len = struct.unpack_from("<4s4H2IH", raw, eocd)
    require(sig == b"PK\x05\x06" and disk == central_disk == 0 and per_disk == count
            and 1 <= count <= MAX_ENTRIES and central_size < 0xFFFFFFFF and central < 0xFFFFFFFF
            and central + central_size == eocd and eocd + 22 + comment_len == len(raw),
            "Unsupported, trailing, multi-disk or ZIP64 archive")
    local_end = signing_start(raw, central, signed)
    pos = central
    seen = {}
    payloads = {}
    raw_names = set()
    total = 0
    ranges = []
    for _ in range(count):
        require(pos + 46 <= eocd, "Truncated central header")
        values = struct.unpack_from("<4s6H3I5H2I", raw, pos)
        (magic, made, needed, flags, method, mtime, mdate, crc, packed, size,
         nlen, xlen, clen, disk_start, internal, external, offset) = values
        require(magic == b"PK\x01\x02" and disk_start == 0 and
                needed < 45 and method in (zipfile.ZIP_STORED, zipfile.ZIP_DEFLATED)
                and not (flags & ~0x80E) and (method != zipfile.ZIP_STORED or not flags & 0x6),
                "Unsupported ZIP entry format or flags")
        stop = pos + 46 + nlen + xlen + clen
        require(stop <= eocd and packed < 0xFFFFFFFF and size <= MAX_ENTRY
                and offset < local_end and (method != zipfile.ZIP_STORED or size == packed),
                "Invalid ZIP entry bounds")
        raw_name = raw[pos + 46:pos + 46 + nlen]
        name = safe_name(raw_name, flags)
        require(name not in seen and raw_name not in raw_names and not v1_file(name), "Duplicate or v1 signature ZIP entry")
        raw_names.add(raw_name)
        mode = stat.S_IFMT(external >> 16)
        require(mode in (0, stat.S_IFREG, stat.S_IFDIR) and
                (mode != stat.S_IFDIR or name.endswith("/")) and (not name.endswith("/") or size == 0),
                "Symlink or unsupported ZIP entry type")
        extra_ok(raw[pos + 46 + nlen:pos + 46 + nlen + xlen])
        pos = stop
        total += size
        require(total <= MAX_TOTAL and offset + 30 <= local_end, "ZIP expansion or local header exceeds bound")
        local = struct.unpack_from("<4s5H3I2H", raw, offset)
        (local_magic, local_needed, local_flags, local_method, _, _, lcrc, lpacked, lsize, ln, lx) = local
        data_start = offset + 30 + ln + lx
        data_end = data_start + packed
        payloads[name] = (data_start, data_end)
        require(local_magic == b"PK\x03\x04" and local_needed == needed and local_flags == flags
                and local_method == method and data_end <= local_end and
                raw[offset + 30:offset + 30 + ln] == raw_name, "Local/central header mismatch")
        extra_ok(raw[offset + 30 + ln:data_start])
        if flags & 8:
            require(lcrc in (0, crc) and lpacked in (0, packed) and lsize in (0, size), "Local descriptor field mismatch")
            ends = []
            for marker in (0, 4):
                begin = data_end + marker
                if marker and raw[data_end:begin] != b"PK\x07\x08":
                    continue
                if begin + 12 <= local_end and struct.unpack_from("<3I", raw, begin) == (crc, packed, size):
                    ends.append(begin + 12)
            require(len(ends) == 1, "Missing or ambiguous ZIP data descriptor")
            data_end = ends[0]
        else:
            require((lcrc, lpacked, lsize) == (crc, packed, size), "Local/central CRC or sizes mismatch")
        ranges.append((offset, data_end))
        seen[name] = (method, size, crc, offset)
    require(pos == eocd, "Unexpected central directory metadata")
    # Every local record must be referenced exactly once, with only zero padding in gaps.
    cursor = 0
    for begin, end in sorted(ranges):
        require(cursor <= begin and end <= local_end and not any(raw[cursor:begin]),
                "Overlapping or unreferenced local ZIP records")
        cursor = end
    require(cursor <= local_end and not any(raw[cursor:local_end]), "Unreferenced local ZIP content")
    for name in seen:
        parts = name.rstrip("/").split("/")
        for i in range(1, len(parts)):
            require("/".join(parts[:i]) not in seen, "Conflicting ZIP file/directory paths")
        if name.endswith("/"):
            require(name[:-1] not in seen, "Conflicting ZIP entry paths")
    require("AndroidManifest.xml" in seen and "classes.dex" in seen, "Not a monolithic Android APK")
    require((ASSET in seen) == config_expected, "Unexpected personal configuration asset")

    entries = {}
    asset = None
    # Independent Python ZIP metadata parsing is only a cross-check. Hash the
    # actual packed byte range using the exact bounded raw decoder above.
    import io
    with zipfile.ZipFile(io.BytesIO(raw)) as archive:
        require(archive.start_dir == central and len(archive.infolist()) == count, "ZIP parser disagreement")
        for info in archive.infolist():
            name = info.filename
            require(name in seen and name not in entries and
                    (info.compress_type, info.file_size, info.CRC, info.header_offset) == seen[name],
                    "ZIP parser metadata disagreement")
            begin, end = payloads[name]
            entry, captured = digest_payload(raw, begin, end, info.compress_type, info.file_size, info.CRC, name == ASSET)
            entries[name] = entry
            if captured is not None:
                asset = captured
    require(set(entries) == set(seen), "ZIP parser lost entries")
    return Archive(raw, entries, central, signed, asset)


def original_template(path, expected):
    # Hash the same bounded raw bytes that will be parsed, before decompression.
    return inspect(path, expected_sha=expected)


def compare(original, modified, expected_asset):
    require(set(modified.entries) == set(original.entries) | {ASSET}, "Unexpected APK entries")
    require(all(modified.entries[name] == entry for name, entry in original.entries.items()),
            "An original APK path, compression method or contents changed")
    require(modified.asset == expected_asset and modified.entries[ASSET].method == zipfile.ZIP_STORED,
            "Personal configuration asset mismatch")


def inject(template, expected_sha, config, output):
    original = original_template(template, expected_sha)
    data = config_bytes(config)
    output = pathlib.Path(output)
    require(not output.exists(), "Refusing to overwrite output")
    # Use exclusive creation and delete only our own newly created file on failure.
    created = False
    try:
        with output.open("xb") as target:
            created = True
            target.write(original.raw)
        os.chmod(output, 0o600)
        with zipfile.ZipFile(output, "a", allowZip64=False) as archive:
            info = zipfile.ZipInfo(ASSET, date_time=(1980, 1, 1, 0, 0, 0))
            info.compress_type = zipfile.ZIP_STORED
            info.external_attr = 0o100600 << 16
            archive.writestr(info, data)
        after = inspect(output, config_expected=True)
        compare(original, after, data)
        require(after.raw[:original.central_offset] == original.raw[:original.central_offset],
                "Injection rewrote original local APK records")
        return after
    except BaseException:
        if created:
            output.unlink(missing_ok=True)
        raise


def summary(archive):
    return {"apkSha256": sha(archive.raw), "entries": len(archive.entries),
            "configurationPresent": archive.asset is not None, "signingBlockPresent": archive.signed_block}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    commands = parser.add_subparsers(dest="command", required=True)
    inspect_cmd = commands.add_parser("verify-template")
    inspect_cmd.add_argument("--apk", required=True)
    for name in ("inject", "verify"):
        cmd = commands.add_parser(name)
        for flag in ("template", "template-sha256", "config"):
            cmd.add_argument("--" + flag, required=True)
        if name == "inject":
            cmd.add_argument("--out", required=True)
        else:
            cmd.add_argument("--apk", required=True)
            cmd.add_argument("--signed", action="store_true")
    args = parser.parse_args()
    try:
        if args.command == "verify-template":
            result = inspect(args.apk)
        elif args.command == "inject":
            result = inject(args.template, args.template_sha256, args.config, args.out)
        else:
            original = original_template(args.template, args.template_sha256)
            result = inspect(args.apk, signed=args.signed, config_expected=True)
            compare(original, result, config_bytes(args.config))
        print(json.dumps(summary(result), sort_keys=True))
    except Rejected as failure:
        print("Rejected: " + str(failure), file=sys.stderr)
        return 1
    except (OSError, ValueError, zipfile.BadZipFile, RuntimeError, struct.error):
        # Private filenames or parser contents must not be included in diagnostics.
        print("Rejected: invalid input or APK structure", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
