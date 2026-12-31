// Settings › Backup (Phase 6 S2, PHASE6_PLAN decision 5).
//
//   Export Backup           ShareLink of a `.tabulabackup` written from the in-memory snapshot when the page appears;
//                           if that fails, a Try Again row prepares it again (Phase 10 U14)
//   Restore from Backup…    fileImporter → BackupImport (verified, nothing changed on failure) → confirmation dialog:
//                           Merge (default) / Replace… → destructive alert naming what is replaced and where the
//                           automatic pre-restore copy is kept → copy written to `<store>/Backups` FIRST (both modes),
//                           then applied and saved; the result alert waits for the save and says when it failed
//                           (Phase 10 B7); the export file is rebuilt afterwards
//   Automatic copies        the archives in `<store>/Backups` (pre-restore, pre-import, pre-migration), each shareable;
//                           the newest `BackupFolder.keepPerLabel` per kind are kept (Phase 10 B11)
//
// HIG: file management (system share sheet + document picker), alerts (destructive button + Cancel, plain-word errors
// that say nothing was changed), settings (one pushed page). No UTType is declared: the file is shared and picked as
// plain data and validated on import (`.data` picker), so a wrong file gets "This file isn't a Tabula backup".
// Attachment files are not in a backup (BackupArchive format 1): the footer says so (RISKS #56).
// Privacy (DATA_MAP G5): the footer says the file holds grades and absences and is not encrypted. The export file in the
// temporary folder is protected `completeUnlessOpen` (unreadable while locked, except by a share already reading it)
// and removed when the page closes and before a new one is written, so no readable copy stays behind.
// APIs: ShareLink(item:label:) (URL is Transferable, iOS 16), View.fileImporter(isPresented:allowedContentTypes:
//       onCompletion:) (security-scoped URL, ENVIRONMENT §22), View.confirmationDialog(_:isPresented:titleVisibility:
//       presenting:actions:message:), View.alert(_:isPresented:presenting:actions:message:), UTType.data.
import SwiftUI
import TimetableCore
import TimetableUI
import UniformTypeIdentifiers

struct SettingsBackupView: View {
    @Environment(AppModel.self) private var model
    @State private var exportURL: URL?
    @State private var exportFailed = false
    @State private var automatic: [BackupFolder.Entry] = []
    @State private var importing = false
    @State private var picked: PickedBackup?
    @State private var confirmingReplace: PickedBackup?
    @State private var result: RestoreResult?
    /// A restore was applied and its save is running: the result alert waits for it (B7).
    @State private var restoring = false

    var body: some View {
        Form {
            Section {
                if let exportURL {
                    ShareLink(item: exportURL) {
                        Label { Text("settings.backup.export") } icon: { Image(systemName: "square.and.arrow.up") }
                    }
                } else {
                    LabeledContent {
                        if !exportFailed { ProgressView() }
                    } label: {
                        Label { Text("settings.backup.export") } icon: { Image(systemName: "square.and.arrow.up") }
                    }
                    .foregroundStyle(.secondary)
                    if exportFailed {
                        // U14: a failed export can be retried here (it used to need leaving and reopening the page).
                        Button { Task { await prepareExport() } } label: {
                            Label { Text("settings.backup.export.retry") } icon: { Image(systemName: "arrow.clockwise") }
                        }
                    }
                }
                Button { importing = true } label: {
                    Label { Text("settings.backup.restore") } icon: { Image(systemName: "arrow.down.doc") }
                }
                .disabled(model.isReadOnly || model.database == nil || restoring)
            } footer: {
                VStack(alignment: .leading, spacing: 8) {
                    if exportFailed { Text("settings.backup.export.failedRetry") }
                    Text("settings.backup.footer")
                }
            }
            if !automatic.isEmpty {
                Section {
                    ForEach(automatic) { entry in
                        ShareLink(item: entry.url) {
                            Label {
                                Text(verbatim: date(entry.createdAt, .abbreviated))
                            } icon: {
                                Image(systemName: "clock.arrow.circlepath")
                            }
                        }
                    }
                } header: {
                    Text("settings.backup.automatic.header")
                } footer: {
                    Text("settings.backup.automatic.footer")
                }
            }
        }
        .readableWidth()   // one readable column on wide screens (ADAPTIVE_LAYOUT.md)
        .navigationTitle(Text("settings.backup.title"))
        .task { await prepareExport() }
        .onDisappear { removeExportFiles() }
        .fileImporter(isPresented: $importing, allowedContentTypes: [.data]) { pick($0) }
        .confirmationDialog(Text("settings.backup.mode.title"), isPresented: isPresented($picked),
                            titleVisibility: .visible, presenting: picked) { backup in
            Button("settings.backup.mode.merge") { restore(backup, mode: .merge) }
            Button("settings.backup.mode.replace", role: .destructive) { confirmingReplace = backup }
            Button("editor.common.cancel", role: .cancel) {}
        } message: { backup in
            Text(verbatim: model.renderer.format(key: "settings.backup.mode.message", arguments: [.text(date(backup.createdAt))]))
        }
        .alert(Text("settings.backup.replace.title"), isPresented: isPresented($confirmingReplace),
               presenting: confirmingReplace) { backup in
            Button("settings.backup.replace.confirm", role: .destructive) { restore(backup, mode: .replace) }
            Button("editor.common.cancel", role: .cancel) {}
        } message: { backup in
            Text(verbatim: model.renderer.format(key: "settings.backup.replace.message", arguments: [.text(date(backup.createdAt))]))
        }
        .alert(result?.titleKey ?? "", isPresented: isPresented($result), presenting: result) { _ in
            Button("editor.warnings.ok") {}
        } message: { result in
            Text(result.messageKey)
        }
    }

