<p align="center"><img src=".repo/header.svg" alt="Nuadyr Camera: a minimal open-source Android camera app" width="640"></p>

# Nuadyr Camera: Minimal Open-Source Android Camera App

**Nuadyr Camera is a free, open-source photo camera for Android 15 and newer.** It takes PNG photos with true optical lens zoom, exposure control, a level, a grid and a timer, and it has no internet access, no ads and no account.

[![CI](https://github.com/Nuadyr/Nuadyr-Camera/actions/workflows/ci.yml/badge.svg)](https://github.com/Nuadyr/Nuadyr-Camera/actions/workflows/ci.yml)

## Download

1. Open the [latest release](https://github.com/Nuadyr/Nuadyr-Camera/releases/latest).
2. Download `nuadyr-camera-release.apk`.
3. Open it on your phone and allow installs from your browser or file manager when asked.

Requires **Android 15 (API 35) or newer**.

## Features

- **True optical zoom**: one button per physical lens (for example 0.5×, 1×, 3×) and a pinch that jumps between lenses with a haptic tick. Zoom never rests between lenses, so it is never a blurry sensor crop.
- **PNG photos**: every photo, on every lens, is saved as a lossless PNG made from the camera's own quality 100 JPEG, after the per-shot pass below. The file is no longer the original JPEG: it is decoded and written again as PNG, so it is much larger and slower to save, and the app does not copy the JPEG's EXIF data into it. This does not need RAW, so it is the same on lenses that cannot deliver it.
- **Per-shot pass**: every photo gets a micro contrast pass (a small boost of fine local detail), Poisson shot noise (each red, green and blue value I becomes a random draw from Poisson(I), so the grain is stronger in bright areas) and 8-bit 4:2:2 chroma (colour at half the horizontal resolution of brightness). The DNG, when RAW is switched on, is not touched.
- **Low light assist**: in very dark scenes the shot keeps the sharpest of three frames. It does not wait for autofocus or for a steady hand, and the assist itself alters no pixel.
- **Exposure compensation**: a slider in the camera's own EV steps, with a reset button.
- **Timer**: off, 3 s or 10 s with a large countdown.
- **Grid and level**: rule-of-thirds grid and a horizon line from the gravity sensor that turns green when you are within 1 degree.
- **Focus ring**: white while autofocus searches, green once it locks.
- **Flash and screen flash**: rear flash where the hardware exists; on the front camera the screen turns white for the shot.
- **Volume keys** take a photo.
- **Front and rear cameras** with a flip button that cannot overlap camera starts.
- **Per-lens awareness**: optical stabilisation, flash, closest focus and photo size follow the lens in use, with a banner when a subject is closer than the lens can focus.

## Privacy

- No `INTERNET` permission: the app cannot send anything off your phone.
- The only permission is **Camera**. No storage, microphone or location permissions.
- No ads, no account, no analytics, no backups of app data.
- Photos are saved with `MediaStore` to `Pictures/Nuadyr Camera` as `Nuadyr_<timestamp>.png`.

## What it does not do

- Photos only: no video, no portrait or night mode in the interface yet.
- Portrait orientation only.
- Android 14 and older are not supported.
- Lens switch points are estimated, because Camera2 does not publish them.

## Compatibility

- Developed and tested on the **Nothing Phone (4a)**.
- Built for phones with Camera2 support; multi-lens zoom needs a logical multi-camera on the back.
- On a phone with one rear lens the zoom row is hidden.

## Frequently asked questions

### Is Nuadyr Camera free and open source?
Yes. The app is MIT licensed. See [Licence](#licence).

### Does Nuadyr Camera need an internet connection?
No. It declares no internet permission.

### Why Android 15 or newer?
Every module sets API 35 (Android 15) as its minimum.

### Is the zoom digital or optical?
Optical only. The app asks the camera for exact lens stops and never for a cropped ratio in between.

### Does it process or beautify photos?
Yes, in one fixed way. Every saved photo goes through the per-shot pass: micro contrast, Poisson shot noise and 8-bit 4:2:2 chroma, in that order, and is stored as a lossless PNG. There is no setting for it; `ShotPass.ENABLED` in the source switches it off. If the PNG cannot be made, the original JPEG is saved instead, without the pass, so a photo is never lost.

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

## Built with

- Kotlin 2.0 and Jetpack Compose
- Camera2 through a vendored, modernised fork of [CameraKit](https://github.com/CameraKit/camerakit-android)
- Material 3 theme in the reusable `nuadyr-theme` module
- Gradle Kotlin DSL, Android Gradle Plugin 8.7, GitHub Actions CI

## Documentation

- [Technical reference](docs/TECHNICAL.md): modules, CameraKit fork changes, camera pipeline behaviour, CI and the zip-apply workflow.
- [Third-party notices](THIRD_PARTY_NOTICES.md)

## Contributing

Bug reports and pull requests are welcome through [Issues](https://github.com/Nuadyr/Nuadyr-Camera/issues). Include your phone model, Android version and, for camera problems, the output of `adb logcat -s Camera2 CameraPreview NuadyrCamera`.

## Licence

- App code (`app/`): MIT, provided without warranty. See [LICENSE](LICENSE).
- `camerakit/`: MIT, see [camerakit/LICENSE](camerakit/LICENSE).
- `nuadyr-theme/` and `nuadyr-gradle-plugin/`: Apache-2.0, see the `LICENSE` in each folder.
