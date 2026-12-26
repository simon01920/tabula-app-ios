// formats.json: what the real iOS formatting code prints per locale ("<locale>" → lines "TAG|input…|text"), the
// reference of the ICU formatting on Android. The 13 app languages with their regions, and other regions people use them in.
import Foundation
import TimetableCore
import TimetableUI

let formatLocales = ["en_US", "en_GB", "sk_SK", "cs_CZ", "de_DE", "fr_FR", "hu_HU", "ja_JP", "pl_PL", "ro_RO", "sr_Cyrl_RS",
                     "sr_Latn_RS", "uk_UA", "zh_Hans_CN"]
/// The same languages in other regions: only what `ApplePatterns` decides, because am/pm, separators and lists are the phone's own there.
let otherLocales = ["en", "en_SK", "en_DE", "sk_US", "sk_GB", "cs_SK", "de_AT", "de_CH", "fr_CA", "sr_Cyrl_ME", "uk_PL", "zh_Hans_US"]
let patternLines = ["date|", "contextual|", "time|auto|", "time|h24|", "dateTime|auto|", "dateTime|h24|"]

func formats() -> [String: [String]] {
    let zone = TimeZone(identifier: "Europe/Bratislava")!
    let days = [(2026, 1, 1), (2026, 3, 29), (2026, 5, 8), (2026, 10, 3), (2026, 10, 13), (2027, 12, 31)].map { LocalDate(year: $0.0, month: $0.1, day: $0.2)! }
    let today = LocalDate(year: 2026, month: 10, day: 13)!
    let times = [(0, 0), (0, 5), (8, 55), (12, 0), (13, 5), (23, 59)].map { LocalTime(hour: $0.0, minute: $0.1)! }
    let instants = [1_791_879_600, 1_792_888_200, 1_792_891_800].map { Date(timeIntervalSince1970: $0) }
    var result: [String: [String]] = [:]
    for name in formatLocales + otherLocales {
        let locale = Locale(identifier: name)
        var lines: [String] = [line("firstDay", CalendarEnvironment.firstWeekday(of: locale).rawValue)]
        for cycle in [HourCycle.auto, .h12, .h24] {
            let f = TimetableFormatter(locale: locale, hourCycle: cycle, timeZone: zone)
            for time in times { lines.append(line("time", cycle.rawValue, time, f.time(time))) }
            for (a, b) in zip(times, times.dropFirst()) + [(times[2], times[2]), (times[4], times[2]), (times[2], LocalTime(hour: 9, minute: 40)!)] {
                lines.append(line("range", cycle.rawValue, a, b, f.timeRange(a, b)))
            }
            for instant in instants {
                lines.append(line("instant", cycle.rawValue, instant, f.time(instant)))
                for (style, label) in [(Date.FormatStyle.DateStyle.long, "long"), (.abbreviated, "abbreviated")] {
                    lines.append(line("dateTime", cycle.rawValue, instant, label,
                                      instant.formatted(Date.FormatStyle(date: style, time: .shortened, locale: f.locale, timeZone: zone))))
                }
            }
        }
        let f = TimetableFormatter(locale: locale, hourCycle: .auto, timeZone: zone)
        for day in days {
            for (style, label) in [(TimetableFormatter.DateStyle.numeric, "numeric"), (.abbreviated, "abbreviated"), (.full, "full"),
                                   (.weekdayDayMonth, "weekdayDayMonth"), (.weekdayDay, "weekdayDay"), (.dayMonth, "dayMonth")] {
                lines.append(line("date", label, day, f.date(day, style: style)))
            }
            for (style, label) in [(TimetableFormatter.ContextualDateStyle.full, "full"), (.abbreviated, "abbreviated"), (.dayMonth, "dayMonth")] {
                lines.append(line("contextual", label, day, f.contextualDate(day, today: today, style: style)))
            }
        }
        for (width, label) in [(TimetableFormatter.WeekdayWidth.wide, "wide"), (.abbreviated, "abbreviated"), (.narrow, "narrow")] {
            for day in Weekday.allCases { lines.append(line("weekday", label, day.rawValue, f.weekdayName(day, width: width))) }
        }
        for count in 1...4 { lines.append(line("list", count, f.list(Array(["A", "B", "C", "D"].prefix(count))))) }
        for number in [0, 7, 1234, 12345, 1_234_567] { lines.append(line("number", number, number.formatted(.number.locale(locale)))) }
        for bytes in [0, 1, 999, 1000, 1500, 12_345, 999_499, 999_950, 1_000_000, 1_250_000, 25_000_000, 100_000_000, 1_234_567_890] as [Int64] {
            lines.append(line("bytes", bytes, bytes.formatted(.byteCount(style: .file).locale(locale))))
        }
        let now = instants[0]
        for seconds in [0, -1, -29, -59, -60, -89, -90, -3599, -3600, -5400, -86_399, -86_400, -130_000, -172_800, -604_800, -1_209_600, -2_678_400, -40_000_000, 60, 86_400] {
            var style = Date.AnchoredRelativeFormatStyle(anchor: now.addingTimeInterval(TimeInterval(seconds)), presentation: .named, locale: locale)
            style.calendar.timeZone = zone
            lines.append(line("relative", seconds, style.format(now)))
        }
        for code in ["en", "sk", "cs", "de", "fr", "hu", "ja", "pl", "ro", "sr", "uk", "zh"] {
            lines.append(line("language", code, locale.localizedString(forLanguageCode: code)))
        }
        result[name] = formatLocales.contains(name) ? lines : lines.filter { line in patternLines.contains { line.hasPrefix($0) } }
    }
    return result
}