    // MARK: Export

    private func prepareExport() async {
        exportFailed = false   // a retry shows the progress row again
        automatic = BackupFolder.entries(in: model.environment.backupDirectory)
        guard let database = model.database else { exportFailed = true; return }
        let day = model.today
        let name = String(format: "Tabula %04d-%02d-%02d.%@", day.year, day.month, day.day, BackupFolder.fileExtension)
        let url = FileManager.default.temporaryDirectory.appendingPathComponent(name)
        removeExportFiles()
        do {
            try BackupArchive.make(from: database, createdAt: model.now).encoded()
                .write(to: url, options: [.atomic, .completeFileProtectionUnlessOpen])
            exportURL = url
        } catch {
            exportFailed = true
        }
    }

    /// Deletes every export file in the temporary folder (also ones left by a crash or an older build).
    private func removeExportFiles() {
        let temp = FileManager.default.temporaryDirectory
        let items = (try? FileManager.default.contentsOfDirectory(at: temp, includingPropertiesForKeys: nil)) ?? []
        for item in items where item.pathExtension == BackupFolder.fileExtension { try? FileManager.default.removeItem(at: item) }
    }

    // MARK: Restore

    private func pick(_ selection: Result<URL, Error>) {
        guard case .success(let url) = selection else {
            result = .problem("settings.backup.error.unreadable")
            return
        }
        let scoped = url.startAccessingSecurityScopedResource()
        defer { if scoped { url.stopAccessingSecurityScopedResource() } }
        do throws(BackupImportProblem) {
            let (manifest, database) = try BackupImport.read(contentsOf: url)
            picked = PickedBackup(createdAt: manifest.createdAt, database: database)
        } catch {
            result = .problem(LocalizedStringKey(error.messageKey))
        }
    }

    private func restore(_ backup: PickedBackup, mode: BackupRestore.Mode) {
        // The automatic copy is written before anything changes, in both modes (a merge can also change or delete
        // items: newer clocks, tombstones); no copy → no restore.
        guard let current = model.database,
              (try? BackupFolder.write(.make(from: current, createdAt: model.now), label: "pre-restore",
                                       in: model.environment.backupDirectory)) != nil else {
            result = .problem("settings.backup.error.copyFailed")
            return
        }
        automatic = BackupFolder.entries(in: model.environment.backupDirectory)
        switch model.apply(.restore(backup.database, mode: mode)) {
        case .applied:
            exportURL = nil
            restoring = true
            Task {
                // B7: "Backup Restored" only once the restored data is on disk; a failed save says so instead (the
                // data stays in memory and the store's save banner and retry apply, AppModel).
                let saved = await model.flushForSync()
                restoring = false
                if saved {
                    result = RestoreResult(titleKey: "settings.backup.done.title",
                                           messageKey: mode == .merge ? "settings.backup.done.merged" : "settings.backup.done.replaced")
                } else {
                    result = RestoreResult(titleKey: "settings.backup.notSaved.title", messageKey: "settings.backup.notSaved.message")
                }
                await prepareExport()  // Export must share the restored data
            }
        case .rejected, .readOnly, .failed:
            result = .problem("settings.backup.error.apply")
        }
    }

    private func date(_ value: Date, _ style: Date.FormatStyle.DateStyle = .long) -> String {
        value.formatted(Date.FormatStyle(date: style, time: .shortened, locale: model.formatter.locale,
                                         timeZone: model.calendarContext.timeZone))
    }

    private func isPresented<Value>(_ binding: Binding<Value?>) -> Binding<Bool> {
        Binding(get: { binding.wrappedValue != nil }, set: { if !$0 { binding.wrappedValue = nil } })
    }
}

/// A verified backup waiting for the user's choice.
private struct PickedBackup {
    let createdAt: Date
    let database: TabulaDatabase
}

/// The alert after a restore attempt.
private struct RestoreResult {
    let titleKey: LocalizedStringKey
    let messageKey: LocalizedStringKey

    static func problem(_ messageKey: LocalizedStringKey) -> RestoreResult {
        RestoreResult(titleKey: "settings.backup.error.title", messageKey: messageKey)
    }
}
