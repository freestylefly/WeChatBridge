#!/usr/bin/env python3
"""Generates Android-specific WeChat archive fixtures.

Generates three fixtures into android/core/src/test/resources/android-fixtures/:
1. gbk-names.zip: Entry names in GBK encoding, UTF-8 flag (bit 11) cleared.
   Contains 聊天记录.txt and an image file.
2. utf8-flag.zip: UTF-8 flag (0x800, bit 11) explicitly set on entry names.
3. data-descriptor.zip: Flag bit 3 set (0x0008). CRC and sizes are zero in the
   local file header, followed by a data descriptor. Central directory contains
   the true CRC and sizes.
"""

import binascii
import os
import struct
import sys
import zlib

SCRIPT_DIR = os.path.dirname(os.path.abspath(__file__))
DEFAULT_OUT = os.path.normpath(
    os.path.join(SCRIPT_DIR, "..", "core", "src", "test", "resources", "android-fixtures")
)

# 1x1 PNG: valid minimal image
PNG = bytes.fromhex(
    "89504e470d0a1a0a0000000d4948445200000001000000010806000000"
    "1f15c4890000000d49444154789c6360000002000154a24f5d0000000049454e44ae426082"
)


def format_transcript(messages):
    """Formats messages into WeChat transcript format:
    ·发送者\\n2024年1月2日 10:00\\n正文\\n
    """
    lines = []
    for sender, stamp, text in messages:
        lines.append(f"·{sender}\n{stamp}\n{text}\n")
    return "\n".join(lines)


def build_zip(entries, use_data_descriptor=False, encoding="utf-8", set_utf8_flag=False):
    """Constructs a raw ZIP archive with exact control over header bits.

    entries: list of (filename_str, content_bytes)
    """
    local_parts = []
    central_parts = []
    offset = 0

    for name, content in entries:
        raw_name = name.encode(encoding)
        flags = 0
        if set_utf8_flag:
            flags |= 0x800
        if use_data_descriptor:
            flags |= 0x0008

        method = 8  # DEFLATE
        crc = binascii.crc32(content)
        compressor = zlib.compressobj(level=9, method=zlib.DEFLATED, wbits=-15)
        comp_data = compressor.compress(content) + compressor.flush()

        # Local header:
        # If data descriptor is used, local CRC, compressed and uncompressed sizes are 0
        local_crc = 0 if use_data_descriptor else crc
        local_comp_size = 0 if use_data_descriptor else len(comp_data)
        local_uncomp_size = 0 if use_data_descriptor else len(content)

        # Local file header: signature 0x04034b50
        local_hdr = struct.pack(
            "<IHHHHHIIIHH",
            0x04034b50,
            20,  # version needed to extract (2.0)
            flags,
            method,
            0,  # last mod time
            0x5821,  # last mod date (2024-01-01)
            local_crc,
            local_comp_size,
            local_uncomp_size,
            len(raw_name),
            0,  # extra field length
        ) + raw_name

        entry_offset = offset
        entry_bytes = local_hdr + comp_data
        if use_data_descriptor:
            # Data descriptor with standard 4-byte signature 0x08074b50
            descriptor = struct.pack("<IIII", 0x08074b50, crc, len(comp_data), len(content))
            entry_bytes += descriptor

        local_parts.append(entry_bytes)
        offset += len(entry_bytes)

        # Central directory header: signature 0x02014b50
        cd_hdr = struct.pack(
            "<IBBHHHHHIIIHHHHHII",
            0x02014b50,
            20,  # version made by (2.0)
            0,  # version made by OS (DOS/FAT)
            20,  # version needed (2.0)
            flags,
            method,
            0,  # last mod time
            0x5821,  # last mod date
            crc,  # true CRC in CD
            len(comp_data),  # true compressed size in CD
            len(content),  # true uncompressed size in CD
            len(raw_name),
            0,  # extra length
            0,  # file comment length
            0,  # disk number start
            0,  # internal file attributes
            0x81A40000,  # external file attributes (regular file 0644 in high word)
            entry_offset,
        ) + raw_name
        central_parts.append(cd_hdr)

    cd_data = b"".join(central_parts)
    cd_offset = offset
    cd_size = len(cd_data)

    # End of central directory record (EOCD): signature 0x06054b50
    eocd = struct.pack(
        "<IHHHHIIH",
        0x06054b50,
        0,  # disk number
        0,  # CD start disk
        len(entries),  # CD records on this disk
        len(entries),  # total CD records
        cd_size,
        cd_offset,
        0,  # comment length
    )

    return b"".join(local_parts) + cd_data + eocd


def main():
    out_dir = sys.argv[1] if len(sys.argv) > 1 else DEFAULT_OUT
    os.makedirs(out_dir, exist_ok=True)

    # Transcript contents following WeChat format:
    # ·发送者\n2024年1月2日 10:00\n正文\n
    transcript_gbk = format_transcript([
        ("发送者", "2024年1月2日 10:00", "正文：这是GBK编码夹具测试消息"),
        ("发送者", "2024年1月2日 10:01", "[图片] 微信图片_01.png"),
    ]).encode("utf-8")

    transcript_utf8 = format_transcript([
        ("发送者", "2024年1月2日 10:00", "正文：这是带UTF-8标志位夹具测试消息"),
    ]).encode("utf-8")

    transcript_dd = format_transcript([
        ("发送者", "2024年1月2日 10:00", "正文：这是带数据描述符夹具测试消息"),
    ]).encode("utf-8")

    # 1. gbk-names.zip: GBK entry names, bit 11 cleared, contains 聊天记录.txt and an image
    gbk_zip = build_zip(
        [
            ("聊天记录.txt", transcript_gbk),
            ("聊天记录内的图片、视频和文件/微信图片_01.png", PNG),
        ],
        use_data_descriptor=False,
        encoding="gbk",
        set_utf8_flag=False,
    )
    with open(os.path.join(out_dir, "gbk-names.zip"), "wb") as f:
        f.write(gbk_zip)

    # 2. utf8-flag.zip: UTF-8 entry names with 0x800 flag set
    utf8_zip = build_zip(
        [
            ("聊天记录.txt", transcript_utf8),
        ],
        use_data_descriptor=False,
        encoding="utf-8",
        set_utf8_flag=True,
    )
    with open(os.path.join(out_dir, "utf8-flag.zip"), "wb") as f:
        f.write(utf8_zip)

    # 3. data-descriptor.zip: flag bit 3 set, sizes in data descriptor, true sizes in central directory
    dd_zip = build_zip(
        [
            ("聊天记录.txt", transcript_dd),
        ],
        use_data_descriptor=True,
        encoding="utf-8",
        set_utf8_flag=False,  # only bit 3 (0x0008)
    )
    with open(os.path.join(out_dir, "data-descriptor.zip"), "wb") as f:
        f.write(dd_zip)

    print(f"Generated 3 Android fixtures in {out_dir}")


if __name__ == "__main__":
    main()
