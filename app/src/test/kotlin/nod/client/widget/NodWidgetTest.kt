package nod.client.widget

import android.Manifest
import android.app.Application
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.RemoteViews
import android.widget.TextView
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import nod.client.ui.SettingsPage
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider
import java.io.File
import java.time.LocalDate
import java.time.ZoneId
import nod.client.FakeNod
import nod.client.MainActivity
import nod.client.R
import nod.client.ShortcutRouterActivity
import nod.client.data.AppSettings
import nod.client.logic.PendingShortcut
import nod.client.logic.ShortcutRequest
import nod.client.model.AppState
import nod.client.model.ModelParser
import nod.client.notify.NodPoller
import nod.client.ui.NodController
import nod.client.ui.Route
import nod.client.net.HttpResponse
import nod.client.waitForSettings
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w411dp-h891dp-xhdpi")
class NodWidgetTest {
    @get:Rule(order = 0)
    val permission = object : ExternalResource() {
        override fun before() =
            shadowOf(RuntimeEnvironment.getApplication()).grantPermissions(Manifest.permission.HIDE_OVERLAY_WINDOWS)
    }

    @get:Rule(order = 1)
    val compose = createAndroidComposeRule<MainActivity>()

    private val context get() = RuntimeEnvironment.getApplication()
    private val nod = FakeNod()
    private val controller by lazy { ViewModelProvider(compose.activity)[NodController::class.java] }
    private val manager get() = context.getSystemService(AppWidgetManager::class.java)
    private val shadow get() = shadowOf(manager)
    private val component get() = ComponentName(context, NodWidgetProvider::class.java)

    @Before
    fun clearWidgets() {
        WidgetStore(context).clear()
        NodWidget.testSetUp = true
    }

    @After
    fun resetWidgetSetup() {
        NodWidget.testSetUp = null
    }

    private fun place(count: Int = 1): IntArray =
        shadow.createWidgets(NodWidgetProvider::class.java, R.layout.widget_small, count)

