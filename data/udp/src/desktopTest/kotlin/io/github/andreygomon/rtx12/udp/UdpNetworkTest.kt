@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package io.github.andreygomon.rtx12.udp

import io.github.andreygomon.rtx12.model.JoystickDevice
import io.github.andreygomon.rtx12.model.JoystickState
import io.github.andreygomon.rtx12.model.JoystickStatus
import io.github.andreygomon.rtx12.model.RcChannels
import java.io.IOException
import java.util.concurrent.atomic.AtomicLong
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withContext

class UdpNetworkTest {
    @Test
    fun realSocketsExchangeOnlyLoopbackDatagramsAndClosePendingReceive() = runBlocking {
        val first = bindUdp()
        val second = bindUdp()
        try {
            assertTrue(first.localPort > 0)
            assertTrue(second.localPort > 0)
            first.send(byteArrayOf(1, 2, 3), "127.0.0.1", second.localPort)
            val received = withTimeout(2_000) { second.receive() }
            assertContentEquals(byteArrayOf(1, 2, 3), received.bytes)
            assertEquals("127.0.0.1", received.host)
            assertEquals(first.localPort, received.port)
            second.send(byteArrayOf(4), "127.0.0.1", first.localPort)
            assertContentEquals(byteArrayOf(4), withTimeout(2_000) { first.receive() }.bytes)

            val pending = async { runCatching { second.receive() } }
            delay(20)
            second.close()
            assertTrue(withTimeout(2_000) { pending.await() }.isFailure)
            second.closeAndJoin()
        } finally {
            first.closeAndJoin()
            second.closeAndJoin()
        }
    }

    @Test
    fun failedBindDoesNotPreventPortReuseAfterTheOwnerCloses() = runBlocking {
        repeat(10) {
            val original = bindUdp()
            val port = original.localPort
            try {
                assertFailsWith<Exception> { bindUdp(port) }
            } finally {
                original.closeAndJoin()
            }
            // No delay or retry: closeAndJoin must release the actual bound port.
            bindUdp(port).closeAndJoin()
        }
    }

    @Test
    fun loopbackDiscoveryRejectsMalformedBeaconsAndExpiresEachEndpoint() = runBlocking {
        val ready = CompletableDeferred<Int>()
        val now = AtomicLong(100)
        val lease = RecordingLease()
        val discovery = PeerDiscovery(
            discoveryPort = 0,
            clock = now::get,
            lease = lease,
            transportFactory = { port, broadcast ->
                bindUdp(port, broadcast).also { ready.complete(it.localPort) }
            },
            peerTimeoutMs = 100,
        )
        val listener = launch { discovery.runDiscovery() }
        val sender = bindUdp()
        try {
            val port = withTimeout(2_000) { ready.await() }
            for (invalid in listOf(
                "OTHER|Receiver|14550".encodeToByteArray(),
                "TX12_BRIDGE_V1|Receiver|0".encodeToByteArray(),
                "TX12_BRIDGE_V1|Bad\nName|14550".encodeToByteArray(),
                byteArrayOf(0xc3.toByte(), 0x28),
                ByteArray(257) { 'a'.code.toByte() },
            )) sender.send(invalid, "127.0.0.1", port)
            delay(30)
            assertTrue(discovery.peers.value.isEmpty())

            sender.send(AdvertisementCodec.encode("Desktop", 14550), "127.0.0.1", port)
            sender.send(AdvertisementCodec.encode("Phone", 14551), "127.0.0.1", port)
            await { discovery.peers.value.size == 2 }
            assertEquals(setOf(14550, 14551), discovery.peers.value.map { it.commandPort }.toSet())
            assertTrue(discovery.peers.value.all { it.host == "127.0.0.1" })
            now.set(250)
            await { discovery.peers.value.isEmpty() }
            assertNull(discovery.error.value)
        } finally {
            discovery.close()
            listener.cancelAndJoin()
            sender.closeAndJoin()
        }
        assertEquals(1, lease.acquireCount)
        assertEquals(1, lease.releaseCount)
    }

