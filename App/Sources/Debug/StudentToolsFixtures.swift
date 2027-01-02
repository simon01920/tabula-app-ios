// DEBUG fixtures of the holiday lookup and the calendar import (STUDENT_TOOLS.md), so their screenshot routes need no network.
// The holiday answers are what openholidaysapi.org sent for Slovakia, language EN, 2026-10-13…2027-10-13 (fetched 2026-12-29;
// OpenHolidays, ODbL-1.0); the regions are `Tests/Fixtures/holidays/SK-regions.json` of TimetableCore.
#if DEBUG
import SwiftUI
import TimetableCore
import TimetableUI

/// `holidays.lookup`: Slovakia, Bratislava Region, everything found.
struct HolidayLookupRouteView: View {
    @Environment(AppModel.self) private var model

    var body: some View {
        if let database = model.database, let timetable = model.activeTimetable {
            NavigationStack {   // the page alone: Add has no editor to add to
                HolidayLookupView(draft: .constant(TermsDraft(timetableID: timetable.id, database: database)),
                                  lookup: StudentToolsFixtures.lookup(enabledDays: timetable.enabledDays, today: model.today))
            }
        }
    }
}

/// `import.calendar-preview`, `import.calendar-exams`: a fixture calendar as if it had been picked in Files.
struct CalendarPreviewRouteView: View {
    var fixture = StudentToolsFixtures.calendar
    @Environment(AppModel.self) private var model

    var body: some View {
        if model.database != nil, let calendar = try? CalendarImport.parse(Data(fixture.utf8), options: .init(model: model)) {
            PhotoImportView(flow: PhotoImportModel(calendar: calendar))
        }
    }
}

enum StudentToolsFixtures {
    static func lookup(enabledDays: Set<Weekday>, today: LocalDate) -> HolidayLookupModel {
        var lookup = HolidayLookupModel(deviceRegion: "SK", language: "en", today: today, enabledDays: enabledDays, existing: [])
        if let request = lookup.regionsRequest { lookup.receiveRegions(Data(regions.utf8), for: request) }
        lookup.select(region: "SK-BL")
        let requests = lookup.find()
        let answers = requests.map { ($0, Data(($0.kind == .openHolidays(.vacation) ? school : publicHolidays).utf8)) }
        _ = lookup.receive(Dictionary(uniqueKeysWithValues: answers), for: requests)
        return lookup
    }

    /// A university semester from the seed's week on, with one all-day event (a notice in the preview).
    static let calendar = """
    BEGIN:VCALENDAR
    VERSION:2.0
    PRODID:-//Tabula//Fixture//EN
    X-WR-CALNAME:Winter Semester
    BEGIN:VEVENT
    UID:1
    SUMMARY:Linear Algebra (Lecture)
    LOCATION:A204
    DTSTART;TZID=Europe/Bratislava:20261012T080000
    DTEND;TZID=Europe/Bratislava:20261012T094000
    RRULE:FREQ=WEEKLY;UNTIL=20261221T000000Z
    END:VEVENT
    BEGIN:VEVENT
    UID:2
    SUMMARY:Linear Algebra (Seminar)
    LOCATION:B12
    DTSTART;TZID=Europe/Bratislava:20261014T100000
    DTEND;TZID=Europe/Bratislava:20261014T114000
    RRULE:FREQ=WEEKLY;UNTIL=20261221T000000Z
    END:VEVENT
    BEGIN:VEVENT
    UID:3
    SUMMARY:Programming (Lab)
    LOCATION:PC 1
    DTSTART;TZID=Europe/Bratislava:20261013T130000
    DTEND;TZID=Europe/Bratislava:20261013T144000
    RRULE:FREQ=WEEKLY;INTERVAL=2;UNTIL=20261221T000000Z
    END:VEVENT
    BEGIN:VEVENT
    UID:4
    SUMMARY:Physics
    LOCATION:Aula
    DTSTART;TZID=Europe/Bratislava:20261015T090000
    DTEND;TZID=Europe/Bratislava:20261015T103000
    RRULE:FREQ=WEEKLY;UNTIL=20261221T000000Z
    END:VEVENT
    BEGIN:VEVENT
    UID:5
    SUMMARY:Rector's Day
    DTSTART;VALUE=DATE:20261113
    END:VEVENT
    END:VCALENDAR
    """

