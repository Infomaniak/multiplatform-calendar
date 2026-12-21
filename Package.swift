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
            url: "https://github.com/Infomaniak/multiplatform-calendar/releases/download/6.0.0/MultiplatformCalendar.xcframework.zip",
            checksum: "cf6ecbecbd5b52a81947ed3a34bb24c7a133a4a2465a6d9f52bfa78818906dc0"
        ),
    ]
)
