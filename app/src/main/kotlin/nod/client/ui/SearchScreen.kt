package nod.client.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import nod.client.R
import nod.client.logic.ChatUiLogic
import nod.client.logic.FoundEverywhere
import nod.client.logic.Moments
import nod.client.logic.SearchLogic
import nod.client.ui.components.BarIcon

/** The rounded search field of the chat search and the files. */
@Composable
internal fun SearchField(
    value: String,
    hint: String,
    onChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    leading: @Composable RowScope.() -> Unit = {},
) {
    BasicTextField(
        value = value,
        onValueChange = onChange,
        singleLine = true,
        textStyle = MaterialTheme.typography.bodyLarge.copy(color = MaterialTheme.colorScheme.onSurface),
        cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        modifier = modifier.fillMaxWidth().semantics { if (value.isEmpty()) contentDescription = hint },
        decorationBox = { field ->
            Surface(
                shape = CircleShape,
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
            ) {
                Row(Modifier.heightIn(min = 52.dp), verticalAlignment = Alignment.CenterVertically) {
                    leading()
                    Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                        if (value.isEmpty()) {
                            Text(hint, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        field()
                    }
                    if (value.isNotEmpty()) {
                        BarIcon(R.drawable.ic_close, stringResource(R.string.search_clear), onClick = { onChange("") })
                    }
                }
            }
        },
    )
}

/** The sign in front of a search field that stays on its page. */
@Composable
internal fun SearchSign() =
    Icon(painterResource(R.drawable.ic_search), contentDescription = null, modifier = Modifier.padding(horizontal = 14.dp))

@Composable
internal fun SearchScreen(controller: NodController, botId: String?, everywhere: Boolean = false) {
    val query = controller.searchText
    var results by remember { mutableStateOf<FoundEverywhere?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var searching by remember { mutableStateOf(false) }
    val focus = remember { FocusRequester() }
    var opened by rememberSaveable { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        if (!opened) runCatching { focus.requestFocus() }
        opened = true
    }
    LaunchedEffect(query) {
        val wanted = query.trim()
        error = null
        // What was found for other words must not stand, and be opened, under these.
        results = null
        if (wanted.length < 2) {
            searching = false
            return@LaunchedEffect
        }
        searching = true
        // Every chat is a request of its own, so the wide search waits a little longer for the next letter.
        delay(if (everywhere) 600 else 300)
        val answer = if (everywhere) controller.searchEverywhere(wanted) else SearchLogic.merge(listOf(botId to controller.searchMessages(wanted, botId)))
        answer.fold(
            onSuccess = { results = it },
            onFailure = { error = it.message },
        )
        searching = false
    }

    Column(
        Modifier
            .fillMaxSize()
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))
            .imePadding(),
    ) {
        SearchField(
            value = query,
            hint = stringResource(if (everywhere) R.string.search_all else R.string.search_messages),
            onChange = { controller.searchText = it.take(200) },
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp).focusRequester(focus),
            leading = {
                BarIcon(
                    icon = R.drawable.ic_arrow_back,
                    label = stringResource(if (everywhere) R.string.back else R.string.back_to_chat),
                    onClick = controller::back,
                    tint = LocalContentColor.current,
                )
            },
        )
        val found = results
        when {
            error != null -> Hint(error.orEmpty())
            found == null && searching -> Box(Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) {
                CircularProgressIndicator()
            }
            found == null -> Hint(stringResource(if (everywhere) R.string.search_all_start else R.string.search_start))
            found.items.isEmpty() && found.missing == 0 -> Hint(stringResource(R.string.search_no_results))
            else -> Results(controller, found, everywhere)
        }
    }
}

@Composable
private fun Hint(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = TextAlign.Center,
        modifier = Modifier.fillMaxWidth().padding(32.dp),
    )
}

@Composable
private fun Results(controller: NodController, found: FoundEverywhere, everywhere: Boolean) {
    val words = dayWords()
    LazyColumn(contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)) {
        if (found.missing > 0) {
            item(key = "missing") {
                Text(
                    text = pluralStringResource(R.plurals.search_missing, found.missing, found.missing),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.padding(10.dp),
                )
            }
        }
        items(found.items) { (botId, message) ->
            val bot = controller.appState?.bots?.firstOrNull { it.id == botId }
            Surface(
                onClick = { controller.open(Route.Chat(botId, messageId = message.id)) },
                shape = MaterialTheme.shapes.medium,
                color = MaterialTheme.colorScheme.background,
            ) {
                Row(Modifier.fillMaxWidth().padding(10.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    if (message.isAssistant) {
                        ChatFace(controller, bot, nod.client.logic.FaceMood.IDLE, 32.dp)
                    } else {
                        Surface(shape = CircleShape, color = MaterialTheme.colorScheme.primary, contentColor = MaterialTheme.colorScheme.onPrimary) {
                            Icon(painterResource(R.drawable.ic_chats), contentDescription = null, modifier = Modifier.padding(7.dp).heightIn(max = 18.dp))
                        }
                    }
                    Column(Modifier.weight(1f)) {
                        val chat = bot?.name ?: stringResource(if (botId == null) R.string.chat_title_nod else R.string.helper_default)
                        val who = when {
                            message.isAssistant -> chat
                            everywhere -> stringResource(R.string.search_you_to, chat)
                            else -> stringResource(R.string.you)
                        }
                        Row {
                            Text(who, style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                            Text(
                                text = Moments.short(message.createdAt, words),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        val snippet = remember(message, controller.searchText) {
                            ChatUiLogic.searchSnippet(message, controller.searchText)
                        }
                        val strong = SpanStyle(fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onSurface)
                        Text(
                            text = buildAnnotatedString {
                                for (part in snippet) {
                                    if (part.match) withStyle(strong) { append(part.text) } else append(part.text)
                                }
                            },
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 3,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
}
