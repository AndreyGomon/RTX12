package io.github.andreygomon.rtx12.udp

/** Optional platform resource owned by one running network agent. Both operations are idempotent. */
interface NetworkLease {
    fun acquire()
    fun release()
}

object NoopNetworkLease : NetworkLease {
    override fun acquire() = Unit
    override fun release() = Unit
}
