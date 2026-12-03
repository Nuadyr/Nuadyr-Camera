# Nuadyr Camera – focus code optimisation and licensing clean-up

## Camera2 (camerakit)
- **Ring flicker fixed**: `reportFocus` ignores a result without `CONTROL_AF_STATE`. A partial result need not carry it, and it was read as "not focused", so the ring could drop to white and back on locked frames.
- **Face autofocus, idle frames**: a frame with no face while none is followed returns before anything is looked up or allocated (before: a characteristics lookup, a region box, a candidate list and a visible-region box on every frame). The active array is cached per opened camera and cleared with the characteristics.
- **Face region updates throttled**: a face that only moves is sent to the camera at most every 120 ms (`FaceFocus.REGION_MIN_INTERVAL_MILLIS`), because each change restarts the repeating request. A face found or lost still goes out at once, so the centred start-point gate and the no-grace-frame rule behave as before. A failed update is no longer retried on every frame.
- **Too-close detector**: the common frame (autofocus fine, hint off) returns before the lens and closest-focus lookups; the detector's result is unchanged.
- `FaceFocus.pick` is a single loop instead of a filter plus `maxByOrNull`; `FaceTracker.hasFace` added.

## App
- **FocusRing**: `focused` and `face` are passed as lambdas, so a face update recomposes only the ring and not the whole viewfinder. The ring's centre and size are animated in pixels and read while drawing (no per-frame recomposition or layout, no `offset`/`size` modifiers). Look, colours, 220 ms tween, snap on loss, 1.18 face margin, 12 dp minimum and 240 dp maximum are unchanged.

## Not changed
- The centred start-point radius, no grace frames, lock-gated ring movement and what the ring looks like.

## Verification
- Not built or run here: no Android SDK or Gradle in this environment. `FaceFocusTest` gains tests for the throttle, `pick` ties and `hasFace`.

## Licensing removed from nuadyr-theme and nuadyr-gradle-plugin
- Deleted `nuadyr-theme/LICENSE` and `nuadyr-gradle-plugin/LICENSE` (listed in `DELETE.txt`).
- Removed the "License" section of `nuadyr-theme/README.md`, the Apache-2.0 line in the root `README.md`, the entry in `THIRD_PARTY_NOTICES.md` (the modules are first-party), and the Apache-2.0 mentions in `docs/TECHNICAL.md`.
- Removed the `licenses { }` block from the shared POM metadata in `gradle/nuadyr-publishing.gradle.kts`, so no published POM names a licence.
- The modules are local modules of the repository and carry no licence of their own.
