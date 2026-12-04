package io.github.andreygomon.rtx12.udp

/** IPv4 broadcast destinations for currently usable interfaces, plus the limited broadcast. */
expect fun platformBroadcastAddresses(): List<String>

/** A human-readable discovery label, not an authenticated device identity. */
expect fun platformDeviceName(): String
