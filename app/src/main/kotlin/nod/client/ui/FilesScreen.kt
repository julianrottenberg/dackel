package nod.client.ui

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import nod.client.R
import nod.client.logic.ArtifactBrowserLogic
import nod.client.logic.TextPreview
import nod.client.logic.ArtifactSort
import nod.client.logic.AttachmentLogic
import nod.client.logic.ConnectionState
import nod.client.logic.FaceMood
import nod.client.model.Artifact
import nod.client.ui.components.BarIcon
import nod.client.ui.components.EmptyPage
import nod.client.ui.components.MainButton
import nod.client.ui.components.PageBar
import nod.client.ui.components.Panel
import nod.client.ui.components.QuietButton
import nod.client.ui.components.SectionLabel
import nod.client.ui.components.sideSpace

private fun typeName(type: String): Int = when (type) {
    "docs" -> R.string.files_type_docs
    "slides" -> R.string.files_type_slides
    "data" -> R.string.files_type_data
    "images" -> R.string.files_type_images
    else -> R.string.files_type_files
}

private fun sortName(sort: ArtifactSort): Int = when (sort) {
    ArtifactSort.NEWEST -> R.string.files_sort_newest
    ArtifactSort.OLDEST -> R.string.files_sort_oldest
    ArtifactSort.LARGEST -> R.string.files_sort_largest
    ArtifactSort.NAME -> R.string.files_sort_name
}

