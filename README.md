<p align="center"><img src=".repo/header.svg" alt="Nuadyr Camera: a minimal Android camera" width="640"></p>

# Nuadyr Camera

A minimal photo camera for Android 15+, written in Kotlin and Jetpack Compose.

## Modules

| Module | Location | What it is |
| --- | --- | --- |
| `:app` | `app/` | The application: Compose UI, MediaStore saving. |
| `:camerakit` | `camerakit/` | Vendored fork of [CameraKit/camerakit-android](https://github.com/CameraKit/camerakit-android) (`camerakit-Nuadyr`). Provides `CameraKitView`, the live viewfinder and capture. |
| `:nuadyr-theme` | `nuadyr-theme/` | Material 3 theme: `NuadyrTheme` (Compose) and `Theme.Nuadyr` (XML, used as the app theme). Apache-2.0, see `nuadyr-theme/README.md`. |
| `:nuadyr-gradle-plugin` | `nuadyr-gradle-plugin/` | Gradle plugin `nuadyr.theme` that adds the theme library to other Android projects. Not used by `:app`. |

`gradle/libs.versions.toml` holds every dependency and plugin version; `gradle/nuadyr-publishing.gradle.kts` sets the Git-tag version and publishing metadata for the theme modules.

### Changes made to the CameraKit fork

- **Native fix**: `#include <memory.h>` is now `#include <string.h>` in `camerakit/src/main/cpp/camerakit/CameraSurfaceView.hpp`; no `memory.h` reference remains in `camerakit/*.cpp` / `*.hpp`. (The only other mentions are comments inside the third-party libjpeg headers, which are not compiled.)
- **Build**: `build.gradle` / `deploy.gradle` (AGP 3.2.1, Kotlin 1.3, jcenter, Bintray) replaced by `build.gradle.kts` on AGP 8.7.3 / Kotlin 2.0.21, `minSdk = 35`, `compileSdk = 35`. The manifest `package=` became `namespace`.
- **Resources**: `attrs.xml` declared only the legacy `CameraView` styleable, but `CameraKitView.java` reads `R.styleable.CameraKitView`; that styleable (`camera_facing`, `camera_flash`, …) is added.
- **Focus callback**: CameraKit exposed no autofocus state, so `CameraKitView.setFocusListener(FocusListener)` is added (fed from Camera2's `CONTROL_AF_STATE`: passive-focused or focused-locked = focused; wired through `CameraEvents`, `Camera2` and `CameraPreview`).
- **Still-capture quality** (`Camera2.captureStillPicture()`): the still request now sets `CONTROL_CAPTURE_INTENT_STILL_CAPTURE` and `JPEG_QUALITY` (100, `STILL_JPEG_QUALITY`), plus `NOISE_REDUCTION_MODE_HIGH_QUALITY`, `EDGE_MODE_HIGH_QUALITY` and `CONTROL_ENABLE_ZSL` only where the camera advertises them (`NOISE_REDUCTION_AVAILABLE_NOISE_REDUCTION_MODES`, `EDGE_AVAILABLE_EDGE_MODES`, `CONTROL_ENABLE_ZSL` in the request keys). ZSL is switched off when the flash fires.
- **Camera extensions**: `CameraAttributes.extensions` lists the Camera2 extensions (Auto, HDR, Night, Bokeh, Face retouch) the open camera supports, read from `CameraExtensionCharacteristics.getSupportedExtensions()` and filtered to those with a usable preview and JPEG size. `CameraKitView.setExtension(...)` / `getSupportedExtensions()` select one (`null`, the default, is the regular session). Extension sessions have their own code path in `Camera2` (`startExtensionPreview`, `captureExtensionStill`): they only set request keys the extension advertises, so the quality keys above are not used, and there is no AF-lock / pre-capture sequence. When a camera has no extensions, the selected one is unsupported, no preview size matches the viewfinder's aspect ratio, or the extension session fails to configure, the regular session runs as before. `:app` exposes the list as `CameraController.extensions` and `selectExtension()`; there is no UI for it yet.
- **Steady shot, sensor binning, noise/edge and low light (all automatic, no setting)**: every preview and still sets `LENS_OPTICAL_STABILIZATION_MODE_ON` when the lens has OIS, and falls back to `CONTROL_VIDEO_STABILIZATION_MODE_ON` only on cameras without OIS (both together are discouraged). Extension sessions get the same keys when they advertise them. `SENSOR_PIXEL_MODE` is pinned to the default, binned readout wherever the camera lists the key; the sizes offered come from the default stream map, so full-resolution (remosaic) output is not used. `LowLightDetector` watches ISO and exposure time of the preview frames (plus `CONTROL_LOW_LIGHT_BOOST_STATE`) with hysteresis. In every scene stills use high quality noise reduction (falling back to fast); the edge mode is the automatic part: high quality in a bright scene, the lighter `EDGE_MODE_FAST` in a dark one (ISO 400 or more, or exposure of 1/25 s or longer, with hysteresis), each falling back to the nearest mode the camera lists. The preview uses `CONTROL_AE_MODE_ON_LOW_LIGHT_BOOST_BRIGHTNESS_PRIORITY` when the camera has it (not while the flash is forced on); stills use the plain AE mode. The Night / Automatic extensions remain a manual choice.
- **Binned stream (gapless)**: a 50 MP Quad-Bayer sensor reads out binned (2x2, about 12.5 MP, 4080x3072) or at full resolution; binned collects four times the light per pixel and is the one this camera stays on. `BinnedStream` holds the contract, applied on every path of `Camera2`: (1) *size* - the preview and photo lists in `CameraAttributes` are limited to `SENSOR_INFO_ACTIVE_ARRAY_SIZE` (the binned array, 2 % tolerance), so nothing the full-resolution mode would produce can be picked, and the maximum-resolution stream map is never read; extension sessions are limited the same way; (2) *request* - `SENSOR_PIXEL_MODE_DEFAULT` is set on every request, regular and extension, preview and still (extensions only when they advertise the key); (3) *never empty* - the limit falls back to the smallest size rather than removing the last one; (4) *proof* - the first result of each preview session and every still result log the pixel mode, with a warning if it is not the default. Reference devices: the floor, the Nothing Phone (4a) (Snapdragon 7s Gen 4, 50 MP Samsung GN9 1/1.57" with OIS, no extensions assumed), and the ceiling, the Pixel 10 Pro (Tensor G5, 50 MP 1/1.3" Octa PD main with OIS and electronic stabilisation, a full-resolution mode and vendor extensions). A camera without the pixel-mode key has no readout other than the default one, so it is binned by construction; one with the key and extensions gets the key on extension requests too. Specs here come from published sources, not from a Camera2 dump of either phone; `adb logcat -s Camera2` shows what each device actually reports.
- **Exposure compensation**: `CameraKitView.setExposureCompensation(index)` with `getMinExposureCompensation()`, `getMaxExposureCompensation()` and `getExposureCompensationStep()` (EV per index). Read from `CONTROL_AE_COMPENSATION_RANGE` / `_STEP`, applied as `CONTROL_AE_EXPOSURE_COMPENSATION` to the live preview and to still captures, and clamped to the open camera's range. In extension sessions it is only set when the extension advertises the key; otherwise it is ignored there. A camera without a range reports 0 to 0 and the call does nothing. Camera1 uses its own exposure parameter.
- **Dead code**: `src/main/java/com/wonderkiln/**` (pre-1.0 leftovers depending on `android.support` and Play Services Vision) is excluded from compilation, not deleted.
- **JpegKit** (`jpegkit`, CameraKit's JPEG rotation helper) is resolved from JitPack (`com.github.CameraKit:jpegkit-android:v0.2.2`) because jcenter is gone. Change it in `gradle/libs.versions.toml` if you host it elsewhere.

## Requirements

- `minSdk = 35` (Android 15) in every module, matching `:nuadyr-theme`; `compileSdk`/`targetSdk` 35.
- JDK 17 for the build (Gradle toolchain), plus JDK 21 only to run `:nuadyr-theme` tests.
- Android SDK platform 35, plus NDK and CMake (installed on demand by Android Studio) for CameraKit's native code.

```
./gradlew :app:assembleDebug
```

## Using the app

The app is portrait-only (CameraKit reads the display rotation once, when the preview starts) and asks for the camera permission on launch. It needs no storage or microphone permission.

### Camera controls

A live viewfinder with a bottom bar:

- **Flip**: switch between front and rear camera.
- **Flash**: toggles flash off/on. On a rear camera it is shown only while the camera reports flash hardware; CameraKit's Camera2 backend supports off and on only. On the front camera it becomes **Screen flash**: the screen turns white at full brightness for about 0.4 s before the photo (brightness is restored afterwards).
- **Shutter**: take a photo (disabled while one is being saved).
- **Exposure** (row above the options, shown only when the camera has a range): a slider in the camera's own EV steps, and a button showing the EV that resets it to 0. It resets to 0 when you flip cameras and is not kept between launches.
- **Options row** (above the bar, hidden with the other controls while focus is green; every choice is remembered):
  - **Timer**: off, 3 s or 10 s. A big countdown shows; the Shutter (or a volume key) cancels it.
  - **Grid**: rule-of-thirds lines.
  - **Level**: horizon line from the gravity sensor (no permission). It turns green within 1 degree and shows the angle as text; hidden when the phone lies flat.
  - **Volume**: the volume keys take a photo while on (default). Held keys do not repeat.

A **focus ring** sits in the middle of the viewfinder: white while autofocus is searching, **green** once it has locked on. While it is green, everything except the Shutter is hidden (Flip, Flash and the bar background); the Shutter stays exactly where it is. The controls come back about 0.4 s after focus is lost. Fixed-focus cameras (typically the front one) never report focus, so their controls are never hidden.

There are no other modes: no immersive bars, screen pinning or back-swallowing; the system bars and Back behave normally.

### Saving photos

Photos are written with `MediaStore` to `Pictures/Nuadyr Camera` as `Nuadyr_<timestamp>.jpg` (an `IS_PENDING` entry that is published once fully written). Writing your own new media through MediaStore needs no storage permission on Android 10+, so `WRITE_EXTERNAL_STORAGE` and `RECORD_AUDIO`, which `:camerakit` declares, are removed in the app manifest. Photos target about 12 MP (`IMAGE_MEGAPIXELS` in `CameraController.kt`); CameraKit picks the closest size the camera offers.

## Licence and credits

- Root code (`:app`) is MIT, provided without warranty (`LICENSE`).
- `camerakit/` is MIT (`camerakit/LICENSE`); `nuadyr-theme/` and `nuadyr-gradle-plugin/` are Apache-2.0 (`LICENSE` in each folder). See `THIRD_PARTY_NOTICES.md`.

## CI

`.github/workflows/ci.yml` runs on every push to `main` and every pull request: debug APK build, unit tests (`:camerakit`, `:nuadyr-theme`, `:nuadyr-gradle-plugin`), Android lint (`:app`, `:camerakit`, `:nuadyr-theme`), the plugin on Gradle 8.9 and a current Gradle, and a reproducible-build check of the theme AAR and plugin jar. `app/lint-baseline.xml` and `camerakit/lint-baseline.xml` hold the known lint issues; the first CI run creates them as the `lint-baselines` build artifact, so download them and commit them.
`publish.yml` publishes the theme library and plugin to GitHub Packages when you create a release tagged `vMAJOR.MINOR.PATCH`.

## Applying a zip

Upload a zip to `source/changes.zip` (Add file, Upload files) and the "Apply zip" workflow (`.github/workflows/apply-zip.yml`) copies its contents over the repository, deletes the paths listed in a `DELETE.txt` in the zip root (one per line, `#` for comments), commits, removes the zip and runs CI on the result. The zip root is the repository root. `.github/workflows` is only changed when the repository secret `WORKFLOW_PAT` (a personal access token with the `workflow` scope) exists. It can also be started by hand from the Actions tab with another zip path. The logic is in `scripts/apply-zip.sh`.
