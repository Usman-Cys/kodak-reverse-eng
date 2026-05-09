package com.partybox.photobooth.mcu

import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Fixed-frame binary protocol spoken to the photobooth MCU.
 *
 *  byte  0..3   header magic  0x1B 0x2A 0x43 0x41  ("ESC * C A")
 *  byte  4..7   4-byte command code (ASCII, see [Cmd])
 *  byte  8      optional uint8 parameter (copies, mode, etc.)
 *  byte  9..62  reserved / payload — zero-filled unless overridden
 *  byte  63     XOR checksum of bytes 0..62
 *
 * Every frame on the wire — request or response — is exactly [PACKET_SIZE]
 * bytes. This lets the read path use a deterministic fixed-length read and
 * trivially resync by hunting for [HEADER].
 *
 * Command codes below are placeholders that must match the MCU firmware.
 * Centralising them here means a firmware change is a one-file edit.
 */
internal object McuProtocol {

    const val PACKET_SIZE: Int = 64

    val HEADER: ByteArray = byteArrayOf(0x1B, 0x2A, 0x43, 0x41)

    /** Index constants — named so call sites never use magic numbers. */
    const val IDX_HEADER: Int   = 0
    const val IDX_COMMAND: Int  = 4
    const val IDX_PARAM: Int    = 8
    const val IDX_PAYLOAD: Int  = 9
    const val IDX_CHECKSUM: Int = PACKET_SIZE - 1

    const val CMD_LENGTH: Int    = 4
    const val PAYLOAD_LENGTH: Int = IDX_CHECKSUM - IDX_PAYLOAD   // 54

    /**
     * Command catalogue. 4-byte ASCII so the wire is human-readable under
     * a logic analyser. Bytes MUST align with the MCU firmware constants.
     */
    object Cmd {
        val HEARTBEAT: ByteArray     = "HBTB".toByteArray(Charsets.US_ASCII)
        val IMAGE_INFO: ByteArray    = "IMGI".toByteArray(Charsets.US_ASCII)
        val PRINT_REQUEST: ByteArray = "PRRQ".toByteArray(Charsets.US_ASCII)
        val GO_PRINT: ByteArray      = "GOPR".toByteArray(Charsets.US_ASCII)
        val ACK: ByteArray           = "ACK_".toByteArray(Charsets.US_ASCII)
        val NACK: ByteArray          = "NACK".toByteArray(Charsets.US_ASCII)
    }

    /**
     * Set to true only when the MCU firmware is known to populate byte 63
     * as an XOR checksum. False by default — many MCU builds do not.
     */
    const val USE_CHECKSUM: Boolean = false

    /**
     * Builds a 64-byte frame for [command] with optional [param] and
     * [payload]. Payload is truncated or zero-padded to [PAYLOAD_LENGTH].
     * Checksum at byte 63 is written only when [USE_CHECKSUM] is true.
     *
     * @throws IllegalArgumentException on malformed command or oversized payload
     */
    fun buildPacket(
        command: ByteArray,
        param: Int = 0,
        payload: ByteArray = EMPTY
    ): ByteArray {
        require(command.size == CMD_LENGTH) {
            "command must be $CMD_LENGTH bytes, got ${command.size}"
        }
        require(param in 0..0xFF) { "param must fit in uint8, got $param" }
        require(payload.size <= PAYLOAD_LENGTH) {
            "payload must be ≤$PAYLOAD_LENGTH bytes, got ${payload.size}"
        }

        val packet = ByteArray(PACKET_SIZE)
        System.arraycopy(HEADER,  0, packet, IDX_HEADER,  HEADER.size)
        System.arraycopy(command, 0, packet, IDX_COMMAND, CMD_LENGTH)
        packet[IDX_PARAM] = (param and 0xFF).toByte()
        if (payload.isNotEmpty()) {
            System.arraycopy(payload, 0, packet, IDX_PAYLOAD, payload.size)
        }
        if (USE_CHECKSUM) {
            packet[IDX_CHECKSUM] = computeChecksum(packet, 0, IDX_CHECKSUM)
        }
        return packet
    }

    /**
     * Structural validation — checks length and header magic.
     * XOR checksum at byte 63 is validated only when [USE_CHECKSUM] is true.
     */
    fun isValidPacket(packet: ByteArray?): Boolean {
        if (packet == null || packet.size != PACKET_SIZE) return false
        for (i in HEADER.indices) {
            if (packet[i] != HEADER[i]) return false
        }
        if (USE_CHECKSUM && packet[IDX_CHECKSUM] != computeChecksum(packet, 0, IDX_CHECKSUM)) {
            return false
        }
        return true
    }

    /** Extract the 4-byte command field; safe to call on any 64-byte array. */
    fun commandOf(packet: ByteArray): ByteArray {
        require(packet.size == PACKET_SIZE) { "packet must be $PACKET_SIZE bytes" }
        return packet.copyOfRange(IDX_COMMAND, IDX_COMMAND + CMD_LENGTH)
    }

    fun paramOf(packet: ByteArray): Int {
        require(packet.size == PACKET_SIZE) { "packet must be $PACKET_SIZE bytes" }
        return packet[IDX_PARAM].toInt() and 0xFF
    }

    /**
     * True if the frame's command field equals [expected]. Used to match
     * response frames against the expected reply command (ACK / NACK / …).
     */
    fun commandEquals(packet: ByteArray, expected: ByteArray): Boolean {
        if (packet.size != PACKET_SIZE || expected.size != CMD_LENGTH) return false
        for (i in 0 until CMD_LENGTH) {
            if (packet[IDX_COMMAND + i] != expected[i]) return false
        }
        return true
    }

    /**
     * Builds the payload for `imageInfo` — width/height/byteCount as three
     * little-endian uint32s. Matches the MCU's struct layout.
     */
    fun encodeImageInfoPayload(widthPx: Int, heightPx: Int, byteCount: Int): ByteArray {
        require(widthPx   in 0..0xFFFF) { "widthPx out of range: $widthPx" }
        require(heightPx  in 0..0xFFFF) { "heightPx out of range: $heightPx" }
        require(byteCount >= 0)         { "byteCount must be non-negative" }

        return ByteBuffer.allocate(12)
            .order(ByteOrder.LITTLE_ENDIAN)
            .putInt(widthPx)
            .putInt(heightPx)
            .putInt(byteCount)
            .array()
    }

    private fun computeChecksum(buf: ByteArray, start: Int, endExclusive: Int): Byte {
        var xor = 0
        for (i in start until endExclusive) xor = xor xor (buf[i].toInt() and 0xFF)
        return (xor and 0xFF).toByte()
    }

    private val EMPTY = ByteArray(0)
}
