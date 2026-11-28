package io.github.andreygomon.rtx12.joystick

import io.github.andreygomon.rtx12.model.JoystickState
import kotlinx.coroutines.flow.StateFlow

/**
 * Platform-neutral contract. Linux's /dev/input/js* implementation belongs in data.
 */
interface JoystickSource {
    val state: StateFlow<JoystickState>

    fun connect(devicePath: String = "/dev/input/js0")
    fun disconnect()
    fun close()
}
