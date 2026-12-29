// "Find Holidays" (STUDENT_TOOLS.md §1; route `holidays.lookup`), pushed from the holidays section of the Terms & Holidays
// editor. Country (from the device region) and region → Find Holidays → public and school holidays with ticks → "Add N
// Holidays" appends them to the editor's draft; the editor's Save stores them. State: TimetableUI `HolidayLookupModel`
// (Linux-tested); this page sends its requests, all at once, until the model wants no more.
// Requests belong to `.task(id:)`: leaving the page or opening a list cancels them, coming back starts them again.
// HIG: pickers.md ("very large set of items" → a list), searching.md, entering-data.md (choices over typing), privacy.md
//      (say what is sent), loading.md, feedback.md (problems in the page, not in alerts).
// APIs: View.task(id:_:), withTaskGroup, List + View.searchable(text:), Locale.localizedString(forRegionCode:).
import SwiftUI
import TimetableCore
import TimetableUI

struct HolidayLookupView: View {
    @Binding var draft: TermsDraft
    @State private var lookup: HolidayLookupModel
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss

    init(draft: Binding<TermsDraft>, lookup: HolidayLookupModel) {
        _draft = draft
        _lookup = State(initialValue: lookup)
    }

    private static let maxBytes = 2 * 1024 * 1024
    private var countryName: String? { lookup.country.map(name(ofCountry:)) }

    var body: some View {
        Form {
            whereSection
            if !lookup.notices.isEmpty {
                Section {
                    ForEach(lookup.notices, id: \.self) { notice in
                        Label { Text(verbatim: text(notice)) } icon: { Image(AppSymbol.info) }
                    }
                }
            }
            group(.holiday, header: "holidays.public")
            group(.vacation, header: "holidays.school")
            if lookup.phase == .loaded {
                Section {} footer: { Text("holidays.results.footer") }
            }
        }
        .readableWidth()
        .navigationTitle(Text("holidays.title"))
        .navigationBarTitleDisplayMode(.inline)
        .toolbar(.hidden, for: .tabBar)   // as the editor below: re-tapping the tab would drop its edits
        .safeAreaInset(edge: .bottom) { if !lookup.candidates.isEmpty { addBar } }
        .task(id: lookup.country) {
            guard lookup.regions.isEmpty, let request = lookup.regionsRequest else { return }
            let answer = await Self.answers(to: [request])[request]
            if !Task.isCancelled { lookup.receiveRegions(answer, for: request) }
        }
        .task(id: lookup.phase == .loading) {
            guard lookup.phase == .loading else { return }
            var requests = lookup.find()
            while !requests.isEmpty {
                let answers = await Self.answers(to: requests)
                guard !Task.isCancelled else { return }
                requests = lookup.receive(answers, for: requests)
            }
        }
    }

    // MARK: Where

    private var whereSection: some View {
        Section {
            NavigationLink {
                HolidayChoiceList(titleKey: "holidays.country", rows: { countryRows }, selected: lookup.country) { country in
                    if let country { lookup.select(country: country) }
                }
            } label: {
                choiceRow("holidays.country", value: countryName)
            }
            if !lookup.regions.isEmpty {
                NavigationLink {
                    HolidayChoiceList(titleKey: "holidays.region", rows: { regionRows }, selected: lookup.region) { region in
                        lookup.select(region: region)
                    }
                } label: {
                    choiceRow("holidays.region", value: lookup.regions.first { $0.code == lookup.region }?.name)
                }
            }
            Button { _ = lookup.find() } label: {   // `.loading` starts the requests (body)
                HStack {
                    Label { Text("holidays.title") } icon: { Image(systemName: "magnifyingglass") }
                    if lookup.phase == .loading {
                        Spacer(minLength: 8)
                        ProgressView()
                    }
                }
                .frame(minHeight: 44)
            }
            .disabled(lookup.country == nil || lookup.phase == .loading)
        } footer: {
            Text("holidays.footer")
        }
    }

    private func choiceRow(_ titleKey: LocalizedStringKey, value: String?) -> some View {
        LabeledContent {
            if let value { Text(verbatim: value) } else { Text("holidays.notSet") }
        } label: {
            Text(titleKey)
        }
    }

    private var countryRows: [HolidayChoiceList.Row] {
        let locale = model.formatter.locale
        return HolidayLookup.countries.map { HolidayChoiceList.Row(id: $0, name: name(ofCountry: $0)) }
            .sorted { $0.name.compare($1.name, options: .caseInsensitive, locale: locale) == .orderedAscending }
    }

    private var regionRows: [HolidayChoiceList.Row] {
        [HolidayChoiceList.Row(id: nil, name: model.renderer.string(forKey: "holidays.notSet"))]
            + lookup.regions.map { HolidayChoiceList.Row(id: $0.code, name: $0.name, depth: $0.depth) }
    }

    private func name(ofCountry code: String) -> String {
        model.formatter.locale.localizedString(forRegionCode: code) ?? code
    }

    // MARK: Results

    private func text(_ notice: HolidayLookupModel.Notice) -> String {
        notice == .noSchool ? model.renderer.format(key: notice.l10nKey, arguments: [.text(countryName ?? "")])
            : model.renderer.string(forKey: notice.l10nKey)
    }

