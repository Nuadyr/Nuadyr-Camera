# Nuadyr Camera – face-aware autofocus indicator

## Changes
- Added `CameraKitView.FaceListener` and `setFaceListener(...)`.
- Forwarded Camera2 face updates through `CameraPreview` to `CameraKitView` on the UI thread.
- Added `CameraKitView.FRONT_PREVIEW_MIRRORED` and used it when mapping front-camera face bounds.
- Connected face updates to `CameraController` state and clear tracked face state when the preview stops or camera closes.
- The focus indicator remains exactly centred at its original control diameter while autofocus is searching, even if a face has already been detected.
- Only after autofocus reports a full lock does the indicator move to the detected face and expand to surround its bounds.
- While focus remains locked, the indicator follows face movement with a restrained 220 ms tween.
- If the face is lost or autofocus lock is released, position and diameter snap back immediately to the centred control state.
- No continuous pulsing, breathing, rotation, bouncing, or opacity animation.
- Camera2 uses tracked face bounds for its autofocus metering region (`CONTROL_AF_REGIONS`) and clears that region when face tracking is lost.

## Verification
- ZIP integrity and source-level wiring inspection: completed.
- Behavioural state logic inspected: searching = centred; locked with face = eased face-follow and expansion; face/lock lost = immediate centred reset.
- Gradle compilation and tests: not run; no successful build result is available for this package.
