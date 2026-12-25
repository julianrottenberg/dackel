package nod.client

import android.app.Application
import androidx.core.content.FileProvider
import androidx.lifecycle.ViewModelProvider
import nod.client.logic.VisibleChat
import java.lang.reflect.Modifier

/**
 * Robolectric makes a new application for each test, but AndroidX keeps the first one it sees in a
 * static field and hands it to every view model after that. A German test would make the next one German.
 * Its FileProvider keeps the first application's folders in the same way.
 */
class TestApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        // An activity of the test before may still count as open.
        VisibleChat.current()?.let(VisibleChat::hide)
        val factory = ViewModelProvider.AndroidViewModelFactory::class.java
        val kept = factory.declaredFields.filter { Modifier.isStatic(it.modifiers) && it.type == factory }
        check(kept.size == 1) { "AndroidX keeps its application somewhere else now" }
        kept.single().apply { isAccessible = true }.set(null, null)
        val folders = FileProvider::class.java.declaredFields.filter {
            Modifier.isStatic(it.modifiers) && Map::class.java.isAssignableFrom(it.type)
        }
        check(folders.size == 1) { "FileProvider keeps its folders somewhere else now" }
        (folders.single().apply { isAccessible = true }.get(null) as MutableMap<*, *>).clear()
    }
}
