package nod.client

import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import androidx.activity.compose.setContent
import androidx.annotation.StringRes
import androidx.annotation.VisibleForTesting
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import nod.client.data.AttachmentFiles
import nod.client.data.ProviderDeadline
import nod.client.data.SettingsStore
import nod.client.data.ShareStaging
import nod.client.data.VoiceFile
import nod.client.logic.PendingShare
import nod.client.logic.QuickReplyLogic
import nod.client.logic.ShareLogic
import nod.client.logic.ShareRate
import nod.client.logic.SharedItems
import nod.client.logic.StagedFile
import nod.client.ui.SecureActivity
import nod.client.ui.theme.NodTheme
import java.util.UUID

/**
 * Takes what another app shares (APP-3). It copies the files into the cache, hands them to the app
 * in process memory and opens it. Nothing is sent from here.
 */
class ShareActivity : SecureActivity() {
    private val deadline = ProviderDeadline(itemMs)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val incoming = intent ?: Intent()
        // What came in is read once, here, and never again.
        intent = Intent()
        if (savedInstanceState != null) {
            finish()
            return
        }
        val action = incoming.action
        if (action != Intent.ACTION_SEND && action != Intent.ACTION_SEND_MULTIPLE && action != Intent.ACTION_PROCESS_TEXT) return refuse(null)
        if (!ShareLogic.acceptsType(incoming.type, whole = true)) return refuse(R.string.share_nothing)
        if (PendingShare.busy()) {
            Toast.makeText(this, R.string.share_busy, Toast.LENGTH_LONG).show()
            PendingShare.remind()
            openApp()
            return
        }
        val sender = launchedFromPackage
        if (!rate.allow(sender, System.currentTimeMillis())) return refuse(R.string.share_too_many)
        setContent { Preparing() }
        lifecycleScope.launch { take(incoming, sender) }
    }

    private suspend fun take(incoming: Intent, sender: String?) {
        var staged: SharedItems? = null
        var handedOver = false
        try {
            withContext(Dispatchers.IO) { if (isSetUp()) staged = stage(incoming, sender) }
            val ready = staged
            when {
                ready == null -> refuse(R.string.not_configured)
                ready.text.isEmpty() && ready.files.isEmpty() -> refuse(if (ready.codeDropped) R.string.share_code else R.string.share_nothing)
                !PendingShare.offer(ready) -> refuse(R.string.share_busy)
                else -> {
                    handedOver = true
                    openApp()
                }
            }
        } finally {
            // Also when the owner left while the files were still being copied.
            val files = staged?.files.orEmpty()
            if (!handedOver && files.isNotEmpty()) {
                withContext(NonCancellable + Dispatchers.IO) { ShareStaging.delete(files.map { it.sealed.path }) }
            }
        }
    }

    private fun isSetUp(): Boolean =
        allowWithoutSetup || runCatching { SettingsStore(this).load() }.getOrNull()?.isValid() == true

    /** The owner left. A copy that is still going on stops. */
    override fun onDestroy() {
        deadline.stop()
        super.onDestroy()
    }

    /** A second share while this one is being copied. It is not read. */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(Intent())
        Toast.makeText(this, R.string.share_busy, Toast.LENGTH_LONG).show()
    }

    private fun refuse(@StringRes words: Int?) {
        if (words != null) Toast.makeText(this, words, Toast.LENGTH_LONG).show()
        finish()
    }

    private fun openApp() {
        startActivity(
            Intent.makeMainActivity(ComponentName(this, MainActivity::class.java))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
        )
        finish()
    }

    /** Reads only EXTRA_TEXT, EXTRA_SUBJECT and EXTRA_STREAM, or for marked text only that text, within the limits of APP-3. */
    private fun stage(incoming: Intent, sender: String?): SharedItems {
        val marked = incoming.action == Intent.ACTION_PROCESS_TEXT
        val raw = if (marked) markedText(incoming) else ShareLogic.joinText(
            runCatching { incoming.getStringExtra(Intent.EXTRA_SUBJECT) }.getOrNull(),
            sharedText(incoming),
        )
        val code = raw.isNotEmpty() && QuickReplyLogic.carriesCardData(raw)
        val text = if (code) "" else raw.take(ShareLogic.MAX_TEXT)
        val streams = if (marked) emptyList() else streams(incoming)
        val own = ownAuthorities()
        val files = ArrayList<StagedFile>()
        var leftOut = (streams.size - ShareLogic.MAX_ITEMS).coerceAtLeast(0)
        var total = 0L
        ShareStaging.staging = true
        try {
            for (uri in streams.take(ShareLogic.MAX_ITEMS)) {
                val room = minOf(ShareLogic.MAX_ITEM_BYTES, ShareLogic.MAX_TOTAL_BYTES - total)
                if (!ShareLogic.acceptsAddress(uri.scheme, uri.authority, own, packageName) || room <= 0) {
                    leftOut++
                    continue
                }
                var sealed: VoiceFile? = null
                val copied = deadline.read(discard = { AttachmentFiles.delete(it.file) }) { signal ->
                    require(ShareLogic.acceptsType(contentResolver.getType(uri))) { "Not a type Nod takes" }
                    AttachmentFiles.copyToCache(this, uri, ShareStaging.dir(this), room, signal) { file ->
                        VoiceFile(file).also { sealed = it }.create()
                    }
                }
                val kept = sealed
                if (copied == null || kept == null) {
                    leftOut++
                    continue
                }
                total += copied.size
                files += StagedFile(kept, copied.name, copied.mimeType, copied.size)
            }
        } finally {
            ShareStaging.staging = false
        }
        return SharedItems(
            id = UUID.randomUUID().toString(),
            from = appName(sender),
            text = text,
            files = files,
            leftOut = leftOut,
            textCut = raw.length > ShareLogic.MAX_TEXT && !code,
            codeDropped = code,
            fromPackage = sender,
        )
    }

    /** What the owner marked in another app before choosing "Ask Nod". */
    private fun markedText(incoming: Intent): String =
        runCatching { incoming.getCharSequenceExtra(Intent.EXTRA_PROCESS_TEXT)?.toString()?.trim() }.getOrNull().orEmpty()

    private fun sharedText(incoming: Intent): String? = runCatching {
        incoming.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString()
            ?: incoming.getCharSequenceArrayListExtra(Intent.EXTRA_TEXT)?.joinToString("\n\n")
    }.getOrNull()

    private fun streams(incoming: Intent): List<Uri> = runCatching {
        if (incoming.action == Intent.ACTION_SEND_MULTIPLE) {
            incoming.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java).orEmpty().filterNotNull()
        } else {
            listOfNotNull(incoming.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java))
        }
    }.getOrDefault(emptyList())

    private fun ownAuthorities(): Set<String> = runCatching {
        packageManager.getPackageInfo(packageName, PackageManager.PackageInfoFlags.of(PackageManager.GET_PROVIDERS.toLong()))
            .providers.orEmpty()
            .flatMap { it.authority.orEmpty().split(';') }
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .toSet()
    }.getOrDefault(emptySet())

    /** Only Android's own word for who shared counts. What the sender says about itself is not shown. */
    private fun appName(sender: String?): String? = sender?.let {
        val label = runCatching {
            packageManager.getApplicationLabel(packageManager.getApplicationInfo(it, PackageManager.ApplicationInfoFlags.of(0))).toString()
        }.getOrNull()
        ShareLogic.senderName(label) ?: it
    }

    companion object {
        @VisibleForTesting
        internal var rate = ShareRate()

        @VisibleForTesting
        internal var itemMs = ShareLogic.ITEM_MS

        /** Tests and the debug build's sample chats share without a set-up server. Release code never sets it. */
        @Volatile
        internal var allowWithoutSetup = false
    }
}

@androidx.compose.runtime.Composable
private fun Preparing() {
    NodTheme {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter) {
            Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainerHigh) {
                Row(
                    Modifier.size(width = 280.dp, height = 64.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterHorizontally),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                    Text(stringResource(R.string.share_preparing), style = MaterialTheme.typography.bodyMedium)
                }
            }
        }
    }
}