    @Test
    fun loopbackReceiverRejectsCorruptionAndStalePacketsAndFailsSafeWithoutTraffic() = runBlocking {
        val receiver = UdpReceiver(commandPort = 0, advertise = false)
        val running = launch { receiver.run() }
        val sender = bindUdp()
        val foreign = bindUdp()
        try {
            await { receiver.localPort.value != null }
            val port = assertNotNull(receiver.localPort.value)
            val packet = packet(10u)
            val encoded = RcPacketCodec.encode(packet)
            sender.send(encoded.copyOf().also { it[0] = (it[0].toInt() xor 0x40).toByte() }, "127.0.0.1", port)
            delay(20)
            assertEquals(RcLinkStatus.Disconnected, receiver.state.value.status)
            sender.send(encoded, "127.0.0.1", port)
            await { receiver.state.value.packetId == 10u }
            assertEquals(packet.channels, receiver.state.value.channels)

            sender.send(RcPacketCodec.encode(packet(9u)), "127.0.0.1", port)
            foreign.send(RcPacketCodec.encode(packet(11u)), "127.0.0.1", port)
            delay(30)
            assertEquals(10u, receiver.state.value.packetId)
            assertEquals("127.0.0.1:${sender.localPort}", receiver.state.value.peerHost)
            await { receiver.state.value.status == RcLinkStatus.Failsafe }
            assertTrue(receiver.state.value.channels.isEmpty())
            assertEquals(0, receiver.state.value.switches)
            sender.send(RcPacketCodec.encode(packet(11u)), "127.0.0.1", port)
            await { receiver.state.value.packetId == 11u && receiver.state.value.status == RcLinkStatus.Connected }
        } finally {
            receiver.close()
            running.cancelAndJoin()
            sender.closeAndJoin()
            foreign.closeAndJoin()
        }
        assertEquals(RcLinkStatus.Disconnected, receiver.state.value.status)
        assertTrue(receiver.state.value.channels.isEmpty())
        assertNull(receiver.localPort.value)
    }

    @Test
    fun realTransmitterResendsAnUnchangedSnapshotAndReceiverFailsSafeAfterDisconnect() = runBlocking {
        val receiver = UdpReceiver(commandPort = 0, advertise = false)
        val receiving = launch { receiver.run() }
        val input = MutableStateFlow(
            JoystickState(
                status = JoystickStatus.Connected,
                device = JoystickDevice("test:0", "Loopback controller"),
                channels = RcChannels(floatArrayOf(0.25f, -0.5f, -1f, 0f), booleanArrayOf(true)),
                sampleCount = 1,
                sampleTimeMs = monotonicTimeMs(),
            ),
        )
        val peers = MutableStateFlow<List<AppPeer>>(emptyList())
        val transmitter = UdpTransmitter(input, peers)
        var sending: kotlinx.coroutines.Job? = null
        try {
            await { receiver.localPort.value != null }
            val peer = AppPeer("127.0.0.1", "Loopback receiver", assertNotNull(receiver.localPort.value), monotonicTimeMs())
            peers.value = listOf(peer)
            transmitter.selectPeer(peer)
            transmitter.setEnabled(true)
            sending = launch { transmitter.run() }
            await { receiver.state.value.status == RcLinkStatus.Connected }
            val firstId = assertNotNull(receiver.state.value.packetId)
            delay(80)
            val laterId = assertNotNull(receiver.state.value.packetId)
            assertTrue(laterId > firstId, "The unchanged HID snapshot must be transmitted repeatedly")
            assertEquals(listOf(1625, 1250, 1000, 1500, 1500, 1500, 1500, 1500), receiver.state.value.channels)
            assertEquals(1, receiver.state.value.switches)
            assertTrue(transmitter.state.value.sentPackets >= 3)

            input.value = JoystickState()
            await { transmitter.state.value.status == TransmitterStatus.WaitingForController }
            await { receiver.state.value.status == RcLinkStatus.Failsafe }
            assertTrue(receiver.state.value.channels.isEmpty())
            assertEquals(0, receiver.state.value.switches)
        } finally {
            transmitter.close()
            sending?.cancelAndJoin()
            receiver.close()
            receiving.cancelAndJoin()
        }
        assertEquals(TransmitterStatus.Stopped, transmitter.state.value.status)
        assertEquals(RcLinkStatus.Disconnected, receiver.state.value.status)
        assertNull(receiver.localPort.value)
    }

