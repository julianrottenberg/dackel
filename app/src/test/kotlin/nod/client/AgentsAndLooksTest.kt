package nod.client

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import nod.client.data.ColorChoice
import nod.client.logic.FaceLogic
import nod.client.logic.HelperLogic
import nod.client.logic.HelperLook
import nod.client.logic.HelperProblem
import nod.client.logic.HomeLogic
import nod.client.logic.TaskGroup
import nod.client.model.AgentParser
import nod.client.model.Bot
import nod.client.model.ModelChoice
import nod.client.model.ModelPrice
import nod.client.model.ModelSelection
import nod.client.model.ScheduleModel
import nod.client.model.WorkParser
import nod.client.ui.theme.Oklch
import nod.client.ui.theme.nodColors
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import kotlin.math.max
import kotlin.math.min

/** Colours, the rules for helpers, what Nod says about its models, and the home screen. */
@RunWith(RobolectricTestRunner::class)
class AgentsAndLooksTest {
    private val context get() = RuntimeEnvironment.getApplication()

    // Colours

    private fun contrast(a: Color, b: Color): Double {
        val x = a.luminance() + 0.05
        val y = b.luminance() + 0.05
        return (max(x, y) / min(x, y)).toDouble()
    }

    @Test
    fun oklchGoesThereAndBack() {
        for (color in listOf(Color(0xFF17443A), Color(0xFFFFC53D), Color(0xFFF5F8F4), Color(0xFF0F1613), Color(0xFFB3261E))) {
            val back = Oklch.of(color).toColor()
            assertEquals(color.red, back.red, 1.5f / 255)
            assertEquals(color.green, back.green, 1.5f / 255)
            assertEquals(color.blue, back.blue, 1.5f / 255)
        }
    }

    @Test
    fun everyColourChoiceStaysReadable() {
        for (dark in listOf(false, true)) {
            val pine = nodColors(context, dark, ColorChoice.PINE).first
            for (choice in ColorChoice.entries) {
                val (scheme, tones) = nodColors(context, dark, choice)
                val name = "$choice dark=$dark"
                assertTrue("$name primary", contrast(scheme.primary, scheme.onPrimary) >= 4.5)
                assertTrue("$name page", contrast(scheme.background, scheme.onBackground) >= 7.0)
                assertTrue("$name surface", contrast(scheme.surface, scheme.onSurface) >= 7.0)
                assertTrue("$name secondary", contrast(scheme.secondaryContainer, scheme.onSecondaryContainer) >= 4.5)
                assertTrue("$name bubble", contrast(tones.mine, tones.onMine) >= 4.5)
                assertTrue("$name hero", contrast(tones.hero, tones.onHero) >= 4.5)
                // Questions stay yellow and errors red, whatever the colours.
                assertEquals("$name tertiary", pine.tertiary, scheme.tertiary)
                assertEquals("$name error", pine.error, scheme.error)
                assertEquals("$name light or dark", dark, tones.dark)
            }
        }
    }

    @Test
    fun theChoicesLookDifferent() {
        val primaries = listOf(ColorChoice.PINE, ColorChoice.OCEAN, ColorChoice.PLUM, ColorChoice.BERRY, ColorChoice.GRAPHITE)
            .map { nodColors(context, false, it).first.primary }
        assertEquals(primaries.size, primaries.toSet().size)
        // Graphite is close to grey: almost no colour left.
        assertTrue(Oklch.of(nodColors(context, false, ColorChoice.GRAPHITE).first.primary).c < 0.03)
    }

    @Test
    fun blackBackgroundOnlyInTheDark() {
        val dark = nodColors(context, true, ColorChoice.OCEAN, pureBlack = true).first
        assertEquals(Color.Black, dark.background)
        assertEquals(Color.Black, dark.surface)
        val light = nodColors(context, false, ColorChoice.OCEAN, pureBlack = true).first
        assertNotEquals(Color.Black, light.background)
        val plain = nodColors(context, false, ColorChoice.OCEAN).first
        assertEquals(plain.background, light.background)
        assertEquals(plain.surface, light.surface)
    }

    // Helpers

    private fun bot(id: String, name: String) = Bot(id, name, "", "idle", "", "", "")

    private val model = ModelSelection("c", "m", "medium")

