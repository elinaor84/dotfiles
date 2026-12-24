# My Rex setup

Three things for [Rex](https://www.superlogical.com/rex), the terminal app. Each works without the others.

- **Sidebar**: your spaces and your agents, in a pane on the left of every tab.
- **droidstream**: the screen of an Android phone or emulator in a pane. Click to tap, drag to swipe.
- **[Paddock](paddock)**: an Android app that shows your Mac's sessions and tells you when an agent needs you.

Not made by or connected to Superlogical.

## Install

You need a Mac with [Homebrew](https://brew.sh), Xcode's command line tools, and the Android SDK for droidstream.

```sh
brew install go scrcpy
git clone https://github.com/elinaor84/dotfiles.git ~/rex-setup
~/rex-setup/install.sh
```

It links files to that folder, so keep it where it is. If you have a `~/.config/rex/init.lua` already, it stays, and the installer prints the lines to add. If Rex is open, run Reload Config from its command palette afterwards.

`look.sh` is optional: tabs on top, no titles above the panes, less space, no animations, no outline around the active pane.

Paddock is installed on its own: see [its README](paddock).

## Sidebar (⌘B)

Click a space or an agent to go there. At the bottom, `android` opens droidstream, `new` adds a space, `grouped` sorts the agents by status and `«` hides the sidebar. Drag its edge to change the width in every tab. An agent with droidstream open in its tab has the name of that device next to it.

Rex deletes a space when its last tab closes. To keep one, go to it and click `pin` next to its name: it then starts again with a new tab, in the folder you pinned it from. Click `pinned` to let it go again.

To switch spaces it needs Remote Control: Rex > Settings > General.

## droidstream (⌃⌘I)

It asks which device if there are several, leaving out the ones you already see in another tab (`s` lists them all), and shows its name above the picture, with the port if it is an emulator. The first start compiles it, which takes a moment.

| | |
|---|---|
| click, drag, wheel | tap, swipe, scroll |
| `h` `b` `r` | Home, Back, recent apps |
| `s` | another device |
| `q` | quit |

It also runs on its own, as `~/.local/bin/droidstream`, in any terminal that knows kitty's graphics. Phones are shown through [scrcpy](https://github.com/Genymobile/scrcpy), emulators through their own screen stream, which is faster.

The idea comes from the simulator mirror in [Oron's dotfiles](https://github.com/oronbz/dotfiles), which does this for iOS.

## Licence

[MIT](LICENSE). Paddock comes with two fonts under the [SIL Open Font License](paddock/licenses).
