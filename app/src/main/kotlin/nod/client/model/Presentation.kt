package nod.client.model

import kotlin.math.abs
import nod.client.logic.ClipboardText
import nod.client.logic.ContactLogic
import nod.client.logic.GeoPlace
import org.json.JSONArray
import org.json.JSONObject

data class SourceLink(val label: String, val url: String)

data class LabelValue(
    val label: String,
    val value: String,
    val sub: String = "",
    val strong: Boolean = false,
    val copy: Boolean = false,
)

enum class StatusTone { NEW, WAITING, DONE, FAILED }

/** [booking] marks one of Nod's fixed words for a booking, which the app says in the owner's language. */
data class StatusLabel(val label: String, val tone: StatusTone, val booking: Boolean = false)

/** A picture Nod stores itself. The app never loads pictures from other servers. */
data class StoredPicture(val artifactId: String, val alt: String)

data class JourneyConnection(
    val duration: String,
    val airportChange: String,
    val selfTransfer: String,
    val details: String,
)

data class JourneyLeg(
    val name: String,
    val from: String,
    val to: String,
    val detail: String,
    /** A change or wait before the next leg, in Nod's words. */
    val after: String,
    val connection: JourneyConnection?,
    val stops: List<String>,
    val operatedBy: String = "",
    /** Only when it is not the day already named above. */
    val fromDate: String = "",
    val toDate: String = "",
    val fromTerminal: String = "",
    val toTerminal: String = "",
)

/** Legs of a trip with changes. */
data class TripJourney(
    val label: String,
    val summary: String,
    val duration: String,
    val legs: List<JourneyLeg>,
)

data class ItemEntry(
    val title: String,
    val sub: String,
    val badge: String,
    val tags: List<String>,
    val status: StatusLabel?,
    val value: String,
    val valueSub: String,
    val warning: String,
    val detail: String,
    val route: String,
    val facts: List<LabelValue>,
    val url: String,
    val picture: StoredPicture?,
    val journeys: List<TripJourney> = emptyList(),
    /** Of a flight: "booked", "unknown", or empty for a suggestion. */
    val booking: String = "",
    val bookingReference: String = "",
    val recommended: Boolean = false,
    /** Where it is, for the phone's maps app. */
    val place: GeoPlace? = null,
)

data class ScheduleEntry(
    val day: String,
    val start: String,
    val end: String,
    val title: String,
    val detail: String,
    val quiet: Boolean,
    val clash: Boolean,
)

data class CompareColumn(
    val label: String,
    val sub: String,
    val url: String = "",
    val picture: StoredPicture? = null,
)

data class CompareRow(val label: String, val values: List<String>, val best: Int)

data class ChartPoint(val label: String, val value: Double)

data class ChartSeries(val label: String, val points: List<ChartPoint>)

data class BookingRating(
    val value: Double,
    val scale: Double,
    val count: Int?,
    val sourceLabel: String,
    val url: String,
    val summary: String,
)

data class BookingVenue(
    val name: String,
    val status: StatusLabel?,
    val facts: List<LabelValue>,
    val notes: List<String>,
    val rating: BookingRating?,
    val url: String,
    val photos: List<StoredPicture>,
)

/** The fields of a booking card that are not plain facts. */
data class BookingInfo(
    val rating: BookingRating?,
    val notes: List<String>,
    val alternatives: List<BookingVenue>,
)

data class SkippedRun(val at: String, val reason: String)

data class SeatSpot(val label: String, val status: String, val note: String, val price: String)

data class SeatRow(val label: String, val groups: List<List<SeatSpot?>>)

data class SeatSection(val id: String, val name: String, val deck: String, val rows: List<SeatRow>)

data class DiagramNode(val id: String, val label: String, val detail: String)

data class DiagramEdge(val from: String, val to: String, val label: String)

