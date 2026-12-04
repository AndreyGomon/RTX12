package io.github.andreygomon.rtx12.joystick.desktop

import io.github.andreygomon.rtx12.model.JoystickState
import io.github.andreygomon.rtx12.model.JoystickStatus
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout

class DesktopJoystickSourceTest {
    @Test
    fun automaticConnectionDoesNotSelectAnUnrelatedController() = runBlocking {
        val backend = FakeBackend().apply {
            available = listOf(DesktopJoystickDevice(0, "Xbox Controller"))
        }
        val source = DesktopJoystickSource(backend)
        source.connect()
        val polling = launch { source.runPolling() }
        try {
            await { source.state.value.status == JoystickStatus.Error }
            assertEquals(listOf("glfw:0"), source.devices.value.map { it.id })
            assertEquals(0, backend.readCount)

            backend.available = backend.available + TX12
            delay(30)
            assertEquals(JoystickStatus.Error, source.state.value.status)
            source.connect()
            await { source.state.value.sampleCount > 0 }
            assertEquals("glfw:2", source.state.value.device?.id)
        } finally {
            source.close()
            polling.join()
        }
    }

    @Test
    fun manualSelectionPreservesAllChannelsAndTakesDefensiveSnapshots() = runBlocking {
        val axes = FloatArray(12) { it / 12f }
        val buttons = BooleanArray(24) { it == 23 }
        val backend = FakeBackend().apply {
            available = listOf(DesktopJoystickDevice(0, "Other USB controller"))
            sample = DesktopJoystickSample(axes, buttons)
        }
        val source = DesktopJoystickSource(backend, currentTimeMs = { 1234L })
        source.connect("glfw:0")
        val polling = launch { source.runPolling() }
        try {
            await { source.state.value.sampleCount > 0 }
            val snapshot = source.state.value
            assertEquals(12, snapshot.channels.axisCount)
            assertEquals(24, snapshot.channels.buttonCount)
            assertEquals(1234L, snapshot.sampleTimeMs)
            assertTrue(snapshot.button(23))

            axes[0] = -1f
            buttons[23] = false
            snapshot.channels.axes[1] = -1f
            snapshot.channels.buttons[22] = true
            assertEquals(0f, snapshot.axis(0))
            assertEquals(1 / 12f, snapshot.axis(1))
            assertTrue(snapshot.button(23))
            assertFalse(snapshot.button(22))
            await { source.state.value.axis(0) == -1f }
            assertFalse(source.state.value.button(23))
        } finally {
            source.close()
            polling.join()
        }
    }

    @Test
    fun replacingTheSelectedIndexWithAnotherControllerDisconnectsAndResetsChannels() = runBlocking {
        val backend = FakeBackend().apply { available = listOf(TX12) }
        val source = DesktopJoystickSource(backend)
        source.connect()
        val polling = launch { source.runPolling() }
        try {
            await { source.state.value.sampleCount > 0 }
            backend.available = listOf(DesktopJoystickDevice(TX12.index, "Unrelated controller"))
            await { source.state.value.status == JoystickStatus.Disconnected }
            assertEquals(0, source.state.value.channels.axisCount)
            assertEquals(0, source.state.value.channels.buttonCount)
            assertEquals(0L, source.state.value.sampleCount)

            val readsAfterDisconnect = backend.readCount
            backend.available = backend.available + TX12.copy(index = 3)
            await { source.devices.value.size == 2 }
            delay(30)
            assertEquals(JoystickStatus.Disconnected, source.state.value.status)
            assertEquals(readsAfterDisconnect, backend.readCount)
            source.connect()
            await { source.state.value.sampleCount > 0 }
            assertEquals("glfw:3", source.state.value.device?.id)
        } finally {
            source.close()
            polling.join()
        }
    }

    @Test
    fun missingSampleDisconnectsWithoutPublishingStaleChannels() = runBlocking {
        val backend = FakeBackend().apply { available = listOf(TX12) }
        val source = DesktopJoystickSource(backend)
        source.connect()
        val polling = launch { source.runPolling() }
        try {
            await { source.state.value.sampleCount > 0 }
            backend.sample = null
            await { source.state.value.status == JoystickStatus.Disconnected }
            assertEquals(0, source.state.value.channels.axisCount)
            assertEquals(0, source.state.value.channels.buttonCount)
        } finally {
            source.close()
            polling.join()
        }
    }