    /** Waits for work that runs off the main thread, like the app's widget update. */
    private fun waitFor(what: () -> Boolean) {
        val end = System.currentTimeMillis() + 15_000
        while (!what() && System.currentTimeMillis() < end) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(10)
        }
        assertTrue("the widget did not catch up", what())
    }

    private fun start() = compose.waitForSettings(controller)

    private fun state(
        waiting: String = "m1",
        tasks: Int = 5,
        names: Boolean = false,
    ): AppState {
        val person = if (names) "Ben" else "Helper"
        val other = if (names) "Ada" else "Helper"
        val title = if (names) "Secret task title" else "Task"
        val question = if (names) "Private question from Ada" else "Question"
        val taskJson = buildString {
            append("[")
            for (i in 0 until tasks) {
                if (i > 0) append(",")
                val status = if (i % 2 == 0) "working" else "waiting"
                append("""{"id":"t$i","title":"$title $i","status":"$status"}""")
            }
            append("]")
        }
        return ModelParser.parseState(
            JSONObject(
                """{
                  "messages":[
                    {"id":"$waiting","role":"assistant","text":"$question","createdAt":"2026-01-02T08:00:00Z",
                     "approval":{"id":"a1","title":"Send $person the mail","status":"pending"}}
                  ],
                  "bots":[{"id":"b1","name":"$other","status":"needs_you","question":"$question"}],
                  "tasks":$taskJson
                }""",
            ),
        )
    }

    private fun textsOf(root: View): List<String> {
        val out = ArrayList<String>()
        fun walk(view: View) {
            if (view is TextView) out += view.text.toString()
            view.contentDescription?.toString()?.let { out += it }
            if (view is ViewGroup) for (i in 0 until view.childCount) walk(view.getChildAt(i))
        }
        walk(root)
        return out
    }

    private fun bind(
        layout: Int,
        snapshot: WidgetSnapshot?,
        state: WidgetState = WidgetState.NUMBERS,
        now: Long = System.currentTimeMillis(),
    ): View {
        val views = NodWidget.bind(context, layout, snapshot, state, now)
        return views.apply(context, FrameLayout(context))
    }

    @Test
    fun placedWidgetShowsNumbersAfterPoll() {
        start()
        val id = place().single()
        nod.on(
            "GET /api/state",
            """{
              "messages":[
                {"id":"m1","role":"assistant","text":"Which day?","createdAt":"2026-01-02T08:00:00Z",
                 "answerChoicesPending":true,"answerChoices":{"options":[{"id":"c1","label":"Monday"}],"multiple":false}},
                {"id":"m2","role":"assistant","text":"May I send it?","createdAt":"2026-01-02T08:01:00Z",
                 "approval":{"id":"a1","title":"Send the mail","status":"pending"}}
              ],
              "tasks":[
                {"id":"t1","title":"One","status":"working"},
                {"id":"t2","title":"Two","status":"working"},
                {"id":"t3","title":"Three","status":"waiting"},
                {"id":"t4","title":"Four","status":"waiting"},
                {"id":"t5","title":"Five","status":"waiting"},
                {"id":"t6","title":"Six","status":"done"}
              ]
            }""",
        )
        assertNotNull(NodPoller.poll(context, nod.api, NodWidget.round))
        val view = shadow.getViewFor(id)
        assertEquals("2", view.findViewById<TextView>(R.id.widget_waiting_number).text.toString())
        assertEquals("5", view.findViewById<TextView>(R.id.widget_open_number).text.toString())
        assertEquals(context.resources.getQuantityString(R.plurals.widget_waiting, 2), view.findViewById<TextView>(R.id.widget_waiting_label).text.toString())
        assertEquals(context.getString(R.string.widget_open), view.findViewById<TextView>(R.id.widget_open_label).text.toString())
        val snapshot = WidgetStore(context).load()
        assertNotNull(snapshot)
        assertEquals(2, snapshot!!.waiting)
        assertEquals(5, snapshot.open)
        assertEquals(1, nod.requests.size)
    }

    @Test
    fun placedWidgetShowsNumbersAfterRefresh() {
        start()
        val app = controller.getApplication<Application>()
        val id = shadowOf(app.getSystemService(AppWidgetManager::class.java))
            .createWidgets(NodWidgetProvider::class.java, R.layout.widget_small, 1).single()
        compose.runOnUiThread {
            controller.settings = AppSettings(serverUrl = "https://nod.example.ts.net", token = "synthetic-test-token")
            controller.show(state(), null, null, emptySet())
        }
        waitFor {
            val view = shadowOf(app.getSystemService(AppWidgetManager::class.java)).getViewFor(id)
            view.findViewById<TextView>(R.id.widget_waiting_number).text.toString() == "2" &&
                view.findViewById<TextView>(R.id.widget_open_number).text.toString() == "5"
        }
        assertEquals(2, WidgetStore(app).load()!!.waiting)
        assertTrue(nod.requests.isEmpty())
    }

    @Test
    fun sampleModeNeverUpdatesTheWidget() {
        start()
        val app = controller.getApplication<Application>()
        val widgets = shadowOf(app.getSystemService(AppWidgetManager::class.java))
        val id = widgets.createWidgets(NodWidgetProvider::class.java, R.layout.widget_small, 1).single()
        compose.runOnUiThread {
            controller.settings = AppSettings(serverUrl = "https://nod.example.ts.net", token = "synthetic-test-token")
            controller.show(state(), null, null, emptySet())
        }
        waitFor { widgets.getViewFor(id).findViewById<TextView>(R.id.widget_open_number).text.toString() == "5" }
        val before = WidgetStore(app).load()
        compose.runOnUiThread {
            controller.sampleMode = true
            controller.show(state(tasks = 1), null, null, emptySet())
        }
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(before, WidgetStore(app).load())
        val view = widgets.getViewFor(id)
        assertEquals("5", view.findViewById<TextView>(R.id.widget_open_number).text.toString())
    }

    @Test
    fun noWidgetStoresNothingAndDoesNothing() {
        start()
        assertTrue(manager.getAppWidgetIds(component).isEmpty())
        NodWidget.update(context, state(), now = 1_000L)
        assertNull(WidgetStore(context).load())
        assertFalse(File(context.noBackupFilesDir, "widget/counts.json").exists())
        nod.on("GET /api/state", """{"messages":[],"tasks":[]}""")
        NodPoller.poll(context, nod.api, NodWidget.round)
        assertNull(WidgetStore(context).load())
        assertEquals(1, nod.requests.size)
    }

    @Test
    fun noTextOfATaskQuestionBotOrServerIsInTheWidget() {
        start()
        place()
        val appState = state(waiting = "m1", tasks = 2, names = true)
        NodWidget.update(context, appState, now = 1_000_000L)
        val snapshot = WidgetStore(context).load()!!
        for (layout in listOf(R.layout.widget_small, R.layout.widget_wide)) {
            val view = bind(layout, snapshot, now = 1_000_000L)
            val all = textsOf(view).joinToString(" ")
            for (secret in listOf("Ben", "Ada", "Secret task title", "Private question", "Send Ben the mail", "nod.example.ts.net")) {
                assertFalse("the widget showed $secret in ${all}", all.contains(secret))
            }
            // The only words are the fixed labels and numbers, never content from Nod.
            val stateView = view.findViewById<TextView>(R.id.widget_state)
            assertEquals(View.GONE, stateView.visibility)
        }
        val view = bind(R.layout.widget_wide, snapshot, now = 1_000_000L)
        val all = textsOf(view)
        assertTrue(all.any { it == "2" })
        assertFalse(all.any { it.contains("Secret") })
    }

    @Test
    fun updateOnlyWhenANumberChangesOrFifteenMinutesPass() {
        start()
        place()
        val first = state(tasks = 3)
        NodWidget.update(context, first, now = 10_000L)
        assertEquals(10_000L, WidgetStore(context).load()!!.updatedAt)
        // Same numbers after five minutes: no write and no new time.
        NodWidget.update(context, first, now = 10_000L + 5 * 60_000L)
        assertEquals(10_000L, WidgetStore(context).load()!!.updatedAt)
        // The same numbers after 15 minutes and one millisecond: the time moves.
        val due = 10_000L + 15 * 60_000L + 1
        NodWidget.update(context, first, now = due)
        assertEquals(due, WidgetStore(context).load()!!.updatedAt)
        // A changed number writes at once.
        val changed = state(tasks = 4)
        NodWidget.update(context, changed, now = due + 1_000L)
        val snapshot = WidgetStore(context).load()!!
        assertEquals(4, snapshot.open)
        assertEquals(due + 1_000L, snapshot.updatedAt)
    }

    @Test
    fun oldNumbersAreDimmedWithTheirDay() {
        start()
        val zone = ZoneId.systemDefault()
        val now = LocalDate.of(2026, 1, 15).atTime(15, 0).atZone(zone).toInstant().toEpochMilli()
        val old = LocalDate.of(2026, 1, 15).atTime(8, 0).atZone(zone).toInstant().toEpochMilli()
        val snapshot = WidgetSnapshot(2, 5, old)
        val view = bind(R.layout.widget_wide, snapshot, now = now)
        assertEquals("08:00", view.findViewById<TextView>(R.id.widget_updated).text.toString())
        assertEquals(context.getColor(R.color.widget_old), view.findViewById<TextView>(R.id.widget_waiting_number).currentTextColor)
        assertEquals(context.getColor(R.color.widget_old), view.findViewById<TextView>(R.id.widget_open_number).currentTextColor)
        // Fresh numbers show the time and yellow waiting badge.
        val fresh = WidgetSnapshot(2, 5, now - 60_000L)
        val freshView = bind(R.layout.widget_wide, fresh, now = now)
        assertEquals(
            context.getColor(R.color.widget_waiting),
            freshView.findViewById<TextView>(R.id.widget_waiting_number).currentTextColor,
        )
    }

    @Test
    fun forgetShowsNotSetUpAndDeletesTheStore() {
        start()
        val id = place().single()
        NodWidget.update(context, state(), now = 1_000_000L)
        assertNotNull(WidgetStore(context).load())
        NodWidget.testSetUp = false
        NodWidget.forget(context)
        assertNull(WidgetStore(context).load())
        val view = shadow.getViewFor(id)
        assertEquals(View.VISIBLE, view.findViewById<TextView>(R.id.widget_state).visibility)
        assertEquals(context.getString(R.string.widget_not_set_up), view.findViewById<TextView>(R.id.widget_state).text.toString())
        assertEquals(View.GONE, view.findViewById<View>(R.id.widget_metrics).visibility)
        assertEquals(context.getString(R.string.widget_not_set_up), view.contentDescription.toString())
    }

    @Test
    fun forgettingTheServerInTheAppClearsTheWidget() {
        start()
        val app = controller.getApplication<Application>()
        val widgets = shadowOf(app.getSystemService(AppWidgetManager::class.java))
        val id = widgets.createWidgets(NodWidgetProvider::class.java, R.layout.widget_small, 1).single()
        compose.runOnUiThread {
            controller.settings = AppSettings(serverUrl = "https://nod.example.ts.net", token = "synthetic-test-token")
            controller.show(state(), null, null, emptySet())
        }
        waitFor { WidgetStore(app).load() != null && widgets.getViewFor(id).findViewById<TextView>(R.id.widget_open_number).text.toString() == "5" }
        compose.runOnUiThread {
            // The new server accepts the token and then has no numbers yet.
            var asked = 0
            val other = FakeNod().apply {
                on("GET /api/state") { HttpResponse(if (asked++ == 0) 200 else 503, emptyMap(), """{"threadId":"t","messages":[],"bots":[]}""") }
            }
            controller.testApiFor = { other.api }
            controller.writeSettings = {}
            controller.node = NodController.Companion.AlwaysRunning
            controller.connection.form.address = "https://other.example.ts.net"
            controller.connection.form.token = "synthetic-test-token"
            controller.connection.save()
        }
        waitFor {
            WidgetStore(app).load() == null &&
                widgets.getViewFor(id).findViewById<TextView>(R.id.widget_state).text.toString() ==
                context.getString(R.string.widget_no_numbers)
        }
    }

    @Test
    fun numbersAskedForBeforeAServerChangeAreNotStoredAfterIt() {
        start()
        place()
        val before = NodWidget.round
        NodWidget.forget(context)
        NodWidget.update(context, state(), now = 1_000L, round = before)
        assertNull(WidgetStore(context).load())
        NodWidget.update(context, state(), now = 1_000L)
        assertNotNull(WidgetStore(context).load())
    }

    @Test
    fun clearingTakesAnInterruptedSaveAwayToo() {
        val left = File(context.noBackupFilesDir, "widget/counts.json.tmp")
        left.parentFile!!.mkdirs()
        left.writeText("""{"waiting":2,"open":5,"updatedAt":123456}""")
        WidgetStore(context).clear()
        assertFalse(left.exists())
    }

    @Test
    fun lastWidgetRemovedDeletesTheStore() {
        start()
        val ids = place(2)
        NodWidget.update(context, state(), now = 1_000_000L)
        val provider = NodWidgetProvider()
        provider.onDeleted(context, intArrayOf(ids[0]))
        assertNotNull(WidgetStore(context).load())
        provider.onDisabled(context)
        assertNull(WidgetStore(context).load())
    }

    @Test
    fun tapIntentIsImmutableAndGoesToTheRouter() {
        start()
        val pending = NodWidget.tapPendingIntent(context)
        val shadowPending = shadowOf(pending)
        assertTrue(shadowPending.isImmutable)
        val intent = shadowPending.savedIntent
        assertEquals(ShortcutRouterActivity::class.java.name, intent.component?.className)
        assertEquals(context.packageName, intent.component?.packageName)
        assertEquals(ShortcutRequest.TASKS.action, intent.action)
        assertTrue(intent.extras == null || intent.extras!!.isEmpty)
        PendingShortcut.take()
        val router = Robolectric.buildActivity(ShortcutRouterActivity::class.java, intent).setup().get()
        val started = shadowOf(router).nextStartedActivity
        assertEquals(MainActivity::class.java.name, started.component?.className)
        assertEquals(Intent.ACTION_MAIN, started.action)
        assertTrue(router.isFinishing)
        assertEquals(ShortcutRequest.TASKS, PendingShortcut.take())
    }

    @Test
    fun tapStillOpensTasksWhenTheTabIsHidden() {
        start()
        compose.runOnUiThread {
            controller.testApi = nod.api
            controller.settings = AppSettings(
                serverUrl = "https://nod.example.ts.net",
                token = "synthetic-test-token",
                tasksTab = false,
            )
            PendingShortcut.set(ShortcutRequest.TASKS)
        }
        compose.activityRule.scenario.moveToState(Lifecycle.State.STARTED)
        compose.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        compose.waitForIdle()
        assertEquals(Route.Tasks, controller.route)
    }

    @Test
    fun outsideIntentsChangeNothing() {
        start()
        val id = place().single()
        NodWidget.update(context, state(tasks = 5), now = 1_000_000L)
        val before = WidgetStore(context).load()
        val viewBefore = shadow.getViewFor(id).findViewById<TextView>(R.id.widget_open_number).text.toString()
        val provider = NodWidgetProvider()
        provider.onReceive(context, Intent("example.org.EVIL").putExtra("waiting", 99).putExtra("open", 0))
        provider.onReceive(
            context,
            Intent(AppWidgetManager.ACTION_APPWIDGET_UPDATE)
                .putExtra(AppWidgetManager.EXTRA_APPWIDGET_IDS, intArrayOf(id))
                .putExtra("waiting", 99)
                .putExtra("title", "Ben"),
        )
        assertEquals(before, WidgetStore(context).load())
        val view = shadow.getViewFor(id)
        assertEquals(viewBefore, view.findViewById<TextView>(R.id.widget_open_number).text.toString())
        assertEquals("2", view.findViewById<TextView>(R.id.widget_waiting_number).text.toString())
        assertTrue(nod.requests.isEmpty())
        // The provider is not available to other apps and is bound to a system protected broadcast.
        val info = context.packageManager.getReceiverInfo(component, android.content.pm.PackageManager.GET_META_DATA)
        assertFalse(info.exported)
    }

    @Test
    fun statesSayNotSetUpOrNoNumbersYet() {
        start()
        val notSetUp = bind(R.layout.widget_wide, null, WidgetState.NOT_SET_UP)
        assertEquals(context.getString(R.string.widget_not_set_up), notSetUp.findViewById<TextView>(R.id.widget_state).text.toString())
        val noNumbers = bind(R.layout.widget_small, null, WidgetState.NO_NUMBERS)
        assertEquals(context.getString(R.string.widget_no_numbers), noNumbers.findViewById<TextView>(R.id.widget_state).text.toString())
        assertEquals(View.GONE, noNumbers.findViewById<View>(R.id.widget_metrics).visibility)
        assertEquals(context.getString(R.string.widget_no_numbers), noNumbers.contentDescription.toString())
    }

    @Test
    fun contentDescriptionUsesCorrectPlurals() {
        start()
        val now = 1_000_000L
        val two = bind(R.layout.widget_small, WidgetSnapshot(2, 5, now), now = now)
        assertEquals("Nod: 2 are waiting for you, 5 open tasks", two.contentDescription.toString())
        val one = bind(R.layout.widget_wide, WidgetSnapshot(1, 1, now), now = now)
        assertEquals("Nod: 1 is waiting for you, 1 open task", one.contentDescription.toString())
        val none = bind(R.layout.widget_small, WidgetSnapshot(0, 0, now), now = now)
        assertEquals("Nod: 0 are waiting for you, 0 open tasks", none.contentDescription.toString())
    }

    @Test
    @Config(qualifiers = "+de-rDE")
    fun germanLabelsContentDescriptionAndStates() {
        start()
        val now = 1_000_000L
        val view = bind(R.layout.widget_small, WidgetSnapshot(2, 5, now), now = now)
        assertEquals("warten auf dich", view.findViewById<TextView>(R.id.widget_waiting_label).text.toString())
        assertEquals("offene Aufgaben", view.findViewById<TextView>(R.id.widget_open_label).text.toString())
        assertEquals("Nod: 2 warten auf dich, 5 offene Aufgaben", view.contentDescription.toString())
        val one = bind(R.layout.widget_wide, WidgetSnapshot(1, 1, now), now = now)
        assertEquals("wartet auf dich", one.findViewById<TextView>(R.id.widget_waiting_label).text.toString())
        assertEquals("offene Aufgabe", one.findViewById<TextView>(R.id.widget_open_label).text.toString())
        assertEquals("Nod: 1 wartet auf dich, 1 offene Aufgabe", one.contentDescription.toString())
        val notSetUp = bind(R.layout.widget_wide, null, WidgetState.NOT_SET_UP)
        assertEquals("Watchtide ist noch nicht eingerichtet", notSetUp.findViewById<TextView>(R.id.widget_state).text.toString())
        val noNumbers = bind(R.layout.widget_small, null, WidgetState.NO_NUMBERS)
        assertEquals("Nod hat noch keine Zahlen", noNumbers.findViewById<TextView>(R.id.widget_state).text.toString())
    }

    @Test
    fun languageChangeUsesTheNewLanguageWithoutANetworkRequest() {
        start()
        val id = place().single()
        NodWidget.update(context, state(), now = 1_000_000L)
        assertEquals(
            "waiting for you",
            shadow.getViewFor(id).findViewById<TextView>(R.id.widget_waiting_label).text.toString(),
        )
        RuntimeEnvironment.setQualifiers("de-rDE")
        NodWidgetProvider().onReceive(context, Intent(Intent.ACTION_LOCALE_CHANGED))
        val view = shadow.getViewFor(id)
        assertEquals("warten auf dich", view.findViewById<TextView>(R.id.widget_waiting_label).text.toString())
        assertEquals("offene Aufgaben", view.findViewById<TextView>(R.id.widget_open_label).text.toString())
        assertTrue(nod.requests.isEmpty())
        assertEquals(1_000_000L, WidgetStore(context).load()!!.updatedAt)
    }

    @Test
    fun afterARestartTheStoredNumbersAreShownWithoutNetwork() {
        start()
        val id = place().single()
        NodWidget.update(context, state(tasks = 5), now = 1_000_000L)
        val before = WidgetStore(context).load()
        NodWidgetProvider().onReceive(
            context,
            Intent(AppWidgetManager.ACTION_APPWIDGET_UPDATE)
                .putExtra(AppWidgetManager.EXTRA_APPWIDGET_IDS, intArrayOf(id)),
        )
        val view = shadow.getViewFor(id)
        assertEquals("2", view.findViewById<TextView>(R.id.widget_waiting_number).text.toString())
        assertEquals("5", view.findViewById<TextView>(R.id.widget_open_number).text.toString())
        assertEquals(before, WidgetStore(context).load())
        assertTrue(nod.requests.isEmpty())
    }

    private fun render(layout: Int, snapshot: WidgetSnapshot, now: Long, widthDp: Int, heightDp: Int): Bitmap {
        val density = context.resources.displayMetrics.density
        val width = (widthDp * density).toInt()
        val height = (heightDp * density).toInt()
        val host = FrameLayout(context)
        val view = NodWidget.bind(context, layout, snapshot, WidgetState.NUMBERS, now).apply(context, host)
        view.measure(
            View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY),
        )
        view.layout(0, 0, width, height)
        return Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).also { bitmap ->
            view.draw(Canvas(bitmap))
        }
    }

    private fun shoot(name: String, layout: Int, snapshot: WidgetSnapshot, now: Long, widthDp: Int, heightDp: Int) {
        val bitmap = render(layout, snapshot, now, widthDp, heightDp)
        val pixels = IntArray(bitmap.width * bitmap.height)
        bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
        assertTrue("$name is empty", pixels.toHashSet().size > 20)
        val file = File("build/screens/$name.png")
        file.parentFile?.mkdirs()
        file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun shootBoth(look: String, snapshot: WidgetSnapshot, now: Long) {
        shoot("widget-$look-small", R.layout.widget_small, snapshot, now, 180, 70)
        shoot("widget-$look-wide", R.layout.widget_wide, snapshot, now, 340, 150)
    }

    private fun fixedNow() = 1_000_000_000L

    @Test
    fun writesLightPictures() {
        start()
        val now = fixedNow()
        shootBoth("light", WidgetSnapshot(2, 5, now - 60_000L), now)
        shoot("widget-light-old", R.layout.widget_wide, WidgetSnapshot(2, 5, now - 7 * 60 * 60 * 1000L), now, 340, 150)
        val quiet = WidgetSnapshot(0, 12, now - 60_000L)
        shoot("widget-light-quiet", R.layout.widget_small, quiet, now, 160, 100)
        shoot("widget-light-low", R.layout.widget_wide, quiet, now, 250, 110)
    }

    /** What the system's widget list shows, and the two cases without numbers. */
    @Test
    @Config(qualifiers = "+de-rDE")
    fun writesTheOtherPictures() {
        start()
        fun draw(name: String, view: View, widthDp: Int, heightDp: Int) {
            val density = context.resources.displayMetrics.density
            val width = (widthDp * density).toInt()
            val height = (heightDp * density).toInt()
            view.measure(
                View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY),
            )
            view.layout(0, 0, width, height)
            val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            view.draw(Canvas(bitmap))
            File("build/screens/$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
        File("build/screens").mkdirs()
        val preview = RemoteViews(context.packageName, R.layout.widget_preview).apply(context, FrameLayout(context))
        draw("widget-other-preview", preview, 180, 70)
        draw("widget-other-not-set-up", bind(R.layout.widget_small, null, WidgetState.NOT_SET_UP), 180, 70)
        draw("widget-other-no-numbers", bind(R.layout.widget_wide, null, WidgetState.NO_NUMBERS), 340, 150)
    }

    @Test
    @Config(qualifiers = "+night")
    fun writesDarkPictures() {
        start()
        val now = fixedNow()
        shootBoth("dark", WidgetSnapshot(2, 5, now - 60_000L), now)
    }

    @Test
    @Config(qualifiers = "+de-rDE")
    fun writesGermanPictures() {
        start()
        val now = fixedNow()
        shootBoth("german", WidgetSnapshot(2, 5, now - 60_000L), now)
    }

    @Test
    @Config(fontScale = 2.0f)
    fun writesLargeFontPictures() {
        start()
        val now = fixedNow()
        shootBoth("large", WidgetSnapshot(2, 5, now - 60_000L), now)
    }

    @Test
    fun updateDoesNothingWhenTheAppIsNotSetUp() {
        NodWidget.testSetUp = false
        val id = shadow.createWidgets(NodWidgetProvider::class.java, R.layout.widget_small, 1).single()
        NodWidget.update(context, state(), now = 1_000_000L)
        assertNull(WidgetStore(context).load())
        val view = shadow.getViewFor(id)
        assertEquals(context.getString(R.string.widget_not_set_up), view.findViewById<TextView>(R.id.widget_state).text.toString())
        NodWidget.testSetUp = true
        NodWidget.update(context, state(), now = 1_000_000L)
        assertNotNull(WidgetStore(context).load())
        NodWidget.forget(context)
        NodWidget.testSetUp = false
        NodWidget.update(context, state(), now = 2_000_000L)
        assertNull(WidgetStore(context).load())
    }

    @Test
    fun widgetInfoAsksTheSystemToRedrawEveryThreeHours() {
        val parser = context.resources.getXml(R.xml.nod_widget_info)
        val attrs = android.util.Xml.asAttributeSet(parser)
        var period = -1
        while (parser.eventType != org.xmlpull.v1.XmlPullParser.END_DOCUMENT) {
            if (parser.eventType == org.xmlpull.v1.XmlPullParser.START_TAG) {
                period = attrs.getAttributeIntValue("http://schemas.android.com/apk/res/android", "updatePeriodMillis", -1)
                break
            }
            parser.next()
        }
        assertEquals(10_800_000, period)
    }

    @Test
    fun aPollWithoutTheServerStillDimsOldNumbers() {
        start()
        val id = place().single()
        val old = System.currentTimeMillis() - 7L * 60 * 60 * 1000L
        NodWidget.update(context, state(), now = old)
        NodPoller.poll(context, nod.api, NodWidget.round)
        val view = shadow.getViewFor(id)
        assertEquals(
            context.getColor(R.color.widget_old),
            view.findViewById<TextView>(R.id.widget_waiting_number).currentTextColor,
        )
        assertEquals(old, WidgetStore(context).load()!!.updatedAt)
    }



    @Test
    fun coloursFollowTheLaunchersNightMode() {
        start()
        val now = fixedNow()
        val day = context
        val night = day.createConfigurationContext(
            Configuration(day.resources.configuration).apply {
                uiMode = (uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or Configuration.UI_MODE_NIGHT_YES
            },
        )
        val views = NodWidget.bind(day, R.layout.widget_wide, WidgetSnapshot(2, 5, now), WidgetState.NUMBERS, now)
        val view = views.apply(night, FrameLayout(night))
        assertEquals(
            night.getColor(R.color.widget_primary),
            view.findViewById<TextView>(R.id.widget_open_number).currentTextColor,
        )
        assertEquals(
            night.getColor(R.color.widget_waiting),
            view.findViewById<TextView>(R.id.widget_waiting_number).currentTextColor,
        )
    }

    @Test
    fun theQuietNumberSitsOnTheSameBaselineAsTheBadgeNumber() {
        start()
        val now = fixedNow()
        val density = context.resources.displayMetrics.density
        val host = FrameLayout(context)
        val view = NodWidget.bind(context, R.layout.widget_wide, WidgetSnapshot(2, 5, now), WidgetState.NUMBERS, now)
            .apply(context, host)
        view.measure(
            View.MeasureSpec.makeMeasureSpec((340 * density).toInt(), View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec((150 * density).toInt(), View.MeasureSpec.EXACTLY),
        )
        view.layout(0, 0, (340 * density).toInt(), (150 * density).toInt())
        fun baselineInRoot(number: TextView): Int {
            var top = number.top
            var parent = number.parent
            while (parent is View && parent !== view) {
                top += parent.top
                parent = parent.parent
            }
            return top + number.baseline
        }
        val waiting = view.findViewById<TextView>(R.id.widget_waiting_number)
        val quiet = view.findViewById<TextView>(R.id.widget_open_number)
        assertEquals(baselineInRoot(waiting), baselineInRoot(quiet))
    }

    @Test
    @Config(fontScale = 2.0f)
    fun largeFontScaleDoesNotCutTheNumbers() {
        start()
        val now = fixedNow()
        val snapshot = WidgetSnapshot(120, 145, now - 60_000L)
        val density = context.resources.displayMetrics.density
        for ((layout, widthDp, heightDp) in listOf(
            Triple(R.layout.widget_small, 180, 70),
            Triple(R.layout.widget_wide, 340, 150),
        )) {
            val width = (widthDp * density).toInt()
            val height = (heightDp * density).toInt()
            val host = FrameLayout(context)
            val view = NodWidget.bind(context, layout, snapshot, WidgetState.NUMBERS, now).apply(context, host)
            view.measure(
                View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY),
            )
            view.layout(0, 0, width, height)
            fun checkInside(v: View) {
                assertTrue("view is outside the widget: ${v.id} right=${v.right} width=$width", v.right <= width)
                assertTrue("view is outside the widget: ${v.id} bottom=${v.bottom} height=$height", v.bottom <= height)
            }
            for (id in listOf(R.id.widget_waiting_number, R.id.widget_open_number)) {
                val number = view.findViewById<TextView>(id)
                assertEquals("99+", number.text.toString())
                val line = number.layout
                assertNotNull(line)
                assertEquals(0, line!!.getEllipsisCount(0))
                assertTrue("$id is cut off", number.measuredWidth >= line.getLineWidth(0).toInt())
                checkInside(number)
            }
            val labels = listOf(
                view.findViewById<TextView>(R.id.widget_waiting_label),
                view.findViewById<TextView>(R.id.widget_open_label),
            )
            for (label in labels) checkInside(label)
            assertTrue("large text is not larger", labels.first().textSize > 11f * density)
            if (layout == R.layout.widget_wide) checkInside(view.findViewById(R.id.widget_updated))
        }
    }

    @Test
    fun theSettingsAskTheHomeScreenForAWidget() {
        start()
        compose.runOnUiThread {
            controller.settings = AppSettings(serverUrl = "https://nod.example.ts.net", token = "synthetic-test-token")
            controller.open(Route.Page(SettingsPage.HOME))
        }
        val add = compose.activity.getString(R.string.widget_add)
        shadow.setRequestPinAppWidgetSupported(true)
        compose.onNodeWithText(add).performScrollTo().performClick()
        compose.waitForIdle()
        val failed = compose.activity.getString(R.string.widget_add_failed)
        assertNull(controller.notice)
        assertEquals(1, manager.getAppWidgetIds(component).size)
        shadow.setRequestPinAppWidgetSupported(false)
        // The message goes away by itself, so the clock runs only until it is there.
        compose.mainClock.autoAdvance = false
        compose.onNodeWithText(add).performClick()
        waitFor {
            compose.mainClock.advanceTimeBy(100)
            compose.onAllNodesWithText(failed).fetchSemanticsNodes().isNotEmpty()
        }
    }
}
