package io.github.andreygomon.rtx12.joystick

import io.github.andreygomon.rtx12.model.JoystickDevice
import io.github.andreygomon.rtx12.model.JoystickState
import io.github.andreygomon.rtx12.model.JoystickStatus
import io.github.andreygomon.rtx12.model.RcChannels
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class JoystickStateStoreTest {
    private val device = JoystickDevice("tx12", "RadioMaster TX12")
    private val channels = RcChannels(floatArrayOf(-0.5f, 1f), booleanArrayOf(true))

    @Test
    fun startsDisconnectedWithNoDeviceOrTelemetry() {
        assertEquals(JoystickState(), JoystickStateStore().state.value)
    }

    @Test
    fun connectedIsObservedBeforeAnySamples() {
        val store = JoystickStateStore()
        val observed = mutableListOf<JoystickState>()
        val collector = CoroutineScope(Dispatchers.Unconfined).launch(start = CoroutineStart.UNDISPATCHED) {
            store.state.collect { observed += it }
        }
        try {
            val id = assertNotNull(store.beginConnection())
            store.sample(id, channels, 100)
            assertEquals(JoystickState(status = JoystickStatus.Connecting, connectionId = id), store.state.value)

            assertTrue(store.connected(id, device))
            store.sample(id, channels, 101)
            store.sample(id, RcChannels(floatArrayOf(0f)), 102)

            assertEquals(
                listOf(
                    JoystickStatus.Disconnected,
                    JoystickStatus.Connecting,
                    JoystickStatus.Connected,
                    JoystickStatus.Connected,
                    JoystickStatus.Connected,
                ),
                observed.map { it.status },
            )
            assertEquals(listOf(0L, 0L, 0L, 1L, 2L), observed.map { it.sampleCount })
            assertEquals(listOf(0L, id, id, id, id), observed.map { it.connectionId })
            assertEquals(channels, observed[3].channels)
            assertEquals(101L, observed[3].sampleTimeMs)
            assertEquals(102L, observed[4].sampleTimeMs)
            assertEquals(device, observed[4].device)
        } finally {
            collector.cancel()
        }
    }

    @Test
    fun disconnectClearsTelemetryAndRejectsLateCallbacks() {
        val store = JoystickStateStore()
        val id = connectAndSample(store)

        store.disconnect()

        val disconnected = JoystickState(device = device, connectionId = id + 1)
        assertEquals(disconnected, store.state.value)
        assertFalse(store.isCurrent(id))
        assertStaleCallbacksIgnored(store, id, disconnected)
    }

    @Test
    fun failureClearsTelemetryAndRejectsLateCallbacks() {
        val store = JoystickStateStore()
        val id = connectAndSample(store)

        store.fail(id, "Device unplugged")

        val failed = JoystickState(
            status = JoystickStatus.Error,
            device = device,
            errorMessage = "Device unplugged",
            connectionId = id + 1,
        )
        assertEquals(failed, store.state.value)
        assertFalse(store.isCurrent(id))
        assertStaleCallbacksIgnored(store, id, failed)
    }

    @Test
    fun reconnectResetsPreviousStateAndRejectsPreviousConnection() {
        val store = JoystickStateStore()
        val oldId = connectAndSample(store)
        store.fail(oldId, "Disconnected")

        val newId = assertNotNull(store.beginConnection())
        val connecting = JoystickState(status = JoystickStatus.Connecting, connectionId = newId)
        assertEquals(connecting, store.state.value)
        assertStaleCallbacksIgnored(store, oldId, connecting)

        val replacement = JoystickDevice("replacement", "Another joystick")
        assertTrue(store.connected(newId, replacement))
        store.sample(newId, channels, 200)
        val current = store.state.value
        assertEquals(replacement, current.device)
        assertEquals(1L, current.sampleCount)
        assertEquals(200L, current.sampleTimeMs)
        assertNull(current.errorMessage)
        assertStaleCallbacksIgnored(store, oldId, current)
    }

    @Test
    fun beginningNewConnectionInvalidatesAnActiveConnection() {
        val store = JoystickStateStore()
        val oldId = connectAndSample(store)

        val newId = assertNotNull(store.beginConnection())

        assertTrue(store.isCurrent(newId))
        assertFalse(store.isCurrent(oldId))
        val connecting = JoystickState(status = JoystickStatus.Connecting, connectionId = newId)
        assertEquals(connecting, store.state.value)
        assertStaleCallbacksIgnored(store, oldId, connecting)
    }

    @Test
    fun reconnectChangesConnectedSnapshotEvenWhenIntermediateStatesAreMissed() {
        val store = JoystickStateStore()
        connectAndSample(store)
        val before = store.state.value

        // A slow StateFlow collector can see only these two otherwise identical snapshots.
        connectAndSample(store)
        val after = store.state.value

        assertEquals(JoystickStatus.Connected, before.status)
        assertEquals(JoystickStatus.Connected, after.status)
        assertNotEquals(before.connectionId, after.connectionId)
        assertNotEquals(before, after)
        assertEquals(before.copy(connectionId = after.connectionId), after)
    }

    @Test
    fun matchingDeviceDisconnectionResetsState() {
        val store = JoystickStateStore()
        val id = connectAndSample(store)

        store.disconnected(id)

        assertEquals(JoystickState(device = device, connectionId = id + 1), store.state.value)
        assertFalse(store.isCurrent(id))
    }

    @Test
    fun closeRejectsCallbacksAndAllFutureConnections() {
        val store = JoystickStateStore()
        val id = connectAndSample(store)

        store.close()

        val closed = JoystickState(device = device, connectionId = id + 1)
        assertEquals(closed, store.state.value)
        assertNull(store.beginConnection())
        assertStaleCallbacksIgnored(store, id, closed)
        store.close()
        assertEquals(closed, store.state.value)
        assertNull(store.beginConnection())
    }

    @Test
    fun synchronousDisconnectDuringConnectingInvalidatesReturnedGeneration() {
        val store = JoystickStateStore()
        val collector = CoroutineScope(Dispatchers.Unconfined).launch(start = CoroutineStart.UNDISPATCHED) {
            store.state.collect { state ->
                if (state.status == JoystickStatus.Connecting) store.disconnect()
            }
        }
        try {
            val id = assertNotNull(store.beginConnection())

            val disconnected = JoystickState(connectionId = id + 1)
            assertEquals(disconnected, store.state.value)
            assertFalse(store.isCurrent(id))
            assertStaleCallbacksIgnored(store, id, disconnected)
        } finally {
            collector.cancel()
        }
    }

    @Test
    fun synchronousDisconnectDuringConnectedPreventsSampling() {
        val store = JoystickStateStore()
        val collector = CoroutineScope(Dispatchers.Unconfined).launch(start = CoroutineStart.UNDISPATCHED) {
            store.state.collect { state ->
                if (state.status == JoystickStatus.Connected) store.disconnect()
            }
        }
        try {
            val id = assertNotNull(store.beginConnection())

            assertFalse(store.connected(id, device))
            store.sample(id, channels, 100)

            assertEquals(JoystickState(device = device, connectionId = id + 1), store.state.value)
            assertFalse(store.isCurrent(id))
        } finally {
            collector.cancel()
        }
    }

    private fun connectAndSample(store: JoystickStateStore): Long {
        val id = assertNotNull(store.beginConnection())
        assertTrue(store.connected(id, device))
        store.sample(id, channels, 100)
        assertEquals(1L, store.state.value.sampleCount)
        return id
    }

    private fun assertStaleCallbacksIgnored(store: JoystickStateStore, id: Long, expected: JoystickState) {
        assertFalse(store.isCurrent(id))
        assertFalse(store.connected(id, JoystickDevice("stale", "Stale device")))
        assertEquals(expected, store.state.value)
        store.sample(id, RcChannels(floatArrayOf(1f)), 999)
        assertEquals(expected, store.state.value)
        store.fail(id, "Late failure")
        assertEquals(expected, store.state.value)
        store.disconnected(id)
        assertEquals(expected, store.state.value)
    }
}
