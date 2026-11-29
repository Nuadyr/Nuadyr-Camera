package com.camerakit.api

import android.os.Handler
import android.os.HandlerThread
import android.util.Log

class CameraHandler private constructor(thread: HandlerThread) : Handler(thread.looper) {

    companion object {
        fun get(): CameraHandler {
            val cameraThread = HandlerThread("CameraHandler@${System.currentTimeMillis()}")
            cameraThread.start()
            return CameraHandler(cameraThread)
        }
    }

    init {
        // Still swallowed (it must not crash the app), but no longer silently: a camera thread that dies leaves the
        // preview frozen and every later open waiting, and this line is the only trace of why.
        thread.setUncaughtExceptionHandler { thread, exception ->
            Log.e("CameraHandler", "Uncaught exception on ${thread.name}", exception)
        }
    }

}
