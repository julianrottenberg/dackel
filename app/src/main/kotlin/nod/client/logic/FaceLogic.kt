package nod.client.logic

/** What a face shows about its owner's state. */
enum class FaceMood { IDLE, WORKING, NEEDS_YOU, FAILED, ASLEEP }

/** The silhouettes the app draws. [BUBBLE] belongs to Nod alone. */
enum class FaceShape { BUBBLE, BALL, DROP, GHOST, HEART, FLOWER, CRYSTAL, EARS, FROG, BEAK }

enum class FaceTone { SUNFLOWER, PINK, TANGERINE, BUTTER, LEAF, MINT, SKY, IRIS, INK }

/** How a helper looks: a drawn face, one emoji, or a picture stored in Nod. */
sealed interface HelperLook {
    data class Drawn(val shape: FaceShape, val tone: FaceTone) : HelperLook
    data class Emoji(val emoji: String, val tone: FaceTone) : HelperLook
    data class Picture(val artifactId: String, val fallback: Drawn) : HelperLook
}

object FaceLogic {
    private val helperTones = listOf(
        FaceTone.MINT, FaceTone.TANGERINE, FaceTone.SKY, FaceTone.IRIS, FaceTone.LEAF, FaceTone.PINK,
    )
    private val helperShapes = listOf(
        FaceShape.BALL, FaceShape.EARS, FaceShape.GHOST, FaceShape.FLOWER, FaceShape.DROP, FaceShape.FROG,
    )
    private val picture = Regex(
        "^/api/artifacts/([0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12})$",
        RegexOption.IGNORE_CASE,
    )

    fun moodOf(status: String): FaceMood = when (status) {
        "working" -> FaceMood.WORKING
        "needs_you" -> FaceMood.NEEDS_YOU
        "failed" -> FaceMood.FAILED
        else -> FaceMood.IDLE
    }

    /** Reads the avatar strings Nod stores: `clay:<character>:<colour>`, an emoji or a picture path. */
    fun lookOf(avatar: String, id: String): HelperLook {
        val value = avatar.trim()
        val fallback = fallbackLook(id)
        picture.matchEntire(value)?.let { return HelperLook.Picture(it.groupValues[1], fallback) }
        if (value.startsWith("clay:")) {
            val parts = value.split(':')
            val tone = toneOf(parts.getOrElse(2) { "" }) ?: fallback.tone
            return HelperLook.Drawn(shapeOf(parts[1]) ?: fallback.shape, tone)
        }
        if (value.isEmpty() || value.startsWith("/") || value.length > MAX_EMOJI_CHARS) return fallback
        return HelperLook.Emoji(value, fallback.tone)
    }

    private fun fallbackLook(id: String): HelperLook.Drawn {
        val hash = id.fold(17) { sum, char -> sum * 31 + char.code }.ushr(1)
        return HelperLook.Drawn(
            shape = helperShapes[hash % helperShapes.size],
            tone = helperTones[hash / helperShapes.size % helperTones.size],
        )
    }

    private fun toneOf(colour: String): FaceTone? = when (colour) {
        "pink" -> FaceTone.PINK
        "tangerine" -> FaceTone.TANGERINE
        "butter" -> FaceTone.BUTTER
        "leaf" -> FaceTone.LEAF
        "mint" -> FaceTone.MINT
        "sky" -> FaceTone.SKY
        "iris" -> FaceTone.IRIS
        "ink" -> FaceTone.INK
        else -> null
    }

    private fun shapeOf(character: String): FaceShape? = when (character) {
        "drop" -> FaceShape.DROP
        "ball", "sphere", "planet" -> FaceShape.BALL
        "ghost" -> FaceShape.GHOST
        "heart" -> FaceShape.HEART
        "flower", "clover" -> FaceShape.FLOWER
        "crystal", "diamond", "pencil" -> FaceShape.CRYSTAL
        "fox", "cat", "dog", "owl", "bear" -> FaceShape.EARS
        "frog" -> FaceShape.FROG
        "penguin", "duck" -> FaceShape.BEAK
        else -> null
    }

    private const val MAX_EMOJI_CHARS = 16
}
