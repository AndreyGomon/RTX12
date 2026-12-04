package io.github.andreygomon.rtx12.udp

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

class RcPacketCodecTest {
    @Test
    fun crcMatchesCcittFalseCheckVector() {
        assertEquals(0x29B1, RcPacketCodec.crc16CcittFalse("123456789".encodeToByteArray()))
        assertEquals(0xFFFF, RcPacketCodec.crc16CcittFalse(byteArrayOf()))
    }

    @Test
    fun matchesIndependentBigEndianWireVector() {
        // Generated with Python struct.pack('>HBBQI8HI', ...) and binascii.crc_hqx(body, 0xffff).
        val bytes = hex("aa5501080102030405060708f1f2f3f403e804e205dc06d607d003e905db07cf800000057411")
        val packet = RcPacket(
            sessionId = 0x0102_0304_0506_0708uL,
            packetId = 0xF1F2_F3F4u,
            channels = listOf(1000, 1250, 1500, 1750, 2000, 1001, 1499, 1999),
            switches = 0x8000_0005u.toInt(),
        )

        assertEquals(38, bytes.size)
        assertContentEquals(bytes, RcPacketCodec.encode(packet))
        assertEquals(packet, RcPacketCodec.decode(bytes))
    }

    @Test
    fun unsignedIdentifiersAndAllSwitchBitsRoundTrip() {
        val packet = RcPacket(ULong.MAX_VALUE, UInt.MAX_VALUE, List(8) { 2000 }, -1)

        assertEquals(packet, RcPacketCodec.decode(RcPacketCodec.encode(packet)))
    }

    @Test
    fun everySingleBitCorruptionIsRejected() {
        val valid = RcPacketCodec.encode(packet())
        for (byte in valid.indices) {
            for (bit in 0 until 8) {
                val corrupted = valid.copyOf()
                corrupted[byte] = (corrupted[byte].toInt() xor (1 shl bit)).toByte()
                assertNull(RcPacketCodec.decode(corrupted), "byte $byte, bit $bit")
            }
        }
    }

    @Test
    fun truncatedAndOversizedDatagramsAreRejected() {
        val valid = RcPacketCodec.encode(packet())
        for (size in 0 until valid.size) assertNull(RcPacketCodec.decode(valid.copyOf(size)))
        assertNull(RcPacketCodec.decode(valid + 0.toByte()))
        assertNull(RcPacketCodec.decode(valid + valid))
    }

    @Test
    fun validCrcDoesNotBypassHeaderOrPwmValidation() {
        for ((offset, value) in listOf(0 to 0, 1 to 0, 2 to 2, 3 to 7)) {
            val malformed = RcPacketCodec.encode(packet())
            malformed[offset] = value.toByte()
            repairCrc(malformed)
            assertNull(RcPacketCodec.decode(malformed))
        }
        for (pwm in listOf(0, 999, 2001, 65535)) {
            val malformed = RcPacketCodec.encode(packet())
            malformed[30] = (pwm shr 8).toByte()
            malformed[31] = pwm.toByte()
            repairCrc(malformed)
            assertNull(RcPacketCodec.decode(malformed), "PWM $pwm")
        }
    }

    @Test
    fun packetValidatesAndCopiesChannelInput() {
        for (size in listOf(0, 7, 9)) {
            assertFailsWith<IllegalArgumentException> { RcPacket(0uL, 0u, List(size) { 1500 }, 0) }
        }
        for (pwm in listOf(999, 2001)) {
            assertFailsWith<IllegalArgumentException> { RcPacket(0uL, 0u, List(8) { pwm }, 0) }
        }
        val input = MutableList(8) { 1500 }
        val packet = RcPacket(1uL, 2u, input, 3)
        input[0] = 0
        val exported = packet.channels
        if (exported is MutableList<Int>) exported[1] = 0
        assertEquals(List(8) { 1500 }, packet.channels)
        assertEquals(packet, RcPacketCodec.decode(RcPacketCodec.encode(packet)))
    }

    private fun packet() = RcPacket(123uL, 45u, List(8) { 1500 }, 0)

    private fun hex(value: String): ByteArray = value.chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    private fun repairCrc(bytes: ByteArray) {
        val crc = RcPacketCodec.crc16CcittFalse(bytes.copyOfRange(0, bytes.size - 2))
        bytes[bytes.size - 2] = (crc shr 8).toByte()
        bytes[bytes.size - 1] = crc.toByte()
    }
}
