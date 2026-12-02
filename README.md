<p align="center"><img src=".repo/header.svg" alt="Nuadyr Camera: a minimal open-source Android camera app" width="640"></p>

# Nuadyr Camera: Minimal Open-Source Android Camera App

**Nuadyr Camera is a free, open-source photo camera for Android 15 and newer.** It takes RAW on the main lens and saves it as a PNG, JPEG on the other lenses, with true optical lens zoom, exposure control, a level, a grid and a timer, and it has no internet access, no ads and no account.

[![CI](https://github.com/Nuadyr/Nuadyr-Camera/actions/workflows/ci.yml/badge.svg)](https://github.com/Nuadyr/Nuadyr-Camera/actions/workflows/ci.yml)

## Download

1. Open the [latest release](https://github.com/Nuadyr/Nuadyr-Camera/releases/latest).
2. Download `nuadyr-camera-release.apk`.
3. Open it on your phone and allow installs from your browser or file manager when asked.

Requires **Android 15 (API 35) or newer**.

## Features

- **True optical zoom**: one button per physical lens (for example 0.5×, 1×, 3×) and a pinch that jumps between lenses with a haptic tick. Zoom never rests between lenses, so it is never a blurry sensor crop.
- **RAW first, JPEG as the fallback**: the main (1x) lens, when it supports RAW, takes the shot as RAW and converts it to a PNG; every other lens (ultrawide, telephoto) takes it as a JPEG, made from that lens, and saves it as a JPEG. A RAW stream only ever delivers the main sensor's frame, so RAW on another lens would be a 1x photo. A RAW shot is a single frame, so the low light assist burst (which needs JPEG frames) does not run on a RAW lens.
- **PNG from RAW**: every RAW shot goes through the PNG pipeline: the DNG is decoded, turned upright, the per-shot pass below is applied and the result is saved as an uncompressed PNG (no compression step, and no bitmap after the decode: the pixels are written into the file as they are). Only the PNG is saved; the DNG is not kept next to it (it is saved only if no PNG could be made, or the PNG is half size or could not take the EXIF, so a shot is never lost). The PNG is the platform's own rendering of the DNG, not the camera's tuned JPEG look, and it is much larger. **EXIF is kept**: every EXIF tag of the DNG (make, model, exposure time, ISO, aperture, focal length, flash, white balance, capture time, lens, GPS when present, maker note and any other tag) is written into the PNG as a standard `eXIf` chunk, so tools that read PNG metadata see it. Orientation is stored as normal (the PNG is already upright) and the pixel dimension tags, if the DNG has them, give the PNG's size. A JPEG shot gets no PNG and no pass.
- **Per-shot pass**: every PNG made from a DNG gets a micro contrast pass (a small boost of fine local detail), Poisson shot noise (each red, green and blue value I becomes a random draw from Poisson(I), so the grain is stronger in bright areas) and 8-bit 4:2:2 chroma (colour at half the horizontal resolution of brightness). The picture is turned upright first, so the pass works on the photo's own horizontal.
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
- Photos are saved with `MediaStore` to `Pictures/Nuadyr Camera` as `Nuadyr_<timestamp>.png` (the main lens, when it supports RAW) or `.jpg` (any other lens). A `.dng` appears only when the PNG could not be made, is half size, or could not take the DNG's EXIF.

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
Only the PNG made from a DNG. It goes through the per-shot pass: micro contrast, Poisson shot noise and 8-bit 4:2:2 chroma, in that order, and is stored as an uncompressed PNG in place of the DNG. There is no setting for it; `ShotPass.ENABLED` in the source switches it off. A JPEG shot (a lens without RAW) is saved as the camera made it. If the PNG cannot be made, the DNG is saved instead, so a shot is never lost.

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
