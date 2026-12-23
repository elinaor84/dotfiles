#!/bin/bash
# Pairs a phone on the same network with this Mac's Rex: shows a code to scan in Paddock.
#
#   scripts/pair.sh                show a code, good for one phone and five minutes
#   scripts/pair.sh --list         show the paired phones
#   scripts/pair.sh --remove NAME  unpair one phone, also if it is connected now
#   scripts/pair.sh --remove-all   unpair every phone
#
# A paired phone logs in over SSH with a key of its own. That key can reach Rex and nothing else:
# no shell, no files, no other ports. (Rex itself is a shell, so treat the phone as one.)
#
# SSH has to be on for this (System Settings > General > Sharing > Remote Login). That by itself also
# lets anyone on the same network try your account's password. To allow keys only, put these two lines
# in /etc/ssh/sshd_config.d/050-keys-only.conf:
#   PasswordAuthentication no
#   KbdInteractiveAuthentication no
set -euo pipefail
umask 077
keys="$HOME/.ssh/authorized_keys"
socket="$HOME/Library/Application Support/rex/server.sock"
self="$(cd "$(dirname "$0")" && pwd)/$(basename "$0")"

say() { echo "$1" >&2; }

# One at a time. A lock whose owner died doesn't count.
is_mine=
lock() {
  mkdir -p "$HOME/.ssh"
  for _ in $(seq 50); do
    shlock -f "$HOME/.ssh/paddock.lock" -p $$ && { is_mine=1; return; }
    sleep 0.1
  done
  say "Another pairing is in the way. Try again."
  return 1
}
unlock() {
  [ -z "$is_mine" ] || rm -f "$HOME/.ssh/paddock.lock"
  is_mine=
}

# Drops the lines that match $1 and adds $2, if given. The new file is written in full beside the old one
# and then takes its place, so the other keys in it are safe whatever goes wrong. Call it with the lock.
edit_keys() {
  local target new status=0
  [ -e "$keys" ] || : > "$keys"
  target=$(realpath "$keys")
  new=$(mktemp "$target.XXXXXX")
  cp -p "$target" "$new"
  # grep says 1 when no line is left, and more when it failed.
  grep -avE "$1" "$target" > "$new" || status=$?
  if [ "$status" -gt 1 ] || ! printf '%s' "${2:+$2$'\n'}" >> "$new" || ! mv -f "$new" "$target"; then
    rm -f "$new"
    say "Could not change $keys. It is as it was."
    return 1
  fi
}

# Run by sshd for the phone that scanned the code: takes its key, and uses the code up in the same step.
enroll() { # id
  local line key name
  IFS= read -r -t 20 line
  [[ $line =~ ^ecdsa-sha2-nistp256\ [A-Za-z0-9+/=]{100,200}\ [A-Za-z0-9._-]{1,40}$ ]] || { echo "not a key"; return 1; }
  key=${line#* }
  key=${key% *}
  # Two phones of one model are two phones, and one that pairs again is still itself.
  name="${line##* }-$(printf '%s' "$key" | openssl dgst -sha256 -r | cut -c1-6)"
  lock || return 1
  trap unlock EXIT
  grep -aq " paddock-pairing-$1\$" "$keys" || { echo "used up"; return 1; }
  # The key is looked up again for every connection, so that unpairing also stops a phone that is logged in.
  edit_keys " paddock-pairing-$1\$| ${key//+/\\+} paddock:" \
    "restrict,command=\"/usr/bin/grep -aqs ' paddock:$name\$' ~/.ssh/authorized_keys && exec /usr/bin/nc -U '$socket'\" ecdsa-sha2-nistp256 $key paddock:$name"
  echo ok
}

# Ends the logins that lead to Rex. Phones that are still paired log in again by themselves.
cut_off() {
  local pid
  for pid in $(pgrep -u "$UID" -f "^/usr/bin/nc -U $socket\$" || true); do
    kill "$(ps -o ppid= -p "$pid" | tr -d ' ')" 2>/dev/null || true
    kill "$pid" 2>/dev/null || true
  done
}

remove() { # pattern of a name
  grep -aqsE " paddock:$1\$" "$keys" || { say "No such phone. See scripts/pair.sh --list"; return 1; }
  lock
  trap unlock EXIT
  edit_keys " paddock:$1\$"
  cut_off
  echo "Unpaired."
}

case "${1:-}" in
  --enroll) [[ ${2:-} =~ ^[0-9a-f]{16}$ ]] || exit 1; enroll "$2"; exit ;;
  --list) grep -aoE ' paddock:[A-Za-z0-9._-]+$' "$keys" 2>/dev/null | cut -d: -f2 || echo "no paired phones"; exit ;;
  --remove) [[ ${2:-} =~ ^[A-Za-z0-9._-]+$ ]] || { say "Which phone? See scripts/pair.sh --list"; exit 1; }; remove "${2//./\\.}"; exit ;;
  --remove-all) remove '[A-Za-z0-9._-]+'; exit ;;
  "") ;;
  *) sed -n '2,7s/^# \{0,1\}//p' "$self"; exit 1 ;;
