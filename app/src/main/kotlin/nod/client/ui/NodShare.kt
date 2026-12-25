package nod.client.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.launch
import nod.client.R
import nod.client.data.ShareStaging
import nod.client.logic.PendingShare
import nod.client.logic.ShareLogic
import nod.client.logic.SharedItems

/**
 * The share page (APP-3). Picking a chat puts the text and the files into that chat's message field.
 * The owner sends from there; nothing is sent from this page.
 */
class NodShare(private val controller: NodController) {
    var items by mutableStateOf<SharedItems?>(null)
        private set

    /** The shared text, as the owner edits it on the page. */
    var text by mutableStateOf("")

    fun show(shared: SharedItems) {
        if (items?.id != shared.id) {
            items = shared
            text = shared.text
        }
        controller.open(Route.Share)
    }

    /** The share whose chat is picked while its draft is still being read, so a second tap does nothing. */
    private var placing: String? = null

    /** Puts everything into the chat's message field and opens that chat. */
    fun into(botId: String?) {
        val shared = items ?: return
        if (placing == shared.id) return
        placing = shared.id
        controller.viewModelScope.launch {
            controller.readDraft(botId)
            if (placing == shared.id) placing = null
            // The owner may have cancelled meanwhile. From here on nothing waits.
            if (items?.id != shared.id) return@launch
            controller.addToComposer(botId, ShareLogic.quote(text, controller.text(R.string.shared_text_header)))
            for (file in shared.files) controller.uploadStaged(botId, file)
            end(shared, deleteFiles = false)
            controller.openChatFromOutside(botId)
        }
    }

    /** Back on the page cancels too. */
    fun cancel() = controller.back()

    /** The page is gone without a chat picked, by Back or by another way out: the share ends and its copies go. */
    internal fun left() {
        val shared = items ?: return
        end(shared, deleteFiles = true)
    }

    /** A share the app cannot take, such as one before the set-up. */
    fun drop(shared: SharedItems) = end(shared, deleteFiles = true)

    private fun end(shared: SharedItems, deleteFiles: Boolean) {
        PendingShare.done(shared.id)
        items = null
        text = ""
        if (deleteFiles) controller.ioScope.launch { ShareStaging.delete(shared.files.map { it.sealed.path }) }
    }
}
