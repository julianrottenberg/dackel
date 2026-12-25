package nod.client.logic

import java.net.URI
import java.security.MessageDigest
import java.text.NumberFormat
import java.util.Currency
import java.util.Locale
import nod.client.model.MemoryNote
import nod.client.model.MemorySkill

/** What the app does with the address Nod gives out for a sign-in. */
sealed interface SignInStep {
    /** The app needs a key or an address first. Nod's own form for it, drawn by the app. */
    data class Form(val id: String) : SignInStep

    /** A page of the service itself. The phone's browser can open it. */
    data class Browser(val url: String) : SignInStep

    /** A page on the Nod server that works only in a browser that reaches it. */
    data class Computer(val url: String) : SignInStep

    data object Unusable : SignInStep
}

/** What the owner pasted after the service sent their browser back to Nod. */
sealed interface SignInReturn {
    data class Found(val query: String) : SignInReturn

    /** Not the address Nod's services come back to. */
    data object NotIt : SignInReturn

    /** It belongs to a sign-in that started elsewhere or earlier. */
    data object OtherSignIn : SignInReturn
}

/**
 * Signing in to an app happens in the phone's browser. The service then sends that browser to
 * the Nod server, which it often cannot reach. The code for Nod is in the address of the page
 * that did not open, so the owner can paste it here and the app hands it over.
 */
object AppSignIn {
    private const val CODE = "[A-Za-z0-9_-]{43}"
    private const val UUID = "[0-9a-fA-F]{8}(?:-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12}"
    private const val MAX_ADDRESS = 8_192
    private val form = Regex("^/apps\\?connect=($UUID)$")
    private val bridge = Regex("^/api/apps/connect/$CODE$|^/$CODE$")
    private val state = Regex("^$CODE$")

    /** A query as a browser writes it. Anything else does not go into a request. */
    private val query = Regex("^[A-Za-z0-9._~%+&=/:;,@!$'()*?-]+$")

    /** Nod knows a sign-in by the SHA-256 of its address, in hex. */
    fun hash(url: String): String =
        MessageDigest.getInstance("SHA-256").digest(url.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }

    /** [server] is the address the app uses for Nod. A path without a host is meant for it. */
    fun stepOf(url: String, server: String): SignInStep {
        val full = if (url.startsWith("/")) server.trimEnd('/') + url else url
        val uri = runCatching { URI(full) }.getOrNull() ?: return SignInStep.Unusable
        if (uri.host.isNullOrBlank() || uri.rawUserInfo != null) return SignInStep.Unusable
        val path = uri.rawPath.orEmpty() + uri.rawQuery?.let { "?$it" }.orEmpty()
        form.matchEntire(path)?.let { return SignInStep.Form(it.groupValues[1]) }
        val ownHost = uri.host.equals(runCatching { URI(server).host }.getOrNull(), ignoreCase = true)
        val facts = LinkLogic.factsOf(full)
        return when {
            bridge.matches(path) && uri.rawFragment == null && (ownHost || facts.ownNetwork) -> SignInStep.Computer(full)
            uri.scheme.equals("https", ignoreCase = true) -> SignInStep.Browser(full)
            // A service at home without encryption. A password does not go there from a phone on the road.
            uri.scheme.equals("http", ignoreCase = true) && facts.ownNetwork -> SignInStep.Computer(full)
            else -> SignInStep.Unusable
        }
    }

    /** A setup page of Nod's own web app, such as "/apps?connect=…", and which app it is for. */
    fun formIn(path: String): String? = form.matchEntire(path)?.groupValues?.get(1)

    /** [attempt] is the code this sign-in must come back with, where the app knows it. */
    fun returnOf(pasted: String, attempt: String?): SignInReturn {
        val text = pasted.trim()
        if (text.length > MAX_ADDRESS) return SignInReturn.NotIt
        val uri = runCatching { URI(text) }.getOrNull() ?: return SignInReturn.NotIt
        val raw = uri.rawQuery.orEmpty()
        val web = uri.scheme.equals("https", ignoreCase = true) || uri.scheme.equals("http", ignoreCase = true)
        if (!web || uri.rawPath != "/api/apps/callback" || !query.matches(raw)) return SignInReturn.NotIt
        val states = raw.split('&').filter { it.startsWith("state=") }.map { it.removePrefix("state=") }
        val found = states.singleOrNull()?.takeIf(state::matches) ?: return SignInReturn.NotIt
        if (attempt != null && found != attempt) return SignInReturn.OtherSignIn
        return SignInReturn.Found(raw)
    }

    /** "connected", "continued", "cancelled", "expired" or "failed", from where Nod sends the browser next. */
    fun outcomeOf(location: String): String =
        location.substringAfter('?', "").substringBefore('#').split('&')
            .firstOrNull { it.startsWith("connection=") }?.removePrefix("connection=") ?: "failed"
}

