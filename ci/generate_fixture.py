"""Generate a quiet, non-musical audio test signal for the debug APK only."""
from pathlib import Path
import math
import struct
import wave
import zlib

path = Path("app/src/debug/assets/signal.wav")
path.parent.mkdir(parents=True, exist_ok=True)
with wave.open(str(path), "wb") as stream:
    stream.setparams((1, 2, 8000, 0, "NONE", "NONE"))
    second = b"".join(struct.pack("<h", int(1500 * math.sin(2 * math.pi * 440 * i / 8000)
                    * math.sin(math.pi * i / 8000)**2)) for i in range(8000))
    stream.writeframes(second * 90)

def png_chunk(kind, data):
    body = kind + data
    return struct.pack(">I", len(data)) + body + struct.pack(">I", zlib.crc32(body) & 0xffffffff)

width, height = 160, 90
pixels = bytearray()
for y in range(height):
    pixels.append(0)
    for x in range(width):
        mint = 24 <= x < 136 and 18 <= y < 72
        pixels.extend((62, 202, 158, 255) if mint else (20, 42, 48, 255))
cover = b"\x89PNG\r\n\x1a\n"
cover += png_chunk(b"IHDR", struct.pack(">2I5B", width, height, 8, 6, 0, 0, 0))
cover += png_chunk(b"IDAT", zlib.compress(bytes(pixels)))
cover += png_chunk(b"IEND", b"")
Path("ci/test-cover.png").write_bytes(cover)
