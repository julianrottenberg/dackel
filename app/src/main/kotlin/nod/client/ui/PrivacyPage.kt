package nod.client.ui

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import nod.client.R
import nod.client.data.LockAfter
import nod.client.ui.components.Panel
import nod.client.ui.components.SectionLabel

/**
 * The app lock, and what leaves the phone or stays on it. A choice that protects less asks for the
 * owner first, as long as the phone has a screen lock to ask with (ACT-2).
 */
@Composable
internal fun PrivacyPage(controller: NodController) {
    val settings = controller.settings ?: return
    val check = rememberOwnerCheck()
    val lockable = check.isPossible()
    val title = stringResource(R.string.privacy_confirm)
    fun change(weaker: Boolean, apply: () -> Unit) {
        if (weaker && check.possible) check.ask(title, apply) else apply()
    }

    SectionLabel(stringResource(R.string.lock_label))
    if (!lockable) NotePanel(stringResource(R.string.lock_needs_screen_lock))
    Panel(Modifier.selectableGroup(), padding = PaddingValues(vertical = 6.dp)) {
        for (after in LockAfter.entries) {
            ChoiceRow(stringResource(lockWord(after)), lockLine(after), settings.lockAfter == after) {
                change(weaker = after > settings.lockAfter) { controller.setLockAfter(after) }
            }
        }
    }
    NotePanel(stringResource(R.string.lock_note))

    SectionLabel(stringResource(R.string.privacy_photos_label))
    Panel(padding = PaddingValues(vertical = 6.dp)) {
        SwitchRow(
            icon = R.drawable.ic_image,
            title = stringResource(R.string.photos_unchanged),
            line = stringResource(R.string.photos_unchanged_text),
            on = settings.photosUnchanged,
        ) { on -> change(weaker = on) { controller.setPhotosUnchanged(on) } }
    }

    SectionLabel(stringResource(R.string.privacy_phone_label))
    Panel(padding = PaddingValues(vertical = 6.dp)) {
        SwitchRow(
            icon = R.drawable.ic_chats,
            title = stringResource(R.string.keep_chats),
            line = stringResource(R.string.keep_chats_text),
            on = settings.keepChats,
        ) { on -> change(weaker = on) { controller.setKeepChats(on) } }
        SwitchRow(
            icon = R.drawable.ic_shield,
            title = stringResource(R.string.block_screenshots),
            line = stringResource(R.string.block_screenshots_text),
            on = settings.blockScreenshots,
        ) { on -> change(weaker = !on) { controller.setScreenshotsBlocked(on) } }
    }
}

private fun lockWord(after: LockAfter): Int = when (after) {
    LockAfter.AT_ONCE -> R.string.lock_at_once
    LockAfter.ONE_MINUTE -> R.string.lock_one_minute
    LockAfter.FIVE_MINUTES -> R.string.lock_five_minutes
    LockAfter.FIFTEEN_MINUTES -> R.string.lock_fifteen_minutes
    LockAfter.NEVER -> R.string.lock_never
}

@Composable
private fun lockLine(after: LockAfter): String =
    if (after == LockAfter.NEVER) stringResource(R.string.lock_never_text) else ""
