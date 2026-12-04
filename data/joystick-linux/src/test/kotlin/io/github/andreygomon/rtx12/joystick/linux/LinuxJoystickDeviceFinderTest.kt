package io.github.andreygomon.rtx12.joystick.linux

import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.Rule
import org.junit.rules.TemporaryFolder

class LinuxJoystickDeviceFinderTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    @Test
    fun findsTx12EvenWhenItIsNotJs0() {
        addJoystick(0, vendor = "045e", product = "028e")
        addJoystick(2, vendor = "1209", product = "4F54")

        assertEquals(devPath(2), finder().findTx12())
    }

    @Test
    fun doesNotSelectUnrelatedJoystick() {
        addJoystick(0, vendor = "045e", product = "028e")
        assertNull(finder().findTx12())
    }

    @Test
    fun prefersLowestNumericDeviceIndex() {
        addJoystick(10, vendor = "1209", product = "4f54")
        addJoystick(2, vendor = "1209", product = "4f54")

        assertEquals(devPath(2), finder().findTx12())
    }

    @Test
    fun ignoresEntriesWithoutMatchingIdentityOrName() {
        addJoystick(1, vendor = "1209", product = "ffff")
        addJoystick(4, vendor = "1209", product = "4f54", name = "js4-backup")

        assertNull(finder().findTx12())
    }

    @Test
    fun missingSysfsDirectoryReturnsNull() {
        assertNull(finder().findTx12())
    }

    @Test
    fun detectsRemovalAndNewJoystickNumber() {
        addJoystick(0, vendor = "1209", product = "4f54")
        val oldDevice = finder().findTx12Device()!!

        assertTrue(finder().isCurrent(oldDevice))

        // Simulate the input sysfs entry vanishing during USB disconnect.
        val oldSysfs = sysInput().resolve("js0")
        Files.delete(oldSysfs.resolve("device/id/vendor"))
        Files.delete(oldSysfs.resolve("device/id/product"))
        Files.delete(oldSysfs.resolve("device/id"))
        Files.delete(oldSysfs.resolve("device"))
        Files.delete(oldSysfs)
        Files.delete(devInput().resolve("js0"))

        assertFalse(finder().isCurrent(oldDevice))
        assertNull(finder().findTx12Device())

        addJoystick(3, vendor = "1209", product = "4f54")
        assertEquals(devPath(3), finder().findTx12Device()?.path)
        assertFalse(finder().isCurrent(oldDevice))
    }

    @Test
    fun detectsSameJsNameReusedByANewInputInstance() {
        val root = sysInput()
        Files.createDirectories(root)

        fun addSysfsInputInstance(name: String): Path {
            val target = root.resolve(name).resolve("js0")
            val id = target.resolve("device/id")
            Files.createDirectories(id)
            Files.writeString(id.resolve("vendor"), "1209\n")
            Files.writeString(id.resolve("product"), "4f54\n")
            return target
        }

        val first = addSysfsInputInstance("input99")
        val link = root.resolve("js0")
        Files.createSymbolicLink(link, first)

        Files.createDirectories(devInput())
        Files.createFile(devInput().resolve("js0"))
        val oldDevice = finder().findTx12Device()!!
        assertTrue(finder().isCurrent(oldDevice))

        val second = addSysfsInputInstance("input100")
        Files.delete(link)
        Files.createSymbolicLink(link, second)

        // The /dev/input/js0 name did not change, but sysfs identity did.
        assertFalse(finder().isCurrent(oldDevice))
        val replacement = finder().findTx12Device()!!
        assertEquals(devPath(0), replacement.path)
        assertTrue(finder().isCurrent(replacement))
    }

    @Test
    fun manualPathRequiresAnExistingDeviceFile() {
        val path = devPath(4)
        assertNull(finder().findManualDevice(path))

        addJoystick(4, vendor = "0000", product = "0000")
        assertEquals(path, finder().findManualDevice(path)?.path)

        Files.delete(Path.of(path))
        assertNull(finder().findManualDevice(path))
    }

    private fun finder(): LinuxJoystickDeviceFinder =
        LinuxJoystickDeviceFinder(sysInputDirectory = sysInput(), devInputDirectory = devInput())

    private fun sysInput(): Path = temporaryFolder.root.toPath().resolve("sys/class/input")

    private fun devInput(): Path = temporaryFolder.root.toPath().resolve("dev/input")

    private fun devPath(index: Int): String = devInput().resolve("js$index").toString()

    private fun addJoystick(
        index: Int,
        vendor: String,
        product: String,
        name: String = "js$index",
    ) {
        val id = sysInput().resolve(name).resolve("device/id")
        Files.createDirectories(id)
        Files.writeString(id.resolve("vendor"), "$vendor\n")
        Files.writeString(id.resolve("product"), "$product\n")
        Files.createDirectories(devInput())
        Files.createFile(devInput().resolve("js$index"))
    }
}
