package nod.client.ui

import android.content.Context
import android.net.Uri
import androidx.annotation.DrawableRes
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import nod.client.R
import nod.client.logic.ArtifactBrowserLogic
import nod.client.logic.AttachmentLogic
import nod.client.logic.AttachmentLogic.FileType
import nod.client.logic.AttachmentOpen
import nod.client.model.Artifact
import nod.client.ui.components.BarIcon

@DrawableRes
internal fun fileIcon(type: FileType): Int = when (type) {
    FileType.IMAGE -> R.drawable.ic_image
    FileType.PDF -> R.drawable.ic_file_pdf
    FileType.DOCUMENT -> R.drawable.ic_file_document
    FileType.SPREADSHEET -> R.drawable.ic_file_spreadsheet
    FileType.ARCHIVE -> R.drawable.ic_file_archive
    FileType.AUDIO -> R.drawable.ic_file_audio
    FileType.VIDEO -> R.drawable.ic_file_video
    FileType.TEXT -> R.drawable.ic_file_text
    FileType.GENERIC -> R.drawable.ic_file_generic
}

@Composable
internal fun fileLabel(type: FileType): String = stringResource(
    when (type) {
        FileType.IMAGE -> R.string.attachment_file_type_image
        FileType.PDF -> R.string.attachment_file_type_pdf
        FileType.DOCUMENT -> R.string.attachment_file_type_document
        FileType.SPREADSHEET -> R.string.attachment_file_type_spreadsheet
        FileType.ARCHIVE -> R.string.attachment_file_type_archive
        FileType.AUDIO -> R.string.attachment_file_type_audio
        FileType.VIDEO -> R.string.attachment_file_type_video
        FileType.TEXT -> R.string.attachment_file_type_text
        FileType.GENERIC -> R.string.attachment_file_type_generic
    },
)

/** The coloured square with the kind of file. */
@Composable
internal fun FileBadge(type: FileType, modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .size(44.dp)
            .background(MaterialTheme.colorScheme.secondaryContainer, MaterialTheme.shapes.small),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            painter = painterResource(fileIcon(type)),
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSecondaryContainer,
            modifier = Modifier.size(24.dp),
        )
    }
}

/** A file in a chat. A tap opens its page, where it can be saved, opened or deleted. */
@Composable
internal fun FileCard(artifact: Artifact, onOpen: () -> Unit, modifier: Modifier = Modifier) {
    val type = AttachmentLogic.fileType(artifact.mimeType)
    Surface(
        onClick = onOpen,
        modifier = modifier.fillMaxWidth().heightIn(min = 64.dp),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        contentColor = MaterialTheme.colorScheme.onSurface,
    ) {
        Row(
            modifier = Modifier.padding(10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            FileBadge(type)
            Column(Modifier.weight(1f)) {
                Text(
                    text = ArtifactBrowserLogic.displayTitle(artifact),
                    style = MaterialTheme.typography.labelLarge,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = fileLine(artifact),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Icon(
                painter = painterResource(R.drawable.ic_chevron_right),
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
internal fun fileLine(artifact: Artifact): String {
    val label = fileLabel(AttachmentLogic.fileType(artifact.mimeType))
    return if (artifact.size > 0) "$label, ${AttachmentLogic.formatSize(artifact.size)}" else label
}

/** Saving a file where the owner wants it, and opening the saved copy. */
internal class FileSaver(
    val saving: Boolean,
    val saved: Uri?,
    val error: String?,
    val save: () -> Unit,
    val open: () -> Unit,
)

@Composable
internal fun rememberFileSaver(artifact: Artifact): FileSaver {
    val context = LocalContext.current
    val handovers = LocalHandovers.current
    val state = handovers.saveState(artifact.id)
    val openFailed = stringResource(R.string.attachment_open_failed)
    return FileSaver(
        saving = state.saving,
        saved = state.saved,
        error = state.error,
        save = {
            val name = artifact.name.ifBlank { ArtifactBrowserLogic.displayTitle(artifact) }
            handovers.save(artifact, AttachmentLogic.sanitizeFileName(name))
        },
        open = { state.saved?.let { if (!openFile(context, it, artifact.mimeType)) state.error = openFailed } },
    )
}

private fun openFile(context: Context, uri: Uri, mimeType: String): Boolean =
    runCatching { context.startActivity(AttachmentOpen.viewIntent(uri, mimeType)) }.isSuccess

/** A file in the composer, before it is sent. */
@Composable
internal fun UploadChip(upload: PendingUpload, onRetry: () -> Unit = {}, onRemove: () -> Unit) {
    val failed = upload.state == UploadState.FAILED
    val colors = MaterialTheme.colorScheme
    Surface(
        shape = MaterialTheme.shapes.small,
        color = if (failed) colors.errorContainer else colors.surfaceContainerHigh,
        contentColor = if (failed) colors.onErrorContainer else colors.onSurface,
    ) {
        Row(
            modifier = Modifier.padding(start = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (upload.state == UploadState.UPLOADING) {
                CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
            } else {
                val type = AttachmentLogic.fileType(upload.uploaded?.artifact?.mimeType.orEmpty())
                Icon(
                    painterResource(if (failed) R.drawable.ic_info else fileIcon(type)),
                    contentDescription = null,
                    modifier = Modifier.size(20.dp),
                )
            }
            Column(Modifier.weight(1f, fill = false)) {
                Text(
                    text = upload.name,
                    style = MaterialTheme.typography.labelMedium,
                    maxLines = 1,
                    overflow = TextOverflow.MiddleEllipsis,
                )
                val line = when (upload.state) {
                    UploadState.UPLOADING -> stringResource(R.string.attachment_uploading)
                    UploadState.FAILED -> upload.error ?: stringResource(R.string.attachment_failed)
                    UploadState.READY -> AttachmentLogic.formatSize(upload.uploaded?.artifact?.size ?: 0L)
                }
                Text(text = line, style = MaterialTheme.typography.labelSmall, maxLines = 2)
            }
            if (failed && upload.source != null) BarIcon(R.drawable.ic_refresh, stringResource(R.string.retry), onRetry)
            BarIcon(
                icon = R.drawable.ic_close,
                label = stringResource(R.string.remove_attachment),
                onClick = onRemove,
            )
        }
    }
}
