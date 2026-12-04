package io.github.andreygomon.rtx12.udp

import android.os.Build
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
    } catch (_: NullPointerException) {
        // Android before API 31 can fail on a virtual interface without a parent.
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
                // USB/Ethernet and VPN interfaces can disappear between queries.
            } catch (_: SecurityException) {
                // Keep destinations from other visible interfaces.
            }
        }
    }
    destinations += "255.255.255.255"
    return destinations.toList()
}

actual fun platformDeviceName(): String {
    val model = Build.MODEL?.trim().orEmpty()
    val manufacturer = Build.MANUFACTURER?.trim().orEmpty()
    return when {
        model.isBlank() && manufacturer.isBlank() -> "Android"
        model.startsWith(manufacturer, ignoreCase = true) -> model
        else -> listOf(manufacturer, model).filter { it.isNotBlank() }.joinToString(" ")
    }
}
