package com.abhinavxt.novelforge.util

import com.abhinavxt.novelforge.data.Edge
import com.abhinavxt.novelforge.data.bookProgressFraction
import com.abhinavxt.novelforge.data.edgeZone
import com.abhinavxt.novelforge.data.fontStep
import com.abhinavxt.novelforge.data.progressFraction
import com.abhinavxt.novelforge.data.tickPositions
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReaderComfortTest {
    @Test fun scheduleSameDay() {
        assertTrue(NightLightSchedule.isActive(600, 540, 1020))
        assertFalse(NightLightSchedule.isActive(1020, 540, 1020))
        assertFalse(NightLightSchedule.isActive(100, 540, 1020))
    }

    @Test fun scheduleCrossesMidnight() {
        val s = 21 * 60; val e = 7 * 60
        assertTrue(NightLightSchedule.isActive(22 * 60, s, e))
        assertTrue(NightLightSchedule.isActive(30, s, e))
        assertFalse(NightLightSchedule.isActive(7 * 60, s, e))
        assertFalse(NightLightSchedule.isActive(12 * 60, s, e))
        assertTrue(NightLightSchedule.isActive(s, s, e))
    }

    @Test fun scheduleEqualIsNever() {
        assertFalse(NightLightSchedule.isActive(0, 300, 300))
        assertFalse(NightLightSchedule.isActive(300, 300, 300))
    }

    @Test fun warmColorGetsAmberer() {
        val weak = NightLightSchedule.warmColor(10)
        val strong = NightLightSchedule.warmColor(80)
        assertTrue(strong.blue < weak.blue)
        assertTrue(strong.green < weak.green)
        assertEquals(1f, strong.red, 0f)
        assertEquals(NightLightSchedule.warmColor(100), NightLightSchedule.warmColor(500))
    }

    @Test fun edgeZones() {
        assertEquals(Edge.LEFT, edgeZone(10f, 1000f, 28f))
        assertEquals(Edge.RIGHT, edgeZone(990f, 1000f, 28f))
        assertNull(edgeZone(500f, 1000f, 28f))
        assertNull(edgeZone(5f, 0f, 28f))
    }

    @Test fun fontSteps() {
        assertEquals(2, fontStep(-50f, 24f))
        assertEquals(-1, fontStep(30f, 24f))
        assertEquals(0, fontStep(-23f, 24f))
        assertEquals(0, fontStep(100f, 0f))
    }

    @Test fun progress() {
        assertEquals(0.5f, progressFraction(5, 10), 0f)
        assertEquals(0f, progressFraction(0, 0), 0f)
        assertEquals(1f, progressFraction(20, 10), 0f)
        assertEquals(0.25f, bookProgressFraction(1, 4, 0f), 0f)
        assertEquals(0.5f, bookProgressFraction(1, 4, 1f), 0f)
    }

    @Test fun ticks() {
        assertEquals(listOf(0.25f, 0.5f), tickPositions(listOf(4, 2, 2, 99, 0), 8, 60))
        assertEquals(emptyList<Float>(), tickPositions(listOf(1, 2), 61, 60))
        assertEquals(listOf(0.5f), tickPositions(listOf(0, 4, 4), 8, 60))
    }
}
