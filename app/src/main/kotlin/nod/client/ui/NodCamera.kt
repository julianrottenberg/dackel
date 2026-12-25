package nod.client.ui

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import android.net.Uri
import android.os.SystemClock
import android.provider.MediaStore
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.lifecycle.viewModelScope
import java.io.File
import java.io.InputStream
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import nod.client.R
import nod.client.data.PhotoSanitizer
import nod.client.data.PreparedPhoto
import nod.client.data.VoiceFile
import nod.client.logic.StagedFile
import nod.client.net.BodySource

/** The app that takes the photo. The owner sees its name before it gets a place to write to. */
data class CameraApp(val packageName: String, val activity: String, val label: String)

/** A shared file on its way to Nod, decrypted while it is sent. */
class SealedBody(private val file: VoiceFile) : BodySource {
    override val length: Long get() = file.length
    override fun open(): InputStream = file.open()
}

/**
 * Photos taken from the composer (CON-6a). Another app takes them, so this one needs no access to
 * the camera. That app may write to one file, once. When it comes back, the photo is encrypted
 * and the plain file is gone. The plain file never lies there for longer than two minutes.
 */
class NodCamera internal constructor(private val nod: NodController, private val context: Context) {
    private class Shot(val botId: String?, val file: File, val uri: Uri, val camera: String, val startedAt: Long)

    private var shot: Shot? = null
    private var limit: Job? = null

    /** The app ended the hand-over by itself. The camera app may then give up or even crash. */
    private var lost = false

