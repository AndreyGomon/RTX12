package io.github.andreygomon.rtx12.joystick.linux

import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Linux joystick API:
 * struct js_event { __u32 time; __s16 value; __u8 type; __u8 number; }
 * A single event always occupies eight bytes.
 *
 * JS_EVENT_INIT (0x80) is a flag; the base type is BUTTON (1) or AXIS (2).
 */
internal object LinuxJoystickEventDecoder {
    const val EVENT_SIZE = 8

    fun decode(bytes: ByteArray): LinuxJoystickEvent? {
        require(bytes.size == EVENT_SIZE) { "Expected exactly $EVENT_SIZE bytes" }

        val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.nativeOrder())
        val timeMs = buffer.int.toLong() and 0xFFFF_FFFFL
        val value = buffer.short.toInt()
        val rawType = buffer.get().toInt() and 0xFF
        val number = buffer.get().toInt() and 0xFF

        val type = when (rawType and 0x7F) {
            1 -> LinuxJoystickEventType.Button
            2 -> LinuxJoystickEventType.Axis
            else -> return null
        }

        return LinuxJoystickEvent(
            timeMs = timeMs,
            value = value,
            type = type,
            number = number,
            isInitial = (rawType and 0x80) != 0,
        )
    }
}

internal enum class LinuxJoystickEventType {
    Button,
    Axis,
}

internal data class LinuxJoystickEvent(
    val timeMs: Long,
    val value: Int,
    val type: LinuxJoystickEventType,
    val number: Int,
    val isInitial: Boolean,
)
