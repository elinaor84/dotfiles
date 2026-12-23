# Android client for Rex: spec

2026-12-16. Placeholder name "Paddock"; "Rex" and its logo belong to Superlogical, so the app needs its own name and icon.

## Status
Built and checked on an emulator: sessions, terminal, key bar and its editor, composer, pane grid, search, filter, new session / tab / split, zoom, clear, close with undo, taking a terminal back from another device, reconnecting, themes, dark mode, rotation, notifications with Reply, app lock, adding a computer by address.

Checked on a OnePlus with Android 17, 2026-12-23: USB link, fingerprint lock, terminal, keyboard, notifications, split, undo, pane grid, and all of it over Wi-Fi: pairing, losing and regaining the network, 20,000 lines of output.

Not checked: a live Tailscale connection, a phone hotspot, and networks that keep their devices apart, as guest Wi-Fi often does.

Run it: `./gradlew :app:installDebug`, then `scripts/link.sh [serial]`, then Add a computer > USB > Connect.

## Decisions
- **Reply** on a notification is offered only when a program is done. A blocked program is often at a menu, where a typed line and Enter would pick an answer unseen; its notification opens the pane instead. With the app lock on, and on Android 10 and 11, Reply opens the pane with the message box ready rather than sending from the notification. On the home card, Reply does the same.
- **Ownership:** opening a terminal, or coming back to it, fits it to this screen. Leaving the app gives it back. A reconnect never takes it from someone at the computer.
- **Message box:** commands to a shell are typed as is, and Enter runs them. Messages to an agent may be corrected (a setting), and Enter starts a new line. Enter depends only on what is in front, not on the setting. A field without a type is the only one SwiftKey leaves alone without bringing up OnePlus's password keyboard.
- **Lost connection:** what is typed while there is none is dropped, never sent later.
- **App lock** is on by default and can't be turned off while a computer is added over the network. Such a computer can't be added on a device without a screen lock.
- **Addresses** are `https` or `ssh`. Plain `http` is allowed only for the USB link, on the device's own loopback.
- **Pairing** passes a one-time login in the code: it can only hand over the phone's own key, once, within five minutes. The phone's key is made in its secure hardware. The code also carries the Mac's host key, so nothing else can pose as the Mac.
- **Finding the Mac:** where it last answered, then by its `.local` name through Android, then by asking each local network for that name, then by the addresses it had when it was paired. Android itself doesn't look up `.local` names while its own network is mobile data, which is the hotspot case.
- **Unpairing** (`scripts/pair.sh --remove NAME`) also ends the phone's running login. The key is looked up again for every connection, so an old login can't open new ones.
- **authorized_keys** is replaced in one step, never emptied and refilled: other keys in it aren't ours to lose.
- **The Mac's sidebar** (`rex-sidebar`, a pane labelled "sidebar" in every tab) is left out of all lists, counts and grids here.
- **Undo** is offered for ten seconds after a close, for the last pane or session closed.

## Sources
- Features: Rex for iOS 1.0.2 ([settings](https://www.superlogical.com/rex/docs/reference/ios-settings), [actions](https://www.superlogical.com/rex/docs/reference/ios-actions), App Store listing and screenshots).
- Protocol: the guide every Rex server serves at `GET /llms.txt` (API revision 41), which says it is for writing your own client.

## What it does
Shows every terminal session running on your computers, lets you type into them, and tells you when an agent needs you. Sessions keep running on the computer; the phone is a window onto them.

## v1 screens
| Screen | From iOS | Contents |
|---|---|---|
| Sessions | home | Hosts > sessions > tabs. Row: program icon, name, directory, status line, age, Blocked / Done badge. Search, host filter, "needs you" view, new session and new tab |
| Terminal | terminal | Live Ghostty terminal, scrollback, select and copy, paste, links. Tab switcher, key bar (Esc, Tab, Ctrl, arrows, Ctrl-C), composer for whole messages |
| Pane grid | multitask | Live thumbnails of a session's panes; tap to open |
| Add host | connect sheet | Wi-Fi: scan the code `scripts/pair.sh` shows. USB link. Tailscale: scan the `rex server tailscale pair` code, or enter an address |
| Settings | settings | Hosts, light / dark, themes, font and size, key bar, notifications |

Pane and session actions in v1: new, rename, close, undo close, split, zoom, clear.

## Beyond iOS
Notification when a program turns `blocked`, fails or finishes. It comes from Rex's program status events, or a desktop notification from a program that reports no status, through a foreground service. The iOS reference lists no notification setting.

## Later
Photo and file insert, command palette, port forwarding, custom themes, cursor shaders, built-in Tailscale, hardware keyboard settings, remote control from `rex do`, tablets.

## Not possible from public docs
The iOS "Pair via QR Code" over Superlogical's own relay. Its wire protocol is not documented, so v1 uses Tailscale's code instead.

## How it connects
| | Transport | Use |
|---|---|---|
| Development | `adb reverse` from the device to Rex's private Unix socket (checked on an emulator) | No network port is opened on the Mac. Remove it after testing: any app on the device can use it |
| Same network | SSH, with a key that can run only `nc -U` to Rex's socket. `scripts/pair.sh` sets it up | Needs Remote Login on the Mac. The phone gets no shell, files or forwarding, only Rex |
| Remote | HTTPS to the Rex server over the Tailscale app | Access limited to your own Tailscale login |

- One control WebSocket per host (`/api/control`, `rex.control.v1`, JSON): `session.bootstrap`, then events. Resume with the reconnect token within 60 s.
- One data WebSocket per open terminal (`/api/data`, `rex.data.terminal.v1`, binary), opened with a ticket from `data.connect`. After a drop the screen is read again rather than resumed by byte count.
- Typing goes straight to the program with `com.superlogical.terminal.write`, so Rex's own key bindings don't run. Opening a pane claims it (`session.own_block`).
- Never log reconnect tokens, tickets or pairing links. The reconnect token stays in memory.

## Build
- Kotlin, Compose, Material 3, coroutines, OkHttp. minSdk 29. One activity.
- Modules: `:ssh` (the way to a computer on the same network, pure JVM, on JSch), `:rex` (protocol, pure JVM, tested against messages recorded from a server) and `:app`.
- Terminal: `io.github.xchacha20-poly1305:libghostty-compose` (MIT).

## Order of work
1. **Protocol:** connect, list sessions, follow events. Done when the list matches `rex ls` live.
2. **Terminal:** stream, draw, type, resize, resume. Done when vim and Claude Code are usable.
3. **Sessions UI:** the approved mockups, pane grid, actions.
4. **Phone:** Tailscale host, code scan, reconnect after sleep and network change.
5. **Alerts:** blocked and done notifications with Reply.

## Risks
- **Terminal snapshot.** Each stream starts with a Ghostty snapshot. A code search found no support for it in the library's 0.6.0. Start by seeding the screen with `terminal.format` as VT, then follow the stream. If first frames look wrong, use the snapshot reader in Rax's `ghostty` module (MIT), which needs Zig and the NDK to build.
- **The library is young** (0.x, unstable API). Only the terminal, key bar and theme picker use it.
- **Access.** Whoever holds the unlocked phone has a shell on the computer. The app lock covers this.
