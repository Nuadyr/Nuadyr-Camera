# Nuadyr Camera – release workflow (ktlint auto-fix, automatic versions)

## CI / release
- **`release.yml`** (new, `.github/workflows`): one manual workflow for a release. It checks the four signing secrets, runs ktlint with auto-fix over the Kotlin sources and commits the fixes to the default branch, fails the release if ktlint finds anything it cannot fix, works out the next version, tags the commit and calls `build.yml`. If the build fails before a release exists, the tag is removed again.
- **Versions**: the previous version is the highest `vMAJOR.MINOR.PATCH` tag, the new one adds 0.1 (v1.0.0, v1.1.0 ... v1.9.0, v1.10.0, then v2.0.0; `MAX_MINOR` in `release.yml`, 0 turns the rollover off). A `major` bump input jumps to the next `X.0.0`. Both versions are logged and written to the job summary. The patch part stays 0: the build and the shared publishing script only take `MAJOR.MINOR.PATCH`.
- **`build.yml`**: can now be called by `release.yml` (`workflow_call`, input `tag`) as well as run on a pushed tag or by hand. It passes the tag to Gradle as `RELEASE_TAG` (before, nothing set it, so a tag build came out as version 1.0.0, code 1), fails before building when a release has no signing secrets, and attaches the APK to the release of that tag (title "Nuadyr Camera X.Y.Z").
- **`.editorconfig`** (new): ktlint rules, `intellij_idea` style, Composable functions exempt from function naming, wildcard imports and empty files allowed. With it, one auto-fix pass leaves ktlint with nothing to report, and a second pass changes nothing.
- The first release run reformats most Kotlin files in one commit. The stale nested `Nuadyr-Camera-master/` folder is skipped by ktlint.

## Verification
- Both workflows pass actionlint. The version step was run against simulated tag histories (none, 1.0.0, 1.9.0 to 1.10.0, 1.10.0 to 2.0.0, major bump, rollover off, already-released HEAD).
- ktlint 1.5.0 was run over a copy of the repository with the `.editorconfig`: no violations after auto-fix, no change on a second pass.
- Not built or run here: no Android SDK or Gradle in this environment, and the workflows need GitHub Actions to run.

---

# Nuadyr Camera – ISO on the 1x lens

## Camera2 (camerakit)
- **EXIF ISO**: `ExifPatcher` writes the capture result's ISO only when it is larger than the ISO the camera's own EXIF holds. Either source can leave out gain added after the sensor readout, so the larger value is the better one.
- **Shutter cap on** (`ExposureCap.ENABLED = true`): the 1x lens kept a long shutter and a low ISO in dim light (soft, dark or noisy stills); a still whose metered shutter is slower than 1/60 s now goes out at 1/60 s with the ISO raised to keep the metered brightness. The 3x lens, already fast, is untouched. Set it to `false` to go back to plain auto exposure.
- **Detectors**: `trackLowLight` feeds the ISO with the post-RAW boost included, and the ISO limits are scaled by the active lens's own lowest ISO (`LensProfile.baseIso`) instead of the logical camera's alone.
- **Log**: the `Still:` line shows the lens, boost and aperture, and a `Low light ISO limits scaled ...` line appears on each lens change (`adb logcat -s Camera2`).

## Audit follow-up
- **P1 shutter cap brightness**: `ExposureCap.plan` no longer clamps a lengthened shutter back into range (that made the still darker than auto exposure). When the brightness cannot be kept inside the sensor's ISO and shutter ranges, or the ISO would fall below the range, it returns null and auto exposure stays in charge.
- **P2 detectors**: already fixed in this patch (`trackLowLight` feeds both detectors the ISO with the post-RAW boost).
- **P3 stale metering**: the metering is stamped when it arrives and not used after `ExposureCap.METERING_MAX_AGE_MILLIS` (500 ms); a lens change clears it. The stamp is the arrival time on the camera thread, not `SENSOR_TIMESTAMP`, which needs the sensor's clock source to compare.
- **P4 flash**: the cap is skipped for any flash mode but off (on, auto, torch) and while auto exposure reports flash required.
- **P5 missing EXIF tags**: not inserted. The patcher rewrites in place so the JPEG keeps its size; adding an entry would move every offset, and `ExifInterface` can only write to a file. A tag the camera left out is now reported (`Report.missing`) and logged as a warning.
- **P6 `IsoScale`**: no scaling on a LEGACY camera, and the factor is clamped to 0.25 to 4.
- **P7**: both detectors and the metering are reset when a camera opens or closes.
- **P8 `LensPhotoSize`**: no size of another aspect ratio is picked any more; the target stays when no size of its ratio fits.
- **P9 not changed**: sessions only offer the sizes of the logical camera's stream map, which is the only size list there is; the per-lens pick already limits to each lens's own readout.
- **Constants**: `POST_RAW_BOOST_NONE` and `FULL_FRAME_DIAGONAL_MM` are defined once; the aspect and area tolerances live in `SizeTolerance`.

