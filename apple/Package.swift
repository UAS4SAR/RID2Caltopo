// swift-tools-version: 6.0

import PackageDescription

let package = Package(
    name: "RID2CaltopoApple",
    platforms: [
        .iOS(.v17),
        .macOS(.v14),
    ],
    products: [
        .library(name: "R2CCore", targets: ["R2CCore"]),
        .library(name: "R2CMapping", targets: ["R2CMapping"]),
        .library(name: "R2CAppleRadios", targets: ["R2CAppleRadios"]),
    ],
    targets: [
        .binaryTarget(name: "R2CMappingNative", path: "Build/Mapping/R2CMappingNative.xcframework"),
        .binaryTarget(name: "R2CCoreNative", path: "Build/R2CCore/R2CCoreNative.xcframework"),
        .target(
            name: "R2CCoreFFI",
            dependencies: ["R2CCoreNative"],
            path: "Sources/R2CCoreFFI",
            publicHeadersPath: "include",
            // UniFFI 0.28.3 emits nonisolated global mutable state that Swift 6 rejects.
            swiftSettings: [.swiftLanguageMode(.v5)]
        ),
        .target(name: "R2CMapping", dependencies: ["R2CCore", "R2CMappingNative"], linkerSettings: [.linkedLibrary("c++"), .linkedFramework("Accelerate")]),
        .target(name: "CAOL", exclude: ["README.md", "LAZPERF-LICENSE", "GEOGRAPHICLIB-LICENSE"], publicHeadersPath: "include", cxxSettings: [.define("LAZPERF_VENDORED"), .headerSearchPath("geographiclib/include")]),
        .target(name: "CBtrxBearing", exclude: ["README.md"], publicHeadersPath: "include"),
        .target(name: "R2CCore", dependencies: ["CAOL", "CBtrxBearing", "R2CCoreFFI"], resources: [.process("Resources")]),
        .target(name: "R2CAppleRadios", dependencies: ["R2CCore"]),
        .testTarget(name: "R2CCoreTests", dependencies: ["R2CCore", "CBtrxBearing"], resources: [.copy("Fixtures")]),
        .testTarget(name: "R2CMappingTests", dependencies: ["R2CMapping"]),
    ],
    cxxLanguageStandard: .cxx17
)
