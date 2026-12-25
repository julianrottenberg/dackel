package nod.client.ui

import android.content.ClipboardManager
import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.autofill.ContentDataType
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDataType
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import nod.client.R
import nod.client.logic.BrowserInput
import nod.client.logic.BrowserInputs
import nod.client.logic.FaceMood
import nod.client.logic.PageView
import nod.client.ui.components.BarIcon
import nod.client.ui.components.EmptyPage
import nod.client.ui.components.MainButton
import nod.client.ui.components.PageBar
import nod.client.ui.components.Pill
import nod.client.ui.components.QuietButton
import nod.client.ui.theme.tones
import kotlin.math.roundToInt

/** Nod's browser: watching it, and using it when Nod needs a person for a login or a check. */
@Composable
internal fun BrowserScreen(controller: NodController, askId: String? = null) {
    val browser = controller.browser
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(Unit) {
        browser.reset(askId)
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) { browser.follow() }
    }
    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        contentWindowInsets = WindowInsets(0),
        topBar = { PageBar(stringResource(R.string.browser_title), stringResource(R.string.back), controller::back) },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding).imePadding().navigationBarsPadding()) {
            when {
                browser.returned -> Returned(controller)
                browser.lost -> Lost(browser)
                browser.turnId != null -> InControl(browser)
                browser.picture != null -> Watching(browser)
                browser.passwordHidden -> EmptyPage(
                    FaceMood.ASLEEP,
                    stringResource(R.string.browser_password_hidden_title),
                    stringResource(R.string.browser_password_hidden_text),
                )
                browser.error != null -> EmptyPage(FaceMood.FAILED, stringResource(R.string.browser_not_shown), browser.error.orEmpty())
                browser.state == null && !controller.sampleMode -> Opening()
                else -> EmptyPage(FaceMood.ASLEEP, stringResource(R.string.browser_inactive), stringResource(R.string.browser_handoff_closed))
            }
        }
    }
}

@Composable
private fun Opening() {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
}

@Composable
private fun Returned(controller: NodController) {
    val browser = controller.browser
    EmptyPage(FaceMood.WORKING, stringResource(R.string.browser_returned_title), stringResource(R.string.browser_session_ended)) {
        val host = browser.savableLogin
        when {
            host == null -> Unit
            browser.saved -> Text(stringResource(R.string.browser_login_saved), style = MaterialTheme.typography.bodyMedium)
            else -> MainButton(
                text = stringResource(R.string.browser_save_login_for, host),
                onClick = browser::saveLogin,
                busy = browser.busy,
            )
        }
        browser.error?.let { Problem(it) }
        QuietButton(stringResource(R.string.back_to_chat), onClick = controller::back)
    }
}

@Composable
private fun Lost(browser: NodBrowser) {
    EmptyPage(
        mood = FaceMood.FAILED,
        title = stringResource(R.string.browser_lost),
        text = listOfNotNull(browser.error, stringResource(R.string.browser_lost_text)).joinToString(" "),
    ) { MainButton(stringResource(R.string.browser_reconnect), onClick = browser::reconnect) }
}

@Composable
private fun StatusRow(title: String, word: String, yours: Boolean, wrap: Boolean = false) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(start = 18.dp, end = 14.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.labelLarge,
            maxLines = if (wrap) Int.MAX_VALUE else 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        if (yours) {
            Pill(word, MaterialTheme.colorScheme.primary, MaterialTheme.colorScheme.onPrimary)
        } else {
            Pill(word, MaterialTheme.tones.nod, MaterialTheme.tones.nodInk)
        }
    }
}

@Composable
private fun ColumnScope.Watching(browser: NodBrowser) {
    StatusRow(
        title = browser.state?.title?.ifBlank { null } ?: stringResource(R.string.browser_title),
        word = stringResource(R.string.browser_watching),
        yours = false,
    )
    browser.picture?.let { Page(it, Modifier.weight(1f), onTap = null, onScroll = null) }
    browser.error?.let { Problem(it, Modifier.padding(start = 18.dp, end = 18.dp, top = 8.dp)) }
    Text(
        text = stringResource(R.string.browser_watching_text),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(18.dp),
    )
}

