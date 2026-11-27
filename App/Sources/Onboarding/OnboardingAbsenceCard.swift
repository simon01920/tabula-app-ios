// The optional absence choice on the school-type step (A2; human update 2026-11-27), shown once a school type is
// chosen, below the choices. Skippable: Continue works without touching it (the school type's defaults then apply).
//   University (on by default): "Absence tracking is on." + allowed absences per course (stepper from the suggested 2),
//     "Lectures are mandatory" (off → lectures are not tracked), "Different for lectures" (→ a lecture stepper), and
//     a clear "Don't Track Absences" button (switches it off; "Track Absences" turns it back on).
//   Everyone else: one optional "Track missed lessons" switch.
// The note says it is a personal tracking setting, not the school's rule. Any change is stored as the user's own
// preferences when onboarding finishes (`OnboardingDraft.absences`), so a later school-type change keeps them.
// HIG: onboarding.md (brief, defaults over setup, skippable), toggles.md, buttons.md.
import SwiftUI
import TimetableCore
import TimetableUI

struct OnboardingAbsenceCard: View {
    @Bindable var flow: OnboardingFlow

    private var settings: AbsenceSettings { flow.draft.shownAbsences }

    private func update(_ edit: (inout AbsenceSettings) -> Void) {
        var next = settings
        edit(&next)
        flow.draft.absences = next
    }

    var body: some View {
        OnboardingCard {
            OnboardingSectionHeader(title: "onboarding.absences.header")
            if flow.draft.profile?.effective == .university {
                university
            } else {
                Toggle(isOn: Binding(get: { settings.isEnabled }, set: { on in update { $0.isEnabled = on } })) {
                    Text("settings.absences.enabled").fixedSize(horizontal: false, vertical: true)
                }
                .frame(minHeight: 44)
            }
            Text("absences.allowance.note")
                .font(.footnote)
                .foregroundStyle(.secondary)
                .fixedSize(horizontal: false, vertical: true)
        }
    }

    @ViewBuilder private var university: some View {
        if settings.isEnabled {
            Text("onboarding.absences.on").fixedSize(horizontal: false, vertical: true)
            // Reuses the Settings rows: one source for the wording and the rules.
            AbsenceAllowanceRows(settings: settings) { edit in update(edit) }
            Button {
                update { $0.isEnabled = false }
            } label: {
                Text("onboarding.absences.dontTrack")
                    .frame(maxWidth: .infinity, minHeight: 44, alignment: .leading)
                    .contentShape(Rectangle())
            }
        } else {
            Text("onboarding.absences.off").fixedSize(horizontal: false, vertical: true)
            Button {
                update { $0.isEnabled = true }
            } label: {
                Text("onboarding.absences.track")
                    .frame(maxWidth: .infinity, minHeight: 44, alignment: .leading)
                    .contentShape(Rectangle())
            }
        }
    }
}
