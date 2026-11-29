#!/usr/bin/env python3
"""Rebuild the library fixtures. The bytes in this folder are the test input."""
import struct, zlib
from pathlib import Path

root = Path(__file__).resolve().parent

def chunk(tag, data):
    return struct.pack(">I", len(data)) + tag + data + struct.pack(">I", zlib.crc32(tag + data) & 0xFFFFFFFF)

png = b"\x89PNG\r\n\x1a\n"
png += chunk(b"IHDR", struct.pack(">IIBBBBB", 1, 1, 8, 2, 0, 0, 0))
png += chunk(b"IDAT", zlib.compress(b"\x00\xff\x00\x00"))
png += chunk(b"IEND", b"")
(root / "cover.png").write_bytes(png)

def synchsafe(n):
    return bytes([(n >> 21) & 127, (n >> 14) & 127, (n >> 7) & 127, n & 127])

def text_frame(frame_id, text):
    body = bytes([3]) + text.encode()
    return frame_id.encode() + synchsafe(len(body)) + b"\x00\x00" + body

def id3(frames):
    body = b"".join(frames)
    return b"ID3" + bytes([4, 0, 0]) + synchsafe(len(body)) + body

def tagged(title, artist, album, disc, track):
    return id3([
        text_frame("TIT2", title),
        text_frame("TPE1", artist),
        text_frame("TALB", album),
        text_frame("TPOS", disc),
        text_frame("TRCK", track),
    ])

(root / "tagged.mp3").write_bytes(tagged("Glass Hours", "Sora Vale", "Crosslight", "1/2", "4/12"))
(root / "disc1.mp3").write_bytes(tagged("Side A", "North Array", "Two Sides", "1/2", "1"))
(root / "disc2.mp3").write_bytes(tagged("Side B", "North Array", "Two Sides", "2/2", "1"))
(root / "untagged.mp3").write_bytes(b"\xff\xfb\x90\x00" + b"\x00" * 64)
(root / "damaged.mp3").write_bytes(b"ID3" + bytes([4, 0, 0]) + synchsafe(10_000_000) + b"\xff\x00")

def flac_block(kind, body, last=False):
    size = len(body)
    header = kind | (0x80 if last else 0)
    return bytes([header, (size >> 16) & 255, (size >> 8) & 255, size & 255]) + body

def picture(mime, data):
    mime_b = mime.encode()
    return b"".join([
        struct.pack(">I", 3),
        struct.pack(">I", len(mime_b)),
        mime_b,
        struct.pack(">I", 0),
        struct.pack(">IIII", 1, 1, 8, 0),
        struct.pack(">I", len(data)),
        data,
    ])

def vorbis(pairs):
    vendor = b"1Pod"
    parts = [struct.pack("<I", len(vendor)), vendor, struct.pack("<I", len(pairs))]
    for key, value in pairs:
        row = f"{key}={value}".encode()
        parts.append(struct.pack("<I", len(row)))
        parts.append(row)
    return b"".join(parts)

comment = vorbis([
    ("TITLE", "Low Orbit"),
    ("ARTIST", "Phase Index"),
    ("ALBUM", "Soft Relay"),
    ("TRACKNUMBER", "1"),
])
flac = b"fLaC" + flac_block(6, picture("image/png", png)) + flac_block(4, comment, last=True)
(root / "embedded-art.flac").write_bytes(flac)