    @ViewBuilder private func group(_ kind: BreakKind, header: LocalizedStringKey) -> some View {
        let holidays = lookup.candidates(of: kind)
        if !holidays.isEmpty {
            Section {
                ForEach(holidays) { row($0) }
            } header: {
                Text(header)
            }
        }
    }

    /// A checklist row (multi-select): the whole row is the target, the circle shows the state. `Color.primary`, not
    /// `.primary`: inside a button the hierarchical styles are shades of the tint.
    private func row(_ holiday: HolidayCandidate) -> some View {
        Button { lookup.toggle(holiday.id) } label: {
            HStack(spacing: 12) {
                Image(systemName: holiday.isSelected || holiday.isAlreadyAdded ? "checkmark.circle.fill" : "circle")
                    .font(.title3)
                    .foregroundStyle(holiday.isSelected ? AnyShapeStyle(.tint) : AnyShapeStyle(Color.secondary))
                    .accessibilityHidden(true)
                VStack(alignment: .leading, spacing: 2) {
                    Text(verbatim: holiday.name).foregroundStyle(Color.primary)
                    Text(verbatim: dates(holiday.range)).font(.subheadline).foregroundStyle(Color.secondary)
                    if holiday.isAlreadyAdded {
                        Text("holidays.added").font(.footnote).foregroundStyle(Color.secondary)
                    } else if holiday.isRegional, lookup.region == nil || !holiday.isSelected {
                        Text("holidays.regional").font(.footnote).foregroundStyle(Color.secondary)
                    }
                }
                Spacer(minLength: 0)
            }
            .frame(minHeight: 44)
            .contentShape(Rectangle())
        }
        .disabled(holiday.isAlreadyAdded)
        .accessibilityElement(children: .combine)
        .accessibilityAddTraits(holiday.isSelected ? .isSelected : [])
    }

    private func dates(_ range: LocalDateRange) -> String {
        range.dayCount == 1 ? model.formatter.contextualDate(range.start, today: model.today, style: .abbreviated)
            : model.formatter.dateRange(range)
    }

    private var addBar: some View {
        Button {
            draft.addBreaks(lookup.selected)
            dismiss()
        } label: {
            Text(verbatim: model.renderer.format(key: "holidays.add", arguments: [.integer(Int64(lookup.selected.count))]))
                .frame(maxWidth: .infinity, minHeight: 44)
                .onInkLabel()
        }
        .buttonStyle(.borderedProminent)
        .disabled(lookup.selected.isEmpty)
        .padding(.horizontal, 16)
        .padding(.vertical, 12)
        .background(.bar)
    }

    // MARK: Transport

    /// Sends all requests at once; one that fails is missing in the result.
    private static func answers(to requests: [HolidayRequest]) async -> [HolidayRequest: Data] {
        await withTaskGroup(of: (HolidayRequest, Data?).self) { group in
            for request in requests {
                group.addTask { (request, try? await HTTPSFetch.data(from: request.url, maxBytes: maxBytes)) }
            }
            var answers: [HolidayRequest: Data] = [:]
            for await (request, data) in group { answers[request] = data }
            return answers
        }
    }
}

extension HolidayLookupModel {
    /// The lookup for `draft`'s timetable: device region, app language, and the breaks that already apply.
    @MainActor init(draft: TermsDraft, model: AppModel) {
        let timetable = model.timetables.first { $0.id == draft.timetableID }
        let global = (model.database?.breaks ?? []).filter { !$0.isDeleted && $0.timetableID == nil }
        self.init(deviceRegion: model.environment.locale().region?.identifier,
                  language: Bundle.main.preferredLocalizations.first ?? "en", today: model.today,
                  enabledDays: timetable?.enabledDays ?? Weekday.workweek, existing: (draft.breaks + global).map(\.range))
    }
}

/// A searchable list with one choice (countries, regions); choosing goes back.
private struct HolidayChoiceList: View {
    struct Row: Identifiable {
        let id: String?
        let name: String
        var depth = 0
    }

    let titleKey: LocalizedStringKey
    /// Built by this page only: a `NavigationLink` makes its destination each time the row is drawn.
    let rows: () -> [Row]
    let selected: String?
    let onChoose: (String?) -> Void
    @Environment(\.dismiss) private var dismiss
    @State private var query = ""

    var body: some View {
        List(query.isEmpty ? rows() : rows().filter { $0.name.localizedStandardContains(query) }) { row in
            Button {
                onChoose(row.id)
                dismiss()
            } label: {
                HStack {
                    Text(verbatim: row.name).foregroundStyle(Color.primary)
                    Spacer(minLength: 8)
                    if row.id == selected {
                        Image(systemName: "checkmark").foregroundStyle(.tint).accessibilityHidden(true)
                    }
                }
                .padding(.leading, CGFloat(row.depth) * 20)
                .frame(minHeight: 44)
                .contentShape(Rectangle())
            }
            .accessibilityAddTraits(row.id == selected ? .isSelected : [])
        }
        .searchable(text: $query)
        .readableWidth()
        .navigationTitle(Text(titleKey))
        .navigationBarTitleDisplayMode(.inline)
        .toolbar(.hidden, for: .tabBar)
    }
}
