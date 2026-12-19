// swift-tools-version:5.9
import PackageDescription

// AnateroProbe: probe for iOS apps in SwiftUI and UIKit. Debug builds only: in any other configuration the same API
// compiles to nothing, so the app's code is the same in both.
let probeOnlyInDebug: [SwiftSetting] = [.define("ANATERO_PROBE", .when(configuration: .debug))]

let package = Package(
    name: "AnateroProbe",
    platforms: [.iOS(.v16), .macOS(.v13)],
    products: [
        // In the app: ProbeRoot, .probeScreen, .probeState and the in-app server.
        .library(name: "AnateroProbe", targets: ["AnateroProbe"]),
        // Shared by the app and the XCUITest runner: HTTP, JSON, targets, the state recorder. No UIKit.
        .library(name: "AnateroProbeKit", targets: ["AnateroProbeKit"]),
    ],
    targets: [
        .target(name: "AnateroProbeKit"),
        .target(name: "AnateroProbe", dependencies: ["AnateroProbeKit"], swiftSettings: probeOnlyInDebug),
        .testTarget(name: "AnateroProbeKitTests", dependencies: ["AnateroProbeKit"]),
        .testTarget(name: "AnateroProbeTests", dependencies: ["AnateroProbe"], swiftSettings: probeOnlyInDebug),
    ]
)