/// Apple's ICU data has its own date patterns (sk "EEEE, d. MMMM y" instead of CLDR's "EEEE d. MMMM y", en "EEE d" instead of
/// "d EEE"), and they depend on the region too ("en_SK"), so the Android app carries them for its languages in every region.
/// Kotlin source of `ApplePatterns`; "-h12" and "-h24" are the skeletons with a forced clock.
func applePatterns() -> String {
    let dates = ["yMd", "yMMMd", "yMMMMEEEEd", "MMMEEEd", "EEEd", "MMMd", "MMMMEEEEd", "yMMMEEEd"]
    // "ZZ": no region. The numbers are the regions a phone can be set to that are no country.
    let regions = ["ZZ", "001", "150", "419"] + Locale.Region.isoRegions.map(\.identifier).filter { $0.count == 2 }.sorted()
    func pattern(_ skeleton: String, _ locale: Locale) -> String {
        // The app formats with the Gregorian calendar everywhere (Thailand's default is the Buddhist one, with an era in the pattern).
        var components = Locale.Components(locale: locale)
        components.calendar = .gregorian
        let pattern = DateFormatter.dateFormat(fromTemplate: skeleton, options: 0, locale: Locale(components: components))!
        return pattern.unicodeScalars.map { $0.value == 0xA0 || (0x2000...0x202F).contains($0.value) ? "\\u" + String(format: "%04x", $0.value) : String($0) }.joined()
    }
    var kotlin = """
        // Written by android/tools/golden (run.sh formats). Do not edit.
        package sk.simondev.tabula.logic.formatting

        /**
         * The date and time patterns of iOS per language, ICU skeleton and region, where Apple's data can differ from Android's: the first pattern
         * is for every region that is not listed with another one. "ZZ" is no region.
         */
        internal object ApplePatterns {
            val table: Map<String, Lazy<Map<String, List<Pair<String, String>>>>> = mapOf(

        """
    for language in ["en", "sk", "cs", "de", "fr", "hu", "ja", "pl", "ro", "sr_Cyrl", "sr_Latn", "uk", "zh_Hans"] {
        var found: [String: [String: [String]]] = [:]
        var order: [String] = []
        func add(_ skeleton: String, _ pattern: String, _ region: String) {
            if found[skeleton] == nil { order.append(skeleton) }
            found[skeleton, default: [:]][pattern, default: []].append(region)
        }
        for region in regions {
            let locale = Locale(identifier: region == "ZZ" ? language : "\(language)_\(region)")
            for skeleton in dates { add(skeleton, pattern(skeleton, locale), region) }
            for cycle in [HourCycle.auto, .h12, .h24] {
                let suffix = cycle == .auto ? "" : "-" + cycle.rawValue
                let timed = TimetableFormatter.applying(cycle, to: locale)
                // `Date.FormatStyle` keeps the hour as short as asked for where the template API pads it: 02:30 tells which.
                let sample = TimetableFormatter(locale: locale, hourCycle: cycle, timeZone: TimeZone(identifier: "UTC")!).time(LocalTime(hour: 2, minute: 30)!)
                let hour = sample.contains("02") ? 2 : 1
                for skeleton in ["jmm", "yMMMdjmm", "yMMMMdjmm"] {
                    var text = pattern(skeleton, timed)
                    for letter in ["H", "h"] {
                        text = text.replacingOccurrences(of: letter + letter, with: letter).replacingOccurrences(of: letter, with: String(repeating: letter, count: hour))
                    }
                    add(skeleton + suffix, text, region)
                }
            }
        }
        kotlin += "        \"\(language.replacingOccurrences(of: "_", with: "-"))\" to lazy {\n            mapOf(\n"
        for skeleton in order {
            let patterns = found[skeleton]!.sorted { ($1.value.count, $0.key) < ($0.value.count, $1.key) }
            kotlin += "                \"\(skeleton)\" to listOf(\n"
            for (index, entry) in patterns.enumerated() {
                kotlin += "                    \"\(entry.key)\" to \"\(index == 0 ? "" : entry.value.joined(separator: " "))\",\n"
            }
            kotlin += "                ),\n"
        }
        kotlin += "            )\n        },\n"
    }
    return kotlin + "    )\n}\n"
}

func writeFormats() throws {
    try json(formats()).write(to: out.appending(path: "formats.json"))
    try applePatterns().write(to: repo.appending(path: "android/logic/src/main/kotlin/sk/simondev/tabula/logic/formatting/ApplePatterns.kt"),
                              atomically: true, encoding: .utf8)
}
