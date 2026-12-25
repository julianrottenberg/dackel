package nod.client.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.util.Locale
import kotlin.math.roundToInt
import nod.client.R
import nod.client.logic.MoneyLogic
import nod.client.logic.UsageLogic
import nod.client.model.Usage
import nod.client.ui.components.MainButton
import nod.client.ui.components.Panel
import nod.client.ui.components.QuietButton
import nod.client.ui.theme.tones

private enum class Limit { MONTH, PREPARATION }

@Composable
private fun locale(): Locale = LocalConfiguration.current.locales[0]

@Composable
internal fun money(usd: Double): String = MoneyLogic.text(usd, locale())

/** "24 December", in the order of the phone's language. */
@Composable
private fun dayOfMonth(date: LocalDate): String {
    val locale = locale()
    return remember(date, locale) {
        val pattern = android.text.format.DateFormat.getBestDateTimePattern(locale, "dMMMM")
        date.format(DateTimeFormatter.ofPattern(pattern, locale))
    }
}

/** What Nod costs this month, how far it may go, with the way to what it did for it. */
@Composable
internal fun UsageScreen(controller: NodController) {
    val setup = controller.setup
    var changing by rememberSaveable { mutableStateOf<Limit?>(null) }
    LaunchedEffect(Unit) { setup.loadUsage() }
    SetupFrame(controller, stringResource(R.string.usage_title)) { padding ->
        DeskBody(setup.usage, Modifier.padding(padding)) { usage ->
            LazyColumn(Modifier.fillMaxSize(), contentPadding = listSpace(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (usage.limitReached) item(key = "reached") { Reached(usage) { changing = Limit.MONTH } }
                item(key = "month") { Month(usage) }
                item(key = "limits") { Limits(usage) { changing = it } }
                item(key = "actions") {
                    Panel(padding = PaddingValues(vertical = 4.dp)) {
                        SettingRow(R.drawable.ic_clock, stringResource(R.string.actions_title), weekLine(usage)) {
                            controller.open(Route.Setup(SetupPage.ACTIONS))
                        }
                    }
                }
            }
        }
    }
    val usage = setup.usage.data
    if (usage != null) changing?.let { limit -> LimitDialog(setup, usage, limit) { changing = null } }
}

@Composable
private fun Reached(usage: Usage, onChange: () -> Unit) {
    val tones = MaterialTheme.tones
    Panel(color = tones.ask, contentColor = tones.onAsk) {
        Text(stringResource(R.string.usage_reached), style = MaterialTheme.typography.titleMedium)
        Text(
            text = stringResource(R.string.usage_reached_text, UsageLogic.resets(usage)?.let { dayOfMonth(it) }.orEmpty()),
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.padding(top = 4.dp, bottom = 12.dp),
        )
        MainButton(stringResource(R.string.usage_change_limit), onClick = onChange)
    }
}

@Composable
private fun Month(usage: Usage) {
    val colors = MaterialTheme.colorScheme
    val soft = colors.onSurfaceVariant
    val first = UsageLogic.firstDay(usage)
    val locale = locale()
    Panel {
        Text(
            text = first?.month?.getDisplayName(TextStyle.FULL_STANDALONE, locale).orEmpty(),
            style = MaterialTheme.typography.titleSmall,
            color = soft,
        )
        Text(money(usage.spentUsd), style = MaterialTheme.typography.displaySmall)
        if (usage.spentUsd > 0) {
            val crossing = UsageLogic.crossing(usage)
            val forecast = money(usage.forecastUsd)
            Text(
                text = if (crossing == null) {
                    stringResource(R.string.usage_forecast, forecast)
                } else {
                    stringResource(R.string.usage_forecast_limit, forecast, dayOfMonth(crossing))
                },
                style = MaterialTheme.typography.bodyMedium,
                color = if (crossing == null) soft else colors.error,
            )
            if (first != null && usage.days > 0) DayChart(usage, first)
        }
        val notes = listOfNotNull(
            if (usage.planUsd > 0) stringResource(R.string.usage_plan, money(usage.planUsd)) else null,
            if (usage.unpriced) stringResource(R.string.usage_unpriced) else null,
            if (usage.backgroundUsd > 0) stringResource(R.string.usage_background, money(usage.backgroundUsd)) else null,
        )
        for (note in notes) {
            Text(note, style = MaterialTheme.typography.bodySmall, color = soft, modifier = Modifier.padding(top = 8.dp))
        }
    }
}

/** One bar for each day of the month. A tap or a finger moved across it says what a day cost. */
@Composable
private fun DayChart(usage: Usage, first: LocalDate) {
    val colors = MaterialTheme.colorScheme
    val known = UsageLogic.daysSoFar(usage)
    var chosen by rememberSaveable(usage.monthStart) { mutableIntStateOf(known - 1) }
    val day = chosen.coerceIn(0, known - 1)
    val spent = usage.daily.getOrElse(day) { 0.0 }
    val total = usage.daily.take(day + 1).sum()
    val top = UsageLogic.topLine(usage.daily.maxOrNull() ?: 0.0)
    val line = stringResource(R.string.usage_day, dayOfMonth(first.plusDays(day.toLong())), money(spent))
    val sum = stringResource(R.string.usage_day_total, money(total))
    val label = stringResource(R.string.usage_chart)

    Row(Modifier.fillMaxWidth().padding(top = 18.dp, bottom = 10.dp), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(line, style = MaterialTheme.typography.labelLarge, modifier = Modifier.weight(1f))
        Text(sum, style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant)
    }
    val strong = colors.primary
    val pale = lerp(colors.surfaceContainerLow, colors.primary, 0.5f)
    val grid = colors.outlineVariant
    val at = { x: Float, width: Int -> (x / width * usage.days).toInt().coerceIn(0, known - 1) }
    Row {
        Canvas(
            Modifier
                .weight(1f)
                .height(132.dp)
                .semantics {
                    contentDescription = label
                    stateDescription = "$line. $sum"
                    progressBarRangeInfo = ProgressBarRangeInfo(day.toFloat(), 0f..(known - 1).coerceAtLeast(1).toFloat(), (known - 2).coerceAtLeast(0))
                    setProgress { wanted ->
                        chosen = wanted.roundToInt().coerceIn(0, known - 1)
                        true
                    }
                }
                .pointerInput(usage.days, known) { detectTapGestures { chosen = at(it.x, size.width) } }
                .pointerInput(usage.days, known) {
                    detectHorizontalDragGestures { change, _ ->
                        change.consume()
                        chosen = at(change.position.x, size.width)
                    }
                },
        ) {
            val slot = size.width / usage.days
            val bar = (slot - 2.dp.toPx()).coerceIn(1f, 24.dp.toPx())
            val hair = 1.dp.toPx()
            for (share in listOf(0f, 0.5f)) {
                val y = size.height * share + hair / 2
                drawLine(grid, Offset(0f, y), Offset(size.width, y), hair)
            }
            val round = CornerRadius(minOf(4.dp.toPx(), bar / 2))
            for (index in 0 until known) {
                val value = usage.daily.getOrElse(index) { 0.0 }
                if (value <= 0) continue
                val high = (value / top * size.height).toFloat().coerceAtLeast(2.dp.toPx())
                val left = slot * index + (slot - bar) / 2
                val shape = Path().apply {
                    addRoundRect(
                        RoundRect(
                            rect = androidx.compose.ui.geometry.Rect(Offset(left, size.height - high), Size(bar, high)),
                            topLeft = round,
                            topRight = round,
                        ),
                    )
                }
                drawPath(shape, if (index == day) strong else pale)
            }
            drawLine(grid, Offset(0f, size.height), Offset(size.width, size.height), hair)
        }
        // The top line and the one halfway, each next to its amount.
        Column(Modifier.height(132.dp).padding(start = 8.dp).clearAndSetSemantics {}) {
            for (amount in listOf(top, top / 2)) {
                Text(
                    text = money(amount),
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.onSurfaceVariant,
                    modifier = Modifier.height(66.dp),
                )
            }
        }
    }
    Row(Modifier.fillMaxWidth().padding(top = 6.dp).clearAndSetSemantics {}, horizontalArrangement = Arrangement.SpaceBetween) {
        Text(dayOfMonth(first), style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant)
        Text(
            text = dayOfMonth(first.plusDays(usage.days - 1L)),
            style = MaterialTheme.typography.labelSmall,
            color = colors.onSurfaceVariant,
        )
    }
}

@Composable
private fun Limits(usage: Usage, onChange: (Limit) -> Unit) {
    Panel(padding = PaddingValues(vertical = 4.dp)) {
        SettingRow(
            icon = R.drawable.ic_usage,
            title = stringResource(R.string.usage_limit),
            line = usage.limitUsd?.let { stringResource(R.string.usage_of, money(usage.spentUsd), money(it)) }
                ?: stringResource(R.string.usage_no_limit),
        ) { onChange(Limit.MONTH) }
        usage.preparationUsd?.let { allowance ->
            val used = stringResource(R.string.usage_of, money(usage.preparationSpentUsd), money(allowance))
            SettingRow(
                icon = R.drawable.ic_tune,
                title = stringResource(R.string.usage_preparation),
                line = if (usage.preparationReached) used + "\n" + stringResource(R.string.usage_preparation_paused) else used,
            ) { onChange(Limit.PREPARATION) }
        }
    }
}

@Composable
private fun LimitDialog(setup: NodSetup, usage: Usage, limit: Limit, onClose: () -> Unit) {
    val monthly = limit == Limit.MONTH
    val now = if (monthly) usage.limitUsd else usage.preparationUsd
    var typed by rememberSaveable { mutableStateOf(now?.let(MoneyLogic::typed).orEmpty()) }
    val wanted = MoneyLogic.limit(typed)
    val resets = UsageLogic.resets(usage)?.let { dayOfMonth(it) }.orEmpty()
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text(stringResource(if (monthly) R.string.usage_limit else R.string.usage_preparation)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(stringResource(if (monthly) R.string.usage_limit_text else R.string.usage_preparation_text, resets))
                PlainField(
                    value = typed,
                    label = stringResource(R.string.usage_dollars),
                    hint = stringResource(R.string.usage_dollars_hint),
                    problem = if (typed.isNotBlank() && wanted == null) stringResource(R.string.usage_dollars_hint) else null,
                    keyboard = KeyboardOptions(keyboardType = KeyboardType.Decimal, imeAction = ImeAction.Done),
                ) { typed = it.take(10) }
            }
        },
        confirmButton = {
            QuietButton(
                text = stringResource(R.string.save),
                enabled = wanted != null,
                onClick = {
                    onClose()
                    if (wanted != null) if (monthly) setup.setLimit(wanted) else setup.setPreparation(wanted)
                },
            )
        },
        dismissButton = {
            if (monthly && now != null) {
                QuietButton(
                    text = stringResource(R.string.usage_remove_limit),
                    onClick = {
                        onClose()
                        setup.setLimit(null)
                    },
                )
            }
            QuietButton(stringResource(R.string.cancel), onClick = onClose)
        },
    )
}
