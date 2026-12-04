package io.github.andreygomon.rtx12.udp

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.isActive
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.yield

/** Receives application RC commands; it does not forward data to a flight controller. */
class UdpReceiver(
    private val commandPort: Int = 14550,
    private val name: String = platformDeviceName(),
    private val clock: () -> Long = ::monotonicTimeMs,
    private val lease: NetworkLease = NoopNetworkLease,
    private val transportFactory: UdpTransportFactory = ::bindUdp,
    private val broadcastAddresses: () -> List<String> = ::platformBroadcastAddresses,
    private val discoveryPort: Int = 9999,
    private val advertise: Boolean = true,
    private val timeoutMs: Long = 500,
) {
    private val tracker = ReceiverTracker(timeoutMs)
    private val mutableState = MutableStateFlow(tracker.state)
    val state: StateFlow<RcCommandState> = mutableState.asStateFlow()
    private val mutableError = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = mutableError.asStateFlow()
    private val mutableLocalPort = MutableStateFlow<Int?>(null)
    val localPort: StateFlow<Int?> = mutableLocalPort.asStateFlow()
    private val closed = MutableStateFlow(false)
    private val started = MutableStateFlow(false)
    private val runJob = MutableStateFlow<Job?>(null)

    init {
        require(commandPort in 0..65535)
        require(timeoutMs > 0)
    }

    suspend fun run() {
        check(started.compareAndSet(false, true)) { "Receiver can only run once" }
        var transport: UdpTransport? = null
        var leaseAttempted = false
        var failed = false
        try {
            coroutineScope {
                runJob.value = currentCoroutineContext().job
                if (closed.value) return@coroutineScope
                leaseAttempted = true
                lease.acquire()
                transport = transportFactory(commandPort, false)
                val socket = transport!!
                mutableLocalPort.value = socket.localPort
                val mutex = Mutex()
                if (advertise) {
                    launch {
                        val advertisement = PeerDiscovery(
                            discoveryPort = discoveryPort,
                            clock = clock,
                            broadcastAddresses = broadcastAddresses,
                            transportFactory = transportFactory,
                        )
                        coroutineScope {
                            launch { advertisement.error.collect { mutableError.value = it } }
                            advertisement.runAdvertisement(name, socket.localPort)
                        }
                    }
                }
                launch {
                    while (isActive) {
                        delay(minOf(50L, timeoutMs))
                        mutex.withLock {
                            tracker.checkTimeout(clock())
                            mutableState.value = tracker.state
                        }
                    }
                }
                launch {
                    while (isActive) {
                        val datagram = socket.receive()
                        val packet = RcPacketCodec.decode(datagram.bytes)
                        if (packet != null) {
                            mutex.withLock {
                                tracker.accept(packet, "${datagram.host}:${datagram.port}", clock())
                                mutableState.value = tracker.state
                            }
                        }
                        yield() // Invalid traffic must not postpone the independent failsafe timer.
                    }
                }
                awaitCancellation()
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            if (!closed.value) {
                failed = true
                mutableError.value = failure.networkMessage("UDP-приёмник остановлен")
                tracker.failSafe()
                mutableState.value = tracker.state
            }
        } finally {
            try {
                transport?.closeAndJoin()
            } catch (failure: Exception) {
                if (!closed.value) appendCleanupError(failure, "Ошибка закрытия UDP")
            } finally {
                try {
                    if (leaseAttempted) lease.release()
                } catch (failure: Exception) {
                    if (!closed.value) appendCleanupError(failure, "Ошибка освобождения Wi-Fi")
                } finally {
                    mutableLocalPort.value = null
                    runJob.value = null
                    if (!failed || closed.value) {
                        tracker.reset()
                        mutableState.value = tracker.state
                    }
                    if (closed.value) mutableError.value = null
                }
            }
        }
    }

    fun close() {
        if (!closed.compareAndSet(false, true)) return
        runJob.value?.cancel()
        mutableError.value = null
        if (runJob.value == null) {
            // No tracker mutation on a foreign caller thread. The receiver is terminal.
            mutableState.value = RcCommandState()
        }
    }

    private fun appendCleanupError(failure: Exception, context: String) {
        mutableError.value = listOfNotNull(mutableError.value, failure.networkMessage(context)).joinToString("; ")
    }
}
