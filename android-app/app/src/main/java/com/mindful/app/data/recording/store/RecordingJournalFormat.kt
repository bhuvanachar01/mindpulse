package com.mindful.app.data.recording.store

import com.mindful.app.data.recording.EcgChunk
import com.mindful.app.data.recording.GsrChunk
import com.mindful.app.data.recording.IntegrityDelta
import com.mindful.app.data.recording.RecorderCapacity
import com.mindful.app.data.recording.RecordingEvents
import com.mindful.app.data.recording.RecordingModel
import com.mindful.app.data.recording.ProtocolPhases
import com.mindful.app.domain.model.DataQualityFlag
import com.mindful.app.domain.model.PhaseMarker
import com.mindful.app.domain.model.ProtocolPhase
import com.mindful.app.domain.model.RecordingStatus
import com.mindful.app.domain.model.SegmentEndReason
import com.mindful.app.domain.model.SensorDeviceInfo
import com.mindful.app.domain.model.SensorDeviceStatus
import com.mindful.app.domain.model.SensorSourceKind
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.security.DigestInputStream
import java.security.MessageDigest
import java.util.zip.CRC32

/**
 * The on-disk journal of one recording ("aimh.recording-journal.v1").
 *
 * The file is the 8-byte magic `AIMHJRNL` followed by records, appended in the
 * order the recorder produced them. Each record is framed as
 * `type u8 | length u32 | payload | crc32 u32`, little-endian, where the CRC
 * covers type, length and payload. The first record is BEGIN; a recording closed
 * normally ends with END. Enum values are stored as the explicit codes below,
 * never as ordinals, so reordering an enum cannot change old files.
 *
 * A reader replays records until the end of the file, an incomplete record (an
 * interrupted write) or a failed check; everything before that point is intact.
 */
object JournalFormat {
    val MAGIC: ByteArray = "AIMHJRNL".toByteArray(Charsets.US_ASCII)
    /** 2 adds PHASE_MARK records. Version 1 journals (no marks) are still read. */
    const val FORMAT_VERSION = 2
    const val OLDEST_READABLE_VERSION = 1
    const val FILE_SUFFIX = ".aimhrec"

    /** type (1) + length (4) + crc32 (4). */
    const val FRAME_BYTES = 9
    const val MAX_RECORD_BYTES = 1 shl 20
    const val MAX_STRING_BYTES = 1_024
    const val MAX_REGISTERS = 64

    /** Records between file syncs while recording; END always syncs. */
    const val SYNC_EVERY_RECORDS = 64

    const val BEGIN = 1
    const val SEGMENT_OPENED = 2
    const val SEGMENT_INFO = 3
    const val STATUS_REPORT = 4
    const val ECG = 5
    const val GSR = 6
    const val SEGMENT_CLOSED = 7
    const val COUNTED = 8
    const val STATUS_CHANGED = 9
    const val END = 10
    const val PHASE_MARK = 11

    fun sourceCode(s: SensorSourceKind): Int = when (s) {
        SensorSourceKind.SIMULATED -> 1
        SensorSourceKind.BLE_DEVICE -> 2
    }

    fun source(code: Int): SensorSourceKind = when (code) {
        1 -> SensorSourceKind.SIMULATED
        2 -> SensorSourceKind.BLE_DEVICE
        else -> throw JournalFormatException("unknown source code $code")
    }

    fun endReasonCode(r: SegmentEndReason): Int = when (r) {
        SegmentEndReason.LINK_LOST -> 1
        SegmentEndReason.USER_DISCONNECTED -> 2
        SegmentEndReason.SOURCE_CHANGED -> 3
        SegmentEndReason.RECORDING_STOPPED -> 4
        SegmentEndReason.CAPACITY_REACHED -> 5
        SegmentEndReason.INTERRUPTED -> 6
    }

    fun endReason(code: Int): SegmentEndReason = when (code) {
        1 -> SegmentEndReason.LINK_LOST
        2 -> SegmentEndReason.USER_DISCONNECTED
        3 -> SegmentEndReason.SOURCE_CHANGED
        4 -> SegmentEndReason.RECORDING_STOPPED
        5 -> SegmentEndReason.CAPACITY_REACHED
        6 -> SegmentEndReason.INTERRUPTED
        else -> throw JournalFormatException("unknown segment end reason code $code")
    }

