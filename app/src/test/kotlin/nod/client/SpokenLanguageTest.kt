package nod.client

import nod.client.logic.SpokenLanguage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SpokenLanguageTest {
    @Test
    fun germanAndEnglishAreRecognisedFromCommonWords() {
        assertEquals(
            SpokenLanguage.GERMAN,
            SpokenLanguage.of("Der Plan für Ben ist fertig und Ada hat ihn schon."),
        )
        assertEquals(
            SpokenLanguage.ENGLISH,
            SpokenLanguage.of("The plan for Ben is ready and Ada has already seen it."),
        )
    }

    @Test
    fun wordsThatBothLanguagesHaveDecideNothing() {
        assertEquals(SpokenLanguage.GERMAN, SpokenLanguage.of("Was will Ada am Mittag? Sie hat dir so was Schönes."))
        assertNull(SpokenLanguage.of("Was? So? Will Ada?"))
    }

    @Test
    fun unclearTextHasNoGuess() {
        assertNull(SpokenLanguage.of("Ada, Ben, Kim, Lea."))
        assertNull(SpokenLanguage.of(""))
        assertNull(SpokenLanguage.of("12345"))
    }
}
