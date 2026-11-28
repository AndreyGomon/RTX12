package io.github.andreygomon.rtx12.joystick.linux

import io.github.andreygomon.rtx12.joystick.JoystickSource
import io.github.andreygomon.rtx12.model.JoystickState
import io.github.andreygomon.rtx12.model.JoystickStatus
import java.io.DataInputStream
import java.io.EOFException
import java.io.FileInputStream
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Reads /dev/input/js* as a stream of eight-byte binary events on Dispatchers.IO.
 *
 * Only the latest connection generation may publish state. Closing the input
 * stream is used to release the blocking read on disconnect.
 */
class LinuxJoystickSource : JoystickSource {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Any()
    private val deviceFinder = LinuxJoystickDeviceFinder()
    private val mutableState = MutableStateFlow(JoystickState())

    override val state: StateFlow<JoystickState> = mutableState.asStateFlow()

    private var generation = 0L
    private var reader: Job? = null
    private var activeStream: FileInputStream? = null
    private var closed = false

    override fun connect(devicePath: String?) {
        val requestedPath = devicePath?.trim()?.takeIf { it.isNotEmpty() }

        val id = synchronized(lock) {
            if (closed) return
            generation += 1
            reader?.cancel()
            runCatching { activeStream?.close() }
            activeStream = null
            reader = null
            mutableState.value = JoystickState(
                status = JoystickStatus.Connecting,
                devicePath = requestedPath.orEmpty(),
            )
            generation
        }

        val newReader = scope.launch { readEvents(requestedPath, id) }

        synchronized(lock) {
            if (!closed && id == generation) {
                reader = newReader
            } else {
                newReader.cancel()
            }
        }
    }

    override fun disconnect() {
        synchronized(lock) {
            generation += 1
            reader?.cancel()
            runCatching { activeStream?.close() }
            activeStream = null
            reader = null
            mutableState.value = JoystickState(devicePath = mutableState.value.devicePath)
        }
    }

    override fun close() {
        synchronized(lock) {
            if (closed) return
            closed = true
        }
        disconnect()
        scope.cancel()
    }

    private suspend fun readEvents(requestedPath: String?, id: Long) {
        var devicePath = requestedPath.orEmpty()

        try {
            devicePath = requestedPath ?: deviceFinder.findTx12()
                ?: throw IOException(
                    "RadioMaster TX12 (1209:4f54) не найден. Проверь USB Joystick Mode.",
                )

            // Device detection may take time: do not open a stale connection.
            val current = synchronized(lock) {
                if (!closed && generation == id) {
                    mutableState.value = mutableState.value.copy(devicePath = devicePath)
                    true
                } else {
                    false
                }
            }
            if (!current) return

            val stream = FileInputStream(devicePath)
            val accepted = synchronized(lock) {
                if (!closed && generation == id) {
                    activeStream = stream
                    mutableState.value = mutableState.value.copy(status = JoystickStatus.Connected)
                    true
                } else {
                    false
                }
            }

            if (!accepted) {
                stream.close()
                return
            }

            DataInputStream(stream).use { input ->
                val bytes = ByteArray(LinuxJoystickEventDecoder.EVENT_SIZE)

                while (currentCoroutineContext().isActive) {
                    input.readFully(bytes)
                    val event = LinuxJoystickEventDecoder.decode(bytes) ?: continue

                    synchronized(lock) {
                        if (!closed && generation == id) {
                            mutableState.value = mutableState.value.withEvent(event)
                        }
                    }
                }
            }
        } catch (_: CancellationException) {
            // Expected when switching devices or closing the application.
        } catch (_: EOFException) {
            updateIfCurrent(id) {
                JoystickState(status = JoystickStatus.Disconnected, devicePath = devicePath)
            }
        } catch (exception: Exception) {
            updateIfCurrent(id) {
                JoystickState(
                    status = JoystickStatus.Error,
                    devicePath = devicePath,
                    errorMessage = exception.message ?: exception.javaClass.simpleName,
                )
            }
        } finally {
            synchronized(lock) {
                if (generation == id) {
                    activeStream = null
                    reader = null
                    if (mutableState.value.status == JoystickStatus.Connected) {
                        mutableState.value = JoystickState(devicePath = devicePath)
                    }
                }
            }
        }
    }

    private fun updateIfCurrent(id: Long, update: () -> JoystickState) {
        synchronized(lock) {
            if (!closed && generation == id) mutableState.value = update()
        }
    }
}

private fun JoystickState.withEvent(event: LinuxJoystickEvent): JoystickState {
    return when (event.type) {
        LinuxJoystickEventType.Axis -> {
            val updated = axes.toMutableList()
            while (updated.size <= event.number) updated.add(0)
            updated[event.number] = event.value
            copy(
                axes = updated,
                lastEventTimeMs = event.timeMs,
                eventCount = eventCount + 1,
            )
        }

        LinuxJoystickEventType.Button -> {
            val updated = buttons.toMutableList()
            while (updated.size <= event.number) updated.add(false)
            updated[event.number] = event.value != 0
            copy(
                buttons = updated,
                lastEventTimeMs = event.timeMs,
                eventCount = eventCount + 1,
            )
        }
    }
}
