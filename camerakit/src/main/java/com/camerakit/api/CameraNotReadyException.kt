package com.camerakit.api

/**
 * The preview cannot start yet: there is no open camera or no surface. It is not a failure; the preview is started
 * again when the camera or surface becomes ready, so callers treat it as "wait".
 */
class CameraNotReadyException(message: String) : IllegalStateException(message)
