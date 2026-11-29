package com.camerakit.api.camera2.ext

import com.camerakit.type.CameraSize
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class BinnedStreamTest {

    // Both reference cameras: a 50 MP Quad-Bayer sensor whose default (binned) array is 4080x3072.
    private val binned = BinnedStream(CameraSize(4080, 3072), CameraSize(8160, 6144))

    @Test
    fun fiftyMegapixelSizesAreDroppedAndBinnedOnesKept() {
        val offered = listOf(CameraSize(8160, 6144), CameraSize(4080, 3072), CameraSize(4000, 3000), CameraSize(1920, 1080))

        assertEquals(listOf(CameraSize(4080, 3072), CameraSize(4000, 3000), CameraSize(1920, 1080)), binned.limit(offered))
    }

    @Test
    fun aSizeSlightlyAboveTheArrayStaysWithinTolerance() {
        val offered = listOf(CameraSize(4096, 3072), CameraSize(5000, 3750))

        assertEquals(listOf(CameraSize(4096, 3072)), binned.limit(offered))
    }

    @Test
    fun neverEmptiesAListThatHadSizes() {
        val onlyLarge = listOf(CameraSize(8160, 6144), CameraSize(6000, 4500))

        assertEquals(listOf(CameraSize(6000, 4500)), binned.limit(onlyLarge))
    }

    @Test
    fun emptyStaysEmpty() {
        assertTrue(binned.limit(emptyList()).isEmpty())
    }

    @Test
    fun unknownArrayChangesNothing() {
        val offered = listOf(CameraSize(8160, 6144), CameraSize(4080, 3072))

        assertSame(offered, BinnedStream.UNKNOWN.limit(offered))
    }

    @Test
    fun arrayOverloadMatchesListOverload() {
        val offered = arrayOf(CameraSize(8160, 6144), CameraSize(4080, 3072))

        assertEquals(listOf(CameraSize(4080, 3072)), binned.limit(offered).toList())
    }

    @Test
    fun binningIsRealOnlyWithALargerFullResolutionMode() {
        assertTrue(binned.hasBinnedReadout)
        assertEquals(4, binned.binningFactor)

        val noMaxMode = BinnedStream(CameraSize(4080, 3072), null)
        assertFalse(noMaxMode.hasBinnedReadout)
        assertEquals(1, noMaxMode.binningFactor)
    }

    @Test
    fun pickingFromTheLimitedListNeverReturnsFullResolution() {
        val limited = binned.limit(listOf(CameraSize(8160, 6144), CameraSize(4080, 3072), CameraSize(2992, 2992)))
        // The app asks for 50 MP; the closest area among the limited sizes is still the binned 12.5 MP.
        val closest = limited.minByOrNull { kotlin.math.abs(it.area() - 50_000_000) }

        assertEquals(CameraSize(4080, 3072), closest)
    }
}
