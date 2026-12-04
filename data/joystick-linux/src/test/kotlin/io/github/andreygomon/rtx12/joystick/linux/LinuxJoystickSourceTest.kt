package io.github.andreygomon.rtx12.joystick.linux

import io.github.andreygomon.rtx12.model.JoystickState
import io.github.andreygomon.rtx12.model.JoystickStatus
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assume.assumeNoException
import org.junit.Assume.assumeTrue

class LinuxJoystickSourceTest {
    @Test
    fun partialAndInitialEventsProduceNormalizedSnapshots() = runBlocking {
        withSource { source, fifo ->
            source.connect(fifo.path.toString())
            source.awaitConnected(fifo.path)
            val startedAt = System.nanoTime() / 1_000_000
            val partial = event(time = -1, value = -32768, type = 0x82, number = 1)
            fifo.write(partial.copyOfRange(0, 3))
            awaitBlockedRead()
            assertEquals(0L, source.state.value.sampleCount)

            fifo.write(partial.copyOfRange(3, partial.size))
            fifo.write(event(value = 32767, number = 0))
            fifo.write(event(value = -12345, number = 3))
            fifo.write(event(value = 1, type = 0x81, number = 2))
            val pressed = source.awaitState { it.sampleCount == 4L }

            assertEquals(JoystickStatus.Connected, pressed.status)
            assertContentEquals(floatArrayOf(1f, -1f, 0f, -12345 / 32767f), pressed.channels.axes)
            assertContentEquals(booleanArrayOf(false, false, true), pressed.channels.buttons)
            assertTrue(assertNotNull(pressed.sampleTimeMs) >= startedAt)

            fifo.write(event(value = 99, type = 0x7f))
            fifo.write(event(value = 0, type = 1, number = 2))
            val released = source.awaitState { it.sampleCount == 5L }
            assertContentEquals(pressed.channels.axes, released.channels.axes)
            assertContentEquals(booleanArrayOf(false, false, false), released.channels.buttons)
            assertTrue(assertNotNull(released.sampleTimeMs) >= assertNotNull(pressed.sampleTimeMs))
        }
    }

    @Test
    fun disconnectCompletesBlockedReaderWhileWriterRemainsOpen() = runBlocking {
        withSource { source, fifo ->
            source.connect(fifo.path.toString())
            source.awaitConnected(fifo.path)
            val reader = source.readerJob()
            fifo.write(event(value = 32767))
            source.awaitState { it.sampleCount == 1L }
            awaitBlockedRead()

            boundedCall { source.disconnect() }
            withTimeout(TIMEOUT_MS) { reader.join() }

            assertTrue(fifo.isOpen)
            assertReset(source.state.value, fifo.path)
        }
    }

    @Test
    fun closeCompletesBlockedReaderAndPreventsReconnection() = runBlocking {
        withSource { source, fifo ->
            source.connect(fifo.path.toString())
            source.awaitConnected(fifo.path)
            val reader = source.readerJob()
            awaitBlockedRead()

            boundedCall { source.close() }
            withTimeout(TIMEOUT_MS) { reader.join() }

            assertTrue(fifo.isOpen)
            assertReset(source.state.value, fifo.path)
            source.connect(fifo.path.toString())
            assertReset(source.state.value, fifo.path)
            assertTrue(source.sourceJob().children.none())
            boundedCall { source.close() }
        }
    }

    @Test
    fun reconnectCompletesOldReaderAndResetsChannels() = runBlocking {
        withSource { source, first ->
            Fifo(first.path.resolveSibling("second")).use { second ->
                source.connect(first.path.toString())
                source.awaitConnected(first.path)
                val oldReader = source.readerJob()
                first.write(event(value = 32767, number = 3))
                source.awaitState { it.sampleCount == 1L }
                awaitBlockedRead()

                boundedCall { source.connect(second.path.toString()) }
                withTimeout(TIMEOUT_MS) { oldReader.join() }
                val connected = source.awaitConnected(second.path)

                assertTrue(first.isOpen)
                assertEquals(0L, connected.sampleCount)
                assertEquals(0, connected.channels.axisCount)
                assertEquals(0, connected.channels.buttonCount)
                assertNull(connected.sampleTimeMs)
                first.write(event(value = 32767, number = 5))
                second.write(event(value = -32768))
                val current = source.awaitState { it.sampleCount == 1L }
                assertEquals(second.path.toString(), current.device?.id)
                assertContentEquals(floatArrayOf(-1f), current.channels.axes)
            }
        }
    }

