---
name: probe-ios
description: Add probe to an iOS app in SwiftUI or UIKit, so an agent can drive it on the simulator, check the screen, back stack, analytics events and state it reports, and leave end-to-end flows in YAML. Use when an iOS app needs E2E tests, when checking a change in the simulator, or when a flow must run on iOS.
---

# Probe on iOS

Written for any coding agent.

Probe has two parts on iOS. `AnateroProbe` is a Swift package inside the app, Debug builds only. It reports the screens, state and events. The runner is an XCUITest bundle that the `probe` command starts on the simulator. It reads the screen and taps, types, swipes and answers alerts. Flows are the same YAML as on the web and desktop.

## Add it

1. Add the Swift package `AnateroProbe` (in the `ios/` folder of anatero-cmp-probe) to the app target. Nothing else. Release builds compile it to nothing, so don't add `#if DEBUG` around its calls.
2. Wrap the root once: `ProbeRoot(ProbeApp("<App>", onBack: router.back, onHome: router.home)) { RootView() }`. UIKit: `Probe.start(ProbeApp(...))` at launch.
3. On each screen's root view: `.probeScreen("<Screen>")`, with `address:` when it has a deep link. UIKit: `Probe.screenAppeared("<Screen>", owner: self)` in `viewDidAppear`, `Probe.screenRemoved(owner: self)` in `deinit`, or `Probe.reportNavigation` with the whole stack.
4. On the state a flow should wait for: `.probeState("<Screen>", model.state)`. UIKit: `Probe.reportState("<Screen>", state, owner: self)` each time it changes (a `didSet` does it), and `Probe.stateCleared(owner: self)` in `deinit`. Pass a struct or an enum. Flows read it by dotted path (`items.count`, `error`, `filter`), as text.
5. Where the app's analytics logs an event: `Probe.reportEvent(name, params, sent:)`. Screen views are `screen_view` with `screen_name`. With no analytics: `ProbeApp(..., screenViewsFromScreens: true)`.
6. Name everything a person acts on: `.accessibilityIdentifier("<screen>_<what>_<kind>")`, for example `lamps_screen_add_button`, `add_lamp_screen_name_text_field`. A row in a list gets its item's id in the middle: `lamps_screen_porch_row`.

## Check it

```bash
probe ios --app <path/to/App.app> --device "iPhone 16" &     # builds the runner once, then starts it
probe dumpUiTree                                             # ids, roles, names, bounds
probe tap --id lamps_screen_add_button
probe getCurrentRoute
probe getState Lamps
```

Build the app for the simulator first:

```bash
xcodebuild build -scheme <App> -destination "platform=iOS Simulator,name=iPhone 16" -derivedDataPath build
```

Its `.app` is then in `build/Build/Products/Debug-iphonesimulator/`.

## Write a flow

`probe/flows/<area>/<case>.yaml`, one tool per step, ids rather than words:

```yaml
name: Add a lamp
steps:
  - getCurrentRoute: { is: Lamps }
  - tap: { id: lamps_screen_add_button }
  - setText: { into: { id: add_lamp_screen_name_text_field }, text: Garden }
  - tap: { id: add_lamp_screen_save_button }
  - waitForState: { viewModel: Lamps, fields: { lamps.count: 4 } }
  - assertVisible: { id: lamps_screen_garden_row }
  - dumpScreenViews: { last: Lamps }
```

```bash
probe run-flow probe/flows/**/*.yaml --ios <path/to/App.app> --device "iPhone 16" --report build/probe
```

- After anything that loads or saves, use `waitForState`, never `wait:`.
- Answer a permission prompt with `systemWaitFor: { role: button, name: Allow }`, then `systemAcceptDialog: {}` or `systemDismissDialog: {}`. Given the `.app`, each case starts from a fresh install, so the prompt shows every time.
- A deep link is `navigate: myapp://items/42`. A flow's `open:` with no scheme is skipped on iOS, so one flow can serve every platform.
- When a step fails, read the screenshot and the UI tree it names. Fix the app, not the flow, unless the flow reaches the screen the wrong way.

## Traps

- A text target matches words it contains: `Allow` also matches "Don’t Allow", which comes first. Use `role` and `name` (exact), or `systemAcceptDialog`.

- A SwiftUI `Toggle` with a label is one element as wide as the row. Probe taps its trailing end; a custom switch should keep the switch there.
- A screen covered by another isn't redrawn, so its `.probeState` changes show once it is on top again. Wait for the state of the screen on top.
- Computed properties don't appear in state; only stored ones do.
- Only one simulator per app port: for a second one, pass `--app-port` and `--port`.
