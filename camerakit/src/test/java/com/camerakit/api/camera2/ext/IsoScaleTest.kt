package com.camerakit.api.camera2.ext

import org.junit.Assert.assertEquals
import org.junit.Test

class IsoScaleTest {

    @Test
    fun theReferenceBaseIsoIsNotScaled() {
        assertEquals(IsoScale.UNSCALED, IsoScale.factor(IsoScale.REFERENCE_BASE_ISO), 0f)
    }

    @Test
    fun aLowerBaseIsoScalesTheLimitsDown() {
        assertEquals(0.5f, IsoScale.factor(IsoScale.REFERENCE_BASE_ISO / 2), 0f)
    }

    @Test
    fun aHigherBaseIsoScalesTheLimitsUp() {
        assertEquals(2f, IsoScale.factor(IsoScale.REFERENCE_BASE_ISO * 2), 0f)
    }

    @Test
    fun anUnknownOrInvalidBaseIsoIsNotScaled() {
        assertEquals(IsoScale.UNSCALED, IsoScale.factor(null), 0f)
        assertEquals(IsoScale.UNSCALED, IsoScale.factor(0), 0f)
        assertEquals(IsoScale.UNSCALED, IsoScale.factor(-1), 0f)
    }
}
