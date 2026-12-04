package io.github.andreygomon.rtx12.joystick.android

import android.content.Context
import android.hardware.input.InputManager
import android.os.Handler
import android.os.Looper
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import io.github.andreygomon.rtx12.joystick.JoystickSource
import io.github.andreygomon.rtx12.joystick.JoystickStateStore
import io.github.andreygomon.rtx12.model.JoystickDevice
import io.github.andreygomon.rtx12.model.RcChannels
import io.github.andreygomon.rtx12.model.normalizeAxis
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Android controller input delivered by the host Activity, without USB permissions.
 * Forward Activity.dispatchGenericMotionEvent/dispatchKeyEvent to the input methods
 * before calling super, and forward window focus and pause/resume changes as well.
 * connect/disconnect/close may be called from any thread; input/focus callbacks require main.
 */
class AndroidJoystickSource(context: Context) : JoystickSource, InputManager.InputDeviceListener {
    private val handler = Handler(Looper.getMainLooper())
    private val inputManager = context.applicationContext.getSystemService(Context.INPUT_SERVICE) as InputManager
    private val store = JoystickStateStore()
    private val mutableDevices = MutableStateFlow<List<JoystickDevice>>(emptyList())

    override val state = store.state
    override val devices = mutableDevices.asStateFlow()

    private var catalog: List<Controller> = emptyList()
    private var active: Controller? = null
    private var generation: Long? = null
    private var axisValues = FloatArray(0)
    private var buttonValues = BooleanArray(0)
    private var requestedDeviceId: String? = null
    private var connectionRequested = false
    private var focused = true
    private var listenerRegistered = false
    private var closed = false

    init {
        onMain {
            inputManager.registerInputDeviceListener(this, handler)
            listenerRegistered = true
            refreshDevices()
        }
    }

    override fun connect(deviceId: String?) = onMain {
        if (closed) return@onMain
        requestedDeviceId = deviceId?.trim()?.takeIf { it.isNotEmpty() }
        connectionRequested = true
        if (focused) establishConnection() else clearConnection()
    }

    override fun disconnect() = onMain {
        if (closed) return@onMain
        connectionRequested = false
        clearConnection()
    }

    override fun close() = onMain {
        if (closed) return@onMain
        closed = true
        connectionRequested = false
        resetActive()
        if (listenerRegistered) {
            inputManager.unregisterInputDeviceListener(this)
            listenerRegistered = false
        }
        catalog = emptyList()
        mutableDevices.value = emptyList()
        store.close()
    }

    /** Clear held input whenever the Activity loses focus or is paused. */
    fun onFocusChanged(hasFocus: Boolean) {
        checkMainThread()
        if (closed || focused == hasFocus) return
        focused = hasFocus
        if (!hasFocus) {
            clearConnection()
        } else if (connectionRequested) {
            establishConnection()
        }
    }

    /** Return true only for motion belonging to the currently selected controller. */
    fun onGenericMotionEvent(event: MotionEvent): Boolean {
        checkMainThread()
        val selected = active ?: return false
        val id = generation ?: return false
        if (closed || !focused || !connectionRequested || !store.isCurrent(id) ||
            event.deviceId != selected.input.id ||
            !event.isFromSource(InputDevice.SOURCE_JOYSTICK) ||
            event.actionMasked != MotionEvent.ACTION_MOVE
        ) return false

        for (historyIndex in 0 until event.historySize) {
            if (!store.isCurrent(id)) return true
            publishMotion(selected, id, event, historyIndex)
        }
        if (store.isCurrent(id)) publishMotion(selected, id, event, null)
        return true
    }

    /** Consume supported controller buttons, leaving keyboard and system keys alone. */
    fun onKeyEvent(event: KeyEvent): Boolean {
        checkMainThread()
        val selected = active ?: return false
        val id = generation ?: return false
        if (closed || !focused || !connectionRequested || !store.isCurrent(id) ||
            event.deviceId != selected.input.id ||
            !(event.isFromSource(InputDevice.SOURCE_GAMEPAD) ||
                event.isFromSource(InputDevice.SOURCE_JOYSTICK) ||
                event.isFromSource(InputDevice.SOURCE_DPAD)) ||
            event.action != KeyEvent.ACTION_DOWN && event.action != KeyEvent.ACTION_UP
        ) return false

        val index = selected.buttonCodes.indexOf(event.keyCode)
        if (index < 0) return false
        buttonValues[index] = event.action == KeyEvent.ACTION_DOWN
        store.sample(id, RcChannels(axisValues, buttonValues), event.eventTime)
        return true
    }

    override fun onInputDeviceAdded(deviceId: Int) = devicesChanged(deviceId, removed = false)

    override fun onInputDeviceChanged(deviceId: Int) = devicesChanged(deviceId, removed = false)

    override fun onInputDeviceRemoved(deviceId: Int) = devicesChanged(deviceId, removed = true)

