package com.camerakit.api.camera2.ext

import android.media.ExifInterface
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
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

    @Test
    fun takesRawOnlyWhenTheStreamAndTheLensBothSupportIt() {
        assertTrue(RawCapture.useRaw(rawStreamReady = true, lensHasRaw = true))
        assertFalse(RawCapture.useRaw(rawStreamReady = true, lensHasRaw = false))
        assertFalse(RawCapture.useRaw(rawStreamReady = false, lensHasRaw = true))
        assertFalse(RawCapture.useRaw(rawStreamReady = false, lensHasRaw = false))
    }

    @Test
    fun anUnreadLensLeavesTheDecisionToTheStream() {
        assertTrue(RawCapture.useRaw(rawStreamReady = true, lensHasRaw = null))
        assertFalse(RawCapture.useRaw(rawStreamReady = false, lensHasRaw = null))
    }

    @Test
    fun aDngIsDescribedByTheLensThatTookItWhenThatIsAnotherCamera() {
        assertEquals("3", RawCapture.physicalIdForDng(activePhysicalId = "3", openCameraId = "0"))
    }

    @Test
    fun aDngIsDescribedByTheCameraItselfWhenNoOtherLensIsInvolved() {
        assertEquals(null, RawCapture.physicalIdForDng(activePhysicalId = null, openCameraId = "0"))
        assertEquals(null, RawCapture.physicalIdForDng(activePhysicalId = "", openCameraId = "0"))
        assertEquals(null, RawCapture.physicalIdForDng(activePhysicalId = "0", openCameraId = "0"))
    }
}
