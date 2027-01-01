// Settings root (Phase 4U U5a, R3): one grouped Form in four groups (Timetable, Notifications, General, About & Feedback),
// plus iCloud (Phase 6 S1, `CloudSyncSettingsSection` in Sync/CloudSyncViews.swift) after General.
// Every row PUSHES inside this NavigationStack (HIG modality: a sheet is for a self-contained task, not for browsing a
// hierarchy); the only sheet is the create flow "Add Another Timetable…". Sub-pages: SettingsCalendarView (Date & Time),
// SettingsColoursView (Colors), SettingsRemindersView, SettingsLiveActivitiesView, SettingsAboutView. The timetable
// editors (Subjects, Bell schedule, Terms, timetable settings, Manage timetables) are U5b's views, pushed in their
// embedded mode (no own stack; Back leaves). Every write goes through `model.apply(.settings { … })`.
// Keep the type name `SettingsRootView` and its no-argument init (the app shell uses it) and keep
//     #if DEBUG
//     DeveloperSettingsLink()
//     #endif
// as the last section.
// Field rule: a row with nothing to show is absent (no active timetable → the timetable rows; no bell schedule → no
// period count; no App Store listing → no Rate row). "Lessons are called" is not a setting of its own: the wording follows
// School type (ProfilePreset terminology), so it is not a row.
// APIs: NavigationStack, Form, Section, Picker(selection:content:label:), NavigationLink(destination:label:),
//       LabeledContent, Label(title:icon:), View.sheet(isPresented:content:), EnvironmentValues.openURL,
//       UIApplication.openSettingsURLString (UIKit, iOS 8+).
import SwiftUI
import TimetableCore
import TimetableUI
import UIKit

struct SettingsRootView: View {
    @Environment(AppModel.self) private var model
    @Environment(LiveActivityController.self) private var liveActivities
    @Environment(CalendarLinkSync.self) private var calendarLinks
    @Environment(EduPageSync.self) private var edupage
    @Environment(MAISSync.self) private var mais
    private var maisName: String? { (mais.connection.timetable?.university ?? mais.connection.student?.university)?.name }
    @Environment(AISSync.self) private var ais
    @Environment(\.openURL) private var openURL
    @State private var addingTimetable = false
    @State private var importing = false
    /// U16: the timetable emoji's frame grows with Dynamic Type (a fixed 29 pt clipped it at AX5).
    @ScaledMetric(relativeTo: .body) private var emojiSide: CGFloat = 29

    var body: some View {
        NavigationStack {
            Form {
                timetableSection
                notificationsSection
                generalSection
                CloudSyncSettingsSection()
                proSection
                Section {
                    NavigationLink { SettingsBackupView() } label: {
                        SettingsRowLabel("settings.backup.title", symbol: "externaldrive.fill", color: .green)
                    }
                }
                Section {
                    NavigationLink { SettingsAboutView() } label: {
                        SettingsRowLabel("settings.aboutfeedback.title", symbol: "info.circle.fill", color: .gray)
                    }
                }
                #if DEBUG
                DeveloperSettingsLink()
                #endif
            }
            // One readable column on wide screens; unchanged on iPhone. On the Form, not the stack: safe-area padding on
            // the NavigationStack did not reach its pages (iPad 11" screenshot, run 43117879078). Pushed pages add it too.
            .readableWidth()
            .navigationTitle(Text("shell.tab.settings"))
            .sheet(isPresented: $addingTimetable) { NewTimetableSheet() }
            .sheet(isPresented: $importing) { ShareImportView() }
            .closesForDeepLink {   // QA fix Q6
                addingTimetable = false
                importing = false
            }
        }
    }

    // MARK: Timetable

    private var canAddTimetable: Bool {
        guard let database = model.database else { return false }
        return TimetableManagement.canAdd(to: database, limit: model.entitlements.limit(.maxTimetables))
    }

