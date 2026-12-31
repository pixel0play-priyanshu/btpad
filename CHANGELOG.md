# Changelog

All notable changes to BTPad. The HID report descriptor has been frozen
since v3.1 — updates install over previous versions with no re-pairing
(the one exception was v3.1 itself, which added mouse buttons 4/5).

## v3.5 — Windows host support

- Windows 10/11 host profile: pair-from-Windows flow, near-linear 0.9×
  pointer gain (Windows adds its own acceleration), touchscreen scroll
  and drag-lock defaults, remembered per device.
- Native AC Pan horizontal scroll — the frozen descriptor already
  carried it, so no descriptor change and no re-pair on any host.
  Shift+Wheel remains a manual fallback.
- Windows shortcuts: Win+D/E/Tab/L, stateful Alt+Tab (tap to walk,
  pause to land), Win+Shift+S snip, Ctrl+Shift+Esc, Alt+F4 — every
  chord ends all-keys-up so modifiers can't stick.
- Presenter extras: Shift+F5 (from here), W (white screen), Ctrl+L
  laser (PowerPoint), alongside F5 / B / Esc and PageUp/PageDown.
- Keyboard layouts: US / UK / English (India), legends + typing
  (₹ = AltGr+4 on en-IN).
- 3-finger Win+Tab / Win+D / Alt+Tab, Ctrl+wheel pinch zoom,
  Back/Forward mouse buttons.
- Sleep/Modern Standby and descriptor-cache re-pair guidance in-app.
- First public release: MIT licence, release-signed APK + AAB,
  SHA-256 checksums. Not yet verified on real Windows hardware —
  reports welcome.

## v3.4 — Horizontal strip, hold-and-slide, support screen

- Bottom-edge horizontal scroll strip mirroring the vertical one:
  momentum, haptic detents, toggleable.
- Hold one finger + slide the other = drag with the button held;
  releasing either finger releases the button.
- Support/Pro screen (core free forever; Pro ₹99/$2.99 planned, not
  wired, nothing gated, no ads, no INTERNET permission).

## v3.3 — Compatibility checker and diagnostics

- Honest compatibility verdict before pairing, shareable masked
  diagnostics report.
- Auto-reconnect capped with jitter, report coalescing that never
  drops button/key transitions, all-keys-up on screen-off.
- Leaner permissions, target API 36, edge-to-edge, predictive back.

## v3.2 — Reliability

- Foreground connected-device service owns HID (survives app-switch,
  lock, rotation), notification actions, QS tile.
- Descriptor frozen and hash-pinned; stuck-key resync.
- Clipboard typing, phone-IME relay, media/presenter mode, gesture
  cheat sheet + HUD, edge scroll strip, pinch zoom, per-device tuning.

## v3.1 — Back/Forward buttons

- Mouse buttons 4/5 (one forget + re-pair on the host), click strip,
  touchscreen-direction scrolling, horizontal-scroll transport setting
  (AC Pan / Shift+Wheel per host).

## v3.0 — Finished-app shell

- Control | Settings | About, first-launch tutorial, per-host
  iOS/Android profiles, persisted tuning, haptics throughout.
