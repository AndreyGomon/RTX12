package io.github.andreygomon.rtx12.model

/** An immutable snapshot. Axes are normalized to -1..1; channel order is device-specific. */
class RcChannels(axes: FloatArray = floatArrayOf(), buttons: BooleanArray = booleanArrayOf()) {
    private val axisValues = axes.copyOf()
    private val buttonValues = buttons.copyOf()

    init {
        require(axisValues.all { it.isFinite() && it in -1f..1f }) {
            "Axes must be finite and normalized to -1..1"
        }
    }

    val axes: FloatArray get() = axisValues.copyOf()
    val buttons: BooleanArray get() = buttonValues.copyOf()
    val axisCount: Int get() = axisValues.size
    val buttonCount: Int get() = buttonValues.size

    fun axis(index: Int): Float = axisValues.getOrElse(index) { 0f }
    fun button(index: Int): Boolean = buttonValues.getOrElse(index) { false }

    override fun equals(other: Any?): Boolean = other is RcChannels &&
        axisValues.contentEquals(other.axisValues) && buttonValues.contentEquals(other.buttonValues)

    override fun hashCode(): Int = 31 * axisValues.contentHashCode() + buttonValues.contentHashCode()

    override fun toString(): String =
        "RcChannels(axes=${axisValues.contentToString()}, buttons=${buttonValues.contentToString()})"
}

/** Converts a native axis range without adding a dead zone or calibration. */
fun normalizeAxis(value: Float, min: Float, max: Float): Float {
    if (!value.isFinite() || !min.isFinite() || !max.isFinite() || max <= min) return 0f
    return ((value.toDouble() - min) / (max.toDouble() - min) * 2.0 - 1.0)
        .coerceIn(-1.0, 1.0).toFloat()
}
