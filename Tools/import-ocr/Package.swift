// swift-tools-version: 6.2
// Runs the app's own Vision reader over the import pictures (macOS only; .github/workflows/import-ocr.yml copies
// App/Sources/Import/VisionTableReader.swift next to main.swift first).
import PackageDescription

let package = Package(
    name: "ImportOCR",
    platforms: [.macOS(.v26)],
    dependencies: [.package(path: "../../Packages/TimetableCore")],
    targets: [.executableTarget(name: "ImportOCR", dependencies: ["TimetableCore"])]
)
