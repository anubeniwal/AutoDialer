package com.myapps.autodialer

/** Decides what happened on a call. Kept free of Android code so it can be tested. */
object CallRules {
    /** A call the other side drops within this many seconds of dialing looks blocked. */
    const val QUICK_DROP_SECONDS = 12

    enum class End { LOCAL, BUSY, ERROR, OTHER }
    enum class Outcome { ANSWERED, NO_ANSWER, BUSY, LIKELY_BLOCKED, FAILED }

    fun classify(
        connected: Boolean,
        timedOut: Boolean,
        dialed: Boolean,
        ringMillis: Long,
        end: End
    ): Outcome = when {
        connected -> Outcome.ANSWERED
        timedOut -> Outcome.NO_ANSWER
        !dialed || end == End.ERROR -> Outcome.FAILED
        end == End.LOCAL -> Outcome.NO_ANSWER // you hung up
        ringMillis <= QUICK_DROP_SECONDS * 1000L -> Outcome.LIKELY_BLOCKED
        end == End.BUSY -> Outcome.BUSY
        else -> Outcome.NO_ANSWER
    }
}
