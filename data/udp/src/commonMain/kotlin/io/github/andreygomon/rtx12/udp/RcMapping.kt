package io.github.andreygomon.rtx12.udp

import io.github.andreygomon.rtx12.model.JoystickState
import io.github.andreygomon.rtx12.model.JoystickStatus
import io.github.andreygomon.rtx12.model.RcChannels
import kotlin.math.roundToInt

/** [axisIndices] maps each output channel to a source axis; inversion applies to that output. */
class RcMapping(
    axisIndices: List<Int> = (0 until RcPacket.CHANNEL_COUNT).toList(),
    inverted: List<Boolean> = List(RcPacket.CHANNEL_COUNT) { false },
    val throttleChannel: Int = 2,
) {
    private val sourceAxes = axisIndices.toList()
    private val inversions = inverted.toList()
    val axisIndices: List<Int> get() = sourceAxes.toList()
    val inverted: List<Boolean> get() = inversions.toList()

    init {
        require(sourceAxes.size == RcPacket.CHANNEL_COUNT && sourceAxes.all { it >= 0 })
        require(inversions.size == RcPacket.CHANNEL_COUNT)
        require(throttleChannel in 0 until RcPacket.CHANNEL_COUNT)
    }

    /** Missing throttle rejects the frame. Other absent channels default to 1500 microseconds. */
    fun map(input: RcChannels): List<Int>? {
        if (sourceAxes[throttleChannel] >= input.axisCount) return null
        return List(RcPacket.CHANNEL_COUNT) { channel ->
            val raw = input.axis(sourceAxes[channel])
            val axis = if (inversions[channel]) -raw else raw
            ((axis + 1f) * 500f).roundToInt() + RcPacket.MIN_PWM
        }
    }

    fun copy(
        axisIndices: List<Int> = this.axisIndices,
        inverted: List<Boolean> = this.inverted,
        throttleChannel: Int = this.throttleChannel,
    ): RcMapping = RcMapping(axisIndices, inverted, throttleChannel)

    override fun equals(other: Any?): Boolean = other is RcMapping &&
        sourceAxes == other.sourceAxes && inversions == other.inversions && throttleChannel == other.throttleChannel

    override fun hashCode(): Int = 31 * (31 * sourceAxes.hashCode() + inversions.hashCode()) + throttleChannel

    companion object {
        /** Both profiles assume that the source axes are ordered Aileron, Elevator, Throttle, Rudder. */
        val AETR = RcMapping()
        val TAER = RcMapping(axisIndices = listOf(2, 0, 1, 3, 4, 5, 6, 7), throttleChannel = 0)
    }
}

/** A fresh connection or mapping must observe a real frame with low throttle before transmitting. */
class TransmitterGate {
    var isUnlocked: Boolean = false
        private set
    private var connectionId: Long? = null
    private var mapping: RcMapping? = null

    fun update(input: JoystickState, mapping: RcMapping): List<Int>? {
        if (input.status != JoystickStatus.Connected) {
            reset()
            return null
        }
        if (connectionId != input.connectionId || this.mapping != mapping) {
            reset()
            connectionId = input.connectionId
            this.mapping = mapping
        }
        val channels = mapping.map(input.channels)
        if (input.sampleCount <= 0 || input.sampleTimeMs == null || channels == null) {
            isUnlocked = false
            return null
        }
        if (!isUnlocked && channels[mapping.throttleChannel] <= LOW_THROTTLE_PWM) isUnlocked = true
        return channels.takeIf { isUnlocked }
    }

    fun reset() {
        isUnlocked = false
        connectionId = null
        mapping = null
    }

    companion object {
        const val LOW_THROTTLE_PWM = 1025
    }
}

/** Packs the first 32 buttons; bit 31 is preserved even though the Kotlin Int becomes negative. */
fun packSwitches(input: RcChannels): Int {
    var switches = 0
    for (index in 0 until minOf(input.buttonCount, Int.SIZE_BITS)) {
        if (input.button(index)) switches = switches or (1 shl index)
    }
    return switches
}
