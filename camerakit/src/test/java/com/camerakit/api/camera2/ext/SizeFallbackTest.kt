package com.camerakit.api.camera2.ext

import com.camerakit.type.CameraSize
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SizeFallbackTest {

    private val previews = listOf(
        CameraSize(3264, 2448),
        CameraSize(2592, 1944),
        CameraSize(1920, 1080),
        CameraSize(1600, 1200),
        CameraSize(1440, 1080),
        CameraSize(1280, 720),
    )

    @Test
    fun previewTakesTheLargestSizeUnder1080pOfTheSameRatio() {
        // 4:3, from a 3264x2448 request: 1600x1200 (1.92 MP) is the largest 4:3 size within 1080p's area.
        assertEquals(CameraSize(1600, 1200), SizeFallback.preview(previews, CameraSize(3264, 2448)))
    }

    @Test
    fun previewKeepsSixteenByNine() {
        assertEquals(CameraSize(1920, 1080), SizeFallback.preview(previews, CameraSize(2560, 1440)))
    }

    @Test
    fun previewIsNullWhenAlreadyWithinTheLimit() {
        assertNull(SizeFallback.preview(previews, CameraSize(1920, 1080)))
    }

    @Test
    fun previewIsNullWhenNoSmallerSizeHasTheRatio() {
        assertNull(SizeFallback.preview(listOf(CameraSize(3264, 2448), CameraSize(1920, 1080)), CameraSize(3264, 2448)))
    }

    @Test
    fun photoPrefersThePreviewRatio() {
        val photos = listOf(CameraSize(4000, 3000), CameraSize(3264, 2448), CameraSize(3840, 2160), CameraSize(2592, 1944))
        // 12 MP requested; 3264x2448 is 8.0 MP (at the limit) and 4:3.
        assertEquals(CameraSize(3264, 2448), SizeFallback.photo(photos, CameraSize(4000, 3000), CameraSize(1600, 1200)))
    }

    @Test
    fun photoFallsBackToAnyRatioWhenNoneMatchesThePreview() {
        val photos = listOf(CameraSize(4000, 3000), CameraSize(3200, 1800))
        assertEquals(CameraSize(3200, 1800), SizeFallback.photo(photos, CameraSize(4000, 3000), CameraSize(1600, 1200)))
    }

    @Test
    fun photoIsNullWhenAlreadySmall() {
        assertNull(SizeFallback.photo(listOf(CameraSize(2592, 1944)), CameraSize(2592, 1944), CameraSize(1600, 1200)))
    }
}
