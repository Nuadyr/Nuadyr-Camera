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
- **Steady shot and edge tuning (automatic, no setting)**: every preview and still sets `LENS_OPTICAL_STABILIZATION_MODE_ON` when the lens has OIS; there is no electronic stabilisation fallback, because it crops the preview and a still would not match. Extension sessions get the key when they advertise it. `LowLightDetector` watches ISO and exposure time of the preview frames with hysteresis. Stills always use high quality noise reduction (falling back to fast); edge is high quality except in very low light (ISO 1600 or more, or exposure of 1/10 s or longer), where the lighter `EDGE_MODE_FAST` is used. Preview and stills both use the plain AE mode (no low light boost). The Night / Automatic extensions remain a manual choice.
- **Low light still assist** (`LowLightAssist`, `SteadinessGate`, `BurstFramePicker`, `JpegFrameStats` in `camerakit/.../camera2/ext`; wired into `Camera2`): in very low light (the same `LowLightDetector` state that lightens the edge mode: ISO 1600 or more, or an exposure of 1/10 s or longer) a rear camera still without flash changes **when** it is taken and **which** frame is kept, and nothing else. (1) *Autofocus patience*: a normal shot gives up on the AF lock after 5 frames; a dark one waits on the clock, up to 2 s (`AF_WAIT_MILLIS`), because a photo taken while autofocus is still searching is out of focus. (2) *Steady phone*: the gyroscope is read only while the shot waits, and the shot is taken once the turning speed has stayed under 0.08 rad/s for 0.1 s, or after 0.6 s at most (no gyroscope: no wait). (3) *Best of 3*: the same still request is fired three times in a row, each JPEG is collected before the next frame is fired, and the sharpest frame is kept (mean squared Laplacian of a quarter-size decode, divided by the squared mean luma; a frame more than 15 % darker than the brightest is not a candidate; a tie keeps the first frame). **No pixel is touched**: the request keys, resolution, JPEG quality 100 and lens settings are those of a single shot, the decode is only used to measure, and the bytes of the chosen frame go on to `Jpeg.rotate` (lossless) and `PhotoStore` as they are. The assist is off for bright and dim scenes, flash shots, extension sessions and the front camera, so those save what they saved before. If a frame is late the frames in hand are used, and if none arrive the photo is taken as a single shot, so the assist cannot cost the photo. The worst case adds about 10.6 s (2 s + 0.6 s + 8 s) to the metering a single shot already does, which is why `CAPTURE_TIMEOUT_MILLIS` in `CameraController` is now 20 s. `LowLightAssist.ENABLED = false` restores the single-shot capture everywhere. It cannot lift noise or brightness beyond what one frame holds; the Night extension remains the way to that. Check a result in `adb logcat -s Camera2`: `Burst: 3 frames, sharpness=[...] luma=[...] kept=N`.
- **Preview start**: continuous autofocus is only requested where the camera lists it (a fixed-focus front camera does not). Opening a camera and starting its preview are time-limited (10 s each) and report failures through `CameraKitView.setErrorListener` instead of waiting for ever; the preview-session retry ladder is in `Camera2.retryRegularPreview` and the sizes it picks in `SizeFallback`.
- **Binned stream**: a 50 MP Quad-Bayer sensor reads out binned (about 12.5 MP) or at full resolution; this camera stays on the binned one. `BinnedStream` holds the contract: (1) *size* - the preview and photo lists in `CameraAttributes`, and extension sizes, are limited to `SENSOR_INFO_ACTIVE_ARRAY_SIZE` (2 % tolerance), and the maximum-resolution stream map is never read; (2) *request* - no request sets `SENSOR_PIXEL_MODE`; the default is the binned mode and no stream is configured for the maximum-resolution mode; (3) *never empty* - the limit falls back to the smallest size rather than removing the last one. Reference devices: Nothing Phone (4a) and Pixel 10 Pro; specs come from published sources, not a Camera2 dump.
- **Lens zoom stops** (`ZoomStops` in `camerakit/.../camera2/ext`): `CONTROL_ZOOM_RATIO` is one continuous range, but the camera only changes lens at certain ratios and everything between is a sensor crop (digital zoom). `CameraKitView.getZoomStops()` lists the lenses as ratios of the main lens (for example 0.5, 1, 3) and `setZoomStop(ratio)` resolves to the closest stop, so the camera is only ever sent a stop and never a cropped ratio. Stops come from the physical cameras of the back camera: focal length times 43.27 mm over the sensor diagonal gives the 35 mm equivalent, divided by the main lens and rounded to 0.1. The widest stop is the range's lower bound when that is below 1. **Camera2 does not publish the ratio at which the camera switches lens**, so a stop is an estimate: if it is a little low the camera crops the lens below it until the ratio is reached. `adb logcat -s Camera2` shows `Active lens <id> at zoom <x>x (the stop expects <id>)` when the lens changes, which tells whether a stop reached its lens. A camera that is not a logical multi-camera, or whose physical cameras report no focal length or sensor size, has the single stop 1×. Applied to the preview and to every still, and in extension sessions only when the extension advertises `CONTROL_ZOOM_RATIO`. Camera1 has only 1×.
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