    @ViewBuilder private var timetableSection: some View {
        Section {
            if let timetable = model.activeTimetable, let database = model.database {
                NavigationLink {
                    TimetableEditorView(embedded: true)
                } label: {
                    LabeledContent {
                        if model.timetables.count >= 2 { Text("editor.timetables.active") }
                    } label: {
                        Label {
                            Text(verbatim: timetable.name)
                        } icon: {
                            if let emoji = timetable.emoji {
                                Text(verbatim: emoji).frame(width: emojiSide, height: emojiSide).accessibilityHidden(true)
                            } else {
                                SettingsIconTile(symbol: "rectangle.stack.fill", color: .blue)
                            }
                        }
                        .labelStyle(.adaptive)
                    }
                }
                NavigationLink {
                    SubjectsListView(embedded: true)
                } label: {
                    LabeledContent {
                        Text(verbatim: SettingsSummaries.subjectCount(of: timetable.id, in: database)
                            .formatted(.number.locale(model.formatter.locale)))
                    } label: {
                        SettingsRowLabel("editor.subjects.title", symbol: "books.vertical.fill", color: .indigo)
                    }
                }
                NavigationLink {
                    BellScheduleEditorView(embedded: true)
                } label: {
                    LabeledContent {
                        if let periods = SettingsSummaries.periodCount(of: timetable, in: database) {
                            Text(verbatim: model.renderer.format(key: "settings.bell.periods",
                                                                 arguments: [.integer(Int64(periods))]))
                        }
                    } label: {
                        SettingsRowLabel("settings.bell.row", symbol: "bell.fill", color: .pink)
                    }
                }
                NavigationLink {
                    TermsEditorView(embedded: true)
                } label: {
                    SettingsRowLabel("settings.terms.row", symbol: "calendar", color: .teal)
                }
                NavigationLink {
                    AbsencesSettingsView()
                } label: {
                    LabeledContent {
                        Text(model.settings.absenceSettings.isEnabled ? "settings.absences.on" : "settings.absences.off")
                    } label: {
                        SettingsRowLabel("settings.absences.title", symbol: AppSymbol.absent.name, color: .orange)
                    }
                }
            }
            if model.timetables.count >= 2 {
                NavigationLink {
                    TimetablesManagerView(embedded: true)
                } label: {
                    LabeledContent {
                        Text(verbatim: model.timetables.count.formatted(.number.locale(model.formatter.locale)))
                    } label: {
                        SettingsRowLabel("settings.timetables.manage", symbol: "square.stack.3d.up.fill", color: .gray)
                    }
                }
            }
            Button { addingTimetable = true } label: {
                Label { Text("settings.timetables.add") } icon: { Image(systemName: "plus.circle.fill") }
            }
            .disabled(!canAddTimetable)
            Button { importing = true } label: {
                Label { Text("share.import.menu") } icon: { Image(systemName: "square.and.arrow.down") }
            }
            .disabled(model.isReadOnly || model.database == nil)
        } header: {
            Text("settings.section.timetable")
        }
    }

    // MARK: Notifications

    private var notificationsSection: some View {
        Section {
            NavigationLink { SettingsRemindersView() } label: {
                LabeledContent {
                    Text(verbatim: remindersSummary)
                } label: {
                    SettingsRowLabel("settings.reminders.title", symbol: "bell.badge.fill", color: .red)
                }
            }
            NavigationLink { SettingsLiveActivitiesView() } label: {
                LabeledContent {
                    Text(LocalizedStringKey(liveActivitiesAreOn ? "settings.value.on" : "settings.value.off"))
                } label: {
                    SettingsRowLabel("settings.liveActivities.title", symbol: "timer", color: .purple)
                }
            }
        } header: {
            Text("settings.section.notifications")
        }
    }

    private var remindersSummary: String {
        let count = SettingsSummaries.enabledReminderKinds(model.database?.reminderRules ?? [])
        if count == 0 { return model.renderer.string(forKey: "settings.value.off") }
        return model.renderer.format(key: "settings.reminders.summary.on", arguments: [.integer(Int64(count))])
    }

    private var liveActivitiesAreOn: Bool {
        liveActivities.isEntitled && (liveActivities.preferences.lessonEnabled || liveActivities.preferences.examEnabled)
    }

    // MARK: General