    private fun devicesChanged(deviceId: Int, removed: Boolean) {
        checkMainThread()
        if (closed) return
        val selectedChanged = active?.input?.id == deviceId
        val previousGeneration = generation
        refreshDevices()
        if (closed || !connectionRequested || !focused || generation != previousGeneration) return

        if (selectedChanged && removed) {
            val id = generation
            resetActive()
            if (id != null) store.disconnected(id)
        }
        // A manual disconnect clears connectionRequested, including when a state
        // collector disconnects reentrantly during the notification above.
        if (!closed && connectionRequested && focused &&
            (selectedChanged && !removed || active == null && findRequested() != null)
        ) establishConnection()
    }

    private fun establishConnection() {
        resetActive()
        val id = store.beginConnection() ?: return
        if (!store.isCurrent(id) || closed || !connectionRequested || !focused) return
        refreshDevices()
        if (!store.isCurrent(id) || closed || !connectionRequested || !focused) return

        val selected = findRequested()
        if (selected == null) {
            val message = if (requestedDeviceId == null) {
                "RadioMaster TX12 (1209:4f54) не найден. Проверь USB Joystick Mode."
            } else {
                "Контроллер ${requestedDeviceId} не найден. Выбери идентификатор android:N из списка устройств."
            }
            store.fail(id, message)
            return
        }
        active = selected
        generation = id
        axisValues = FloatArray(selected.ranges.size)
        buttonValues = BooleanArray(selected.buttonCodes.size)
        store.connected(id, selected.description)
        // Android cannot poll a controller's current position. The channels stay
        // neutral and sampleTimeMs stays null until the first forwarded event.
    }

    private fun findRequested(): Controller? = catalog.firstOrNull { controller ->
        requestedDeviceId?.let { controller.description.id == it }
            ?: (controller.input.vendorId == TX12_VENDOR_ID && controller.input.productId == TX12_PRODUCT_ID)
    }

    private fun refreshDevices() {
        catalog = inputManager.inputDeviceIds.sorted().mapNotNull { id ->
            inputManager.getInputDevice(id)?.takeIf { input ->
                !input.isVirtual && (input.supportsSource(InputDevice.SOURCE_JOYSTICK) ||
                    input.supportsSource(InputDevice.SOURCE_GAMEPAD))
            }?.let(::controller)
        }
        mutableDevices.value = catalog.map { it.description }
    }

    private fun controller(input: InputDevice): Controller {
        val ranges = input.motionRanges.filter { it.isFromSource(InputDevice.SOURCE_JOYSTICK) }
            .distinctBy { it.axis }.sortedBy { it.axis }
        val availableButtons = input.hasKeys(*BUTTON_CODES)
        val buttonCodes = BUTTON_CODES.filterIndexed { index, _ -> availableButtons[index] }.toIntArray()
        val description = JoystickDevice(
            id = "android:${input.id}",
            name = input.name,
            axisNames = ranges.map { MotionEvent.axisToString(it.axis).removePrefix("AXIS_") },
            buttonNames = buttonCodes.map { KeyEvent.keyCodeToString(it).removePrefix("KEYCODE_") },
        )
        return Controller(input, description, ranges, buttonCodes)
    }

    private fun publishMotion(selected: Controller, id: Long, event: MotionEvent, historyIndex: Int?) {
        for ((index, range) in selected.ranges.withIndex()) {
            if (!event.isFromSource(range.source)) continue
            val raw = if (historyIndex == null) event.getAxisValue(range.axis)
            else event.getHistoricalAxisValue(range.axis, historyIndex)
            axisValues[index] = normalizeAxis(raw, range.min, range.max)
        }
        val time = if (historyIndex == null) event.eventTime else event.getHistoricalEventTime(historyIndex)
        store.sample(id, RcChannels(axisValues, buttonValues), time)
    }

    private fun clearConnection() {
        resetActive()
        store.disconnect()
    }

    private fun resetActive() {
        active = null
        generation = null
        axisValues = FloatArray(0)
        buttonValues = BooleanArray(0)
    }

    private fun onMain(action: () -> Unit) {
        if (Looper.myLooper() == handler.looper) action() else handler.post { action() }
    }

    private fun checkMainThread() {
        check(Looper.myLooper() == handler.looper) { "Android input callbacks must run on the main thread" }
    }

    private data class Controller(
        val input: InputDevice,
        val description: JoystickDevice,
        val ranges: List<InputDevice.MotionRange>,
        val buttonCodes: IntArray,
    )

    private companion object {
        const val TX12_VENDOR_ID = 0x1209
        const val TX12_PRODUCT_ID = 0x4f54
        val BUTTON_CODES = (0..KeyEvent.getMaxKeyCode()).filter { code ->
            KeyEvent.isGamepadButton(code) || code == KeyEvent.KEYCODE_DPAD_UP ||
                code == KeyEvent.KEYCODE_DPAD_DOWN || code == KeyEvent.KEYCODE_DPAD_LEFT ||
                code == KeyEvent.KEYCODE_DPAD_RIGHT || code == KeyEvent.KEYCODE_DPAD_CENTER
        }.toIntArray()
    }
}
