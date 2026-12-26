package es.codeoverdose.taskify.client

/** A retained SDK success confirms its own commit, not a lost UI intent in a new session. */
enum class RecoveryPresentation {
    NONE, CONFIRMED, SUPERSEDED, UNKNOWN_INTENT;
    companion object {
        fun choose(acknowledged: Boolean, contextAvailable: Boolean, verifiedCurrent: Boolean?): RecoveryPresentation = when {
            !acknowledged -> NONE
            !contextAvailable -> UNKNOWN_INTENT
            verifiedCurrent == false -> SUPERSEDED
            else -> CONFIRMED
        }
    }
}