    /// Invented events: the semester above (weekly lessons), two exams by name, a "zápočet", a one-off lecture, an exam day
    /// without a time, and the all-day holiday that stays left out (STUDENT_TOOLS.md §4.1).
    static let examCalendar = calendar.replacingOccurrences(of: "END:VCALENDAR", with: """
    BEGIN:VEVENT
    UID:6
    SUMMARY:Guest Lecture: Quantum Computing
    LOCATION:Aula
    DTSTART;TZID=Europe/Bratislava:20261119T160000
    DTEND;TZID=Europe/Bratislava:20261119T173000
    END:VEVENT
    BEGIN:VEVENT
    UID:7
    SUMMARY:Zápočet – Programming
    LOCATION:PC 1
    DTSTART;TZID=Europe/Bratislava:20261215T130000
    DTEND;TZID=Europe/Bratislava:20261215T144000
    END:VEVENT
    BEGIN:VEVENT
    UID:8
    SUMMARY:Linear Algebra – Exam
    LOCATION:A204
    DTSTART;TZID=Europe/Bratislava:20270112T090000
    DTEND;TZID=Europe/Bratislava:20270112T110000
    END:VEVENT
    BEGIN:VEVENT
    UID:9
    SUMMARY:Physics
    CATEGORIES:Exam
    LOCATION:Aula
    DTSTART;TZID=Europe/Bratislava:20270119T090000
    DTEND;TZID=Europe/Bratislava:20270119T120000
    END:VEVENT
    BEGIN:VEVENT
    UID:10
    SUMMARY:Oral Exam Programming
    DTSTART;VALUE=DATE:20270126
    END:VEVENT
    END:VCALENDAR
    """)

    private static let regions = """
    [
    {"code":"SK-BC","shortName":"BC","name":[{"language":"EN","text":"Banská Bystrica Region"}]},
    {"code":"SK-BL","shortName":"BL","name":[{"language":"EN","text":"Bratislava Region"}]},
    {"code":"SK-KI","shortName":"KI","name":[{"language":"EN","text":"Košice Region"}]},
    {"code":"SK-NI","shortName":"NI","name":[{"language":"EN","text":"Nitra Region"}]},
    {"code":"SK-PV","shortName":"PV","name":[{"language":"EN","text":"Prešov Region"}]},
    {"code":"SK-TA","shortName":"TA","name":[{"language":"EN","text":"Trnava Region"}]},
    {"code":"SK-TC","shortName":"TC","name":[{"language":"EN","text":"Trenčín Region"}]},
    {"code":"SK-ZI","shortName":"ZI","name":[{"language":"EN","text":"Žilina Region"}]}
    ]
    """

    private static let publicHolidays = """
    [
    {"startDate":"2026-11-01","endDate":"2026-11-01","type":"Public","name":[{"language":"EN","text":"All Saints’ Day"}],"regionalScope":"National","temporalScope":"FullDay","nationwide":true},
    {"startDate":"2026-11-17","endDate":"2026-11-17","type":"Public","name":[{"language":"EN","text":"Day of Struggle for Freedom and Democracy"}],"regionalScope":"National","temporalScope":"FullDay","nationwide":true},
    {"startDate":"2026-12-24","endDate":"2026-12-24","type":"Public","name":[{"language":"EN","text":"Christmas Eve"}],"regionalScope":"National","temporalScope":"FullDay","nationwide":true},
    {"startDate":"2026-12-25","endDate":"2026-12-25","type":"Public","name":[{"language":"EN","text":"Christmas Day"}],"regionalScope":"National","temporalScope":"FullDay","nationwide":true},
    {"startDate":"2026-12-26","endDate":"2026-12-26","type":"Public","name":[{"language":"EN","text":"Second Christmas Day"}],"regionalScope":"National","temporalScope":"FullDay","nationwide":true},
    {"startDate":"2027-01-01","endDate":"2027-01-01","type":"Public","name":[{"language":"EN","text":"Day of the Slovak Republic"}],"regionalScope":"National","temporalScope":"FullDay","nationwide":true},
    {"startDate":"2027-01-06","endDate":"2027-01-06","type":"Public","name":[{"language":"EN","text":"Epiphany"}],"regionalScope":"National","temporalScope":"FullDay","nationwide":true},
    {"startDate":"2027-03-26","endDate":"2027-03-26","type":"Public","name":[{"language":"EN","text":"Good Friday"}],"regionalScope":"National","temporalScope":"FullDay","nationwide":true},
    {"startDate":"2027-03-29","endDate":"2027-03-29","type":"Public","name":[{"language":"EN","text":"Easter Monday"}],"regionalScope":"National","temporalScope":"FullDay","nationwide":true},
    {"startDate":"2027-05-01","endDate":"2027-05-01","type":"Public","name":[{"language":"EN","text":"Labour Day"}],"regionalScope":"National","temporalScope":"FullDay","nationwide":true},
    {"startDate":"2027-05-08","endDate":"2027-05-08","type":"Public","name":[{"language":"EN","text":"Day of Victory over fascism"}],"regionalScope":"National","temporalScope":"FullDay","nationwide":true},
    {"startDate":"2027-07-05","endDate":"2027-07-05","type":"Public","name":[{"language":"EN","text":"St. Cyril and Methodius Day"}],"regionalScope":"National","temporalScope":"FullDay","nationwide":true},
    {"startDate":"2027-08-29","endDate":"2027-08-29","type":"Public","name":[{"language":"EN","text":"Slovak National Uprising anniversary"}],"regionalScope":"National","temporalScope":"FullDay","nationwide":true},
    {"startDate":"2027-09-15","endDate":"2027-09-15","type":"Public","name":[{"language":"EN","text":"Day of Our Lady of the Seven Sorrows"}],"regionalScope":"National","temporalScope":"FullDay","nationwide":true}
    ]
    """