## Remaining work from the review
- **N2**: the detectors get the boosted ISO whenever the camera reports a sensitivity, even when the exposure time is missing from the result (the metering still needs both).
- **N1**: a lens change rescales both detectors through `LowLightDetector.rescale`, which keeps the state but restarts the run of frames counted toward a switch.
- **P11**: a still whose ISO is above 65535 is logged (`StillMetadataBuilder.isClipped`, `totalIso`) so a cut EXIF value is visible.
- **N3**: `ExifPatcher.Report` also carries `kept` (the camera's larger ISO was kept) and `skipped` (the tag exists in a shape that is not rewritten); both are logged.
- **N6**: the `Still:` log line leaves out the lens when the camera reports none and the boost when it is 100.
- N5 (debug toggle) not added: the cap is a single constant (`ExposureCap.ENABLED`).

## Tests
- `LowLightDetectorTest` (rescale), `StillMetadataTest` (clip), `ExposureCapTest` (boosted metering), `ExifPatcherTest` (kept, missing).
- `ExifPatcherTest`: a larger camera ISO is kept, an equal ISO is not rewritten.
- `ExposureCapTest`: gives up when the shutter or the ISO range cannot hold the brightness. `IsoScaleTest`: LEGACY and clamp. `LensPhotoSizeTest`: the target stays when no size of its ratio fits.

## Verification
- Not built or run here: no Android SDK or Gradle in this environment.

---

# Nuadyr Camera – HQ button (full-resolution main lens)

## Camera2 (camerakit)
- **`HighResolution`** (new, `camera2/ext`): picks the JPEG size of the camera's maximum-resolution mode (largest size of the full array's shape that is clearly larger than the binned readout). `CameraCharacteristics.getHighResolutionPhotoSize()` offers it only with the ultra high resolution capability and `SENSOR_PIXEL_MODE`.
- **`setHighResolution(on)`** on `CameraActions` / `ManagedCameraApi` / `Camera2` (no-op on `Camera1`), `CameraAttributes.highResolutionPhotoSize`, `CameraEvents.onHighResolutionChanged`, and `CameraKitView.setHighResolution` / `isHighResolutionAvailable` with a `CameraListener.onHighResolutionChanged` callback.
- **Session**: with HQ active (on, offered, main lens selected) the JPEG reader gets the full-resolution size and the session is built with `SessionConfiguration`: the still stream has `SENSOR_PIXEL_MODE_MAXIMUM_RESOLUTION`, the preview stays binned. The reader follows the lens like the per-lens photo size (one session restart on a change, never mid-shot).
- **Still request**: sets `SENSOR_PIXEL_MODE_MAXIMUM_RESOLUTION` and sends no zoom (1x). An HQ shot is a single frame (no low light burst) and the JPEG warm-up is skipped for it.
- **Fallback**: a refused session or a failed HQ still switches HQ off for that camera, starts the binned session and tells the app, so a shot is never lost to it.
- `BinnedStream` contract: rule 2 now names the HQ still as the one exception.

## App
- **`HqButton`** (new) and `res/drawable/ic_hq.xml` (the icon as an SVG-style vector; the same shapes are in `docs/hq-icon.svg`): icon-only switch in the options bar, shown at 1x on the rear camera, dimmed and disabled when the camera has no full-resolution mode. Saved as `hq_on` in `CameraSettings`.
- `CameraController`: `hqAvailable`, `mainLensSelected`, `setHighResolution`.
- `JpegEncoder`: photos above 24 MP (HQ) get the full per-shot pass in strips of 1024 rows with a 3 row halo (the next strip is decoded on a second thread meanwhile; about 170 MB of heap at the peak) (`BitmapRegionDecoder`, `PixelTurn`, `ShotPass` per strip, one output bitmap), so a 50 MP photo needs tens of MB of working memory instead of over a gigabyte. Photos up to 24 MP take the same whole-picture path as before.

