package sk.simondev.tabula.widgets

import android.app.Activity
import android.appwidget.AppWidgetManager
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Column
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import sk.simondev.tabula.design.*
import sk.simondev.tabula.logic.widgets.WidgetSnapshotStore
import sk.simondev.tabula.logic.widgets.timetableChoices

/** Which timetable a *Now & Next* or *Today* widget shows. Reached from the launcher's widget settings; without a choice it follows the active one. */
class SelectTimetableActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val id = intent.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID)
        val result = Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id)
        setResult(Activity.RESULT_OK, result)   // leaving without a choice keeps the widget
        if (id == AppWidgetManager.INVALID_APPWIDGET_ID) return finish()
        enableEdgeToEdge()
        val choices = WidgetSnapshotStore.read(filesDir)?.timetableChoices.orEmpty()
        val active = choices.firstOrNull { it.isActive }
        val chosen = WidgetChoices.timetableID(this, id)?.takeIf { stored -> choices.any { it.id == stored && !it.isActive } }

        fun choose(timetableID: String?) {
            WidgetChoices.save(this, id, timetableID)
            lifecycleScope.launch {
                WidgetRedraw.now(applicationContext)
                finish()
            }
        }
        setContent {
            TabulaTheme {
                NavigationStack {
                    NavigationPage(l10n("intent.selectTimetable.title"), leading = { SheetCloseButton(::finish) }) {
                        Form {
                            Section(footer = l10n("intent.selectTimetable.description")) {
                                CheckRow(chosen == null, { choose(null) }) {
                                    Column {
                                        Text(active?.name ?: l10n("intent.timetable.typeName"))
                                        Text(l10n("intent.timetable.activeSubtitle"), font = Font.subheadline, color = androidx.compose.ui.graphics.Color.secondary)
                                    }
                                }
                                for (choice in choices.filter { !it.isActive }) CheckRow(chosen == choice.id, { choose(choice.id) }) { Text(choice.name) }
                            }
                        }
                    }
                }
            }
        }
    }
}
