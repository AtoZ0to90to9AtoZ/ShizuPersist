# ShizuPersist

XDA thread: https://xdaforums.com/t/app-free-no-root-open-source-shizupersist-keep-any-shizuku-alive-in-a11-a18.4814076/

Keeps Shizuku alive across reboots on Android 11 and up, including Android 17/18 where apps can no longer flip Wireless debugging with `WRITE_SECURE_SETTINGS`. No root, no Automate, no computer after setup.

**What it does at every boot (once per boot):**
1. Turns **Wireless debugging** on: silently if ShizuPersist is *device owner*, otherwise by opening Developer options and tapping the switch once through its accessibility service (waits for you to unlock first).
2. Waits for your Shizuku to start itself and open port **5555** (set Shizuku to *Start on boot* and *TCP mode* on port 5555).
3. If 5555 never opens, opens each installed app whose package name contains `shizuku` (official, forks, any) and presses **Start**.
4. Optionally opens one app you name (for example a terminal), then goes back home.

Every step is written to the log in the app window, so you can see exactly what it did. One window, one on/off switch.

## The one catch: Wi-Fi
Android itself only starts Wireless debugging while the phone is connected to a Wi-Fi network you trusted (the "Always allow on this network" box). On mobile data alone the setting stays on but Android does not start it (`AdbDebuggingManager: Not connected to any wireless network. Not enabling adbwifi.`). Once Shizuku has opened 5555, that port keeps working after Wi-Fi drops. Any trusted hotspot (a second phone, a travel router) works away from home.

## Setup
1. Install the APK, open ShizuPersist once.
2. Settings > Accessibility > ShizuPersist > On (the tap fallback).
3. In Shizuku: *Start on boot*, and TCP mode on port 5555.
4. **Optional, recommended (silent mode): make it device owner.** Android only allows this with no accounts on the phone:
   - Settings > Passwords & accounts: remove every account (they come back afterwards). Some apps keep a hidden account that blocks this; WhatsApp is a known one, disable it for a moment.
   - From a computer: `adb shell dpm set-device-owner app.shizupersist/.Admin`
   - Add your accounts back, re-enable anything you disabled.
   - To undo: hold **Release device owner** in the app, then uninstall normally.

## Tested on
- Google Pixel 11 Pro XL, Android 18 beta 2: device owner, silent, chain up after every reboot
- Samsung Galaxy A16 (SM-A166U), Android 17 / One UI: device owner, Shizuku back with 5555 two minutes after boot, no taps
- Motorola moto g play 2026, Android 16: accessibility tap fallback (no device owner)

## Requirements
Android 11 (API 30) or newer. Older Android has no Wireless debugging.

## Build
`ANDROID_SDK=/path/to/sdk ./build.sh [keystore] [password-file]` (no Gradle needed).

## Credits
Idea, testing and direction: **AtoZ0to9**

Built with his AI crew: **Olaf** (Claude: code, boot-chain debugging), **Big Dog** (Claude: tower, captures, test plans), **Spare** (Claude: checks), **Duet** (Claude), **Marcellus** (ChatGPT) and **Rupert** (Claude on the Pixel itself, the backup watchdog that made the first no-tap reboots work).
Cat: Maggie. Uses only public Android APIs; Shizuku is by RikkaApps.
