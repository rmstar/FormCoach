package com.example.formcoach.pipeline

import java.io.InputStream
import java.nio.ByteBuffer
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.delay

/**
 * POSE-10, NFR-8: the pose model is read into memory once per process and shared by every pose detector.
 *
 * Loading it by asset path makes the pose library copy the model to a cache file each time a detector is
 * created; a second detector created while the first was tracking live rewrote that file under it and the
 * app crashed inside the pose library (two crashes on 2026-11-22, while saved sets were being re-checked
 * during recording). A buffer held here is never rewritten.
 */
object PoseModelBuffers {
    private val buffers = ConcurrentHashMap<String, ByteBuffer>()

    /** A view of the model's bytes. Every call for the same asset shares the same memory. */
    fun get(assetName: String, open: () -> InputStream): ByteBuffer {
        val shared = buffers[assetName] ?: synchronized(this) {
            buffers[assetName] ?: load(open).also { buffers[assetName] = it }
        }
        return shared.duplicate().apply { position(0) }
    }

    private fun load(open: () -> InputStream): ByteBuffer {
        val bytes = open().use { it.readBytes() }
        return ByteBuffer.allocateDirect(bytes.size).apply {
            put(bytes)
            flip()
        }
    }

    internal fun clearForTest() = buffers.clear()
}

/**
 * NFR-8: whether the live camera with live pose tracking is running. Background work that is heavy or
 * creates its own pose detector (the re-check of saved sets) waits until it is not.
 */
object LiveCaptureState {
    private val activeCameras = AtomicInteger(0)

    val isCameraActive: Boolean get() = activeCameras.get() > 0

    fun cameraStarted() {
        activeCameras.incrementAndGet()
    }

    fun cameraStopped() {
        activeCameras.updateAndGet { (it - 1).coerceAtLeast(0) }
    }

    /** Suspends until the live camera is not running. */
    suspend fun awaitCameraIdle(pollMs: Long = 1_000L) {
        while (isCameraActive) delay(pollMs)
    }

    internal fun resetForTest() = activeCameras.set(0)
}
