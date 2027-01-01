"""Verify autonomous downloads from a saved queue while the catalog is rate limited."""
import subprocess as sp
import time
import xml.etree.ElementTree as ET
from pathlib import Path

pkg = "top.polonair.walteryt"

def shell(*args):
    return sp.check_output(["adb", "shell", *args], text=True, timeout=30).strip()

def wait_file(name, timeout):
    deadline = time.monotonic() + timeout
    while time.monotonic() < deadline:
        if shell(f"run-as {pkg} ls {name} >/dev/null 2>&1 && echo yes || echo no") == "yes":
            return time.monotonic()
        time.sleep(1)
    raise RuntimeError(f"No {name} after {timeout} seconds")

Path("refill-offsets").write_text("")
server = sp.Popen(["python", "-u", "ci/audio_server.py"])
try:
    shell("run-as", pkg, "mkdir", "-p", "files")
    shell("run-as", pkg, "touch", "files/ci-refill")
    shell("am", "start", "-W", "-n", pkg + "/.RefillFixture")
    base = "files/audio/offline-fixture/episode-"
    for _ in range(90):
        if Path("refill-offsets").read_text():
            break
        time.sleep(1)
    assert Path("refill-offsets").read_text().splitlines() == ["32768"], "Resume offset incorrect"
    assert "RefillFixture" not in shell("dumpsys", "activity", "activities")
    assert "PlaybackService" not in shell("dumpsys", "activity", "services", pkg)
    print("Transfer started without activity or playback service", flush=True)
    first = wait_file(base + "4.audio", 60)
    for _ in range(20):
        xml = shell("run-as", pkg, "cat", "shared_prefs/audio-pacing.xml")
        prefs = {e.get("name"): e.get("value") for e in ET.fromstring(xml)}
        if "finishedAt" in prefs:
            break
        time.sleep(.5)
    print("Saved pacing", prefs, flush=True)
    assert int(prefs["auto"]) - int(prefs["finishedAt"]) == 300000
    # WorkManager can batch eligible jobs. Observe the request even if a short
    # transfer finishes before the next poll of the app's private directory.
    while len(Path("refill-offsets").read_text().splitlines()) < 2:
        if time.monotonic() - first > 720:
            raise RuntimeError("No second request")
        time.sleep(1)
    second = time.monotonic()
    assert second - first >= 297, second - first
    print("Second download after", second - first, "seconds", flush=True)
    wait_file(base + "5.audio", 60)
    for i in [4, 5]:
        actual = sp.check_output(["adb", "exec-out", "run-as", pkg, "cat", base + str(i) + ".audio"])
        assert actual == Path("app/src/debug/assets/signal.wav").read_bytes()
    assert Path("refill-offsets").read_text().splitlines() == ["32768", "0"]
    print("Both complete files match the source, first resumed at 32768")
except Exception:
    print(shell("run-as", pkg, "cat", "shared_prefs/download-log.xml"))
    print(shell("dumpsys", "jobscheduler", pkg)[-8000:])
    print(shell("logcat", "-d", "-t", "150")[-5000:])
    raise
finally:
    server.terminate()
