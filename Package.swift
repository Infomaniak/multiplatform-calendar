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
            url: "https://github.com/Infomaniak/multiplatform-calendar/releases/download/6.1.1/MultiplatformCalendar.xcframework.zip",
            checksum: "bf21764f3f216162d97a66a037438b52752ca055949443cccbec3bd5f3e792e5"
        ),
    ]
)
