"""Reject debug fixtures and validate the clean standalone release build."""
from zipfile import ZipFile
from pathlib import Path
import subprocess

assert not Path("agents").exists()
assert not Path(".gitmodules").exists()
with ZipFile("app/build/outputs/apk/release/app-release-unsigned.apk") as apk:
    assert "assets/signal.wav" not in apk.namelist()
    for entry in apk.namelist():
        if entry.endswith(".dex"):
            assert b"offline-fixture" not in apk.read(entry)
subprocess.run(["./gradlew", ":app:dependencies", "--configuration", "releaseRuntimeClasspath"], check=True)
print("Standalone release verified without the debug catalog or audio")
