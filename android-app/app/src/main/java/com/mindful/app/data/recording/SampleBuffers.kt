package com.mindful.app.data.recording

/** Growable primitive arrays, so a long recording stores samples without boxing. */
internal class LongBuffer(initial: Int = 1024) {
    private var data = LongArray(initial)
    var size = 0
        private set

    fun add(v: Long) {
        if (size == data.size) data = data.copyOf(data.size * 2)
        data[size++] = v
    }

    fun last(): Long = data[size - 1]
    fun toArray(): LongArray = data.copyOf(size)
}

internal class IntBuffer(initial: Int = 1024) {
    private var data = IntArray(initial)
    var size = 0
        private set

    fun add(v: Int) {
        if (size == data.size) data = data.copyOf(data.size * 2)
        data[size++] = v
    }

    fun toArray(): IntArray = data.copyOf(size)
}

internal class BooleanBuffer(initial: Int = 1024) {
    private var data = BooleanArray(initial)
    var size = 0
        private set

    fun add(v: Boolean) {
        if (size == data.size) data = data.copyOf(data.size * 2)
        data[size++] = v
    }

    fun toArray(): BooleanArray = data.copyOf(size)
}
