#if DEBUG // ScenarioLocalization's tables exist only in DEBUG builds
import Foundation
import Testing
import TimetableCore
@testable import TimetableUI

@Suite("ScenarioLocalization")
struct ScenarioLocalizationTests {
    static let databases = [SampleScenarios.blank(), SampleScenarios.elementary(), SampleScenarios.secondary().database,
                            SampleScenarios.university()]
    static let languages = ["sk"] + ScenarioTranslations.tables.keys.sorted()

    @Test func languageResolution() {
        #expect(ScenarioLocalization.language(for: "sr-Latn") == "sr-Latn")
        #expect(ScenarioLocalization.language(for: "zh-Hans") == "zh-Hans")
        #expect(ScenarioLocalization.language(for: "sk") == "sk")
        #expect(ScenarioLocalization.language(for: "en-GB") == "en")
        #expect(ScenarioLocalization.language(for: "de_AT") == "de")
        #expect(ScenarioLocalization.language(for: "pt") == "en")
        #expect(ScenarioLocalization.language(for: nil) == "en")
        #expect(Set(Self.languages) == ["sk", "en", "cs", "pl", "hu", "ro", "de", "fr", "uk", "sr", "sr-Latn", "ja", "zh-Hans"])
    }

    @Test func slovakIsByteIdentical() throws {
        for db in Self.databases {
            #expect(try ScenarioLocalization.localized(db, language: "sk").encoded() == db.encoded())
        }
    }

    @Test func serbianLatinIsTransliterated() throws {
        #expect(ScenarioTranslations.latin("Ђурић, Љиљана, Њива, Џеп, ШЧЖЋ") == "Đurić, Ljiljana, Njiva, Džep, ŠČŽĆ")
        let latin = try #require(ScenarioTranslations.tables["sr-Latn"])
        #expect(latin.values.allSatisfy { !$0.unicodeScalars.contains { (0x0400...0x04FF).contains($0.value) } })
    }

    /// Every lettered text of every scenario has a translation, only text changes, and the result stays valid.
    @Test(arguments: languages)
    func completeAndOnlyText(language: String) throws {
        let table = ScenarioTranslations.tables[language] ?? [:]
        for db in Self.databases {
            var missing: [String] = []
            _ = ScenarioLocalization.mapText(db) { text in
                if language != "sk", text.contains(where: \.isLetter), table[text] == nil { missing.append(text) }
                return text
            }
            #expect(missing.isEmpty, "\(language): \(missing)")
            let localized = ScenarioLocalization.localized(db, language: language)
            // Blank out every text field: what remains (IDs, dates, times, structure) must be identical.
            #expect(ScenarioLocalization.mapText(localized) { _ in "" } == ScenarioLocalization.mapText(db) { _ in "" })
            // No Slovak text left anywhere in the encoded database (catches a text field mapText misses).
            let json = String(decoding: try localized.encoded(), as: UTF8.self)
            let values = Set(table.values)   // a translation may equal another Slovak key ("MAT" → "MA" in German)
            let leaked = table.keys.filter { !values.contains($0) && json.contains("\"\($0)\"") }
            #expect(leaked.isEmpty, "\(language): \(leaked)")
            let errors = localized.validate().filter { $0.severity == .error }
            #expect(errors.isEmpty, "\(language): \(errors)")
            for subject in localized.subjects {
                #expect((subject.shortName ?? "").count <= 4, "\(language): \(subject.shortName ?? "")")
            }
        }
    }
}
#endif
