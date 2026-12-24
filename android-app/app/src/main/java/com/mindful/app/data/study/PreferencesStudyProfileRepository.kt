package com.mindful.app.data.study

import android.content.Context
import com.mindful.app.domain.model.StudyIds
import com.mindful.app.domain.model.StudyProfile
import com.mindful.app.domain.repository.StudyProfileRepository
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** The study profile in the app's private preferences (never in exports, except the participant ID). */
@Singleton
class PreferencesStudyProfileRepository @Inject constructor(
    @ApplicationContext context: Context
) : StudyProfileRepository {

    private val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private val _profile = MutableStateFlow(
        StudyProfile(
            participantId = prefs.getString(KEY_PARTICIPANT, null)?.takeIf(StudyIds::isParticipantId),
            operatorInitials = prefs.getString(KEY_INITIALS, null)?.takeIf(StudyIds::isInitials)
        )
    )
    override val profile: StateFlow<StudyProfile> = _profile.asStateFlow()

    override fun setParticipantId(participantId: String?) {
        val id = participantId?.let(StudyIds::normalise)?.ifEmpty { null }
        require(id == null || StudyIds.isParticipantId(id)) { "participant ID must be AIMH-P### or AIMH-T##" }
        prefs.edit().apply { if (id == null) remove(KEY_PARTICIPANT) else putString(KEY_PARTICIPANT, id) }.apply()
        _profile.value = _profile.value.copy(participantId = id)
    }

    override fun setOperatorInitials(initials: String?) {
        val v = initials?.let(StudyIds::normalise)?.ifEmpty { null }
        require(v == null || StudyIds.isInitials(v)) { "initials must be 2 to 4 letters" }
        prefs.edit().apply { if (v == null) remove(KEY_INITIALS) else putString(KEY_INITIALS, v) }.apply()
        _profile.value = _profile.value.copy(operatorInitials = v)
    }

    private companion object {
        const val PREFS = "aimh_study_profile"
        const val KEY_PARTICIPANT = "participant_id"
        const val KEY_INITIALS = "operator_initials"
    }
}
