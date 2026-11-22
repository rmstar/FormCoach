package com.example.formcoach

import com.example.formcoach.pipeline.LiveCaptureState
import com.example.formcoach.pipeline.PoseModelBuffers
import java.io.ByteArrayInputStream
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * POSE-10, NFR-8 (two crashes inside the pose library on 2026-11-22): the pose model is read into memory once
 * and shared, so creating a second detector never rewrites what the first is using; and the re-check of saved
 * sets waits while the live camera runs.
 */
class PoseModelBuffersTest {

    @After
    fun tearDown() {
        PoseModelBuffers.clearForTest()
        LiveCaptureState.resetForTest()
    }

    @Test
    fun `the model is read once and every detector shares the same memory`() {
        val opens = AtomicInteger(0)
        val model = ByteArray(4_096) { (it % 251).toByte() }
        val open = { opens.incrementAndGet(); ByteArrayInputStream(model) }

        val first = PoseModelBuffers.get("pose_landmarker_full.task", open)
        val second = PoseModelBuffers.get("pose_landmarker_full.task", open)
        assertEquals("read from the app once", 1, opens.get())
        assertTrue(first.isDirect && second.isDirect)
        assertEquals(model.size, first.remaining())
        assertEquals(0, second.position())
        // Same memory: a byte written through one view is seen through the other.
        first.put(10, 0x7F)
        assertEquals(0x7F.toByte(), second.get(10))
        // Reading one view does not move the other.
        first.get(ByteArray(100))
        assertEquals(0, PoseModelBuffers.get("pose_landmarker_full.task", open).position())

        // Many detectors created at the same moment still read the model once.
        val threads = (1..8).map { Thread { PoseModelBuffers.get("pose_landmarker_lite.task", open) } }
        threads.forEach { it.start() }
        threads.forEach { it.join() }
        assertEquals(2, opens.get())
    }

    @Test
    fun `background work waits while the live camera is running`() = runBlocking {
        assertFalse(LiveCaptureState.isCameraActive)
        LiveCaptureState.awaitCameraIdle(pollMs = 5L) // returns at once

        LiveCaptureState.cameraStarted()
        val waiting = async { LiveCaptureState.awaitCameraIdle(pollMs = 5L); true }
        delay(60L)
        assertFalse("still waiting while the camera runs", waiting.isCompleted)
        LiveCaptureState.cameraStopped()
        assertTrue(waiting.await())

        // Stopping more often than starting never goes negative.
        LiveCaptureState.cameraStopped()
        LiveCaptureState.cameraStarted()
        assertTrue(LiveCaptureState.isCameraActive)
    }
}
