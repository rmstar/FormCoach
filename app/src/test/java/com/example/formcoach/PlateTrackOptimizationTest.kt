package com.example.formcoach

import com.example.formcoach.core.pose.YuvColorFormat
import com.example.formcoach.core.pose.YuvMatrix
import com.example.formcoach.core.pose.YuvRange
import com.example.formcoach.core.pose.YuvToRgb
import com.example.formcoach.core.pose.YuvUprightPlan
import com.example.formcoach.pipeline.RgbBufferPool
import com.example.formcoach.pipeline.YuvConversionScratch
import com.example.formcoach.pipeline.withMotionNeighborsIfDetected
import java.nio.ByteBuffer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * M_PLT10 (PLT-2, PLT-14, PLT-20): verifies Pass-2 chunk buffer pool reuse, bulk direct-ByteBuffer plane
 * copying (without mutating buffer position/limit), and deferred ±350 ms neighbor frame decoding/recycling.
 */
class PlateTrackOptimizationTest {

    @Test
    fun `PLT-2 RgbBufferPool reuses exact arrays across chunks and caps at peak size`() {
        val pool = RgbBufferPool(frameByteSize = 128)
        assertEquals(0, pool.allocatedCount)
        val firstChunk = (0 until 5).map { i ->
            pool.acquire(i).also { it[0] = (i + 10).toByte() }
        }
        assertEquals(5, pool.allocatedCount)

        // Shorter second chunk reuses exact references and overwrites prior data.
        val secondChunk = (0 until 3).map { i ->
            pool.acquire(i).also { it[0] = (i + 50).toByte() }
        }
        assertEquals(5, pool.allocatedCount)
        for (i in 0 until 3) {
            assertSame(firstChunk[i], secondChunk[i])
            assertEquals((i + 50).toByte(), secondChunk[i][0])
        }

        // Larger third chunk grows only by the delta (5 -> 7).
        assertSame(firstChunk[4], pool.acquire(4))
        assertEquals(128, pool.acquire(6).size)
        assertEquals(7, pool.allocatedCount)
        assertThrows(IllegalArgumentException::class.java) { pool.acquire(-1) }
    }

    @Test
    fun `PLT-2 YuvConversionScratch copies direct ByteBuffers without moving position and grows lazily`() {
        val scratch = YuvConversionScratch()
        val y1 = ByteBuffer.allocateDirect(8 * 6).apply {
            for (i in 0 until 48) put((i * 5).toByte())
            position(11) // non-zero position must still copy from 0 and remain 11 afterward
        }
        val u1 = ByteBuffer.allocateDirect(3 * 8 - 1).apply { // NV21 trailing-byte boundary
            for (i in 0 until 23) put((100 + i).toByte())
            rewind()
        }
        val v1 = ByteBuffer.allocateDirect(3 * 8 - 1).apply {
            for (i in 0 until 23) put((200 - i).toByte())
            rewind()
        }
        scratch.copyPlanes(y1, u1, v1)
        assertEquals(11, y1.position())
        assertEquals(48, y1.limit())
        assertEquals(0, u1.position())
        assertEquals(23, v1.limit())
        assertEquals(0.toByte(), scratch.y[0])
        assertEquals((47 * 5).toByte(), scratch.y[47])
        assertEquals(122.toByte(), scratch.u[22])
        assertEquals(178.toByte(), scratch.v[22])

        // Smaller/equal frame reuses the exact backing arrays.
        val prevY = scratch.y
        val prevU = scratch.u
        val prevV = scratch.v
        scratch.copyPlanes(ByteBuffer.allocateDirect(16), ByteBuffer.allocateDirect(8), ByteBuffer.allocateDirect(8))
        assertSame(prevY, scratch.y)
        assertSame(prevU, scratch.u)
        assertSame(prevV, scratch.v)

        // Larger frame grows cleanly and converts to RGB identically.
        val bigY = ByteArray(16 * 12) { (it * 3).toByte() }
        val bigU = ByteArray(6 * 16 - 1) { (it + 64).toByte() }
        val bigV = ByteArray(6 * 16 - 1) { (192 - it).toByte() }
        scratch.copyPlanes(
            ByteBuffer.allocateDirect(bigY.size).apply { put(bigY); rewind() },
            ByteBuffer.allocateDirect(bigU.size).apply { put(bigU); rewind() },
            ByteBuffer.allocateDirect(bigV.size).apply { put(bigV); rewind() }
        )
        assertTrue(scratch.y !== prevY)
        val plan = YuvUprightPlan.build(16, 12, 0, 0, 16, 1, 16, 2, 90, 6, 8)
        val conv = YuvToRgb(YuvColorFormat(YuvRange.FULL, YuvMatrix.BT709))
        val expected = ByteArray(6 * 8 * 3)
        val actual = ByteArray(6 * 8 * 3)
        conv.convertUprightRgb(bigY, bigU, bigV, plan, expected)
        conv.convertUprightRgb(scratch.y, scratch.u, scratch.v, plan, actual)
        assertArrayEquals(expected, actual)
    }