    private val darkScreen = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = lose()
    }

    /** The phone's own camera app, or null when it has none. */
    fun find(): CameraApp? {
        val packages = context.packageManager
        val request = Intent(MediaStore.ACTION_IMAGE_CAPTURE)
        val chosen = packages.resolveActivity(request, PackageManager.ResolveInfoFlags.of(PackageManager.MATCH_DEFAULT_ONLY.toLong()))
        // With several camera apps and no choice made, Android answers with its own question.
        val found = chosen?.takeIf { it.activityInfo?.packageName != "android" && it.activityInfo?.exported == true }
            ?: packages.queryIntentActivities(request, PackageManager.ResolveInfoFlags.of(PackageManager.MATCH_DEFAULT_ONLY.toLong()))
                .firstOrNull { it.isPartOfThePhone() }
        val activity = found?.activityInfo ?: return null
        return CameraApp(
            packageName = activity.packageName,
            activity = activity.name,
            label = activity.applicationInfo.loadLabel(packages).toString().trim().take(MAX_LABEL).ifBlank { activity.packageName },
        )
    }

    private fun ResolveInfo.isPartOfThePhone(): Boolean =
        (activityInfo?.applicationInfo?.flags ?: 0) and ApplicationInfo.FLAG_SYSTEM != 0 && activityInfo?.exported == true

    /** Asked for the first time, or the phone has another camera app since. */
    fun isNew(camera: CameraApp): Boolean = nod.settings?.cameraApp != camera.packageName

    /** Opens a place for one photo and returns the request for [camera]. */
    fun begin(botId: String?, camera: CameraApp): Intent? {
        drop()
        lost = false
        val folder = File(context.cacheDir, FOLDER)
        val file = File(folder, "${UUID.randomUUID()}.jpg")
        val uri = runCatching {
            folder.mkdirs()
            file.createNewFile()
            FileProvider.getUriForFile(context, context.packageName + ".capture", file)
        }.getOrNull() ?: return null
        val next = Shot(botId, file, uri, camera.packageName, SystemClock.elapsedRealtime())
        shot = next
        ContextCompat.registerReceiver(
            context,
            darkScreen,
            // While this app is frozen Android holds the first back and may then send only the second (DAT-2).
            IntentFilter(Intent.ACTION_SCREEN_OFF).apply { addAction(Intent.ACTION_SCREEN_ON) },
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        limit = nod.viewModelScope.launch {
            delay(LIMIT_MS)
            lose()
        }
        return Intent(MediaStore.ACTION_IMAGE_CAPTURE)
            .setClassName(camera.packageName, camera.activity)
            .putExtra(MediaStore.EXTRA_OUTPUT, uri)
            .addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
            // Without this Android adds the right to read as well.
            .apply { clipData = ClipData.newRawUri("", uri) }
    }

    /** The camera app is back, or it could not be opened at all. */
    fun returned(result: Int) {
        val taken = shot?.takeIf { SystemClock.elapsedRealtime() - it.startedAt <= LIMIT_MS }
        val ended = lost
        lost = false
        if (result != Activity.RESULT_OK) {
            drop()
            if (ended) nod.notice = nod.text(R.string.photo_lost)
            return
        }
        if (taken == null) {
            drop()
            nod.notice = nod.text(R.string.photo_lost)
            return
        }
        stopWatching()
        shot = null
        // Nothing can be written to it any more from here on.
        revoke(taken)
        val unchanged = nod.settings?.photosUnchanged == true
        val name = "photo-" + LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss", Locale.ROOT)) + ".jpg"
        nod.viewModelScope.launch {
            when (val outcome = sealed(taken.file, unchanged, name)) {
                is Sealed.Ready -> nod.uploadStaged(taken.botId, outcome.photo)
                Sealed.Empty -> nod.notice = nod.text(R.string.photo_empty)
                Sealed.Failed -> nod.notice = nod.text(R.string.photo_clean_failed)
            }
        }
    }

    private sealed class Sealed {
        class Ready(val photo: StagedFile) : Sealed()
        object Empty : Sealed()
        object Failed : Sealed()
    }

    /** Cleans and encrypts [plain], and deletes it with its temporary files, also when the app closes in the middle. */
    private suspend fun sealed(plain: File, unchanged: Boolean, name: String): Sealed {
        var outcome: Sealed = Sealed.Failed
        var target: VoiceFile? = null
        var temp: File? = null
        var arrived = false
        try {
            withContext(Dispatchers.IO) {
                if (plain.length() == 0L) {
                    outcome = Sealed.Empty
                    return@withContext
                }
                val cleaned = File(plain.parentFile, UUID.randomUUID().toString() + ".clean")
                temp = cleaned
                val prepared = if (unchanged) {
                    PreparedPhoto(plain, name, "image/jpeg")
                } else {
                    PhotoSanitizer.prepare(plain, cleaned, name, "image/jpeg")
                }
                if (prepared == null) {
                    outcome = Sealed.Failed
                    return@withContext
                }
                val voice = VoiceFile(File(File(context.cacheDir, SEALED), UUID.randomUUID().toString()))
                target = voice
                try {
                    prepared.file.inputStream().use { from -> voice.create().use(from::copyTo) }
                    outcome = Sealed.Ready(StagedFile(voice, prepared.name, prepared.mimeType, voice.length, cleaned = true))
                } catch (_: Exception) {
                    voice.delete()
                    target = null
                    outcome = Sealed.Empty
                }
            }
            arrived = true
        } finally {
            plain.delete()
            temp?.delete()
            if (!arrived) {
                target?.delete()
                outcome = Sealed.Empty
            }
        }
        return outcome
    }

    private fun lose() {
        if (shot != null) lost = true
        drop()
    }

    /** Cancelled, too late, or the screen went dark: the photo is gone and the camera app may not write any more. */
    fun drop() {
        stopWatching()
        val left = shot ?: return
        shot = null
        revoke(left)
        left.file.delete()
    }

    private fun revoke(shot: Shot) {
        runCatching { context.revokeUriPermission(shot.uri, Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_READ_URI_PERMISSION) }
    }

    private fun stopWatching() {
        limit?.cancel()
        limit = null
        if (shot != null) runCatching { context.unregisterReceiver(darkScreen) }
    }

    companion object {
        const val FOLDER = "capture"
        const val SEALED = "photos"
        private const val MAX_LABEL = 50
        private const val LIMIT_MS = 120_000L
    }
}
