package io.github.andreygomon.rtx12.joystick.desktop

import io.github.andreygomon.rtx12.model.JoystickDevice

/** All operations, including failed initialization cleanup, belong to the polling thread. */
internal interface DesktopJoystickBackend {
    /** Releases any partially acquired resources before throwing. */
    fun initialize()
    fun pollEvents()
    fun listDevices(): List<DesktopJoystickDevice>
    fun read(index: Int): DesktopJoystickSample?
    fun close()
}

internal data class DesktopJoystickDevice(
    val index: Int,
    val name: String,
    val guid: String? = null,
) {
    val id: String get() = "glfw:$index"
    fun toDevice(): JoystickDevice = JoystickDevice(id = id, name = name)

    fun isTx12(): Boolean = TX12_NAME.containsMatchIn(name) ||
        guid?.let(TX12_USB_GUID::matches) == true

    private companion object {
        val TX12_NAME = Regex("(?:^|[^a-z0-9])tx12(?:$|[^a-z0-9])", RegexOption.IGNORE_CASE)

        // SDL-compatible USB GUID: vendor 1209, product 4f54, optional device revision.
        // GLFW can instead derive a GUID from the name, so the name match is also needed.
        val TX12_USB_GUID = Regex("0300000009120000544f0000[0-9a-f]{4}0000", RegexOption.IGNORE_CASE)
    }
}

/** Arrays may be reused by a backend; the source takes an immutable RcChannels snapshot. */
internal data class DesktopJoystickSample(val axes: FloatArray, val buttons: BooleanArray)