    @Test
    fun `PLT-14 withMotionNeighborsIfDetected skips fetches when empty and recycles on all exit paths`() {
        // 1. Empty detections -> 0 fetches, block never called.
        val emptyFetched = mutableListOf<Long>()
        val ranEmpty = withMotionNeighborsIfDetected<String>(
            hasDetections = false,
            clipMs = 2_000L,
            durMs = 10_000L,
            fetch = { emptyFetched.add(it); "bmp_$it" },
            recycle = { error("must not recycle") }
        ) { _, _, _ -> error("must not run block") }
        assertFalse(ranEmpty)
        assertTrue(emptyFetched.isEmpty())

        // 2. Non-empty detections -> clamps to [0, durMs] and recycles both on normal return.
        val fetchedNearStart = mutableListOf<Long>()
        val recycledNearStart = mutableListOf<String>()
        val ranStart = withMotionNeighborsIfDetected(
            hasDetections = true,
            clipMs = 120L,
            durMs = 400L,
            fetch = { fetchedNearStart.add(it); "bmp_$it" },
            recycle = { recycledNearStart.add(it) }
        ) { prev, next, decodeNs ->
            assertEquals("bmp_0", prev)
            assertEquals("bmp_400", next)
            assertTrue(decodeNs >= 0L)
        }
        assertTrue(ranStart)
        assertEquals(listOf(0L, 400L), fetchedNearStart)
        assertEquals(listOf("bmp_0", "bmp_400"), recycledNearStart)

        // 3. Non-local break inside loop (early exit) still recycles both frames.
        val recycledOnBreak = mutableListOf<String>()
        for (iter in 0..2) {
            withMotionNeighborsIfDetected(
                hasDetections = true,
                clipMs = 5_000L,
                durMs = 10_000L,
                fetch = { "f_$it" },
                recycle = { recycledOnBreak.add(it) }
            ) { _, _, _ ->
                if (iter == 0) break
            }
        }
        assertEquals(listOf("f_4650", "f_5350"), recycledOnBreak)

        // 4. Exception during second fetch still recycles first frame.
        val recycledOnSecondThrow = mutableListOf<String>()
        assertThrows(IllegalStateException::class.java) {
            withMotionNeighborsIfDetected(
                hasDetections = true,
                clipMs = 5_000L,
                durMs = 10_000L,
                fetch = { ts -> if (ts < 5_000L) "first" else throw IllegalStateException("boom") },
                recycle = { recycledOnSecondThrow.add(it) }
            ) { _, _, _ -> }
        }
        assertEquals(listOf("first"), recycledOnSecondThrow)

        // 5. Exception inside block still recycles both frames.
        val recycledOnBlockThrow = mutableListOf<String>()
        assertThrows(RuntimeException::class.java) {
            withMotionNeighborsIfDetected(
                hasDetections = true,
                clipMs = 5_000L,
                durMs = 10_000L,
                fetch = { "b_$it" },
                recycle = { recycledOnBlockThrow.add(it) }
            ) { _, _, _ -> throw RuntimeException("block boom") }
        }
        assertEquals(listOf("b_4650", "b_5350"), recycledOnBlockThrow)
    }
}
