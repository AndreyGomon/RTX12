package io.github.andreygomon.rtx12.udp

import io.github.andreygomon.rtx12.model.JoystickState
import io.github.andreygomon.rtx12.model.JoystickStatus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.job
import kotlin.random.Random

enum class TransmitterStatus { Stopped, WaitingForPeer, WaitingForController, WaitingForThrottle, Sending, Error }

data class TransmitterState(
    val status: TransmitterStatus = TransmitterStatus.Stopped,
    val sentPackets: Long = 0,
    val errorMessage: String? = null,
)

data class TransmitterSettings(
    val enabled: Boolean = false,
    val peer: AppPeer? = null,
    val mapping: RcMapping = RcMapping.AETR,
    /** Invalidates a pending send even when settings change away and back between ticks. */
    internal val revision: Long = 0,
)

/**
 * Runs until cancelled/closed, sending the latest atomic HID snapshot every 20 ms.
 * Callers may update settings from any thread. A successful send is not a receiver ACK.
 */
class UdpTransmitter(
    private val input: StateFlow<JoystickState>,
    private val peers: StateFlow<List<AppPeer>>,
    private val clock: () -> Long = ::monotonicTimeMs,
    private val transportFactory: UdpTransportFactory = ::bindUdp,
) {
    private val mutableSettings = MutableStateFlow(TransmitterSettings())
    val settings = mutableSettings.asStateFlow()
    private val mutableState = MutableStateFlow(TransmitterState())
    val state = mutableState.asStateFlow()
    private sealed interface Lifecycle {
        data object Idle : Lifecycle
        data object Closed : Lifecycle
        class Running(val job: Job) : Lifecycle
    }
    private val lifecycle = MutableStateFlow<Lifecycle>(Lifecycle.Idle)

    fun selectPeer(peer: AppPeer?) = mutableSettings.update {
        if (it.peer?.host == peer?.host && it.peer?.commandPort == peer?.commandPort) it
        else it.copy(peer = peer, revision = it.revision + 1)
    }

    fun setMapping(mapping: RcMapping) = mutableSettings.update {
        if (it.mapping == mapping) it else it.copy(mapping = mapping, revision = it.revision + 1)
    }

    fun setEnabled(enabled: Boolean) = mutableSettings.update {
        if (it.enabled == enabled) it else it.copy(enabled = enabled, revision = it.revision + 1)
    }

    suspend fun run(): Unit = coroutineScope {
        val running = Lifecycle.Running(coroutineContext.job)
        check(lifecycle.compareAndSet(Lifecycle.Idle, running)) { "Transmitter is already running or closed" }
        var transport: UdpTransport? = null
        val gate = TransmitterGate()
        val sessionId = Random.nextLong().toULong()
        var packetId = 0u
        var revision = -1L
        var nextTick = clock()
        var retryAt = 0L
        mutableState.value = TransmitterState()
        try {
            while (currentCoroutineContext().isActive) {
                delay((nextTick - clock()).coerceAtLeast(0))
                val now = clock()
                // Skip missed deadlines; never burst old control packets to catch up.
                nextTick = now + 20
                val config = settings.value
                if (config.revision != revision) {
                    gate.reset()
                    revision = config.revision
                }
                if (!config.enabled) {
                    gate.reset()
                    publish(TransmitterStatus.Stopped)
                    continue
                }
                val peer = currentPeer(config.peer, now)
                if (peer == null) {
                    gate.reset()
                    publish(TransmitterStatus.WaitingForPeer)
                    continue
                }
                val snapshot = input.value
                if (snapshot.status != JoystickStatus.Connected || snapshot.sampleTimeMs == null || snapshot.sampleCount == 0L) {
                    gate.reset()
                    publish(TransmitterStatus.WaitingForController)
                    continue
                }
                // A low sample observed only during error backoff must not unlock a later retry.
                if (now < retryAt) continue
                if (gate.update(snapshot, config.mapping) == null) {
                    publish(TransmitterStatus.WaitingForThrottle)
                    continue
                }
                try {
                    val socket = transport ?: transportFactory(0, false).also { transport = it }
                    currentCoroutineContext().ensureActive()
                    // Binding may suspend. Recheck connection and configuration before sending.
                    val latest = input.value
                    if (settings.value.revision != revision || latest.connectionId != snapshot.connectionId ||
                        latest.status != JoystickStatus.Connected || currentPeer(config.peer, clock()) == null
                    ) {
                        gate.reset()
                        continue
                    }
                    val latestChannels = gate.update(latest, config.mapping) ?: continue
                    val packet = RcPacket(sessionId, packetId++, latestChannels, packSwitches(latest.channels))
                    currentCoroutineContext().ensureActive()
                    socket.send(RcPacketCodec.encode(packet), peer.host, peer.commandPort)
                    mutableState.value = TransmitterState(TransmitterStatus.Sending, state.value.sentPackets + 1)
                    if (clock() >= nextTick) nextTick = clock() + 20
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    val cleanupError = closeTransport(transport)
                    transport = null
                    gate.reset()
                    retryAt = clock() + 1_000
                    publish(TransmitterStatus.Error, listOfNotNull(failure.message ?: "UDP send failed", cleanupError).joinToString("; "))
                }
            }
        } finally {
            var cleanupError: String? = null
            try {
                cleanupError = closeTransport(transport)
            } finally {
                gate.reset()
                publish(TransmitterStatus.Stopped, cleanupError)
                lifecycle.compareAndSet(running, Lifecycle.Idle)
            }
        }
    }

    fun close() {
        val previous = lifecycle.getAndUpdate { Lifecycle.Closed }
        (previous as? Lifecycle.Running)?.job?.cancel()
    }

    private fun currentPeer(selected: AppPeer?, now: Long): AppPeer? =
        selected?.let { peer ->
            peers.value.firstOrNull {
                it.host == peer.host && it.commandPort == peer.commandPort && now - it.lastSeenMs in 0L..3_500L
            }
        }

    private fun publish(status: TransmitterStatus, error: String? = null) {
        mutableState.value = state.value.copy(status = status, errorMessage = error)
    }

    private suspend fun closeTransport(transport: UdpTransport?): String? = try {
        transport?.closeAndJoin()
        null
    } catch (failure: Exception) {
        failure.message ?: "Failed to close UDP transport"
    }
}