/** What a card shows below its title. Types the app does not draw become [Other]. */
sealed interface PresentationBody {
    data class Items(val label: String, val ranked: Boolean, val items: List<ItemEntry>) : PresentationBody
    data class Agenda(val items: List<ScheduleEntry>) : PresentationBody
    data class Facts(
        val status: StatusLabel?,
        val reference: LabelValue?,
        val stats: List<LabelValue>,
        val items: List<LabelValue>,
        val action: SourceLink?,
        val booking: BookingInfo? = null,
    ) : PresentationBody
    data class Compare(
        val columns: List<CompareColumn>,
        val winner: Int,
        val rows: List<CompareRow>,
        val verdict: String,
    ) : PresentationBody
    data class Chart(val kind: String, val unit: String, val series: List<ChartSeries>) : PresentationBody
    data class Draft(
        val status: String,
        val via: String,
        val from: String,
        val to: List<String>,
        val cc: List<String>,
        val subject: String,
        val body: String,
        val attachments: List<String>,
        val time: String,
        val open: String,
    ) : PresentationBody {
        /** Not sent yet. Nod takes a reply or a reaction to it as permission to send. */
        val isWaiting: Boolean get() = status != "sent" && status != "scheduled"
    }
    data class Picture(val picture: StoredPicture) : PresentationBody
    data class Pass(val body: String, val botId: String) : PresentationBody
    data class ScheduleRun(
        val outcome: String,
        val dueAt: String,
        val startedAt: String,
        val skipped: List<SkippedRun>,
        val reason: String,
        val code: String,
        val link: String,
        val nextRunAt: String,
        val timeZone: String,
        /** The failed run may already have done something outside Nod. */
        val acted: Boolean = false,
    ) : PresentationBody
    data class Seats(
        val aircraft: String,
        val flight: String,
        val coverage: String,
        val sections: List<SeatSection>,
        val recommendedSectionId: String,
        val recommendedSeat: String,
    ) : PresentationBody
    data class Diagram(val nodes: List<DiagramNode>, val edges: List<DiagramEdge>) : PresentationBody
    data class Apps(val services: List<String>) : PresentationBody
    data class BugReport(val draftId: String, val summary: String) : PresentationBody
    data object Other : PresentationBody
}

data class Presentation(
    val type: String,
    val title: String,
    val caption: String,
    val note: String,
    val asOf: String,
    val sources: List<SourceLink>,
    val body: PresentationBody,
)

/**
 * Reads the cards Nod attaches to an answer. Every field may be missing or of a newer shape:
 * whatever cannot be read is left out, and the title still shows.
 */
object PresentationParser {
    /** Nod's own cards stay far below these numbers. More would only freeze the screen (CON-5). */
    private const val MAX_LIST = 500
    private const val MAX_CELLS = 5_000
    private const val MAX_TEXT = 100_000
    private const val MAX_COLUMNS = 20
    private const val MAX_NUMBER = 1e15

    /** What is opened or looked up, not read. A link's own sheet marks what is hidden in it. */
    private val addresses = setOf("url", "open", "link", "artifactId", "draftId", "botId", "code")

    /** A copy with lists of a sane length, and with every hidden character of a text visible (CON-2). */
    private class Tidy {
        private var left = MAX_CELLS

        fun of(json: JSONObject): JSONObject {
            val result = JSONObject()
            for (key in json.keys()) value(key, json.opt(key))?.let { result.put(key, it) }
            return result
        }

        private fun value(key: String, value: Any?): Any? = when (value) {
            is JSONObject -> of(value)
            is JSONArray -> JSONArray().also { list ->
                for (index in 0 until minOf(value.length(), MAX_LIST)) {
                    if (--left < 0) break
                    // A gap has a meaning too: it is the aisle between two seats.
                    list.put(value(key, value.opt(index)) ?: JSONObject.NULL)
                }
            }
            is String -> if (key in addresses) value else ClipboardText.mark(value.take(MAX_TEXT), keepEmoji = true)
            else -> value
        }
    }

