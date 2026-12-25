package sk.simondev.tabula.environment

import android.content.Context
import android.content.SharedPreferences

/**
 * State that describes this device: pending reminders and alarms, running live updates, the widgets' choices. Excluded from backups and device
 * transfers (`data_extraction_rules.xml`): on another phone it would claim alarms that do not exist there.
 */
val Context.devicePreferences: SharedPreferences get() = getSharedPreferences("tabula-device", Context.MODE_PRIVATE)
