package sk.simondev.tabula.reminders

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import sk.simondev.tabula.routing.AppNavigation
import sk.simondev.tabula.state.AppModel
import java.time.Instant
import java.util.UUID

/** Placeholder of `ReminderCoordinator.swift`: only what the shell uses. */
class ReminderCoordinator(private val model: AppModel, private val navigation: AppNavigation) {
    data class PermissionOfferRequest(val requestedAt: Instant, val id: UUID = UUID.randomUUID())

    /** The notification pre-explainer waits to be shown after a save (null = nothing to offer). */
    var permissionOffer by mutableStateOf<PermissionOfferRequest?>(null)
        private set

    fun permissionOfferShown() { permissionOffer = null }

    /** The sheet never appeared: offer it again. */
    fun restorePermissionOffer(requestedAt: Instant) { if (permissionOffer == null) permissionOffer = PermissionOfferRequest(requestedAt) }

    /** Runs a re-plan that is still waiting. */
    fun sceneDidEnterBackground() {}
}

/** Placeholder of `UI/ReminderPermissionSheet.swift`. */
@Composable
fun ReminderPermissionSheet() {}
