# BTPad

Android phone as a Bluetooth HID trackpad + keyboard for iPhone/iOS,
Windows 10/11, Android TV and some Android hosts. Honest limit: many Android *phone*
hosts filter combo HID from another phone and may silently refuse —
host-side, not fixable app-side. No host app, no network, zero telemetry.

v3.5 (five-AI consensus): Windows host profile — pair from the Windows
side, native cursor/keyboard/Back-Fwd/AC Pan horizontal scroll (the
frozen v3.1 descriptor already carried AC Pan 0x0C/0x0238 in the mouse
report, so NO descriptor change and no re-pair on any host; Shift+Wheel
remains a manual fallback), near-linear 0.9x pointer gain (Windows adds
its own acceleration), touchscreen scroll + drag-lock latch defaults,
Win+D/E/Tab/L, stateful Alt+Tab (tap to walk, pause to land), snip
Win+Shift+S, Ctrl+Shift+Esc, Alt+F4, PowerPoint presenter extras
(Shift+F5/white/laser Ctrl+L; Prev/Next = PageUp/Down, F5/B/Esc),
Win key + Windows shortcut rail, US/UK/English-India keyboard layouts
(legends + typing; UK non-US usages, ₹ = AltGr+4 en-IN), 3-finger
Win+Tab/Win+D/Alt+Tab, Ctrl+wheel pinch. Sleep/Modern Standby and
descriptor-cache re-pair notes in-app. NOT Windows-hardware-tested yet
(AC Pan direction per app, Win+L, Alt+Tab persistence, UK/IN symbols,
sleep reconnect, pointer feel).

v3.3 (five-AI consensus): compatibility checker + honest unsupported
verdict on ConnectHome, shareable diagnostics report (copy + share
sheet, compat line included), auto-reconnect capped at 8 attempts with
jitter (iOS manual after 2), 12ms pointer/scroll report coalescing that
never delays/drops button/key/consumer transitions, all-keys-up also on
screen-off, BLUETOOTH_SCAN + battery-opt-request permissions removed
(bonded-host flow; battery exemption via Settings list), target API 36,
edge-to-edge insets + predictive back. Descriptor byte-identical to
v3.1/v3.2 — installs over, no re-pairing. NOT device-tested; Realme X7
firmware HID block unchanged.

v3.2: foreground connectedDevice service owns HID (survives app-switch/
lock/rotation) + notification Disconnect/Resync/Reconnect, auto-reconnect
backoff (wanted-flag; iOS manual after 2 fails), QS tile, descriptor
FROZEN at v3.1 bytes (SHA-256 pinned in Descriptor.java +
validate_descriptor.py, run by build.sh — no re-pair from v3.1),
stuck-key resync, clipboard typing (paced, cap 5000, US layout, never
logged), phone-IME relay (sentinel/diff), media/presenter mode
(volume keys = slides), gesture cheat sheet + HUD from one table,
edge scroll strip, pinch-zoom (mode-locked; Ctrl+wheel Android,
Cmd+=/- iOS some-apps), per-MAC tuning overrides, diagnostics ring log
+ masked copy-report, battery-optimisation prompt. Patterns studied
from Linkpad/BlueSlate/KeyboardIni/AirDeck (MIT) + FluxPad (Apache-2.0),
reimplemented; Bluke (AGPL) ideas only, no code.

v3.1: mouse Back/Forward buttons (descriptor buttons 4/5 — **Forget +
re-pair once on the host**, hosts cache descriptors), click strip
Left/Right/Back/Fwd on by default, touchscreen-direction scrolling by
default on both host profiles, horizontal-scroll transport setting
(Auto = Shift+Wheel for iPhone since AssistiveTouch ignores AC Pan,
AC Pan for Android hosts; AC Pan / Shift+Wheel / Both overridable),
optional 3-finger swipe Back/Forward. On iPhone, Back/Forward send
Cmd+[ / Cmd+] because iOS ignores mouse buttons 4/5; Android hosts get
the real buttons (system Back).

v3.0: finished-app shell (Control | Settings | About), trackpad/keyboard
only while connected, first-launch tutorial, per-host iOS/Android profiles,
all tuning in Settings (persisted), horizontal scroll via AC Pan,
haptics throughout (click/key/scroll toggles + strength).

Build: `bash build.sh` → `~/workspace/your_files/BTPad.apk`
(package com.priyanshu.btpad, debug-signed, installs over previous versions).
Note: some firmware ships profile_supported_hid_device=false (ColorOS
builds, incl. Realme X7 5G) — registerApp refusal is then a firmware
flag, fixable only by root/update; the app names this in About/diagnostics.

v3.4: bottom-edge horizontal scroll strip (mirrors right-edge vertical,
toggleable, momentum + haptic detents, AC Pan/Shift+Wheel per host
mode), hold-one-finger + slide-the-other drag (button held, badge,
release on either lift), monetisation UI — core free/offline/ad-free
forever, Pro screen ₹99/$2.99 one-time (macros/presenter extras/>2
hosts/themes) + tip jar ₹49/₹99/₹199, Entitlement gate stub-ready for
Play Billing (NOT wired in this build, no fake purchases, no AdMob, no
INTERNET; Pro only sellable after compat check passes; existing free
features not hard-gated until Billing is live). Descriptor unchanged.
