package io.github.andreygomon.rtx12.joystick.linux

import io.github.andreygomon.rtx12.joystick.JoystickSource
import io.github.andreygomon.rtx12.model.JoystickState
import io.github.andreygomon.rtx12.model.JoystickStatus
import java.io.DataInputStream
import java.io.FileInputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Linux joystick reader with automatic reconnect.
 *
 * - Auto mode matches USB VID/PID 1209:4f54, even when jsN changes.
 * - While absent, searches periodically until the kernel finishes USB enumeration.
 * - While connected, checks the specific sysfs/dev instance for detachment/replacement.
 * - Explicit disconnect() cancels monitoring until connect() is requested again.
 *
 * Connected only means an open device stream, not that new values arrive regularly.
 */
class LinuxJoystickSource : JoystickSource {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Any()
    private val deviceFinder = LinuxJoystickDeviceFinder()
    private val mutableState = MutableStateFlow(JoystickState())

    override val state: StateFlow<JoystickState> = mutableState.asStateFlow()

    private var generation = 0L
    private var connectionJob: Job? = null
    private var activeStream: FileInputStream? = null
    private var closed = false

    override fun connect(devicePath: String?) {
        val requestedPath = devicePath?.trim()?.takeIf(String::isNotEmpty)

        val (id, previousStream) = synchronized(lock) {
            if (closed) return
            generation += 1
            connectionJob?.cancel()
            connectionJob = null

            val oldStream = activeStream
            activeStream = null
            mutableState.value = JoystickState(
                status = JoystickStatus.Connecting,
                devicePath = requestedPath.orEmpty(),
            )
            generation to oldStream
        }
        runCatching { previousStream?.close() }

        // Starting lazily avoids a race between assigning the job and its completion.
        val job = scope.launch(start = CoroutineStart.LAZY) {
            reconnectLoop(requestedPath, id)
        }
        synchronized(lock) {
            if (!closed && generation == id) {
                connectionJob = job
                job.start()
            } else {
                job.cancel()
            }
        }
    }

    override fun disconnect() {
        stop(markClosed = false)
    }

    override fun close() {
        stop(markClosed = true)
        scope.cancel()
    }

    private fun stop(markClosed: Boolean) {
        val stream = synchronized(lock) {
            if (closed) return
            if (markClosed) closed = true

            generation += 1
            connectionJob?.cancel()
            connectionJob = null
            val oldStream = activeStream
            activeStream = null
            mutableState.value = JoystickState()
            oldStream
        }
        runCatching { stream?.close() }
    }

    private suspend fun reconnectLoop(requestedPath: String?, id: Long) {
        while (currentCoroutineContext().isActive && isCurrent(id)) {
            val device = if (requestedPath == null) {
                deviceFinder.findTx12Device()
            } else {
                deviceFinder.findManualDevice(requestedPath)
            }

            if (device == null) {
                // A missing device is normal; do not report a permanent error.
                updateIfCurrent(id) {
                    JoystickState(
                        status = JoystickStatus.Disconnected,
                        devicePath = requestedPath.orEmpty(),
                    )
                }
                delay(RECONNECT_DELAY_MS)
                continue
            }

            updateIfCurrent(id) {
                JoystickState(status = JoystickStatus.Connecting, devicePath = device.path)
            }

            try {
                readDevice(device, id)
            } catch (exception: CancellationException) {
                throw exception
            } catch (exception: Exception) {
                // A closed descriptor is expected if the USB device disappeared.
                val stillPresent = deviceFinder.isCurrent(device)
                updateIfCurrent(id) {
                    if (stillPresent) {
                        JoystickState(
                            status = JoystickStatus.Error,
                            devicePath = device.path,
                            errorMessage = exception.message ?: exception.javaClass.simpleName,
                        )
                    } else {
                        JoystickState(
                            status = JoystickStatus.Disconnected,
                            devicePath = device.path,
                        )
                    }
                }
            }

            // No busy-loop on EOF or failed open. The device may reappear as another jsN.
            if (isCurrent(id)) delay(RECONNECT_DELAY_MS)
        }
    }

    private suspend fun readDevice(device: LinuxJoystickDevice, id: Long) {
        val stream = FileInputStream(device.path)
        val accepted = synchronized(lock) {
            if (!closed && generation == id && deviceFinder.isCurrent(device)) {
                activeStream = stream
                mutableState.value = JoystickState(
                    status = JoystickStatus.Connected,
                    devicePath = device.path,
                )
                true
            } else {
                false
            }
        }

        if (!accepted) {
            stream.close()
            return
        }

        try {
            coroutineScope {
                // A blocked read does not reveal all device removals immediately.
                // The watcher closes the descriptor if the original device disappeared.
                val watcher = launch {
                    while (isActive && isCurrent(id)) {
                        delay(PRESENCE_CHECK_MS)
                        if (!deviceFinder.isCurrent(device)) {
                            updateIfCurrent(id) {
                                JoystickState(
                                    status = JoystickStatus.Disconnected,
                                    devicePath = device.path,
                                )
                            }
                            runCatching { stream.close() }
                            break
                        }
                    }
                }

                try {
                    DataInputStream(stream).use { input ->
                        val bytes = ByteArray(LinuxJoystickEventDecoder.EVENT_SIZE)

                        while (currentCoroutineContext().isActive && isCurrent(id)) {
                            input.readFully(bytes)
                            val event = LinuxJoystickEventDecoder.decode(bytes) ?: continue

                            synchronized(lock) {
                                if (!closed && generation == id &&
                                    activeStream === stream &&
                                    mutableState.value.status == JoystickStatus.Connected
                                ) {
                                    mutableState.value = mutableState.value.withEvent(event)
                                }
                            }
                        }
                    }
                } finally {
                    watcher.cancel()
                }
            }
        } finally {
            runCatching { stream.close() }

            synchronized(lock) {
                if (generation == id && activeStream === stream) {
                    activeStream = null
                    if (mutableState.value.status == JoystickStatus.Connected) {
                        mutableState.value = JoystickState(
                            status = JoystickStatus.Disconnected,
                            devicePath = device.path,
                        )
                    }
                }
            }
        }
    }

    private fun isCurrent(id: Long): Boolean =
        synchronized(lock) { !closed && generation == id }

    private fun updateIfCurrent(id: Long, update: () -> JoystickState) {
        synchronized(lock) {
            if (!closed && generation == id) mutableState.value = update()
        }
    }

    private companion object {
        const val RECONNECT_DELAY_MS = 750L
        const val PRESENCE_CHECK_MS = 500L
    }
}

private fun JoystickState.withEvent(event: LinuxJoystickEvent): JoystickState =
    when (event.type) {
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
