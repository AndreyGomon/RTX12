package io.github.andreygomon.rtx12.udp

import android.content.Context
import android.net.wifi.WifiManager

/**
 * Keeps Wi-Fi multicast reception enabled while one network agent runs.
 * Requires CHANGE_WIFI_MULTICAST_STATE in the host manifest. Android documents
 * this lock for multicast reception; it does not guarantee broadcast delivery.
 * The application Context is used only to obtain WifiManager and is not retained.
 */
class AndroidWifiMulticastLease(context: Context) : NetworkLease, AutoCloseable {
    private val guard = Any()
    private val wifiManager = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
    private var multicastLock: WifiManager.MulticastLock? = null

    override fun acquire() {
        synchronized(guard) {
            val manager = wifiManager ?: return
            val lock = multicastLock ?: manager.createMulticastLock("rtx12:udp-discovery").also {
                it.setReferenceCounted(false)
                multicastLock = it
            }
            if (!lock.isHeld) lock.acquire()
        }
    }

    override fun release() {
        synchronized(guard) {
            val lock = multicastLock ?: return
            if (lock.isHeld) lock.release()
        }
    }

    override fun close() = release()
}
