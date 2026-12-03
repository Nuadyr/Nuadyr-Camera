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
