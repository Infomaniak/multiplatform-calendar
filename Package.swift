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
            url: "https://github.com/Infomaniak/multiplatform-calendar/releases/download/4.2.0/MultiplatformCalendar.xcframework.zip",
            checksum: "26252d1924976d68e99d4e8761242fc7bbdd401a1596be08dcc5d9c01f3da65c"
        ),
    ]
)
