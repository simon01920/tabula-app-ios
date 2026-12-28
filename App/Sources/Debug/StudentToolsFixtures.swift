// DEBUG fixtures of the holiday lookup and the calendar import (STUDENT_TOOLS.md), so their screenshot routes need no network.
// The three JSON answers are `Packages/TimetableCore/Tests/Fixtures/holidays/SK-*.json` (OpenHolidays, ODbL-1.0), verbatim.
#if DEBUG
import SwiftUI
import TimetableCore
import TimetableUI

/// `holidays.lookup`: Slovakia, Bratislava Region, everything found.
struct HolidayLookupRouteView: View {
    @Environment(AppModel.self) private var model
    @State private var draft: TermsDraft?

    var body: some View {
        if let database = model.database, let timetable = model.activeTimetable {
            let initial = TermsDraft(timetableID: timetable.id, database: database)
            NavigationStack {
                HolidayLookupView(draft: Binding(get: { draft ?? initial }, set: { draft = $0 }),
                                  lookup: StudentToolsFixtures.lookup(enabledDays: timetable.enabledDays, today: model.today))
            }
        }
    }
}

/// `import.calendar-preview`: the fixture calendar as if it had been picked in Files.
struct CalendarPreviewRouteView: View {
    @Environment(AppModel.self) private var model

