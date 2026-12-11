package com.carriez.flutter_hbb

import android.os.Build
import android.os.Handler
import android.os.SystemClock
import android.util.Log
import androidx.annotation.Keep
import ffi.FFI
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer

@Keep
internal class W2VideoCapture(private val handler: Handler) {
    companion object {
        private const val TAG = "RustDeskW2Video"
        const val FREEZONA_PACKAGE = "free.zona"
        private val decoderStatus = File("/sys/class/vdec/vdec_status")
        private val nativeLoaded by lazy {
            try {
                System.loadLibrary("rustdesk_w2capture")
                true
            } catch (error: UnsatisfiedLinkError) {
                Log.w(TAG, "Amlogic capture library unavailable", error)
                false
            }
        }

        @Volatile
        var freeZonaPlayerOpen = false
            private set

        fun supports(packageName: String, width: Int, height: Int, scale: Int): Boolean =
            packageName == "com.carriez.flutter_hbb.audiotest" &&
                Build.MODEL == "W2" && Build.DEVICE == "p281" &&
                width * scale == 1920 && height * scale == 1080

        private fun isFreeZonaDecoding(): Boolean {
            if (InputService.ctx?.foregroundPackage() != FREEZONA_PACKAGE) return false
            return try {
                // The decoder stays open during a pause and closes when the player exits.
                decoderStatus.useLines { lines ->
                    lines.any { it.trimStart().startsWith("device name :") }
                }
            } catch (_: IOException) {
                false
            }
        }
    }

    private var handle = 0L
    private var poll: Runnable? = null
    private var watch: Runnable? = null
    private var lastProjection: ByteBuffer? = null
    private var retryAt = 0L
    private var active = false

    // Both sources run on the service looper and feed the same RustDesk frame queue.
    fun start(width: Int, height: Int) {
        handler.post {
            reset()
            val task = object : Runnable {
                override fun run() {
                    freeZonaPlayerOpen = isFreeZonaDecoding()
                    if (!freeZonaPlayerOpen) {
                        if (handle != 0L) releaseVideo()
                        retryAt = 0L
                    } else if (handle == 0L && SystemClock.uptimeMillis() >= retryAt &&
                        nativeLoaded
                    ) {
                        openVideo(width, height)
                    }
                    handler.postDelayed(this, 400L)
                }
            }
            watch = task
            handler.post(task)
        }
    }

    fun projectionFrame(buffer: ByteBuffer) {
        if (!active) {
            FFI.onVideoFrameUpdate(buffer)
            return
        }
        // Keep the latest sharp frame ready when a static screen replaces the player.
        val saved = lastProjection?.takeIf { it.capacity() == buffer.remaining() }
            ?: ByteBuffer.allocateDirect(buffer.remaining()).also { lastProjection = it }
        saved.clear()
        saved.put(buffer)
        saved.rewind()
    }

    fun stop() {
        handler.post { reset() }
    }

    private fun openVideo(width: Int, height: Int) {
        handle = openCapture()
        if (handle == 0L) {
            retryAt = SystemClock.uptimeMillis() + 5000L
            Log.w(TAG, "Amlogic capture unavailable, using sharp desktop capture")
            return
        }

        val buffer = ByteBuffer.allocateDirect(width * height * 4)
        var lastFrameAt = SystemClock.uptimeMillis()
        var frameCount = 0
        val task = object : Runnable {
            override fun run() {
                val result = readFrame(handle, buffer, width, height)
                val now = SystemClock.uptimeMillis()
                if (result < 0 || now - lastFrameAt > 750L) {
                    Log.w(TAG, "Amlogic capture stalled, returning to desktop capture")
                    retryAt = now + 5000L
                    releaseVideo()
                    return
                }
                if (result == 1) {
                    if (!active) Log.i(TAG, "Video mode: Amlogic capture")
                    active = true
                    lastFrameAt = now
                    FFI.onVideoFrameUpdate(buffer)
                    frameCount++
                    if (frameCount % 100 == 0) {
                        Log.d(TAG, "Submitted Amlogic frame ${frameCount}")
                    }
                }
                handler.postDelayed(this, 8L)
            }
        }
        poll = task
        handler.post(task)
    }

    private fun releaseVideo() {
        val wasActive = active
        poll?.let { handler.removeCallbacks(it) }
        poll = null
        active = false
        if (handle != 0L) closeCapture(handle)
        handle = 0L
        if (wasActive) {
            Log.i(TAG, "Desktop mode: MediaProjection")
            lastProjection?.let { FFI.onVideoFrameUpdate(it) }
        }
        lastProjection = null
    }

    private fun reset() {
        watch?.let { handler.removeCallbacks(it) }
        watch = null
        freeZonaPlayerOpen = false
        retryAt = 0L
        // A service restart can change the negotiated frame dimensions.
        lastProjection = null
        releaseVideo()
    }

    private external fun openCapture(): Long
    private external fun readFrame(handle: Long, output: ByteBuffer, width: Int, height: Int): Int
    private external fun closeCapture(handle: Long)
}
