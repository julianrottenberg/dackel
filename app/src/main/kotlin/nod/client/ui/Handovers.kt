package nod.client.ui

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.launch
import nod.client.logic.AttachmentLogic
import nod.client.model.Artifact

/** Pending results belong to the controller; only their launchers belong to the composition. */
internal class Handovers(private val controller: NodController) {
    internal class SaveState {
        var saving by mutableStateOf(false)
        var saved by mutableStateOf<Uri?>(null)
        var error by mutableStateOf<String?>(null)
    }

    private lateinit var camera: ActivityResultLauncher<Intent>
    private lateinit var photos: ActivityResultLauncher<PickVisualMediaRequest>
    private lateinit var documents: ActivityResultLauncher<Array<String>>
    private lateinit var createDocument: ActivityResultLauncher<Intent>
    private var picked: ((List<Uri>) -> Unit)? = null
    private var saveArtifact: Artifact? = null
    private val saves = mutableMapOf<String, SaveState>()

    fun camera(request: Intent): Boolean = runCatching { camera.launch(request) }.isSuccess

    fun pickPhotos(onPicked: (List<Uri>) -> Unit) {
        picked = onPicked
        photos.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo))
    }

    fun pickDocuments(onPicked: (List<Uri>) -> Unit) {
        picked = onPicked
        documents.launch(arrayOf("*/*"))
    }

    fun save(artifact: Artifact, name: String) {
        saveArtifact = artifact
        createDocument.launch(
            Intent(Intent.ACTION_CREATE_DOCUMENT)
                .setType(AttachmentLogic.safeMimeType(artifact.mimeType))
                .putExtra(Intent.EXTRA_TITLE, name),
        )
    }

    fun saveState(id: String): SaveState = saves.getOrPut(id) { SaveState() }

    internal fun cameraReturned(resultCode: Int) = controller.camera.returned(resultCode)

    internal fun picked(uris: List<Uri>) {
        val callback = picked.also { picked = null } ?: return
        callback(uris)
    }

    internal fun saved(uri: Uri?) {
        val artifact = saveArtifact.also { saveArtifact = null } ?: return
        if (uri == null) return
        val state = saveState(artifact.id)
        state.saving = true
        controller.viewModelScope.launch {
            controller.library.saveToUri(artifact, uri).fold(
                onSuccess = {
                    state.saved = uri
                    state.error = null
                },
                onFailure = { state.error = it.message },
            )
            state.saving = false
        }
    }

    @Composable
    fun Register() {
        val cameraLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
            cameraReturned(it.resultCode)
        }
        val photoLauncher = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia()) { picked(it) }
        val documentLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { picked(it) }
        val saveLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
            saved(it.data?.data)
        }
        SideEffect {
            camera = cameraLauncher
            photos = photoLauncher
            documents = documentLauncher
            createDocument = saveLauncher
        }
    }
}

internal val LocalHandovers = staticCompositionLocalOf<Handovers> {
    error("Handovers are registered by NodApp")
}

@Composable
internal fun rememberHandovers(controller: NodController): Handovers = controller.handovers.also { it.Register() }
