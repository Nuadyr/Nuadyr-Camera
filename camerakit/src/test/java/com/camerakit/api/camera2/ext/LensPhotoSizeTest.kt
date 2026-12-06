package com.camerakit.api.camera2.ext

import com.camerakit.type.CameraSize
import org.junit.Assert.assertEquals
import org.junit.Test

class LensPhotoSizeTest {

    // What the logical camera offers after the main lens's binned limit (4080x3072).
    private val offered = listOf(
        CameraSize(4080, 3072),
        CameraSize(4000, 3000),
        CameraSize(3264, 2448),
        CameraSize(4000, 2250),
        CameraSize(2592, 1944),
        CameraSize(1920, 1080),
    )
    private val target = CameraSize(4000, 3000)

    private val main = BinnedStream(CameraSize(4080, 3072), CameraSize(8160, 6144))
    private val ultrawide = BinnedStream(CameraSize(3264, 2448))

    @Test
    fun theMainLensKeepsTheTarget() {
        assertEquals(target, LensPhotoSize.pick(offered, target, main))
    }

    @Test
    fun aSmallerLensGetsTheLargestSizeItsOwnReadoutHolds() {
        assertEquals(CameraSize(3264, 2448), LensPhotoSize.pick(offered, target, ultrawide))
    }

    @Test
    fun theAspectRatioOfTheTargetIsKept() {
        // The readout is 16:9 and holds 4000x2250, but the target is 4:3: the largest 4:3 size within 9 MP is picked.
        val sixteenNine = BinnedStream(CameraSize(4000, 2250))
        assertEquals(CameraSize(3264, 2448), LensPhotoSize.pick(offered, target, sixteenNine))
    }

    @Test
    fun theTargetStaysWhenNoSizeOfItsRatioFits() {
        // A 16:9 size would save a different framing than the viewfinder showed.
        val tiny = BinnedStream(CameraSize(1920, 1080))
        assertEquals(target, LensPhotoSize.pick(offered, target, tiny))
    }

    @Test
    fun aLensWithAnUnknownReadoutOrNoSizeThatFitsKeepsTheTarget() {
        assertEquals(target, LensPhotoSize.pick(offered, target, BinnedStream.UNKNOWN))
        assertEquals(target, LensPhotoSize.pick(offered, target, BinnedStream(CameraSize(320, 240))))
        assertEquals(target, LensPhotoSize.pick(emptyList(), target, ultrawide))
    }

    @Test
    fun aTargetTheLensHoldsIsNeverShrunk() {
        val small = CameraSize(2592, 1944)
        assertEquals(small, LensPhotoSize.pick(offered, small, ultrawide))
    }
}