    fun parse(source: JSONObject): Presentation? {
        val json = Tidy().of(source)
        val type = text(json, "type")
        val title = text(json, "title")
        if (type.isBlank() || title.isBlank()) return null
        return Presentation(
            type = type,
            title = title,
            caption = text(json, "caption"),
            note = text(json, "note"),
            asOf = text(json, "asOf"),
            sources = objects(json, "sources").mapNotNull { link(it) },
            body = runCatching { body(type, json) }.getOrDefault(PresentationBody.Other),
        )
    }

    private fun body(type: String, json: JSONObject): PresentationBody = when (type) {
        "items" -> PresentationBody.Items(
            label = text(json, "label"),
            ranked = json.optBoolean("ranked", false),
            items = objects(json, "items").map(::item),
        )
        "map" -> PresentationBody.Items(
            label = "",
            ranked = false,
            items = objects(json, "places").map { place ->
                emptyItem(text(place, "name")).copy(
                    sub = text(place, "description"),
                    url = text(place, "url"),
                    place = geo(place, text(place, "name")),
                )
            },
        )
        "flights" -> PresentationBody.Items(label = "", ranked = false, items = objects(json, "options").map(::flight))
        "schedule" -> PresentationBody.Agenda(
            objects(json, "items").map { entry ->
                ScheduleEntry(
                    day = text(entry, "day"),
                    start = text(entry, "start"),
                    end = text(entry, "end"),
                    title = text(entry, "title"),
                    detail = text(entry, "detail"),
                    quiet = entry.optBoolean("quiet", false),
                    clash = entry.optBoolean("clash", false),
                )
            },
        )
        "facts" -> PresentationBody.Facts(
            status = status(json.optJSONObject("status")),
            reference = json.optJSONObject("reference")?.let { fact(it).copy(copy = true) },
            stats = objects(json, "stats").map(::fact),
            items = objects(json, "items").map(::fact),
            action = json.optJSONObject("action")?.let(::link),
        )
        "booking" -> PresentationBody.Facts(
            status = bookingStatus(text(json, "status")),
            reference = null,
            stats = emptyList(),
            items = listOf(LabelValue("", text(json, "name"), strong = true)) + objects(json, "facts").map(::fact),
            action = text(json, "url").takeIf { it.isNotBlank() }?.let { SourceLink("", it) },
            booking = BookingInfo(
                rating = json.optJSONObject("rating")?.let(::rating),
                notes = strings(json, "notes"),
                alternatives = objects(json, "alternatives").map(::bookingVenue),
            ).takeIf { it.rating != null || it.notes.isNotEmpty() || it.alternatives.isNotEmpty() },
        )
        "compare" -> {
            val columns = values(json, "columns").take(MAX_COLUMNS).map { column ->
                if (column is JSONObject) {
                    CompareColumn(
                        label = text(column, "label"),
                        sub = text(column, "sub"),
                        url = text(column, "url"),
                        picture = column.optJSONObject("image")?.let(::photo),
                    )
                } else {
                    CompareColumn(column.toString(), "")
                }
            }
            PresentationBody.Compare(
                columns = columns,
                winner = json.optInt("winner", -1),
                rows = objects(json, "rows").take(MAX_CELLS / MAX_COLUMNS).map { row ->
                    CompareRow(text(row, "label"), strings(row, "values"), row.optInt("best", -1))
                },
                verdict = text(json, "verdict"),
            )
        }
        "chart" -> PresentationBody.Chart(
            kind = text(json, "chart"),
            unit = text(json, "unit"),
            series = objects(json, "series").map { series ->
                ChartSeries(
                    label = text(series, "label"),
                    points = objects(series, "points").mapNotNull { point ->
                        point.optDouble("value").takeIf { abs(it) <= MAX_NUMBER }?.let { ChartPoint(text(point, "label"), it) }
                    },
                )
            },
        )
        "draft" -> PresentationBody.Draft(
            status = text(json, "status"),
            via = text(json, "via"),
            from = text(json, "from"),
            to = strings(json, "to"),
            cc = strings(json, "cc"),
            subject = text(json, "subject"),
            body = text(json, "body"),
            attachments = strings(json, "attachments"),
            time = text(json, "when"),
            open = text(json, "open"),
        )
        "image" -> textOrNull(json, "artifactId")
            ?.let { PresentationBody.Picture(StoredPicture(it, text(json, "alt"))) }
            ?: PresentationBody.Other
        "pass" -> PresentationBody.Pass(text(json, "body"), text(json, "botId"))
        "schedule-run" -> PresentationBody.ScheduleRun(
            outcome = text(json, "outcome"),
            dueAt = text(json, "dueAt"),
            startedAt = text(json, "startedAt"),
            skipped = objects(json, "skipped").mapNotNull { run ->
                textOrNull(run, "reason")?.let { reason -> SkippedRun(text(run, "at"), reason) }
            },
            reason = text(json, "reason"),
            code = text(json, "code"),
            link = text(json, "link"),
            nextRunAt = text(json, "nextRunAt"),
            timeZone = text(json, "timeZone"),
            acted = json.optBoolean("acted"),
        )
        "seats" -> PresentationBody.Seats(
            aircraft = text(json, "aircraft"),
            flight = text(json, "flight"),
            coverage = json.optJSONObject("coverage")?.let { text(it, "description") }.orEmpty(),
            sections = objects(json, "sections").map(::seatSection),
            recommendedSectionId = json.optJSONObject("recommended")?.let { text(it, "sectionId") }.orEmpty(),
            recommendedSeat = json.optJSONObject("recommended")?.let { text(it, "seatLabel") }.orEmpty(),
        )
        "diagram" -> PresentationBody.Diagram(
            nodes = objects(json, "nodes").map { node ->
                DiagramNode(text(node, "id"), text(node, "label"), text(node, "detail"))
            },
            edges = objects(json, "edges").map { edge ->
                DiagramEdge(text(edge, "from"), text(edge, "to"), text(edge, "label"))
            },
        )
        "apps" -> PresentationBody.Apps(strings(json, "services"))
        "bug-report" -> PresentationBody.BugReport(
            draftId = text(json, "draftId"),
            summary = text(json, "summary"),
        )
        else -> PresentationBody.Other
    }

