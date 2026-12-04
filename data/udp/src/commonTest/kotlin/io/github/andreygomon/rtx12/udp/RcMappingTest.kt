package io.github.andreygomon.rtx12.udp

import io.github.andreygomon.rtx12.model.RcChannels
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

class RcMappingTest {
    @Test
    fun aetrMapsEndpointsAndCentersMissingAuxiliaryChannels() {
        val input = RcChannels(floatArrayOf(-1f, 0f, 1f, 0.5f))

        assertEquals(listOf(1000, 1500, 2000, 1750, 1500, 1500, 1500, 1500), RcMapping.AETR.map(input))
        assertEquals(2, RcMapping.AETR.throttleChannel)
    }

    @Test
    fun taerReordersAnExplicitlyAetrSource() {
        val input = RcChannels(floatArrayOf(-0.5f, 0.5f, -1f, 1f))

        assertEquals(listOf(1000, 1250, 1750, 2000, 1500, 1500, 1500, 1500), RcMapping.TAER.map(input))
        assertEquals(0, RcMapping.TAER.throttleChannel)
    }

    @Test
    fun inversionAppliesAfterSelectingSourceAxis() {
        val mapping = RcMapping.TAER.copy(inverted = List(8) { it == 0 || it == 3 })

        assertEquals(
            listOf(2000, 1250, 1750, 1000, 1500, 1500, 1500, 1500),
            mapping.map(RcChannels(floatArrayOf(-0.5f, 0.5f, -1f, 1f))),
        )
    }

    @Test
    fun missingThrottleRejectsFrameEvenWhenOtherAxesArePresent() {
        val input = RcChannels(floatArrayOf(-1f, -1f))

        assertNull(RcMapping.AETR.map(input))
        assertNull(RcMapping.TAER.map(input))
        assertNull(RcMapping.AETR.copy(axisIndices = listOf(0, 1, 12, 3, 4, 5, 6, 7)).map(input))
        assertEquals(List(8) { 1500 }, RcMapping.AETR.map(RcChannels(floatArrayOf(0f, 0f, 0f))))
    }

    @Test
    fun mappingValidatesAndCopiesConfiguration() {
        assertFailsWith<IllegalArgumentException> { RcMapping(axisIndices = listOf(0, 1, 2)) }
        assertFailsWith<IllegalArgumentException> { RcMapping(axisIndices = List(8) { -1 }) }
        assertFailsWith<IllegalArgumentException> { RcMapping(inverted = emptyList()) }
        assertFailsWith<IllegalArgumentException> { RcMapping(throttleChannel = -1) }
        assertFailsWith<IllegalArgumentException> { RcMapping(throttleChannel = 8) }

        val indices = MutableList(8) { it }
        val inverted = MutableList(8) { false }
        val mapping = RcMapping(indices, inverted)
        indices[2] = 20
        inverted[2] = true
        assertEquals(RcMapping.AETR, mapping)
        assertEquals(RcMapping.AETR.hashCode(), mapping.hashCode())
    }

    @Test
    fun packsOnlyFirst32ButtonsIncludingSignBit() {
        val buttons = BooleanArray(35) { it == 0 || it == 5 || it == 31 || it == 32 }

        assertEquals(0x8000_0021u.toInt(), packSwitches(RcChannels(buttons = buttons)))
        assertEquals(0, packSwitches(RcChannels()))
    }
}
