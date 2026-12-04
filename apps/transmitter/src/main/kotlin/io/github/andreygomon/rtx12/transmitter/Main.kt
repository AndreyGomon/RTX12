package io.github.andreygomon.rtx12.transmitter

import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.launchApplication
import io.github.andreygomon.rtx12.feature.joystick.JoystickScreen
import io.github.andreygomon.rtx12.joystick.desktop.DesktopJoystickSource
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking

fun main() = runBlocking {
    val joystick = DesktopJoystickSource()
    // runBlocking keeps this coroutine on the JVM main thread required by GLFW.
    val polling = launch { joystick.runPolling() }
    joystick.connect()
    val ui = launchApplication {
        val state by joystick.state.collectAsState()
        val devices by joystick.devices.collectAsState()
        Window(onCloseRequest = ::exitApplication, title = "remoteTX12 · Transmitter") {
            JoystickScreen(state, devices, joystick::connect, joystick::disconnect)
        }
    }
    try {
        ui.join()
    } finally {
        joystick.close()
        polling.cancelAndJoin()
        ui.cancelAndJoin()
    }
}
