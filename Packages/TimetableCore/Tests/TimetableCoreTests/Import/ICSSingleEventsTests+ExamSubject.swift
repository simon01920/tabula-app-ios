import Foundation
import Testing
@testable import TimetableCore

/// Review F3: a tie on word count gives no subject; a name of 2 letters or fewer must be the whole title.
extension ICSSingleEventsTests {
    @Test func examSubjectTiesAndShortNames() {
        let subjects = ["Fyzika", "Chémia", "IT", "M", "Fyzikálna chémia", "Anglický jazyk", "Nemecký jazyk"]
            .map { ShareSubject(name: $0, color: PalettePack.classic.colors[0].value) }
        let cases: [(String, Int?)] = [
            ("Fyzika a chémia – test", nil), ("Fyzikálna chémia test", 4), ("Chémia skúška", 1),
            ("IT test", nil), ("it", 2), ("M skúška", nil), ("Test z M", nil), ("m", 3),
            ("Anglický jazyk test", 5), ("Anglický jazyk a nemecký jazyk skúška", nil), ("Jazyk test", nil),
        ]
        for (title, expected) in cases { #expect(ICSImportResult.examSubject(title, in: subjects) == expected, "\(title)") }
    }
}
