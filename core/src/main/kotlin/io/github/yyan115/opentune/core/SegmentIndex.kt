package io.github.yyan115.opentune.core

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream

object SegmentIndex {
    data class Segment(val bytes: Long, val durationUs: Long)

    const val MAX_SEGMENTS = 65_535

    fun box(segments: List<Segment>): ByteArray {
        require(segments.size in 1..MAX_SEGMENTS)
        require(segments.all { it.bytes in 1..Int.MAX_VALUE && it.durationUs in 0..Int.MAX_VALUE })
        val result = ByteArrayOutputStream()
        DataOutputStream(result).use { output ->
            output.writeInt(HEADER_BYTES + segments.size * ENTRY_BYTES)
            output.write("sidx".toByteArray(Charsets.ISO_8859_1))
            output.writeInt(0)
            output.writeInt(1)
            output.writeInt(1_000_000)
            output.writeInt(0)
            output.writeInt(0)
            output.writeShort(0)
            output.writeShort(segments.size)
            for (segment in segments) {
                output.writeInt(segment.bytes.toInt())
                output.writeInt(segment.durationUs.toInt())
                output.writeInt(STARTS_WITH_KEY_SAMPLE)
            }
        }
        return result.toByteArray()
    }

    private const val HEADER_BYTES = 32
    private const val ENTRY_BYTES = 12
    private const val STARTS_WITH_KEY_SAMPLE = 0x90000000.toInt()
}
