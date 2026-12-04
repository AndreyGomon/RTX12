package io.github.andreygomon.rtx12.udp

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.yield
import kotlin.text.CharacterCodingException

data class AppPeer(val host: String, val name: String, val commandPort: Int, val lastSeenMs: Long)

/** Discovery and advertisement each run once; cancellation and close release their sockets. */
class PeerDiscovery(
    private val discoveryPort: Int = 9999,
    private val clock: () -> Long = ::monotonicTimeMs,
    private val broadcastAddresses: () -> List<String> = ::platformBroadcastAddresses,
    private val lease: NetworkLease = NoopNetworkLease,
    private val transportFactory: UdpTransportFactory = ::bindUdp,
    private val peerTimeoutMs: Long = 3500,
    private val advertisementIntervalMs: Long = 1000,
) {
    private val mutablePeers = MutableStateFlow<List<AppPeer>>(emptyList())
    val peers: StateFlow<List<AppPeer>> = mutablePeers.asStateFlow()
    private val mutableError = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = mutableError.asStateFlow()
    private val closed = MutableStateFlow(false)
    private val discoveryStarted = MutableStateFlow(false)
    private val advertisementStarted = MutableStateFlow(false)
    private val discoveryJob = MutableStateFlow<Job?>(null)
    private val advertisementJob = MutableStateFlow<Job?>(null)

    init {
        require(discoveryPort in 0..65535)
        require(peerTimeoutMs > 0)
        require(advertisementIntervalMs > 0)
    }

    suspend fun runDiscovery() {
        check(discoveryStarted.compareAndSet(false, true)) { "Discovery can only run once" }
        var transport: UdpTransport? = null
        var leaseAttempted = false
        try {
            coroutineScope {
                discoveryJob.value = currentCoroutineContext().job
                if (closed.value) return@coroutineScope
                leaseAttempted = true
                lease.acquire()
                transport = transportFactory(discoveryPort, false)
                val socket = transport!!
                val knownPeers = mutableMapOf<Pair<String, Int>, AppPeer>()
                val mutex = Mutex()
                launch {
                    while (isActive) {
                        delay(minOf(250L, peerTimeoutMs))
                        mutex.withLock {
                            val now = clock()
                            knownPeers.entries.removeAll { now - it.value.lastSeenMs > peerTimeoutMs }
                            publishPeers(knownPeers.values)
                        }
                    }
                }
                while (isActive) {
                    val datagram = socket.receive()
                    val advertisement = AdvertisementCodec.decode(datagram.bytes)
                    if (advertisement != null && datagram.host.isNotBlank()) {
                        mutex.withLock {
                            knownPeers[datagram.host to advertisement.commandPort] = AppPeer(
                                datagram.host,
                                advertisement.name,
                                advertisement.commandPort,
                                clock(),
                            )
                            publishPeers(knownPeers.values)
                        }
                    }
                    yield() // A stream of invalid datagrams must not starve expiry.
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            if (!closed.value) mutableError.value = failure.networkMessage("Не удалось запустить поиск приёмников")
        } finally {
            try {
                transport?.closeAndJoin()
            } catch (failure: Exception) {
                if (!closed.value) appendCleanupError(failure, "Ошибка закрытия поиска")
            } finally {
                try {
                    if (leaseAttempted) lease.release()
                } catch (failure: Exception) {
                    if (!closed.value) appendCleanupError(failure, "Ошибка освобождения Wi-Fi")
                } finally {
                    mutablePeers.value = emptyList()
                    discoveryJob.value = null
                    if (closed.value) mutableError.value = null
                }
            }
        }
    }

    /** A failed destination does not prevent attempts on the remaining network interfaces. */
    suspend fun runAdvertisement(name: String, commandPort: Int) {
        check(advertisementStarted.compareAndSet(false, true)) { "Advertisement can only run once" }
        var transport: UdpTransport? = null
        try {
            coroutineScope {
                advertisementJob.value = currentCoroutineContext().job
                if (closed.value) return@coroutineScope
                val payload = AdvertisementCodec.encode(name, commandPort)
                transport = transportFactory(0, true)
                val socket = transport!!
                while (isActive) {
                    val failures = mutableListOf<String>()
                    val destinations = try {
                        (listOf("255.255.255.255") + broadcastAddresses()).filter(String::isNotBlank).distinct()
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (failure: Exception) {
                        failures.add(failure.networkMessage("Не удалось получить адреса интерфейсов"))
                        listOf("255.255.255.255")
                    }
                    for (destination in destinations) {
                        try {
                            socket.send(payload, destination, discoveryPort)
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (failure: Exception) {
                            failures.add(failure.networkMessage("Объявление через $destination не отправлено"))
                        }
                    }
                    mutableError.value = failures.takeIf { it.isNotEmpty() }?.joinToString("; ")
                    delay(advertisementIntervalMs)
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            if (!closed.value) mutableError.value = failure.networkMessage("Не удалось объявить приёмник")
            throw failure
        } finally {
            try {
                transport?.closeAndJoin()
            } catch (failure: Exception) {
                if (!closed.value) appendCleanupError(failure, "Ошибка закрытия объявлений")
            } finally {
                advertisementJob.value = null
                if (closed.value) mutableError.value = null
            }
        }
    }

    fun close() {
        if (!closed.compareAndSet(false, true)) return
        discoveryJob.value?.cancel()
        advertisementJob.value?.cancel()
        mutablePeers.value = emptyList()
        mutableError.value = null
    }

    private fun publishPeers(peers: Collection<AppPeer>) {
        if (closed.value) return
        mutablePeers.value = peers.sortedWith(compareBy<AppPeer> { it.name }.thenBy { it.host }.thenBy { it.commandPort })
    }

    private fun appendCleanupError(failure: Exception, context: String) {
        mutableError.value = listOfNotNull(mutableError.value, failure.networkMessage(context)).joinToString("; ")
    }
}

internal data class PeerAdvertisement(val name: String, val commandPort: Int)

/** Discovery labels are bounded UTF-8 text; packet control data uses RcPacketCodec separately. */
internal object AdvertisementCodec {
    private const val MAGIC = "TX12_BRIDGE_V1"
    private const val MAX_BYTES = 256

    fun encode(name: String, commandPort: Int): ByteArray {
        require(commandPort in 1..65535) { "Invalid advertised command port" }
        require(validName(name)) { "Device name must not be blank or contain '|' or control characters" }
        return "$MAGIC|$name|$commandPort".encodeToByteArray(throwOnInvalidSequence = true).also {
            require(it.size <= MAX_BYTES) { "Discovery advertisement exceeds $MAX_BYTES bytes" }
        }
    }

    fun decode(bytes: ByteArray): PeerAdvertisement? {
        if (bytes.isEmpty() || bytes.size > MAX_BYTES) return null
        val text = try {
            bytes.decodeToString(throwOnInvalidSequence = true)
        } catch (_: CharacterCodingException) {
            return null
        }
        val parts = text.split('|', limit = 4)
        if (parts.size != 3 || parts[0] != MAGIC || !validName(parts[1])) return null
        if (parts[2].isEmpty() || parts[2].any { it !in '0'..'9' }) return null
        val port = parts[2].toIntOrNull()?.takeIf { it in 1..65535 } ?: return null
        return PeerAdvertisement(parts[1], port)
    }

    private fun validName(name: String): Boolean = name.isNotBlank() &&
        name.none { it == '|' || it.code < 0x20 || it.code in 0x7f..0x9f }
}

internal fun Throwable.networkMessage(context: String): String = "$context: ${message ?: this::class.simpleName}"
