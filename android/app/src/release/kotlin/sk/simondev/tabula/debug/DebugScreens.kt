package sk.simondev.tabula.debug

import androidx.compose.runtime.Composable

/** Debug routes exist in debug builds only. */
val debugScreens: Map<String, @Composable () -> Unit> = emptyMap()
