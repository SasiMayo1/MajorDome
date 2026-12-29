#!/usr/bin/env python3
"""Zips a knowledge pack the same way every time, so that its SHA-256 in knowledge/catalog.json can be known
before the release workflow builds it: files sorted by name, at the root of the zip, stored (not compressed, so
the result does not depend on a zlib version), dated 2026-01-01, names in UTF-8, no permissions. The zip format is
written here directly because Python's zipfile sets some of these fields itself.

    python3 tools/knowledge_pack_zip.py knowledge-packs/build-errors build-errors.zip
"""
import struct
import sys
import zlib
from pathlib import Path

DOS_TIME = 0
DOS_DATE = ((2026 - 1980) << 9) | (1 << 5) | 1
VERSION = 10
UTF8 = 0x0800


def main(pack_dir: str, out: str) -> None:
    files = sorted((p for p in Path(pack_dir).iterdir() if p.is_file()), key=lambda p: p.name)
    body = bytearray()
    central = bytearray()
    for p in files:
        name = p.name.encode("utf-8")
        data = p.read_bytes()
        crc = zlib.crc32(data) & 0xFFFFFFFF
        offset = len(body)
        body += struct.pack("<IHHHHHIIIHH", 0x04034B50, VERSION, UTF8, 0, DOS_TIME, DOS_DATE, crc, len(data),
                            len(data), len(name), 0) + name + data
        central += struct.pack("<IHHHHHHIIIHHHHHII", 0x02014B50, VERSION, VERSION, UTF8, 0, DOS_TIME, DOS_DATE, crc,
                               len(data), len(data), len(name), 0, 0, 0, 0, 0, offset) + name
    end = struct.pack("<IHHHHIIH", 0x06054B50, 0, 0, len(files), len(files), len(central), len(body), 0)
    Path(out).write_bytes(bytes(body + central + end))


if __name__ == "__main__":
    if len(sys.argv) != 3:
        sys.exit(__doc__)
    main(sys.argv[1], sys.argv[2])
