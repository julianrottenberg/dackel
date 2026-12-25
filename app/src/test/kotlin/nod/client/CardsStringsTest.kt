package nod.client

import nod.client.logic.CardLogic
import nod.client.logic.ChatLogic
import nod.client.logic.ScheduleRunLink
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "de")
class CardsStringsTest {
    private val context = RuntimeEnvironment.getApplication()

    @Test
    fun theNewAndChangedTextsAreGerman() {
        assertEquals("Hier steht nur der Anfang dieses Textes. Die Aktion nutzt ihn vollständig.", context.getString(R.string.approval_shortened))
        assertEquals("Zustimmen", context.getString(R.string.approval_approve))
        assertEquals("Nein", context.getString(R.string.approval_no))
        assertEquals("Weiter", context.getString(R.string.retry_turn_continue))
        assertEquals("Eine deiner Regeln fragt zuerst nach", context.getString(R.string.approval_reason_rule))
        assertEquals("Die Aktionsprüfung hat keine brauchbare Antwort geliefert", context.getString(R.string.approval_reason_answer_rejected))
        assertEquals("Übersprungene Ausführungen", context.getString(R.string.schedule_run_skipped))
        assertEquals("das Modell war nach Fehlern pausiert", context.getString(R.string.schedule_run_skip_paused))
        assertEquals("Nächste Ausführung: morgen", context.getString(R.string.schedule_run_next, "morgen"))
        assertEquals("Diese Seite von Nod gibt es nur auf dem Computer.", context.getString(R.string.own_page_computer_only))
        assertEquals("7A verwenden", context.getString(R.string.model_use, "7A"))
        assertEquals("Flughafenwechsel", context.getString(R.string.journey_airport_change))
        assertEquals("Eigener Umstieg mit neuem Check-in", context.getString(R.string.journey_self_transfer))
        assertEquals("an option is no reservation", "Nicht gebucht", context.getString(R.string.booking_option))
        assertEquals("Weitere Optionen", context.getString(R.string.booking_alternatives))
        assertEquals("Von", context.getString(R.string.draft_from))
        assertEquals("Reaktion 👍 entfernen", context.getString(R.string.reaction_remove, "👍"))
    }

    @Test
    fun englishTextsAreUnchangedWhereExpected() {
        val base = context.resources.configuration
        val copy = android.content.res.Configuration(base).apply { setLocale(java.util.Locale.ENGLISH) }
        val english = context.createConfigurationContext(copy)
        assertEquals("Only the start of this text is shown here. The action still uses all of it.", english.getString(R.string.approval_shortened))
        assertEquals("Approve", english.getString(R.string.approval_approve))
        assertEquals("No", english.getString(R.string.approval_no))
        assertEquals("Continue", english.getString(R.string.retry_turn_continue))
    }

    @Test
    fun scheduleRunLinksMapToTheRightTarget() {
        assertEquals(ScheduleRunLink.SERVER, CardLogic.scheduleRunLink("server"))
        assertEquals(ScheduleRunLink.MODELS, CardLogic.scheduleRunLink("models"))
        assertEquals(ScheduleRunLink.USAGE, CardLogic.scheduleRunLink("usage"))
    }

    @Test
    fun anApprovalWithoutItsOwnWordIsRefusedWithNo() {
        assertEquals("Nein", ChatLogic.approvalRefusal(
            nod.client.model.Approval(
                id = "a", state = "pending", title = "Cancel this", decline = null, app = "", slug = "",
                fields = emptyList(), body = "", bodyCut = false,
            ),
            "Nein",
            "Abbrechen",
        ))
    }
}
