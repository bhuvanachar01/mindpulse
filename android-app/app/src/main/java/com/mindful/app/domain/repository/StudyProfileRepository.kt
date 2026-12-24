package com.mindful.app.domain.repository

import com.mindful.app.domain.model.StudyProfile
import kotlinx.coroutines.flow.StateFlow

/** The study profile on this phone. New recordings are tagged with its participant ID. */
interface StudyProfileRepository {
    val profile: StateFlow<StudyProfile>

    /** Sets the current participant; null clears it. Throws IllegalArgumentException for an invalid code. */
    fun setParticipantId(participantId: String?)

    /** Sets the operator's initials (2-4 letters); null clears them. Throws IllegalArgumentException if invalid. */
    fun setOperatorInitials(initials: String?)
}
