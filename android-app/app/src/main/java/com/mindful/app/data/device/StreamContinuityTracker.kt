package com.mindful.app.data.device

/**
 * Applies the protocol's receiver rules 2-5 (spec section 8) to one data stream.
 *
 * - `packet_seq` jumping forward by k > 1 means k - 1 packets were lost.
 * - A repeated or backward `packet_seq` is a duplicate and is dropped.
 * - `first_sample_index` beyond the previous last index + 1 counts lost samples.
 *   Lost samples are only counted, never filled in.
 * - A new segment starts at the first packet, when `packet_seq` is 0 (stream
 *   restarted), when sample indices go backwards while `packet_seq` advances,
 *   and after [reset] (reconnect; a device reboot always drops the link, so it is
 *   covered here). Gaps are not counted across segments.
 * - Device time is mapped to wall-clock time by anchoring the first packet of a
 *   segment to the receive time. The anchor includes BLE latency, so wall time
 *   is approximate; device time stays authoritative.
 */
class StreamContinuityTracker {

    sealed interface Result {
        data class Accepted(
            val newSegment: Boolean,
            val lostPackets: Long,
            val lostSamples: Long,
            val firstSampleWallClockMillis: Long
        ) : Result

        data object Duplicate : Result
    }

    private var lastSeq: Long? = null
    private var lastFirstSampleIndex: Long = -1
    private var lastSampleIndex: Long = 0
    private var anchorDeviceUs: Long = 0
    private var anchorWallMillis: Long = 0

    var segments: Int = 0
        private set

    /** Forget the stream; the next packet starts a new segment. */
    fun reset() {
        lastSeq = null
        lastFirstSampleIndex = -1
    }

    fun accept(
        packetSeq: Long,
        firstSampleIndex: Long,
        sampleCount: Int,
        firstSampleTimeUs: Long,
        lastSampleOffsetUs: Long,
        receivedAtWallMillis: Long
    ): Result {
        val previousSeq = lastSeq
        // An exact repeat (including of packet 0) is a duplicate, not a restart.
        if (previousSeq == packetSeq && firstSampleIndex == lastFirstSampleIndex) return Result.Duplicate
        val newSegment = previousSeq == null ||
            packetSeq == 0L ||
            packetSeq > previousSeq && firstSampleIndex <= lastSampleIndex

        var lostPackets = 0L
        var lostSamples = 0L
        if (!newSegment) {
            if (packetSeq <= previousSeq!!) return Result.Duplicate
            lostPackets = packetSeq - previousSeq - 1
            lostSamples = (firstSampleIndex - (lastSampleIndex + 1)).coerceAtLeast(0)
        } else {
            segments++
            // The packet arrives just after its last sample; anchor its first sample.
            anchorDeviceUs = firstSampleTimeUs
            anchorWallMillis = receivedAtWallMillis - lastSampleOffsetUs / 1000
        }

        lastSeq = packetSeq
        lastFirstSampleIndex = firstSampleIndex
        lastSampleIndex = firstSampleIndex + sampleCount - 1
        return Result.Accepted(
            newSegment = newSegment,
            lostPackets = lostPackets,
            lostSamples = lostSamples,
            firstSampleWallClockMillis = anchorWallMillis + (firstSampleTimeUs - anchorDeviceUs) / 1000
        )
    }
}
