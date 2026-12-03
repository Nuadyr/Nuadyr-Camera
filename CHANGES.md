# Nuadyr Camera – face autofocus and pulsing focus indicator

## Changes
- Added `CameraKitView.FaceListener` and `setFaceListener(...)`.
- Forwarded Camera2 face updates through `CameraPreview` to `CameraKitView` on the UI thread.
- Added `CameraKitView.FRONT_PREVIEW_MIRRORED` and used it when mapping front-camera face bounds.
- Connected the listener to `CameraController` state and clear tracked face state when the preview stops or camera closes.
- Updated the Compose focus indicator to render as an expanding/contracting circle rather than a static oval.
- Size and position the circle from the detected face bounds; the circle encloses the longer face dimension and follows the face centre.
- Mirror the horizontal face centre for the front-camera preview.
- Keep the ring white while autofocus is searching and transition it to green when Camera2 reports focus lock.
- The existing Camera2 implementation steers `CONTROL_AF_REGIONS` to the tracked face bounds and removes that region when face tracking is lost, returning to continuous autofocus.

## Verification
- ZIP integrity and static wiring checks: passed.
- Confirmed in `Camera2.kt` that face bounds are used as the Camera2 autofocus metering region (`CONTROL_AF_REGIONS`).
- Confirmed the Compose indicator animates its scale between 0.88x and 1.12x and pulses opacity while following the tracked face.
- Gradle compilation and tests: not verified in this environment. The earlier Gradle wrapper attempt could not download its distribution because `services.gradle.org` was unreachable.
