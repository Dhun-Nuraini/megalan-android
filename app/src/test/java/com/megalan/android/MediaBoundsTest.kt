package com.megalan.android

import com.megalan.android.core.Media
import org.junit.Assert.*
import org.junit.Test

class MediaBoundsTest {
    @Test fun fragmentsReassembleOutOfOrder() {
        val bytes = ByteArray(5000) { (it % 251).toByte() }
        val parts = Media.fragment(bytes, 7, 1234).reversed()
        val r = Media.Reassembler()
        var result: ByteArray? = null
        parts.forEach { result = r.add(it) ?: result }
        assertArrayEquals(bytes, result)
    }
    @Test fun rejectsMalformedAndOversizedDatagrams() {
        val r = Media.Reassembler()
        assertNull(r.add(ByteArray(12)))
        assertNull(r.add(ByteArray(1063)))
    }
    @Test fun resetDropsOldFrameSequence() {
        val r = Media.Reassembler()
        val first = Media.fragment(byteArrayOf(1, 2, 3), 1, 1).single()
        assertArrayEquals(byteArrayOf(1, 2, 3), r.add(first))
        r.reset()
        assertArrayEquals(byteArrayOf(1, 2, 3), r.add(first))
    }
}
