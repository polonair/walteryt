"""Generate a quiet, non-musical audio test signal for the debug APK only."""
from pathlib import Path
import math
import struct
import wave

path = Path("app/src/debug/assets/signal.wav")
path.parent.mkdir(parents=True, exist_ok=True)
with wave.open(str(path), "wb") as stream:
    stream.setparams((1, 2, 8000, 0, "NONE", "NONE"))
    second = b"".join(struct.pack("<h", int(1500 * math.sin(2 * math.pi * 440 * i / 8000)
                    * math.sin(math.pi * i / 8000)**2)) for i in range(8000))
    stream.writeframes(second * 90)
