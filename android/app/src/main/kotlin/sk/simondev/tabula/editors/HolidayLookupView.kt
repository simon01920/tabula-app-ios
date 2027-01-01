package sk.simondev.tabula.editors

import android.icu.text.Collator
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import sk.simondev.tabula.core.calendar.LocalDateRange
import sk.simondev.tabula.core.calendar.Weekday
import sk.simondev.tabula.core.holidays.HolidayCandidate
import sk.simondev.tabula.core.holidays.HolidayLookup
import sk.simondev.tabula.core.holidays.HolidayRequest
import sk.simondev.tabula.core.imports.ImportText
import sk.simondev.tabula.core.model.BreakKind
import sk.simondev.tabula.design.*
import sk.simondev.tabula.logic.network.HttpsFetch
import sk.simondev.tabula.environment.appModel
import sk.simondev.tabula.logic.editors.HolidayLookupModel
import sk.simondev.tabula.logic.editors.TermsDraft
import sk.simondev.tabula.logic.formatting.TimetableFormatter.ContextualDateStyle
import sk.simondev.tabula.logic.theme.AppSymbol
import sk.simondev.tabula.state.AppModel
import java.io.IOException
import java.util.Locale

// "Find Holidays" (STUDENT_TOOLS.md §1; route `holidays.lookup`), pushed from the holidays section of the Terms & Holidays editor. Country (from the
// device region) and region → Find Holidays → public and school holidays with ticks → "Add N Holidays" appends them to the editor's draft; the
// editor's Save stores them. State: `HolidayLookupModel`; this page sends its requests, all at once, until the model wants no more. Leaving the page
// drops the answers.

private const val maxBytes = 2 * 1024 * 1024

@Composable
fun HolidayLookupView(initial: () -> HolidayLookupModel, onAdd: (List<HolidayCandidate>) -> Unit) {
    val model = appModel
    val dismiss = LocalDismiss.current
    var lookup by remember { mutableStateOf(initial()) }
    fun name(country: String) = Locale.Builder().setRegion(country).build().getDisplayCountry(model.formatter.locale).ifEmpty { country }
    val countryName = lookup.country?.let(::name)
    val notSet = l10n("holidays.notSet")

    LaunchedEffect(lookup.country) {
        val request = lookup.regionsRequest
        if (lookup.regions.isEmpty() && request != null) {
            val answer = answers(listOf(request))[request]
            lookup = lookup.receivingRegions(answer, request)
        }
    }
    val isLoading = lookup.phase == HolidayLookupModel.Phase.loading
    LaunchedEffect(isLoading) {
        if (!isLoading) return@LaunchedEffect
        var step = lookup.finding()
        lookup = step.model
        while (step.requests.isNotEmpty()) {
            val requests = step.requests
            val answers = answers(requests)
            step = lookup.receiving(answers, requests)
            lookup = step.model
        }
    }

    NavigationPage(l10n("holidays.title"), bottomBar = if (lookup.candidates.isEmpty()) null else ({
        Button(
            model.renderer.format("holidays.add", lookup.selected.size), { onAdd(lookup.selected); dismiss() },
            Modifier.padding(horizontal = 16.dp, vertical = 12.dp).fillMaxWidth().heightIn(min = 50.dp), style = ButtonStyle.BorderedProminent,
            enabled = lookup.selected.isNotEmpty(),
        )
    })) {
        Form {
            Section(footer = l10n("holidays.footer")) {
                val title = l10n("holidays.country")
                NavigationLink({
                    val rows = remember {
                        val collator = Collator.getInstance(model.formatter.locale)
                        HolidayLookup.countries.map { Choice(it, name(it)) }.sortedWith { a, b -> collator.compare(a.name, b.name) }
                    }
                    HolidayChoiceList(title, rows, lookup.country) { code -> if (code != null) lookup = lookup.selectingCountry(code) }
                }) { LabeledContent(title, countryName ?: notSet) }
                if (lookup.regions.isNotEmpty()) {
                    val region = l10n("holidays.region")
                    NavigationLink({
                        HolidayChoiceList(region, listOf(Choice(null, notSet)) + lookup.regions.map { Choice(it.code, it.name, it.depth) }, lookup.region) {
                            lookup = lookup.selectingRegion(it)
                        }
                    }) { LabeledContent(region, lookup.regions.firstOrNull { it.code == lookup.region }?.name ?: notSet) }
                }
                val canFind = lookup.country != null && !isLoading
                TapRow({ lookup = lookup.finding().model }, TallTapRow, canFind) {   // `loading` starts the requests (above)
                    Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
                        Label(l10n("holidays.title"), "magnifyingglass", Modifier.weight(1f), color = if (canFind) Color.ink else Color.tertiary)
                        if (isLoading) ProgressView()
                    }
                }
            }
            if (lookup.notices.isNotEmpty()) Section {
                for (notice in lookup.notices) Label(
                    if (notice == HolidayLookupModel.Notice.noSchool) model.renderer.format(notice.l10nKey, countryName.orEmpty()) else l10n(notice.l10nKey),
                    AppSymbol.info,
                )
            }
            for ((kind, header) in listOf(BreakKind.holiday to "holidays.public", BreakKind.vacation to "holidays.school")) {
                val holidays = lookup.candidates(kind)
                if (holidays.isNotEmpty()) Section(header = l10n(header)) {
                    for (holiday in holidays) key(holiday.id) { HolidayRow(holiday, lookup.region != null) { lookup = lookup.toggling(holiday.id) } }
                }
            }
            if (lookup.phase == HolidayLookupModel.Phase.loaded) Section(footer = l10n("holidays.results.footer")) {}
        }
    }
}

