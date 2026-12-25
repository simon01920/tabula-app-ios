// swift-tools-version: 6.0
// Writes the output of the real Swift engine to android/golden, the reference of the Kotlin port. Run run.sh.
import PackageDescription

let package = Package(
    name: "Golden",
    platforms: [
        .macOS("15.0"),
    ],
    dependencies: [
        .package(path: "../../../Packages/TimetableCore"),
        .package(path: "../../../Packages/TimetableUI"),
    ],
    targets: [
        .executableTarget(
            name: "Golden",
            dependencies: [
                .product(name: "TimetableCore", package: "TimetableCore"),
                .product(name: "TimetableUI", package: "TimetableUI"),
            ]
        ),
    ],
    swiftLanguageModes: [.v6]
)
