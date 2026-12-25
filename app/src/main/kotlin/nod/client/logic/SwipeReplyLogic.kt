package nod.client.logic

/** How far a message moves under the finger when the owner swipes it to the right to reply. */
object SwipeReplyLogic {
    /** Past [trigger] the message moves at a fraction of the finger's speed, and never past [most]. */
    fun next(offset: Float, delta: Float, trigger: Float, most: Float): Float {
        val speed = if (offset >= trigger && delta > 0f) PAST_TRIGGER_SPEED else 1f
        return (offset + delta * speed).coerceIn(0f, most)
    }

    fun armed(offset: Float, trigger: Float): Boolean = offset >= trigger

    /** How much of the reply sign shows, 0 to 1. */
    fun sign(offset: Float, trigger: Float): Float = if (trigger <= 0f) 0f else (offset / trigger).coerceIn(0f, 1f)

    private const val PAST_TRIGGER_SPEED = 0.35f
}