    fun phaseCode(p: ProtocolPhase?): Int = when (p) {
        null -> 0
        ProtocolPhase.BASELINE -> 1
        ProtocolPhase.STRESS_TASK -> 2
        ProtocolPhase.RECOVERY -> 3
    }

    fun phase(code: Int): ProtocolPhase? = when (code) {
        0 -> null
        1 -> ProtocolPhase.BASELINE
        2 -> ProtocolPhase.STRESS_TASK
        3 -> ProtocolPhase.RECOVERY
        else -> throw JournalFormatException("unknown protocol phase code $code")
    }

    fun statusCode(s: RecordingStatus): Int = when (s) {
        RecordingStatus.RECORDING -> 1
        RecordingStatus.STOPPED -> 2
        RecordingStatus.STOPPED_CAPACITY -> 3
        RecordingStatus.IDLE -> throw IllegalArgumentException("IDLE is not a recording status")
    }

    fun status(code: Int): RecordingStatus = when (code) {
        1 -> RecordingStatus.RECORDING
        2 -> RecordingStatus.STOPPED
        3 -> RecordingStatus.STOPPED_CAPACITY
        else -> throw JournalFormatException("unknown recording status code $code")
    }

    private fun flagBit(f: DataQualityFlag): Int = when (f) {
        DataQualityFlag.SIMULATED -> 1
        DataQualityFlag.TEST_SIGNAL -> 1 shl 1
        DataQualityFlag.RESPIRATION_UNVERIFIED -> 1 shl 2
        DataQualityFlag.LEAD_OFF_NOT_MONITORED -> 1 shl 3
        DataQualityFlag.GAP_BEFORE -> 1 shl 4
        DataQualityFlag.GSR_UNVALIDATED -> 1 shl 5
    }

    fun flagBits(flags: Set<DataQualityFlag>): Int = flags.fold(0) { acc, f -> acc or flagBit(f) }

    fun flags(bits: Int): Set<DataQualityFlag> {
        val known = DataQualityFlag.entries.fold(0) { acc, f -> acc or flagBit(f) }
        if (bits and known.inv() != 0) throw JournalFormatException("unknown quality flag bits 0x${bits.toString(16)}")
        return DataQualityFlag.entries.filterTo(LinkedHashSet()) { bits and flagBit(it) != 0 }
    }

    /**
     * The largest journal a recording within [c] can produce: every sample in its
     * own packet, every status report and segment used, strings at their limit,
     * and a counter record before every other record. A free-space check against
     * this bound guarantees the recording fits.
     */
    fun maxJournalBytes(c: RecorderCapacity): Long {
        val counted = FRAME_BYTES + 36L
        val str = 2L + MAX_STRING_BYTES
        val info = str + 8 + 5 * 4 + 2 + MAX_REGISTERS * 4L
        val segment = (FRAME_BYTES + 1 + 2 * str + 1 + info + 8) + (FRAME_BYTES + info) +
            (FRAME_BYTES + 1 + 1 + str + 1 + 8) + 3 * counted
        val ecg = (c.maxEcgSamples + 2L) * (FRAME_BYTES + 35 + 17 + counted)
        val gsr = (c.maxGsrSamples + 2L) * (FRAME_BYTES + 34 + 12 + counted)
        val status = c.maxStatusReports * (FRAME_BYTES + 2 + 7 * 8 + 2 * 4 + counted)
        val fixed = MAGIC.size + (FRAME_BYTES + 4 + str + 8 + 16) + 2 * (FRAME_BYTES + 1 + counted) +
            (FRAME_BYTES + 8 + counted)
        val marks = ProtocolPhases.MAX_MARKERS *
            (FRAME_BYTES + 4 + 1 + 1 + 2 + 4L * ProtocolPhases.MAX_TASK_LABEL_CHARS + 8 + 4 + 8 + 8 + counted)
        return ecg + gsr + status + c.maxSegments * segment + fixed + marks
    }
}

/** A journal record that cannot be decoded or applied. */
class JournalFormatException(message: String) : IOException(message)