    @Test
    fun controllersWithoutButtonsOrWithoutAxesRemainConnected() = runBlocking {
        val backend = FakeBackend().apply {
            available = listOf(TX12)
            sample = DesktopJoystickSample(floatArrayOf(0.25f), booleanArrayOf())
        }
        val source = DesktopJoystickSource(backend)
        source.connect()
        val polling = launch { source.runPolling() }
        try {
            await { source.state.value.sampleCount > 0 }
            assertEquals(JoystickStatus.Connected, source.state.value.status)
            assertEquals(1, source.state.value.channels.axisCount)
            assertEquals(0, source.state.value.channels.buttonCount)

            backend.sample = DesktopJoystickSample(floatArrayOf(), booleanArrayOf(true))
            await { source.state.value.channels.axisCount == 0 }
            assertEquals(JoystickStatus.Connected, source.state.value.status)
            assertEquals(1, source.state.value.channels.buttonCount)
            assertTrue(source.state.value.button(0))
        } finally {
            source.close()
            polling.join()
        }
    }

    @Test
    fun closeBeforePollingIsTerminalAndNeverInitializesTheBackend() = runBlocking {
        val backend = FakeBackend().apply { available = listOf(TX12) }
        val source = DesktopJoystickSource(backend)
        source.connect()
        source.close()
        source.close()
        source.connect()
        source.runPolling()

        assertEquals(0, backend.initializeCount)
        assertEquals(0, backend.closeCount)
        assertEquals(JoystickStatus.Disconnected, source.state.value.status)
        assertTrue(source.devices.value.isEmpty())
    }

    @Test
    fun commandsFromOtherThreadsAndCancellationKeepBackendCallsOnTheOwnerThread() = runBlocking {
        val owner = Thread.currentThread()
        val backend = FakeBackend().apply { available = listOf(TX12) }
        val source = DesktopJoystickSource(backend)
        val polling = launch { source.runPolling() }
        try {
            thread { source.connect() }.join()
            await { source.state.value.sampleCount > 0 }
            thread { source.disconnect() }.join()
            await { source.state.value.status == JoystickStatus.Disconnected }
            thread { source.connect() }.join()
            await { source.state.value.sampleCount > 0 }
            polling.cancelAndJoin()

            assertEquals(1, backend.closeCount)
            assertTrue(backend.callThreads.isNotEmpty())
            assertTrue(backend.callThreads.all { it === owner })
            assertEquals(JoystickStatus.Disconnected, source.state.value.status)
            assertTrue(source.devices.value.isEmpty())
            thread { source.connect(); source.close() }.join()
            assertEquals(1, backend.initializeCount)
            assertEquals(1, backend.closeCount)
        } finally {
            source.close()
            polling.cancelAndJoin()
        }
    }

    @Test
    fun closeFromAnotherThreadStopsPollingAndReleasesTheBackendOnce() = runBlocking {
        val backend = FakeBackend().apply { available = listOf(TX12) }
        val source = DesktopJoystickSource(backend)
        source.connect()
        val polling = launch { source.runPolling() }
        try {
            await { source.state.value.sampleCount > 0 }
            thread { source.close() }.join()
            withTimeout(2_000) { polling.join() }
            source.close()
            assertEquals(1, backend.closeCount)
            assertEquals(JoystickStatus.Disconnected, source.state.value.status)
            assertEquals(0, source.state.value.channels.axisCount)
        } finally {
            source.close()
            polling.cancelAndJoin()
        }
    }

    @Test
    fun nativeLinkFailureStaysVisibleAndExplicitConnectCanRetry() = runBlocking {
        val backend = FakeBackend().apply {
            available = listOf(TX12)
            initializationFailure = UnsatisfiedLinkError("Missing native library")
        }
        val source = DesktopJoystickSource(backend)
        source.connect()
        val polling = launch { source.runPolling() }
        try {
            await { source.state.value.status == JoystickStatus.Error }
            assertEquals("Missing native library", source.state.value.errorMessage)
            assertEquals(0, backend.closeCount)
            delay(30)
            assertEquals(JoystickStatus.Error, source.state.value.status)
            assertEquals(1, backend.initializeCount)

            backend.initializationFailure = null
            source.connect()
            await { source.state.value.sampleCount > 0 }
            assertEquals(2, backend.initializeCount)
        } finally {
            source.close()
            polling.join()
        }
        assertEquals(1, backend.closeCount)
    }

    @Test
    fun pollingFailureClearsChannelsAndReleasesTheRuntimeBeforeRetry() = runBlocking {
        val backend = FakeBackend().apply { available = listOf(TX12) }
        val source = DesktopJoystickSource(backend)
        source.connect()
        val polling = launch { source.runPolling() }
        try {
            await { source.state.value.sampleCount > 0 }
            backend.pollFailure = IllegalStateException("Native device failure")
            await { source.state.value.status == JoystickStatus.Error }
            assertEquals(0, source.state.value.channels.axisCount)
            assertEquals(1, backend.closeCount)
            assertTrue(source.devices.value.isEmpty())

            backend.pollFailure = null
            source.connect()
            await { source.state.value.sampleCount > 0 }
            assertEquals(2, backend.initializeCount)
        } finally {
            source.close()
            polling.join()
        }
        assertEquals(2, backend.closeCount)
    }

