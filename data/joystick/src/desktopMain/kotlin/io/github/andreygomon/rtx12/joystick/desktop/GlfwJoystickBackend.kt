package io.github.andreygomon.rtx12.joystick.desktop

import org.lwjgl.glfw.GLFW
import org.lwjgl.system.MemoryStack
import org.lwjgl.system.MemoryUtil

/** Owns one GLFW initialization and never terminates a runtime initialized elsewhere. */
internal class GlfwJoystickBackend : DesktopJoystickBackend {
    private var initialized = false
    private var ownerThread: Thread? = null

    override fun initialize() {
        check(!initialized) { "GLFW backend is already initialized" }
        GlfwRuntimeOwnership.acquire(this)
        try {
            // GLFW has no initialization query. GetPlatform returns zero/NOT_INITIALIZED
            // before initialization; a nonzero platform means somebody else owns GLFW.
            val existingPlatform = GLFW.glfwGetPlatform()
            val existingError = takeError()
            check(existingPlatform == 0) { "GLFW уже используется другим владельцем." }
            check(existingError == null || existingError.code == GLFW.GLFW_NOT_INITIALIZED) {
                existingError?.message.orEmpty()
            }
            check(GLFW.glfwInit()) { takeError()?.message ?: "Не удалось инициализировать GLFW." }
            ownerThread = Thread.currentThread()
            initialized = true
        } finally {
            // GLFW itself cleans up an unsuccessful glfwInit. Do not terminate an
            // existing runtime when initialization was refused or native loading failed.
            if (!initialized) GlfwRuntimeOwnership.release(this)
        }
    }

    override fun pollEvents() {
        checkOwner()
        GLFW.glfwPollEvents()
        checkError()
    }

    override fun listDevices(): List<DesktopJoystickDevice> {
        checkOwner()
        return buildList {
            for (index in GLFW.GLFW_JOYSTICK_1..GLFW.GLFW_JOYSTICK_LAST) {
                val present = GLFW.glfwJoystickPresent(index)
                checkError()
                if (!present) continue
                val name = GLFW.glfwGetJoystickName(index)
                checkError()
                val guid = GLFW.glfwGetJoystickGUID(index)
                checkError()
                if (name != null) add(DesktopJoystickDevice(index, name, guid))
            }
        }
    }

    override fun read(index: Int): DesktopJoystickSample? {
        checkOwner()
        val axesBuffer = GLFW.glfwGetJoystickAxes(index)
        checkError()
        // Copy before another GLFW call can discover that this device was disconnected.
        // GLFW also returns a null array for a present joystick with zero channels.
        val axes = if (axesBuffer != null) {
            FloatArray(axesBuffer.remaining()) { axesBuffer.get(axesBuffer.position() + it) }
        } else if (isPresent(index)) {
            floatArrayOf()
        } else {
            return null
        }
        val buttonsBuffer = GLFW.glfwGetJoystickButtons(index)
        checkError()
        val buttons = if (buttonsBuffer != null) {
            BooleanArray(buttonsBuffer.remaining()) {
                buttonsBuffer.get(buttonsBuffer.position() + it).toInt() == GLFW.GLFW_PRESS
            }
        } else if (isPresent(index)) {
            booleanArrayOf()
        } else {
            return null
        }
        return DesktopJoystickSample(axes, buttons)
    }

    override fun close() {
        if (!initialized) return
        checkOwner()
        try {
            GLFW.glfwTerminate()
        } finally {
            initialized = false
            ownerThread = null
            GlfwRuntimeOwnership.release(this)
        }
    }

    private fun checkOwner() {
        check(initialized && Thread.currentThread() === ownerThread) {
            "GLFW operations must stay on the polling owner thread"
        }
    }

    private fun checkError() {
        takeError()?.let { throw IllegalStateException(it.message) }
    }

    private fun isPresent(index: Int): Boolean = GLFW.glfwJoystickPresent(index).also { checkError() }

    private fun takeError(): GlfwError? = MemoryStack.stackPush().use { stack ->
        val description = stack.callocPointer(1)
        val code = GLFW.glfwGetError(description)
        if (code == GLFW.GLFW_NO_ERROR) null else {
            val pointer = description[0]
            GlfwError(code, if (pointer == 0L) "GLFW error $code" else MemoryUtil.memUTF8(pointer))
        }
    }

    private data class GlfwError(val code: Int, val message: String)
}

private object GlfwRuntimeOwnership {
    private var owner: GlfwJoystickBackend? = null

    @Synchronized
    fun acquire(candidate: GlfwJoystickBackend) {
        check(owner == null) { "GLFW уже используется другим источником джойстика." }
        owner = candidate
    }

    @Synchronized
    fun release(candidate: GlfwJoystickBackend) {
        if (owner === candidate) owner = null
    }
}