    private fun photo(json: JSONObject): StoredPicture? =
        textOrNull(json, "artifactId")?.let { StoredPicture(it, text(json, "alt")) }

    private fun rating(json: JSONObject): BookingRating? {
        val value = json.optDouble("value", Double.NaN)
        val scale = json.optDouble("scale", Double.NaN)
        if (!(abs(value) <= MAX_NUMBER && scale > 0.0 && scale <= MAX_NUMBER)) return null
        return BookingRating(
            value = value,
            scale = scale,
            count = if (json.has("count") && !json.isNull("count")) json.optInt("count") else null,
            sourceLabel = text(json, "sourceLabel"),
            url = text(json, "url"),
            summary = text(json, "summary"),
        )
    }

    private fun bookingVenue(json: JSONObject): BookingVenue = BookingVenue(
        name = text(json, "name"),
        status = bookingStatus(text(json, "status")),
        facts = objects(json, "facts").map(::fact),
        notes = strings(json, "notes"),
        rating = json.optJSONObject("rating")?.let(::rating),
        url = text(json, "url"),
        photos = objects(json, "photos").mapNotNull(::photo),
    )

    private fun seatSection(json: JSONObject): SeatSection = SeatSection(
        id = text(json, "id"),
        name = text(json, "name"),
        deck = text(json, "deck"),
        rows = objects(json, "rows").map { row ->
            val groups = values(row, "groups").filterIsInstance<JSONArray>().map { group ->
                (0 until group.length()).map { index ->
                    val seat = group.opt(index) as? JSONObject
                    seat?.let {
                        SeatSpot(
                            label = text(it, "label"),
                            status = text(it, "status"),
                            note = text(it, "note"),
                            price = text(it, "price"),
                        )
                    }
                }
            }
            SeatRow(text(row, "label"), groups)
        },
    )