/** Everything Nod made or was given. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun FilesScreen(controller: NodController) {
    val query = controller.filesText
    var type by rememberSaveable { mutableStateOf<String?>(null) }
    var sort by rememberSaveable { mutableStateOf(ArtifactSort.NEWEST) }
    var error by remember { mutableStateOf<String?>(null) }
    var loading by remember { mutableStateOf(controller.files == null) }
    var again by remember { mutableIntStateOf(0) }
    var pulled by remember { mutableStateOf(false) }
    val connected = controller.connectionState is ConnectionState.Connected

    LaunchedEffect(query, type, sort, again, connected) {
        if (!connected) {
            loading = false
            pulled = false
            return@LaunchedEffect
        }
        loading = true
        if (query.isNotBlank()) delay(300)
        controller.library.listArtifacts(query.trim().ifEmpty { null }, type, ArtifactBrowserLogic.serverSort(sort)).fold(
            onSuccess = {
                controller.files = ArtifactBrowserLogic.sortArtifacts(it, sort)
                error = null
            },
            onFailure = { error = it.message },
        )
        loading = false
        pulled = false
    }

    TabPage(controller, stringResource(R.string.files_title), actions = {
        SortMenu(sort) { sort = it }
    }) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            ConnectionBanner(controller)
            SearchField(
                value = query,
                hint = stringResource(R.string.files_search_hint),
                onChange = { controller.filesText = it.take(200) },
                modifier = Modifier.padding(horizontal = sideSpace(14.dp)),
                leading = { SearchSign() },
            )
            Row(
                modifier = Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = sideSpace(14.dp), vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                for (item in listOf<String?>(null) + ArtifactBrowserLogic.types) {
                    TypeChip(stringResource(item?.let(::typeName) ?: R.string.files_filter_all), item == type) { type = item }
                }
            }
            PullToRefreshBox(
                isRefreshing = pulled,
                onRefresh = {
                    pulled = true
                    again++
                },
                modifier = Modifier.weight(1f),
            ) { FileList(controller, loading, error, filtered = query.isNotBlank() || type != null) { again++ } }
        }
    }
}

@Composable
internal fun TypeChip(label: String, selected: Boolean, onClick: () -> Unit) {
    FilterChip(
        selected = selected,
        onClick = onClick,
        label = { Text(label) },
        shape = MaterialTheme.shapes.small,
        colors = FilterChipDefaults.filterChipColors(
            selectedContainerColor = MaterialTheme.colorScheme.primary,
            selectedLabelColor = MaterialTheme.colorScheme.onPrimary,
        ),
        modifier = Modifier.heightIn(min = 48.dp),
    )
}

@Composable
private fun SortMenu(sort: ArtifactSort, onSort: (ArtifactSort) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        BarIcon(R.drawable.ic_more_vert, stringResource(R.string.files_sort_label, stringResource(sortName(sort))), onClick = { open = true })
        DropdownMenu(expanded = open, onDismissRequest = { open = false }, shape = MaterialTheme.shapes.medium) {
            for (item in ArtifactSort.entries) {
                DropdownMenuItem(
                    text = { Text(stringResource(sortName(item)), style = MaterialTheme.typography.bodyMedium) },
                    trailingIcon = { if (item == sort) Icon(painterResource(R.drawable.ic_check), contentDescription = null) },
                    onClick = {
                        open = false
                        onSort(item)
                    },
                )
            }
        }
    }
}

@Composable
private fun FileList(controller: NodController, loading: Boolean, error: String?, filtered: Boolean, onRetry: () -> Unit) {
    val files = controller.files
    when {
        files == null && error != null -> EmptyPage(FaceMood.FAILED, stringResource(R.string.files_load_failed), error) {
            MainButton(stringResource(R.string.retry), onClick = onRetry)
        }
        files == null && loading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
        files == null -> EmptyPage(FaceMood.ASLEEP, stringResource(R.string.unreachable_title), connectionWord(controller.connectionState))
        files.isEmpty() && !loading -> EmptyPage(
            mood = FaceMood.IDLE,
            title = stringResource(R.string.files_empty),
            text = stringResource(if (filtered) R.string.files_empty_filtered else R.string.files_empty_text),
        )
        else -> LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = sideSpace(10.dp), end = sideSpace(10.dp), top = 4.dp, bottom = 20.dp),
        ) {
            if (error != null) {
                item { Text(error, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(8.dp)) }
            }
            items(files) { FileRow(it) { controller.open(Route.File(it)) } }
        }
    }
}

@Composable
internal fun FileRow(artifact: Artifact, onClick: () -> Unit) {
    Surface(onClick = onClick, shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.background) {
        Row(
            modifier = Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(horizontal = 8.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            FileBadge(AttachmentLogic.fileType(artifact.mimeType))
            Column(Modifier.weight(1f)) {
                Text(
                    text = ArtifactBrowserLogic.displayTitle(artifact),
                    style = MaterialTheme.typography.labelLarge,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                val date = ArtifactBrowserLogic.formatDate(artifact.createdAt)
                Text(
                    text = listOf(fileLine(artifact), date).filter { it.isNotBlank() }.joinToString(", "),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

/** One file: a look at it, saving and opening it, its versions, and deleting it. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun FileScreen(controller: NodController, opened: Artifact) {
    var artifact by remember(opened.id) { mutableStateOf(opened) }
    var versions by remember(opened.id) { mutableStateOf<List<Artifact>>(emptyList()) }
    var error by remember(opened.id) { mutableStateOf<String?>(null) }
    var deleting by remember(opened.id) { mutableStateOf(false) }
    var asking by remember(opened.id) { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val saver = rememberFileSaver(artifact)
    val context = LocalContext.current
    var sharing by remember(opened.id) { mutableStateOf(false) }
    // A file opened from a link is only an id until Nod has told the rest. Empty files have no size either.
    var known by remember(opened.id) { mutableStateOf(opened.size > 0) }
    var attempt by remember(opened.id) { mutableIntStateOf(0) }

    LaunchedEffect(opened.id, attempt) {
        if (controller.sampleMode) return@LaunchedEffect
        error = null
        controller.library.artifactMetadata(opened.id).fold(
            onSuccess = {
                artifact = artifact.copy(
                    name = it.name.ifBlank { artifact.name },
                    mimeType = it.mimeType.ifBlank { artifact.mimeType },
                    size = if (it.size > 0) it.size else artifact.size,
                    url = it.url.ifBlank { artifact.url },
                    title = it.title.ifBlank { artifact.title },
                    type = it.type.ifBlank { artifact.type },
                    groupId = it.groupId.ifBlank { artifact.groupId },
                    version = if (it.version > 0) it.version else artifact.version,
                    createdAt = it.createdAt.ifBlank { artifact.createdAt },
                )
                known = true
            },
            onFailure = { error = it.message },
        )
        controller.library.artifactVersions(artifact.groupId.ifBlank { artifact.id }).onSuccess { versions = it }
    }

    val title = if (artifact.title.isBlank() && artifact.name.isBlank()) {
        stringResource(R.string.attachment_file_type_generic)
    } else {
        ArtifactBrowserLogic.displayTitle(artifact)
    }
    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        contentWindowInsets = WindowInsets(0),
        topBar = {
            PageBar(title, stringResource(R.string.back), controller::back) {
                // Nod deletes only what it made or saved itself. A file the owner sent has no group and stays.
                if (artifact.groupId.isNotBlank()) {
                    BarIcon(
                        icon = R.drawable.ic_delete,
                        label = stringResource(R.string.files_delete),
                        onClick = { asking = true },
                        enabled = known && !deleting && !saver.saving,
                    )
                }
            }
        },
        snackbarHost = { NoticeHost(controller) },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .padding(horizontal = sideSpace(16.dp), vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            if (known || error == null) FilePreview(controller, artifact, known)
            error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium) }
            if (!known && error != null) QuietButton(stringResource(R.string.retry), onClick = { attempt++ })
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                MainButton(
                    text = stringResource(if (saver.saving) R.string.files_saving else R.string.files_download),
                    onClick = saver.save,
                    enabled = known && !deleting,
                    busy = saver.saving,
                )
                if (saver.saved != null) QuietButton(stringResource(R.string.open), onClick = saver.open)
            }
            if (known) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    QuietButton(stringResource(R.string.attach_to_message), onClick = { controller.attachToChat(artifact) }, enabled = !deleting)
                    if (AttachmentLogic.shareType(artifact.mimeType) != null) {
                        QuietButton(
                            text = stringResource(if (controller.shareOut.fetching == artifact.id) R.string.share_file_fetching else R.string.share_file),
                            onClick = { sharing = true },
                            enabled = controller.shareOut.fetching == null && !deleting,
                        )
                    }
                }
            }
            if (saver.saved != null) {
                Text(stringResource(R.string.files_saved), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            saver.error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
            if (known) FileFacts(artifact)
            if (versions.size > 1) Versions(controller, artifact, versions)
        }
    }
    if (sharing) {
        ConfirmDialog(
            title = stringResource(R.string.share_file_title),
            text = stringResource(R.string.share_file_text),
            action = stringResource(R.string.share_file),
            onConfirm = { scope.launch { controller.shareOut.request(artifact)?.let { start(context, it) } } },
            onClose = { sharing = false },
        )
    }
    if (asking) {
        ConfirmDialog(
            title = stringResource(R.string.files_delete_title),
            text = stringResource(R.string.files_delete_message, title),
            action = stringResource(R.string.files_delete),
            danger = true,
            onConfirm = {
                deleting = true
                scope.launch {
                    controller.library.deleteArtifact(artifact.groupId).fold(
                        onSuccess = {
                            controller.files = controller.files?.filterNot { it.id == artifact.id || it.groupId == artifact.groupId }
                            controller.back()
                        },
                        onFailure = { error = it.message },
                    )
                    deleting = false
                }
            },
            onClose = { asking = false },
        )
    }
}

@Composable
private fun FilePreview(controller: NodController, artifact: Artifact, known: Boolean) {
    val type = AttachmentLogic.fileType(artifact.mimeType)
    when {
        !known -> Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) {
            CircularProgressIndicator(Modifier.size(28.dp))
        }
        AttachmentLogic.isDisplayableImage(artifact.mimeType) -> Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            ChatPicture(controller, artifact.id, artifact.name, known = artifact, maxHeight = 440.dp)
        }
        type == AttachmentLogic.FileType.AUDIO -> AudioPlayer(controller, artifact)
        TextPreview.fits(artifact.mimeType, artifact.name, artifact.size) -> TextFilePreview(controller, artifact)
        else -> Panel(color = MaterialTheme.colorScheme.secondaryContainer, contentColor = MaterialTheme.colorScheme.onSecondaryContainer) {
            Icon(
                painter = painterResource(fileIcon(type)),
                contentDescription = null,
                tint = LocalContentColor.current,
                modifier = Modifier.align(Alignment.CenterHorizontally).padding(20.dp).size(64.dp),
            )
        }
    }
}

@Composable
private fun FileFacts(artifact: Artifact) {
    Panel {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Fact(stringResource(R.string.files_field_name), artifact.name)
            Fact(stringResource(R.string.files_field_type), fileLine(artifact))
            Fact(stringResource(R.string.files_field_created), ArtifactBrowserLogic.formatDateTime(artifact.createdAt, twentyFour = phoneUses24Hours()))
            if (artifact.version > 0) Fact(stringResource(R.string.files_field_version), artifact.version.toString())
        }
    }
}

@Composable
internal fun Fact(label: String, value: String) {
    if (value.isBlank()) return
    Column {
        Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
private fun Versions(controller: NodController, shown: Artifact, versions: List<Artifact>) {
    Column {
        SectionLabel(stringResource(R.string.files_versions))
        Panel(padding = PaddingValues(vertical = 4.dp)) {
            for (version in versions) {
                Surface(
                    onClick = { controller.replace(Route.File(version)) },
                    enabled = version.id != shown.id,
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp).padding(horizontal = 16.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(stringResource(R.string.files_version, version.version), style = MaterialTheme.typography.labelLarge)
                            Text(
                                text = ArtifactBrowserLogic.formatDateTime(version.createdAt, twentyFour = phoneUses24Hours()),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        if (version.id == shown.id) Icon(painterResource(R.drawable.ic_check), contentDescription = null)
                    }
                }
            }
        }
    }
}
