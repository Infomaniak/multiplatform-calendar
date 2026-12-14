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
            url: "https://github.com/Infomaniak/multiplatform-calendar/releases/download/4.3.0/MultiplatformCalendar.xcframework.zip",
            checksum: "901dbfb249be5594038e741b5aed912aacd357175ed6f187a1a83d03758ef5ae"
        ),
    ]
)
