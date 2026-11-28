package io.github.andreygomon.rtx12.joystick

import io.github.andreygomon.rtx12.model.JoystickState
import kotlinx.coroutines.flow.StateFlow

/**
 * Platform-neutral contract. Linux's /dev/input/js* implementation belongs in data.
 */
interface JoystickSource {
    val state: StateFlow<JoystickState>

    /** No path means locate the RadioMaster TX12 by USB vendor/product ID. */
    fun connect(devicePath: String? = null)
    fun disconnect()
    fun close()
}
