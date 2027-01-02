import Foundation
import Testing
@testable import TimetableCore

/// Review point 8: Slovak and Czech inflect ("Zápočet z fyziky" names "Fyzika"); stems only when words find nothing.
extension ICSSingleEventsTests {
    @Test func examSubjectByWordStems() {
        func index(_ title: String, _ names: [String]) -> String? {
            ICSImportResult.examSubject(title, in: names.map { ShareSubject(name: $0, color: PalettePack.classic.colors[0].value) }).map { names[$0] }
        }
        #expect(index("Zápočet z fyziky", ["Fyzika", "Matematika"]) == "Fyzika")
        #expect(index("Skúška z matematiky", ["Matematika", "Matematika 2"]) == "Matematika")
        #expect(index("Zkouška z chemie", ["Chémia", "Fyzika"]) == "Chémia")
        #expect(index("Dejepisná exkurzia – test", ["Dejepis"]) == nil)          // "-ná" is no case ending
        #expect(index("Písomka z dejepisu", ["Dejepis"]) == "Dejepis")
        #expect(index("Skúška z práva", ["Právo", "Pravdepodobnosť"]) == "Právo")
        #expect(index("Zápočet z informatiky", ["Informatika", "Informačné systémy"]) == "Informatika")
        #expect(index("Zápočet z fyziky", ["Fyzika", "Fyzikálna chémia"]) == "Fyzika")
        // Review of the stem rule: no case ending, no subject.
        #expect(index("Ekonomika podniku skúška", ["Ekonómia"]) == nil)
        #expect(index("Physical Education test", ["Physics"]) == nil)
        #expect(index("Historic Preservation exam", ["History"]) == nil)
        #expect(index("Test z biológii", ["Biológia", "Biologie"]) == nil)       // two stems: no guess
        #expect(index("Skúška z fyziky", ["Fyzika", "Fyzikum"]) == "Fyzika")      // "-um" is no nominative ending here
        #expect(index("Skúška z fyziológie", ["Fyzika"]) == nil)                  // "fyzi" + too many other letters
        #expect(index("Test z dejín", ["Dejepis"]) == nil)
        #expect(index("Fyzika skúška", ["Fyzika", "Fyzikum"]) == "Fyzika")       // a whole word wins before stems
        #expect(index("Test z IT", ["IT", "ITT"]) == nil)
        #expect(index("Fyzikálna chémia – test", ["Fyzika"]) == nil)             // "fyzikalna": 3 more letters is another word
    }
}