    private var generalSection: some View {
        let current = PalettePackChoice.displayedPack(for: model.settings.palettePackID)
        return Section {
            Picker(selection: profile) {
                ForEach(ProfileChoices.offered, id: \.self) { option in
                    Text(LocalizedStringKey(DynamicL10nKeys.profile(option))).tag(option)
                }
            } label: {
                SettingsRowLabel("settings.schooltype.title", symbol: "graduationcap.fill", color: .indigo)
            }
            .disabled(model.isReadOnly)
            NavigationLink { SettingsCalendarView() } label: {
                LabeledContent {
                    Text(LocalizedStringKey(SettingsSummaries.hourCycleKey(model.settings.hourCycle)))
                } label: {
                    SettingsRowLabel("settings.datetime.row", symbol: "clock.fill", color: .blue)
                }
            }
            NavigationLink { SettingsColoursView() } label: {
                LabeledContent {
                    Text(LocalizedStringKey(current.nameKey))
                } label: {
                    SettingsRowLabel("settings.colors.title", symbol: "paintpalette.fill", color: .pink)
                }
            }
            NavigationLink { SettingsGridLayoutView() } label: {
                LabeledContent {
                    Text(LocalizedStringKey(GridLayoutStrings.nameKey(model.settings.effectiveGridLayout)))
                } label: {
                    SettingsRowLabel("settings.gridLayout.title", symbol: "square.grid.3x3.fill", color: .orange)
                }
            }
            NavigationLink { SettingsImportView() } label: {
                SettingsRowLabel("settings.import.title", symbol: "doc.viewfinder.fill", color: .cyan)
            }
            NavigationLink { SettingsSchoolConnectionView() } label: {
                LabeledContent {
                    if let host = edupage.connection?.school.host ?? calendarLinks.connection?.host ?? maisName ?? ais.connection?.university?.name { Text(verbatim: host) }
                } label: {
                    SettingsRowLabel("settings.schoolConnection.title", symbol: "link", color: .blue)
                }
            }
            Button {
                if let url = URL(string: UIApplication.openSettingsURLString) { openURL(url) }
            } label: {
                LabeledContent {
                    HStack(spacing: 4) {
                        Text(verbatim: languageName)
                        Image(systemName: "arrow.up.forward").font(.footnote.weight(.semibold)).accessibilityHidden(true)
                    }
                } label: {
                    SettingsRowLabel("settings.language.title", symbol: "globe", color: .teal)
                }
                .foregroundStyle(.primary)
            }
            .accessibilityHint(Text("settings.language.footer"))
        } header: {
            Text("settings.section.general")
        } footer: {
            Text("settings.profile.footer")
        }
    }

    private var profile: Binding<UserProfile> {
        Binding(get: { ProfileChoices.selection(for: model.settings.profile) }, set: { value in
            model.apply(.settings { $0.profile = value })
        })
    }

    /// The language the app runs in, written in that language ("Slovenčina"); nothing when the system cannot name it.
    private var languageName: String {
        let locale = model.formatter.locale
        guard let code = locale.language.languageCode?.identifier else { return "" }
        return locale.localizedString(forLanguageCode: code)?.localizedCapitalized ?? ""
    }

    // MARK: Pro

    /// One quiet status row (human decision 2026-11-02: most features are free, nothing to buy here): "Tabula Pro",
    /// the Pro badge, "Active" and "All features unlocked" while the entitlements allow everything; otherwise "Free".
    private var proSection: some View {
        let unlocked = ProFeature.allCases.allSatisfy(model.entitlements.isAllowed)
        return Section {
            LabeledContent {
                if unlocked { Text("settings.pro.active") } else { Text("settings.pro.tier.free") }
            } label: {
                Label {
                    VStack(alignment: .leading, spacing: 2) {
                        HStack(spacing: 6) {
                            Text("settings.pro.title")
                            if unlocked { ProBadge().accessibilityHidden(true) }
                        }
                        if unlocked {
                            Text("settings.pro.active.detail").font(.footnote).foregroundStyle(.secondary)
                        }
                    }
                } icon: {
                    SettingsIconTile(symbol: "star.fill", color: .purple)
                }
                .labelStyle(.adaptive)
            }
            .accessibilityElement(children: .combine)
        }
    }
}
