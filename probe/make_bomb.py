"""Writes a ~65 KB PNG that declares a 23000x23000 1-bit grayscale image."""
import struct
import sys
import zlib

w = h = 23000
row = b"\x00" * (1 + (w + 7) // 8)
z = zlib.compressobj(9)
data = b"".join(z.compress(row) for _ in range(h)) + z.flush()
chunk = lambda t, d: struct.pack(">I", len(d)) + t + d + struct.pack(">I", zlib.crc32(t + d) & 0xFFFFFFFF)
png = (b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", struct.pack(">IIBBBBB", w, h, 1, 0, 0, 0, 0))
       + chunk(b"IDAT", data) + chunk(b"IEND", b""))
open(sys.argv[1], "wb").write(png)
print(f"{sys.argv[1]}: {len(png)} bytes, {w}x{h} 1-bit gray")