    @Test
    fun aHelperFormSaysWhatIsWrong() {
        val others = listOf(bot("b1", "Ada"), bot("b2", "Ben"))
        fun problem(name: String, job: String = "", instructions: String = "", chosen: ModelSelection? = model, self: String? = null) =
            HelperLogic.problem(name, job, instructions, chosen, others, self)
        assertEquals(HelperProblem.NAME_EMPTY, problem("   "))
        assertEquals(HelperProblem.NAME_LONG, problem("x".repeat(25)))
        assertNull(problem("x".repeat(24)))
        assertEquals(HelperProblem.NAME_TAKEN, problem("nod"))
        assertEquals(HelperProblem.NAME_TAKEN, problem(" ada "))
        assertNull("a helper keeps its own name", problem("Ada", self = "b1"))
        assertEquals(HelperProblem.JOB_LONG, problem("Kim", job = "x".repeat(81)))
        assertNull(problem("Kim", job = "x".repeat(80) + "  "))
        assertEquals(HelperProblem.INSTRUCTIONS_LONG, problem("Kim", instructions = "x".repeat(2001)))
        assertEquals(HelperProblem.NO_MODEL, problem("Kim", chosen = null))
        assertNull("a helper Nod made keeps its model, even one the app cannot read", problem("Ada", chosen = null, self = "b1"))
        assertEquals("Ada Lovelace", HelperLogic.cleanName("  Ada \n  Lovelace "))
    }

    @Test
    fun aNewHelperGetsAFreeNameAndFace() {
        assertEquals("Atlas", HelperLogic.suggestName(listOf("scout", "Penny")))
        val taken = HelperLogic.characters.map { HelperLogic.avatar(it, "pink") }
        val face = HelperLogic.suggestAvatar(taken, 0)
        assertFalse(face in taken)
        assertEquals("cat" to "mint", HelperLogic.drawn("clay:cat:mint"))
        assertNull(HelperLogic.drawn("🌱"))
        assertNull(HelperLogic.drawn("/api/artifacts/x"))
    }

    @Test
    fun everyFaceOnOfferIsDrawnAsItsOwn() {
        val shapes = HelperLogic.characters.map { FaceLogic.lookOf(HelperLogic.avatar(it, "pink"), "x") }
        assertTrue(shapes.all { it is HelperLook.Drawn })
        assertEquals(shapes.size, shapes.map { (it as HelperLook.Drawn).shape }.toSet().size)
        val tones = HelperLogic.colours.map { (FaceLogic.lookOf(HelperLogic.avatar("cat", it), "x") as HelperLook.Drawn).tone }
        assertEquals(tones.size, tones.toSet().size)
    }

    @Test
    fun theEffortStaysWhenTheNewModelHasIt() {
        fun choice(vararg efforts: String) = ModelChoice("m", "M", efforts.toList(), false, 0, null, false, false)
        assertEquals("high", HelperLogic.effortFor(choice("low", "medium", "high"), "high"))
        assertEquals("medium", HelperLogic.effortFor(choice("low", "medium", "high"), "max"))
        assertEquals("high", HelperLogic.effortFor(choice("low", "high"), "max"))
        assertEquals("max", HelperLogic.effortFor(choice(), "max"))
        assertEquals("medium", HelperLogic.effortFor(choice(), null))
    }

    @Test
    fun keysFollowNodsRule() {
        assertFalse(HelperLogic.keyFits("1234567"))
        assertFalse(HelperLogic.keyFits("  1234567  "))
        assertTrue(HelperLogic.keyFits("12345678"))
        assertFalse(HelperLogic.keyFits("x".repeat(32001)))
        assertTrue(HelperLogic.keyTooLong("x".repeat(32001)))
        assertFalse(HelperLogic.keyTooLong("x".repeat(32000)))
        assertFalse(HelperLogic.keyTooLong("1234567"))
        assertEquals("OpenRouter", HelperLogic.providerName("openrouter", ""))
        assertEquals("Work router", HelperLogic.providerName("openrouter", "Work router"))
        assertEquals("unknown-one", HelperLogic.providerName("unknown-one", ""))
    }

    // What Nod says about its models

    private val keys = "00000000-0000-4000-8000-00000000c001"

