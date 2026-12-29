#!/usr/bin/env bash
set -euo pipefail
export PATH="$ANDROID_HOME/build-tools/35.0.0:$PATH"
if [[ $1 == debug ]]; then
  adb reverse tcp:8765 tcp:8765
  adb reverse tcp:8766 tcp:8766
  mkdir -p site/{latest/download,download/v0.1.1}
  cp B.apk site/download/v0.1.1/WalterYT.apk
  python ci/manifest.py B.apk v0.1.1 1 > site/latest/download/update.json
  if python ci/manifest.py B.apk v0.1.1 2; then exit 1; fi
fi
if [[ $1 == debug ]]; then
  adb install Bootstrap.apk
  python ci/device.py baseline
  adb uninstall top.polonair.walteryt
fi
adb install A.apk
if [[ $1 == debug ]]; then
  adb shell run-as top.polonair.walteryt mkdir -p files
  adb shell run-as top.polonair.walteryt touch files/ci-transfer
fi
trap 'adb logcat -d -b crash | tail -80' ERR
python ci/device.py "$1"