    private fun emptyItem(title: String) = ItemEntry(
        title = title, sub = "", badge = "", tags = emptyList(), status = null, value = "", valueSub = "",
        warning = "", detail = "", route = "", facts = emptyList(), url = "", picture = null,
    )

    private fun item(json: JSONObject): ItemEntry = emptyItem(text(json, "title")).copy(
        sub = text(json, "sub"),
        badge = text(json, "badge"),
        tags = strings(json, "tags"),
        status = status(json.optJSONObject("status")),
        value = text(json, "value"),
        valueSub = text(json, "valueSub"),
        warning = text(json, "warning"),
        detail = text(json, "detail"),
        route = json.optJSONObject("route")?.let(::route).orEmpty(),
        facts = objects(json, "facts").map(::fact),
        url = text(json, "url"),
        picture = json.optJSONObject("image")?.let(::photo),
        journeys = objects(json, "journeys").map(::itemJourney),
        place = json.optJSONObject("location")?.let { geo(it, text(json, "title")) },
    )

    private fun geo(json: JSONObject, label: String): GeoPlace? =
        ContactLogic.place(json.optDouble("latitude", Double.NaN), json.optDouble("longitude", Double.NaN), label)

    private fun itemJourney(json: JSONObject): TripJourney = TripJourney(
        label = text(json, "label"),
        summary = text(json, "summary"),
        duration = "",
        legs = objects(json, "legs").map { leg ->
            JourneyLeg(
                name = text(leg, "name"),
                from = placeText(leg.optJSONObject("from")),
                to = placeText(leg.optJSONObject("to")),
                detail = text(leg, "detail"),
                after = text(leg, "after"),
                connection = null,
                stops = emptyList(),
            )
        },
    )

    private fun placeText(json: JSONObject?): String {
        if (json == null) return ""
        val place = text(json, "place")
        val note = text(json, "note")
        return listOf(listOf(text(json, "time"), place).filter { it.isNotBlank() }.joinToString(" "), note)
            .filter { it.isNotBlank() }
            .joinToString(" ")
    }

    private fun route(json: JSONObject): String {
        fun stop(place: JSONObject?): String =
            place?.let { listOf(text(it, "time"), text(it, "place")).filter(String::isNotBlank).joinToString(" ") }.orEmpty()
        val ends = listOf(stop(json.optJSONObject("from"))) + strings(json, "middle") + stop(json.optJSONObject("to"))
        val path = ends.filter { it.isNotBlank() }.joinToString(" → ")
        val duration = text(json, "duration")
        return if (duration.isBlank()) path else "$path, $duration"
    }

    private fun airportText(json: JSONObject?): String {
        if (json == null) return ""
        return listOf(text(json, "time"), text(json, "airport"))
            .filter { it.isNotBlank() }.joinToString(" ").trim()
    }