    @Test
    fun advertisementAttemptsEveryInterfaceAndReportsPartialFailure() = runTest {
        val socket = FakeTransport().apply {
            sendFailure = { host -> if (host == "255.255.255.255") IOException("Unreachable") else null }
        }
        val discovery = PeerDiscovery(
            broadcastAddresses = { listOf("192.0.2.255", "198.51.100.255", "192.0.2.255") },
            transportFactory = { _, broadcast -> assertTrue(broadcast); socket },
        )
        val running = launch { discovery.runAdvertisement("Receiver", 14550) }
        runCurrent()
        assertEquals(listOf("255.255.255.255", "192.0.2.255", "198.51.100.255"), socket.sent.map { it.host })
        assertTrue(socket.sent.all { it.bytes.decodeToString() == "TX12_BRIDGE_V1|Receiver|14550" && it.port == 9999 })
        assertNotNull(discovery.error.value)
        socket.sendFailure = { null }
        advanceTimeBy(1000)
        runCurrent()
        assertEquals(6, socket.sent.size)
        assertNull(discovery.error.value)
        discovery.close()
        running.join()
        assertEquals(1, socket.closeCount)
    }

    @Test
    fun receiverDoesNotAdvertiseWhenCommandBindFailsAndAlwaysReleasesItsLease() = runTest {
        val lease = RecordingLease()
        val binds = mutableListOf<Pair<Int, Boolean>>()
        val receiver = UdpReceiver(
            lease = lease,
            transportFactory = { port, broadcast ->
                binds.add(port to broadcast)
                throw IOException("Address already in use")
            },
        )
        receiver.run()
        assertEquals(listOf(14550 to false), binds)
        assertEquals(1, lease.acquireCount)
        assertEquals(1, lease.releaseCount)
        assertNotNull(receiver.error.value)
        assertNull(receiver.localPort.value)
        assertEquals(RcLinkStatus.Disconnected, receiver.state.value.status)
    }

    @Test
    fun receiverCancellationDuringBindReleasesTheLeaseAndNeverAdvertises() = runTest {
        val binding = CompletableDeferred<Unit>()
        val lease = RecordingLease()
        val receiver = UdpReceiver(
            lease = lease,
            transportFactory = { _, broadcast ->
                assertFalse(broadcast)
                binding.complete(Unit)
                awaitCancellation()
            },
        )
        val running = launch { receiver.run() }
        binding.await()
        receiver.close()
        running.join()
        assertEquals(1, lease.releaseCount)
        assertNull(receiver.localPort.value)
        assertNull(receiver.error.value)
    }

    @Test
    fun closeDuringBindClosesALateReturnedSocketAndReleasesDiscoveryLease() = runTest {
        val binding = CompletableDeferred<Unit>()
        val finishBind = CompletableDeferred<Unit>()
        val lease = RecordingLease()
        val socket = FakeTransport()
        val discovery = PeerDiscovery(
            lease = lease,
            transportFactory = { _, _ ->
                withContext(NonCancellable) {
                    binding.complete(Unit)
                    finishBind.await()
                    socket
                }
            },
        )
        val running = launch { discovery.runDiscovery() }
        binding.await()
        discovery.close()
        finishBind.complete(Unit)
        running.join()
        assertEquals(1, socket.closeCount)
        assertEquals(1, lease.releaseCount)
        assertTrue(discovery.peers.value.isEmpty())
        assertNull(discovery.error.value)
    }

    @Test
    fun advertisementBindFailureStopsAndClosesTheCommandListener() = runTest {
        val commands = FakeTransport(14550)
        val receiver = UdpReceiver(
            transportFactory = { _, broadcast ->
                if (broadcast) throw IOException("Advertisement bind failed") else commands
            },
        )
        receiver.run()
        assertEquals(1, commands.closeCount)
        assertNull(receiver.localPort.value)
        assertTrue(assertNotNull(receiver.error.value).contains("Advertisement bind failed"))
        assertEquals(RcLinkStatus.Disconnected, receiver.state.value.status)
    }

    @Test
    fun receiverForwardsAdvertisementErrorsAndClosesBothSockets() = runTest {
        val commands = FakeTransport(14550)
        val advertisements = FakeTransport().apply { sendFailure = { IOException("No broadcast route") } }
        val receiver = UdpReceiver(
            transportFactory = { _, broadcast -> if (broadcast) advertisements else commands },
            broadcastAddresses = { emptyList() },
        )
        val running = launch { receiver.run() }
        runCurrent()
        assertTrue(assertNotNull(receiver.error.value).contains("No broadcast route"))
        advertisements.sendFailure = { null }
        advanceTimeBy(1000)
        runCurrent()
        assertNull(receiver.error.value)
        receiver.close()
        running.join()
        assertEquals(1, commands.closeCount)
        assertEquals(1, advertisements.closeCount)
    }

