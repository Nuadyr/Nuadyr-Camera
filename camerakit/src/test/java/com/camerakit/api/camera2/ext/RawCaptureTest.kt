package com.camerakit.api.camera2.ext

import android.media.ExifInterface
import org.junit.Assert.assertEquals
import org.junit.Test

class RawCaptureTest {

    @Test
    fun mapsRotationsToExifOrientations() {
        assertEquals(ExifInterface.ORIENTATION_NORMAL, RawCapture.exifOrientation(0))
        assertEquals(ExifInterface.ORIENTATION_ROTATE_90, RawCapture.exifOrientation(90))
        assertEquals(ExifInterface.ORIENTATION_ROTATE_180, RawCapture.exifOrientation(180))
        assertEquals(ExifInterface.ORIENTATION_ROTATE_270, RawCapture.exifOrientation(270))
    }

    @Test
    fun wrapsAnyAngle() {
        assertEquals(ExifInterface.ORIENTATION_ROTATE_90, RawCapture.exifOrientation(450))
        assertEquals(ExifInterface.ORIENTATION_ROTATE_270, RawCapture.exifOrientation(-90))
    }
}
