package nod.client.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import nod.client.R
import nod.client.logic.SwipeReplyLogic
import kotlin.math.roundToInt

/**
 * A message the owner can swipe to the right to answer it, as with "Reply" in its options.
 * Up and down still scroll the list, and TalkBack offers "Reply" as an action.
 */
@Composable
internal fun SwipeToReply(onReply: (() -> Unit)?, content: @Composable () -> Unit) {
    if (onReply == null) {
        content()
        return
    }
    val density = LocalDensity.current
    val trigger = with(density) { TRIGGER.toPx() }
    val most = with(density) { MOST.toPx() }
    val haptic = LocalHapticFeedback.current
    val reply = rememberUpdatedState(onReply)
    val offset = remember { Animatable(0f) }
    val scope = rememberCoroutineScope()
    var armed by remember { mutableStateOf(false) }
    val label = stringResource(R.string.reply)
    Box(
        Modifier
            .semantics { customActions = listOf(CustomAccessibilityAction(label) { reply.value(); true }) }
            .pointerInput(Unit) {
                val settle = {
                    val answer = armed
                    armed = false
                    scope.launch { offset.animateTo(0f) }
                    if (answer) reply.value()
                }
                detectHorizontalDragGestures(
                    onDragEnd = { settle() },
                    onDragCancel = {
                        armed = false
                        scope.launch { offset.animateTo(0f) }
                    },
                ) { change, delta ->
                    val next = SwipeReplyLogic.next(offset.value, delta, trigger, most)
                    if (next == offset.value) return@detectHorizontalDragGestures
                    change.consume()
                    scope.launch { offset.snapTo(next) }
                    val now = SwipeReplyLogic.armed(next, trigger)
                    if (now && !armed) haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    armed = now
                }
            },
    ) {
        Icon(
            painter = painterResource(R.drawable.ic_reply),
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier
                .align(Alignment.CenterStart)
                .padding(start = 12.dp)
                .size(22.dp)
                .alpha(SwipeReplyLogic.sign(offset.value, trigger)),
        )
        Box(Modifier.offset { IntOffset(offset.value.roundToInt(), 0) }) { content() }
    }
}

private val TRIGGER = 64.dp
private val MOST = 96.dp