    @Test
    fun failedCommandSocketCancelsAdvertisementAndClearsActiveControls() = runTest {
        val commands = FakeTransport(14550)
        val advertisements = FakeTransport()
        val receiver = UdpReceiver(
            transportFactory = { _, broadcast -> if (broadcast) advertisements else commands },
            broadcastAddresses = { emptyList() },
        )
        val running = launch { receiver.run() }
        runCurrent()
        commands.incoming.send(UdpDatagram(RcPacketCodec.encode(packet(1u)), "127.0.0.1", 33333))
        runCurrent()
        assertEquals(RcLinkStatus.Connected, receiver.state.value.status)
        commands.incoming.close(IOException("Receive failed"))
        running.join()
        assertEquals(RcLinkStatus.Failsafe, receiver.state.value.status)
        assertTrue(receiver.state.value.channels.isEmpty())
        assertNotNull(receiver.error.value)
        assertEquals(1, commands.closeCount)
        assertEquals(1, advertisements.closeCount)
        receiver.close()
        assertEquals(RcLinkStatus.Disconnected, receiver.state.value.status)
    }

    @Test
    fun closeBeforeRunIsTerminalAndDoesNotAcquireResources() = runTest {
        val lease = RecordingLease()
        var binds = 0
        val receiver = UdpReceiver(lease = lease, transportFactory = { _, _ -> binds++; FakeTransport() })
        receiver.close()
        receiver.run()
        val discovery = PeerDiscovery(lease = lease, transportFactory = { _, _ -> binds++; FakeTransport() })
        discovery.close()
        discovery.runDiscovery()
        discovery.runAdvertisement("Receiver", 14550)
        assertEquals(0, binds)
        assertEquals(0, lease.acquireCount)
        assertEquals(RcLinkStatus.Disconnected, receiver.state.value.status)
    }

    @Test
    fun leaseAcquireFailureStillReleasesPartialResources() = runTest {
        val lease = RecordingLease().apply { acquireFailure = IOException("Wi-Fi lock permission denied") }
        var binds = 0
        val discovery = PeerDiscovery(lease = lease, transportFactory = { _, _ -> binds++; FakeTransport() })
        discovery.runDiscovery()
        assertEquals(0, binds)
        assertEquals(1, lease.releaseCount)
        assertTrue(assertNotNull(discovery.error.value).contains("permission denied"))
    }

    @Test
    fun cleanupFailuresDoNotEscapeOrKeepControlsActive() = runTest {
        val socket = FakeTransport(14550).apply { closeFailure = IOException("Close failed") }
        val lease = RecordingLease().apply { releaseFailure = IOException("Release failed") }
        val receiver = UdpReceiver(
            advertise = false,
            lease = lease,
            transportFactory = { _, _ -> socket },
        )
        val running = launch { receiver.run() }
        runCurrent()
        socket.incoming.send(UdpDatagram(RcPacketCodec.encode(packet(1u)), "127.0.0.1", 33333))
        runCurrent()
        running.cancelAndJoin()
        assertEquals(RcLinkStatus.Disconnected, receiver.state.value.status)
        assertEquals(1, lease.releaseCount)
        assertEquals(1, socket.closeCount)
    }

    private suspend fun await(condition: () -> Boolean) = withTimeout(2_000) {
        while (!condition()) delay(5)
    }

    private fun packet(id: UInt): RcPacket = RcPacket(1uL, id, List(8) { 1000 + it * 100 }, switches = 3)

    private class RecordingLease : NetworkLease {
        var acquireCount = 0
        var releaseCount = 0
        var acquireFailure: Exception? = null
        var releaseFailure: Exception? = null
        override fun acquire() {
            acquireCount++
            acquireFailure?.let { throw it }
        }
        override fun release() {
            releaseCount++
            releaseFailure?.let { throw it }
        }
    }

    private class FakeTransport(override val localPort: Int = 45678) : UdpTransport {
        val incoming = Channel<UdpDatagram>(Channel.UNLIMITED)
        val sent = mutableListOf<UdpDatagram>()
        var sendFailure: (String) -> Exception? = { null }
        var closeFailure: Exception? = null
        var closeCount = 0
        override suspend fun send(bytes: ByteArray, host: String, port: Int) {
            sent.add(UdpDatagram(bytes.copyOf(), host, port))
            sendFailure(host)?.let { throw it }
        }
        override suspend fun receive(): UdpDatagram = incoming.receive()
        override fun close() {
            closeCount++
            incoming.close()
            closeFailure?.let { throw it }
        }
    }
}
