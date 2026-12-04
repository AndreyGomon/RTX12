package io.github.andreygomon.rtx12.joystick.linux

import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.BasicFileAttributes

/**
 * A particular Linux input device instance. Both the js node and the sysfs
 * input instance can change when the same USB controller is reconnected.
 */
internal data class LinuxJoystickDevice(
    val path: String,
    val fileKey: String?,
    val sysfsTarget: String?,
)

/**
 * Finds RadioMaster TX12 by VID/PID, regardless of its /dev/input/jsN number.
 * Uses sysfs from the kernel, with no fixed USB-port or device-index assumptions.
 */
internal class LinuxJoystickDeviceFinder(
    private val sysInputDirectory: Path = Path.of("/sys/class/input"),
    private val devInputDirectory: Path = Path.of("/dev/input"),
) {
    fun findTx12(): String? = findTx12Device()?.path

    fun findTx12Device(): LinuxJoystickDevice? {
        if (!Files.isDirectory(sysInputDirectory)) return null

        return runCatching {
            Files.newDirectoryStream(sysInputDirectory, "js*").use { entries ->
                entries.asSequence()
                    .filter { it.fileName.toString().matches(JOYSTICK_NAME) }
                    .sortedBy { it.fileName.toString().substring(2).toInt() }
                    .firstNotNullOfOrNull { entry ->
                        if (!isTx12(entry)) return@firstNotNullOfOrNull null
                        snapshot(devInputDirectory.resolve(entry.fileName), entry)
                    }
            }
        }.getOrNull()
    }

    /** Manually entered paths are allowed without VID/PID checks. */
    fun findManualDevice(path: String): LinuxJoystickDevice? =
        runCatching { snapshot(Path.of(path), null) }.getOrNull()

    /**
     * Detects removal and replacement even if the new device reuses js0.
     * For USB auto-detection, the sysfs instance must still match the original.
     */
    fun isCurrent(device: LinuxJoystickDevice): Boolean {
        val node = Path.of(device.path)
        val sysfs = device.sysfsTarget?.let {
            sysInputDirectory.resolve(node.fileName.toString())
        }
        if (sysfs != null && !isTx12(sysfs)) return false

        return snapshot(node, sysfs) == device
    }

    private fun snapshot(node: Path, sysfs: Path?): LinuxJoystickDevice? {
        if (!Files.exists(node)) return null
        return runCatching {
            LinuxJoystickDevice(
                path = node.toString(),
                fileKey = Files.readAttributes(node, BasicFileAttributes::class.java)
                    .fileKey()?.toString(),
                sysfsTarget = sysfs?.toRealPath()?.toString(),
            )
        }.getOrNull()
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
