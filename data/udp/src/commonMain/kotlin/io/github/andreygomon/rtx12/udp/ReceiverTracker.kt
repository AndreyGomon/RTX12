package io.github.andreygomon.rtx12.udp

enum class RcLinkStatus { Disconnected, Connected, Failsafe }

/** Empty channels in Disconnected/Failsafe mean that there is no usable command. */
class RcCommandState(
    val status: RcLinkStatus = RcLinkStatus.Disconnected,
    channels: List<Int> = emptyList(),
    val switches: Int = 0,
    val packetId: UInt? = null,
    val peerHost: String? = null,
    val sessionId: ULong? = null,
) {
    private val channelValues = channels.toList()
    val channels: List<Int> get() = channelValues.toList()

    fun copy(
        status: RcLinkStatus = this.status,
        channels: List<Int> = this.channels,
        switches: Int = this.switches,
        packetId: UInt? = this.packetId,
        peerHost: String? = this.peerHost,
        sessionId: ULong? = this.sessionId,
    ): RcCommandState = RcCommandState(status, channels, switches, packetId, peerHost, sessionId)

    override fun equals(other: Any?): Boolean = other is RcCommandState &&
        status == other.status && channelValues == other.channelValues && switches == other.switches &&
        packetId == other.packetId && peerHost == other.peerHost && sessionId == other.sessionId

    override fun hashCode(): Int {
        var result = status.hashCode()
        result = 31 * result + channelValues.hashCode()
        result = 31 * result + switches
        result = 31 * result + (packetId?.hashCode() ?: 0)
        result = 31 * result + (peerHost?.hashCode() ?: 0)
        return 31 * result + (sessionId?.hashCode() ?: 0)
    }

    override fun toString(): String =
        "RcCommandState(status=$status, channels=$channelValues, switches=$switches, " +
            "packetId=$packetId, peerHost=$peerHost, sessionId=$sessionId)"
}

/** Call on one owner coroutine. [sourceId] must include the UDP source port as well as its host. */
class ReceiverTracker(val timeoutMs: Long = 500) {
    init { require(timeoutMs >= 0) }

    var state: RcCommandState = RcCommandState()
        private set
    private var lastAcceptedMs: Long? = null
    private val retiredSessions = ArrayDeque<ULong>()

    /** Returns whether the command was accepted; an expired link can enter Failsafe even on rejection. */
    fun accept(packet: RcPacket, sourceId: String, nowMs: Long): Boolean {
        if (sourceId.isBlank()) return false
        checkTimeout(nowMs)
        val previousSession = state.sessionId
        if (state.status == RcLinkStatus.Connected &&
            (sourceId != state.peerHost || packet.sessionId != previousSession)
        ) return false
        if (packet.sessionId in retiredSessions) return false
        if (packet.sessionId == previousSession) {
            val previousId = state.packetId
            if (previousId != null && !isNewer(packet.packetId, previousId)) return false
        } else if (previousSession != null) {
            retiredSessions.addLast(previousSession)
            if (retiredSessions.size > RETIRED_SESSION_LIMIT) retiredSessions.removeFirst()
        }
        state = RcCommandState(
            status = RcLinkStatus.Connected,
            channels = packet.channels,
            switches = packet.switches,
            packetId = packet.packetId,
            peerHost = sourceId,
            sessionId = packet.sessionId,
        )
        lastAcceptedMs = nowMs
        return true
    }

    /** The deadline is inclusive: 500 ms is live; 501 ms triggers the default failsafe. */
    fun checkTimeout(nowMs: Long): Boolean {
        val lastAccepted = lastAcceptedMs ?: return false
        return if (state.status == RcLinkStatus.Connected && nowMs > lastAccepted &&
            nowMs - lastAccepted > timeoutMs
        ) failSafe() else false
    }

    /** Used when the transport fails. Diagnostics remain, but stale controls are discarded. */
    fun failSafe(): Boolean {
        if (state.status != RcLinkStatus.Connected) return false
        state = state.copy(status = RcLinkStatus.Failsafe, channels = emptyList(), switches = 0)
        return true
    }

    fun reset() {
        state = RcCommandState()
        lastAcceptedMs = null
        retiredSessions.clear()
    }

    private fun isNewer(candidate: UInt, previous: UInt): Boolean {
        val delta = candidate - previous
        return delta > 0u && delta < 0x8000_0000u
    }

    private companion object {
        const val RETIRED_SESSION_LIMIT = 32
    }
}
