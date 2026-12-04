package io.github.andreygomon.rtx12.joystick

import io.github.andreygomon.rtx12.model.JoystickState
import io.github.andreygomon.rtx12.model.JoystickStatus
import io.github.andreygomon.rtx12.model.RcChannels
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** Immutable raw input; [switches] contains the first 32 button states, bit zero first. */
data class RawControllerState(
    val channels: RcChannels = RcChannels(),
    val switches: Int = 0,
    val valid: Boolean = false,
    val session: Long = 0L,
) {
    val axes: FloatArray get() = channels.axes
}

interface GamepadReader {
    val connectionState: StateFlow<Boolean>
    val rawInputFlow: StateFlow<RawControllerState>
    fun start()
    fun stop()
    fun close()
}

/**
 * Optional facade that owns an existing source; no additional native HID reader is created.
 * Call lifecycle methods on one owner thread and supply a scope confined to that same thread
 * (for example, Android Main or the Compose UI scope). Do not share source ownership.
 * Cancelling the scope stops input. close is terminal; stop allows a later start.
 *
 * The two convenience flows are not an atomic pair. Network code requiring a consistent
 * connection/sample snapshot must observe the original JoystickSource.state instead.
 */
class JoystickGamepadReader(
    private val source: JoystickSource,
    private val scope: CoroutineScope,
) : GamepadReader {
    private val mutableConnection = MutableStateFlow(false)
    private val mutableInput = MutableStateFlow(RawControllerState())
    override val connectionState = mutableConnection.asStateFlow()
    override val rawInputFlow = mutableInput.asStateFlow()

    private var collector: Job? = null
    private var generation = 0L
    private var closed = false

    override fun start() {
        if (closed || collector?.isActive == true) return
        val id = ++generation
        publish(source.state.value, id)
        if (closed || generation != id) return
        val job = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                source.state.collect { publish(it, id) }
            } finally {
                if (!closed && generation == id) stop()
            }
        }
        if (closed || generation != id || !job.isActive) {
            job.cancel()
            return
        }
        collector = job
        try {
            source.connect()
        } catch (failure: Exception) {
            stop()
            throw failure
        }
    }

    override fun stop() {
        if (closed) return
        val id = ++generation
        val previous = collector
        collector = null
        previous?.cancel()
        try {
            source.disconnect()
        } finally {
            publishStopped(id)
        }
    }

    override fun close() {
        if (closed) return
        closed = true
        val id = ++generation
        val previous = collector
        collector = null
        previous?.cancel()
        try {
            source.close()
        } finally {
            publishStopped(id)
        }
    }

    private fun publish(state: JoystickState, id: Long) {
        if (closed || generation != id) return
        val valid = state.status == JoystickStatus.Connected && state.sampleTimeMs != null
        val channels = if (valid) state.channels else RcChannels()
        var switches = 0
        for (index in 0 until minOf(channels.buttonCount, Int.SIZE_BITS)) {
            if (channels.button(index)) switches = switches or (1 shl index)
        }
        mutableInput.value = RawControllerState(channels, switches, valid, state.connectionId)
        if (!closed && generation == id) {
            mutableConnection.value = state.status == JoystickStatus.Connected
        }
    }

    private fun publishStopped(id: Long) {
        if (generation != id) return
        mutableInput.value = RawControllerState(session = source.state.value.connectionId)
        if (generation == id) mutableConnection.value = false
    }
}