object VaultLogic {
    /** "example.com" becomes "https://example.com". Null when it is not the address of a website. */
    fun website(typed: String): String? {
        val text = typed.trim()
        val full = if (Regex("^[A-Za-z][A-Za-z0-9+.-]*://").containsMatchIn(text)) text else "https://$text"
        val uri = runCatching { URI(full) }.getOrNull() ?: return null
        val scheme = uri.scheme.orEmpty().lowercase()
        val host = uri.host.orEmpty().lowercase()
        if (scheme != "https" && scheme != "http") return null
        if (uri.rawUserInfo != null || !Regex("[^.]\\.[^.]").containsMatchIn(host)) return null
        return scheme + "://" + host + (if (uri.port >= 0) ":${uri.port}" else "")
    }

    /** The digits of a card number, or null when one of them is wrong. */
    fun cardNumber(typed: String): String? {
        if (typed.any { !it.isDigit() && !it.isWhitespace() && it != '-' }) return null
        val digits = typed.filter { it in '0'..'9' }
        if (digits.length !in 13..19) return null
        val sum = digits.reversed().mapIndexed { at, char ->
            val value = char - '0'
            if (at % 2 == 0) value else (value * 2).let { if (it > 9) it - 9 else it }
        }.sum()
        return digits.takeIf { sum % 10 == 0 }
    }

    /** "03/29" or "3/2029" as month and year. */
    fun expiry(typed: String): Pair<Int, Int>? {
        val found = Regex("^\\s*(\\d{1,2})\\s*/\\s*(\\d{2}|\\d{4})\\s*$").find(typed) ?: return null
        val month = found.groupValues[1].toInt()
        val year = found.groupValues[2].let { if (it.length == 2) 2000 + it.toInt() else it.toInt() }
        return if (month in 1..12 && year >= 2000) month to year else null
    }

    fun expiryText(month: Int, year: Int): String = "%02d/%02d".format(Locale.ROOT, month, year % 100)
}

object MemoryLogic {
    const val MAX_NOTE = 4_000
    const val MAX_SKILL = 6_000
    const val MAX_SKILL_LINE = 200

    fun matches(note: MemoryNote, query: String): Boolean = matches(note.text, query)

    fun matches(skill: MemorySkill, query: String): Boolean =
        matches(skillTitle(skill.name) + " " + skill.description, query)

    /** Every word has to be in there somewhere. */
    fun matches(text: String, query: String): Boolean =
        query.trim().split(Regex("\\s+")).all { text.contains(it, ignoreCase = true) }

    /** "weekly-report" is shown as "Weekly report". */
    fun skillTitle(name: String): String =
        name.replace('-', ' ').replace('_', ' ').replaceFirstChar { it.titlecase(Locale.ROOT) }
}

object MoneyLogic {
    /** Nod counts in US dollars, whatever the phone's language is. */
    fun text(usd: Double, locale: Locale): String {
        val format = NumberFormat.getCurrencyInstance(locale).apply {
            currency = Currency.getInstance("USD")
            val whole = usd >= 1 && usd % 1.0 == 0.0
            minimumFractionDigits = if (whole || usd == 0.0) 0 else 2
            maximumFractionDigits = if (whole) 0 else 2
        }
        val shown = if (usd > 0 && usd < 0.01) "<" + format.format(0.01) else format.format(usd)
        // Java writes "US$" in some languages. The sign alone is what Nod shows.
        return shown.replace("US$", "$")
    }

    /** "25", "25.50" or "25,50". Null for anything that is not at least one dollar. */
    fun limit(typed: String): Double? =
        typed.trim().removePrefix("$").trim().replace(',', '.').takeIf { Regex("^\\d{1,6}(\\.\\d{1,2})?$").matches(it) }
            ?.toDoubleOrNull()?.takeIf { it >= 1 }

    /** A limit as the owner would type it. */
    fun typed(usd: Double): String =
        if (usd % 1.0 == 0.0) usd.toLong().toString() else "%.2f".format(Locale.ROOT, usd)
}

object AppLogic {
    private val ownPicture = Regex("^/api/apps/[A-Za-z0-9_/-]+$")
    private val telegramToken = Regex("\\d{5,16}:[A-Za-z0-9_-]{20,}")

    /** The token in what was pasted, or the text itself when it looks like none. */
    fun botToken(pasted: String): String = telegramToken.find(pasted)?.value ?: pasted.trim()

    /** Signs come from the Nod server only. Another host would learn when the owner looks at this page. */
    fun picturePath(logo: String): String? = logo.substringBefore('?').takeIf { ownPicture.matches(it) && ".." !in it }
}
