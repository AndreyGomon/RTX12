package io.github.andreygomon.rtx12.joystick.desktop

import io.github.andreygomon.rtx12.joystick.JoystickSource
import io.github.andreygomon.rtx12.joystick.JoystickStateStore
import io.github.andreygomon.rtx12.model.JoystickDevice
import io.github.andreygomon.rtx12.model.RcChannels
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive

/**
 * Raw GLFW joystick input, including channels beyond the standard gamepad layout.
 *
 * Call [runPolling] once from the JVM main thread in a coroutine that stays on that thread
 * (for example, a child of main's runBlocking). Compose runs separately on Swing's EDT.
 * Public lifecycle methods only enqueue requests and may be called from any thread.
 */
class DesktopJoystickSource internal constructor(
    private val backend: DesktopJoystickBackend,
    private val pollIntervalMs: Long = 10L,
    private val currentTimeMs: () -> Long = { System.nanoTime() / 1_000_000L },
) : JoystickSource {
    constructor() : this(GlfwJoystickBackend())

    private val store = JoystickStateStore()
    private val mutableDevices = MutableStateFlow<List<JoystickDevice>>(emptyList())
    override val state = store.state
    override val devices: StateFlow<List<JoystickDevice>> = mutableDevices.asStateFlow()

    private val commands = ConcurrentLinkedQueue<Command>()
    private val requestVersion = AtomicLong()
    private val closeRequested = AtomicBoolean()
    private val pollingStarted = AtomicBoolean()
    private var initialized = false
    private var activeConnection: Connection? = null

    init {
        require(pollIntervalMs > 0) { "Polling interval must be positive" }
    }

    override fun connect(deviceId: String?) {
        if (closeRequested.get()) return
        commands.add(Command.Connect(requestVersion.incrementAndGet(), deviceId?.trim()?.ifEmpty { null }))
    }

    override fun disconnect() {
        if (closeRequested.get()) return
        commands.add(Command.Disconnect(requestVersion.incrementAndGet()))
    }

    override fun close() {
        if (closeRequested.compareAndSet(false, true)) commands.add(Command.Close)
    }

    /** Cancellation closes native resources on this same thread and makes this source terminal. */
    suspend fun runPolling() {
        check(pollingStarted.compareAndSet(false, true)) { "runPolling may only be called once" }
        val ownerThread = Thread.currentThread()
        try {
            while (currentCoroutineContext().isActive && !closeRequested.get()) {
                check(Thread.currentThread() === ownerThread) { "GLFW polling must stay on the JVM main thread" }
                processCommands()
                if (closeRequested.get()) break
                if (initialized) poll()
                delay(pollIntervalMs)
            }
        } finally {
            closeRequested.set(true)
            activeConnection = null
            commands.clear()
            try {
                releaseBackend()
            } finally {
                mutableDevices.value = emptyList()
                store.close()
            }
        }
    }

    private fun processCommands() {
        while (!closeRequested.get()) {
            when (val command = commands.poll() ?: return) {
                is Command.Connect -> if (isLatest(command.version)) connectOnOwner(command)
                is Command.Disconnect -> if (isLatest(command.version)) {
                    activeConnection = null
                    store.disconnect()
                }
                Command.Close -> return
            }
        }
    }

    private fun connectOnOwner(command: Command.Connect) {
        activeConnection = null
        val id = store.beginConnection() ?: return
        if (!isLatest(command.version)) return
        recoverNativeFailure(command.version, id) {
            if (!initialized) {
                backend.initialize()
                initialized = true
            }
            if (!isLatest(command.version)) return@recoverNativeFailure
            backend.pollEvents()
            val available = refreshDevices()
            if (!isLatest(command.version)) return@recoverNativeFailure
            val selected = if (command.deviceId == null) {
                available.firstOrNull(DesktopJoystickDevice::isTx12)
            } else {
                available.firstOrNull { it.id == command.deviceId }
            }
            if (selected == null) {
                store.fail(
                    id,
                    if (command.deviceId == null) {
                        "RadioMaster TX12 не найден. Проверь USB Joystick Mode."
                    } else {
                        "Устройство ${command.deviceId} недоступно."
                    },
                )
            } else if (store.connected(id, selected.toDevice()) && isLatest(command.version)) {
                activeConnection = Connection(id, command.version, selected)
            }
        }
    }

    private fun poll() {
        val version = requestVersion.get()
        recoverNativeFailure(version, activeConnection?.id) {
            backend.pollEvents()
            val available = refreshDevices()
            val connection = activeConnection ?: return@recoverNativeFailure
            if (!isLatest(connection.version) || !store.isCurrent(connection.id)) return@recoverNativeFailure
            if (connection.device !in available) {
                activeConnection = null
                store.disconnected(connection.id)
                return@recoverNativeFailure
            }
            val sample = backend.read(connection.device.index)
            if (!isLatest(connection.version)) return@recoverNativeFailure
            if (sample == null) {
                activeConnection = null
                store.disconnected(connection.id)
            } else {
                val axes = FloatArray(sample.axes.size) { index ->
                    val value = sample.axes[index]
                    if (value.isFinite()) value.coerceIn(-1f, 1f) else 0f
                }
                store.sample(connection.id, RcChannels(axes, sample.buttons), currentTimeMs())
            }
        }
    }

    private fun refreshDevices(): List<DesktopJoystickDevice> = backend.listDevices().also { available ->
        mutableDevices.value = available.map(DesktopJoystickDevice::toDevice)
    }

    private fun isLatest(version: Long): Boolean = !closeRequested.get() && requestVersion.get() == version

    private inline fun recoverNativeFailure(version: Long, id: Long?, block: () -> Unit) {
        try {
            block()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            nativeFailed(version, id, failure)
        } catch (failure: LinkageError) {
            nativeFailed(version, id, failure)
        }
    }

    private fun nativeFailed(version: Long, id: Long?, failure: Throwable) {
        activeConnection = null
        releaseBackend()
        mutableDevices.value = emptyList()
        if (!isLatest(version)) return
        val connectionId = id ?: store.beginConnection() ?: return
        if (isLatest(version)) store.fail(connectionId, failure.message ?: failure.javaClass.simpleName)
    }

    private fun releaseBackend() {
        if (!initialized) return
        initialized = false
        try {
            backend.close()
        } catch (_: Exception) {
            // The backend releases its lease even if native cleanup fails.
        } catch (_: LinkageError) {
            // A missing native library must not prevent terminal state cleanup.
        }
    }

    private data class Connection(val id: Long, val version: Long, val device: DesktopJoystickDevice)

    private sealed interface Command {
        data class Connect(val version: Long, val deviceId: String?) : Command
        data class Disconnect(val version: Long) : Command
        data object Close : Command
    }
}
