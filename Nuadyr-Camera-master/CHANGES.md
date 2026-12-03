# Nuadyr Camera – face listener and focus-ring wiring

## Changes
- Added `CameraKitView.FaceListener` and `setFaceListener(...)`.
- Forwarded Camera2 face updates through `CameraPreview` to `CameraKitView` on the UI thread.
- Added `CameraKitView.FRONT_PREVIEW_MIRRORED` and used it when mapping front-camera face bounds.
- Connected the listener to `CameraController` state.
- Updated the Compose focus indicator to follow detected face bounds, falling back to the centre when no face is tracked.
- Clear tracked face state when the preview stops or camera closes.

## Verification
Static source checks confirmed the listener declaration, forwarding path, controller registration, mirror flag, and focus-ring consumption are present.

A Gradle compile/test run was attempted with:
`bash gradlew :app:compileDebugKotlin :camerakit:testDebugUnitTest --no-daemon`

It could not start because the Gradle wrapper distribution was not cached and this environment could not resolve `services.gradle.org`. No successful build or test result is claimed.
