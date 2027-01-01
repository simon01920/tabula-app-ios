import Foundation

/// Numbers a school sends ("1e300", "nan", "0x1p3"), read the same way as the Kotlin twin (`swiftDouble`, `roundedInt`): a value
/// no count can be is `nil` and left out by the caller, never a crash.
enum SchoolNumber {
    /// A plain decimal number ("1,5" already turned into "1.5"), finite; `nil` for "nan", "inf", hexadecimal and anything else.
    static func double(_ text: String) -> Double? {
        guard !text.isEmpty, text.allSatisfy({ $0.isASCII && ($0.isNumber || "+-.eE".contains($0)) }),
              let number = Double(text), number.isFinite else { return nil }
        return number
    }

    /// `value` rounded (ties away from zero); `nil` when it is not finite or does not fit a 32-bit count.
    static func rounded(_ value: Double) -> Int? {
        let rounded = value.rounded()
        guard rounded.isFinite, rounded >= Double(Int32.min), rounded <= Double(Int32.max) else { return nil }
        return Int(rounded)
    }
}
