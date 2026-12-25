package nod.client.logic

import java.net.URLDecoder
import java.net.URLEncoder
import java.util.Locale

/** A mail address from a link. [fields] are what the link would fill in, in the order it names them. */
data class MailLink(val to: String, val fields: List<Pair<String, String>>)

data class GeoPlace(val latitude: Double, val longitude: Double, val label: String)

/** Mail addresses, phone numbers and places, which other apps on the phone open (CON-2). */
object ContactLogic {
    private const val MAIL = "[A-Za-z0-9][A-Za-z0-9._%+-]{0,63}@[A-Za-z0-9](?:[A-Za-z0-9.-]{0,200}[A-Za-z0-9])?\\.[A-Za-z]{2,24}"
    private val mailOnly = Regex(MAIL)
    private val mailInText = Regex("$MAIL(?![A-Za-z0-9@_-])")

    /** Only with its country code. Other groups of digits in a text can be anything. */
    private val phoneInText = Regex("\\+[1-9][0-9 ()-]{5,22}[0-9](?![0-9A-Za-z])")
    private val phoneLabel = Regex("\\b(tel|telefon|telephone|phone|mobile|mobil|handy|call|anruf|hotline)", RegexOption.IGNORE_CASE)
    private val mailFields = listOf("cc", "bcc", "subject", "body")

    fun mailAddress(text: String): String? = text.trim().takeIf { mailOnly.matches(it) && ".." !in it }

    /** Digits and what people write between them, nothing a phone would take as a command. */
    fun phoneNumber(text: String): String? {
        val number = text.trim()
        if (number.any { it !in '0'..'9' && it !in "+ -()" } || number.lastIndexOf('+') > 0) return null
        return number.takeIf { it.count(Char::isDigit) in 3..15 }
    }

    fun mailLink(raw: String): MailLink? {
        if (!raw.startsWith("mailto:", ignoreCase = true) || raw.length > LONGEST) return null
        val rest = raw.substring("mailto:".length)
        val to = decoded(rest.substringBefore('?'))?.let(::mailAddress) ?: return null
        val fields = rest.substringAfter('?', "").split('&').filter { it.isNotEmpty() }.mapNotNull { part ->
            val name = part.substringBefore('=').lowercase(Locale.ROOT).takeIf { it in mailFields } ?: return@mapNotNull null
            val value = decoded(part.substringAfter('=', "")) ?: return null
            name to value.filter { it == '\n' && name == "body" || !Character.isISOControl(it) }
        }.filter { it.second.isNotBlank() }
        return MailLink(to, fields)
    }

    fun phoneLink(raw: String): String? {
        if (!raw.startsWith("tel:", ignoreCase = true) || raw.length > 60) return null
        return decoded(raw.substring("tel:".length))?.let(::phoneNumber)
    }

    /** Whether a link names a mail address or a phone number the app can hand on. */
    fun isContact(raw: String): Boolean = mailLink(raw) != null || phoneLink(raw) != null

    /** The mail address or phone number that begins at [start], as the end of it and its link. */
    fun inText(text: String, start: Int, end: Int): Pair<Int, String>? {
        val before = text.getOrNull(start - 1)
        if (before != null && (before.isLetterOrDigit() || before in "._%+-@/:=")) return null
        val phone = text[start] == '+'
        val found = (if (phone) phoneInText else mailInText).matchAt(text, start) ?: return null
        if (found.range.last >= end) return null
        val link = if (phone) {
            if (found.value.count(Char::isDigit) !in 8..15) return null
            "tel:" + found.value
        } else {
            "mailto:" + (mailAddress(found.value) ?: return null)
        }
        return found.range.last + 1 to link
    }

    /** The link behind a fact of a card, when its value is nothing but a mail address or a phone number. */
    fun ofFact(label: String, value: String): String? {
        mailAddress(value)?.let { return "mailto:$it" }
        val number = phoneNumber(value) ?: return null
        val likely = number.startsWith("+") && number.count(Char::isDigit) >= 8 || phoneLabel.containsMatchIn(label)
        return if (likely) "tel:$number" else null
    }

    fun mailUri(link: MailLink, withFields: Boolean): String {
        val address = "mailto:" + encoded(link.to).replace("%40", "@")
        if (!withFields || link.fields.isEmpty()) return address
        return address + "?" + link.fields.joinToString("&") { (name, value) -> "$name=${encoded(value)}" }
    }

    fun phoneUri(number: String): String = "tel:" + number.filter { it.isDigit() || it == '+' }

    fun place(latitude: Double, longitude: Double, label: String): GeoPlace? =
        GeoPlace(latitude, longitude, label).takeIf { latitude in -90.0..90.0 && longitude in -180.0..180.0 }

    fun geoUri(place: GeoPlace): String {
        val at = String.format(Locale.ROOT, "%.6f,%.6f", place.latitude, place.longitude)
        val clean = ClipboardText.stripInvisible(place.label).filterNot(Character::isISOControl).trim()
        val cut = clean.take(100).let { if (it.lastOrNull()?.isHighSurrogate() == true) it.dropLast(1) else it }
        return "geo:$at?q=$at" + if (cut.isEmpty()) "" else "(${encoded(cut)})"
    }

    private fun decoded(text: String): String? = runCatching { URLDecoder.decode(text.replace("+", "%2B"), "UTF-8") }.getOrNull()

    private fun encoded(text: String): String =
        URLEncoder.encode(text, "UTF-8").replace("+", "%20").replace("(", "%28").replace(")", "%29")

    private const val LONGEST = 2_048
}
