package nod.client.ui.components

import androidx.annotation.DrawableRes
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonColors
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import nod.client.R
import nod.client.logic.FaceMood
import nod.client.ui.theme.tones

/** The space beside the content. On a wide screen it grows, so that lines stay short enough to read. */
@Composable
fun sideSpace(base: Dp): Dp {
    val width = with(LocalDensity.current) { LocalWindowInfo.current.containerSize.width.toDp() }
    return base + ((width - READABLE_WIDTH) / 2).coerceAtLeast(0.dp)
}

private val READABLE_WIDTH = 680.dp

/** An icon the owner can press. The label is for screen readers and always says what it does. */
@Composable
fun BarIcon(
    @DrawableRes icon: Int,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    tint: Color = LocalContentColor.current,
    container: Color = Color.Transparent,
) {
    IconButton(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier.size(48.dp).semantics { contentDescription = label },
    ) {
        Box(Modifier.size(36.dp).background(container, CircleShape), contentAlignment = Alignment.Center) {
            Icon(painterResource(icon), contentDescription = null, tint = if (enabled) tint else tint.copy(alpha = 0.4f))
        }
    }
}

/** The bar of a page that lies on top of another one. */
@Composable
fun PageBar(
    title: String,
    backLabel: String,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    actions: @Composable RowScope.() -> Unit = {},
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))
            .heightIn(min = 60.dp)
            .padding(horizontal = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        BarIcon(R.drawable.ic_arrow_back, backLabel, onBack)
        Text(
            text = title,
            style = MaterialTheme.typography.titleLarge,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f).padding(horizontal = 6.dp).semantics { heading() },
        )
        actions()
    }
}

/** The title of one of the four places in the bottom bar. */
@Composable
fun TabHeader(title: String, modifier: Modifier = Modifier, actions: @Composable RowScope.() -> Unit = {}) {
    val cutout = WindowInsets.safeDrawing.asPaddingValues()
    val direction = LocalLayoutDirection.current
    Row(
        modifier = modifier
            .fillMaxWidth()
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top))
            .heightIn(min = 72.dp)
            // The larger of the two, not both: the title stands above the content, which knows no cutout.
            .padding(
                start = maxOf(sideSpace(20.dp), cutout.calculateStartPadding(direction) + 8.dp),
                end = maxOf(sideSpace(8.dp), cutout.calculateEndPadding(direction)),
            ),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.headlineMedium,
            modifier = Modifier.weight(1f).semantics { heading() },
        )
        actions()
    }
}

@Composable
fun SectionLabel(text: String, modifier: Modifier = Modifier) {
    Text(
        text = text,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = modifier.padding(start = 4.dp, top = 12.dp, bottom = 6.dp).semantics { heading() },
    )
}

/** A quiet sheet for things that belong together. */
@Composable
fun Panel(
    modifier: Modifier = Modifier,
    color: Color = MaterialTheme.colorScheme.surfaceContainerLow,
    contentColor: Color = MaterialTheme.colorScheme.onSurface,
    shape: Shape = MaterialTheme.shapes.large,
    padding: PaddingValues = PaddingValues(16.dp),
    content: @Composable ColumnScope.() -> Unit,
) {
    Surface(modifier = modifier.fillMaxWidth(), shape = shape, color = color, contentColor = contentColor) {
        Column(Modifier.padding(padding), content = content)
    }
}

@Composable
fun MainButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    busy: Boolean = false,
    colors: ButtonColors = ButtonDefaults.buttonColors(),
    guard: TapGuard? = null,
) {
    val held = guard?.ready == false && enabled && !busy
    Button(
        onClick = { if (guard == null) onClick() else guard.tap(onClick) },
        enabled = enabled && !busy && !held,
        colors = if (held) {
            colors.copy(disabledContainerColor = colors.containerColor, disabledContentColor = colors.contentColor)
        } else {
            colors
        },
        contentPadding = PaddingValues(horizontal = 22.dp, vertical = 12.dp),
        modifier = modifier.heightIn(min = 50.dp),
    ) {
        if (busy) {
            CircularProgressIndicator(
                modifier = Modifier.padding(end = 10.dp).size(18.dp),
                strokeWidth = 2.dp,
                color = LocalContentColor.current,
            )
        }
        Text(text, textAlign = TextAlign.Center)
    }
}

/** A button without a background. With [flush] its text lines up with the text above it. */
@Composable
fun QuietButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    color: Color = MaterialTheme.colorScheme.primary,
    flush: Boolean = false,
    guard: TapGuard? = null,
) {
    val held = guard?.ready == false && enabled
    TextButton(
        onClick = { if (guard == null) onClick() else guard.tap(onClick) },
        enabled = enabled && !held,
        colors = if (held) {
            ButtonDefaults.textButtonColors(contentColor = color, disabledContentColor = color)
        } else {
            ButtonDefaults.textButtonColors(contentColor = color)
        },
        contentPadding = PaddingValues(horizontal = FLUSH, vertical = 8.dp),
        modifier = modifier.offset(x = if (flush) -FLUSH else 0.dp).heightIn(min = 48.dp),
    ) { Text(text, textAlign = TextAlign.Center) }
}

private val FLUSH = 12.dp

/** A page with nothing to list: why it is empty and what to do about it. */
@Composable
fun EmptyPage(
    mood: FaceMood,
    title: String,
    text: String,
    modifier: Modifier = Modifier,
    fillsPage: Boolean = true,
    face: @Composable () -> Unit = { NodFace(mood, size = 108.dp) },
    actions: @Composable ColumnScope.() -> Unit = {},
) {
    // Inside a list the list scrolls, and the block is only as tall as its words.
    val space = if (fillsPage) Modifier.fillMaxSize().verticalScroll(rememberScrollState()) else Modifier.fillMaxWidth()
    Column(
        modifier = modifier.then(space).padding(horizontal = 32.dp, vertical = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        face()
        Text(
            text = title,
            style = MaterialTheme.typography.headlineSmall,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(top = 22.dp).semantics { heading() },
        )
        if (text.isNotBlank()) {
            Text(
                text = text,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(top = 8.dp).widthIn(max = 340.dp),
            )
        }
        Column(
            modifier = Modifier.padding(top = 20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            content = actions,
        )
    }
}

/** Marks what the owner has not read yet. */
@Composable
fun NewsDot(label: String, modifier: Modifier = Modifier) {
    Box(
        modifier
            .size(11.dp)
            .background(MaterialTheme.tones.nod, CircleShape)
            .semantics { contentDescription = label },
    )
}

/** A small word with a background: "Done", "3", "Expired". */
@Composable
fun Pill(text: String, color: Color, contentColor: Color, modifier: Modifier = Modifier) {
    Surface(modifier = modifier, shape = CircleShape, color = color, contentColor = contentColor) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 9.dp, vertical = 3.dp),
        )
    }
}
