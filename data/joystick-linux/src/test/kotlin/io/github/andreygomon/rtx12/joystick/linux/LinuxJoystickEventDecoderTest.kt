package io.github.andreygomon.rtx12.joystick.linux

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class LinuxJoystickEventDecoderTest {
    @Test
    fun decodesSignedAxisValue() {
        val event = LinuxJoystickEventDecoder.decode(
            eventBytes(timeMs = 500, value = -12345, type = 2, number = 3),
        )!!

        assertEquals(500L, event.timeMs)
        assertEquals(-12345, event.value)
        assertEquals(LinuxJoystickEventType.Axis, event.type)
        assertEquals(3, event.number)
        assertFalse(event.isInitial)
    }

    @Test
    fun removesInitialFlagWithoutLosingEventType() {
        val event = LinuxJoystickEventDecoder.decode(
            eventBytes(timeMs = -1, value = 32767, type = 0x82, number = 1),
        )!!

        assertEquals(0xFFFF_FFFFL, event.timeMs)
        assertEquals(LinuxJoystickEventType.Axis, event.type)
        assertTrue(event.isInitial)
    }

    @Test
    fun decodesButtonEvents() {
        val event = LinuxJoystickEventDecoder.decode(
            eventBytes(timeMs = 0, value = 1, type = 0x81, number = 23),
        )!!

        assertEquals(LinuxJoystickEventType.Button, event.type)
        assertEquals(23, event.number)
        assertTrue(event.isInitial)
    }

    @Test
    fun ignoresUnknownEventTypes() {
        assertNull(LinuxJoystickEventDecoder.decode(eventBytes(0, 0, 0x7F, 0)))
    }

    @Test
    fun rejectsIncompleteEvents() {
        assertFailsWith<IllegalArgumentException> {
            LinuxJoystickEventDecoder.decode(ByteArray(7))
        }
    }

    private fun eventBytes(timeMs: Int, value: Int, type: Int, number: Int): ByteArray =
        ByteBuffer.allocate(LinuxJoystickEventDecoder.EVENT_SIZE)
            .order(ByteOrder.nativeOrder())
            .putInt(timeMs)
            .putShort(value.toShort())
            .put(type.toByte())
            .put(number.toByte())
            .array()
}
