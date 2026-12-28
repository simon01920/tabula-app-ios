package sk.simondev.tabula.debug

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import sk.simondev.tabula.core.calendar.LocalTime
import sk.simondev.tabula.core.model.ValidationIssue
import sk.simondev.tabula.core.model.validate
import sk.simondev.tabula.core.sync.BackupArchive
import sk.simondev.tabula.core.sync.BackupRestore
import sk.simondev.tabula.core.sync.latestTimestamp
import sk.simondev.tabula.design.*
import sk.simondev.tabula.environment.appModel
import sk.simondev.tabula.logic.formatting.TimetableFormatter
import sk.simondev.tabula.logic.launch.SeedKind
import sk.simondev.tabula.logic.routing.RouteTable
import sk.simondev.tabula.logic.samples.DemoData
import sk.simondev.tabula.logic.samples.ScenarioLocalization
import sk.simondev.tabula.logic.state.BackupFolder
import sk.simondev.tabula.logic.state.DatabaseMutation
import sk.simondev.tabula.logic.state.restore
import sk.simondev.tabula.routing.RouteRegistry
import sk.simondev.tabula.state.AppModel
import sk.simondev.tabula.state.ApplyResult
import java.io.File

// What the app is doing, on a device without a debugger: launch, clock, store, demo data, recovery tests. Never shipped, so
// the texts are not translated.

/** The last section of Settings (debug builds). */
@Composable
fun DeveloperSettingsLink() = Section { NavigationLink({ DeveloperScreen() }) { Label(l10n("settings.developer"), "hammer") } }

/**
 * Replaces the store with a sample scenario moved to this week. The current data is written to the backup folder first
 * (Settings › Backup lists it); no backup, nothing replaced. Returns what happened.
 */
private suspend fun loadDemoData(kind: SeedKind, model: AppModel): String {
    val current = model.database
    val demo = DemoData.database(kind, model.today, model.now)
    if (model.isReadOnly || current == null || demo == null) return "not loaded: the store is read-only or not loaded"
    val backup = try {
        withContext(Dispatchers.IO) { BackupFolder.write(BackupArchive.make(current, model.now), "pre-demo", BackupFolder.file(model.environment.storeDirectory)) }
    } catch (error: Exception) {
        return "backup failed, nothing replaced: $error"
    }
    val localized = ScenarioLocalization.localized(demo, model.formatter.locale.toLanguageTag())
    val result = model.apply(DatabaseMutation.restore(localized, BackupRestore.Mode.replace))
    if (result !is ApplyResult.Applied) return "not applied ($result); backup saved"
    model.flush()
    return "loaded $kind; backup $backup"
}

/** Breaks the store file, to exercise recovery. The running app keeps its copy: force-stop and open it again without editing. */
private suspend fun injectFault(model: AppModel, edit: (File) -> String): String {
    model.flush()
    return try {
        withContext(Dispatchers.IO) { edit(File(model.environment.storeDirectory, "tabula.json")) }
    } catch (error: Exception) {
        "failed: $error"
    }
}

private fun withSchemaVersion(version: Int): (File) -> String = { file ->
    file.writeText(file.readText().replaceFirst(Regex("\"schemaVersion\"\\s*:\\s*\\d+"), "\"schemaVersion\":$version"))
    "schemaVersion = $version; force-stop and open the app again"
}

@Composable
internal fun Probe(title: String, value: String, isError: Boolean = false) = Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
    Text(title, font = Font.subheadline.semibold())
    Text(value, font = Font.footnote.monospaced(), color = if (isError) Color.red else Color.secondary)
}

