package io.github.andreygomon.rtx12.joystick.linux

import io.github.andreygomon.rtx12.joystick.JoystickSource
import io.github.andreygomon.rtx12.joystick.JoystickStateStore
import io.github.andreygomon.rtx12.model.JoystickDevice
import io.github.andreygomon.rtx12.model.RcChannels
import java.io.DataInputStream
import java.io.FileInputStream
import java.io.IOException
import java.nio.channels.Channels
import java.nio.channels.FileChannel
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
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Optional Linux js_event diagnostic backend. The Desktop app uses GLFW instead.
 * Shares normalized snapshots and lifecycle transitions with the other adapters.
 * Closing the FileChannel interrupts a blocked read.
 */
class LinuxJoystickSource : JoystickSource {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Any()
    private val deviceFinder = LinuxJoystickDeviceFinder()
    private val store = JoystickStateStore()
    private val mutableDevices = MutableStateFlow<List<JoystickDevice>>(emptyList())
    override val state = store.state
    override val devices = mutableDevices.asStateFlow()

    private var reader: Job? = null
    private var activeChannel: FileChannel? = null

    /** For this diagnostic backend a manual ID is a /dev/input/jsN path. */
    override fun connect(deviceId: String?) {
        val requestedPath = deviceId?.trim()?.takeIf { it.isNotEmpty() }
        val newReader = synchronized(lock) {
            val id = store.beginConnection() ?: return
            if (!store.isCurrent(id)) return
            reader?.cancel()
            runCatching { activeChannel?.close() }
            activeChannel = null
            scope.launch(start = CoroutineStart.LAZY) { readEvents(requestedPath, id) }
                .also { reader = it }
        }
        newReader.start()
    }

    override fun disconnect() {
        synchronized(lock) {
            // Invalidate the old reader before it can publish an IO error.
            reader?.cancel()
            runCatching { activeChannel?.close() }
            activeChannel = null
            reader = null
            store.disconnect()
        }
    }

    override fun close() {
        synchronized(lock) {
            store.close()
            reader?.cancel()
            runCatching { activeChannel?.close() }
            activeChannel = null
            reader = null
            scope.cancel()
        }
    }

    private suspend fun readEvents(requestedPath: String?, id: Long) {
        var channel: FileChannel? = null
        val job = currentCoroutineContext()[Job]
        try {
            if (!synchronized(lock) { store.isCurrent(id) }) return
            val path = requestedPath ?: deviceFinder.findTx12()
                ?: throw IOException("RadioMaster TX12 (1209:4f54) не найден. Проверь USB Joystick Mode.")
            if (!synchronized(lock) { store.isCurrent(id) }) return

            val inputChannel = FileInputStream(path).channel
            channel = inputChannel
            val accepted = synchronized(lock) {
                if (store.isCurrent(id)) {
                    activeChannel = inputChannel
                    val device = JoystickDevice(path, if (requestedPath == null) "RadioMaster TX12" else path)
                    mutableDevices.value = listOf(device)
                    store.connected(id, device)
                } else false
            }
            if (!accepted) return

            DataInputStream(Channels.newInputStream(inputChannel)).use { input ->
                val bytes = ByteArray(LinuxJoystickEventDecoder.EVENT_SIZE)
                while (currentCoroutineContext().isActive) {
                    input.readFully(bytes)
                    val event = LinuxJoystickEventDecoder.decode(bytes) ?: continue
                    synchronized(lock) {
                        if (store.isCurrent(id)) {
                            val channels = state.value.channels.withEvent(event)
                            store.sample(id, channels, System.nanoTime() / 1_000_000)
                        }
                    }
                } finally {
                    watcher.cancel()
                }
            }
        } catch (_: CancellationException) {
            // Switching devices or shutting down.
        } catch (_: EOFException) {
            synchronized(lock) { store.disconnected(id) }
        } catch (exception: Exception) {
            synchronized(lock) {
                store.fail(id, exception.message ?: exception.javaClass.simpleName)
            }
        } finally {
            runCatching { channel?.close() }
            synchronized(lock) {
                if (activeChannel === channel) activeChannel = null
                if (reader === job) reader = null
                store.disconnected(id)
            }
        }
    }
}

private fun RcChannels.withEvent(event: LinuxJoystickEvent): RcChannels = when (event.type) {
    LinuxJoystickEventType.Axis -> {
        val updated = axes.copyOf(maxOf(axisCount, event.number + 1))
        updated[event.number] = (event.value / 32767f).coerceIn(-1f, 1f)
        RcChannels(updated, buttons)
    }
    LinuxJoystickEventType.Button -> {
        val updated = buttons.copyOf(maxOf(buttonCount, event.number + 1))
        updated[event.number] = event.value != 0
        RcChannels(axes, updated)
    }