esac

nc -z -G 2 127.0.0.1 22 2>/dev/null || { say "Turn on Remote Login first: System Settings > General > Sharing. See the top of this script for what that opens."; exit 1; }
[ -S "$socket" ] || { say "Rex isn't running."; exit 1; }

id=$(openssl rand -hex 8)
work=$(mktemp -d)
window=

# Each step runs whether or not the one before it worked. The code comes first: it is a login while it lasts.
clean_up() {
  local status=$?
  set +e
  trap - EXIT
  unlock
  if grep -aqs " paddock-pairing-$id\$" "$keys"; then lock; edit_keys " paddock-pairing-$id\$"; unlock; fi
  rm -rf "$work"
  [ -z "$window" ] || kill "$window" 2>/dev/null
  exit "$status"
}
trap clean_up EXIT
trap 'exit 130' INT TERM HUP

openssl ecparam -name prime256v1 -genkey -noout -out "$work/key" 2>/dev/null
public=$(ssh-keygen -y -f "$work/key")
lock
edit_keys " paddock-pairing-[0-9a-f]+\$" \
  "restrict,expiry-time=\"$(date -v+5M +%Y%m%d%H%M%S)\",command=\"'$self' --enroll $id\" $public paddock-pairing-$id"
unlock

url64() { base64 | tr -d '\n=' | tr '+/' '-_'; }
# An EC key in DER is 7 bytes, the 32 secret ones, 17 more, and the 65 public ones.
openssl ec -in "$work/key" -outform DER > "$work/der" 2>/dev/null
key=$({ dd if="$work/der" bs=1 skip=7 count=32; tail -c 65 "$work/der"; } 2>/dev/null | url64)
host_key=$(cut -d' ' -f2 /etc/ssh/ssh_host_ecdsa_key.pub | base64 -d | openssl dgst -sha256 -binary | url64)
code="paddock://pair?u=$USER&h=$(scutil --get LocalHostName).local"
for interface in $(ifconfig -l); do
  case $interface in en*|bridge*) ip=$(ipconfig getifaddr "$interface" 2>/dev/null) && code+="&h=$ip" ;; esac
done
code+="&k=$host_key&i=$key"

CODE="$code" swift - "$work/Scan in Paddock.png" <<'SWIFT'
import CoreImage
import Foundation
let filter = CIFilter(name: "CIQRCodeGenerator")!
filter.setValue(Data(ProcessInfo.processInfo.environment["CODE"]!.utf8), forKey: "inputMessage")
filter.setValue("L", forKey: "inputCorrectionLevel")
let code = filter.outputImage!.samplingNearest()
// A white edge four modules wide, which scanners look for.
let framed = code.composited(over: CIImage(color: .white).cropped(to: code.extent.insetBy(dx: -4, dy: -4)))
let picture = framed.transformed(by: CGAffineTransform(scaleX: 10, y: 10).concatenating(CGAffineTransform(translationX: 40, y: 40)))
try CIContext().writePNGRepresentation(
  of: picture, to: URL(fileURLWithPath: CommandLine.arguments[1]), format: .RGBA8, colorSpace: CGColorSpace(name: CGColorSpace.sRGB)!)
SWIFT
# In a window of its own, because a terminal can be too small for it and would keep it in its scrollback.
qlmanage -p "$work/Scan in Paddock.png" >/dev/null 2>&1 &
window=$!

echo "In Paddock: Add a computer > Wi-Fi > Scan the code"
echo "Good for five minutes. Control-C to cancel."
before=$("$self" --list)
for _ in $(seq 300); do
  if ! grep -aq " paddock-pairing-$id\$" "$keys"; then
    after=$("$self" --list)
    echo "Paired with $(comm -13 <(sort <<<"$before") <(sort <<<"$after") | grep . || echo "a phone it knew, or a newer code replaced this one")."
    exit 0
  fi
  sleep 1
done
say "The code expired."
exit 1
