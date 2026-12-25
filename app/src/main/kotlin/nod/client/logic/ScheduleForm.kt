package nod.client.logic

import nod.client.model.ModelSelection
import nod.client.model.NodSchedule
import org.json.JSONObject
import java.time.LocalDate
import java.time.LocalTime
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter

/** How often a schedule runs, as the editor offers it. Anything else is [CUSTOM], a five-field cron. */
enum class Timing { ONCE, DAILY, WEEKDAYS, WEEKLY, MONTHLY, HOURLY, CUSTOM }

/** What the owner types into the schedule editor. */
data class ScheduleForm(
    val title: String = "",
    val prompt: String = "",
    val botId: String? = null,
    val timing: Timing = Timing.DAILY,
    val hour: Int = 9,
    val minute: Int = 0,
    /** Cron's day of the week: 0 is Sunday, 1 Monday. */
    val weekday: Int = 1,
    val monthDay: Int = 1,
    val cron: String = "",
    val date: LocalDate = LocalDate.now().plusDays(1),
    val timeZone: String = ZoneId.systemDefault().id,
    val model: ModelSelection? = null,
)

enum class FormProblem { TITLE, PROMPT, CRON, PAST, ZONE }

/** Turns the editor's choices into what Nod's schedules API takes, and back. */
object ScheduleForms {
    private val OFFSET = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ssXXX")

    fun cron(form: ScheduleForm): String? {
        val m = form.minute
        val h = form.hour
        return when (form.timing) {
            Timing.ONCE -> null
            Timing.DAILY -> "$m $h * * *"
            Timing.WEEKDAYS -> "$m $h * * 1-5"
            Timing.WEEKLY -> "$m $h * * ${form.weekday}"
            Timing.MONTHLY -> "$m $h ${form.monthDay} * *"
            Timing.HOURLY -> "$m * * * *"
            Timing.CUSTOM -> form.cron.trim().split(Regex("\\s+")).joinToString(" ")
        }
    }

    /** The one time of a one-off schedule, with its UTC offset, as Nod requires. */
    fun runAt(form: ScheduleForm): String? {
        if (form.timing != Timing.ONCE) return null
        val zone = zoneOf(form.timeZone) ?: return null
        return ZonedDateTime.of(form.date, LocalTime.of(form.hour, form.minute), zone).format(OFFSET)
    }

    fun problems(form: ScheduleForm, now: ZonedDateTime = ZonedDateTime.now()): Set<FormProblem> {
        val found = LinkedHashSet<FormProblem>()
        if (form.title.isBlank()) found += FormProblem.TITLE
        if (form.prompt.isBlank()) found += FormProblem.PROMPT
        val zone = zoneOf(form.timeZone)
        if (zone == null) found += FormProblem.ZONE
        when (form.timing) {
            Timing.CUSTOM -> if (!fiveFields(form.cron)) found += FormProblem.CRON
            Timing.ONCE -> if (zone != null) {
                val at = ZonedDateTime.of(form.date, LocalTime.of(form.hour, form.minute), zone)
                if (!at.isAfter(now)) found += FormProblem.PAST
            }
            else -> Unit
        }
        return found
    }

    private fun fiveFields(cron: String): Boolean {
        val parts = cron.trim().split(Regex("\\s+"))
        return parts.size == 5 && parts.all { it.isNotEmpty() && it.all { c -> c.isLetterOrDigit() || c in "*/,-" } }
    }

    private fun zoneOf(id: String): ZoneId? = runCatching { ZoneId.of(id.trim()) }.getOrNull()

    /** POST /api/schedules. A new schedule may belong to a helper and may have a model of its own. */
    fun createBody(form: ScheduleForm): JSONObject = timing(form, JSONObject())
        .put("title", form.title.trim())
        .put("prompt", form.prompt.trim())
        .apply { form.botId?.takeIf { it.isNotBlank() }?.let { put("botId", it) } }
        .apply { form.model?.let { put("model", it.toJson()) } }

