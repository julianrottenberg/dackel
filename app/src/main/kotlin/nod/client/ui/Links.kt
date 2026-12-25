package nod.client.ui

import android.content.Context
import android.content.Intent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import nod.client.R
import nod.client.logic.ClipboardText
import nod.client.logic.ContactLogic
import nod.client.logic.LinkLogic
import nod.client.logic.OwnPages
import nod.client.markdown.LONGEST_SIGN_IN
import nod.client.markdown.artifactTarget
import nod.client.markdown.safeLinkTarget
import nod.client.ui.components.MainButton
import nod.client.ui.components.QuietButton

/** Asks before a link leaves the app. */
internal val LocalLinkAsker = staticCompositionLocalOf<(String) -> Unit> { {} }

/**
 * Every link that leaves the app shows its whole address first, because the words on it are
 * Nod's and may say something else (CON-2). One sheet for all of them.
 */
@Composable
internal fun LinkHost(controller: NodController? = null, content: @Composable () -> Unit) {
    var asked by remember { mutableStateOf<String?>(null) }
    val ask = remember { { url: String -> asked = url } }
    CompositionLocalProvider(LocalLinkAsker provides ask, content = content)
    asked?.let { url ->
        if (ContactLogic.isContact(url)) ContactSheet(url) { asked = null } else LinkSheet(url, controller) { asked = null }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun LinkSheet(url: String, controller: NodController?, onClose: () -> Unit) {
    val context = LocalContext.current
    val colors = MaterialTheme.colorScheme
    val file = artifactTarget(url)
    val page = if (file == null) controller?.ownPage(url) ?: OwnPages.at(url) else null
    val computerOnly = page != null && !OwnPages.hasScreen(page.page)
    val facts = LinkLogic.factsOf(url)
    val openable = !computerOnly && when {
        page != null || file != null -> controller != null
        else -> safeLinkTarget(url, LONGEST_SIGN_IN) != null
    }
    ModalBottomSheet(onDismissRequest = onClose, containerColor = colors.surfaceContainerLow) {
        Column(
            modifier = Modifier.padding(start = 24.dp, end = 24.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = stringResource(
                    when {
                        file != null -> R.string.link_to_file
                        page != null -> R.string.link_to_page
                        facts.ownNetwork -> R.string.link_own_network
                        else -> R.string.link_title
                    },
                ),
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.semantics { heading() },
            )
            Text(
                text = addressText(url, facts.host),
                style = MaterialTheme.typography.bodyLarge,
                color = colors.onSurfaceVariant,
                modifier = Modifier.fillMaxWidth().heightIn(max = 260.dp).verticalScroll(rememberScrollState()),
            )
            if (file == null && page == null && !facts.encrypted) {
                Text(stringResource(R.string.link_not_encrypted), style = MaterialTheme.typography.labelLarge, color = colors.error)
            }
            if (computerOnly) {
                Text(stringResource(R.string.own_page_computer_only), style = MaterialTheme.typography.bodyMedium)
            }
            if (openable && page == null && file == null) {
                Text(stringResource(R.string.link_in_browser), style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                if (openable) {
                    MainButton(stringResource(R.string.open), onClick = {
                        onClose()
                        if (controller?.openOwnLink(url) != true && page == null) openInBrowser(context, url)
                    })
                }
                QuietButton(stringResource(R.string.link_copy), onClick = {
                    onClose()
                    copySensitiveText(context, "link", url)
                })
            }
        }
    }
}

/** A mail address or a phone number. The other app opens with it filled in, and sends or calls only on a tap there. */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun ContactSheet(url: String, onClose: () -> Unit) {
    val context = LocalContext.current
    val mail = ContactLogic.mailLink(url)
    val number = ContactLogic.phoneLink(url)
    var missing by remember(url) { mutableStateOf(false) }
    val go = { intent: Intent -> if (start(context, intent)) onClose() else missing = true }
    ModalBottomSheet(onDismissRequest = onClose, containerColor = MaterialTheme.colorScheme.surfaceContainerLow) {
        Column(
            modifier = Modifier.verticalScroll(rememberScrollState()).padding(start = 24.dp, end = 24.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = stringResource(if (mail != null) R.string.contact_mail else R.string.contact_phone),
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.semantics { heading() },
            )
            Text(mail?.to ?: number.orEmpty(), style = MaterialTheme.typography.bodyLarge)
            for ((name, value) in mail?.fields.orEmpty()) {
                val label = when (name) {
                    "cc" -> R.string.draft_cc
                    "bcc" -> R.string.contact_bcc
                    "subject" -> R.string.contact_subject
                    else -> R.string.contact_body
                }
                Fact(stringResource(label), ClipboardText.mark(value))
            }
            if (missing) Text(stringResource(R.string.no_app_for_this), color = MaterialTheme.colorScheme.error)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                if (mail != null) {
                    val plain = mail.fields.isEmpty()
                    MainButton(
                        text = stringResource(if (plain) R.string.contact_write else R.string.contact_address_only),
                        onClick = { go(mailIntent(ContactLogic.mailUri(mail, withFields = false))) },
                    )
                    if (!plain) {
                        QuietButton(
                            text = stringResource(R.string.contact_with_fields),
                            onClick = { go(mailIntent(ContactLogic.mailUri(mail, withFields = true))) },
                        )
                    }
                } else if (number != null) {
                    MainButton(stringResource(R.string.contact_call), onClick = { go(dialIntent(number)) })
                }
                QuietButton(stringResource(R.string.contact_copy), onClick = {
                    onClose()
                    copySensitiveText(context, "contact", mail?.to ?: number.orEmpty())
                })
            }
        }
    }
}

/** The address with its host in bold: the host decides where a link goes. */
@Composable
private fun addressText(url: String, host: String) = buildAnnotatedString {
    val shown = ClipboardText.mark(url)
    append(shown)
    val start = shown.indexOf(host, ignoreCase = true)
    if (host.isNotEmpty() && start >= 0) {
        addStyle(
            SpanStyle(fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onSurface),
            start,
            start + host.length,
        )
    }
}

private fun openInBrowser(context: Context, url: String) {
    val safe = safeLinkTarget(url, LONGEST_SIGN_IN) ?: return
    runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, safe.toUri())) }
}
