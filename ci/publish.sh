#!/usr/bin/env bash
set -euo pipefail
export PATH="$ANDROID_HOME/build-tools/35.0.0:$PATH"
tag=$GITHUB_REF_NAME
previous=0
count=$(gh release list --exclude-drafts --exclude-pre-releases --json tagName --jq length)
if ((count)); then
  gh release download --pattern update.json --dir previous
  previous=$(jq -er '.versionCode | numbers' previous/update.json)
fi
python ci/manifest.py WalterYT.apk "$tag" "$previous" > update.json
cat update.json
gh release create "$tag" --verify-tag --draft --title "WalterYT $tag" \
  --notes "Preview release of WalterYT for Android 9 and later. This build supports installation and in-app updates. Audio playback and YouTube integration are still in development." \
  WalterYT.apk update.json
gh release download "$tag" --dir staged --pattern WalterYT.apk --pattern update.json
cmp staged/WalterYT.apk WalterYT.apk
cmp staged/update.json update.json
gh release edit "$tag" --draft=false --latest
