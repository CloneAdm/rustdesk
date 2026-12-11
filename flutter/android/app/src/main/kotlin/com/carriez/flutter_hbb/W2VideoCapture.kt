package com.carriez.flutter_hbb

import android.os.Build
import android.os.Handler
import android.os.SystemClock
import android.util.Log
import androidx.annotation.Keep
import ffi.FFI
import java.nio.ByteBuffer

@Keep
internal class W2VideoCapture(private val handler: Handler) {
    companion object {
        private const val TAG = "RustDeskW2Video"
        private val nativeLoaded by lazy {
            try {
                System.loadLibrary("rustdesk_w2capture")
                true
            } catch (error: UnsatisfiedLinkError) {
                Log.w(TAG, "Amlogic capture library unavailable", error)
                false
            }
        }

        fun supports(packageName: String, width: Int, height: Int, scale: Int): Boolean =
            packageName == "com.carriez.flutter_hbb.audiotest" &&
                Build.MODEL == "W2" && Build.DEVICE == "p281" &&
                width * scale == 1920 && height * scale == 1080
    }

    private var handle = 0L
    private var poll: Runnable? = null
    var active = false
        private set

    // Capture, JNI buffer writes and MediaProjection callbacks share the service looper.
    fun start(width: Int, height: Int) {
        handler.post {
            release()
            if (!nativeLoaded) return@post
            handle = openCapture()
            if (handle == 0L) {
                Log.w(TAG, "Could not start Amlogic capture, using MediaProjection")
                return@post
            }

            val buffer = ByteBuffer.allocateDirect(width * height * 4)
            var lastFrameAt = SystemClock.uptimeMillis()
            var frameCount = 0
            val task = object : Runnable {
                override fun run() {
                    val result = readFrame(handle, buffer, width, height)
                    val now = SystemClock.uptimeMillis()
                    if (result < 0 || now - lastFrameAt > 750L) {
                        Log.w(TAG, "Amlogic capture stalled, using MediaProjection")
                        release()
                        return
                    }
                    if (result == 1) {
                        active = true
                        lastFrameAt = now
                        FFI.onVideoFrameUpdate(buffer)
                        frameCount++
                        if (frameCount == 1 || frameCount % 100 == 0) {
                            Log.d(TAG, "Submitted Amlogic frame ${frameCount} (${width}x${height})")
                        }
                    }
                    handler.postDelayed(this, 8L)
                }
            }
            poll = task
            handler.post(task)
        }
    }

    fun stop() {
        handler.post { release() }
    }

    private fun release() {
        poll?.let { handler.removeCallbacks(it) }
        poll = null
        active = false
        if (handle != 0L) closeCapture(handle)
        handle = 0L
    }

    private external fun openCapture(): Long
    private external fun readFrame(handle: Long, output: ByteBuffer, width: Int, height: Int): Int
    private external fun closeCapture(handle: Long)
}
