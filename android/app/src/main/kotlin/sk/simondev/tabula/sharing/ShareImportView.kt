package sk.simondev.tabula.sharing

import androidx.compose.runtime.Composable

/** Placeholder until `:logic` has it (`Sharing/ShareFlow.swift`): then delete this one. */
data class ShareInbound(val url: String) {
    companion object {
        /** Null for a link that is no share link. */
        fun parse(url: String): ShareInbound? = null
    }
}

/** Placeholder of `ShareImportView.swift`. */
@Composable
fun ShareImportView(initial: ShareInbound? = null) {}
