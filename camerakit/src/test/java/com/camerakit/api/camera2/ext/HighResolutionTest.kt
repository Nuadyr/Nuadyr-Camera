package com.camerakit.api.camera2.ext

import com.camerakit.type.CameraSize
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class HighResolutionTest {

    // A 50 MP Quad-Bayer main lens: binned array 4080x3072, full array 8160x6144.
    private val main = BinnedStream(CameraSize(4080, 3072), CameraSize(8160, 6144))

    @Test
    fun theLargestSizeOfTheFullArraysShapeIsPicked() {
        val sizes = listOf(CameraSize(4080, 3072), CameraSize(8160, 6144), CameraSize(8000, 6000), CameraSize(4000, 3000))

        assertEquals(CameraSize(8160, 6144), HighResolution.pickSize(sizes, main))
    }

    @Test
    fun aSizeInsideTheBinnedReadoutIsNotFullResolution() {
        val sizes = listOf(CameraSize(4080, 3072), CameraSize(4000, 3000), CameraSize(4096, 3072))

        assertNull(HighResolution.pickSize(sizes, main))
    }

    @Test
    fun theShapeOfTheFullArrayIsKept() {
        // A 16:9 size is larger than the binned readout but is a crop, not the sensor's own shape.
        val sizes = listOf(CameraSize(7680, 4320), CameraSize(8000, 6000))

        assertEquals(CameraSize(8000, 6000), HighResolution.pickSize(sizes, main))
        assertNull(HighResolution.pickSize(listOf(CameraSize(7680, 4320)), main))
    }

    @Test
    fun aCameraWithoutBinningHasNoHighResolutionMode() {
        val sizes = listOf(CameraSize(8160, 6144))

        assertNull(HighResolution.pickSize(sizes, BinnedStream(CameraSize(4080, 3072), null)))
        assertNull(HighResolution.pickSize(sizes, BinnedStream(CameraSize(8160, 6144), CameraSize(8160, 6144))))
        assertNull(HighResolution.pickSize(sizes, BinnedStream.UNKNOWN))
    }

    @Test
    fun noSizesMeansNoHighResolutionMode() {
        assertNull(HighResolution.pickSize(emptyList(), main))
    }
}
