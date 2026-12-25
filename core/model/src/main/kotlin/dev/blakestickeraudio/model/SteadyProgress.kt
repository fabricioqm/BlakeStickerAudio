package dev.blakestickeraudio.model

/**
 * Progress of a job made of several stages, from 0 to 1. For a while it may not be known, which is reported as [UNKNOWN],
 * but it never goes back: a bar that starts again looks as if the job had failed.
 */
class SteadyProgress(private val report: (Float) -> Unit) {
    private var reached = 0f

    /** What a stage has to call with its own progress, from 0 to 1, to take the whole job from where it is to [until]. */
    fun stage(until: Float): (Float) -> Unit {
        val from = reached
        return { own ->
            if (own >= 0) reached = maxOf(reached, from + (until - from) * own.coerceAtMost(1f))
            report(if (own < 0) UNKNOWN else reached)
        }
    }

    companion object {
        const val UNKNOWN = -1f
    }
}
