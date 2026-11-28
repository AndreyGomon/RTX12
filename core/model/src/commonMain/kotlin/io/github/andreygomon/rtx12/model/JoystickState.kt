package io.github.andreygomon.rtx12.model

enum class JoystickStatus {
    Disconnected,
    Connecting,
    Connected,
    Error,
}

/**
 * Values come directly from the Linux joystick API, without calibration.
 * Linux typically reports signed 16-bit axis positions (-32767..32767).
 */
data class JoystickState(
    val status: JoystickStatus = JoystickStatus.Disconnected,
    val devicePath: String = "/dev/input/js0",
    val axes: List<Int> = emptyList(),
    val buttons: List<Boolean> = emptyList(),
    val lastEventTimeMs: Long? = null,
    val eventCount: Long = 0L,
    val errorMessage: String? = null,
) {
    fun axis(index: Int): Int = axes.getOrElse(index) { 0 }
    fun button(index: Int): Boolean = buttons.getOrElse(index) { false }
}
