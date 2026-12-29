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
            url: "https://github.com/Infomaniak/multiplatform-calendar/releases/download/ios-snapshot-6.2.0-jamy-202612291553-52554623300-1/MultiplatformCalendar.xcframework.zip",
            checksum: "fb635bd28eecf62e36f4160084a2650ac358473270d961213703eb6db4b51ada"
        ),
    ]
)
