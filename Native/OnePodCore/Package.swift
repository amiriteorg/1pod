// swift-tools-version:5.10
import PackageDescription

let package = Package(
    name: "OnePodCore",
    platforms: [
        .iOS(.v17),
        .macOS(.v14),
        .watchOS(.v10),
    ],
    products: [
        .library(name: "OnePodCore", targets: ["OnePodCore"]),
    ],
    targets: [
        .target(
            name: "CSQLite",
            path: "Sources/CSQLite",
            publicHeadersPath: "include",
            cSettings: [
                .define("SQLITE_THREADSAFE", to: "1"),
                .define("SQLITE_OMIT_LOAD_EXTENSION", to: "1"),
                .define("SQLITE_DQS", to: "0"),
                .define("SQLITE_DEFAULT_MEMSTATUS", to: "0"),
                .headerSearchPath("include"),
                .unsafeFlags(["-O1", "-w"]),
            ]
        ),
        .target(
            name: "OnePodCore",
            dependencies: ["CSQLite"]
        ),
        .testTarget(
            name: "OnePodCoreTests",
            dependencies: ["OnePodCore"]
        ),
    ]
)
