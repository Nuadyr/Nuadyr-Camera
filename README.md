<p align="center"><img src=".repo/header.svg" alt="Nuadyr Camera: a free, open-source point-and-shoot camera app for Android" width="640"></p>

# Nuadyr Camera: Open-Source Point-and-Shoot Camera App for Android

**Point, tap, get a clean photo.** Nuadyr Camera is a free, open-source camera app for Android 15 and newer. It works like a true point-and-shoot: every photo is denoised automatically, zoom moves between the phone's real lenses, and there is nothing to set up. It has no internet access, no ads and no account.

[![CI](https://github.com/Nuadyr/Nuadyr-Camera/actions/workflows/ci.yml/badge.svg)](https://github.com/Nuadyr/Nuadyr-Camera/actions/workflows/ci.yml)
[![Latest release](https://img.shields.io/github/v/release/Nuadyr/Nuadyr-Camera)](https://github.com/Nuadyr/Nuadyr-Camera/releases/latest)
[![Licence: MIT](https://img.shields.io/badge/licence-MIT-blue.svg)](LICENSE)

**[Download the latest APK](https://github.com/Nuadyr/Nuadyr-Camera/releases/latest/download/nuadyr-camera-release.apk)**

## At a glance

| | |
|---|---|
| **Platform** | Android 15 (API 35) or newer |
| **Price and licence** | Free, MIT licensed, open source |
| **Photos** | JPEG, saved to `Pictures/Nuadyr Camera` |
| **Permissions** | Camera only, and no internet permission |
| **Tracking** | None: no ads, no account, no analytics |
| **Updates** | Through [Obtainium](#install), or install the new APK over the old one |
| **Tested on** | Nothing Phone (4a) |

## What makes it different

- **A real point-and-shoot.** Frame, tap, done. Denoise, stabilisation and low-light help are automatic, with no modes or menus to manage.
- **Clean photos.** Every shot is denoised on the phone, tuned to that shot. A clean daylight photo is left alone; a grainy one is cleaned up.
- **Real lenses only.** Zoom jumps between the ultrawide, main and telephoto lenses instead of cropping the sensor, so nothing is ever a blurry digital zoom.

## Features

### Photo quality

- **Automatic denoise.** The app measures each photo's noise, scales it to the ISO the lens used, and smooths noise while keeping edges. The camera's own high-quality noise reduction is switched on for the capture as well.
- **Finishing pass.** After denoise, a small micro-contrast boost and 4:2:2 chroma (colour at half the horizontal resolution of brightness). The file is saved as a JPEG at quality 95 with the original EXIF.
- **Sharper handheld shots.** Lens stabilisation is on, and in dim light the shutter is capped at 1/60 s where the camera allows it.
- **Low-light assist.** In very dark scenes the camera takes three frames and keeps the sharpest. It adds no wait for autofocus or a steady hand.
- **HQ button.** On phones that offer a full-resolution mode, the main lens shoots at full sensor resolution (for example 50 MP instead of 12.5 MP). HQ photos get the same denoise pass and take longer to save.

### Camera controls

- **True optical zoom.** One button per physical lens (for example 0.5×, 1×, 3×), and a pinch that jumps between lenses with a haptic tick.
- **Exposure compensation.** A slider in the camera's own EV steps, with a reset button.
- **Timer.** Off, 3 s or 10 s, with a large countdown.
- **Grid and level.** Rule-of-thirds grid and a horizon line from the gravity sensor that turns green within 1 degree.
- **Focus ring.** White while autofocus searches, green once it locks.
- **Flash.** Rear flash where the hardware exists. On the front camera the screen turns white for the shot.
- **Volume keys** take a photo. A flip button switches between the front and rear cameras.
- **Per-lens awareness.** Stabilisation, flash, closest focus and photo size follow the lens in use, with a banner when a subject is closer than the lens can focus.

### Never loses a shot

- **Instant thumbnail.** The shutter is free again the moment the camera has the shot. A spinner on the thumbnail (with a count when several photos are queued) shows the save is still running; tap it when done to open the photo in your gallery.
- **Safe saving.** The camera's JPEG is copied to the app's private storage first, then processed and saved, and the copy is deleted afterwards. If the app is closed mid-save, the photo is saved the next time it starts. If processing fails, the camera's own JPEG is saved unchanged.

## Install

1. Download [`nuadyr-camera-release.apk`](https://github.com/Nuadyr/Nuadyr-Camera/releases/latest/download/nuadyr-camera-release.apk). It is the only file you need, and it is listed under **Assets** on the [latest release](https://github.com/Nuadyr/Nuadyr-Camera/releases/latest) page.
2. Open it on your phone and allow installs from your browser or file manager when asked.

Requires **Android 15 (API 35) or newer**. Releases are signed with one key, so a new version installs over the old one.

### Install and update with Obtainium

[Obtainium](https://github.com/ImranR98/Obtainium) installs apps straight from GitHub releases and tells you when a new version is out.

<a href="http://apps.obtainium.imranr.dev/redirect.html?r=obtainium://add/https://github.com/Nuadyr/Nuadyr-Camera"><img src="https://raw.githubusercontent.com/ImranR98/Obtainium/main/assets/graphics/badge_obtainium.png" alt="Get Nuadyr Camera on Obtainium" height="55"></a>

Or open Obtainium, tap **Add App** and paste `https://github.com/Nuadyr/Nuadyr-Camera`. Each release has a single APK, so the default settings pick the right file.

## Privacy

| Permission | Used for |
|---|---|
| Camera | Taking photos. This is the only permission the app asks for. |

- No `INTERNET` permission: the app cannot send anything off your phone.
- No storage, microphone or location permissions. Photos are written through `MediaStore`.
- No ads, no account, no analytics, and app data is excluded from backups.
- Photos go to `Pictures/Nuadyr Camera` as `Nuadyr_<timestamp>.jpg`. A temporary copy is kept in private storage while a photo is processed.

## Limitations

- Photos only: no video, no portrait-blur mode and no separate night mode (low-light help is automatic).
- Android 14 and older are not supported.
- Lens switch points are estimated, because Camera2 does not publish them.
- Multi-lens zoom needs a logical multi-camera on the back. With one rear lens the zoom row is hidden.

## Frequently asked questions

### Is Nuadyr Camera free and open source?
Yes. The app is MIT licensed. See [Licence](#licence).

### Does Nuadyr Camera need an internet connection?
No. It declares no internet permission and has no ads, account or analytics.

### Does Nuadyr Camera denoise photos?
Yes, automatically. Each photo's noise is measured and a luma-guided, edge-preserving filter is applied at a strength set by that measurement and the ISO, so a clean photo is not touched. There is no setting for it. `ShotPass.ENABLED` in the source turns the whole pass off.

### Is the zoom optical or digital?
Optical only. The app asks the camera for exact lens stops and never for a cropped ratio in between.

### Why Android 15 or newer?
Every module sets API 35 (Android 15) as its minimum.

### How do I update Nuadyr Camera?
Add it to Obtainium (see [Install](#install)) and it updates from each new GitHub release. Without Obtainium, download the new APK and install it over the old one; every release is signed with the same key, so your settings stay.

### Where are my photos?
In `Pictures/Nuadyr Camera`, visible in any gallery app.

## Build from source

Requirements: JDK 17, Android SDK platform 35, and the NDK and CMake (Android Studio installs them on demand).

```
git clone https://github.com/Nuadyr/Nuadyr-Camera.git
cd Nuadyr-Camera
./gradlew :app:assembleDebug
```

The debug APK is written to `app/build/outputs/apk/debug/`.

**Built with:** Kotlin 2.0, Jetpack Compose, Camera2 through a vendored, modernised fork of [CameraKit](https://github.com/CameraKit/camerakit-android), a Material 3 theme in the reusable `nuadyr-theme` module, Gradle Kotlin DSL (AGP 8.7) and GitHub Actions CI.

## Documentation

- [Technical reference](docs/TECHNICAL.md): modules, CameraKit fork changes, the camera and denoise pipeline, CI and releases.
- [Third-party notices](THIRD_PARTY_NOTICES.md)

## Contributing

Bug reports and pull requests are welcome through [Issues](https://github.com/Nuadyr/Nuadyr-Camera/issues). Include your phone model, Android version and, for camera problems, the output of `adb logcat -s Camera2 CameraPreview NuadyrCamera`.

## Licence

- App code (`app/`): MIT, provided without warranty. See [LICENSE](LICENSE).
- `camerakit/`: MIT, see [camerakit/LICENSE](camerakit/LICENSE).
