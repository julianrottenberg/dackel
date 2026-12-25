package nod.client.logic

import java.util.Locale

/** The two languages the app speaks in, guessed from the text itself. [region] has the most common voice. */
enum class SpokenLanguage(val tag: String, val region: String) {
    GERMAN("de", "DE"),
    ENGLISH("en", "US"),
    ;

    companion object {
        // Words that both languages have, such as "was", "will", "man" or "so", say nothing.
        private val germanWords = setOf(
            "der", "die", "das", "den", "dem", "des", "und", "ist", "sind", "nicht", "ich", "du",
            "er", "sie", "es", "wir", "ihr", "ein", "eine", "einen", "einem", "einer", "mit",
            "für", "von", "zu", "zum", "zur", "auf", "auch", "habe", "haben", "wird", "werden",
            "wurde", "wie", "aber", "oder", "noch", "schon", "nur", "wenn", "dann", "dass",
            "kann", "im", "beim", "bei", "nach", "über", "unter", "aus", "um", "als",
            "mein", "meine", "dein", "deine", "seine", "ihre", "hier", "dort", "ja", "nein",
            "mir", "dir", "mich", "dich", "sich", "bin", "bist", "gibt", "heute", "morgen",
        )
        private val englishWords = setOf(
            "the", "and", "is", "are", "were", "be", "been", "not", "you", "your", "a",
            "to", "of", "in", "it", "that", "this", "these", "those", "for", "with", "on",
            "at", "from", "by", "as", "have", "has", "had", "would", "can",
            "could", "should", "do", "does", "did", "but", "or", "if", "then", "they", "them",
            "their", "we", "our", "he", "she", "his", "my", "me", "i", "there", "here",
            "what", "which", "who", "when", "where", "how", "why", "any", "some", "yes", "no",
        )
        private val word = Regex("[\\p{L}]+")

        /** Null when the words do not point clearly to one language. */
        fun of(text: String): SpokenLanguage? {
            var german = 0
            var english = 0
            for (match in word.findAll(text.lowercase(Locale.ROOT))) {
                if (match.value in germanWords) german++
                if (match.value in englishWords) english++
            }
            return when {
                german > english -> GERMAN
                english > german -> ENGLISH
                else -> null
            }
        }
    }
}
