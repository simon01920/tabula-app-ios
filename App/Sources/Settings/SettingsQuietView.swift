// Settings › Reminders › Quiet During Lessons (route `settings.quiet`, STUDENT_TOOLS.md §2): the switch (the planner moves
// reminders to the lesson's end) and the steps for a Focus, because an app can turn on neither Silent mode nor a Focus.
// HIG: toggles.md, managing-notifications.md, writing.md (say what the app cannot do).
import SwiftUI
import TimetableCore
import TimetableUI

struct SettingsQuietView: View {
    @Environment(AppModel.self) private var model

    var body: some View {
        Form {
            Section {
                Toggle(isOn: Binding(get: { model.settings.quietDuringLessons == true },
                                     set: { value in model.apply(.settings { $0.quietDuringLessons = value ? true : nil }) })) {
                    Text("settings.quiet.toggle")
                }
                .frame(minHeight: 44)
                .disabled(model.isReadOnly)
            } footer: {
                Text("settings.quiet.footer")
            }
            Section {
                Text("settings.quiet.focus.intro")
                Label { Text("settings.quiet.focus.step1") } icon: { Image(systemName: "1.circle") }
                Label { Text("settings.quiet.focus.step2") } icon: { Image(systemName: "2.circle") }
                #if TABULA_APP_INTENTS   // the filter exists only with App Intents metadata (RISKS #19)
                Label { Text("settings.quiet.focus.step3") } icon: { Image(systemName: "3.circle") }
                #endif
            } header: {
                Text("settings.quiet.focus.header")
            }
        }
        .readableWidth()   // one readable column on wide screens (ADAPTIVE_LAYOUT.md)
        .navigationTitle(Text("settings.quiet.title"))
        .navigationBarTitleDisplayMode(.inline)
    }
}
