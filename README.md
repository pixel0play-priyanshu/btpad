<div align="center">

# BTPad

**Your Android phone is the mouse.**

A Bluetooth HID trackpad + keyboard for iPhone/iPad, Windows 10/11,
Android TV and other Android hosts — no host app, no Wi-Fi, no account.

[![Release](https://img.shields.io/github/v/release/pixel0play-priyanshu/btpad)](https://github.com/pixel0play-priyanshu/btpad/releases/latest)
[![Downloads](https://img.shields.io/github/downloads/pixel0play-priyanshu/btpad/total)](https://github.com/pixel0play-priyanshu/btpad/releases)
[![License: MIT](https://img.shields.io/badge/license-MIT-amber.svg)](LICENSE)
[![Size](https://img.shields.io/badge/APK-~101%20KB-blue.svg)](https://github.com/pixel0play-priyanshu/btpad/releases/latest)
[![No INTERNET permission](https://img.shields.io/badge/INTERNET%20permission-none-success.svg)](#privacy)
[![Android](https://img.shields.io/badge/Android-9%2B-green.svg)](#requirements)

[**Download**](https://github.com/pixel0play-priyanshu/btpad/releases/latest) ·
[Website](https://priyanshu-fr.pages.dev/btpad) ·
[Privacy](https://priyanshu-fr.pages.dev/btpad-privacy) ·
[Changelog](CHANGELOG.md) ·
[Report an issue](https://github.com/pixel0play-priyanshu/btpad/issues)

</div>

---

BTPad speaks standard **Bluetooth HID** — the same protocol as a real
wireless mouse and keyboard. Pair once from the host device and your
phone becomes a full-screen trackpad, a keyboard, a media remote and a
presentation clicker. The core app is **free, offline and ad-free
forever**: ~101 KB, no INTERNET permission, no tracking, no data
collected.

> **Honest first:** BTPad needs a phone whose firmware allows Bluetooth
> HID *device* mode. Many phones allow it; some (certain Realme/ColorOS
> builds) block it in firmware, and no app can fix that. BTPad's
> built-in compatibility checker gives you a straight verdict before
> you waste time pairing. See [Compatibility](#compatibility).

## Features

| Area | What you get |
|---|---|
| **Trackpad** | Tap / right-click, drag, hold-one-finger + slide-the-other, drag-lock, momentum scrolling, pinch zoom, 3-finger gestures, Back/Forward buttons |
| **Scroll strips** | Right-edge vertical and bottom-edge horizontal strips with haptic detents; native AC Pan horizontal scroll where the host supports it |
| **Keyboard** | US / UK / English (India) layouts with legends, sticky modifiers, shortcut rail, type-from-clipboard, phone-IME relay |
| **Windows** | Pair-from-Windows flow, near-linear pointer gain, Win+D/E/Tab/L, stateful Alt+Tab, Win+Shift+S snip, Ctrl+Shift+Esc, Alt+F4, PowerPoint presenter (F5 / Shift+F5 / B / W / laser) |
| **iOS / iPadOS** | AssistiveTouch cursor support, Cmd+[ / Cmd+] for Back/Forward, per-host tuning remembered per device |
| **Media & presenter** | Play/pause, volume, track skip; slide prev/next, blank/white screen, laser pointer |
| **Reliability** | Foreground service survives app-switch/lock/rotation, auto-reconnect with backoff, stuck-key resync, all-keys-up on disconnect/screen-off, QS tile |
| **Diagnostics** | Compatibility checker with honest verdict, shareable masked diagnostics report |
| **Feel** | Haptics throughout (click/key/scroll, adjustable), gesture cheat sheet + HUD, first-launch tutorial |

## Install

1. Download **`BTPad-3.5.apk`** from the
   [latest release](https://github.com/pixel0play-priyanshu/btpad/releases/latest).
2. Verify it (optional but recommended) against `SHA256SUMS.txt` in the
   same release:
   `ccb27bffe60a10ea1928f49447107438d6d4fa2f2fb54344c6b5fb424b7e56e2`
3. Allow installs from your browser when Android asks, then install.
   *(Coming from an older debug-signed build? Uninstall it first, then
   re-pair once — the release build uses the permanent signing key.)*
4. Open BTPad and run the **compatibility check**.
5. Pair **from the host**: on Windows, *Settings → Bluetooth & devices →
   Add device → Bluetooth → BTPad*. On iPhone/iPad, enable
   **AssistiveTouch** for the cursor, then pair in Bluetooth settings.

## Compatibility

| Host | Status |
|---|---|
| Windows 10/11 | Supported — dedicated host profile (v3.5). Not yet verified on real Windows hardware by the author; reports welcome. |
| iPhone / iPad (AssistiveTouch) | Supported — cursor, keyboard, media, presenter. |
| Android TV | Generally works. |
| Android phones as host | Mixed — many filter combo HID from another phone and may silently refuse. Host-side limit, not fixable app-side. |

**Requirements:** Android 9+ (API 28) phone with Bluetooth HID device
mode enabled in firmware. Some firmware ships
`profile_supported_hid_device=false` (e.g. Realme X7 5G) — the app
names this in its diagnostics instead of failing silently.

## Screenshots

Real device screenshots are on the way — they need a HID-capable phone,
and mock-ups would be dishonest. Contributions of real screenshots are
very welcome via [issues](https://github.com/pixel0play-priyanshu/btpad/issues).

## Privacy

- **No INTERNET permission** — the app cannot phone home.
- **No data collected, no telemetry, no ads, no account.**
- Clipboard typing is paced and capped, never logged.
- Diagnostics reports are masked and only leave the phone when you
  share them yourself.

Full policy: <https://priyanshu-fr.pages.dev/btpad-privacy>

## Support the project

Core BTPad stays free regardless. If it helps you, a small tip helps me
make more free apps. An optional one-time **Pro** unlock (₹99 / $2.99 —
macros, presenter extras, more saved hosts, themes) is planned; it is
not wired into this build and nothing is gated today.

## Build from source

```bash
bash build.sh   # validates the frozen HID descriptor, builds the APK
```

Package `com.priyanshu.btpad`, no third-party dependencies. The HID
report descriptor is **frozen** (SHA-256 pinned in `Descriptor.java`,
checked by `validate_descriptor.py`) so existing pairings never break
across updates.

## Acknowledgements

Gesture and architecture patterns studied from Linkpad, BlueSlate,
KeyboardIni and AirDeck (MIT) and FluxPad (Apache-2.0), reimplemented
from scratch. Bluke (AGPL): ideas only, no code.

## Licence

[MIT](LICENSE) © 2026 Priyanshu

---

<div align="center">

Made by [Priyanshu](https://priyanshu-fr.pages.dev) ·
contact.priyanshu.fr@gmail.com

</div>