    private static let school = """
    [
    {"startDate":"2026-10-29","endDate":"2026-10-30","type":"School","name":[{"language":"EN","text":"Autumn holidays"}],"regionalScope":"Regional","temporalScope":"FullDay","nationwide":false,"subdivisions":[{"code":"SK-KI","shortName":"KI"},{"code":"SK-TA","shortName":"TA"},{"code":"SK-ZI","shortName":"ZI"},{"code":"SK-BC","shortName":"BC"},{"code":"SK-NI","shortName":"NI"},{"code":"SK-PV","shortName":"PV"},{"code":"SK-TC","shortName":"TC"},{"code":"SK-BL","shortName":"BL"}]},
    {"startDate":"2026-12-23","endDate":"2027-01-07","type":"School","name":[{"language":"EN","text":"Christmas holidays"}],"regionalScope":"Regional","temporalScope":"FullDay","nationwide":false,"subdivisions":[{"code":"SK-KI","shortName":"KI"},{"code":"SK-TA","shortName":"TA"},{"code":"SK-ZI","shortName":"ZI"},{"code":"SK-BC","shortName":"BC"},{"code":"SK-NI","shortName":"NI"},{"code":"SK-PV","shortName":"PV"},{"code":"SK-TC","shortName":"TC"},{"code":"SK-BL","shortName":"BL"}]},
    {"startDate":"2027-02-15","endDate":"2027-02-19","type":"School","name":[{"language":"EN","text":"Spring holidays"}],"regionalScope":"Regional","temporalScope":"FullDay","nationwide":false,"subdivisions":[{"code":"SK-ZI","shortName":"ZI"},{"code":"SK-BC","shortName":"BC"},{"code":"SK-TC","shortName":"TC"}]},
    {"startDate":"2027-02-22","endDate":"2027-02-26","type":"School","name":[{"language":"EN","text":"Spring holidays"}],"regionalScope":"Regional","temporalScope":"FullDay","nationwide":false,"subdivisions":[{"code":"SK-KI","shortName":"KI"},{"code":"SK-PV","shortName":"PV"}]},
    {"startDate":"2027-03-01","endDate":"2027-03-05","type":"School","name":[{"language":"EN","text":"Spring holidays"}],"regionalScope":"Regional","temporalScope":"FullDay","nationwide":false,"subdivisions":[{"code":"SK-TA","shortName":"TA"},{"code":"SK-NI","shortName":"NI"},{"code":"SK-BL","shortName":"BL"}]},
    {"startDate":"2027-03-25","endDate":"2027-03-30","type":"School","name":[{"language":"EN","text":"Easter holidays"}],"regionalScope":"Regional","temporalScope":"FullDay","nationwide":false,"subdivisions":[{"code":"SK-KI","shortName":"KI"},{"code":"SK-TA","shortName":"TA"},{"code":"SK-ZI","shortName":"ZI"},{"code":"SK-BC","shortName":"BC"},{"code":"SK-NI","shortName":"NI"},{"code":"SK-PV","shortName":"PV"},{"code":"SK-TC","shortName":"TC"},{"code":"SK-BL","shortName":"BL"}]},
    {"startDate":"2027-07-01","endDate":"2027-08-31","type":"School","name":[{"language":"EN","text":"Summer holidays"}],"regionalScope":"Regional","temporalScope":"FullDay","nationwide":false,"subdivisions":[{"code":"SK-KI","shortName":"KI"},{"code":"SK-TA","shortName":"TA"},{"code":"SK-ZI","shortName":"ZI"},{"code":"SK-BC","shortName":"BC"},{"code":"SK-NI","shortName":"NI"},{"code":"SK-PV","shortName":"PV"},{"code":"SK-TC","shortName":"TC"},{"code":"SK-BL","shortName":"BL"}]}
    ]
    """
}
#endif // DEBUG
