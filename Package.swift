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
            url: "https://github.com/Infomaniak/multiplatform-calendar/releases/download/ios-snapshot-5.0.0-allday-inclusive-202612161254-49799469489-1/MultiplatformCalendar.xcframework.zip",
            checksum: "cc5899b3dfa8fc90f4b23258bd0e7d28918628dd7c022bc32cbefb48a358f493"
        ),
    ]
)
