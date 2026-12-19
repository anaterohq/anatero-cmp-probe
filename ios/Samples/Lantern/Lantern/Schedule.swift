import SwiftUI
import UIKit
import AnateroProbe

/// When the lamps come on: a screen in UIKit, to show AnateroProbe in a UIKit app. It reports itself with
/// `Probe.screenAppeared` and `Probe.reportState`, the way a UIKit app does without SwiftUI's modifiers.
final class ScheduleViewController: UIViewController, UITextFieldDelegate {
    /// What probe reads: `atDusk`, `hour`, `saved`.
    struct ScheduleState {
        var atDusk = true
        var hour = ""
        var saved: String?
    }

    private let analytics: Analytics
    private var state = ScheduleState() { didSet { report() } }

    private let duskSwitch = UISwitch()
    private let hourField = UITextField()
    private let saveButton = UIButton(type: .system)
    private let status = UILabel()

    init(analytics: Analytics) {
        self.analytics = analytics
        super.init(nibName: nil, bundle: nil)
    }

    @available(*, unavailable)
    required init?(coder: NSCoder) { fatalError("Made in code") }

    deinit {
        Probe.screenRemoved(owner: self)
        Probe.stateCleared(owner: self)
    }

    override func viewDidLoad() {
        super.viewDidLoad()
        view.backgroundColor = .systemGroupedBackground

        let duskLabel = UILabel()
        duskLabel.text = "Light at dusk"
        duskSwitch.isOn = state.atDusk
        duskSwitch.accessibilityIdentifier = "schedule_screen_dusk_switch"
        duskSwitch.accessibilityLabel = "Light at dusk"
        duskSwitch.addTarget(self, action: #selector(duskChanged), for: .valueChanged)
        let duskRow = UIStackView(arrangedSubviews: [duskLabel, duskSwitch])

        hourField.placeholder = "Hour, like 19:00"
        hourField.borderStyle = .roundedRect
        hourField.keyboardType = .numbersAndPunctuation
        hourField.returnKeyType = .done
        hourField.delegate = self
        hourField.isEnabled = !state.atDusk
        hourField.accessibilityIdentifier = "schedule_screen_hour_text_field"
        hourField.addTarget(self, action: #selector(hourChanged), for: .editingChanged)

        saveButton.setTitle("Save", for: .normal)
        saveButton.accessibilityIdentifier = "schedule_screen_save_button"
        saveButton.addTarget(self, action: #selector(save), for: .touchUpInside)

        status.accessibilityIdentifier = "schedule_screen_status_text"
        status.textColor = .secondaryLabel

        let stack = UIStackView(arrangedSubviews: [duskRow, hourField, saveButton, status])
        stack.axis = .vertical
        stack.spacing = 16
        stack.translatesAutoresizingMaskIntoConstraints = false
        view.addSubview(stack)
        NSLayoutConstraint.activate([
            stack.topAnchor.constraint(equalTo: view.safeAreaLayoutGuide.topAnchor, constant: 24),
            stack.leadingAnchor.constraint(equalTo: view.layoutMarginsGuide.leadingAnchor),
            stack.trailingAnchor.constraint(equalTo: view.layoutMarginsGuide.trailingAnchor),
        ])
        report()
    }

    override func viewDidAppear(_ animated: Bool) {
        super.viewDidAppear(animated)
        Probe.screenAppeared("Schedule", address: "lantern://schedule", owner: self)
        analytics.screenView("Schedule")
    }

    @objc private func duskChanged() {
        state.atDusk = duskSwitch.isOn
        hourField.isEnabled = !duskSwitch.isOn
    }

    @objc private func hourChanged() {
        state.hour = hourField.text ?? ""
    }

    @objc private func save() {
        let words = state.atDusk ? "Lights at dusk" : "Lights at \(state.hour)"
        status.text = words
        state.saved = words
        analytics.log("schedule_saved", ["at_dusk": state.atDusk])
    }

    func textFieldShouldReturn(_ textField: UITextField) -> Bool {
        textField.resignFirstResponder()
        return true
    }

    private func report() {
        Probe.reportState("Schedule", state, owner: self)
    }
}

/// Hosts the UIKit screen in the SwiftUI stack.
struct ScheduleScreen: UIViewControllerRepresentable {
    let analytics: Analytics

    func makeUIViewController(context: Context) -> ScheduleViewController { ScheduleViewController(analytics: analytics) }

    func updateUIViewController(_ controller: ScheduleViewController, context: Context) {}
}
