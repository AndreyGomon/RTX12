package io.github.andreygomon.rtx12.udp

import io.github.andreygomon.rtx12.model.JoystickDevice
import io.github.andreygomon.rtx12.model.JoystickState
import io.github.andreygomon.rtx12.model.JoystickStatus
import io.github.andreygomon.rtx12.model.RcChannels
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class UdpTransmitterTest {
    @Test
    fun unchangedInputIsSentAtFiftyHertzWithIncreasingPacketIds() = runTest {
        val fixture = Fixture(this)
        val running = launch { fixture.transmitter.run() }
        try {
            runCurrent()
            advanceTimeBy(1_000)
            assertEquals(50, fixture.sent.size)
            assertEquals((0L until 1_000L step 20).toList(), fixture.sent.map { it.timeMs })
            assertEquals((0u until 50u).toList(), fixture.sent.map { it.packet.packetId })
            assertEquals(1, fixture.sent.map { it.packet.sessionId }.distinct().size)
            assertTrue(fixture.sent.all { it.packet.channels[2] == 1000 })
            assertEquals(50L, fixture.transmitter.state.value.sentPackets)
            assertEquals(1L, fixture.input.value.sampleCount)
        } finally {
            fixture.transmitter.close()
            running.cancelAndJoin()
        }
        assertEquals(1, fixture.transports.single().closeCount)
    }

    @Test
    fun initialHighThrottleAndAReconnectedGenerationNeedALowFrame() = runTest {
        val fixture = Fixture(this).apply { input.value = frame(1f) }
        val running = launch { fixture.transmitter.run() }
        try {
            runCurrent()
            assertTrue(fixture.sent.isEmpty())
            assertEquals(TransmitterStatus.WaitingForThrottle, fixture.transmitter.state.value.status)
            fixture.input.value = frame(-1f, count = 2)
            advanceTimeBy(20); runCurrent()
            assertEquals(1000, fixture.sent.last().packet.channels[2])
            fixture.input.value = frame(1f, count = 3)
            advanceTimeBy(20); runCurrent()
            assertEquals(2000, fixture.sent.last().packet.channels[2])

            // A StateFlow observer may never see a transient Disconnected value.
            fixture.input.value = frame(1f, connection = 2)
            val previousCount = fixture.sent.size
            advanceTimeBy(40); runCurrent()
            assertEquals(previousCount, fixture.sent.size)
            assertEquals(TransmitterStatus.WaitingForThrottle, fixture.transmitter.state.value.status)
            fixture.input.value = frame(-1f, connection = 2, count = 2)
            advanceTimeBy(20); runCurrent()
            assertEquals(previousCount + 1, fixture.sent.size)
        } finally {
            fixture.transmitter.close()
            running.cancelAndJoin()
        }
    }

    @Test
    fun mappingPeerChangesAndPeerExpiryInvalidateTheGate() = runTest {
        val fixture = Fixture(this)
        val running = launch { fixture.transmitter.run() }
        try {
            runCurrent()
            fixture.input.value = frame(1f, count = 2)
            advanceTimeBy(20); runCurrent()
            val beforeMapping = fixture.sent.size
            fixture.transmitter.setMapping(RcMapping.TAER)
            advanceTimeBy(20); runCurrent()
            assertEquals(beforeMapping, fixture.sent.size)
            fixture.input.value = frame(-1f, count = 3)
            advanceTimeBy(20); runCurrent()
            assertEquals(1000, fixture.sent.last().packet.channels[0])

            val secondPeer = AppPeer("192.0.2.2", "Second receiver", 8888, testScheduler.currentTime)
            fixture.peers.value = listOf(secondPeer)
            fixture.transmitter.selectPeer(secondPeer)
            fixture.input.value = frame(1f, count = 4)
            val beforePeer = fixture.sent.size
            advanceTimeBy(20); runCurrent()
            assertEquals(beforePeer, fixture.sent.size)
            fixture.input.value = frame(-1f, count = 5)
            advanceTimeBy(20); runCurrent()
            assertEquals(secondPeer.host, fixture.sent.last().host)

            advanceTimeBy(3_600); runCurrent()
            assertEquals(TransmitterStatus.WaitingForPeer, fixture.transmitter.state.value.status)
            val beforeExpired = fixture.sent.size
            advanceTimeBy(100); runCurrent()
            assertEquals(beforeExpired, fixture.sent.size)
            fixture.peers.value = listOf(secondPeer.copy(lastSeenMs = testScheduler.currentTime))
            fixture.input.value = frame(1f, count = 6)
            advanceTimeBy(20); runCurrent()
            assertEquals(beforeExpired, fixture.sent.size)
            assertEquals(TransmitterStatus.WaitingForThrottle, fixture.transmitter.state.value.status)
        } finally {
            fixture.transmitter.close()
            running.cancelAndJoin()
        }
    }

    @Test
    fun disablingAndClosingPreventFurtherSendsAndCloseTheSocket() = runTest {
        val fixture = Fixture(this)
        val running = launch { fixture.transmitter.run() }
        try {
            runCurrent()
            fixture.transmitter.setEnabled(false)
            val beforeDisable = fixture.sent.size
            advanceTimeBy(100); runCurrent()
            assertEquals(beforeDisable, fixture.sent.size)
            assertEquals(TransmitterStatus.Stopped, fixture.transmitter.state.value.status)
            fixture.input.value = frame(1f, count = 2)
            fixture.transmitter.setEnabled(true)
            advanceTimeBy(20); runCurrent()
            assertEquals(beforeDisable, fixture.sent.size)
            fixture.input.value = frame(-1f, count = 3)
            advanceTimeBy(20); runCurrent()
            assertEquals(beforeDisable + 1, fixture.sent.size)
    
            fixture.transmitter.close()
            running.join()
            val beforeClose = fixture.sent.size
            advanceTimeBy(100); runCurrent()
            fixture.transmitter.close()
            assertEquals(beforeClose, fixture.sent.size)
            assertEquals(1, fixture.transports.single().closeCount)
            assertEquals(TransmitterStatus.Stopped, fixture.transmitter.state.value.status)
            assertFailsWith<IllegalStateException> { fixture.transmitter.run() }
        } finally {
            fixture.transmitter.close()
            running.cancelAndJoin()
        }
    }

    @Test
    fun cancellationClosesResourcesAndAllowsANewRunEvenIfCloseThrows() = runTest {
        val fixture = Fixture(this).apply { throwOnClose = true }
        val firstRun = launch { fixture.transmitter.run() }
        runCurrent()
        firstRun.cancelAndJoin()
        assertEquals(1, fixture.transports.single().closeCount)
        assertEquals(TransmitterStatus.Stopped, fixture.transmitter.state.value.status)
        assertTrue(fixture.transmitter.state.value.errorMessage.orEmpty().contains("close failed"))

        fixture.throwOnClose = false
        val secondRun = launch { fixture.transmitter.run() }
        try {
            runCurrent()
            assertEquals(2, fixture.transports.size)
            assertEquals(0u, fixture.sent.last().packet.packetId)
            assertEquals(TransmitterStatus.Sending, fixture.transmitter.state.value.status)
        } finally {
            fixture.transmitter.close()
            secondRun.cancelAndJoin()
        }
        assertTrue(fixture.transports.all { it.closeCount == 1 })
    }

    @Test
    fun suspendedBindRechecksDisabledSettingsAndNewControllerGenerations() = runTest {
        for (changeConnection in listOf(false, true)) {
            val fixture = Fixture(this)
            val bindStarted = CompletableDeferred<Unit>()
            val releaseBind = CompletableDeferred<Unit>()
            fixture.beforeBind = {
                bindStarted.complete(Unit)
                releaseBind.await()
            }
            val running = launch { fixture.transmitter.run() }
            try {
                runCurrent()
                assertTrue(bindStarted.isCompleted)
                if (changeConnection) fixture.input.value = frame(1f, connection = 2)
                else fixture.transmitter.setEnabled(false)
                releaseBind.complete(Unit)
                runCurrent()
                assertTrue(fixture.sent.isEmpty())
                advanceTimeBy(20); runCurrent()
                assertTrue(fixture.sent.isEmpty())
                assertEquals(
                    if (changeConnection) TransmitterStatus.WaitingForThrottle else TransmitterStatus.Stopped,
                    fixture.transmitter.state.value.status,
                )
            } finally {
                fixture.transmitter.close()
                running.cancelAndJoin()
            }
            assertEquals(1, fixture.transports.single().closeCount)
        }
    }

    @Test
    fun sendFailureAndThrowingCleanupRebindOnlyAfterRetryAndLowThrottle() = runTest {
        val fixture = Fixture(this).apply { throwOnSend = true; throwOnClose = true }
        val running = launch { fixture.transmitter.run() }
        try {
            runCurrent()
            assertEquals(TransmitterStatus.Error, fixture.transmitter.state.value.status)
            assertTrue(fixture.transmitter.state.value.errorMessage.orEmpty().contains("send failed"))
            assertEquals(1, fixture.transports.single().closeCount)
            fixture.throwOnSend = false
            fixture.throwOnClose = false
            advanceTimeBy(900); runCurrent()
            assertTrue(fixture.sent.isEmpty())
            assertEquals(1, fixture.transports.size)
            fixture.input.value = frame(1f, count = 2)
            advanceTimeBy(100); runCurrent()
            assertTrue(fixture.sent.isEmpty())
            assertEquals(TransmitterStatus.WaitingForThrottle, fixture.transmitter.state.value.status)
            fixture.input.value = frame(-1f, count = 3)
            advanceTimeBy(20); runCurrent()
            assertEquals(2, fixture.transports.size)
            assertEquals(1, fixture.sent.size)
            assertEquals(1000, fixture.sent.single().packet.channels[2])
        } finally {
            fixture.transmitter.close()
            running.cancelAndJoin()
        }
        assertTrue(fixture.transports.all { it.closeCount == 1 })
    }

    @Test
    fun slowSendSkipsMissedDeadlinesWithoutACatchupBurst() = runTest {
        val fixture = Fixture(this).apply { sendDelayMs = 65 }
        val running = launch { fixture.transmitter.run() }
        try {
            runCurrent()
            advanceTimeBy(200); runCurrent()
            assertEquals(listOf(0L, 85L, 170L), fixture.attemptTimes)
            assertEquals(listOf(65L, 150L), fixture.sent.map { it.timeMs })
        } finally {
            fixture.transmitter.close()
            running.cancelAndJoin()
        }
        assertEquals(1, fixture.transports.single().closeCount)
    }

    private class Fixture(private val scope: TestScope) {
        val input = MutableStateFlow(frame(-1f))
        val firstPeer = AppPeer("192.0.2.1", "Receiver", 8888, scope.testScheduler.currentTime)
        val peers = MutableStateFlow(listOf(firstPeer))
        val transports = mutableListOf<FakeTransport>()
        val sent = mutableListOf<Sent>()
        val attemptTimes = mutableListOf<Long>()
        var beforeBind: suspend () -> Unit = {}
        var throwOnSend = false
        var throwOnClose = false
        var sendDelayMs = 0L
        val transmitter = UdpTransmitter(
            input,
            peers,
            clock = { scope.testScheduler.currentTime },
            transportFactory = { port, broadcast ->
                assertEquals(0, port)
                assertFalse(broadcast)
                beforeBind()
                FakeTransport(this, scope, throwOnSend, throwOnClose, sendDelayMs).also { transports += it }
            },
        ).apply {
            selectPeer(firstPeer)
            setEnabled(true)
        }
    }

    private class FakeTransport(
        private val fixture: Fixture,
        private val scope: TestScope,
        private val throwOnSend: Boolean,
        private val throwOnClose: Boolean,
        private val sendDelayMs: Long,
    ) : UdpTransport {
        override val localPort = 12345
        var closeCount = 0
        private var closed = false

        override suspend fun send(bytes: ByteArray, host: String, port: Int) {
            check(!closed)
            fixture.attemptTimes += scope.testScheduler.currentTime
            delay(sendDelayMs)
            if (throwOnSend) error("send failed")
            val packet = RcPacketCodec.decode(bytes) ?: error("Invalid outgoing packet")
            fixture.sent += Sent(scope.testScheduler.currentTime, packet, host, port)
        }

        override suspend fun receive(): UdpDatagram = awaitCancellation()

        override fun close() {
            if (closed) return
            closed = true
            closeCount++
            if (throwOnClose) error("close failed")
        }
    }

    private data class Sent(val timeMs: Long, val packet: RcPacket, val host: String, val port: Int)

    private companion object {
        fun frame(throttle: Float, connection: Long = 1, count: Long = 1) = JoystickState(
            status = JoystickStatus.Connected,
            device = JoystickDevice("fake:1", "TX12"),
            channels = RcChannels(floatArrayOf(0f, 0f, throttle, 0f)),
            sampleTimeMs = 42,
            sampleCount = count,
            connectionId = connection,
        )
    }
}
