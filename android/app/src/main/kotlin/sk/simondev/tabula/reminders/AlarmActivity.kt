package sk.simondev.tabula.reminders

import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import sk.simondev.tabula.TabulaApplication
import sk.simondev.tabula.design.*

/** The ringing alarm over the lock screen: what it is about, Done or Snooze, and Stop. Closes itself when nothing rings any more. */
class AlarmActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val app = application as TabulaApplication
        setContent {
            val ringing by app.schedule.ringing.collectAsState()
            val alarm = ringing.firstOrNull()
            LaunchedEffect(alarm == null) { if (alarm == null) finishAndRemoveTask() }
            TabulaTheme(isDark = true) {
                Column(Modifier.fillMaxSize().background(Color.Black).systemBarsPadding().padding(24.dp)) {
                    if (alarm != null) {
                        Column(
                            Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()), Arrangement.spacedBy(12.dp, Alignment.CenterVertically),
                            Alignment.CenterHorizontally,
                        ) {
                            Icon("alarm.fill", size = 56.dp, color = Color.orange)
                            Text(alarm.title, font = Font.largeTitle.bold(), align = TextAlign.Center)
                            alarm.subtitle?.let { Text(it, font = Font.title3, color = Color.secondary, align = TextAlign.Center) }
                        }
                        Column(Modifier.fillMaxWidth(), Arrangement.spacedBy(12.dp)) {
                            // Done or Snooze is the prominent one, Stop the last.
                            ReminderNotifications.alarmButtons(alarm).forEachIndexed { index, (key, action) ->
                                Button(
                                    { ReminderNotifications.alarmIntent(this@AlarmActivity, action, alarm).send() }, Modifier.fillMaxWidth(),
                                    style = if (index == 0) ButtonStyle.BorderedProminent else ButtonStyle.Bordered, size = ControlSize.Large,
                                ) { Box(Modifier.heightIn(min = 44.dp), Alignment.Center) { Text(l10n(key), font = Font.headline) } }
                            }
                        }
                    }
                }
            }
        }
    }
}