@Composable
private fun ColumnScope.InControl(browser: NodBrowser) {
    val keyboard = LocalSoftwareKeyboardController.current
    val context = LocalContext.current
    val focus = remember { FocusRequester() }
    val typing = remember { TypingState() }
    val usable = browser.live && !browser.busy
    val typable = usable && browser.siteKnown
    LaunchedEffect(browser.lostInputs) { typing.forget() }
    fun showKeyboard() {
        if (!browser.siteKnown) return
        runCatching { focus.requestFocus() }
        keyboard?.show()
    }
    StatusRow(
        title = if (browser.siteKnown) browser.site.removePrefix("https://") else stringResource(R.string.browser_site_unknown),
        wrap = true,
        word = stringResource(if (browser.live) R.string.browser_yours else R.string.browser_opening),
        yours = browser.live,
    )
    Box(Modifier.weight(1f)) {
        val picture = browser.picture
        if (picture == null) {
            Opening()
        } else {
            Page(
                picture = picture,
                modifier = Modifier.fillMaxSize(),
                onTap = { x, y ->
                    typing.forget()
                    browser.send(BrowserInputs.tap(x, y))
                    showKeyboard()
                },
                onScroll = { x, y, dx, dy ->
                    browser.send(listOf(BrowserInput.Pointer(BrowserInput.Press.MOVE, x, y), BrowserInput.Wheel(dx, dy)))
                },
            )
        }
        Keys(typing, focus, onInput = { if (browser.siteKnown) browser.send(it) })
    }
    browser.error?.let { Problem(it, Modifier.padding(horizontal = 18.dp)) }
    if (browser.error != null && browser.lostInputs > 0) Problem(stringResource(R.string.browser_lost_input), Modifier.padding(horizontal = 18.dp))
    Row(
        modifier = Modifier.fillMaxWidth().padding(start = 6.dp, end = 14.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        BarIcon(R.drawable.ic_arrow_back, stringResource(R.string.browser_back), { browser.navigate("back") }, enabled = usable)
        BarIcon(R.drawable.ic_refresh, stringResource(R.string.browser_reload), { browser.navigate("reload") }, enabled = usable)
        BarIcon(R.drawable.ic_keyboard, stringResource(R.string.browser_keyboard), ::showKeyboard, enabled = typable)
        BarIcon(
            icon = R.drawable.ic_paste,
            label = stringResource(R.string.browser_paste),
            onClick = {
                val clip = context.getSystemService(ClipboardManager::class.java)?.primaryClip
                val text = clip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.text?.toString().orEmpty()
                typing.forget()
                browser.send(BrowserInputs.paste(text.take(BrowserInputs.LONGEST_PASTE)))
            },
            enabled = typable,
        )
        Box(Modifier.weight(1f), contentAlignment = Alignment.CenterEnd) {
            MainButton(stringResource(R.string.browser_give_back), onClick = browser::giveBack, busy = browser.busy)
        }
    }
}

@Composable
private fun Problem(text: String, modifier: Modifier = Modifier) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error, modifier = modifier.padding(vertical = 6.dp))
}

/** What the keyboard wrote since the last tap. A marker in front makes backspace visible. */
private class TypingState {
    var value by mutableStateOf(start())

    fun forget() {
        value = start()
    }

    fun typed(): String = value.text.removePrefix(MARK)

    companion object {
        const val MARK = "\u200B"
        fun start() = TextFieldValue(MARK, TextRange(1))
    }
}

/**
 * The keyboard writes into this invisible field, and every change goes on to the page at
 * once. The password type keeps the words out of the keyboard's memory.
 */
