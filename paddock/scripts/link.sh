#!/bin/bash
# Links a USB or emulator device to this Mac's Rex server. No network port is opened on the Mac,
# but while the link is up any app on the device can reach Rex. Remove it with: scripts/link.sh --off
set -euo pipefail
adb="${ANDROID_HOME:-$HOME/Library/Android/sdk}/platform-tools/adb"
off=
[ "${1:-}" = --off ] && { off=1; shift; }
# The system bash is 3.2, where an empty array counts as unset.
device=()
[ -n "${1:-}" ] && device=(-s "$1")
if [ -n "$off" ]; then
  "$adb" ${device[@]+"${device[@]}"} reverse --remove tcp:7297
  echo "link removed. Paddock keeps a connection that is already open until you close the app."
else
  "$adb" ${device[@]+"${device[@]}"} reverse tcp:7297 "localfilesystem:$HOME/Library/Application Support/rex/server.sock" >/dev/null
  echo "linked: open Paddock and tap Connect"
fi