/** Byte destination of a journal: a file in the app, a failing one in tests. */
interface JournalSink {
    fun write(bytes: ByteArray, offset: Int, length: Int)

    /** Makes everything written so far durable. */
    fun sync()

    fun close()
}

/** Appends to a new file; refuses to overwrite an existing one. */
class FileJournalSink(file: File) : JournalSink {
    private val out: FileOutputStream

    init {
        if (!file.createNewFile()) throw IOException("journal ${file.name} already exists")
        out = FileOutputStream(file, true)
    }

    override fun write(bytes: ByteArray, offset: Int, length: Int) = out.write(bytes, offset, length)

    override fun sync() {
        out.flush()
        out.fd.sync()
    }

    override fun close() = out.close()
}

/** Little-endian record payload builder; the 5 frame-header bytes are reserved at the front. */
private class RecordEncoder {
    var buf = ByteArray(4_096)
        private set
    var size = 0
        private set

    fun reset() {
        size = 5
    }

    private fun ensure(n: Int) {
        if (size + n > buf.size) buf = buf.copyOf(maxOf(buf.size * 2, size + n))
    }

    fun u8(v: Int) {
        ensure(1)
        buf[size++] = v.toByte()
    }

    fun u16(v: Int) {
        require(v in 0..0xFFFF) { "u16 out of range: $v" }
        ensure(2)
        buf[size++] = v.toByte()
        buf[size++] = (v ushr 8).toByte()
    }

    fun i32(v: Int) {
        ensure(4)
        for (k in 0 until 4) buf[size++] = (v ushr (8 * k)).toByte()
    }

    fun i64(v: Long) {
        ensure(8)
        for (k in 0 until 8) buf[size++] = (v ushr (8 * k)).toByte()
    }

    fun f64(v: Double) = i64(v.toRawBits())

    fun bool(v: Boolean) = u8(if (v) 1 else 0)

    fun str(s: String) {
        val b = s.toByteArray(Charsets.UTF_8)
        require(b.size <= JournalFormat.MAX_STRING_BYTES) { "string of ${b.size} bytes exceeds the journal limit" }
        u16(b.size)
        ensure(b.size)
        b.copyInto(buf, size)
        size += b.size
    }

    /** Writes the frame header into the reserved bytes and appends the CRC. Returns the frame length. */
    fun seal(type: Int, crc: CRC32): Int {
        val length = size - 5
        require(length <= JournalFormat.MAX_RECORD_BYTES) { "record of $length bytes exceeds the journal limit" }
        buf[0] = type.toByte()
        for (k in 0 until 4) buf[1 + k] = (length ushr (8 * k)).toByte()
        crc.reset()
        crc.update(buf, 0, size)
        i32(crc.value.toInt())
        return size
    }
}

/** Little-endian reader over one record's payload. */
private class RecordDecoder(private val buf: ByteArray, private val length: Int) {
    private var pos = 0

    private fun need(n: Int) {
        if (pos + n > length) throw JournalFormatException("record payload ends early")
    }

    fun u8(): Int {
        need(1)
        return buf[pos++].toInt() and 0xFF
    }

    fun u16(): Int = u8() or (u8() shl 8)

    fun i32(): Int {
        need(4)
        var v = 0
        for (k in 0 until 4) v = v or ((buf[pos++].toInt() and 0xFF) shl (8 * k))
        return v
    }

    fun i64(): Long {
        need(8)
        var v = 0L
        for (k in 0 until 8) v = v or ((buf[pos++].toLong() and 0xFF) shl (8 * k))
        return v
    }

    fun f64(): Double = Double.fromBits(i64())

    fun bool(): Boolean = when (val b = u8()) {
        0 -> false
        1 -> true
        else -> throw JournalFormatException("bad boolean byte $b")
    }

    fun str(): String {
        val n = u16()
        if (n > JournalFormat.MAX_STRING_BYTES) throw JournalFormatException("string of $n bytes exceeds the limit")
        need(n)
        return String(buf, pos, n, Charsets.UTF_8).also { pos += n }
    }

    fun count(perItemBytes: Int): Int {
        val n = i32()
        if (n < 0 || n.toLong() * perItemBytes > length - pos) throw JournalFormatException("bad element count $n")
        return n
    }

