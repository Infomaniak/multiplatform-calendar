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
            url: "https://github.com/Infomaniak/multiplatform-calendar/releases/download/4.1.0/MultiplatformCalendar.xcframework.zip",
            checksum: "8a70ff7b2978d9e6baa200d0e7b232e5f48fbeeda1c40d808b25abae56e5e508"
        ),
    ]
)