    @Test
    fun reentrantDisconnectDuringConnectingDoesNotStartAStaleConnection() = runBlocking {
        val backend = FakeBackend().apply { available = listOf(TX12) }
        val source = DesktopJoystickSource(backend)
        var sawConnecting = false
        val collector = launch(Dispatchers.Unconfined) {
            source.state.collect {
                if (it.status == JoystickStatus.Connecting) {
                    sawConnecting = true
                    source.disconnect()
                }
            }
        }
        source.connect()
        val polling = launch { source.runPolling() }
        try {
            await { sawConnecting && source.state.value.status == JoystickStatus.Disconnected }
            assertEquals(0, backend.initializeCount)
            assertEquals(0, backend.readCount)
        } finally {
            source.close()
            polling.join()
            collector.cancelAndJoin()
        }
    }

    @Test
    fun disconnectRequestedDuringReadDiscardsTheReturnedSample() = runBlocking {
        val backend = FakeBackend().apply { available = listOf(TX12) }
        val source = DesktopJoystickSource(backend)
        val observed = mutableListOf<JoystickState>()
        val collector = launch(Dispatchers.Unconfined) { source.state.collect { observed.add(it) } }
        backend.onRead = { source.disconnect() }
        source.connect()
        val polling = launch { source.runPolling() }
        try {
            await { backend.readCount > 0 && source.state.value.status == JoystickStatus.Disconnected }
            assertTrue(observed.all { it.sampleCount == 0L })
            assertEquals(0, source.state.value.channels.axisCount)
        } finally {
            source.close()
            polling.join()
            collector.cancelAndJoin()
        }
    }

    @Test
    fun virtualMachineFailuresAreNotConvertedIntoInputErrors() = runBlocking {
        val backend = FakeBackend().apply { initializationFailure = TestVmFailure() }
        val source = DesktopJoystickSource(backend)
        source.connect()
        assertFailsWith<TestVmFailure> { source.runPolling() }
        assertEquals(0, backend.closeCount)
    }

    @Test
    fun recognizesOnlyTx12NamesOrTheKnownUsbGuid() {
        assertTrue(TX12.isTx12())
        assertTrue(DesktopJoystickDevice(0, "TX12").isTx12())
        assertTrue(DesktopJoystickDevice(0, "RadioMaster-TX12 MkII").isTx12())
        assertTrue(DesktopJoystickDevice(0, "Generic USB controller", "0300000009120000544F000000010000").isTx12())
        assertFalse(DesktopJoystickDevice(0, "TX123").isTx12())
        assertFalse(DesktopJoystickDevice(0, "OpenTX Joystick").isTx12())
        assertFalse(DesktopJoystickDevice(0, "Xbox controller", "030000005e0400008e02000000010000").isTx12())
    }

    private suspend fun await(condition: () -> Boolean) {
        withTimeout(2_000) {
            while (!condition()) delay(1)
        }
    }

    private class TestVmFailure : VirtualMachineError("Fatal VM failure")

    private class FakeBackend : DesktopJoystickBackend {
        var available: List<DesktopJoystickDevice> = emptyList()
        var sample: DesktopJoystickSample? = DesktopJoystickSample(floatArrayOf(0.5f, -0.5f), booleanArrayOf(true))
        var initializationFailure: Throwable? = null
        var pollFailure: Throwable? = null
        var onRead: (() -> Unit)? = null
        var initializeCount = 0
        var closeCount = 0
        var readCount = 0
        val callThreads = mutableListOf<Thread>()

        override fun initialize() {
            callThreads.add(Thread.currentThread())
            initializeCount++
            initializationFailure?.let { throw it }
        }

        override fun pollEvents() {
            callThreads.add(Thread.currentThread())
            pollFailure?.let { throw it }
        }

        override fun listDevices(): List<DesktopJoystickDevice> {
            callThreads.add(Thread.currentThread())
            return available
        }

        override fun read(index: Int): DesktopJoystickSample? {
            callThreads.add(Thread.currentThread())
            readCount++
            onRead?.invoke()
            return sample
        }

        override fun close() {
            callThreads.add(Thread.currentThread())
            closeCount++
        }
    }

    private companion object {
        val TX12 = DesktopJoystickDevice(2, "Generic Radiomaster TX12 Joystick")
    }
}
