# Nuadyr Camera – face-aware autofocus indicator

## Changes
- Added `CameraKitView.FaceListener` and `setFaceListener(...)`.
- Forwarded Camera2 face updates through `CameraPreview` to `CameraKitView` on the UI thread.
- Added `CameraKitView.FRONT_PREVIEW_MIRRORED` and used it when mapping front-camera face bounds.
- Connected face updates to `CameraController` state and clear tracked face state when the preview stops or camera closes.
- The focus ring follows the detected face centre and uses a circle sized to the face's longer dimension.
- Face-position and size changes use a restrained 180 ms tween. There is no continuous pulsing, breathing, rotation, or opacity animation.
- When no face is detected, the ring returns to the original static centre position and original `FocusRingDiameter`, preserving the existing control indicator.
- The Camera2 implementation uses the tracked face bounds for its autofocus metering region (`CONTROL_AF_REGIONS`) and clears that region when face tracking is lost.

## Verification
- ZIP integrity and source-level wiring inspection: completed.
- Gradle compilation and tests: not run; no successful build result is available for this package.
