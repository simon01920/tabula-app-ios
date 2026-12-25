package sk.simondev.tabula.debug

import androidx.compose.runtime.Composable
import sk.simondev.tabula.routing.AppRoute

/** Debug routes exist in debug builds only. */
val debugScreens: Map<String, @Composable () -> Unit> = emptyMap()
val debugRoutes: List<AppRoute> = emptyList()

/** Settings has no developer section in release builds. */
@Composable
fun DeveloperSettingsLink() {}
