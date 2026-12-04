package io.github.andreygomon.rtx12.joystick

import io.github.andreygomon.rtx12.model.JoystickDevice
import io.github.andreygomon.rtx12.model.JoystickState
import io.github.andreygomon.rtx12.model.JoystickStatus
import io.github.andreygomon.rtx12.model.RcChannels
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Shared state transitions. An adapter serializes all calls on its owner thread or lock.
 * Subscribers may read state on any thread. A generation rejects callbacks from old connections.
 */
class JoystickStateStore {
    private val mutableState = MutableStateFlow(JoystickState())
    val state = mutableState.asStateFlow()
    private var generation = 0L
    private var closed = false

    fun isCurrent(id: Long): Boolean = !closed && generation == id

    fun beginConnection(): Long? {
        if (closed) return null
        val id = ++generation
        mutableState.value = JoystickState(status = JoystickStatus.Connecting, connectionId = id)
        return id
    }

    fun connected(id: Long, device: JoystickDevice): Boolean {
        if (!isCurrent(id)) return false
        mutableState.value = JoystickState(status = JoystickStatus.Connected, device = device, connectionId = id)
        return isCurrent(id) && mutableState.value.status == JoystickStatus.Connected
    }

    fun sample(id: Long, channels: RcChannels, timeMs: Long) {
        if (!isCurrent(id) || mutableState.value.status != JoystickStatus.Connected) return
        mutableState.value = mutableState.value.copy(
            channels = channels,
            sampleTimeMs = timeMs,
            sampleCount = mutableState.value.sampleCount + 1,
        )
    }

    fun fail(id: Long, message: String) {
        if (!isCurrent(id)) return
        generation++
        mutableState.value = JoystickState(
            status = JoystickStatus.Error,
            device = mutableState.value.device,
            errorMessage = message,
            connectionId = generation,
        )
    }

    fun disconnected(id: Long) {
        if (isCurrent(id)) disconnect()
    }

    fun disconnect() {
        generation++
        mutableState.value = JoystickState(device = mutableState.value.device, connectionId = generation)
    }

    fun close() {
        if (closed) return
        closed = true
        disconnect()
    }
}
