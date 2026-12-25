package sk.simondev.tabula.design

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback

class Haptics(private val feedback: HapticFeedback) {
    fun success() = feedback.performHapticFeedback(HapticFeedbackType.Confirm)
    fun impact() = feedback.performHapticFeedback(HapticFeedbackType.GestureThresholdActivate)
    fun selection() = feedback.performHapticFeedback(HapticFeedbackType.SegmentFrequentTick)
}

@Composable
fun rememberHaptics(): Haptics = LocalHapticFeedback.current.let { remember(it) { Haptics(it) } }

/** `.sensoryFeedback(.success, trigger:)`: plays when [trigger] changes, not on first show. */
@Composable
fun SensoryFeedback(trigger: Any?, play: Haptics.() -> Unit = { success() }) {
    val haptics = rememberHaptics()
    val last = remember { arrayOf(trigger) }
    LaunchedEffect(trigger) { if (last[0] != trigger) { last[0] = trigger; haptics.play() } }
}
