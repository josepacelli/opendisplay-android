# OpenDisplay Android

![OpenDisplay banner](web/public/banner.jpg)

[![Tests](https://github.com/josepacelli/opendisplay-android/actions/workflows/tests.yml/badge.svg)](https://github.com/josepacelli/opendisplay-android/actions/workflows/tests.yml)
[![License: GPL-3.0](https://img.shields.io/badge/license-GPL--3.0-blue.svg)](LICENSE)
[![Google Play](https://img.shields.io/badge/Google%20Play-install-3DDC84?logo=googleplay&logoColor=white)](https://play.google.com/store/apps/details?id=io.github.josepacelli.opendisplay)
[![GitHub stars](https://img.shields.io/github/stars/josepacelli/opendisplay-android?style=flat)](https://github.com/josepacelli/opendisplay-android/stargazers)

**Turn your spare Android tablet into a second monitor for your Mac** — free, open source, no
subscription. A Duet Display, Sidecar and Spacedesk alternative for anyone who already owns an
Android tablet or phone and wants a real extended display, not just screen mirroring.

Unofficial Android client for [OpenDisplay](https://github.com/peetzweg/opendisplay), filling the
role of Sidecar/Duet Display: a real extended display (not just mirroring), low-latency H.264,
over WiFi or USB, with touch and scroll input — speaking the same network protocol as the
official app, with no changes required on the Mac side.

[Website & download](https://opendisplay.jpmo.dev.br) ·
[How it works](#how-it-works) · [Screenshots](#screenshots) · [Features](#features) ·
[Compare](#compare) · [Install](#install) · [Usage](#usage) · [Build](#build) ·
[Star History](#star-history) · [License](#license)

The original OpenDisplay project only ships an iOS/iPadOS client. This repository is the Android
version: the wire protocol, framing and Annex-B handling are ported from the upstream Swift
client, while the Android UI and `MediaCodec` pipeline are written fresh in Kotlin.

## How it works

```
MAC (sender, original project, unmodified)         ANDROID (this project)
CGVirtualDisplay
  → ScreenCaptureKit → VideoToolbox H.264
  → TCP [4-byte length BE][Annex-B frame] ══════→ listens on port 9000
                                                        → MediaCodec (Surface) → SurfaceView
  ← control JSON (hello, touch, scroll, ping) ════
```

The Android device listens and the Mac connects — that's what lets it work over WiFi with zero
manual setup, via mDNS/Bonjour discovery (`_opensidecar._tcp`).

## Screenshots

<img src="web/public/screenshots/tablet-mirroring-site.jpeg" alt="Android tablet on a desk, mirroring this project's website from the Mac over WiFi" width="420"> <img src="web/public/screenshots/app-home.jpeg" alt="OpenDisplay Android app home screen, listening on port 9000 and waiting for the Mac to connect" width="420">

No staged mockups — real hardware, real WiFi connection. More shots (settings, mid-session
mirroring, the Mac's Displays panel) on the [website](https://opendisplay.jpmo.dev.br/#screenshots).

## Features

- H.264 video reception via `MediaCodec` (hardware decoding), straight to a `Surface`.
- Handshake, ping/pong and mDNS discovery compatible with the original Mac sender's protocol.
- One-finger touch becomes a mouse click/drag; a two-finger gesture becomes scroll (both in
  Extend mode — Mirror mode on the Mac app is view-only, touch and scroll are silently ignored there).
- Pinch to zoom into the video and, once zoomed, drag with three fingers to pan around it — both
  client-side (no wire protocol change) and touch still lands on the right spot on the Mac while
  zoomed. Both can be turned off in Settings.
- Stylus support, including tilt.
- Overlaid remote cursor (dot or decoded sprite, mirroring the Mac's cursor).
- Foreground service: the connection survives the app going to background and resumes correctly
  after unlocking the screen.
- Auto-enters Picture-in-Picture when you leave the app while connected — same as Netflix/Prime
  Video — so the video keeps playing in a floating window while you use something else.
- Editable mDNS name, manual IP:port connection as a fallback, and this device's own address in
  Settings for troubleshooting.
- Optional performance HUD (fps, end-to-end latency, RTT), with a configurable corner.
- In-app "What's new" changelog and an update banner when the Mac asks for a newer version.
- Adaptive UI (Jetpack Compose, edge-to-edge) for phone and tablet, in 7 languages.

## Compare

For using an Android tablet as an external monitor, against the best-known alternatives:

| | OpenDisplay Android | Duet Display | Spacedesk |
|---|---|---|---|
| Price | Free | Paid | Free (core) |
| Open source | GPL-3.0 | No | No |
| Account required | No | Yes | No |
| Same protocol as OpenDisplay Mac | Yes | No | No |
| Central server | None | Yes | No |

## Requirements

- Android 8.0 (API 26) or higher.
- Same WiFi network as the Mac, or a USB cable (see below).
- The original [OpenDisplay](https://github.com/peetzweg/opendisplay) Mac app, unmodified.
- Tested on real hardware (Samsung Galaxy Tab S9 FE+ and Galaxy Note10+/Tab S7+, Android 12
  through 16) — not yet across a wide range of devices.

## Install

[<img src="https://play.google.com/intl/en_us/badges/static/images/badges/en_badge_web_generic.png" alt="Get it on Google Play" height="80">](https://play.google.com/store/apps/details?id=io.github.josepacelli.opendisplay)

Google Play is the only distribution channel. Past GitHub Releases were removed; the old tags
stay in the repo.

## Build

```sh
./gradlew assembleDebug          # build
./gradlew installDebug           # install on a connected device/emulator
adb logcat -s OpenDisplay:*      # app logs
```

Requires the Android SDK installed, with `ANDROID_HOME`/`local.properties` pointing to it.

Unit tests and the 95% line-coverage gate that CI enforces:

```sh
./gradlew testDebugUnitTest
./gradlew jacocoCoverageVerification
```

For a signed release bundle, set up a release keystore and a `keystore.properties` file at the
repo root (both kept out of version control) — see `app/build.gradle.kts` for the expected
format, then run `./gradlew bundleRelease`.

## Usage

1. Open the app on Android — it starts advertising itself via mDNS and listening on port 9000.
2. On the Mac, open the original OpenDisplay app in `extend` mode (WiFi) and pick the Android
   device from the list.
3. If the Mac doesn't see the device, check that both are on the same WiFi network and that it
   isn't blocking multicast/mDNS traffic — the Mac app has no manual IP-entry field, so WiFi
   discovery is the only supported path (USB is the fallback, see below).

Over USB, plug the cable in: the Mac app (v1.28.0 or newer) switches the device into Android
Open Accessory mode and Android asks once whether to open OpenDisplay. No `adb`, no developer
options. As an alternative, `adb forward` also works, without requiring `usbmuxd`; it's covered in
[peetzweg/opendisplay's `Mac/OpenSidecarMacApp.swift`](https://github.com/peetzweg/opendisplay) —
the Mac app dials plain TCP to a configured `host`/`port` override when set, which `adb forward`
can tunnel over USB to this app's existing listener on port 9000.

## Relationship to the original project

This is an independent client, maintained separately, that implements the same network protocol
as [OpenDisplay](https://github.com/peetzweg/opendisplay) (`peetzweg/opendisplay`) to interoperate
with the original Mac app without requiring any change to it. It is not affiliated with the
original project's author.

## Acknowledgments

- [@gaeaearth](https://github.com/gaeaearth) has been this project's most active early tester —
  reported the Android 12/13 launch crash
  ([#4](https://github.com/josepacelli/opendisplay-android/issues/4)), the screen-timeout/
  reconnect issues ([#10](https://github.com/josepacelli/opendisplay-android/issues/10), also the
  suggestion behind the idle-screen fix in
  [#28](https://github.com/josepacelli/opendisplay-android/issues/28)), and the misleading
  manual-connection hint ([#18](https://github.com/josepacelli/opendisplay-android/issues/18)).
  Thank you for the sustained, careful bug reports.
- [@edoardomich](https://github.com/edoardomich) fixed the Android 12/13 launch crash
  ([#5](https://github.com/josepacelli/opendisplay-android/pull/5)).
- [@jpbhdrey](https://github.com/jpbhdrey) built the USB accessory (AOA) transport
  ([#33](https://github.com/josepacelli/opendisplay-android/pull/33)) — plug the cable, tap the
  system's prompt, no developer options or `adb` dance required.
- [@dyss1992](https://github.com/dyss1992) reported the Mirror mode aspect ratio bug on some
  Qualcomm decoders, with a controlled before/after comparison that made the root cause obvious
  ([#44](https://github.com/josepacelli/opendisplay-android/issues/44)), and suggested the
  immersive fullscreen mode
  ([#45](https://github.com/josepacelli/opendisplay-android/issues/45)).
- [@gilsonfiho](https://github.com/gilsonfiho) hardened the app and CI: pinned GitHub Actions to
  commit SHAs ([#153](https://github.com/josepacelli/opendisplay-android/pull/153)), truncated the
  peer-supplied update message
  ([#162](https://github.com/josepacelli/opendisplay-android/pull/162)), and rejected session
  takeover by a different peer
  ([#165](https://github.com/josepacelli/opendisplay-android/pull/165)).

## Support

One-person side project, built evenings and weekends, not a company. If it saved you from buying
a monitor, [a tip on Ko-fi](https://ko-fi.com/Q3D5259MWT) helps keep it maintained and free for
everyone.

## Star History

<a href="https://star-history.com/#josepacelli/opendisplay-android&Date">
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="https://api.star-history.com/svg?repos=josepacelli/opendisplay-android&type=Date&theme=dark" />
    <source media="(prefers-color-scheme: light)" srcset="https://api.star-history.com/svg?repos=josepacelli/opendisplay-android&type=Date" />
    <img alt="Star History Chart" src="https://api.star-history.com/svg?repos=josepacelli/opendisplay-android&type=Date" />
  </picture>
</a>

## License

GPL-3.0, the same license as the original project. See [`LICENSE`](LICENSE) and
[`NOTICE`](NOTICE) for copyright notices.
