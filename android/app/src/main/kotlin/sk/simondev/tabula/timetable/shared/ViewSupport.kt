package sk.simondev.tabula.timetable.shared

import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.traversalIndex
import androidx.compose.ui.unit.Constraints
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.delay
import sk.simondev.tabula.environment.appModel
import java.time.Instant

/** `Image(systemName:)` outside a list label is drawn at the medium image scale; our drawings have the large one of list labels. */
const val mediumScale = .84f

/**
 * SwiftUI `ViewThatFits(in:)`: the first of [options] whose natural size along [axis] fits, else the last. In a horizontal one only the
 * last option may hold a text with `minScale` (its natural width is asked for, which auto-sized text cannot answer).
 */
@Composable
fun ViewThatFits(axis: Orientation, vararg options: @Composable () -> Unit, modifier: Modifier = Modifier) =
    Layout({ options.forEach { option -> Box { option() } } }, modifier) { measurables, constraints ->
        val loose = constraints.copy(minWidth = 0, minHeight = 0)
        val chosen = if (axis == Orientation.Horizontal) {
            (measurables.dropLast(1).firstOrNull { it.maxIntrinsicWidth(Constraints.Infinity) <= constraints.maxWidth } ?: measurables.last()).measure(loose)
        } else {
            measurables.dropLast(1).firstNotNullOfOrNull { m -> m.measure(loose.copy(maxHeight = Constraints.Infinity)).takeIf { it.height <= constraints.maxHeight } }
                ?: measurables.last().measure(loose)
        }
        val width = maxOf(chosen.width, constraints.minWidth); val height = maxOf(chosen.height, constraints.minHeight)
        layout(width, height) { chosen.place((width - chosen.width) / 2, (height - chosen.height) / 2) }
    }

/** `TimelineView(.everyMinute)`: the model's "now", refreshed at every full minute while the app is visible (fixed in screenshots). */
@Composable
fun everyMinute(): State<Instant> {
    val model = appModel
    val owner = LocalLifecycleOwner.current
    // A clock change refreshes the environment: read the new time at once, not after the old minute.
    return produceState(model.now, model, owner, model.lastEnvironmentRefreshAt) {
        if (model.isClockFixed) return@produceState
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                value = model.now
                delay(60_000 - value.toEpochMilli() % 60_000)
            }
        }
    }
}

/**
 * A `.buttonStyle(.plain)` button whose TalkBack text is one sentence: [label], the state in words, and what a double tap does ([hint]).
 * [order]: reading order inside a traversal group, lower first.
 */
@Composable
fun Modifier.plainButton(label: String, hint: String?, state: String? = null, order: Float? = null, onClick: () -> Unit): Modifier {
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    return this
        .clearAndSetSemantics {
            contentDescription = label
            role = Role.Button
            if (state != null) stateDescription = state
            if (order != null) traversalIndex = order
            onClick(hint) { onClick(); true }
        }
        .clickable(source, null, onClick = onClick)
        .alpha(if (pressed) .5f else 1f)
}
