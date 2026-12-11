package dev.eddux.clashcapture

/** Thread-safe sliding buffer holding up to 7 frames at ~1 FPS to sample [-6s, -4s, -2s, 0s]. */
class FrameRingBuffer(private val maxCapacity: Int = 7) {
    private data class Entry(val timestampMs: Long, val frameBase64: String)

    private val entries = ArrayDeque<Entry>(maxCapacity)

    @Synchronized
    fun push(timestampMs: Long, frameBase64: String) {
        if (entries.size == maxCapacity) {
            entries.removeFirst()
        }
        entries.addLast(Entry(timestampMs, frameBase64))
    }

    /** Returns the latest timestamp and 4 sampled frames, or null until 4 frames exist. */
    @Synchronized
    fun snapshotFourFrames(): Pair<Long, List<String>>? {
        val size = entries.size
        if (size < 4) return null

        val list = entries.toList()
        val i0 = (size - 7).coerceAtLeast(0)
        val i1 = (size - 5).coerceAtLeast(0)
        val i2 = (size - 3).coerceAtLeast(0)
        val i3 = size - 1

        val sampled = listOf(
            list[i0].frameBase64,
            list[i1].frameBase64,
            list[i2].frameBase64,
            list[i3].frameBase64,
        )
        return list[i3].timestampMs to sampled
    }

    @Synchronized
    fun clear() {
        entries.clear()
    }

    @Synchronized
    fun size(): Int = entries.size
}
