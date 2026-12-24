#!/bin/bash
# Makes Rex look plainer: tabs on top, no titles above the panes, less space between them, and no animations.
# Without the outline of the active pane, which would jump to the sidebar for a moment on every click there.
# Needs Rex to be open, with Remote Control on in Settings > General. Settings > Interface changes it all back.
set -euo pipefail
PATH="$PATH:/Applications/Rex.app/Contents/Helpers/Rex Server.rex/Contents/MacOS"

set_interface() { rex do "client.setting.interface.$1" "value=$2" >/dev/null; }

set_interface toolbar.layout above
set_interface panes.headers hidden
set_interface panes.density compact
set_interface animation.style off
set_interface active_panes.active_border false
set_interface active_panes.active_border_animation off