    private fun view(schedule: Any?) = AgentParser.models(
        JSONObject()
            .put(
                "connections",
                JSONArray()
                    .put(
                        JSONObject().put("id", keys).put("provider", "anthropic").put("method", "api_key").put("label", "")
                            .put("status", "connected").put("managed", false).put("keyEnding", "x7Qa")
                            .put(
                                "models",
                                JSONArray()
                                    .put(
                                        JSONObject().put("id", "big").put("name", "Big").put("efforts", JSONArray(listOf("low", "high")))
                                            .put("images", true).put("contextWindow", 200000)
                                            .put("pricing", JSONObject().put("input", 3).put("output", 15)),
                                    )
                                    .put(JSONObject().put("id", "odd").put("pricing", "variable").put("ownerPricing", "free"))
                                    .put(JSONObject().put("name", "no id")),
                            ),
                    )
                    .put(JSONObject().put("provider", "broken"))
                    .put(
                        JSONObject().put("id", "c2").put("provider", "mistral").put("status", "reconnect")
                            .put("issue", JSONObject().put("reason", "Mistral refused the key.")),
                    ),
            )
            .put("selection", JSONObject().put("connectionId", keys).put("modelId", "big").put("effort", "high"))
            .put("selectionIssue", JSONObject().put("reason", "The model is gone."))
            .put("routes", JSONObject().put("schedule", schedule ?: JSONObject.NULL))
            .put("backups", JSONArray().put(JSONObject().put("connectionId", keys).put("modelId", "odd").put("effort", "low")))
            .put("light", JSONObject().put("connectionId", keys).put("modelId", "odd")),
    )

    @Test
    fun nodsModelPageIsReadAsItIs() {
        val models = view("light")
        assertEquals(2, models.connections.size)
        val first = models.connections.first()
        assertTrue(first.connected)
        assertEquals("x7Qa", first.keyEnding)
        assertEquals(2, first.models.size)
        assertEquals(ModelPrice(3.0, 15.0), first.models[0].price)
        assertEquals(listOf("low", "high"), first.models[0].efforts)
        assertTrue(first.models[0].images)
        assertEquals(200000, first.models[0].contextWindow)
        assertEquals("odd", first.models[1].name)
        assertTrue(first.models[1].free)
        assertTrue(first.models[1].variable)
        assertNull(first.models[1].price)
        assertFalse(models.connections[1].connected)
        assertEquals("Mistral refused the key.", models.connections[1].issue)
        assertEquals(ModelSelection(keys, "big", "high"), models.selection)
        assertEquals("The model is gone.", models.selectionIssue)
        assertEquals(ScheduleModel.Light, models.schedule)
        assertEquals(listOf(ModelSelection(keys, "odd", "low")), models.backups)
        assertEquals(ModelSelection(keys, "odd", "medium"), models.light)
        assertEquals("Big", models.find(models.selection)!!.second.name)
        assertNull(models.find(ModelSelection("c2", "big", "high")))
        assertEquals(listOf("big", "odd"), HelperLogic.choices(models).flatMap { (_, models) -> models.map { it.id } })
    }

    @Test
    fun scheduledWorkHasThreeWays() {
        assertEquals(ScheduleModel.SameAsNod, view(null).schedule)
        val own = JSONObject().put("connectionId", keys).put("modelId", "big").put("effort", "low")
        assertEquals(ScheduleModel.Chosen(ModelSelection(keys, "big", "low")), view(own).schedule)
        assertEquals(ScheduleModel.SameAsNod, view(JSONObject().put("modelId", "big")).schedule)
    }

    // The home screen

    @Test
    fun openTasksAreWorkThatRunsOrWaits() {
        val tasks = WorkParser.parseTasks(
            JSONArray(
                """[
                {"id":"a","title":"A","status":"needs_you","updatedAt":"2026-12-20T10:00:00Z"},
                {"id":"b","title":"B","status":"working","updatedAt":"2026-12-20T09:00:00Z"},
                {"id":"c","title":"C","status":"waiting","updatedAt":"2026-12-20T11:00:00Z"},
                {"id":"d","title":"D","status":"working","updatedAt":"2026-12-20T12:00:00Z"},
                {"id":"e","title":"E","status":"done","updatedAt":"2026-12-20T13:00:00Z","closedAt":"2026-12-20T13:00:00Z"},
                {"id":"f","title":"F","status":"working","updatedAt":"2026-12-20T08:00:00Z"}
                ]""",
            ),
        )
        val open = HomeLogic.openTasks(tasks)
        assertEquals(listOf("d", "b", "f"), open.map { it.first.id })
        assertTrue(open.all { it.second == TaskGroup.WORKING })
        assertEquals(listOf("c"), HomeLogic.openTasks(tasks.filter { it.id in setOf("a", "c", "e") }).map { it.first.id })
    }

