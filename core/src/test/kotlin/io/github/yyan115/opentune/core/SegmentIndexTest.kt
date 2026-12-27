package io.github.yyan115.opentune.core

import java.nio.ByteBuffer
import org.junit.Assert.assertEquals
import org.junit.Test

class SegmentIndexTest {
    @Test fun theBoxListsTheSizeAndTheDurationOfEverySegment() {
        val box = SegmentIndex.box(
            listOf(SegmentIndex.Segment(1_000, 4_000_000), SegmentIndex.Segment(700, 2_500_000))
        )
        val read = ByteBuffer.wrap(box)
        assertEquals(56, box.size)
        assertEquals(box.size, read.getInt(0))
        assertEquals("sidx", String(box, 4, 4, Charsets.ISO_8859_1))
        assertEquals(2, read.getShort(30).toInt())
        assertEquals(1_000, read.getInt(32))
        assertEquals(4_000_000, read.getInt(36))
        assertEquals(700, read.getInt(44))
        assertEquals(2_500_000, read.getInt(48))
    }
}
