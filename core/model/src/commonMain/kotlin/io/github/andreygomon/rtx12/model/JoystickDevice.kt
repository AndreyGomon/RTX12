package io.github.andreygomon.rtx12.model

/** IDs and channel names describe the current platform, not a portable RC mapping. */
data class JoystickDevice(
    val id: String,
    val name: String,
    val axisNames: List<String> = emptyList(),
    val buttonNames: List<String> = emptyList(),
)
