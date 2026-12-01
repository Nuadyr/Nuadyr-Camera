package com.camerakit.api.camera2.ext

import com.camerakit.type.CameraExtension
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ExtensionProbePlanTest {

    private val ratios = listOf(0.5f, 1f, 3.5f)
    private val extensions = listOf(CameraExtension.NIGHT, CameraExtension.HDR)

    private fun drain(plan: ExtensionProbePlan): List<Pair<Int, CameraExtension>> {
        val order = ArrayList<Pair<Int, CameraExtension>>()
        while (plan.hasNext) {
            val combo = plan.next()!!
            order.add(combo.stopIndex to combo.extension)
        }
        return order
    }

    @Test
    fun everyExtensionOnEveryLensIsPlannedWithTheMainLensFirst() {
        val plan = ExtensionProbePlan(ratios, extensions) { _, _ -> null }

        assertEquals(6, plan.remaining)
        val order = drain(plan)
        assertEquals(listOf(1 to CameraExtension.NIGHT, 1 to CameraExtension.HDR), order.take(2))
        // Then the lens nearest to the main one: 0.5x is 0.5 away, 3.5x is 2.5 away.
        assertEquals(0, order[2].first)
        assertEquals(2, order[4].first)
    }

    @Test
    fun whatWasFoundBeforeIsNotTriedAgain() {
        val plan = ExtensionProbePlan(ratios, extensions) { index, extension ->
            if (index == 1) true else if (index == 2 && extension == CameraExtension.NIGHT) false else null
        }

        val order = drain(plan)

        assertEquals(3, order.size)
        assertFalse(order.contains(1 to CameraExtension.NIGHT))
        assertFalse(order.contains(2 to CameraExtension.NIGHT))
        assertEquals(true, plan.outcome(1, CameraExtension.NIGHT))
        assertEquals(false, plan.outcome(2, CameraExtension.NIGHT))
    }

    @Test
    fun outcomesAreKeptPerLens() {
        val plan = ExtensionProbePlan(ratios, extensions) { _, _ -> null }

        plan.record(plan.next()!!, works = true)   // main, night
        plan.record(plan.next()!!, works = false)  // main, hdr

        assertEquals(mapOf(CameraExtension.NIGHT to true, CameraExtension.HDR to false), plan.statusOf(1))
        // Not tried: absent, which the app reads as "works".
        assertTrue(plan.statusOf(2).isEmpty())
        assertNull(plan.outcome(2, CameraExtension.NIGHT))
    }

    @Test
    fun stoppingKeepsWhatWasRecordedAndDropsTheRest() {
        val plan = ExtensionProbePlan(ratios, extensions) { _, _ -> null }
        plan.record(plan.next()!!, true)

        plan.stop()

        assertFalse(plan.hasNext)
        assertNull(plan.next())
        assertEquals(1, plan.statusOf(1).size)
    }

    @Test
    fun aCameraWithoutExtensionsHasNothingToTry() {
        val plan = ExtensionProbePlan(ratios, emptyList()) { _, _ -> null }

        assertFalse(plan.hasNext)
        assertEquals(0, plan.remaining)
    }

    @Test
    fun aCameraWithOneLensIsProbedAtItsSingleStop() {
        val plan = ExtensionProbePlan(listOf(1f), listOf(CameraExtension.HDR)) { _, _ -> null }

        assertEquals(1, plan.remaining)
        assertEquals(0, plan.next()!!.stopIndex)
    }
}
