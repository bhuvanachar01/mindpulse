package com.mindful.app.data.recording.store

import com.mindful.app.core.config.AimhBuildConfiguration
import com.mindful.app.core.time.WallClock
import com.mindful.app.data.recording.RecorderCapacity
import com.mindful.app.data.recording.RecordingEvents
import com.mindful.app.data.recording.RecordingJournal
import com.mindful.app.data.recording.RecordingPersistence
import com.mindful.app.data.recording.export.EcgSessionExporter
import com.mindful.app.data.recording.export.ExportProvenance
import com.mindful.app.domain.model.EcgExportResult
import com.mindful.app.domain.model.Recording
import com.mindful.app.domain.model.RecordingArchiveException
import com.mindful.app.domain.model.RecordingIntegrity
import com.mindful.app.domain.model.RecordingStatus
import com.mindful.app.domain.model.SensorSourceKind
import com.mindful.app.domain.model.StoredRecording
import com.mindful.app.domain.model.StoredRecordingState
import com.mindful.app.domain.repository.RecordingArchiveRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton

/** Where journals and exports are kept. */
data class RecordingStorageLocations(val journals: File, val exports: File)

/**
 * Bounds on saved data. When one would be exceeded a new recording is not
 * saved (it still records in memory, marked as not saved); older recordings are
 * never deleted automatically.
 */
data class StorageLimits(
    /** All journals together. */
    val maxArchiveBytes: Long = 1L shl 30,
    /** Free space that must remain on the device after a recording of maximal size. */
    val reserveBytes: Long = 64L shl 20
)

/**
 * Local persistence of recordings: one append-only journal file per recording
 * ([JournalFormat]) for the data, and the [RecordingCatalog] database for which
 * recordings exist and their state.
 *
 * Lifecycle: [open] catalogues the recording as OPEN and creates its journal; the
 * recorder appends events while recording; finishing writes END, syncs and
 * records FINALIZED with the file's size and SHA-256. A recording still OPEN when
 * the app starts again was interrupted: [refresh] replays its journal up to the
 * last intact record and catalogues it as RECOVERED, marked interrupted. Loading
 * re-verifies the journal against the stored checksum.
 */
