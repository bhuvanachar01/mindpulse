package com.mindful.app.data.recording

import com.mindful.app.domain.model.Recording
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals

/** Field-by-field equality of two recordings, including every sample. */
object RecordingAssertions {

    fun assertSameRecording(expected: Recording, actual: Recording) {
        assertEquals(expected.recordingId, actual.recordingId)
        assertEquals(expected.status, actual.status)
        assertEquals(expected.startedAtWallMillis, actual.startedAtWallMillis)
        assertEquals(expected.endedAtWallMillis, actual.endedAtWallMillis)
        assertEquals(expected.integrity, actual.integrity)
        assertEquals(expected.phaseMarkers, actual.phaseMarkers)
        assertEquals(expected.segments.size, actual.segments.size)
        expected.segments.zip(actual.segments).forEach { (e, a) ->
            val at = "segment ${e.index}"
            assertEquals(at, e.index, a.index)
            assertEquals(at, e.source, a.source)
            assertEquals(at, e.deviceId, a.deviceId)
            assertEquals(at, e.deviceName, a.deviceName)
            assertEquals(at, e.deviceInfo, a.deviceInfo)
            assertEquals(at, e.startedAtWallMillis, a.startedAtWallMillis)
            assertEquals(at, e.endedAtWallMillis, a.endedAtWallMillis)
            assertEquals(at, e.endReason, a.endReason)
            assertEquals(at, e.endDetail, a.endDetail)
            assertEquals(at, e.statusReports, a.statusReports)
            assertEquals(at, e.ecgRuns.size, a.ecgRuns.size)
            e.ecgRuns.zip(a.ecgRuns).forEach { (x, y) ->
                assertEquals(at, x.streamSegment, y.streamSegment)
                assertArrayEquals(at, x.sampleIndex, y.sampleIndex)
                assertArrayEquals(at, x.ecgCounts, y.ecgCounts)
                assertArrayEquals(at, x.ch1Counts, y.ch1Counts)
                assertArrayEquals(at, x.deviceTimeUs, y.deviceTimeUs)
                assertArrayEquals(at, x.valid, y.valid)
                assertEquals(at, x.flags, y.flags)
                assertEquals(at, x.gaps, y.gaps)
            }
            assertEquals(at, e.gsrRuns.size, a.gsrRuns.size)
            e.gsrRuns.zip(a.gsrRuns).forEach { (x, y) ->
                assertEquals(at, x.streamSegment, y.streamSegment)
                assertArrayEquals(at, x.sampleIndex, y.sampleIndex)
                assertArrayEquals(at, x.rawCounts, y.rawCounts)
                assertArrayEquals(at, x.deviceTimeUs, y.deviceTimeUs)
                assertEquals(at, x.qualityFlags, y.qualityFlags)
                assertEquals(at, x.gaps, y.gaps)
            }
        }
    }
}
