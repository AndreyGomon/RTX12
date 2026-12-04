package io.github.andreygomon.rtx12.udp

import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.SocketException

actual fun platformBroadcastAddresses(): List<String> {
    val destinations = linkedSetOf<String>()
    val interfaces = try {
        NetworkInterface.getNetworkInterfaces()
    } catch (_: SocketException) {
        null
    } catch (_: SecurityException) {
        null
    }
    if (interfaces != null) {
        for (network in interfaces) {
            try {
                if (!network.isUp || network.isLoopback) continue
                for (address in network.interfaceAddresses) {
                    val broadcast = address.broadcast
                    if (address.address is Inet4Address && broadcast is Inet4Address) {
                        broadcast.hostAddress?.let(destinations::add)
                    }
                }
            } catch (_: SocketException) {
                // An interface can disappear while the snapshot is being read.
            } catch (_: SecurityException) {
                // Keep broadcast destinations from the remaining interfaces.
            }
        }
    }
    destinations += "255.255.255.255"
    return destinations.toList()
}

actual fun platformDeviceName(): String {
    // Environment names avoid DNS resolution on the UI/polling thread.
    for (key in listOf("COMPUTERNAME", "HOSTNAME")) {
        val name = try {
            System.getenv(key)
        } catch (_: SecurityException) {
            null
        }
        if (!name.isNullOrBlank()) return name.trim()
    }
    return "Desktop"
}
