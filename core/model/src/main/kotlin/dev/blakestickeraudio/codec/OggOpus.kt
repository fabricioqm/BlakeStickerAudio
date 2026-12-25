package dev.blakestickeraudio.codec

import java.io.ByteArrayOutputStream

/**
 * Writes Opus packets into an Ogg file (RFC 7845), the sound format WhatsApp recommends for stickers.
 *
 * WhatsApp rejects a pack if a sound's duration cannot be read, and asks for timestamps without gaps, so granule
 * positions are computed here from the packets themselves instead of trusting encoder timestamps.
 */
object OggOpus {
    const val SAMPLE_RATE = 48_000
    private const val PACKETS_PER_PAGE = 50

    /** @param totalSamples real length of the sound at 48 kHz; anything the encoder added after it is trimmed. */
    fun write(packets: List<ByteArray>, channels: Int, preSkip: Int, totalSamples: Long, serial: Int = 0x42534131): ByteArray {
        require(packets.isNotEmpty()) { "No audio packets" }
        val out = ByteArrayOutputStream()
        var sequence = 0
        writePage(out, listOf(head(channels, preSkip)), 0, FLAG_FIRST, serial, sequence++)
        writePage(out, listOf(tags()), 0, 0, serial, sequence++)

        val end = preSkip + totalSamples
        var granule = 0L
        val page = ArrayList<ByteArray>()
        var segments = 0
        for ((index, packet) in packets.withIndex()) {
            val needed = packet.size / 255 + 1
            if (page.isNotEmpty() && (page.size == PACKETS_PER_PAGE || segments + needed > 255)) {
                writePage(out, page, granule, 0, serial, sequence++)
                page.clear()
                segments = 0
            }
            page += packet
            segments += needed
            granule += packetSamples(packet)
            // The last page may declare fewer samples than it carries: that is how Ogg trims the end.
            if (granule >= end || index == packets.lastIndex) {
                writePage(out, page, minOf(granule, end), FLAG_LAST, serial, sequence)
                break
            }
        }
        return out.toByteArray()
    }

    /** Duration of a file as WhatsApp computes it, or -1 if it cannot be read. */
    fun durationMs(bytes: ByteArray): Int {
        if (bytes.size < 47 || !matches(bytes, 0, "OggS") || !matches(bytes, 28, "OpusHead")) return -1
        val preSkip = (bytes[38].toInt() and 0xFF) or ((bytes[39].toInt() and 0xFF) shl 8)
        for (i in bytes.size - 27 downTo 0) {
            if (!matches(bytes, i, "OggS")) continue
            var granule = 0L
            for (b in 7 downTo 0) granule = (granule shl 8) or (bytes[i + 6 + b].toLong() and 0xFF)
            return if (granule <= preSkip || granule > MAX_SAMPLES) -1 else ((granule - preSkip) * 1000 / SAMPLE_RATE).toInt()
        }
        return -1
    }

    /** Samples at 48 kHz in an Opus packet, from its first byte (RFC 6716, section 3.1). */
    fun packetSamples(packet: ByteArray): Int {
        if (packet.isEmpty()) return 0
        val toc = packet[0].toInt() and 0xFF
        val config = toc shr 3
        val frame = when {
            config < 12 -> intArrayOf(480, 960, 1920, 2880)[config and 3]
            config < 16 -> if (config and 1 == 0) 480 else 960
            else -> intArrayOf(120, 240, 480, 960)[config and 3]
        }
        val count = when (toc and 3) {
            0 -> 1
            1, 2 -> 2
            else -> if (packet.size > 1) packet[1].toInt() and 0x3F else 0
        }
        return frame * count
    }

    /** Finds the encoder delay in the header Android's Opus encoder reports. */
    fun preSkipFrom(codecConfig: ByteArray?): Int {
        val bytes = codecConfig ?: return DEFAULT_PRE_SKIP
        for (i in 0..bytes.size - 12) {
            if (matches(bytes, i, "OpusHead")) {
                val value = (bytes[i + 10].toInt() and 0xFF) or ((bytes[i + 11].toInt() and 0xFF) shl 8)
                return if (value > 0) value else DEFAULT_PRE_SKIP
            }
        }
        return DEFAULT_PRE_SKIP
    }

    private const val DEFAULT_PRE_SKIP = 312

    /** A day. A file that declares more is lying. */
    private const val MAX_SAMPLES = 86_400L * SAMPLE_RATE
    private const val FLAG_FIRST = 2
    private const val FLAG_LAST = 4

    private fun head(channels: Int, preSkip: Int): ByteArray =
        "OpusHead".toByteArray(Charsets.US_ASCII) +
            byteArrayOf(1, channels.toByte()) + le(preSkip.toLong(), 2) + le(SAMPLE_RATE.toLong(), 4) + le(0, 2) + byteArrayOf(0)

    private fun tags(): ByteArray {
        val vendor = "BlakeStickerAudio".toByteArray(Charsets.UTF_8)
        return "OpusTags".toByteArray(Charsets.US_ASCII) + le(vendor.size.toLong(), 4) + vendor + le(0, 4)
    }

    private fun writePage(out: ByteArrayOutputStream, packets: List<ByteArray>, granule: Long, flags: Int, serial: Int, sequence: Int) {
        val lacing = ByteArrayOutputStream()
        for (packet in packets) {
            var left = packet.size
            while (left >= 255) {
                lacing.write(255)
                left -= 255
            }
            lacing.write(left)
        }
        require(lacing.size() <= 255) { "Too much data for one page" }
        val page = ByteArrayOutputStream()
        page.write("OggS".toByteArray(Charsets.US_ASCII))
        page.write(0)
        page.write(flags)
        page.write(le(granule, 8))
        page.write(le(serial.toLong(), 4))
        page.write(le(sequence.toLong(), 4))
        page.write(ByteArray(4)) // Checksum, filled in below.
        page.write(lacing.size())
        page.write(lacing.toByteArray())
        packets.forEach { page.write(it) }
        val bytes = page.toByteArray()
        le(crc(bytes).toLong(), 4).copyInto(bytes, 22)
        out.write(bytes)
    }

    private val CRC_TABLE = IntArray(256) { i ->
        var r = i shl 24
        repeat(8) { r = if (r < 0) (r shl 1) xor 0x04C11DB7 else r shl 1 }
        r
    }

    internal fun crc(bytes: ByteArray): Int {
        var crc = 0
        for (b in bytes) crc = (crc shl 8) xor CRC_TABLE[((crc ushr 24) xor (b.toInt() and 0xFF)) and 0xFF]
        return crc
    }

    private fun matches(b: ByteArray, p: Int, text: String): Boolean {
        if (p + text.length > b.size) return false
        return text.indices.all { b[p + it] == text[it].code.toByte() }
    }

    private fun le(value: Long, size: Int) = ByteArray(size) { (value shr (8 * it)).toByte() }
}
