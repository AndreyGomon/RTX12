package io.github.andreygomon.rtx12.joystick.linux

import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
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
