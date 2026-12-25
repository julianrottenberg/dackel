package nod.client.logic

import org.json.JSONArray
import org.json.JSONObject

/** What the owner does on the page Nod handed over. Positions are fractions of the picture. */
sealed interface BrowserInput {
    enum class Press(val wire: String) { MOVE("move"), DOWN("down"), UP("up") }

    data class Pointer(val press: Press, val x: Float, val y: Float) : BrowserInput
    data class Wheel(val x: Int, val y: Int) : BrowserInput

    /** What was typed may be a password, so it never shows up in a log. */
    class Text(val text: String) : BrowserInput {
        override fun equals(other: Any?) = other is Text && other.text == text
        override fun hashCode() = text.hashCode()
        override fun toString() = "Text(${text.length})"
    }

    data class Key(val name: String) : BrowserInput
}

object BrowserInputs {
    const val BACKSPACE = "Backspace"
    const val ENTER = "Enter"
    private const val TEXT_PIECE = 2_000
    private const val BATCH = 60

    /** Keeps the queue short: only the last place of the pointer and the whole distance count. */
    fun add(queue: List<BrowserInput>, next: BrowserInput): List<BrowserInput> {
        val last = queue.lastOrNull()
        val merged = when {
            last is BrowserInput.Pointer && next is BrowserInput.Pointer &&
                last.press == BrowserInput.Press.MOVE && next.press == BrowserInput.Press.MOVE -> next
            last is BrowserInput.Wheel && next is BrowserInput.Wheel ->
                BrowserInput.Wheel(last.x + next.x, last.y + next.y)
            last is BrowserInput.Text && next is BrowserInput.Text && last.text.length + next.text.length <= TEXT_PIECE ->
                BrowserInput.Text(last.text + next.text)
            else -> return queue + next
        }
        return queue.dropLast(1) + merged
    }

    /** What goes into the next request, and what is left after it. */
    fun batch(queue: List<BrowserInput>): Pair<List<BrowserInput>, List<BrowserInput>> =
        queue.take(BATCH) to queue.drop(BATCH)

    fun tap(x: Float, y: Float): List<BrowserInput> =
        BrowserInput.Press.entries.map { BrowserInput.Pointer(it, x, y) }

    /** Enough for any form. A whole document in the clipboard was not meant for one. */
    const val LONGEST_PASTE = 20_000

    /** Long texts in pieces, never through the middle of an emoji. */
    fun paste(raw: String): List<BrowserInput> {
        val text = raw.replace("\r\n", "\n").replace('\r', '\n').trimEnd('\n')
        val pieces = ArrayList<BrowserInput>()
        var start = 0
        while (start < text.length) {
            var end = minOf(start + TEXT_PIECE, text.length)
            if (end < text.length && text[end - 1].isHighSurrogate()) end--
            pieces += BrowserInput.Text(text.substring(start, end))
            start = end
        }
        return pieces
    }

    /** The keys that turn what the page has into what the keyboard shows now. */
    fun retype(before: String, after: String): List<BrowserInput> {
        val old = before.codePoints().toArray()
        val new = after.codePoints().toArray()
        var same = 0
        while (same < old.size && same < new.size && old[same] == new[same]) same++
        val added = String(new, same, new.size - same)
        return List(old.size - same) { BrowserInput.Key(BACKSPACE) } +
            if (added.isEmpty()) emptyList() else listOf(BrowserInput.Text(added))
    }

    fun toJson(inputs: List<BrowserInput>): JSONArray = JSONArray().apply {
        for (input in inputs) put(
            when (input) {
                is BrowserInput.Pointer -> JSONObject()
                    .put("type", "mouse")
                    .put("event", input.press.wire)
                    .put("x", input.x.toDouble().coerceIn(0.0, 1.0))
                    .put("y", input.y.toDouble().coerceIn(0.0, 1.0))
                    .apply { if (input.press != BrowserInput.Press.MOVE) put("button", "left") }
                is BrowserInput.Wheel -> JSONObject().put("type", "wheel").put("deltaX", input.x).put("deltaY", input.y)
                is BrowserInput.Text -> JSONObject().put("type", "text").put("text", input.text)
                is BrowserInput.Key -> JSONObject().put("type", "key").put("key", input.name)
            },
        )
    }
}

/** Where the picture of a page lies in its frame while it is zoomed and moved. */
data class PageView(
    val width: Float,
    val height: Float,
    val pageWidth: Int,
    val pageHeight: Int,
    val zoom: Float = 1f,
    val panX: Float = 0f,
    val panY: Float = 0f,
) {
    private val usable get() = width > 0 && height > 0 && pageWidth > 0 && pageHeight > 0

    /** Screen pixels for one pixel of the page. */
    val scale: Float get() = if (usable) minOf(width / pageWidth, height / pageHeight) * zoom else 1f

    private val roomX get() = ((pageWidth * scale - width) / 2).coerceAtLeast(0f)
    private val roomY get() = ((pageHeight * scale - height) / 2).coerceAtLeast(0f)

    /** The place on the page as fractions, or null next to the picture. */
    fun at(x: Float, y: Float): Pair<Float, Float>? {
        if (!usable) return null
        val shownWidth = pageWidth * scale
        val shownHeight = pageHeight * scale
        val px = (x - (width - shownWidth) / 2 - panX) / shownWidth
        val py = (y - (height - shownHeight) / 2 - panY) / shownHeight
        return if (px in 0f..1f && py in 0f..1f) px to py else null
    }

    /** Moves the picture as far as it goes. The rest of the way is for the page to scroll. */
    fun pan(dx: Float, dy: Float): Triple<PageView, Float, Float> {
        val x = (panX + dx).coerceIn(-roomX, roomX)
        val y = (panY + dy).coerceIn(-roomY, roomY)
        return Triple(copy(panX = x, panY = y), dx - (x - panX), dy - (y - panY))
    }

    /** Zooms around a point between the fingers, which stays where it is. */
    fun zoomBy(factor: Float, x: Float, y: Float): PageView {
        val next = (zoom * factor).coerceIn(1f, MAX_ZOOM)
        val change = next / zoom
        val fromX = x - width / 2
        val fromY = y - height / 2
        return copy(zoom = next, panX = 0f, panY = 0f)
            .pan(fromX - (fromX - panX) * change, fromY - (fromY - panY) * change).first
    }

    fun resized(width: Float, height: Float, pageWidth: Int, pageHeight: Int): PageView =
        copy(width = width, height = height, pageWidth = pageWidth, pageHeight = pageHeight).pan(0f, 0f).first

    private companion object {
        const val MAX_ZOOM = 6f
    }
}