    var body: some View {
        if model.database != nil, let calendar = try? CalendarImport.parse(Data(StudentToolsFixtures.calendar.utf8), options: .init(model: model)) {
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
    {"startDate":"2027-01-01","endDate":"2027-01-01","type":"Public","name":[{"language":"EN","text":"Day of the Slovak Republic"}],"temporalScope":"FullDay","nationwide":true},
    {"startDate":"2027-01-06","endDate":"2027-01-06","type":"Public","name":[{"language":"EN","text":"Epiphany"}],"temporalScope":"FullDay","nationwide":true},
    {"startDate":"2027-03-26","endDate":"2027-03-26","type":"Public","name":[{"language":"EN","text":"Good Friday"}],"temporalScope":"FullDay","nationwide":true},
    {"startDate":"2027-03-29","endDate":"2027-03-29","type":"Public","name":[{"language":"EN","text":"Easter Monday"}],"temporalScope":"FullDay","nationwide":true},
    {"startDate":"2027-05-01","endDate":"2027-05-01","type":"Public","name":[{"language":"EN","text":"Labour Day"}],"temporalScope":"FullDay","nationwide":true},
    {"startDate":"2027-05-08","endDate":"2027-05-08","type":"Public","name":[{"language":"EN","text":"Day of Victory over fascism"}],"temporalScope":"FullDay","nationwide":true},
    {"startDate":"2027-07-05","endDate":"2027-07-05","type":"Public","name":[{"language":"EN","text":"St. Cyril and Methodius Day"}],"temporalScope":"FullDay","nationwide":true},
    {"startDate":"2027-08-29","endDate":"2027-08-29","type":"Public","name":[{"language":"EN","text":"Slovak National Uprising anniversary"}],"temporalScope":"FullDay","nationwide":true},
    {"startDate":"2027-09-15","endDate":"2027-09-15","type":"Public","name":[{"language":"EN","text":"Day of Our Lady of the Seven Sorrows"}],"temporalScope":"FullDay","nationwide":true},
    {"startDate":"2027-11-01","endDate":"2027-11-01","type":"Public","name":[{"language":"EN","text":"All Saints’ Day"}],"temporalScope":"FullDay","nationwide":true},
    {"startDate":"2027-11-17","endDate":"2027-11-17","type":"Public","name":[{"language":"EN","text":"Day of Struggle for Freedom and Democracy"}],"temporalScope":"FullDay","nationwide":true},
    {"startDate":"2027-12-24","endDate":"2027-12-24","type":"Public","name":[{"language":"EN","text":"Christmas Eve"}],"temporalScope":"FullDay","nationwide":true},
    {"startDate":"2027-12-25","endDate":"2027-12-25","type":"Public","name":[{"language":"EN","text":"Christmas Day"}],"temporalScope":"FullDay","nationwide":true},
    {"startDate":"2027-12-26","endDate":"2027-12-26","type":"Public","name":[{"language":"EN","text":"Second Christmas Day"}],"temporalScope":"FullDay","nationwide":true}
    ]
    """

    private static let school = """
    [
    {"startDate":"2026-12-23","endDate":"2027-01-07","type":"School","name":[{"language":"EN","text":"Christmas holidays"}],"temporalScope":"FullDay","nationwide":false,"subdivisions":[{"code":"SK-KI","shortName":"KI"},{"code":"SK-TA","shortName":"TA"},{"code":"SK-ZI","shortName":"ZI"},{"code":"SK-BC","shortName":"BC"},{"code":"SK-NI","shortName":"NI"},{"code":"SK-PV","shortName":"PV"},{"code":"SK-TC","shortName":"TC"},{"code":"SK-BL","shortName":"BL"}]},
    {"startDate":"2027-02-15","endDate":"2027-02-19","type":"School","name":[{"language":"EN","text":"Spring holidays"}],"temporalScope":"FullDay","nationwide":false,"subdivisions":[{"code":"SK-ZI","shortName":"ZI"},{"code":"SK-BC","shortName":"BC"},{"code":"SK-TC","shortName":"TC"}]},
    {"startDate":"2027-02-22","endDate":"2027-02-26","type":"School","name":[{"language":"EN","text":"Spring holidays"}],"temporalScope":"FullDay","nationwide":false,"subdivisions":[{"code":"SK-KI","shortName":"KI"},{"code":"SK-PV","shortName":"PV"}]},
    {"startDate":"2027-03-01","endDate":"2027-03-05","type":"School","name":[{"language":"EN","text":"Spring holidays"}],"temporalScope":"FullDay","nationwide":false,"subdivisions":[{"code":"SK-TA","shortName":"TA"},{"code":"SK-NI","shortName":"NI"},{"code":"SK-BL","shortName":"BL"}]},
    {"startDate":"2027-03-25","endDate":"2027-03-30","type":"School","name":[{"language":"EN","text":"Easter holidays"}],"temporalScope":"FullDay","nationwide":false,"subdivisions":[{"code":"SK-KI","shortName":"KI"},{"code":"SK-TA","shortName":"TA"},{"code":"SK-ZI","shortName":"ZI"},{"code":"SK-BC","shortName":"BC"},{"code":"SK-NI","shortName":"NI"},{"code":"SK-PV","shortName":"PV"},{"code":"SK-TC","shortName":"TC"},{"code":"SK-BL","shortName":"BL"}]},
    {"startDate":"2027-07-01","endDate":"2027-08-31","type":"School","name":[{"language":"EN","text":"Summer holidays"}],"temporalScope":"FullDay","nationwide":false,"subdivisions":[{"code":"SK-KI","shortName":"KI"},{"code":"SK-TA","shortName":"TA"},{"code":"SK-ZI","shortName":"ZI"},{"code":"SK-BC","shortName":"BC"},{"code":"SK-NI","shortName":"NI"},{"code":"SK-PV","shortName":"PV"},{"code":"SK-TC","shortName":"TC"},{"code":"SK-BL","shortName":"BL"}]},
    {"startDate":"2027-10-28","endDate":"2027-10-29","type":"School","name":[{"language":"EN","text":"Autumn holidays"}],"temporalScope":"FullDay","nationwide":false,"subdivisions":[{"code":"SK-KI","shortName":"KI"},{"code":"SK-TA","shortName":"TA"},{"code":"SK-ZI","shortName":"ZI"},{"code":"SK-BC","shortName":"BC"},{"code":"SK-NI","shortName":"NI"},{"code":"SK-PV","shortName":"PV"},{"code":"SK-TC","shortName":"TC"},{"code":"SK-BL","shortName":"BL"}]},
    {"startDate":"2027-12-23","endDate":"2028-01-07","type":"School","name":[{"language":"EN","text":"Christmas holidays"}],"temporalScope":"FullDay","nationwide":false,"subdivisions":[{"code":"SK-KI","shortName":"KI"},{"code":"SK-TA","shortName":"TA"},{"code":"SK-ZI","shortName":"ZI"},{"code":"SK-BC","shortName":"BC"},{"code":"SK-NI","shortName":"NI"},{"code":"SK-PV","shortName":"PV"},{"code":"SK-TC","shortName":"TC"},{"code":"SK-BL","shortName":"BL"}]}
    ]
    """
}
#endif // DEBUG
