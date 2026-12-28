package sk.simondev.tabula.environment

import android.content.Context
import android.content.SharedPreferences

/**
 * State that describes this device: its sync identity (clock node), pending reminders and alarms, running live updates, the widgets' choices. Excluded from backups and device
 * transfers (`data_extraction_rules.xml`): on another phone it would claim alarms that do not exist there, and pass for this phone in sync.
 */
val Context.devicePreferences: SharedPreferences get() = getSharedPreferences("tabula-device", Context.MODE_PRIVATE)
