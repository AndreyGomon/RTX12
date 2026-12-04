package io.github.andreygomon.rtx12.model

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class RcChannelsTest {
    @Test
    fun constructorCopiesBothInputArrays() {
        val axes = floatArrayOf(-1f, 0.25f, 1f)
        val buttons = booleanArrayOf(true, false)
        val channels = RcChannels(axes, buttons)

        axes[1] = -0.5f
        buttons[0] = false

        assertContentEquals(floatArrayOf(-1f, 0.25f, 1f), channels.axes)
        assertContentEquals(booleanArrayOf(true, false), channels.buttons)
    }

    @Test
    fun returnedArraysCannotChangeTheSnapshotOrItsHash() {
        val channels = RcChannels(floatArrayOf(0.5f), booleanArrayOf(true))
        val originalHash = channels.hashCode()

        channels.axes[0] = -1f
        channels.buttons[0] = false

        assertEquals(0.5f, channels.axis(0))
        assertTrue(channels.button(0))
        assertContentEquals(floatArrayOf(0.5f), channels.axes)
        assertContentEquals(booleanArrayOf(true), channels.buttons)
        assertEquals(originalHash, channels.hashCode())
    }

    @Test
    fun equalityAndHashUseChannelContents() {
        val first = RcChannels(floatArrayOf(-1f, 0f, 1f), booleanArrayOf(false, true))
        val same = RcChannels(floatArrayOf(-1f, 0f, 1f), booleanArrayOf(false, true))

        assertEquals(first, same)
        assertEquals(first.hashCode(), same.hashCode())
        assertEquals(1, setOf(first, same).size)
        assertNotEquals(first, RcChannels(floatArrayOf(-1f, 0.1f, 1f), booleanArrayOf(false, true)))
        assertNotEquals(first, RcChannels(floatArrayOf(-1f, 0f, 1f), booleanArrayOf(true, true)))
        assertNotEquals(first, RcChannels(floatArrayOf(-1f, 0f), booleanArrayOf(false, true)))
    }

    @Test
    fun absentChannelsHaveNeutralValues() {
        val channels = RcChannels(floatArrayOf(1f), booleanArrayOf(true))

        assertEquals(1, channels.axisCount)
        assertEquals(1, channels.buttonCount)
        for (index in listOf(-1, 1, Int.MAX_VALUE)) {
            assertEquals(0f, channels.axis(index))
            assertFalse(channels.button(index))
        }
        assertEquals(0, RcChannels().axisCount)
        assertEquals(0, RcChannels().buttonCount)
        assertEquals(0f, RcChannels().axis(0))
        assertFalse(RcChannels().button(0))
    }

    @Test
    fun rejectsNonFiniteAndUnnormalizedAxes() {
        for (value in listOf(Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY, -1.01f, 1.01f)) {
            assertFailsWith<IllegalArgumentException>("Axis $value must be rejected") {
                RcChannels(floatArrayOf(0f, value))
            }
        }
    }
}