    /**
     * PATCH /api/schedules/:id with only what changed and the revision it was read at, so a change
     * made elsewhere is not overwritten. Null when nothing changed.
     */
    fun patchBody(form: ScheduleForm, before: ScheduleForm, revision: Int): JSONObject? {
        val body = JSONObject()
        if (timingOf(form) != timingOf(before)) timing(form, body)
        if (form.title.trim() != before.title.trim()) body.put("title", form.title.trim())
        if (form.prompt.trim() != before.prompt.trim()) body.put("prompt", form.prompt.trim())
        if (body.length() == 0) return null
        return body.put("expectedRevision", revision)
    }

    private fun timingOf(form: ScheduleForm): List<String?> =
        listOf(form.timing == Timing.ONCE, cron(form), runAt(form), form.timeZone.trim()).map { it?.toString() }

    /** POST /api/schedules/:id/preview takes the timing without its kind. */
    fun previewBody(form: ScheduleForm): JSONObject = JSONObject().apply {
        cron(form)?.let { put("cron", it) }
        runAt(form)?.let { put("runAt", it) }
        put("timeZone", form.timeZone.trim())
    }

    private fun timing(form: ScheduleForm, body: JSONObject): JSONObject = body.apply {
        put("kind", if (form.timing == Timing.ONCE) "once" else "recurring")
        cron(form)?.let { put("cron", it) }
        runAt(form)?.let { put("runAt", it) }
        put("timeZone", form.timeZone.trim())
    }

    /** The editor's view of a stored schedule. A cron it has no choice for stays as written. */
    fun of(schedule: NodSchedule): ScheduleForm {
        val zone = schedule.timeZone.ifBlank { ZoneId.systemDefault().id }
        val base = ScheduleForm(
            title = schedule.title, prompt = schedule.prompt, botId = schedule.botId, timeZone = zone,
            model = schedule.model,
        )
        if (!schedule.recurring) {
            val at = runCatching { OffsetDateTime.parse(schedule.runAt) }.getOrNull()
                ?.atZoneSameInstant(zoneOf(zone) ?: ZoneId.systemDefault())
            return base.copy(
                timing = Timing.ONCE,
                date = at?.toLocalDate() ?: base.date,
                hour = at?.hour ?: base.hour,
                minute = at?.minute ?: base.minute,
            )
        }
        val custom = base.copy(timing = Timing.CUSTOM, cron = schedule.cron.trim())
        val parts = schedule.cron.trim().split(Regex("\\s+"))
        if (parts.size != 5) return custom
        val (minute, hour, day, month, weekday) = parts
        val m = minute.toIntOrNull()?.takeIf { it in 0..59 } ?: return custom
        if (month != "*") return custom
        if (hour == "*" && day == "*" && weekday == "*") return base.copy(timing = Timing.HOURLY, minute = m)
        val h = hour.toIntOrNull()?.takeIf { it in 0..23 } ?: return custom
        val timed = base.copy(hour = h, minute = m)
        return when {
            day == "*" && weekday == "*" -> timed.copy(timing = Timing.DAILY)
            day == "*" && weekday == "1-5" -> timed.copy(timing = Timing.WEEKDAYS)
            day == "*" -> weekday.toIntOrNull()?.takeIf { it in 0..7 }?.let { timed.copy(timing = Timing.WEEKLY, weekday = it % 7) } ?: custom
            weekday == "*" -> day.toIntOrNull()?.takeIf { it in 1..31 }?.let { timed.copy(timing = Timing.MONTHLY, monthDay = it) } ?: custom
            else -> custom
        }
    }

    /** Whether Nod's preview can judge this timing: it keeps the stored kind. */
    fun previewable(form: ScheduleForm, schedule: NodSchedule): Boolean =
        (form.timing == Timing.ONCE) == !schedule.recurring
}
