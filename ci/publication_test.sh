#!/usr/bin/env bash
# Exercise the real staging script offline. The fake CLI records visibility changes.
set -euo pipefail
export GITHUB_REF_NAME=v0.1.1
cp B.apk WalterYT.apk
trap 'rm -rf staged update.json WalterYT.apk visible' EXIT
gh() {
    case "$2" in
      list) echo 0 ;;
      create) [[ "$*" == *--draft* && "$fault" != upload ]] ;;
      download)
        mkdir staged
        cp WalterYT.apk update.json staged/
        if [[ "$fault" == corrupt ]]; then echo damaged >> staged/update.json; fi ;;
      edit) touch visible ;;
      *) return 1 ;;
    esac
}
export -f gh
for fault in upload corrupt none; do
    export fault
    rm -rf staged
    if bash ci/publish.sh; then
        [[ "$fault" == none && -f visible ]]
    else
        [[ "$fault" != none && ! -f visible ]]
    fi
    echo "Publication case $fault passed"
done