- **Flip** (left): switch between front and rear camera. While a camera is opening (app start, resume, or after a flip) a black cover with a spinner hides the viewfinder and Flip is disabled until that camera's preview has delivered its first frame, so swaps cannot overlap. The controls under the cover stay usable. If a camera cannot start (it fails to open, refuses the preview, or sends no frame within 10 s) the cover shows a message instead and Flip works again, so the other camera can be tried. A preview configuration the camera refuses is retried with a smaller preview (at most 1080p, same aspect ratio), then also a smaller JPEG (at most 8 MP). Check what happened with `adb logcat -s Camera2 CameraPreview NuadyrCamera`.
- **Flash** (right): toggles flash off/on. On a rear camera it is shown only while the camera reports flash hardware; CameraKit's Camera2 backend supports off and on only. On the front camera it becomes **Screen flash**: the screen turns white at full brightness for about 0.4 s before the photo (brightness is restored afterwards).
- **Shutter** (middle of the screen): take a photo (disabled while one is being saved). The volume keys always take a photo too; held keys do not repeat, and there is no setting for it.
- **Zoom** (row above the options, shown only when the rear camera has more than one lens): one button per lens (for example 0.5×, 1×, 3×), and a two-finger pinch that jumps to the next lens with a haptic tick. Zoom never rests between lenses, so it is always optical and never a sensor crop. Every spread or close of a quarter of the finger distance moves one stop. Flipping cameras returns to 1×; the choice is not kept between launches. On a phone with one rear lens, and on the front camera, there is nothing to switch to and the row is hidden.
- **Exposure** (row above the options, shown only when the camera has a range): a slider in the camera's own EV steps, and a button showing the EV that resets it to 0. It resets to 0 when you flip cameras and is not kept between launches.
- **Options row** (above the bar; every choice is remembered):
  - **Timer**: off, 3 s or 10 s. A big countdown shows; the Shutter (or a volume key) cancels it.
  - **Grid**: rule-of-thirds lines.
  - **Level** (icon-only, a spirit level; on by default, struck through when off): horizon line from the gravity sensor (no permission). It turns green within 1 degree and shows the angle as text; hidden when the phone lies flat. Press and hold the icon for a short tooltip with its name and what it does.

A **focus ring** sits in the middle of the viewfinder: white while autofocus is searching, **green** once it has locked on. It is only an indicator: the controls never hide or change when focus locks. Fixed-focus cameras (typically the front one) never report focus, so their ring stays white.

There are no other modes: no immersive bars, screen pinning or back-swallowing; the system bars and Back behave normally.

### Saving photos

Photos are written with `MediaStore` to `Pictures/Nuadyr Camera` as `Nuadyr_<timestamp>.jpg` (an `IS_PENDING` entry that is published once fully written). Writing your own new media through MediaStore needs no storage permission on Android 10+, so `WRITE_EXTERNAL_STORAGE` and `RECORD_AUDIO`, which `:camerakit` declares, are removed in the app manifest. Photos target about 12 MP (`IMAGE_MEGAPIXELS` in `CameraController.kt`); CameraKit picks the closest size the camera offers. The bytes saved are the camera's own JPEG: the only step between the camera and the file is the lossless rotation, and nothing in the app decodes and re-encodes a photo.

## Licence and credits

- Root code (`:app`) is MIT, provided without warranty (`LICENSE`).
- `camerakit/` is MIT (`camerakit/LICENSE`); `nuadyr-theme/` and `nuadyr-gradle-plugin/` are Apache-2.0 (`LICENSE` in each folder). See `THIRD_PARTY_NOTICES.md`.

## CI

`.github/workflows/ci.yml` runs on every push to `main` and every pull request: debug APK build, unit tests (`:camerakit`, `:nuadyr-theme`, `:nuadyr-gradle-plugin`), Android lint (`:app`, `:camerakit`, `:nuadyr-theme`), the plugin on Gradle 8.9 and a current Gradle, and a reproducible-build check of the theme AAR and plugin jar. `app/lint-baseline.xml` and `camerakit/lint-baseline.xml` hold the known lint issues; the first CI run creates them as the `lint-baselines` build artifact, so download them and commit them.
`publish.yml` publishes the theme library and plugin to GitHub Packages when you create a release tagged `vMAJOR.MINOR.PATCH`.

## Applying a zip

Upload a zip to `source/changes.zip` (Add file, Upload files) and the "Apply zip" workflow (`.github/workflows/apply-zip.yml`) copies its contents over the repository, deletes the paths listed in a `DELETE.txt` in the zip root (one per line, `#` for comments), commits, removes the zip and runs CI on the result. The zip root is the repository root. `.github/workflows` is only changed when the repository secret `WORKFLOW_PAT` (a personal access token with the `workflow` scope) exists. It can also be started by hand from the Actions tab with another zip path. The logic is in `scripts/apply-zip.sh`.
