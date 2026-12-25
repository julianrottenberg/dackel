package nod.client.ui.components

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.IntSize
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest

/**
 * Around every control that decides something for good (ACT-12). Taps count only once the
 * control has stayed in one place for a moment, so a tap meant for what was there before does
 * not approve anything. Until then it is a little paler and reports itself as disabled.
 */
@Composable
fun SensitiveControl(modifier: Modifier = Modifier, dim: Boolean = true, content: @Composable (TapGuard) -> Unit) {
    val guard = remember { TapGuard() }
    val window = LocalWindowInfo.current
    LaunchedEffect(guard) {
        snapshotFlow { guard.moves to window.isWindowFocused }.collectLatest { (_, focused) ->
            guard.ready = false
            delay(TAP_GUARD_MS)
            guard.ready = focused
        }
    }
    val strength by animateFloatAsState(if (guard.ready || !dim) 1f else 0.55f, tween(140), label = "guard")
    Box(
        modifier
            .onGloballyPositioned { guard.placed(it.positionInWindow(), it.size) }
            .alpha(strength),
    ) { content(guard) }
}

@Stable
class TapGuard internal constructor() {
    var ready by mutableStateOf(false)
        internal set
    internal var moves by mutableIntStateOf(0)
        private set
    private var place: Pair<Offset, IntSize>? = null

    internal fun placed(at: Offset, size: IntSize) {
        if (place == at to size) return
        place = at to size
        // Closed at once, not a frame later.
        ready = false
        moves++
    }

    /** Runs [action] only while the guard is open, also when the screen is a frame behind. */
    fun tap(action: () -> Unit) {
        if (ready) action()
    }
}

const val TAP_GUARD_MS = 600L
