package io.github.andreygomon.rtx12.joystick

import io.github.andreygomon.rtx12.model.JoystickState
import io.github.andreygomon.rtx12.model.JoystickDevice
import kotlinx.coroutines.flow.StateFlow

/**
 * Platform-neutral input contract. Platform adapters own device access and lifecycle.
 * StateFlow holds the latest snapshot; it is not a lossless stream of button edges.
 */
interface JoystickSource {
    val state: StateFlow<JoystickState>
    val devices: StateFlow<List<JoystickDevice>>

    /** Null/blank selects TX12. Otherwise use an ID from [devices]. */
    fun connect(deviceId: String? = null)
    fun disconnect()
    /** Terminal and idempotent. Platform resources may finish closing on their owner thread. */
    fun close()
}
