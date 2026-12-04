package io.github.andreygomon.rtx12.udp

import io.ktor.network.sockets.InetSocketAddress
import io.ktor.network.sockets.toJavaAddress

internal actual fun numericHost(address: InetSocketAddress): String {
    val javaAddress = address.toJavaAddress() as java.net.InetSocketAddress
    return checkNotNull(javaAddress.address?.hostAddress) { "Received UDP address is unresolved" }
}
