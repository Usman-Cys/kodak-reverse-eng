package com.partybox.photobooth.mcu

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class McuProtocolTest {

    @Test
    fun buildPacket_hasCorrectSizeAndHeader() {
        val packet = McuProtocol.buildPacket(McuProtocol.Cmd.HEARTBEAT)
        assertEquals(64, packet.size)
        assertEquals(0x1B.toByte(), packet[0])
        assertEquals(0x2A.toByte(), packet[1])
        assertEquals(0x43.toByte(), packet[2])
        assertEquals(0x41.toByte(), packet[3])
    }

    @Test
    fun buildPacket_placesCommandAtOffsetFour() {
        val packet = McuProtocol.buildPacket(McuProtocol.Cmd.PRINT_REQUEST)
        val cmd = packet.copyOfRange(4, 8)
        assertArrayEquals(McuProtocol.Cmd.PRINT_REQUEST, cmd)
    }

    @Test
    fun buildPacket_placesParamAtOffsetEight() {
        val packet = McuProtocol.buildPacket(McuProtocol.Cmd.PRINT_REQUEST, param = 0x2A)
        assertEquals(0x2A.toByte(), packet[8])
    }

    @Test
    fun buildPacket_payloadStartsAtOffsetNine() {
        val payload = byteArrayOf(0x11, 0x22, 0x33)
        val packet = McuProtocol.buildPacket(
            McuProtocol.Cmd.IMAGE_INFO,
            payload = payload
        )
        assertEquals(0x11.toByte(), packet[9])
        assertEquals(0x22.toByte(), packet[10])
        assertEquals(0x33.toByte(), packet[11])
        // Remaining payload bytes must be zero-padded.
        for (i in 12..62) assertEquals("byte $i should be zero", 0.toByte(), packet[i])
    }

    @Test
    fun buildPacket_rejectsWrongCommandLength() {
        try {
            McuProtocol.buildPacket("AB".toByteArray())
            fail("expected IllegalArgumentException")
        } catch (e: IllegalArgumentException) {
            // ok
        }
    }

    @Test
    fun buildPacket_rejectsOversizedPayload() {
        val oversize = ByteArray(McuProtocol.PAYLOAD_LENGTH + 1)
        try {
            McuProtocol.buildPacket(McuProtocol.Cmd.IMAGE_INFO, payload = oversize)
            fail("expected IllegalArgumentException")
        } catch (e: IllegalArgumentException) {
            // ok
        }
    }

    @Test
    fun buildPacket_rejectsParamOutOfRange() {
        try {
            McuProtocol.buildPacket(McuProtocol.Cmd.PRINT_REQUEST, param = 256)
            fail("expected IllegalArgumentException")
        } catch (e: IllegalArgumentException) {
            // ok
        }
    }

    @Test
    fun isValidPacket_acceptsWellFormedPacket() {
        val packet = McuProtocol.buildPacket(McuProtocol.Cmd.HEARTBEAT, param = 7)
        assertTrue(McuProtocol.isValidPacket(packet))
    }

    @Test
    fun isValidPacket_rejectsWrongSize() {
        assertFalse(McuProtocol.isValidPacket(ByteArray(63)))
        assertFalse(McuProtocol.isValidPacket(ByteArray(65)))
        assertFalse(McuProtocol.isValidPacket(null))
    }

    @Test
    fun isValidPacket_rejectsBadHeader() {
        val packet = McuProtocol.buildPacket(McuProtocol.Cmd.HEARTBEAT)
        packet[0] = 0x00
        assertFalse(McuProtocol.isValidPacket(packet))
    }

    @Test
    fun isValidPacket_rejectsBadChecksum_onlyWhenChecksumEnabled() {
        // When USE_CHECKSUM is false the validator ignores byte 63, so a
        // corrupted payload byte does NOT invalidate the packet.
        val packet = McuProtocol.buildPacket(McuProtocol.Cmd.HEARTBEAT)
        packet[20] = (packet[20].toInt() xor 0xFF).toByte()
        if (McuProtocol.USE_CHECKSUM) {
            assertFalse(McuProtocol.isValidPacket(packet))
        } else {
            // Header is intact; checksum is not enforced — packet is still valid.
            assertTrue(McuProtocol.isValidPacket(packet))
        }
    }

    @Test
    fun checksumChangesWhenPayloadChanges_onlyWhenChecksumEnabled() {
        val a = McuProtocol.buildPacket(McuProtocol.Cmd.HEARTBEAT, param = 1)
        val b = McuProtocol.buildPacket(McuProtocol.Cmd.HEARTBEAT, param = 2)
        if (McuProtocol.USE_CHECKSUM) {
            assertNotEquals(a[63], b[63])
        } else {
            // Both packets leave byte 63 as zero when checksum is disabled.
            assertEquals(a[63], b[63])
        }
    }

    @Test
    fun commandEquals_matchesOnlyExactCommand() {
        val ack = McuProtocol.buildPacket(McuProtocol.Cmd.ACK)
        assertTrue(McuProtocol.commandEquals(ack, McuProtocol.Cmd.ACK))
        assertFalse(McuProtocol.commandEquals(ack, McuProtocol.Cmd.NACK))
    }

    @Test
    fun paramOf_returnsUnsignedByte() {
        val packet = McuProtocol.buildPacket(McuProtocol.Cmd.PRINT_REQUEST, param = 0xFE)
        assertEquals(0xFE, McuProtocol.paramOf(packet))
    }

    @Test
    fun encodeImageInfoPayload_isLittleEndian() {
        val payload = McuProtocol.encodeImageInfoPayload(
            widthPx   = 0x0102,
            heightPx  = 0x0304,
            byteCount = 0x05060708
        )
        assertEquals(12, payload.size)
        // width LE
        assertEquals(0x02.toByte(), payload[0])
        assertEquals(0x01.toByte(), payload[1])
        // height LE
        assertEquals(0x04.toByte(), payload[4])
        assertEquals(0x03.toByte(), payload[5])
        // byteCount LE
        assertEquals(0x08.toByte(), payload[8])
        assertEquals(0x07.toByte(), payload[9])
        assertEquals(0x06.toByte(), payload[10])
        assertEquals(0x05.toByte(), payload[11])
    }

    @Test
    fun encodeImageInfoPayload_rejectsNegativeByteCount() {
        try {
            McuProtocol.encodeImageInfoPayload(100, 100, -1)
            fail("expected IllegalArgumentException")
        } catch (e: IllegalArgumentException) {
            // ok
        }
    }
}
