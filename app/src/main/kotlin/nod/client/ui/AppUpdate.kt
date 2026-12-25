package nod.client.ui

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.edit
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.launch
import nod.client.BuildConfig
import nod.client.model.AppVersion
import nod.client.net.NodApiClient
import nod.client.net.appVersion

/**
 * Whether there is a newer app than this one. The app asks while it is open anyway, once a day at most,
 * and only says so: it fetches nothing and links nowhere.
 */
class AppUpdate internal constructor(private val nod: NodController) {
    private val kept by lazy { nod.getApplication<android.app.Application>().getSharedPreferences("app_update", Context.MODE_PRIVATE) }
    private var found by mutableStateOf<AppVersion?>(null)
    private var read = false
    private var asking = false

    /** The name of a newer app, or null. */
    val newer: String? get() = current()?.takeIf { it.code > BuildConfig.VERSION_CODE }?.name

    private fun current(): AppVersion? {
        if (!read) {
            read = true
            val code = kept.getInt(CODE, 0)
            val name = kept.getString(NAME, null)
            if (code > 0 && name != null) found = AppVersion(code, name)
        }
        return found
    }

    fun check(api: NodApiClient) {
        if (nod.sampleMode || !api.paired) return
        val now = nod.clock()
        // A clock that was set back does not silence the question for longer than a day.
        if (now - kept.getLong(ASKED, 0L) in 0 until DAY_MS) return
        if (asking) return
        asking = true
        nod.viewModelScope.launch {
            // Without an answer, what was known stays, and the question comes again within the hour.
            val answer = nod.guarded { api.appVersion() }.onSuccess(::keep)
            kept.edit { putLong(ASKED, if (answer.isSuccess) now else now - DAY_MS + AGAIN_MS) }
        }.invokeOnCompletion { asking = false }
    }

    private fun keep(version: AppVersion?) {
        read = true
        found = version
        kept.edit {
            if (version == null) {
                remove(CODE)
                remove(NAME)
            } else {
                putInt(CODE, version.code)
                putString(NAME, version.name)
            }
        }
    }

    /** Another server has another word. */
    internal fun clear() {
        kept.edit { clear() }
        read = true
        found = null
    }

    private companion object {
        const val ASKED = "asked"
        const val CODE = "code"
        const val NAME = "name"
        const val DAY_MS = 24 * 3_600_000L
        const val AGAIN_MS = 3_600_000L
    }
}
