// swift-tools-version:5.10
import PackageDescription

let package = Package(
    name: "MultiplatformCalendar",
    platforms: [
        .iOS(.v14),
        .macOS(.v12),
    ],
    products: [
        .library(name: "MultiplatformCalendar", targets: ["MultiplatformCalendar"])
    ],
    targets: [
        .binaryTarget(
            name: "MultiplatformCalendar",
            url: "https://github.com/Infomaniak/multiplatform-calendar/releases/download/ios-snapshot-4.2.0-timezone-202612111228-48781256667-1/MultiplatformCalendar.xcframework.zip",
            checksum: "5f7d37b1e29814a50bcbe547028ae6282a7beeef8d075da6e32b5d1399213d12"
        ),
    ]
)
