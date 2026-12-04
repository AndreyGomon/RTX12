package io.github.andreygomon.rtx12.model

import kotlin.test.Test
import kotlin.test.assertEquals

class NormalizeAxisTest {
    @Test
    fun mapsNativeEndpointsAndMidpointToNormalizedRange() {
        assertEquals(-1f, normalizeAxis(0f, 0f, 1023f))
        assertEquals(0f, normalizeAxis(511.5f, 0f, 1023f))
        assertEquals(1f, normalizeAxis(1023f, 0f, 1023f))
        assertEquals(0.5f, normalizeAxis(15f, -30f, 30f))
    }

    @Test
    fun clampsValuesOutsideNativeRange() {
        assertEquals(-1f, normalizeAxis(-20f, -10f, 10f))
        assertEquals(1f, normalizeAxis(20f, -10f, 10f))
    }

    @Test
    fun invalidValuesAndRangesProduceNeutralAxis() {
        val nonFinite = listOf(Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY)
        for (value in nonFinite) {
            assertEquals(0f, normalizeAxis(value, -1f, 1f))
            assertEquals(0f, normalizeAxis(0.5f, value, 1f))
            assertEquals(0f, normalizeAxis(0.5f, -1f, value))
        }
        assertEquals(0f, normalizeAxis(2f, 1f, 1f))
        assertEquals(0f, normalizeAxis(2f, 1f, -1f))
    }

    @Test
    fun largeFiniteRangeDoesNotOverflow() {
        assertEquals(-1f, normalizeAxis(-Float.MAX_VALUE, -Float.MAX_VALUE, Float.MAX_VALUE))
        assertEquals(0f, normalizeAxis(0f, -Float.MAX_VALUE, Float.MAX_VALUE))
        assertEquals(1f, normalizeAxis(Float.MAX_VALUE, -Float.MAX_VALUE, Float.MAX_VALUE))
    }
}
