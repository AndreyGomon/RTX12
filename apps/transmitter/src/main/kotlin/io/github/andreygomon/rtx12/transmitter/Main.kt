package io.github.andreygomon.rtx12.transmitter

import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import io.github.andreygomon.rtx12.feature.joystick.JoystickScreen
import io.github.andreygomon.rtx12.joystick.linux.LinuxJoystickSource

fun main() = application {
    val joystick = remember { LinuxJoystickSource() }
    val state by joystick.state.collectAsState()

    DisposableEffect(joystick) {
        joystick.connect("/dev/input/js0")
        onDispose { joystick.close() }
    }

    Window(onCloseRequest = ::exitApplication, title = "remoteTX12 · Transmitter") {
        JoystickScreen(state, onConnect = joystick::connect, onDisconnect = joystick::disconnect)
    }
}
