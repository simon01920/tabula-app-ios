package sk.simondev.tabula.intents

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import sk.simondev.tabula.TabulaApplication
import sk.simondev.tabula.design.*

/** The "What's Next?" launcher shortcut: the answer in a dialog over the Home Screen, without opening the app. */
class WhatsNextActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val intents = (application as TabulaApplication).services.intents
        setContent {
            TabulaTheme {
                var answer by remember { mutableStateOf<String?>(null) }
                LaunchedEffect(Unit) { answer = intents.whatsNextAnswer() }
                Alert(l10n("intent.whatsNext.title"), answer != null, { finish() }, answer)
            }
        }
    }
}