    fun end() {
        if (pos != length) throw JournalFormatException("${length - pos} unexpected bytes at the end of a record")
    }
}

/**
 * Writes a recording's events to a [JournalSink] as they happen. Counter
 * increments are kept pending and written just before the next record (and
 * before END), so a stream of discards after capacity cannot grow the file
 * without bound. Not thread-safe: the recorder calls it under its lock.
 */
class JournalWriter(
    private val sink: JournalSink,
    recordingId: String,
    startedAtWallMillis: Long,
    capacity: RecorderCapacity
) : RecordingEvents {
    private val enc = RecordEncoder()
    private val crc = CRC32()
    private val digest: MessageDigest = MessageDigest.getInstance("SHA-256")
    private var pending = IntegrityDelta()
    private var recordsSinceSync = 0
    private var closed = false

    var bytesWritten = 0L
        private set

    init {
        writeBytes(JournalFormat.MAGIC, JournalFormat.MAGIC.size)
        record(JournalFormat.BEGIN) {
            i32(JournalFormat.FORMAT_VERSION)
            str(recordingId)
            i64(startedAtWallMillis)
            i32(capacity.maxEcgSamples)
            i32(capacity.maxGsrSamples)
            i32(capacity.maxStatusReports)
            i32(capacity.maxSegments)
        }
        sink.sync()
    }

    override fun segmentOpened(
        source: SensorSourceKind,
        deviceId: String,
        deviceName: String,
        info: SensorDeviceInfo?,
        startedAtWallMillis: Long
    ) = record(JournalFormat.SEGMENT_OPENED) {
        u8(JournalFormat.sourceCode(source))
        str(deviceId)
        str(deviceName)
        bool(info != null)
        info?.let { putInfo(it) }
        i64(startedAtWallMillis)
    }

    override fun segmentInfo(info: SensorDeviceInfo) = record(JournalFormat.SEGMENT_INFO) { putInfo(info) }

    override fun statusReport(status: SensorDeviceStatus) = record(JournalFormat.STATUS_REPORT) {
        val bits = listOf(
            status.ads1292rReady, status.ecgStreaming, status.testSignalOn, status.ads1115Ready, status.gsrStreaming,
            status.drdyTimeout, status.leadOffNotMonitored, status.respirationUnverified, status.gsrUnvalidated,
            status.mtuTooSmall
        ).foldIndexed(0) { k, acc, b -> if (b) acc or (1 shl k) else acc }
        u16(bits)
        i64(status.ecgFrames)
        i64(status.ecgMissed)
        i64(status.ecgBadStatus)
        i64(status.gsrSamples)
        i64(status.gsrTimeouts)
        i64(status.blePacketsDropped)
        i32(status.attMtu)
        i32(status.controlRejected)
        i64(status.deviceTimeUs)
    }

    override fun ecg(chunk: EcgChunk) = record(JournalFormat.ECG) {
        i32(chunk.streamSegment)
        i64(chunk.lostPackets)
        i64(chunk.lostSamples)
        i64(chunk.firstSampleIndex)
        i32(chunk.size)
        bool(chunk.ch1Counts != null)
        u16(JournalFormat.flagBits(chunk.flags))
        chunk.ecgCounts.forEach { i32(it) }
        chunk.ch1Counts?.forEach { i32(it) }
        chunk.deviceTimeUs.forEach { i64(it) }
        chunk.valid.forEach { bool(it) }
    }

    override fun gsr(chunk: GsrChunk) = record(JournalFormat.GSR) {
        i32(chunk.streamSegment)
        i64(chunk.lostPackets)
        i64(chunk.lostSamples)
        i64(chunk.firstSampleIndex)
        i32(chunk.size)
        u16(JournalFormat.flagBits(chunk.flags))
        chunk.rawCounts.forEach { i32(it) }
        chunk.deviceTimeUs.forEach { i64(it) }
    }

    override fun segmentClosed(reason: SegmentEndReason, detail: String?, endedAtWallMillis: Long?) =
        record(JournalFormat.SEGMENT_CLOSED) {
            u8(JournalFormat.endReasonCode(reason))
            bool(detail != null)
            detail?.let { str(it) }
            bool(endedAtWallMillis != null)
            endedAtWallMillis?.let { i64(it) }
        }

    override fun counted(delta: IntegrityDelta) {
        check(!closed) { "journal is closed" }
        pending += delta
    }

    override fun statusChanged(status: RecordingStatus) =
        record(JournalFormat.STATUS_CHANGED) { u8(JournalFormat.statusCode(status)) }

    override fun phaseMarked(marker: PhaseMarker) = record(JournalFormat.PHASE_MARK) {
        i32(marker.index)
        u8(JournalFormat.phaseCode(marker.phase))
        bool(marker.taskLabel != null)
        marker.taskLabel?.let { str(it) }
        i64(marker.wallMillis)
        i32(marker.segmentIndex)
        i64(marker.deviceTimeUs)
        i64(marker.sampleIndex)
    }

    /** Writes END, syncs and closes. Returns the SHA-256 (hex) of the complete file. */
    fun finish(endedAtWallMillis: Long): String {
        record(JournalFormat.END) { i64(endedAtWallMillis) }
        sink.sync()
        sink.close()
        closed = true
        return digest.digest().toHex()
    }

    fun closeQuietly() {
        if (closed) return
        closed = true
        try {
            sink.close()
        } catch (_: IOException) {
        }
    }

    private fun RecordEncoder.putInfo(info: SensorDeviceInfo) {
        require(info.ads1292rRegisters.size <= JournalFormat.MAX_REGISTERS) { "too many registers" }
        str(info.firmwareVersion)
        f64(info.ecgNominalRateHz)
        i32(info.ecgCh2Gain)
        i32(info.ecgCh1Gain)
        i32(info.ecgVrefMillivolts)
        i32(info.gsrFullScaleMillivolts)
        i32(info.gsrNominalRateHz)
        u16(info.ads1292rRegisters.size)
        info.ads1292rRegisters.forEach { i32(it) }
    }

    private inline fun record(type: Int, body: RecordEncoder.() -> Unit) {
        check(!closed) { "journal is closed" }
        if (type != JournalFormat.COUNTED && !pending.isEmpty) {
            val p = pending
            pending = IntegrityDelta()
            frame(JournalFormat.COUNTED) {
                i64(p.malformedValues)
                i64(p.duplicatePackets)
                i64(p.transportOverflowEvents)
                i64(p.samplesDiscardedAtCapacity)
                i32(p.linkLosses)
            }
        }
        frame(type, body)
    }

    private inline fun frame(type: Int, body: RecordEncoder.() -> Unit) {
        enc.reset()
        enc.body()
        val length = enc.seal(type, crc)   // may grow the buffer, so read it afterwards
        writeBytes(enc.buf, length)
        if (++recordsSinceSync >= JournalFormat.SYNC_EVERY_RECORDS) {
            sink.sync()
            recordsSinceSync = 0
        }
    }

    private fun writeBytes(bytes: ByteArray, length: Int) {
        sink.write(bytes, 0, length)   // one write per record, so a killed process leaves at most one partial record
        digest.update(bytes, 0, length)
        bytesWritten += length
    }
}

