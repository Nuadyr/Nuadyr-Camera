<p align="center"><img src=".repo/header.svg" alt="Nuadyr Camera: a minimal open-source Android camera app" width="640"></p>

# Nuadyr Camera: Minimal Open-Source Android Camera App

**Nuadyr Camera is a free, open-source photo camera for Android 15 and newer.** It saves JPEGs from every lens, with true optical lens zoom, exposure control, a level, a grid and a timer, and it has no internet access, no ads and no account.

[![CI](https://github.com/Nuadyr/Nuadyr-Camera/actions/workflows/ci.yml/badge.svg)](https://github.com/Nuadyr/Nuadyr-Camera/actions/workflows/ci.yml)

## Download

1. Open the [latest release](https://github.com/Nuadyr/Nuadyr-Camera/releases/latest).
2. Download `nuadyr-camera-release.apk`.
3. Open it on your phone and allow installs from your browser or file manager when asked.

Requires **Android 15 (API 35) or newer**.

## Features

- **True optical zoom**: one button per physical lens (for example 0.5×, 1×, 3×) and a pinch that jumps between lenses with a haptic tick. Zoom never rests between lenses, so it is never a blurry sensor crop.
- **JPEG from every lens**: each lens (ultrawide, main, telephoto) takes the shot as the camera's own tuned JPEG, made from the lens in use, and it is saved as a JPEG. The picture is turned upright and the per-shot pass below is applied before it is written; the EXIF of the camera's JPEG is copied across, with the orientation set to normal.
- **Per-shot pass**: every photo is cleaned and finished automatically. Its noise is measured first (Poisson model, Anscombe transform, median of a Laplacian histogram) and a luma-guided edge-preserving filter is applied at a strength set by that measurement, so a clean daylight photo is left alone and a noisy one is cleaned. Then a micro contrast pass (a small boost of fine local detail) and 8-bit 4:2:2 chroma (colour at half the horizontal resolution of brightness). The picture is turned upright first, so the pass works on the photo's own horizontal.
- **Instant thumbnail**: the moment the camera has the shot, a thumbnail flies into the corner of the viewfinder and the shutter is free again. A spinner on it (with a count when several photos are queued) shows the photo is still being saved; tap it once it is done to open the photo in your gallery.
- **A shot is never lost in the background**: the camera's JPEG is copied to the app's private storage first, then processed and saved to Pictures, and the copy is deleted afterwards. If the app is closed or killed mid-save, the photo is saved the next time the app starts.
- **Low light assist**: in very dark scenes the shot keeps the sharpest of three frames. It does not wait for autofocus or for a steady hand, and the assist itself alters no pixel.
- **Exposure compensation**: a slider in the camera's own EV steps, with a reset button.
- **Timer**: off, 3 s or 10 s with a large countdown.
- **Grid and level**: rule-of-thirds grid and a horizon line from the gravity sensor that turns green when you are within 1 degree.
- **Focus ring**: white while autofocus searches, green once it locks.
- **Flash and screen flash**: rear flash where the hardware exists; on the front camera the screen turns white for the shot.
- **Volume keys** take a photo.
- **Front and rear cameras** with a flip button that cannot overlap camera starts.
- **HQ button**: an icon-only switch next to Level, shown at 1×. When your phone offers it, photos from the main lens are taken at the sensor's full resolution (for example 50 MP instead of the binned 12.5 MP). HQ photos are bigger and take longer to save; they get the same per-shot pass as every other photo (done in strips so a 50 MP photo fits in memory). On a phone without such a mode the button is dimmed.
- **Per-lens awareness**: optical stabilisation, flash, closest focus and photo size follow the lens in use, with a banner when a subject is closer than the lens can focus.

## Privacy

- No `INTERNET` permission: the app cannot send anything off your phone.
- The only permission is **Camera**. No storage, microphone or location permissions.
- No ads, no account, no analytics, no backups of app data.
- Photos are saved with `MediaStore` to `Pictures/Nuadyr Camera` as `Nuadyr_<timestamp>.jpg`. While a photo is being processed, a temporary copy is kept in the app's private storage and deleted once it is saved.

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
Yes, a little. Every photo goes through the per-shot pass: automatic denoise (measured per shot, so a clean photo is not touched), micro contrast and 8-bit 4:2:2 chroma, in that order, and is saved as a JPEG (quality 95). There is no setting for it; `ShotPass.ENABLED` in the source switches it off. If the pass cannot run, the photo is saved from its unprocessed pixels, and if the photo cannot be processed at all, the camera's own JPEG is saved unchanged, so a shot is never lost.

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
