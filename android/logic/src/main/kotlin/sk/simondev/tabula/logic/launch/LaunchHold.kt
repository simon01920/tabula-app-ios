package sk.simondev.tabula.logic.launch

import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

/**
 * When the launch mark is shown and how long it is kept. It exists only while the store loads. Once on screen it stays for its one
 * highlighter swipe, so a fast load never flashes it. A store that is already loaded at the first frame never shows it. With reduced
 * motion there is no swipe to finish, so there is no hold, and the hand-over is a cut, not a fade.
 */
object LaunchHold {
    /** The highlighter swipe the mark is kept for once it has appeared. */
    val swipeDuration: Duration = 300.milliseconds
    /** The cross-fade from the mark to the app. */
    val fade: Duration = 200.milliseconds

    /** How long the mark stays after it appeared (zero = until loading ends). */
    fun holdDuration(reduceMotion: Boolean): Duration = if (reduceMotion) Duration.ZERO else swipeDuration

    /** The cross-fade length, null for none. */
    fun fadeDuration(reduceMotion: Boolean): Duration? = if (reduceMotion) null else fade

    /** Show the mark: while loading, or after loading until the hold of a mark that actually appeared has passed. */
    fun showsLaunch(isLoading: Boolean, markAppeared: Boolean, holdFinished: Boolean): Boolean =
        isLoading || (markAppeared && !holdFinished)
}
