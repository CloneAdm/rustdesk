package com.carriez.flutter_hbb

/** Associates an advancing hardware decoder with the foreground application. */
internal class W2DecoderPlayback {
    var owner: String? = null
        private set
    private var previous = emptyList<Long>()

    fun update(foreground: String?, counters: List<Long>): Boolean {
        if (counters.isEmpty()) {
            reset()
            return false
        }

        val sameChannels = previous.size == counters.size
        val restarted = sameChannels && counters.indices.any { counters[it] < previous[it] }
        if (!sameChannels || restarted) owner = null
        val advanced = sameChannels && counters.indices.any { counters[it] > previous[it] }
        if (owner == null && advanced) owner = foreground
        previous = counters

        // A paused player retains ownership. A decoder running in the background
        // must never pull a different foreground app into video mode.
        return foreground != null && owner == foreground
    }

    fun reset() {
        owner = null
        previous = emptyList()
    }
}
