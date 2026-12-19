import SwiftUI
import UserNotifications
import AnateroProbe

struct Lamp: Identifiable, Equatable {
    let id: String
    var name: String
    var on: Bool
}

/// What the Lamps screen shows, as probe reads it: `lamps.count`, `lit`.
struct LampsState: Equatable {
    var lamps: [Lamp]
    var lit: Int { lamps.filter(\.on).count }
}

final class LampsModel: ObservableObject {
    @Published private(set) var state = LampsState(lamps: [
        Lamp(id: "porch", name: "Porch", on: false),
        Lamp(id: "desk", name: "Desk", on: true),
        Lamp(id: "hall", name: "Hall", on: false),
    ])

    func lamp(_ id: Lamp.ID) -> Lamp? { state.lamps.first { $0.id == id } }

    func setOn(_ id: Lamp.ID, _ on: Bool) {
        guard let i = state.lamps.firstIndex(where: { $0.id == id }) else { return }
        state.lamps[i].on = on
    }

    func add(_ name: String) {
        let id = name.lowercased().filter { $0.isLetter || $0.isNumber }
        state.lamps.append(Lamp(id: id.isEmpty ? UUID().uuidString : id, name: name, on: false))
    }
}

struct LampsScreen: View {
    @ObservedObject var model: LampsModel
    @ObservedObject var router: Router
    let analytics: Analytics

    var body: some View {
        NavigationStack(path: $router.path) {
            List(model.state.lamps) { lamp in
                NavigationLink(value: Place.lamp(lamp.id)) {
                    HStack {
                        Text(lamp.name)
                        Spacer()
                        Text(lamp.on ? "On" : "Off").foregroundStyle(.secondary)
                    }
                }
                .accessibilityIdentifier("lamps_screen_\(lamp.id)_row")
            }
            .navigationTitle("Lamps")
            .toolbar {
                ToolbarItem(placement: .topBarLeading) {
                    NavigationLink("Schedule", value: Place.schedule)
                        .accessibilityIdentifier("lamps_screen_schedule_button")
                }
                ToolbarItem(placement: .topBarTrailing) {
                    Button("Add") { router.adding = true }
                        .accessibilityIdentifier("lamps_screen_add_button")
                }
            }
            .navigationDestination(for: Place.self) { place in
                switch place {
                case .lamp(let id): LampScreen(model: model, id: id, analytics: analytics)
                case .schedule: ScheduleScreen(analytics: analytics).navigationTitle("Schedule")
                }
            }
            .probeScreen("Lamps", address: "lantern://lamps")
            .probeState("Lamps", model.state)
            .onAppear { analytics.screenView("Lamps") }
        }
        .sheet(isPresented: $router.adding) {
            AddLampScreen(analytics: analytics) { name in
                model.add(name)
                analytics.log("lamp_added")
                router.adding = false
            } cancel: {
                router.adding = false
            }
        }
    }
}

/// One lamp's screen, as probe reads it: `lamp.on`, `reminder`.
struct LampScreenState: Equatable {
    var lamp: Lamp
    var reminder: Reminder

    enum Reminder: Equatable { case none, asking, set, denied }
}

struct LampScreen: View {
    @ObservedObject var model: LampsModel
    let id: Lamp.ID
    let analytics: Analytics
    @State private var reminder = LampScreenState.Reminder.none

    var body: some View {
        if let lamp = model.lamp(id) {
            Form {
                Toggle("Power", isOn: Binding(get: { lamp.on }, set: { on in
                    model.setOn(id, on)
                    analytics.log("lamp_switched", ["on": on])
                }))
                .accessibilityIdentifier("lamp_screen_power_switch")
                Section {
                    Button("Remind me at dusk", action: askForReminders)
                        .accessibilityIdentifier("lamp_screen_remind_button")
                        .disabled(reminder == .asking)
                    if let words = reminderWords {
                        Text(words).accessibilityIdentifier("lamp_screen_reminder_text")
                    }
                } footer: {
                    Text("Lantern asks before it sends you anything.")
                }
            }
            .navigationTitle(lamp.name)
            .probeScreen("Lamp", address: "lantern://lamps/\(id)")
            .probeState("Lamp", LampScreenState(lamp: lamp, reminder: reminder))
            .onAppear { analytics.screenView("Lamp") }
        } else {
            Text("No lamp called \(id)").accessibilityIdentifier("lamp_screen_missing_text")
        }
    }

    private var reminderWords: String? {
        switch reminder {
        case .none, .asking: return nil
        case .set: return "Reminder set"
        case .denied: return "Reminders are off"
        }
    }

    private func askForReminders() {
        reminder = .asking
        UNUserNotificationCenter.current().requestAuthorization(options: [.alert, .sound]) { granted, _ in
            DispatchQueue.main.async { reminder = granted ? .set : .denied }
        }
    }
}

struct AddLampScreen: View {
    let analytics: Analytics
    let save: (String) -> Void
    let cancel: () -> Void
    @State private var name = ""

    var body: some View {
        NavigationStack {
            Form {
                Section {
                    TextField("Name", text: $name)
                        .accessibilityIdentifier("add_lamp_screen_name_text_field")
                } footer: {
                    Text("What you call it at home. You can change this later.")
                }
            }
            .navigationTitle("Add a lamp")
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("Cancel", action: cancel).accessibilityIdentifier("add_lamp_screen_cancel_button")
                }
                ToolbarItem(placement: .confirmationAction) {
                    Button("Save") { save(name.trimmingCharacters(in: .whitespaces)) }
                        .accessibilityIdentifier("add_lamp_screen_save_button")
                        .disabled(name.trimmingCharacters(in: .whitespaces).isEmpty)
                }
            }
        }
        .probeScreen("AddLamp")
        .probeState("AddLamp", name)
        .onAppear { analytics.screenView("AddLamp") }
    }
}
