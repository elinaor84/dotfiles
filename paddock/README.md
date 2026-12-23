# Paddock

An Android app for [Rex](https://www.superlogical.com/rex): see the terminal sessions on your Mac, type into them, and get a notification when an agent needs you. Not made by or connected to Superlogical.

![Mockups](docs/mockups/v1.png)

*Mockups, not screenshots.*

## Install
You need JDK 17, the Android SDK with platform 37.2, and a phone with Android 10 or later and USB debugging on.

```sh
cd ~/rex-setup/paddock
export JAVA_HOME=$(/usr/libexec/java_home -v 17) ANDROID_HOME=~/Library/Android/sdk
./gradlew :app:installDebug
```

## Connect to your Mac
**Same Wi-Fi.** Run `scripts/pair.sh` and scan the code in Paddock: Add a computer > Wi-Fi. `--list` shows the paired phones and `--remove NAME` unpairs one.

It needs Remote Login (System Settings > General > Sharing), which also lets anyone on the network try your password. Allow keys only: the top of `scripts/pair.sh` has the two lines for that. On a work Mac, check first that you may turn it on.

**USB or emulator.** Run `scripts/link.sh [serial]`, then Add a computer > USB > Connect. While the link is up, any app on the device can reach Rex. `scripts/link.sh --off` removes it.

**Tailscale.** Built, but never tried with a live connection.

A paired phone has a shell on your Mac through Rex, so keep the app lock on.

## More
[SPEC.md](SPEC.md) has the design, the decisions and what is not checked yet. Tests: `./gradlew :rex:test :ssh:test`.

Licence: [MIT](LICENSE). The fonts JetBrains Mono and Maple Mono are under the [SIL Open Font License](licenses).
