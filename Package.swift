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
            url: "https://github.com/Infomaniak/multiplatform-calendar/releases/download/ios-snapshot-7.0.0-all-day-default-reminders-202612221008-51028163990-1/MultiplatformCalendar.xcframework.zip",
            checksum: "410a8e24162617d2e8e4bce7ad269f8317931966b2bff0dfc58e1afa240e5323"
        ),
    ]
)
