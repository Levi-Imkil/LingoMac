// swift-tools-version: 6.0
import PackageDescription

let package = Package(
    name: "LingoMac",
    defaultLocalization: "zh-Hans",
    platforms: [
        .macOS(.v14)
    ],
    products: [
        .library(name: "LingoMacCore", targets: ["LingoMacCore"]),
        .executable(name: "LingoMac", targets: ["LingoMacApp"])
    ],
    targets: [
        .target(
            name: "LingoMacCore",
            path: "Sources/LingoMacCore",
            linkerSettings: [
                .linkedFramework("Security"),
                .linkedFramework("Vision"),
                .linkedFramework("NaturalLanguage"),
                .linkedFramework("Network"),
                .linkedFramework("AppKit"),
                .linkedFramework("ServiceManagement")
            ]
        ),
        .executableTarget(
            name: "LingoMacApp",
            dependencies: ["LingoMacCore"],
            path: "Sources/LingoMacApp",
            linkerSettings: [
                .linkedFramework("Carbon"),
                .linkedFramework("AppKit"),
                .linkedFramework("SwiftUI"),
                .linkedFramework("UserNotifications")
            ]
        ),
        .executableTarget(
            name: "LingoMacSelfTest",
            dependencies: ["LingoMacCore"],
            path: "Tests/LingoMacSelfTest"
        )
    ]
)
