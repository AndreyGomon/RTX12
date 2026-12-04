package io.github.andreygomon.rtx12.model

enum class JoystickStatus {
    Disconnected,
    Connecting,
    Connected,
    Error,
}

/** A platform-neutral snapshot; sampleTimeMs uses the source's monotonic clock. */
data class JoystickState(
    val status: JoystickStatus = JoystickStatus.Disconnected,
    val device: JoystickDevice? = null,
    val channels: RcChannels = RcChannels(),
    val sampleTimeMs: Long? = null,
    val sampleCount: Long = 0L,
    val errorMessage: String? = null,
) {
    fun axis(index: Int): Float = channels.axis(index)
    fun button(index: Int): Boolean = channels.button(index)
}
