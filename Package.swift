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
            url: "https://github.com/Infomaniak/multiplatform-calendar/releases/download/4.0.0/MultiplatformCalendar.xcframework.zip",
            checksum: "314dd231c046e626077a95b8e2b3334782edf7fa51f5f618e3a9d2ee290c9b40"
        ),
    ]
)
