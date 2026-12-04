package io.github.andreygomon.rtx12.udp

import io.ktor.network.selector.SelectorManager
import io.ktor.network.sockets.BoundDatagramSocket
import io.ktor.network.sockets.Datagram
import io.ktor.network.sockets.InetSocketAddress
import io.ktor.network.sockets.aSocket
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CompletableJob
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.withContext
import kotlinx.io.Buffer
import kotlinx.io.readByteArray
import kotlin.time.TimeSource

data class UdpDatagram(val bytes: ByteArray, val host: String, val port: Int)

interface UdpTransport {
    val localPort: Int
    suspend fun send(bytes: ByteArray, host: String, port: Int)
    suspend fun receive(): UdpDatagram
    fun close()

    /** Completes after the underlying socket and its workers have released their resources. */
    suspend fun closeAndJoin() { close() }
}

typealias UdpTransportFactory = suspend (port: Int, broadcast: Boolean) -> UdpTransport

/** Each transport owns its socket and selector, including when bind is cancelled or fails. */
suspend fun bindUdp(port: Int = 0, broadcast: Boolean = false): UdpTransport {
    require(port in 0..65535) { "Invalid UDP port" }
    val selectorLifetime = SupervisorJob()
    val selector = SelectorManager(Dispatchers.IO + selectorLifetime)
    var socket: BoundDatagramSocket? = null
    try {
        socket = aSocket(selector).udp().bind("0.0.0.0", port) {
            this.broadcast = broadcast
        }
        currentCoroutineContext().ensureActive()
        return KtorUdpTransport(socket, selector, selectorLifetime)
    } catch (failure: Throwable) {
        withContext(NonCancellable) {
            try {
                initiateClose(socket, selector, selectorLifetime)
            } finally {
                try {
                    socket?.socketContext?.join()
                } finally {
                    selectorLifetime.join()
                }
            }
        }
        throw failure
    }
}

private class KtorUdpTransport(
    private val socket: BoundDatagramSocket,
    private val selector: SelectorManager,
    private val selectorLifetime: CompletableJob,
) : UdpTransport {
    override val localPort: Int = (socket.localAddress as InetSocketAddress).port
    private val closed = MutableStateFlow(false)

    override suspend fun send(bytes: ByteArray, host: String, port: Int) {
        check(!closed.value) { "UDP transport is closed" }
        require(bytes.isNotEmpty()) { "UDP payload must not be empty" }
        require(port in 1..65535) { "Invalid destination UDP port" }
        // Buffer.write copies the caller's array before the first suspension.
        val packet = Buffer().apply { write(bytes) }
        try {
            socket.send(Datagram(packet, InetSocketAddress(host, port)))
        } finally {
            packet.close()
        }
    }

    override suspend fun receive(): UdpDatagram {
        check(!closed.value) { "UDP transport is closed" }
        val datagram = socket.receive()
        return try {
            val address = datagram.address as InetSocketAddress
            UdpDatagram(datagram.packet.readByteArray(), numericHost(address), address.port)
        } finally {
            datagram.packet.close()
        }
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        initiateClose(socket, selector, selectorLifetime)
    }

    override suspend fun closeAndJoin(): Unit = withContext(NonCancellable) {
        try {
            close()
        } finally {
            try {
                socket.socketContext.join()
            } finally {
                selectorLifetime.join()
            }
        }
    }
}

private fun initiateClose(socket: BoundDatagramSocket?, selector: SelectorManager, lifetime: CompletableJob) {
    try {
        socket?.close()
    } finally {
        try {
            selector.close()
        } finally {
            // SelectorManager's worker is a child of this owned job; complete waits for it.
            lifetime.complete()
        }
    }
}

/** Never read InetSocketAddress.hostname: it can block on reverse DNS and change peer identity. */
internal expect fun numericHost(address: InetSocketAddress): String

private val monotonicOrigin = TimeSource.Monotonic.markNow()

/** Process-local monotonic milliseconds; never compare this value between devices. */
fun monotonicTimeMs(): Long = monotonicOrigin.elapsedNow().inWholeMilliseconds