@Singleton
class RecordingStore(
    private val locations: RecordingStorageLocations,
    private val catalog: RecordingCatalog,
    private val clock: WallClock,
    private val provenance: ExportProvenance,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val limits: StorageLimits = StorageLimits(),
    private val freeBytes: (File) -> Long = { it.usableSpace },
    private val openSink: (File) -> JournalSink = ::FileJournalSink,
    /** The study profile's current participant, given to each new recording. */
    private val participantForNewRecording: () -> String? = { null }
) : RecordingPersistence, RecordingArchiveRepository {

    @Inject
    constructor(
        locations: RecordingStorageLocations,
        catalog: RecordingCatalog,
        clock: WallClock,
        study: com.mindful.app.domain.repository.StudyProfileRepository
    ) : this(
        locations, catalog, clock,
        ExportProvenance(AimhBuildConfiguration.applicationId, AimhBuildConfiguration.versionName),
        participantForNewRecording = { study.profile.value.participantId }
    )

    private val lock = Any()
    private var activeId: String? = null
    private val _recordings = MutableStateFlow<List<StoredRecording>>(emptyList())
    override val recordings: StateFlow<List<StoredRecording>> = _recordings.asStateFlow()

    fun journalFile(recordingId: String) = File(locations.journals, recordingId + JournalFormat.FILE_SUFFIX)

    // ---- saving while recording ------------------------------------------------

    override fun open(preferredId: String, startedAtWallMillis: Long, capacity: RecorderCapacity): RecordingJournal {
        synchronized(lock) {
            check(activeId == null) { "recording $activeId is still being saved" }
            require(ID_PATTERN.matches(preferredId)) { "unsafe recording id $preferredId" }
            val dir = locations.journals
            if (!dir.isDirectory && !dir.mkdirs()) throw IOException("cannot create ${dir.path}")
            val needed = JournalFormat.maxJournalBytes(capacity)
            val archived = archiveBytes()
            if (archived + needed > limits.maxArchiveBytes) {
                throw IOException("saved recordings use ${mib(archived)} of ${mib(limits.maxArchiveBytes)}; delete some first")
            }
            val free = freeBytes(dir)
            if (free < needed + limits.reserveBytes) {
                throw IOException("${mib(free)} free, a recording may need ${mib(needed + limits.reserveBytes)}")
            }
            var id = preferredId
            var k = 1
            while (catalog.get(id) != null || journalFile(id).exists()) id = "$preferredId-${k++}"
            val entry = StoredRecording(
                id, StoredRecordingState.OPEN, RecordingStatus.RECORDING, startedAtWallMillis, null,
                emptySet(), RecordingIntegrity(), null, null, null,
                participantId = participantForNewRecording()?.takeIf(com.mindful.app.domain.model.StudyIds::isParticipantId)
            )
            catalog.insert(entry)
            val writer = try {
                JournalWriter(openSink(journalFile(id)), id, startedAtWallMillis, capacity)
            } catch (e: Exception) {
                catalog.delete(id)   // nothing was recorded, so nothing is catalogued
                journalFile(id).delete()
                throw e
            }
            activeId = id
            publish()
            return StoreJournal(id, writer, entry)
        }
    }

    private inner class StoreJournal(
        override val recordingId: String,
        private val writer: JournalWriter,
        private val opened: StoredRecording
    ) : RecordingJournal, RecordingEvents by writer {

        override fun finish(
            endedAtWallMillis: Long,
            status: RecordingStatus,
            integrity: RecordingIntegrity,
            sources: Set<SensorSourceKind>
        ) {
            val sha = writer.finish(endedAtWallMillis)
            catalog.update(
                opened.copy(
                    state = StoredRecordingState.FINALIZED, recordingStatus = status,
                    endedAtWallMillis = endedAtWallMillis, sources = sources, integrity = integrity,
                    journalBytes = writer.bytesWritten, journalSha256 = sha
                )
            )
            release(recordingId)
        }

        override fun abandon(cause: Throwable) {
            writer.closeQuietly()
            try {
                catalog.update(
                    opened.copy(
                        state = StoredRecordingState.WRITE_FAILED,
                        integrity = opened.integrity.copy(storageWriteFailed = true),
                        detail = "saving stopped: ${cause.message ?: cause.javaClass.simpleName}"
                    )
                )
            } catch (_: Exception) {
                // Still OPEN in the catalogue: the next refresh recovers it as interrupted.
            }
            release(recordingId)
        }
    }

    private fun release(recordingId: String) {
        synchronized(lock) {
            if (activeId == recordingId) activeId = null
            runCatching { publish() }
        }
    }

    // ---- archive ---------------------------------------------------------------

    override suspend fun refresh() = archiveCall { recover() }

    override suspend fun load(recordingId: String): Recording = archiveCall { loadRecording(recordingId) }

    override suspend fun exportEcgSessions(recordingId: String): EcgExportResult = archiveCall {
        if (catalog.get(recordingId)?.state == StoredRecordingState.OPEN) recover()   // an unclosed one is catalogued first
        val recording = loadRecording(recordingId)
        val state = catalog.get(recordingId)?.state ?: throw RecordingArchiveException("no saved recording $recordingId")
        EcgSessionExporter.export(recording, state, provenance, clock.nowMillis(), locations.exports,
            participantId = catalog.get(recordingId)?.participantId)
    }

    override suspend fun setParticipantId(recordingId: String, participantId: String?) = archiveCall {
        val id = participantId?.let(com.mindful.app.domain.model.StudyIds::normalise)?.ifEmpty { null }
        if (id != null && !com.mindful.app.domain.model.StudyIds.isParticipantId(id)) {
            throw RecordingArchiveException("participant ID must be AIMH-P### or AIMH-T## (pseudonymous code, never a name)")
        }
        val entry = catalog.get(recordingId) ?: throw RecordingArchiveException("no saved recording $recordingId")
        catalog.update(entry.copy(participantId = id))
        _recordings.value = catalog.list()
    }

    override suspend fun delete(recordingId: String) = archiveCall { deleteRecording(recordingId) }

    /**
     * Catalogues interrupted recordings, seals write-failed ones, adopts journals
     * that have no catalogue entry and clears leftovers of interrupted deletes.
     */
    fun recover() {
        synchronized(lock) {
            locations.journals.listFiles { f -> f.name.endsWith(DELETED_SUFFIX) }?.forEach { it.delete() }
            for (e in catalog.list()) {
                if (e.recordingId == activeId) continue
                when {
                    e.state == StoredRecordingState.OPEN -> {
                        val f = journalFile(e.recordingId)
                        catalog.update(
                            if (f.exists()) {
                                catalogued(e, JournalReader.replay(f), StoredRecordingState.RECOVERED,
                                    "the app stopped before the recording was closed")
                            } else {
                                e.copy(
                                    state = StoredRecordingState.DAMAGED,
                                    integrity = e.integrity.copy(interrupted = true, journalDamaged = true),
                                    detail = "journal file missing"
                                )
                            }
                        )
                    }
                    e.state == StoredRecordingState.WRITE_FAILED && e.journalSha256 == null -> {
                        val f = journalFile(e.recordingId)
                        if (f.exists()) {
                            catalog.update(catalogued(e, JournalReader.replay(f), StoredRecordingState.WRITE_FAILED,
                                e.detail ?: "saving stopped after a storage error"))
                        }
                    }
                }
            }
            val known = catalog.list().mapTo(HashSet()) { it.recordingId }
            locations.journals.listFiles { f -> f.name.endsWith(JournalFormat.FILE_SUFFIX) }?.forEach { f ->
                val id = f.name.removeSuffix(JournalFormat.FILE_SUFFIX)
                if (id !in known && id != activeId && ID_PATTERN.matches(id)) {
                    val base = StoredRecording(
                        id, StoredRecordingState.OPEN, RecordingStatus.RECORDING, f.lastModified(), null,
                        emptySet(), RecordingIntegrity(), null, null, null
                    )
                    catalog.insert(catalogued(base, JournalReader.replay(f), StoredRecordingState.RECOVERED,
                        "journal found without a catalogue entry"))
                }
            }
            publish()
        }
    }

    /**
     * Reads a recording back. Its integrity reflects the saved copy: interrupted
     * if the journal has no end marker, damaged if it fails its checks.
     */
    fun loadRecording(recordingId: String): Recording {
        synchronized(lock) {
            if (recordingId == activeId) throw RecordingArchiveException("$recordingId is still being recorded")
            val entry = catalog.get(recordingId) ?: throw RecordingArchiveException("no saved recording $recordingId")
            val f = journalFile(recordingId)
            if (!f.exists()) {
                markDamaged(entry, "journal file missing")
                throw RecordingArchiveException("the journal of $recordingId is missing")
            }
            val replay = JournalReader.replay(f)
            val m = replay.model
            if (m == null || m.recordingId != recordingId) {
                val why = replay.error ?: "journal belongs to ${m?.recordingId}"
                markDamaged(entry, why)
                throw RecordingArchiveException("the journal of $recordingId is unreadable: $why")
            }
            val problems = buildList {
                if (entry.journalSha256 != null && entry.journalSha256 != replay.sha256) add("journal no longer matches its stored checksum")
                if (entry.journalBytes != null && entry.journalBytes != replay.fileBytes) {
                    add("journal is ${replay.fileBytes} bytes but ${entry.journalBytes} were stored")
                }
                if (entry.state == StoredRecordingState.FINALIZED) {
                    if (!replay.ended) add("finalized journal has no end marker")
                    replay.error?.let { add(it) }
                }
            }
            val writeFailed = entry.state == StoredRecordingState.WRITE_FAILED || entry.integrity.storageWriteFailed
            if (!replay.ended || replay.error != null) m.closeUnfinished(entry.detail ?: "the saved copy ends here")
            m.markPersistence(
                interrupted = !replay.ended && !writeFailed,
                journalDamaged = replay.discardedBytes > 0 || problems.isNotEmpty() || entry.integrity.journalDamaged,
                storageWriteFailed = writeFailed
            )
            val damaged = problems.isNotEmpty() && (entry.journalSha256 != null || entry.state == StoredRecordingState.FINALIZED)
            if (damaged && entry.state != StoredRecordingState.DAMAGED) {
                catalog.update(entry.copy(state = StoredRecordingState.DAMAGED, integrity = m.integrity, detail = problems.joinToString("; ")))
                publish()
            }
            return m.build()
        }
    }

    fun deleteRecording(recordingId: String) {
        synchronized(lock) {
            if (recordingId == activeId) throw RecordingArchiveException("$recordingId is being recorded; stop it first")
            catalog.get(recordingId) ?: throw RecordingArchiveException("no saved recording $recordingId")
            val f = journalFile(recordingId)
            val trash = File(f.path + DELETED_SUFFIX)
            if (f.exists() && !f.renameTo(trash)) throw RecordingArchiveException("could not delete the journal of $recordingId")
            catalog.delete(recordingId)
            trash.delete()
            publish()
        }
    }

    // ---- internals -------------------------------------------------------------

    /** The catalogue entry a replayed journal supports. A journal with END and no damage is FINALIZED. */
    private fun catalogued(
        base: StoredRecording,
        replay: JournalReplay,
        unfinished: StoredRecordingState,
        unfinishedDetail: String
    ): StoredRecording {
        val m = replay.model ?: return base.copy(
            state = StoredRecordingState.DAMAGED,
            integrity = base.integrity.copy(journalDamaged = true, interrupted = unfinished == StoredRecordingState.RECOVERED),
            journalBytes = replay.fileBytes, journalSha256 = replay.sha256, detail = replay.error
        )
        val clean = replay.ended && replay.error == null
        if (!clean) {
            m.closeUnfinished(unfinishedDetail)
            m.markPersistence(
                interrupted = unfinished == StoredRecordingState.RECOVERED,
                journalDamaged = replay.discardedBytes > 0,
                storageWriteFailed = unfinished == StoredRecordingState.WRITE_FAILED
            )
        }
        return base.copy(
            state = if (clean) StoredRecordingState.FINALIZED else unfinished,
            recordingStatus = m.status,
            startedAtWallMillis = m.startedAtWallMillis,
            endedAtWallMillis = m.endedAtWallMillis,
            sources = m.sources,
            integrity = m.integrity,
            journalBytes = replay.fileBytes,
            journalSha256 = replay.sha256,
            detail = when {
                clean -> "closed normally; catalogued on recovery"
                replay.error != null -> "$unfinishedDetail; ${replay.error}"
                else -> unfinishedDetail
            }
        )
    }

    private fun markDamaged(entry: StoredRecording, detail: String) {
        if (entry.state == StoredRecordingState.DAMAGED && entry.detail == detail) return
        catalog.update(entry.copy(state = StoredRecordingState.DAMAGED, integrity = entry.integrity.copy(journalDamaged = true), detail = detail))
        publish()
    }

    private fun archiveBytes(): Long =
        locations.journals.listFiles { f -> f.name.endsWith(JournalFormat.FILE_SUFFIX) }?.sumOf { it.length() } ?: 0L

    private fun publish() {
        _recordings.value = catalog.list()
    }

    /** Runs storage work on [io]; every storage failure (including SQLite's runtime exceptions) becomes a [RecordingArchiveException]. */
    private suspend fun <T> archiveCall(block: () -> T): T = withContext(io) {
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            throw RecordingArchiveException(e.message ?: "storage error", e)
        } catch (e: RuntimeException) {
            throw RecordingArchiveException(e.message ?: e.javaClass.simpleName, e)
        }
    }

    private companion object {
        val ID_PATTERN = Regex("[A-Za-z0-9][A-Za-z0-9._-]{0,127}")
        const val DELETED_SUFFIX = ".deleted"

        fun mib(bytes: Long) = "${bytes / (1L shl 20)} MiB"
    }
}