@Composable
private fun Keys(typing: TypingState, focus: FocusRequester, onInput: (List<BrowserInput>) -> Unit) {
    val label = stringResource(R.string.browser_keyboard)
    BasicTextField(
        value = typing.value,
        onValueChange = { next ->
            if (!next.text.startsWith(TypingState.MARK)) {
                // Everything is gone, the marker too: one more step back than there was text.
                onInput(List(typing.typed().codePointCount(0, typing.typed().length) + 1) { BrowserInput.Key(BrowserInputs.BACKSPACE) })
                typing.forget()
            } else {
                onInput(BrowserInputs.retype(typing.typed(), next.text.removePrefix(TypingState.MARK)))
                typing.value = next.copy(selection = TextRange(next.text.length))
            }
        },
        singleLine = true,
        // Screen readers and other services get dots, never the letters.
        visualTransformation = PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(
            capitalization = KeyboardCapitalization.None,
            autoCorrectEnabled = false,
            keyboardType = KeyboardType.Password,
            imeAction = ImeAction.Go,
        ),
        keyboardActions = KeyboardActions(onGo = {
            onInput(listOf(BrowserInput.Key(BrowserInputs.ENTER)))
            typing.forget()
        }),
        modifier = Modifier
            .size(1.dp)
            .alpha(0f)
            .focusRequester(focus)
            .semantics {
                contentDescription = label
                contentDataType = ContentDataType.None
            },
    )
}

/**
 * The page. One finger taps and scrolls, two fingers zoom. A zoomed page moves first, and
 * scrolls once its edge is reached.
 */
@Composable
private fun Page(
    picture: Bitmap,
    modifier: Modifier,
    onTap: ((Float, Float) -> Unit)?,
    onScroll: ((Float, Float, Int, Int) -> Unit)?,
) {
    var size by remember { mutableStateOf(IntSize.Zero) }
    var view by remember { mutableStateOf(PageView(0f, 0f, 0, 0)) }
    LaunchedEffect(size, picture.width, picture.height) {
        view = view.resized(size.width.toFloat(), size.height.toFloat(), picture.width, picture.height)
    }
    val tap by rememberUpdatedState(onTap)
    val scroll by rememberUpdatedState(onScroll)
    val description = stringResource(R.string.browser_screen_desc)
    Box(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp)
            .clip(MaterialTheme.shapes.medium)
            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
            .clipToBounds()
            .onSizeChanged { size = it }
            .semantics { contentDescription = description }
            .pointerInput(Unit) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    var last = down.position
                    var left = Offset.Zero
                    var moved = false
                    var zoomed = false
                    while (true) {
                        val event = awaitPointerEvent()
                        val fingers = event.changes.filter { it.pressed }
                        if (fingers.isEmpty()) break
                        if (fingers.size > 1) {
                            zoomed = true
                            val center = event.calculateCentroid()
                            val way = event.calculatePan()
                            view = view.zoomBy(event.calculateZoom(), center.x, center.y).pan(way.x, way.y).first
                        } else if (!zoomed) {
                            val at = fingers.first().position
                            if (!moved && (at - down.position).getDistance() > viewConfiguration.touchSlop) {
                                moved = true
                                last = at
                            }
                            if (moved) {
                                val (next, restX, restY) = view.pan(at.x - last.x, at.y - last.y)
                                view = next
                                last = at
                                val way = left - Offset(restX, restY) / next.scale
                                val step = Offset(way.x.roundToInt().toFloat(), way.y.roundToInt().toFloat())
                                left = way - step
                                val place = next.at(at.x, at.y)
                                if (place != null && step != Offset.Zero) {
                                    scroll?.invoke(place.first, place.second, step.x.toInt(), step.y.toInt())
                                }
                            }
                        }
                        if (moved || zoomed) event.changes.forEach { it.consume() }
                    }
                    if (!moved && !zoomed) view.at(down.position.x, down.position.y)?.let { tap?.invoke(it.first, it.second) }
                }
            },
    ) {
        Image(
            bitmap = remember(picture) { picture.asImageBitmap() },
            contentDescription = null,
            contentScale = ContentScale.Fit,
            modifier = Modifier.fillMaxSize().graphicsLayer {
                scaleX = view.zoom
                scaleY = view.zoom
                translationX = view.panX
                translationY = view.panY
            },
        )
    }
}
