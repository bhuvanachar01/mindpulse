package com.mindful.app.domain.model

/**
 * The study details kept on this phone: the participant whose recordings are being made now,
 * and the operator's initials. Pseudonymous codes only; no names.
 */
data class StudyProfile(
    val participantId: String? = null,
    val operatorInitials: String? = null
)

/** The study's identifier rules, the same as `mindpulse-python/tools/ingest_session.py`. */
object StudyIds {
    private val MAIN = Regex("^AIMH-P\\d{3}$")
    private val PILOT = Regex("^AIMH-T\\d{2}$")
    private val INITIALS = Regex("^[A-Z]{2,4}$")

    /** Trims and upper-cases what the operator typed; validation happens separately. */
    fun normalise(input: String): String = input.trim().uppercase()

    /** AIMH-P001..AIMH-P999 (main study) or AIMH-T01..AIMH-T99 (pilot). */
    fun isParticipantId(id: String): Boolean = MAIN.matches(id) || PILOT.matches(id)

    fun isInitials(initials: String): Boolean = INITIALS.matches(initials)
}
