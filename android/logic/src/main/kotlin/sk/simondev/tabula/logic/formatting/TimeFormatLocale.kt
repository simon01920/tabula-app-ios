package sk.simondev.tabula.logic.formatting

import sk.simondev.tabula.core.model.HourCycle
import sk.simondev.tabula.logic.settings.HourCycleChoice
import java.util.Locale

/**
 * The locale with the effective hour cycle: the app setting when it is 12-hour or 24-hour, else System (the device's "Use 24-hour
 * format"). Time pickers use it, so they show the same clock as the app's own [TimetableFormatter] text.
 */
object TimeFormatLocale {
    /** [system] with the setting's hour cycle applied; [system] itself when the setting is System (`auto`) or unknown. */
    fun locale(system: Locale, setting: HourCycle): Locale = TimetableFormatter.applying(setting, to = system)

    /** The picker choice the setting resolves to (unknown stored values show System). */
    fun effectiveChoice(setting: HourCycle): HourCycleChoice = HourCycleChoice.of(setting)
}
