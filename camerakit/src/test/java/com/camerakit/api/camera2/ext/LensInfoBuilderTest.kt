package com.camerakit.api.camera2.ext

import com.camerakit.type.CameraExtension
import com.camerakit.type.CameraSize
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LensInfoBuilderTest {

    private fun lens(
            id: String,
            focal: Float = 5f,
            ois: Boolean = false,
            flash: Boolean = true,
            minFocus: Float = 10f,
            readout: CameraSize = CameraSize(4080, 3072)
    ) = LensProfile(id, focal, focal * 5f, 6.4f, 4.8f, ois, flash, minFocus, BinnedStream(readout))

    private val stops = ZoomStops(listOf(0.5f, 1f, 3.5f), listOf("2", "0", "3")).withDownRatio(2, 3.3f)

    private val profiles = mapOf(
            "2" to lens("2", focal = 2f, minFocus = 33f, readout = CameraSize(3264, 2448)),
            "0" to lens("0", focal = 5f, ois = true, minFocus = 10f),
            "3" to lens("3", focal = 14f, minFocus = 2.5f))

    private fun build(
            logicalFlash: Boolean = true,
            logicalOis: Boolean = true,
            fromLens: Boolean = true,
            profiles: Map<String, LensProfile> = this.profiles,
            own: LensProfile? = null,
            stops: ZoomStops = this.stops
    ) = LensInfoBuilder.build(
            stops = stops,
            profiles = profiles,
            ownProfile = own,
            logicalFlash = logicalFlash,
            logicalStabilisation = logicalOis,
            stabilisationFromLens = fromLens,
            photoSize = { lens -> lens?.let { LensPhotoSize.pick(listOf(CameraSize(4000, 3000), CameraSize(3264, 2448)), CameraSize(4000, 3000), it.binned) } },
            extensionStatus = { index -> if (index == 1) mapOf(CameraExtension.NIGHT to true) else emptyMap() })

    @Test
    fun everyStopCarriesItsOwnLensFacts() {
        val lenses = build(logicalOis = false)

        assertEquals(listOf(0.5f, 1f, 3.5f), lenses.map { it.zoomRatio })
        assertEquals(listOf("2", "0", "3"), lenses.map { it.physicalId })
        assertEquals(listOf(2f, 5f, 14f), lenses.map { it.focalLengthMm })
        assertEquals(0.03f, lenses[0].closestFocusMetres!!, 0.001f)
        assertEquals(0.1f, lenses[1].closestFocusMetres!!, 0.001f)
        assertEquals(0.4f, lenses[2].closestFocusMetres!!, 0.001f)
    }

    @Test
    fun theLensItselfDecidesOpticalStabilisationEvenWhereTheLogicalCameraSaysNo() {
        val lenses = build(logicalOis = false)

        assertEquals(listOf(false, true, false), lenses.map { it.opticalStabilisation })
    }

    @Test
    fun theLogicalCameraStillCountsWhenItListsStabilisation() {
        val lenses = build(logicalOis = true)

        assertEquals(listOf(true, true, true), lenses.map { it.opticalStabilisation })
    }

    @Test
    fun withTheSwitchOffOnlyTheLogicalCameraCounts() {
        assertEquals(listOf(false, false, false), build(logicalOis = false, fromLens = false).map { it.opticalStabilisation })
        assertEquals(listOf(true, true, true), build(logicalOis = true, fromLens = false).map { it.opticalStabilisation })
    }

    @Test
    fun aLensWithoutAProfileFallsBackToTheLogicalCamera() {
        val lenses = build(logicalOis = true, profiles = emptyMap())

        assertEquals(listOf(true, true, true), lenses.map { it.opticalStabilisation })
        assertNull(lenses[0].closestFocusMetres)
        assertNull(lenses[0].fieldOfView())
    }

    @Test
    fun flashIsPerLensOnlyWhereTheLensesDisagree() {
        val mixed = profiles + ("3" to lens("3", focal = 14f, flash = false))

        assertEquals(listOf(true, true, false), build(profiles = mixed).map { it.flash })
    }

    @Test
    fun flashIsNeverTakenAwayOnTheWordOfLensesThatAllLeaveItOut() {
        val allSilent = profiles.mapValues { (id, _) -> lens(id, flash = false) }

        assertEquals(listOf(true, true, true), build(profiles = allSilent).map { it.flash })
    }

    @Test
    fun noFlashOnTheCameraMeansNoFlashOnAnyLens() {
        assertEquals(listOf(false, false, false), build(logicalFlash = false).map { it.flash })
    }

    @Test
    fun theSwitchDownRatioIsReportedForEveryLensButTheWidest() {
        val lenses = build()

        assertNull(lenses[0].switchDownRatio)
        assertEquals(1f, lenses[1].switchDownRatio!!, 0.0001f)
        assertEquals(3.3f, lenses[2].switchDownRatio!!, 0.0001f)
        assertEquals(0.2f, lenses[2].switchHysteresis, 0.0001f)
    }

    @Test
    fun thePhotoSizeFollowsTheLensesOwnReadout() {
        val lenses = build()

        assertEquals(CameraSize(3264, 2448), lenses[0].photoSize)
        assertEquals(CameraSize(4000, 3000), lenses[1].photoSize)
        assertEquals(CameraSize(4000, 3000), lenses[2].photoSize)
    }

    @Test
    fun theFieldOfViewDiffersBetweenLenses() {
        val lenses = build()
        val ultra = lenses[0].fieldOfView()!!
        val main = lenses[1].fieldOfView()!!
        val tele = lenses[2].fieldOfView()!!

        assertTrue(ultra.longSideDegrees > main.longSideDegrees)
        assertTrue(main.longSideDegrees > tele.longSideDegrees)
        // The telephoto frame is 5/14 of the main frame's width.
        assertEquals(5f / 14f, main.frameFractionOf(tele), 0.01f)
    }

    @Test
    fun extensionOutcomesAreAttachedToTheirStop() {
        val lenses = build()

        assertEquals(mapOf(CameraExtension.NIGHT to true), lenses[1].extensions)
        assertTrue(lenses[0].extensions.isEmpty())
        assertTrue(lenses[0].supportsExtension(CameraExtension.NIGHT))
    }

    @Test
    fun aCameraWithoutPhysicalLensesUsesItsOwnProfile() {
        val own = lens("1", focal = 4f, ois = false, flash = true, minFocus = 0f)

        val lenses = build(logicalOis = false, profiles = emptyMap(), own = own, stops = ZoomStops.SINGLE)

        assertEquals(1, lenses.size)
        assertNull(lenses[0].physicalId)
        assertEquals(4f, lenses[0].focalLengthMm, 0f)
        assertNull(lenses[0].closestFocusMetres)
        assertFalse(lenses[0].opticalStabilisation)
    }
}
