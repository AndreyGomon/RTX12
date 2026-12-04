package io.github.andreygomon.rtx12.udp

import io.github.andreygomon.rtx12.model.JoystickState
import io.github.andreygomon.rtx12.model.JoystickStatus
import io.github.andreygomon.rtx12.model.RcChannels
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class TransmitterGateTest {
    @Test
    fun requiresValidFrameAndLowThrottleBeforeAllowingFullRange() {
        val gate = TransmitterGate()
        assertNull(gate.update(frame(-1f).copy(sampleCount = 0), RcMapping.AETR))
        assertNull(gate.update(frame(-1f).copy(sampleTimeMs = null), RcMapping.AETR))
        assertNull(gate.update(frame(1f), RcMapping.AETR))
        assertNull(gate.update(frame(-0.948f), RcMapping.AETR))
        assertFalse(gate.isUnlocked)

        assertEquals(1025, assertNotNull(gate.update(frame(-0.95f), RcMapping.AETR))[2])
        assertTrue(gate.isUnlocked)
        assertEquals(2000, assertNotNull(gate.update(frame(1f), RcMapping.AETR))[2])
    }

    @Test
    fun connectionGenerationChangeRequiresLowThrottleAgain() {
        val gate = TransmitterGate()
        assertNotNull(gate.update(frame(-1f), RcMapping.AETR))

        assertNull(gate.update(frame(1f).copy(connectionId = 2), RcMapping.AETR))
        assertFalse(gate.isUnlocked)
        assertNotNull(gate.update(frame(-1f).copy(connectionId = 2), RcMapping.AETR))
    }

    @Test
    fun allNonConnectedStatusesLockTheGate() {
        for (status in listOf(JoystickStatus.Disconnected, JoystickStatus.Connecting, JoystickStatus.Error)) {
            val gate = TransmitterGate()
            assertNotNull(gate.update(frame(-1f), RcMapping.AETR))

            assertNull(gate.update(frame(-1f).copy(status = status), RcMapping.AETR))
            assertFalse(gate.isUnlocked)
            assertNull(gate.update(frame(1f), RcMapping.AETR))
        }
    }

    @Test
    fun changedMappingLocksButEquivalentMappingPreservesUnlock() {
        val gate = TransmitterGate()
        assertNotNull(gate.update(frame(-1f), RcMapping.AETR))
        assertNotNull(gate.update(frame(1f), RcMapping.AETR.copy()))

        assertNull(gate.update(frame(1f), RcMapping.TAER))
        assertEquals(1000, assertNotNull(gate.update(frame(-1f), RcMapping.TAER))[0])
        val inverted = RcMapping.TAER.copy(inverted = List(8) { it == 1 })
        assertNull(gate.update(frame(1f), inverted))
    }

    @Test
    fun throttleInterlockUsesMappedAndInvertedOutput() {
        val gate = TransmitterGate()
        val mapping = RcMapping.TAER.copy(inverted = List(8) { it == 0 })

        assertNull(gate.update(frame(-1f), mapping))
        assertEquals(1000, assertNotNull(gate.update(frame(1f), mapping))[0])
    }

    @Test
    fun lostThrottleDataAndExplicitResetBothRequireAnotherLowFrame() {
        val gate = TransmitterGate()
        assertNotNull(gate.update(frame(-1f), RcMapping.AETR))
        val incomplete = frame(-1f).copy(channels = RcChannels(floatArrayOf(-1f)))

        assertNull(gate.update(incomplete, RcMapping.AETR))
        assertNull(gate.update(frame(1f), RcMapping.AETR))
        assertNotNull(gate.update(frame(-1f), RcMapping.AETR))
        gate.reset()
        assertFalse(gate.isUnlocked)
        assertNull(gate.update(frame(1f), RcMapping.AETR))
    }

    private fun frame(throttle: Float): JoystickState = JoystickState(
        status = JoystickStatus.Connected,
        channels = RcChannels(floatArrayOf(0f, 0f, throttle, 0f)),
        sampleTimeMs = 100,
        sampleCount = 1,
        connectionId = 1,
    )
}