/** What reading a journal back produced. Everything up to [validBytes] replayed intact. */
class JournalReplay(
    /** Null when not even the BEGIN record could be read. */
    val model: RecordingModel?,
    val capacity: RecorderCapacity?,
    /** The END record was present: the app closed the recording normally. */
    val ended: Boolean,
    val validBytes: Long,
    val fileBytes: Long,
    /** SHA-256 (hex) of the whole file as read, including any damaged tail. */
    val sha256: String,
    /** Why the replay stopped before the end of the file; null if it reached the end cleanly. */
    val error: String?
) {
    val discardedBytes: Long get() = fileBytes - validBytes
}

object JournalReader {

    fun replay(file: File): JournalReplay {
        val digest = MessageDigest.getInstance("SHA-256")
        DigestInputStream(BufferedInputStream(FileInputStream(file), 64 * 1024), digest).use { input ->
            val r = replayStream(input)
            val drain = ByteArray(8_192)
            while (input.read(drain) >= 0) Unit   // the rest of the file still counts toward the checksum
            return JournalReplay(
                r.model, r.capacity, r.ended, r.validBytes, file.length(), digest.digest().toHex(), r.error
            )
        }
    }

    private class Partial(
        val model: RecordingModel?,
        val capacity: RecorderCapacity?,
        val ended: Boolean,
        val validBytes: Long,
        val error: String?
    )

