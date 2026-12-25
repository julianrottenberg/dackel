package nod.client.logic

import java.time.chrono.IsoChronology
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeFormatterBuilder
import java.time.format.FormatStyle
import java.util.Locale

/**
 * How a time of day is written. [twentyFour] is the phone's own 12 or 24 hour setting, which wins over
 * what the language would do. Where both agree, or with null, the language's own way stays.
 */
fun timeFormat(locale: Locale, twentyFour: Boolean?, seconds: Boolean = false): DateTimeFormatter {
    val style = if (seconds) FormatStyle.MEDIUM else FormatStyle.SHORT
    val pattern = DateTimeFormatterBuilder.getLocalizedDateTimePattern(null, style, IsoChronology.INSTANCE, locale)
    if (twentyFour == null || twentyFour == ('H' in pattern || 'k' in pattern)) {
        return DateTimeFormatter.ofLocalizedTime(style).withLocale(locale)
    }
    val wished = if (twentyFour) "HH:mm" else "h:mm"
    val rest = if (seconds) ":ss" else ""
    return DateTimeFormatter.ofPattern(wished + rest + if (twentyFour) "" else " a", locale)
}