    private fun flight(json: JSONObject): ItemEntry {
        val journeys = objects(json, "journeys").map { journey ->
            val segments = objects(journey, "segments")
            // The day of departure stands above the legs. Below only a day that is another one.
            val day = segments.firstOrNull()?.optJSONObject("departure")?.let { text(it, "date") }.orEmpty()
            var known = day
            fun newDate(at: JSONObject): String =
                text(at, "date").let { date -> if (date.isBlank() || date == known) "" else date.also { known = it } }
            val legs = segments.map { segment ->
                val departure = segment.optJSONObject("departure") ?: JSONObject()
                val arrival = segment.optJSONObject("arrival") ?: JSONObject()
                val connection = segment.optJSONObject("connectionAfter")?.let { after ->
                    JourneyConnection(
                        duration = text(after, "duration"),
                        airportChange = text(after, "airportChange"),
                        selfTransfer = text(after, "selfTransfer"),
                        details = text(after, "details"),
                    )
                }
                JourneyLeg(
                    name = listOf(text(segment, "airline"), text(segment, "flightNumber"))
                        .filter { it.isNotBlank() }.joinToString(" "),
                    from = airportText(departure),
                    to = airportText(arrival),
                    fromDate = newDate(departure),
                    toDate = newDate(arrival),
                    fromTerminal = text(departure, "terminal"),
                    toTerminal = text(arrival, "terminal"),
                    detail = listOf(
                        text(segment, "aircraft"),
                        text(segment, "cabin"),
                    ).filter { it.isNotBlank() }.joinToString(", "),
                    after = "",
                    operatedBy = text(segment, "operatedBy"),
                    connection = connection,
                    stops = objects(segment, "technicalStops").map { stop ->
                        listOf(text(stop, "airport"), text(stop, "duration"), text(stop, "details"))
                            .filter { it.isNotBlank() }.joinToString(" ")
                    },
                )
            }
            val duration = text(journey, "duration").ifBlank {
                segments.mapNotNull { textOrNull(it, "duration") }.joinToString(", ")
            }
            TripJourney(
                label = text(journey, "label"),
                summary = day,
                duration = duration,
                legs = legs,
            )
        }
        val facts = journeys.flatMap { journey ->
            journey.legs.map { leg -> LabelValue(leg.name, "${leg.from} → ${leg.to}".trim()) }
        }
        val title = text(json, "label").ifBlank { facts.firstOrNull()?.label.orEmpty() }
        return emptyItem(title).copy(
            sub = objects(json, "journeys").mapNotNull { textOrNull(it, "label") }.joinToString(", "),
            value = text(json, "price"),
            detail = text(json, "baggage"),
            booking = text(json, "status").takeIf { it == "booked" || it == "unknown" }.orEmpty(),
            bookingReference = text(json, "bookingReference"),
            recommended = json.optBoolean("recommended"),
            facts = facts,
            url = text(json, "url"),
            journeys = journeys,
        )
    }

    private fun fact(json: JSONObject) = LabelValue(
        label = text(json, "label"),
        value = text(json, "value"),
        sub = text(json, "sub"),
        strong = json.optBoolean("strong", false),
        copy = json.optBoolean("copy", false),
    )

    private fun status(json: JSONObject?): StatusLabel? {
        val label = json?.let { textOrNull(it, "label") } ?: return null
        return StatusLabel(
            label,
            when (text(json, "tone")) {
                "new" -> StatusTone.NEW
                "done" -> StatusTone.DONE
                "failed" -> StatusTone.FAILED
                else -> StatusTone.WAITING
            },
        )
    }

    private fun bookingStatus(status: String): StatusLabel? = when (status) {
        "confirmed" -> StatusLabel(status, StatusTone.DONE, booking = true)
        "cancelled" -> StatusLabel(status, StatusTone.FAILED, booking = true)
        "pending", "option" -> StatusLabel(status, StatusTone.WAITING, booking = true)
        else -> null
    }

    private fun link(json: JSONObject): SourceLink? =
        textOrNull(json, "url")?.let { SourceLink(text(json, "label"), it) }

    private fun values(json: JSONObject, key: String): List<Any> {
        val array: JSONArray = json.optJSONArray(key) ?: return emptyList()
        return (0 until array.length()).mapNotNull { array.opt(it) }
    }

    private fun objects(json: JSONObject, key: String): List<JSONObject> = values(json, key).filterIsInstance<JSONObject>()

    private fun strings(json: JSONObject, key: String): List<String> =
        values(json, key).map { it.toString() }.filter { it.isNotBlank() }
}
