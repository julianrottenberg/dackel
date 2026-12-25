package nod.client.logic

/**
 * Hears when the owner has finished a sentence. The quietest moment of the last seconds is the
 * room itself; speech is what stands well above it. So a fan or a car does not count as words.
 */
class SpeechEnd(private val quietMs: Long = 1_800, private val patienceMs: Long = 12_000) {
    enum class Verdict { GO_ON, FINISHED, NOTHING_SAID }

    private class Moment(val loudness: Float, val at: Long)

    private val moments = ArrayDeque<Moment>()
    private var begun = -1L
    private var lastLoud = 0L
    private var spoke = false

    /** [loudness] is the loudest sample since the last call, from 0 to 1. */
    fun heard(loudness: Float, at: Long): Verdict {
        if (begun < 0) begun = at
        // A microphone that is only starting gives exact zeros. They are not the room.
        if (loudness > 0f || moments.isNotEmpty()) moments.addLast(Moment(loudness, at))
        if (moments.size > KEPT) moments.removeFirst()
        listenBack()
        return when {
            spoke && at - lastLoud >= quietMs -> Verdict.FINISHED
            !spoke && at - begun >= patienceMs -> Verdict.NOTHING_SAID
            else -> Verdict.GO_ON
        }
    }

    /** Whoever speaks at once shows how quiet the room is only in the first pause, so it looks back every time. */
    private fun listenBack() {
        if (moments.isEmpty()) return
        val room = moments.map { it.loudness }.sorted()[moments.size / 10]
        val limit = maxOf(LEAST, room * ABOVE_ROOM)
        var inRow = 0
        for (moment in moments) {
            if (moment.loudness <= limit) {
                inRow = 0
                continue
            }
            inRow++
            // A single knock is no word.
            if (inRow >= WORD) {
                spoke = true
                lastLoud = maxOf(lastLoud, moment.at)
            }
        }
    }

    private companion object {
        const val KEPT = 30
        const val LEAST = 0.02f
        const val ABOVE_ROOM = 2.5f
        const val WORD = 2
    }
}