@Composable
fun DeveloperScreen() {
    val model = appModel
    val scope = rememberCoroutineScope()
    var confirmsOnboarding by remember { mutableStateOf(false) }
    var demoKind by remember { mutableStateOf<SeedKind?>(null) }
    var demoMessage by remember { mutableStateOf<String?>(null) }
    var faultMessage by remember { mutableStateOf<String?>(null) }
    val environment = model.environment
    val options = environment.launchOptions
    NavigationPage("Developer") {
        Form {
            Section("Launch") {
                Probe("Data source", environment.seed?.let { "seed $it" } ?: "files: ${environment.storeDirectory}")
                Probe("Launch route", RouteTable.summary(RouteRegistry.resolve(options.screen).resolution))
                options.problems.forEach { Probe("Launch argument", it, isError = true) }
            }
            Section("Clock & calendar") {
                Probe("Now", "${model.now}" + if (model.isClockFixed) " (fixed)" else "")
                Probe("Time zone", model.calendarContext.timeZone.id)
                Probe("First weekday", "${model.calendarContext.firstWeekday}")
                Probe("Locale", model.formatter.locale.toLanguageTag())
                Probe("Today", model.formatter.date(model.today, TimetableFormatter.DateStyle.full))
                Probe("Sample time 13:05", model.formatter.time(LocalTime.of(13, 5)!!))
            }
            Section("Store") {
                Probe("Phase", "${model.phase}")
                Probe("Read-only", if (model.isReadOnly) "yes" else "no")
                Probe("Banners", model.banners.joinToString())
                Probe("Last change", model.lastMutationLabel ?: "–")
                Probe("Last save", model.lastSaveOutcome?.toString() ?: "–")
                model.database?.let { database ->
                    val issues = remember(database) { database.validate() }
                    Probe("Validation", "${issues.count { it.severity == ValidationIssue.Severity.error }} errors, ${issues.count { it.severity == ValidationIssue.Severity.warning }} warnings")
                    Probe("Entities", "${database.timetables.size} timetables, ${database.subjects.size} subjects, ${database.lessons.size} lessons, ${database.overrides.size} overrides")
                    Probe("Latest HLC", "${database.latestTimestamp}")
                }
            }
            Section("Demo data", "Replaces all data. Your data is backed up first: Settings › Backup › Automatic copies.") {
                listOf(SeedKind.secondary to "High school", SeedKind.university to "University", SeedKind.elementary to "Elementary").forEach { (kind, name) ->
                    key(kind) { ButtonRow(name, { demoKind = kind }) }
                }
                demoMessage?.let { Probe("Result", it) }
            }
            Section("Actions") { ButtonRow("Show onboarding again (finishing it adds a timetable)", { confirmsOnboarding = true }) }
            if (environment.seed == null) Section("Recovery tests") {
                fun run(edit: (File) -> String) { scope.launch { faultMessage = injectFault(model, edit) } }
                ButtonRow("Corrupt tabula.json (then force-stop and open → restore banner)", {
                    run { file ->
                        file.writeText("{ this is not json")
                        "corrupted; backup present: " + if (File(file.parentFile, "tabula.backup.json").exists()) "yes → expect the restore banner" else "NO → expect the blocking error screen"
                    }
                })
                ButtonRow("Mark tabula.json as schema v99 (→ read-only banner)", { run(withSchemaVersion(99)) })
                ButtonRow("Set tabula.json back to schema v1 (→ editable)", { run(withSchemaVersion(1)) })
                faultMessage?.let { Probe("Result", it) }
            }
            ReminderDebugSection()
            LiveActivityDebugSection()
        }
    }
    ConfirmationDialog(
        "Show onboarding again?", confirmsOnboarding, { confirmsOnboarding = false },
        actions = listOf(AlertAction("Show onboarding", AlertAction.Role.Destructive) { model.apply(DatabaseMutation.settings { it.copy(onboardingCompletedAt = null) }) }),
    )
    ConfirmationDialog(
        "Replace all data with demo data?", demoKind != null, { demoKind = null },
        "A backup of your data is written first; restore it from Settings › Backup (attachment files are not in backups and are not restored). " +
            "With sync on, the demo data syncs to your other devices too.",
        demoKind.let { kind -> listOf(AlertAction("Back Up and Replace", AlertAction.Role.Destructive) { if (kind != null) scope.launch { demoMessage = loadDemoData(kind, model) } }) },
    )
}
