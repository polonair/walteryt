"""Produce release metadata from the actual signed APK, never from a tag alone."""
import hashlib
import json
from pathlib import Path
import re
import subprocess
import sys

apk = Path(sys.argv[1])
tag = sys.argv[2]
info = subprocess.check_output(["aapt", "dump", "badging", apk], text=True)
def field(name):
    return re.search(name + r"'([^']+)'", info)[1]

code = int(field("versionCode="))
name = field("versionName=")
if field("package: name=") != "top.polonair.walteryt" or tag != "v" + name:
    sys.exit("Wrong package or tag")
if not re.fullmatch(r"v\d+\.\d+\.\d+", tag) or code <= int(sys.argv[3]):
    sys.exit("Invalid or non-increasing version")
metadata = dict(versionCode=code, versionName=name, minSdk=int(field("sdkVersion:")),
                size=apk.stat().st_size, sha256=hashlib.sha256(apk.read_bytes()).hexdigest(),
                file="WalterYT.apk", stable=True)
print(json.dumps(metadata))
