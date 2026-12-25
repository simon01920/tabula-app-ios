package sk.simondev.tabula.logic.widgets

/**
 * Where the live update preferences and the ledger live: preferences of the device, NOT the synced database. The app keeps each as JSON under one key
 * and falls back to the defaults for an unreadable value ([LiveActivityPreferences.decode], [LiveActivityLedger.decode]).
 */
interface LiveActivityPreferenceStore {
    var preferences: LiveActivityPreferences
    var ledger: LiveActivityLedger
}

/** In memory (tests, seed / screenshot runs). */
class InMemoryLiveActivityPreferenceStore(
    @Volatile override var preferences: LiveActivityPreferences = LiveActivityPreferences(),
    @Volatile override var ledger: LiveActivityLedger = LiveActivityLedger(),
) : LiveActivityPreferenceStore