- Diagnostics: `describeHighResolution()` logs, when a rear camera opens, which condition of the mode each camera meets (`High resolution check, camera/lens ...`).

## Tests
- `HighResolutionTest` (size choice).

## Verification
- Not built or run here: no Android SDK or Gradle dependencies in this environment. Needs a run on a phone that lists the ultra high resolution capability on its logical rear camera; `adb logcat -s Camera2` prints `High resolution still: ...` when the camera opens.

---

# Nuadyr Camera – performance review, focus code optimisation and licensing clean-up

## Camera2 (camerakit)
- **Ring flicker fixed**: `reportFocus` ignores a result without `CONTROL_AF_STATE`. A partial result need not carry it, and it was read as "not focused", so the ring could drop to white and back on locked frames.
- **Face autofocus, idle frames**: a frame with no face while none is followed returns before anything is looked up or allocated (before: a characteristics lookup, a region box, a candidate list and a visible-region box on every frame). The active array is cached per opened camera and cleared with the characteristics.
- **Face region updates throttled**: a face that only moves is sent to the camera at most every 120 ms (`FaceFocus.REGION_MIN_INTERVAL_MILLIS`), because each change restarts the repeating request. A face found or lost still goes out at once, so the centred start-point gate and the no-grace-frame rule behave as before. A failed update is no longer retried on every frame.
- **Too-close detector**: the common frame (autofocus fine, hint off) returns before the lens and closest-focus lookups; the detector's result is unchanged.
- `FaceFocus.pick` is a single loop instead of a filter plus `maxByOrNull`; `FaceTracker.hasFace` added.

## App
- **FocusRing**: `focused` and `face` are passed as lambdas, so a face update recomposes only the ring and not the whole viewfinder. The ring's centre and size are animated in pixels and read while drawing (no per-frame recomposition or layout, no `offset`/`size` modifiers). Look, colours, 220 ms tween, snap on loss, 1.18 face margin, 12 dp minimum and 240 dp maximum are unchanged.

## Performance review (whole project)
Discovery covered the camera callbacks, the save pipeline (`JpegEncoder`, `ShotPass`, `PixelTurn`, `PhotoStore`, `PendingShots`, `Thumbnail`), the controller and the overlays. The cost sits in the per-shot pass on a 12 MP photo; the rest is small.
- **ShotPass micro contrast**: the 7 x 7 direct convolution (49 taps per pixel) is now a horizontal and a vertical 1D pass (14 taps), checked against the direct convolution to about 1e-4 of a level. The vertical pass puts the difference straight on the pixel, so the blurred picture is never held. Memory is the same as before (two float planes).
- **Bands in parallel**: luma, both blur passes, noise and chroma run in bands of 64 rows on several cores. The bands do not depend on the core count, so a fixed seed still repeats a picture exactly.
- **Noise and chroma fused**: they run together row by row (one trip through memory instead of two). The draws and their order within a band are unchanged.
- **PixelTurn**: moved in 32 x 32 tiles, in parallel bands (before: one pixel at a time, reading along a row and writing down a column, a cache miss for nearly every pixel).
- **JpegEncoder**: the source metadata is read from memory (before: the whole JPEG was written to a temporary file and read back); a full scan of the picture for alpha whose result was never used is gone.
- **Camera2.trackLowLight**: ISO and exposure are read from the result once, not twice more per frame.
- **LevelOverlay**: the tilt only changes (and the overlay only recomposes) when a tenth of a degree does, which is all the readout shows.

Output differences: the micro contrast can differ from before by one level on a pixel where float rounding decides a truncation; the noise of a given seed is a different (equally random) picture, because each band has its own generator.

## Not changed
- The centred start-point radius, no grace frames, lock-gated ring movement and what the ring looks like.

## Verification
- Not built or run here: no Android SDK or Gradle in this environment. `FaceFocusTest` gains tests for the throttle, `pick` ties and `hasFace`.