/** A checklist row (multi-select): the whole row is the target, the circle shows the state. */
@Composable
private fun HolidayRow(holiday: HolidayCandidate, hasRegion: Boolean, onToggle: () -> Unit) {
    val model = appModel
    val isOn = holiday.isSelected || holiday.isAlreadyAdded
    TapRow(onToggle, TallTapRow.semantics { selected = holiday.isSelected }, !holiday.isAlreadyAdded, Role.Checkbox) {
        Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
            Icon(if (isOn) "checkmark.circle.fill" else "circle", Modifier.clearAndSetSemantics {}, Font.title3, if (holiday.isSelected) Color.ink else Color.secondary)
            Column(Modifier.weight(1f), Arrangement.spacedBy(2.dp)) {
                Text(holiday.name, color = Color.primary)
                Text(dates(holiday.range, model), font = Font.subheadline, color = Color.secondary)
                if (holiday.isAlreadyAdded) Text(l10n("holidays.added"), font = Font.footnote, color = Color.secondary)
                else if (holiday.isRegional && (!hasRegion || !holiday.isSelected)) Text(l10n("holidays.regional"), font = Font.footnote, color = Color.secondary)
            }
        }
    }
}

private fun dates(range: LocalDateRange, model: AppModel): String =
    if (range.dayCount == 1) model.formatter.contextualDate(range.start, model.today, ContextualDateStyle.abbreviated) else model.formatter.dateRange(range)

/** Sends all requests at once; one that fails is missing in the result. */
private suspend fun answers(requests: List<HolidayRequest>): Map<HolidayRequest, ByteArray> = coroutineScope {
    requests.map { request ->
        async {
            try {
                request to HttpsFetch.data(request.url, maxBytes)
            } catch (_: IOException) {
                null
            }
        }
    }.awaitAll().filterNotNull().toMap()
}

/** The lookup for [draft]'s timetable: device region, app language, and the breaks that already apply. */
fun holidayLookup(draft: TermsDraft, model: AppModel): HolidayLookupModel {
    val global = model.database?.breaks.orEmpty().filter { !it.isDeleted && it.timetableID == null }
    val locale = model.environment.locale()
    return HolidayLookupModel.of(
        locale.country, locale.language, model.today, model.timetables.firstOrNull { it.id == draft.timetableID }?.enabledDays ?: Weekday.workweek,
        (draft.breaks + global).map { it.range },
    )
}

private class Choice(val id: String?, val name: String, val depth: Int = 0)

/** A searchable list with one choice (countries, regions); choosing goes back. */
@Composable
private fun HolidayChoiceList(title: String, rows: List<Choice>, selected: String?, onChoose: (String?) -> Unit) {
    val dismiss = LocalDismiss.current
    var query by remember { mutableStateOf("") }
    val prompt = l10n("system.search")
    val shown = remember(query, rows) { ImportText.fold(query).let { needle -> if (needle.isEmpty()) rows else rows.filter { needle in ImportText.fold(it.name) } } }
    NavigationPage(title) {
        GroupedList {
            section(background = Color.Transparent) { SearchField(query, { query = it }, prompt) }
            rows(shown, { it.id.orEmpty() }) { row ->
                CheckRow(row.id == selected, { onChoose(row.id); dismiss() }) { Box(Modifier.padding(start = (row.depth * 20).dp)) { Text(row.name) } }
            }
        }
    }
}
