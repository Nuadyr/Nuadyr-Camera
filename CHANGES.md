# Nuadyr Camera – centred face autofocus gate and focus indicator

## Face autofocus eligibility
- Face-specific autofocus is permitted only when the detected face centre is within a radius of `0.18` of the original centred focus-circle position (`0.5, 0.5`).
- The radius is measured relative to the preview's shorter dimension, so it behaves consistently in portrait and landscape.
- Detection candidates are filtered before selecting the largest qualifying face. A larger face outside the permitted radius cannot block a smaller face that is inside it.
- A face outside the permitted radius is not sent to `CONTROL_AF_REGIONS`; the camera returns to its own continuous autofocus.
- Face loss or leaving the permitted radius clears the face region and reported face immediately; the face tracker has no missed-frame grace period.

## Focus indicator and wiring
- Added `CameraKitView.FaceListener` and `setFaceListener(...)`.
- Forwarded Camera2 face updates through `CameraPreview` to `CameraKitView` on the UI thread.
- Added `CameraKitView.FRONT_PREVIEW_MIRRORED` and used it when mapping front-camera face bounds.
- Connected face updates to `CameraController` state and clear tracked face state when the preview stops or camera closes.
- The focus indicator remains centred at its original control diameter while autofocus is searching.
- After autofocus locks and an eligible face is available, the indicator moves to the face and expands to surround its bounds.
- While the lock remains, the indicator follows face movement with a restrained 220 ms tween.
- If the face or focus lock is lost, position and diameter snap back immediately to the centred control state.
- No continuous pulsing, breathing, rotation, bouncing, or opacity animation.

## Verification
- ZIP structure and source paths: checked; no extra project-wrapper directory is included.
- Face eligibility helper: compiled with the installed Kotlin compiler and exercised against centred, in-radius, out-of-radius, and portrait-aspect cases.
- Gradle unit tests/build: not run; the Gradle wrapper could not download Gradle 8.10.2 because `services.gradle.org` was unreachable (`UnknownHostException`).