    private fun replayStream(input: InputStream): Partial {
        val magic = ByteArray(JournalFormat.MAGIC.size)
        if (readFully(input, magic, magic.size) != magic.size || !magic.contentEquals(JournalFormat.MAGIC)) {
            return Partial(null, null, false, 0, "not an AIMH recording journal")
        }
        var valid = magic.size.toLong()
        var model: RecordingModel? = null
        var capacity: RecorderCapacity? = null
        var ended = false
        var version = 0
        val header = ByteArray(5)
        val crcBytes = ByteArray(4)
        var payload = ByteArray(4_096)
        val crc = CRC32()

        fun stop(reason: String) = Partial(model, capacity, ended, valid, reason)

        while (true) {
            val h = readFully(input, header, 5)
            if (h == 0) return Partial(model, capacity, ended, valid, null)   // clean end of file
            if (h < 5) return stop("incomplete record header at byte $valid")
            val type = header[0].toInt() and 0xFF
            val length = (0 until 4).fold(0) { acc, k -> acc or ((header[1 + k].toInt() and 0xFF) shl (8 * k)) }
            if (length < 0 || length > JournalFormat.MAX_RECORD_BYTES) return stop("record length $length out of range at byte $valid")
            if (payload.size < length) payload = ByteArray(length)
            if (readFully(input, payload, length) < length || readFully(input, crcBytes, 4) < 4) {
                return stop("incomplete record at byte $valid")
            }
            crc.reset()
            crc.update(header, 0, 5)
            crc.update(payload, 0, length)
            val stored = (0 until 4).fold(0) { acc, k -> acc or ((crcBytes[k].toInt() and 0xFF) shl (8 * k)) }
            if (stored != crc.value.toInt()) return stop("checksum mismatch in record at byte $valid")
            if (ended) return stop("data after the end marker at byte $valid")
            try {
                val d = RecordDecoder(payload, length)
                if (model == null) {
                    if (type != JournalFormat.BEGIN) return stop("first record is not BEGIN")
                    version = d.i32()
                    if (version !in JournalFormat.OLDEST_READABLE_VERSION..JournalFormat.FORMAT_VERSION) {
                        return stop("unsupported journal format version $version")
                    }
                    val id = d.str()
                    val startedAt = d.i64()
                    capacity = RecorderCapacity(d.i32(), d.i32(), d.i32(), d.i32())
                    d.end()
                    model = RecordingModel(id, startedAt)
                } else {
                    when (type) {
                        JournalFormat.END -> {
                            val endedAt = d.i64()
                            d.end()
                            model.markEnded(endedAt)
                            ended = true
                        }
                        JournalFormat.PHASE_MARK -> {
                            if (version < 2) throw JournalFormatException("phase mark in a version $version journal")
                            val index = d.i32()
                            val phase = JournalFormat.phase(d.u8())
                            val label = if (d.bool()) d.str() else null
                            val marker = PhaseMarker(index, phase, label, d.i64(), d.i32(), d.i64(), d.i64())
                            d.end()
                            model.phaseMarked(marker)
                        }
                        else -> apply(type, d, model)
                    }
                }
            } catch (e: IOException) {
                return stop("bad record at byte $valid: ${e.message}")
            } catch (e: IllegalStateException) {
                return stop("record at byte $valid does not fit the recording: ${e.message}")
            } catch (e: IllegalArgumentException) {
                return stop("bad record at byte $valid: ${e.message}")
            }
            valid += JournalFormat.FRAME_BYTES + length
        }
    }

