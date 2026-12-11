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
        var playerPackage: String? = null
            private set

        fun supportsDevice(packageName: String): Boolean =
            packageName == "com.carriez.flutter_hbb.audiotest" &&
                Build.MODEL == "W2" && Build.DEVICE == "p281"

        fun supports(packageName: String, width: Int, height: Int, scale: Int): Boolean =
            supportsDevice(packageName) && width * scale == 1920 && height * scale == 1080

        private fun decoderCounters(): List<Long> {
            return try {
                decoderStatus.useLines { lines ->
                    lines.mapNotNull { line ->
                        val name = line.substringBefore(':').trim()
                        if (name == "frame count") line.substringAfter(':').trim().toLongOrNull()
                        else null
                    }.toList()
                }
            } catch (_: IOException) {
                emptyList()
            }
        }
    }


    private val playback = W2DecoderPlayback()
    private var handle = 0L
    private var currentQuality: W2VideoAppPreferences.Quality? = null
    private var poll: Runnable? = null
    private var watch: Runnable? = null
    private var lastProjection: ByteBuffer? = null
    private var retryAt = 0L
    private var active = false

    // Both sources run on the service looper and feed the same RustDesk frame queue.
    fun start(
        width: Int, height: Int, excludedPackages: Set<String>, preferences: W2VideoAppPreferences
    ) {
        handler.post {
            reset()
            val task = object : Runnable {
                override fun run() {
                    val foreground = InputService.ctx?.foregroundPackage()
                        ?.takeUnless { it in excludedPackages }
                    val videoOnScreen = playback.update(foreground, decoderCounters())
                    playerPackage = if (videoOnScreen) foreground else null
                    val quality = preferences.quality()
                    if (handle != 0L && currentQuality != quality) releaseVideo()
                    if (!videoOnScreen || foreground == null || !preferences.allows(foreground)) {
                        if (handle != 0L) releaseVideo()
                        retryAt = 0L
                    } else if (handle == 0L && SystemClock.uptimeMillis() >= retryAt &&
                        nativeLoaded
                    ) {
                        openVideo(width, height, quality)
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

    private fun openVideo(width: Int, height: Int, quality: W2VideoAppPreferences.Quality) {
        var actualQuality = quality
        handle = openCapture(quality.width, quality.height, quality.fps)
        if (handle == 0L && quality.width != 320) {
            actualQuality = W2VideoAppPreferences.Quality(320, 180, quality.fps)
            handle = openCapture(actualQuality.width, actualQuality.height, actualQuality.fps)
            if (handle != 0L) Log.w(TAG, "Requested resolution unavailable, using 320x180")
        }
        if (handle == 0L) {
            retryAt = SystemClock.uptimeMillis() + 5000L
            Log.w(TAG, "Amlogic capture unavailable, using sharp desktop capture")
            return
        }

        currentQuality = quality
        val buffer = ByteBuffer.allocateDirect(width * height * 4)
        var lastFrameAt = SystemClock.uptimeMillis()
        var frameCount = 0
        val task = object : Runnable {
            override fun run() {
                val result = readFrame(handle, buffer, width, height)
                val now = SystemClock.uptimeMillis()
                val timeout = if (frameCount == 0) 1800L else 1200L
                if (result < 0 || now - lastFrameAt > timeout) {
                    Log.w(TAG, "Amlogic capture stalled, returning to desktop capture")
                    retryAt = now + 5000L
                    releaseVideo()
                    return
                }
                if (result == 1) {
                    if (!active) Log.i(TAG, "Video mode: Amlogic capture (${playback.owner}, ${actualQuality.width}x${actualQuality.height} at ${actualQuality.fps} fps)")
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
        currentQuality = null
        if (wasActive) {
            Log.i(TAG, "Desktop mode: MediaProjection")
            lastProjection?.let { FFI.onVideoFrameUpdate(it) }
        }
        lastProjection = null
    }

    private fun reset() {
        watch?.let { handler.removeCallbacks(it) }
        watch = null
        playerPackage = null
        playback.reset()
        retryAt = 0L
        // A service restart can change the negotiated frame dimensions.
        lastProjection = null
        releaseVideo()
    }

    private external fun openCapture(width: Int, height: Int, fps: Int): Long
    private external fun readFrame(handle: Long, output: ByteBuffer, width: Int, height: Int): Int
    private external fun closeCapture(handle: Long)
}
