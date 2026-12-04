package io.github.andreygomon.rtx12.joystick

import io.github.andreygomon.rtx12.model.JoystickDevice
import io.github.andreygomon.rtx12.model.RcChannels
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class GamepadReaderTest {
    @Test
    fun connectionNeedsASampleBeforeRawInputIsValidAndButtonMaskKeepsBit31() {
        val source = FakeSource()
        val scope = CoroutineScope(Job() + Dispatchers.Unconfined)
        val reader = JoystickGamepadReader(source, scope)
        try {
            reader.start()
            assertTrue(reader.connectionState.value)
            assertFalse(reader.rawInputFlow.value.valid)
            val buttons = BooleanArray(34).apply { this[0] = true; this[31] = true; this[33] = true }
            source.sample(RcChannels(floatArrayOf(-0.5f, 1f), buttons))
            val raw = reader.rawInputFlow.value
            assertTrue(raw.valid)
            assertEquals(source.state.value.connectionId, raw.session)
            assertEquals(Int.MIN_VALUE or 1, raw.switches)
            raw.axes[0] = 0f
            assertEquals(-0.5f, reader.rawInputFlow.value.axes[0])
        } finally {
            reader.close()
            scope.cancel()
        }
    }

    @Test
    fun stopClearsInputAndRestartUsesANewConnectionWhileCloseIsTerminal() {
        val source = FakeSource()
        val scope = CoroutineScope(Job() + Dispatchers.Unconfined)
        val reader = JoystickGamepadReader(source, scope)
        try {
            reader.start()
            reader.start()
            assertEquals(1, source.connectCount)
            source.sample(RcChannels(floatArrayOf(1f), booleanArrayOf(true)))
            val previousSession = reader.rawInputFlow.value.session
            reader.stop()
            assertFalse(reader.connectionState.value)
            assertFalse(reader.rawInputFlow.value.valid)
            assertEquals(0, reader.rawInputFlow.value.axes.size)
            assertEquals(0, reader.rawInputFlow.value.switches)
            reader.start()
            assertEquals(2, source.connectCount)
            assertTrue(reader.rawInputFlow.value.session > previousSession)
            assertFalse(reader.rawInputFlow.value.valid)
            reader.close()
            reader.close()
            reader.start()
            reader.stop()
            assertEquals(1, source.closeCount)
            assertEquals(2, source.connectCount)
            assertFalse(reader.connectionState.value)
            assertFalse(reader.rawInputFlow.value.valid)
        } finally {
            reader.close()
            scope.cancel()
        }
    }

    @Test
    fun cancellingTheOwnerScopeDisconnectsAndClearsRawInput() {
        val source = FakeSource()
        val scope = CoroutineScope(Job() + Dispatchers.Unconfined)
        val reader = JoystickGamepadReader(source, scope)
        try {
            reader.start()
            source.sample(RcChannels(floatArrayOf(0.5f)))
            assertTrue(reader.rawInputFlow.value.valid)
            scope.cancel()
            assertEquals(1, source.disconnectCount)
            assertFalse(reader.connectionState.value)
            assertFalse(reader.rawInputFlow.value.valid)
        } finally {
            reader.close()
            scope.cancel()
        }
    }

    @Test
    fun reentrantStopFromRawCollectorCannotPublishConnectedAfterStop() {
        val source = FakeSource()
        val scope = CoroutineScope(Job() + Dispatchers.Unconfined)
        val reader = JoystickGamepadReader(source, scope)
        val observer = scope.launch {
            reader.rawInputFlow.collect { if (it.valid) reader.stop() }
        }
        try {
            reader.start()
            source.sample(RcChannels(floatArrayOf(1f)))
            assertEquals(1, source.disconnectCount)
            assertFalse(reader.connectionState.value)
            assertFalse(reader.rawInputFlow.value.valid)
        } finally {
            observer.cancel()
            reader.close()
            scope.cancel()
        }
    }

    private class FakeSource : JoystickSource {
        private val store = JoystickStateStore()
        override val state = store.state
        override val devices = MutableStateFlow(listOf(JoystickDevice("fake:1", "Controller")))
        var connectCount = 0
        var disconnectCount = 0
        var closeCount = 0

        override fun connect(deviceId: String?) {
            connectCount++
            store.beginConnection()?.let { store.connected(it, devices.value.single()) }
        }

        fun sample(channels: RcChannels) = store.sample(state.value.connectionId, channels, 42)

        override fun disconnect() {
            disconnectCount++
            store.disconnect()
        }

        override fun close() {
            closeCount++
            store.close()
        }
    }
}