    @Test
    fun truncatedEventAtEndOfStreamDisconnectsWithoutPublishingIt() = runBlocking {
        withSource { source, fifo ->
            source.connect(fifo.path.toString())
            source.awaitConnected(fifo.path)
            val reader = source.readerJob()
            fifo.write(event(value = 32767))
            source.awaitState { it.sampleCount == 1L }
            fifo.write(event(value = -32768).copyOfRange(0, 3))

            fifo.close()
            withTimeout(TIMEOUT_MS) { reader.join() }

            assertReset(source.state.value, fifo.path)
        }
    }

    private suspend fun withSource(block: suspend (LinuxJoystickSource, Fifo) -> Unit) {
        assumeTrue("FIFO regression tests require Linux", System.getProperty("os.name").startsWith("Linux"))
        val directory = Files.createTempDirectory("rtx12-source-test-")
        try {
            Fifo(directory.resolve("first")).use { fifo ->
                val source = LinuxJoystickSource()
                try {
                    block(source, fifo)
                } finally {
                    // Release any native read before cleanup, including when an assertion fails.
                    fifo.close()
                    boundedCall { source.close() }
                }
            }
        } finally {
            directory.toFile().deleteRecursively()
        }
    }

    private suspend fun LinuxJoystickSource.awaitConnected(path: Path): JoystickState =
        awaitState { it.status == JoystickStatus.Connected && it.device?.id == path.toString() }

    private suspend fun LinuxJoystickSource.awaitState(predicate: (JoystickState) -> Boolean): JoystickState =
        withTimeout(TIMEOUT_MS) { state.first(predicate) }

    private fun assertReset(state: JoystickState, path: Path) {
        assertEquals(JoystickStatus.Disconnected, state.status)
        assertEquals(path.toString(), state.device?.id)
        assertEquals(0L, state.sampleCount)
        assertEquals(0, state.channels.axisCount)
        assertEquals(0, state.channels.buttonCount)
        assertNull(state.sampleTimeMs)
        assertNull(state.errorMessage)
    }

    // State alone cannot detect a leaked reader: inspect only its owning Job for completion.
    private fun LinuxJoystickSource.sourceJob(): Job {
        val field = LinuxJoystickSource::class.java.getDeclaredField("scope").apply { isAccessible = true }
        return (field.get(this) as CoroutineScope).coroutineContext[Job]!!
    }

    private fun LinuxJoystickSource.readerJob(): Job = sourceJob().children.single()

    private suspend fun awaitBlockedRead() {
        withTimeout(TIMEOUT_MS) {
            while (Thread.getAllStackTraces().values.none { trace ->
                    trace.any { it.className == LinuxJoystickSource::class.java.name && it.methodName == "readEvents" } &&
                        trace.any { it.isNativeMethod && it.methodName.startsWith("read") &&
                            (it.className.startsWith("sun.nio.ch.") || it.className == "java.io.FileInputStream") }
                }) {
                delay(5)
            }
        }
    }

    private fun boundedCall(action: () -> Unit) {
        val task = FutureTask<Unit> { action() }
        thread(name = "joystick-test-call", isDaemon = true) { task.run() }
        try {
            task.get(TIMEOUT_MS, TimeUnit.MILLISECONDS)
        } finally {
            task.cancel(true)
        }
    }

    private fun event(time: Int = 0, value: Int, type: Int = 2, number: Int = 0): ByteArray =
        ByteBuffer.allocate(LinuxJoystickEventDecoder.EVENT_SIZE)
            .order(ByteOrder.nativeOrder())
            .putInt(time)
            .putShort(value.toShort())
            .put(type.toByte())
            .put(number.toByte())
            .array()

    private class Fifo(val path: Path) : AutoCloseable {
        private val writer: FileChannel
        val isOpen: Boolean get() = writer.isOpen

        init {
            val process = try {
                ProcessBuilder("mkfifo", path.toString()).start()
            } catch (exception: IOException) {
                assumeNoException("mkfifo must be available", exception)
                throw exception
            }
            if (!process.waitFor(TIMEOUT_MS, TimeUnit.MILLISECONDS)) {
                process.destroyForcibly()
                throw AssertionError("mkfifo timed out")
            }
            assertEquals(0, process.exitValue(), "mkfifo failed")
            // O_RDWR avoids a blocking open and keeps EOF from ending the reader under test.
            writer = FileChannel.open(path, StandardOpenOption.READ, StandardOpenOption.WRITE)
        }

        fun write(bytes: ByteArray) {
            val buffer = ByteBuffer.wrap(bytes)
            while (buffer.hasRemaining()) writer.write(buffer)
        }

        override fun close() {
            writer.close()
        }
    }

    private companion object {
        const val TIMEOUT_MS = 3_000L
    }
}
