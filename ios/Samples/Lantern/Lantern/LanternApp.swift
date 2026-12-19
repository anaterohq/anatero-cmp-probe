import SwiftUI
import AnateroProbe

/// Lantern: the lamps in a home, a sample for AnateroProbe. Three screens (Lamps, Lamp, Add lamp), a switch, a text
/// field, a sheet, a deep link (`lantern://lamps/<id>`) and one permission prompt, all named with automation ids.
@main
struct LanternApp: App {
    @StateObject private var model = LampsModel()
    @StateObject private var router = Router()
    private let analytics = Analytics()

    var body: some Scene {
        WindowGroup {
            ProbeRoot(ProbeApp("Lantern", onBack: router.back, onHome: router.home)) {
                LampsScreen(model: model, router: router, analytics: analytics)
                    .onOpenURL(perform: router.open)
            }
            .onAppear {
                Probe.reportScreens([
                    ProbeScreen("Lamps", address: "lantern://lamps"),
                    ProbeScreen("Lamp", address: "lantern://lamps/{id}"),
                    ProbeScreen("AddLamp"),
                    ProbeScreen("Schedule", address: "lantern://schedule"),
                ])
            }
        }
    }
}

/// A screen pushed on top of the list.
enum Place: Hashable {
    case lamp(Lamp.ID)
    case schedule
}

/// Where the app is: what is pushed on top of the list, and the Add lamp sheet.
final class Router: ObservableObject {
    @Published var path: [Place] = []
    @Published var adding = false

    func back() {
        if adding { adding = false } else if !path.isEmpty { path.removeLast() }
    }

    func home() {
        adding = false
        path = []
    }

    /// `lantern://lamps/porch` opens that lamp, `lantern://lamps` the list, `lantern://schedule` the schedule.
    func open(_ url: URL) {
        guard url.scheme == "lantern" else { return }
        adding = false
        switch url.host {
        case "lamps": path = url.pathComponents.dropFirst().first.map { [.lamp($0)] } ?? []
        case "schedule": path = [.schedule]
        default: break
        }
    }
}

/// The app's analytics: here it only logs, and hands each event to probe, which is how `dumpScreenViews` and
/// `dumpAnalyticsEvents` see them. A real app does the same in its analytics observer.
final class Analytics {
    func screenView(_ screen: String) {
        log("screen_view", ["screen_name": screen])
    }

    func log(_ name: String, _ params: [String: Any?] = [:]) {
        print("analytics: \(name) \(params)")
        Probe.reportEvent(name, params, sent: true)
    }
}
