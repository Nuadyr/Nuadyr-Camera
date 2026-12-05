package com.camerakit.api.camera2.ext

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class StillMetadataTest {

    @Test
    fun theIsoIsTheSensitivityWhenThereIsNoBoost() {
        assertEquals(817, StillMetadataBuilder.iso(817, null))
        assertEquals(817, StillMetadataBuilder.iso(817, 100))
    }

    @Test
    fun thePostRawBoostCountsAsIso() {
        assertEquals(1634, StillMetadataBuilder.iso(817, 200))
    }

    @Test
    fun anUnknownSensitivityGivesNoIso() {
        assertNull(StillMetadataBuilder.iso(null, 100))
        assertNull(StillMetadataBuilder.iso(0, 100))
    }

    @Test
    fun anIsoAboveWhatTheTagCanHoldIsClamped() {
        assertEquals(StillMetadataBuilder.MAX_EXIF_ISO, StillMetadataBuilder.iso(60000, 400))
    }

    @Test
    fun theEquivalentIsRoundedNotCutOff() {
        // 23.8 mm used to drop to 23 when it was cast to an integer.
        assertEquals(24, StillMetadataBuilder.equivalent(null, 5.9f, 23.8f, null, 1f))
        assertEquals(24, StillMetadataBuilder.equivalent(5.9f, 5.9f, 23.8f, 1f, 1f))
    }

    @Test
    fun theFocalLengthTheCaptureUsedScalesTheEquivalent() {
        // The profile listed 5.9 mm (24 mm equivalent) but the capture ran at 11.8 mm.
        assertEquals(48, StillMetadataBuilder.equivalent(11.8f, 5.9f, 24f, 1f, 1f))
    }

    @Test
    fun zoomBeyondTheLensStopIsADigitalCrop() {
        assertEquals(48, StillMetadataBuilder.equivalent(5.9f, 5.9f, 24f, 2f, 1f))
        // A telephoto stop at 3x, reached on its own, is not cropped again.
        assertEquals(72, StillMetadataBuilder.equivalent(17.7f, 5.9f, 24f, 3f, 3f))
    }

    @Test
    fun aRatioBelowTheStopNeverShrinksTheEquivalent() {
        assertEquals(24, StillMetadataBuilder.equivalent(5.9f, 5.9f, 24f, 0.9f, 1f))
    }

    @Test
    fun anUnknownSensorSizeGivesNoEquivalent() {
        assertNull(StillMetadataBuilder.equivalent(5.9f, 5.9f, 0f, 1f, 1f))
        assertNull(StillMetadataBuilder.equivalent(5.9f, 0f, 24f, 1f, 1f))
    }

    @Test
    fun aClippedIsoIsReported() {
        assertEquals(true, StillMetadataBuilder.isClipped(60000, 400))
        assertEquals(false, StillMetadataBuilder.isClipped(817, 200))
        assertEquals(240000L, StillMetadataBuilder.totalIso(60000, 400))
    }
}
