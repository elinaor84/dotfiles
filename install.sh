#!/bin/bash
# Links the Rex config to this folder and builds the sidebar. A file that is already there stays as it is.
# Run it again after a git pull.
set -euo pipefail
cd "$(dirname "$0")"

for tool in go scrcpy; do
  if ! command -v "$tool" >/dev/null; then
    echo "$tool is missing. Run: brew install go scrcpy" >&2
    exit 1
  fi
done

link() {
  if [ -L "$2" ] && [ "$(readlink "$2")" = "$PWD/$1" ]; then return; fi
  if [ -e "$2" ] || [ -L "$2" ]; then
    echo "Left alone, as it is not from here: $2"
    return 1
  fi
  ln -s "$PWD/$1" "$2"
}

config="${XDG_CONFIG_HOME:-$HOME/.config}/rex"
mkdir -p "$config" "$HOME/.local/bin"
(cd sidebar && go build -trimpath -o "$HOME/.local/bin/rex-sidebar.new" .)
mv "$HOME/.local/bin/rex-sidebar.new" "$HOME/.local/bin/rex-sidebar"
# The sidebar starts this again, from the new program.
pkill -f "$HOME/.local/bin/rex-sidebar watch" || true
link droidstream/droidstream "$HOME/.local/bin/droidstream" || true
link rex/sidebar.lua "$config/sidebar.lua" || true
link rex/droidstream.lua "$config/droidstream.lua" || true
if ! link rex/init.lua "$config/init.lua"; then
  echo "Add these lines to it, if they aren't there yet:"
  grep '^require' rex/init.lua
fi
echo "Done. If Rex is open, run Reload Config from its command palette.
After an update, hide and show the sidebar once."
