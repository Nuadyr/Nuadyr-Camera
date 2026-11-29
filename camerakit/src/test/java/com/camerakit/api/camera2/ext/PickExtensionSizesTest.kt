package com.camerakit.api.camera2.ext

import com.camerakit.type.CameraSize
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PickExtensionSizesTest {

    private val previewSizes = listOf(CameraSize(1280, 960), CameraSize(1920, 1080), CameraSize(1440, 1080))
    private val photoSizes = listOf(CameraSize(4000, 3000), CameraSize(4000, 2250), CameraSize(3264, 2448))

    @Test
    fun previewKeepsTargetAspectRatioAndTakesClosestArea() {
        val sizes = pickExtensionSizes(previewSizes, photoSizes, CameraSize(1600, 1200), CameraSize(4000, 3000))

        assertEquals(CameraSize(1440, 1080), sizes?.first)
    }

    @Test
    fun photoPrefersThePreviewAspectRatio() {
        // 4000x2250 is 16:9 and 9 MP; 4000x3000 matches the 4:3 preview and is closest to 12 MP.
        val sizes = pickExtensionSizes(previewSizes, photoSizes, CameraSize(1600, 1200), CameraSize(4000, 3000))

        assertEquals(CameraSize(4000, 3000), sizes?.second)
    }

    @Test
    fun photoFallsBackToAnyAspectRatioWhenNoneMatchesThePreview() {
        val sizes = pickExtensionSizes(
                previewSizes, listOf(CameraSize(4000, 2250), CameraSize(1920, 1080)),
                CameraSize(1600, 1200), CameraSize(4000, 3000))

        assertEquals(CameraSize(4000, 2250), sizes?.second)
    }

    @Test
    fun noExtensionWhenNoPreviewSizeMatchesTheTargetAspectRatio() {
        val onlyFourByThree = listOf(CameraSize(1280, 960), CameraSize(1440, 1080))

        assertNull(pickExtensionSizes(onlyFourByThree, photoSizes, CameraSize(1920, 1080), CameraSize(4000, 3000)))
    }

    @Test
    fun noExtensionWhenItOffersNoSizes() {
        assertNull(pickExtensionSizes(emptyList(), photoSizes, CameraSize(1600, 1200), CameraSize(4000, 3000)))
        assertNull(pickExtensionSizes(previewSizes, emptyList(), CameraSize(1600, 1200), CameraSize(4000, 3000)))
    }
}