## Licensing removed from nuadyr-theme and nuadyr-gradle-plugin
- Deleted `nuadyr-theme/LICENSE` and `nuadyr-gradle-plugin/LICENSE` (listed in `DELETE.txt`).
- Removed the "License" section of `nuadyr-theme/README.md`, the Apache-2.0 line in the root `README.md`, the entry in `THIRD_PARTY_NOTICES.md` (the modules are first-party), and the Apache-2.0 mentions in `docs/TECHNICAL.md`.
- Removed the `licenses { }` block from the shared POM metadata in `gradle/nuadyr-publishing.gradle.kts`, so no published POM names a licence.
- The modules are local modules of the repository and carry no licence of their own.

---

# Nuadyr Camera – automatic denoise instead of added noise

- **Cause of the grain**: the per-shot pass had a stage that *added* Poisson noise to every photo (about 16 levels of spread in bright areas), whatever the ISO.
- **Replaced by an automatic denoise** (`ShotPass`), run on every shot with nothing to set: noise model (Poisson, Anscombe transform), noise level (median of a Laplacian histogram, clipped pixels skipped), weights (luma-guided bilateral filter, range scaled by the measured level) and strength (0 for a clean photo, rising to 0.9 as the level goes from 0.08 to 0.35). `ShotPass.estimateNoise` exposes the measurement; the log line of the pass shows it.
- It runs before the micro contrast. `Options` lost `poissonNoise` and `seed` (no random numbers are used any more) and gained `denoise` and `noiseSigma`.
- `JpegEncoder`: strips (photos above 24 MP) share one noise level measured on the first usable strip, and the strip halo is now `DENOISE_RADIUS + MICRO_CONTRAST_RADIUS`.
- `ShotPassTest`: the Poisson tests are replaced by tests of the estimate (follows the real noise, not inflated by edges, none for a clipped picture), the strength ramp, edge and fine-detail preservation, determinism and a shared level.
- Verification: `ShotPass` and its test class were compiled with the Kotlin 2.0.21 compiler and run on the JVM (26 tests, 0 failed, against a minimal stand-in for JUnit). The Android app and `JpegEncoder` were not built: no Android SDK in this environment.

---

# Nuadyr Camera – denoise measured per shot and per ISO

- **Before**: the automatic denoise went by the measured noise alone, so a smooth, high-ISO shot (the camera's own noise reduction leaves blotchy noise the measurement under-reads) could be denoised too little.
- **Now**: the level is the larger of the measured one and the one the ISO expects. Gain = the shot's EXIF ISO over its lens's own lowest ISO (`LensInfo.lowestIso`, `ShotPass.isoGain`), so it is comparable between phones and lenses. Expected level = `CLEAN_SIGMA * sqrt(gain)` (`ShotPass.isoNoiseSigma`): clean at gain 1, full strength at about gain 19 (`FULL_SIGMA` over `CLEAN_SIGMA`, squared). No new tuning constant: both ends are the existing ones.
- **Plumbing**: `LensInfo.lowestIso` (from `LensProfile.baseIso`), `Shot.Jpeg.lowestIso` (read from the lens on screen at the tap), `PhotoStore` and `JpegEncoder.fromJpeg(lowestIso)`; `JpegEncoder` reads the ISO from the JPEG's EXIF. `ShotPass.Options` gained `isoGain`; strips share it with the measured level.
- **Unknown ISO**: no EXIF ISO or no lowest ISO (a shot saved by the recovery after the app was killed has none) means the measurement alone, as before.
- **Log**: the `Shot pass timing` line shows `iso`, `gain`, the measured level, the ISO level and the level it denoised at (`adb logcat -s JpegEncoder`). Use it to tune: one shot per ISO, compare the saved crop.
- **Tests**: `ShotPassTest` (gain, ISO level, larger-of rule, a quiet picture denoised only at a high ISO, a noisy one at its measured level), `LensInfoBuilderTest` (lowest ISO per stop).
- **Verification**: `ShotPass`, `LensInfo`, `LensProfile` and both test classes were compiled with the Kotlin 2.0.21 compiler and run on the JVM (31 + 13 tests, 0 failed, against a minimal stand-in for JUnit). The Android app (`CameraController`, `PhotoStore`, `JpegEncoder`, `Shot`) was not built: no Android SDK in this environment.