    @Test
    fun theNextSchedulesComeFirst() {
        val schedules = WorkParser.parseSchedules(
            JSONArray(
                """[
                {"id":"s1","title":"Late","kind":"recurring","cron":"0 8 * * *","enabled":true,"revision":1,"nextRun":"2026-12-24T08:00:00Z"},
                {"id":"s2","title":"Off","kind":"recurring","cron":"0 8 * * *","enabled":false,"revision":1,"nextRun":"2026-12-21T08:00:00Z"},
                {"id":"s3","title":"Soon","kind":"once","runAt":"2026-12-21T09:00:00Z","enabled":true,"revision":1,"nextRun":"2026-12-21T09:00:00Z"},
                {"id":"s4","title":"Never","kind":"recurring","cron":"0 8 * * *","enabled":true,"revision":1,"nextRun":""},
                {"id":"s5","title":"Middle","kind":"recurring","cron":"0 8 * * *","enabled":true,"revision":1,"nextRun":"2026-12-22T08:00:00+01:00"},
                {"id":"s6","title":"Later","kind":"recurring","cron":"0 8 * * *","enabled":true,"revision":1,"nextRun":"2026-12-30T08:00:00Z"}
                ]""",
            ),
        )
        assertEquals(listOf("s3", "s5", "s1"), HomeLogic.nextSchedules(schedules).map { it.id })
    }

    @Test
    fun aModelThatSpeaksIsOfferedForNodsOwnChatOnly() {
        val view = AgentParser.models(
            JSONObject(
                """{"connections":[
                {"id":"$keys","provider":"openai","status":"connected","models":[
                  {"id":"text","name":"Text","efforts":["low"]},
                  {"id":"voice","name":"Voice","efforts":["low"],"audio":true,"textModelName":"Text"}]},
                {"id":"other","provider":"openai","status":"connected","models":[{"id":"alone","name":"Alone","efforts":["low"],"audio":true}]}]}""",
            ),
        )
        fun ids(ownChat: Boolean) = HelperLogic.choices(view, ownChat).flatMap { (_, models) -> models.map { it.id } }
        assertEquals(listOf("text"), ids(ownChat = false))
        assertEquals("without a text model beside it Nod refuses it", listOf("text", "voice"), ids(ownChat = true))
        assertEquals("Text", view.connections.first().models.last().textModelName)
    }

    @Test
    fun modelsAreFoundByNameIdAndProvider() {
        val view = AgentParser.models(
            JSONObject(
                """{"connections":[
                {"id":"$keys","provider":"openai","status":"connected","models":[{"id":"gpt-5.5-mini","name":"GPT-5.5 mini","efforts":[]}]},
                {"id":"other","provider":"opencode","label":"Work","status":"connected","models":[
                  {"id":"gpt-5.5","name":"GPT-5.5","efforts":[]},
                  {"id":"deepseek/v4","name":"Flash","efforts":[]}]}]}""",
            ),
        )
        val offered = HelperLogic.choices(view)
        fun ids(query: String, provider: String? = null) =
            HelperLogic.findModels(offered, query, provider).flatMap { (_, models) -> models.map { it.id } }
        assertEquals(listOf("gpt-5.5-mini", "gpt-5.5", "deepseek/v4"), ids("  "))
        assertEquals("signs and case do not count", listOf("gpt-5.5-mini", "gpt-5.5"), ids("gpt55"))
        assertEquals("words in any order", listOf("gpt-5.5-mini"), ids("mini GPT"))
        assertEquals("by its id", listOf("deepseek/v4"), ids("deepseek"))
        assertEquals("by its provider", listOf("gpt-5.5"), ids("open code gpt"))
        assertEquals("by the full name of its provider", listOf("gpt-5.5", "deepseek/v4"), ids("zen"))
        assertEquals("by its label", listOf("gpt-5.5", "deepseek/v4"), ids("work"))
        assertEquals(listOf("gpt-5.5"), ids("gpt", "other"))
        assertEquals(emptyList<String>(), ids("deepseek", keys))
        assertEquals(listOf("moonshotai", "moonshotai-cn"), HelperLogic.findProviders("moonshot").map { it.first })
        assertEquals(HelperLogic.keyProviders.size, HelperLogic.findProviders("").size)
    }
}
