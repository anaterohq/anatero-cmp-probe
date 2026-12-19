// swift-tools-version:5.9
import PackageDescription

// AnateroProbe from this repo's Git URL: Swift Package Manager reads only a Package.swift at the root. The package
// itself is in ios/ (ios/Package.swift, the one to open when working on it), and this file points at the same sources.
// Debug builds only: in any other configuration the same API compiles to nothing.
let probeOnlyInDebug: [SwiftSetting] = [.define("ANATERO_PROBE", .when(configuration: .debug))]

let package = Package(
    name: "AnateroProbe",
    platforms: [.iOS(.v16), .macOS(.v13)],
    products: [
        .library(name: "AnateroProbe", targets: ["AnateroProbe"]),
        .library(name: "AnateroProbeKit", targets: ["AnateroProbeKit"]),
    ],
    targets: [
        .target(name: "AnateroProbeKit", path: "ios/Sources/AnateroProbeKit"),
        .target(
            name: "AnateroProbe",
            dependencies: ["AnateroProbeKit"],
            path: "ios/Sources/AnateroProbe",
            swiftSettings: probeOnlyInDebug
        ),
    ]
)
