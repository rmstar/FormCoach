package com.example.formcoach.pipeline

import java.io.InputStream
import java.nio.ByteBuffer
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex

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

/**
 * REC-2 / REC-6 / GEM-8 / NFR-8 (M_DEL2): process-wide registry of canonical live recording names
 * (`<name>` without `_trimmed` or extension) currently being saved, recovered, or deleted.
 *
 * Prevents `recoverOrphanedLiveSetVideosLocked` (triggered on Home/History revisits) from importing a
 * newly finished recording a second time while `startBackgroundLiveSetAnalysis` is awaiting CameraX
 * finalization or running `OfflinePosePass` before `dao.insertSet` commits (duplicate `set 175` of
 * `set 173`, `set 90` of `set 89`). Claims live only in memory and are released in `finally`, so a
 * failed or crashed save is still recovered on a later visit or launch.
 */
object LiveRecordingClaims {
    private class Entry(val mutex: Mutex = Mutex(), var refs: Int = 0)

    private val entries = mutableMapOf<String, Entry>()

    /**
     * Synchronously acquires a non-blocking claim on [recordingName], returning `true` when acquired
     * or `false` if already claimed (or if [recordingName] is null/blank). Callers receiving `true`
     * must call [release] with the same [recordingName] in a `finally` block.
     */
    fun tryClaim(recordingName: String?): Boolean {
        val key = recordingName?.trim()?.takeIf { it.isNotEmpty() } ?: return false
        synchronized(this) {
            val entry = entries.getOrPut(key) { Entry() }
            if (!entry.mutex.tryLock()) return false
            entry.refs += 1
            return true
        }
    }

    /** Returns `true` if [recordingName] currently has an active claim. */
    fun isClaimed(recordingName: String?): Boolean {
        val key = recordingName?.trim()?.takeIf { it.isNotEmpty() } ?: return false
        synchronized(this) {
            return entries[key]?.mutex?.isLocked == true
        }
    }

    /** Releases a claim previously acquired via [tryClaim]. */
    fun release(recordingName: String?) {
        val key = recordingName?.trim()?.takeIf { it.isNotEmpty() } ?: return
        synchronized(this) {
            val entry = entries[key] ?: return
            if (entry.mutex.isLocked) {
                entry.mutex.unlock()
            }
            entry.refs -= 1
            if (entry.refs <= 0 && !entry.mutex.isLocked) {
                entries.remove(key, entry)
            }
        }
    }

    /**
     * Suspends until [recordingName] is unclaimed, holds the claim across [block], and releases it in
     * `finally`. Runs [block] directly when [recordingName] is null/blank.
     */
    suspend fun <T> withClaim(recordingName: String?, block: suspend () -> T): T {
        val key = recordingName?.trim()?.takeIf { it.isNotEmpty() } ?: return block()
        val entry = synchronized(this) {
            entries.getOrPut(key) { Entry() }.also { it.refs += 1 }
        }
        try {
            entry.mutex.lock()
            try {
                return block()
            } finally {
                entry.mutex.unlock()
            }
        } finally {
            synchronized(this) {
                entry.refs -= 1
                if (entry.refs <= 0 && !entry.mutex.isLocked) {
                    entries.remove(key, entry)
                }
            }
        }
    }

    internal fun clearForTest() {
        synchronized(this) {
            entries.clear()
        }
    }
}
