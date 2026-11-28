package io.github.andreygomon.rtx12.joystick.linux

import java.nio.file.Files
import java.nio.file.Path

/**
 * Resolves the Linux joystick node for the RadioMaster TX12 USB HID device.
 *
 * /dev/input/jsN numbering is not stable across reboots or device connections.
 * sysfs associates each jsN entry with the corresponding input device identity.
 */
internal class LinuxJoystickDeviceFinder(
    private val sysInputDirectory: Path = Path.of("/sys/class/input"),
    private val devInputDirectory: Path = Path.of("/dev/input"),
) {
    fun findTx12(): String? {
        if (!Files.isDirectory(sysInputDirectory)) return null

        Files.newDirectoryStream(sysInputDirectory, "js*").use { devices ->
            return devices.asSequence()
                .filter { it.fileName.toString().matches(JOYSTICK_NAME) }
                .sortedBy { it.fileName.toString().substring(2).toInt() }
                .firstOrNull(::isTx12)
                ?.let { devInputDirectory.resolve(it.fileName).toString() }
        }
    }

    private fun isTx12(device: Path): Boolean {
        val idDirectory = device.resolve("device/id")
        return readHexId(idDirectory.resolve("vendor")) == VENDOR_ID &&
            readHexId(idDirectory.resolve("product")) == PRODUCT_ID
    }

    private fun readHexId(path: Path): Int? =
        runCatching { Files.readString(path).trim().toIntOrNull(16) }.getOrNull()

    private companion object {
        val JOYSTICK_NAME = Regex("js\\d+")
        const val VENDOR_ID = 0x1209
        const val PRODUCT_ID = 0x4F54
    }
}
