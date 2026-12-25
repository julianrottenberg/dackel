package nod.client.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.OutputStream
import java.nio.ByteBuffer
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.asContextElement
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import nod.client.R
import nod.client.data.VoiceFile
import nod.client.logic.AttachmentLogic
import nod.client.model.Artifact
import nod.client.model.ArtifactMetadata
import nod.client.model.ModelParser
import nod.client.net.ApiException
import nod.client.net.NetCall

/** Files in Nod: fetching, showing, listing and deleting them. */
class NodFiles internal constructor(private val nod: NodController, private val context: Context) {
    /** A small file, for the screen only. It never lies on the disk (DAT-1). */
    suspend fun downloadToMemory(artifact: Artifact, maxBytes: Long): Result<ByteArray> {
        var read = ByteArray(0)
        val result = fileCall {
            val bytes = ByteArrayOutputStream()
            download(artifact, maxBytes, { bytes }, bytes::reset)
            read = bytes.toByteArray()
        }
        return result.map { read }
    }

    /** Sound to play. Like a recording, it lies encrypted on the disk while it is needed. */
    suspend fun downloadSound(artifact: Artifact, target: VoiceFile): Result<Unit> = fileCall {
        download(artifact, AttachmentLogic.MAX_UPLOAD_BYTES, target::create, target::delete)
    }

    private fun download(artifact: Artifact, maxBytes: Long, open: () -> OutputStream, undo: () -> Unit) {
        try {
            open().use { out ->
                nod.runningApi().downloadArtifact(artifact, maxBytes) { buffer, count -> out.write(buffer, 0, count) }
            }
        } catch (error: Exception) {
            undo()
            throw error
        }
    }

    suspend fun saveToUri(artifact: Artifact, uri: Uri): Result<Unit> = fileCall {
        // Whole first, so a lost connection leaves no broken file in the owner's folder. Until then it lies
        // encrypted under a key that only the memory holds (CON-6).
        val temp = VoiceFile(File(File(context.cacheDir, "attachments"), "${UUID.randomUUID()}.tmp"))
        try {
            download(artifact, AttachmentLogic.MAX_UPLOAD_BYTES, temp::create, temp::delete)
            val output = runCatching { context.contentResolver.openOutputStream(uri, "w") }.getOrNull()
                ?: throw NodController.AppException(nod.text(R.string.attachment_save_failed))
            output.use { out -> temp.open().use { it.copyTo(out) } }
        } finally {
            temp.delete()
        }
    }

    private val pictures = Semaphore(3)

    /** A picture stored in Nod, small enough for the screen. It is never kept on the disk. */
    suspend fun loadPicture(id: String, known: Artifact? = null): Bitmap? {
        AttachmentImageCache.get(id)?.let { return it }
        if (nod.sampleMode) return null
        val artifact = known?.takeIf { it.size > 0 } ?: artifactMetadata(id).getOrNull()?.let {
            Artifact(id = it.id, name = it.name, mimeType = it.mimeType, size = it.size, url = it.url)
        } ?: return null
        // Whole files in memory, so only a few at a time.
        return pictures.withPermit {
            AttachmentImageCache.get(id) ?: run {
                val bytes = downloadToMemory(artifact, AttachmentLogic.MAX_IMAGE_FETCH_BYTES).getOrNull() ?: return null
                withContext(Dispatchers.IO) { decode(ImageDecoder.createSource(ByteBuffer.wrap(bytes))) }?.also { AttachmentImageCache.put(id, it) }
            }
        }
    }

    /** This decoder also turns photos the way the camera was held. */
    internal fun decode(file: File): Bitmap? = decode(ImageDecoder.createSource(file))

    internal fun decode(source: ImageDecoder.Source): Bitmap? = try {
        ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            decoder.setTargetSampleSize(AttachmentLogic.imageSampleSize(info.size.width, info.size.height))
            decoder.setOnPartialImageListener { true }
        }
    } catch (_: Exception) {
        null
    } catch (_: OutOfMemoryError) {
        null
    }

    suspend fun listArtifacts(query: String?, type: String?, sort: String?): Result<List<Artifact>> =
        if (nod.sampleMode) Result.success(nod.files.orEmpty()) else fileCall { nod.runningApi().listArtifacts(query, type, sort) }

    suspend fun artifactVersions(id: String): Result<List<Artifact>> = fileCall { nod.runningApi().artifactVersions(id) }

    suspend fun artifactMetadata(id: String): Result<ArtifactMetadata> = fileCall {
        ModelParser.parseArtifactMetadata(nod.runningApi().artifactMetadata(id))
            ?: throw ApiException(200, "Nod sent an answer this app could not read")
    }

    suspend fun deleteArtifact(id: String): Result<Unit> = fileCall {
        nod.runningApi().deleteArtifact(id)
    }

    /** Without a time limit, because a file takes as long as it takes. A page that closes ends it. */
    internal suspend fun <T> fileCall(block: () -> T): Result<T> {
        val call = NetCall()
        val work = nod.ioScope.async(NetCall.current.asContextElement(call)) { runCatching(block) }
        try {
            return work.await().fold(
                onSuccess = { Result.success(it) },
                onFailure = { if (it is CancellationException) throw it else Result.failure(NodController.AppException(nod.friendly(it))) },
            )
        } finally {
            if (!work.isCompleted) {
                call.cancel()
                // What was begun is cleaned up before the caller goes on.
                withContext(NonCancellable) { work.join() }
            }
        }
    }
}
