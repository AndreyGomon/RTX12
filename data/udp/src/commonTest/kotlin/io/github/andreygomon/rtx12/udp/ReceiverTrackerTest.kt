package io.github.andreygomon.rtx12.udp

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ReceiverTrackerTest {
    @Test
    fun commandSnapshotsCopyChannelsAndKeepValueEquality() {
        val input = MutableList(8) { 1500 }
        val state = RcCommandState(status = RcLinkStatus.Connected, channels = input, packetId = 1u)
        val identical = state.copy()
        val hash = state.hashCode()
        input[0] = 2000
        val exported = state.channels
        if (exported is MutableList<Int>) exported[1] = 1000

        assertEquals(List(8) { 1500 }, state.channels)
        assertEquals(identical, state)
        assertEquals(hash, state.hashCode())
    }

    @Test
    fun firstPacketConnectsAndPublishesItsChannelsAndIdentity() {
        val tracker = ReceiverTracker()
        val packet = packet(id = 7u)
        assertEquals(RcCommandState(), tracker.state)

        assertTrue(tracker.accept(packet, PEER, 0))

        assertEquals(RcLinkStatus.Connected, tracker.state.status)
        assertEquals(packet.channels, tracker.state.channels)
        assertEquals(packet.switches, tracker.state.switches)
        assertEquals(packet.packetId, tracker.state.packetId)
        assertEquals(packet.sessionId, tracker.state.sessionId)
        assertEquals(PEER, tracker.state.peerHost)
    }

    @Test
    fun duplicatesReorderedAndHalfRangePacketsDoNotRefreshWatchdog() {
        val tracker = ReceiverTracker()
        assertTrue(tracker.accept(packet(id = 20u), PEER, 0))

        for (id in listOf(20u, 19u, 0x8000_0014u)) {
            assertFalse(tracker.accept(packet(id = id), PEER, 450))
        }
        assertFalse(tracker.checkTimeout(500))
        assertTrue(tracker.checkTimeout(501))
        assertEquals(RcLinkStatus.Failsafe, tracker.state.status)
    }

    @Test
    fun sequenceWrapIsAcceptedButOldPreWrapPacketsAreRejected() {
        val tracker = ReceiverTracker()
        for ((index, id) in listOf(UInt.MAX_VALUE - 1u, UInt.MAX_VALUE, 0u, 1u).withIndex()) {
            assertTrue(tracker.accept(packet(id = id), PEER, index.toLong()))
        }

        assertFalse(tracker.accept(packet(id = UInt.MAX_VALUE), PEER, 4))
        assertEquals(1u, tracker.state.packetId)
    }

    @Test
    fun liveConnectionPinsBothEndpointAndSession() {
        val tracker = ReceiverTracker()
        assertTrue(tracker.accept(packet(), PEER, 0))

        assertFalse(tracker.accept(packet(id = 2u), OTHER_PEER, 100))
        assertFalse(tracker.accept(packet(session = 2uL), PEER, 200))
        assertFalse(tracker.accept(packet(session = 2uL), OTHER_PEER, 500))
        assertEquals(PEER, tracker.state.peerHost)
        assertEquals(1uL, tracker.state.sessionId)
        assertTrue(tracker.checkTimeout(501))
    }

    @Test
    fun timeoutIsStrictAndDiscardsCommandsWhileRetainingDiagnostics() {
        val tracker = ReceiverTracker()
        assertTrue(tracker.accept(packet(), PEER, 1000))

        assertFalse(tracker.checkTimeout(1500))
        assertEquals(RcLinkStatus.Connected, tracker.state.status)
        assertTrue(tracker.checkTimeout(1501))
        assertFalse(tracker.checkTimeout(2000))
        assertEquals(RcLinkStatus.Failsafe, tracker.state.status)
        assertTrue(tracker.state.channels.isEmpty())
        assertEquals(0, tracker.state.switches)
        assertEquals(1u, tracker.state.packetId)
        assertEquals(PEER, tracker.state.peerHost)
        assertEquals(1uL, tracker.state.sessionId)
    }

    @Test
    fun sameSessionNeedsNewerSequenceEvenAfterTimeoutOrEndpointChange() {
        val tracker = ReceiverTracker()
        assertTrue(tracker.accept(packet(id = 50u), PEER, 0))

        assertFalse(tracker.accept(packet(id = 50u), PEER, 501))
        assertFalse(tracker.accept(packet(id = 49u), OTHER_PEER, 502))
        assertEquals(RcLinkStatus.Failsafe, tracker.state.status)
        assertTrue(tracker.accept(packet(id = 51u), OTHER_PEER, 503))
        assertEquals(OTHER_PEER, tracker.state.peerHost)
        assertFalse(tracker.accept(packet(id = 52u), PEER, 504))
    }

    @Test
    fun restartRequiresTimeoutAndRetiredSessionsCannotTakeOverAgain() {
        val tracker = ReceiverTracker()
        assertTrue(tracker.accept(packet(session = 1uL, id = 100u), PEER, 0))
        assertFalse(tracker.accept(packet(session = 2uL, id = 0u), PEER, 500))
        assertTrue(tracker.accept(packet(session = 2uL, id = 0u), PEER, 501))

        assertFalse(tracker.accept(packet(session = 1uL, id = 101u), PEER, 1002))
        assertFalse(tracker.accept(packet(session = 1uL, id = 102u), OTHER_PEER, 1003))
        assertTrue(tracker.accept(packet(session = 3uL, id = 0u), OTHER_PEER, 1004))
        assertFalse(tracker.accept(packet(session = 2uL, id = 1u), PEER, 1505))
        assertFalse(tracker.accept(packet(session = 1uL, id = 103u), PEER, 1506))
    }

    @Test
    fun corruptDatagramsAndInvalidSourceDoNotKeepTheLinkAlive() {
        val tracker = ReceiverTracker()
        assertTrue(tracker.accept(packet(), PEER, 0))
        val corrupted = RcPacketCodec.encode(packet(id = 2u))
        corrupted[20] = (corrupted[20].toInt() xor 1).toByte()

        RcPacketCodec.decode(corrupted)?.let { tracker.accept(it, PEER, 450) }
        assertFalse(tracker.accept(packet(id = 2u), "", 450))

        assertTrue(tracker.checkTimeout(501))
    }

    @Test
    fun transportFailureImmediatelyDiscardsCommands() {
        val tracker = ReceiverTracker()
        assertFalse(tracker.failSafe())
        assertTrue(tracker.accept(packet(), PEER, 0))

        assertTrue(tracker.failSafe())
        assertFalse(tracker.failSafe())
        assertEquals(RcLinkStatus.Failsafe, tracker.state.status)
        assertTrue(tracker.state.channels.isEmpty())
        assertEquals(0, tracker.state.switches)
        assertFalse(tracker.accept(packet(), PEER, 1))
        assertTrue(tracker.accept(packet(id = 2u), PEER, 2))
    }

    @Test
    fun explicitResetClearsConnectionAndSessionHistory() {
        val tracker = ReceiverTracker()
        assertTrue(tracker.accept(packet(session = 1uL), PEER, 0))
        assertTrue(tracker.accept(packet(session = 2uL), PEER, 501))

        tracker.reset()

        assertEquals(RcCommandState(), tracker.state)
        assertFalse(tracker.checkTimeout(2000))
        assertTrue(tracker.accept(packet(session = 1uL), OTHER_PEER, 2001))
    }

    private fun packet(session: ULong = 1uL, id: UInt = 1u): RcPacket =
        RcPacket(session, id, listOf(1500, 1500, 1000, 1500, 1500, 1500, 1500, 1500), 0x8000_0001u.toInt())

    private companion object {
        const val PEER = "192.0.2.1:4000"
        const val OTHER_PEER = "192.0.2.1:4001"
    }
}