    /** Decodes one record completely, then applies it, so a bad record changes nothing. */
    private fun apply(type: Int, d: RecordDecoder, events: RecordingEvents) {
        when (type) {
            JournalFormat.SEGMENT_OPENED -> {
                val source = JournalFormat.source(d.u8())
                val id = d.str()
                val name = d.str()
                val info = if (d.bool()) d.info() else null
                val startedAt = d.i64()
                d.end()
                events.segmentOpened(source, id, name, info, startedAt)
            }
            JournalFormat.SEGMENT_INFO -> {
                val info = d.info()
                d.end()
                events.segmentInfo(info)
            }
            JournalFormat.STATUS_REPORT -> {
                val b = d.u16()
                if (b ushr 10 != 0) throw JournalFormatException("unknown status bits")
                fun bit(k: Int) = b and (1 shl k) != 0
                val s = SensorDeviceStatus(
                    bit(0), bit(1), bit(2), bit(3), bit(4), bit(5), bit(6), bit(7), bit(8), bit(9),
                    ecgFrames = d.i64(), ecgMissed = d.i64(), ecgBadStatus = d.i64(), gsrSamples = d.i64(),
                    gsrTimeouts = d.i64(), blePacketsDropped = d.i64(), attMtu = d.i32(), controlRejected = d.i32(),
                    deviceTimeUs = d.i64()
                )
                d.end()
                events.statusReport(s)
            }
            JournalFormat.ECG -> {
                val streamSegment = d.i32()
                val lostPackets = d.i64()
                val lostSamples = d.i64()
                val first = d.i64()
                val n = d.count(13)   // smallest sample: counts, time, valid
                val hasCh1 = d.bool()
                val flags = JournalFormat.flags(d.u16())
                val counts = IntArray(n) { d.i32() }
                val ch1 = if (hasCh1) IntArray(n) { d.i32() } else null
                val times = LongArray(n) { d.i64() }
                val valid = BooleanArray(n) { d.bool() }
                d.end()
                events.ecg(EcgChunk(streamSegment, lostPackets, lostSamples, first, counts, ch1, times, valid, flags))
            }
            JournalFormat.GSR -> {
                val streamSegment = d.i32()
                val lostPackets = d.i64()
                val lostSamples = d.i64()
                val first = d.i64()
                val n = d.count(12)
                val flags = JournalFormat.flags(d.u16())
                val raw = IntArray(n) { d.i32() }
                val times = LongArray(n) { d.i64() }
                d.end()
                events.gsr(GsrChunk(streamSegment, lostPackets, lostSamples, first, raw, times, flags))
            }
            JournalFormat.SEGMENT_CLOSED -> {
                val reason = JournalFormat.endReason(d.u8())
                val detail = if (d.bool()) d.str() else null
                val endedAt = if (d.bool()) d.i64() else null
                d.end()
                events.segmentClosed(reason, detail, endedAt)
            }
            JournalFormat.COUNTED -> {
                val delta = IntegrityDelta(d.i64(), d.i64(), d.i64(), d.i64(), d.i32())
                d.end()
                if (listOf(delta.malformedValues, delta.duplicatePackets, delta.transportOverflowEvents,
                        delta.samplesDiscardedAtCapacity, delta.linkLosses.toLong()).any { it < 0 }) {
                    throw JournalFormatException("negative counter increment")
                }
                events.counted(delta)
            }
            JournalFormat.STATUS_CHANGED -> {
                val status = JournalFormat.status(d.u8())
                d.end()
                events.statusChanged(status)
            }
            JournalFormat.BEGIN -> throw JournalFormatException("second BEGIN record")
            else -> throw JournalFormatException("unknown record type $type")
        }
    }

    private fun RecordDecoder.info(): SensorDeviceInfo {
        val fw = str()
        val rate = f64()
        val ch2 = i32()
        val ch1 = i32()
        val vref = i32()
        val gsrFs = i32()
        val gsrRate = i32()
        val n = u16()
        if (n > JournalFormat.MAX_REGISTERS) throw JournalFormatException("too many registers")
        return SensorDeviceInfo(fw, rate, ch2, ch1, vref, gsrFs, gsrRate, List(n) { i32() })
    }

    private fun readFully(input: InputStream, buf: ByteArray, n: Int): Int {
        var got = 0
        while (got < n) {
            val r = input.read(buf, got, n - got)
            if (r < 0) break
            got += r
        }
        return got
    }
}

internal fun ByteArray.toHex(): String {
    val hex = "0123456789abcdef"
    val out = CharArray(size * 2)
    forEachIndexed { i, b ->
        out[2 * i] = hex[(b.toInt() ushr 4) and 0xF]
        out[2 * i + 1] = hex[b.toInt() and 0xF]
    }
    return String(out)
}
