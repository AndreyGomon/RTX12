package io.github.andreygomon.rtx12.udp

/** Eight PWM channels in microseconds; every bit in [switches] is available to the caller. */
class RcPacket(
    val sessionId: ULong,
    val packetId: UInt,
    channels: List<Int>,
    val switches: Int,
) {
    private val channelValues = channels.toList()
    val channels: List<Int> get() = channelValues.toList()

    init {
        require(channelValues.size == CHANNEL_COUNT) { "Exactly eight channels are required" }
        require(channelValues.all { it in MIN_PWM..MAX_PWM }) { "PWM must be in 1000..2000" }
    }

    override fun equals(other: Any?): Boolean = other is RcPacket &&
        sessionId == other.sessionId && packetId == other.packetId &&
        channelValues == other.channelValues && switches == other.switches

    override fun hashCode(): Int =
        31 * (31 * (31 * sessionId.hashCode() + packetId.hashCode()) + channelValues.hashCode()) + switches

    override fun toString(): String =
        "RcPacket(sessionId=$sessionId, packetId=$packetId, channels=$channelValues, switches=$switches)"

    companion object {
        const val CHANNEL_COUNT = 8
        const val MIN_PWM = 1000
        const val MAX_PWM = 2000
    }
}

/**
 * Version 1, 38 bytes, all multibyte integers big-endian:
 * AA55 | version:u8 | channelCount:u8 | session:u64 | sequence:u32 |
 * channels:8*u16 | switches:u32 | CRC:u16.
 * CRC-16/CCITT-FALSE covers bytes 0..35: poly 0x1021, init 0xFFFF,
 * refin=false, refout=false, xorout=0. "123456789" has CRC 0x29B1.
 */
object RcPacketCodec {
    const val PACKET_SIZE = 38
    private const val CRC_OFFSET = PACKET_SIZE - 2

    fun encode(packet: RcPacket): ByteArray = ByteArray(PACKET_SIZE).apply {
        this[0] = 0xAA.toByte()
        this[1] = 0x55
        this[2] = 1
        this[3] = RcPacket.CHANNEL_COUNT.toByte()
        putUnsigned(4, 8, packet.sessionId)
        putUnsigned(12, 4, packet.packetId.toULong())
        packet.channels.forEachIndexed { index, value -> putUnsigned(16 + index * 2, 2, value.toULong()) }
        putUnsigned(32, 4, packet.switches.toUInt().toULong())
        putUnsigned(CRC_OFFSET, 2, crc(this, CRC_OFFSET).toULong())
    }

    fun decode(bytes: ByteArray): RcPacket? {
        if (bytes.size != PACKET_SIZE || bytes[0] != 0xAA.toByte() || bytes[1] != 0x55.toByte() ||
            bytes[2] != 1.toByte() || bytes[3] != RcPacket.CHANNEL_COUNT.toByte()
        ) return null
        if (bytes.getUnsigned(CRC_OFFSET, 2).toInt() != crc(bytes, CRC_OFFSET)) return null
        val channels = List(RcPacket.CHANNEL_COUNT) { bytes.getUnsigned(16 + it * 2, 2).toInt() }
        if (channels.any { it !in RcPacket.MIN_PWM..RcPacket.MAX_PWM }) return null
        return RcPacket(
            sessionId = bytes.getUnsigned(4, 8),
            packetId = bytes.getUnsigned(12, 4).toUInt(),
            channels = channels,
            switches = bytes.getUnsigned(32, 4).toInt(),
        )
    }

    fun crc16CcittFalse(bytes: ByteArray): Int = crc(bytes, bytes.size)

    private fun crc(bytes: ByteArray, length: Int): Int {
        var checksum = 0xFFFF
        for (index in 0 until length) {
            checksum = checksum xor ((bytes[index].toInt() and 0xFF) shl 8)
            repeat(8) {
                checksum = if (checksum and 0x8000 != 0) (checksum shl 1) xor 0x1021 else checksum shl 1
                checksum = checksum and 0xFFFF
            }
        }
        return checksum
    }

    private fun ByteArray.putUnsigned(offset: Int, size: Int, value: ULong) {
        repeat(size) { index -> this[offset + index] = (value shr ((size - index - 1) * 8)).toByte() }
    }

    private fun ByteArray.getUnsigned(offset: Int, size: Int): ULong {
        var value = 0uL
        repeat(size) { index -> value = (value shl 8) or (this[offset + index].toUByte().toULong()) }
        return value
    }
}
