package com.mindful.app.presentation.profile

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mindful.app.domain.model.RecordingArchiveException
import com.mindful.app.domain.model.StoredRecordingState
import com.mindful.app.domain.model.StudyProfile
import com.mindful.app.domain.repository.RecordingAnalysisRepository
import com.mindful.app.domain.repository.RecordingArchiveRepository
import com.mindful.app.domain.repository.StudyProfileRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** What is stored on the phone, and the study profile; used by Profile, Study profile and Privacy and data. */
data class ProfileUiState(
    val profile: StudyProfile = StudyProfile(),
    val savedRecordings: Int = 0,
    val recordingInProgress: Boolean = false,
    val storedBytes: Long = 0,
    val analysedRecordings: Int = 0,
    val message: String? = null
)

@HiltViewModel
class ProfileViewModel @Inject constructor(
    private val study: StudyProfileRepository,
    private val archive: RecordingArchiveRepository,
    analyses: RecordingAnalysisRepository
) : ViewModel() {

    private val message = MutableStateFlow<String?>(null)

    val uiState: StateFlow<ProfileUiState> = combine(study.profile, archive.recordings, analyses.analyses, message) { p, recs, an, msg ->
        ProfileUiState(
            profile = p,
            savedRecordings = recs.size,
            recordingInProgress = recs.any { it.state == StoredRecordingState.OPEN },
            storedBytes = recs.sumOf { it.journalBytes ?: 0L },
            analysedRecordings = an.size,
            message = msg
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), ProfileUiState())

    init {
        viewModelScope.launch {
            try {
                archive.refresh()
            } catch (e: RecordingArchiveException) {
                message.value = e.message
            }
        }
    }

    /** Saves both fields; returns false (and says why) if either is invalid, in which case nothing is saved. */
    fun saveProfile(participantId: String, initials: String): Boolean {
        val p = participantId.trim().uppercase().ifEmpty { null }
        val i = initials.trim().uppercase().ifEmpty { null }
        if (p != null && !com.mindful.app.domain.model.StudyIds.isParticipantId(p)) {
            message.value = "Participant ID must be AIMH-P### or AIMH-T##, for example AIMH-P001. Names are not allowed."
            return false
        }
        if (i != null && !com.mindful.app.domain.model.StudyIds.isInitials(i)) {
            message.value = "Operator initials must be 2 to 4 letters."
            return false
        }
        study.setParticipantId(p)
        study.setOperatorInitials(i)
        message.value = "Saved."
        return true
    }

    /** Deletes every saved recording except one still being written; their analyses are removed with them. */
    fun deleteAllRecordings() {
        viewModelScope.launch {
            var deleted = 0
            val failed = ArrayList<String>()
            for (r in archive.recordings.value) {
                if (r.state == StoredRecordingState.OPEN) continue
                try {
                    archive.delete(r.recordingId)
                    deleted++
                } catch (e: RecordingArchiveException) {
                    failed += r.recordingId
                }
            }
            message.value = "Saved recordings deleted: $deleted." + if (failed.isEmpty()) "" else " Could not delete: ${failed.joinToString()}."
        }
    }

    fun clearMessage() {
        message.value = null
    }
}
