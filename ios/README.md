# AnateroProbe: probe for iOS apps

Lets an agent, or a person, see and drive an iOS app in SwiftUI or UIKit on the simulator. It checks what the app reports: the screen on top, the back stack, screen views, analytics events and state. It also runs probe's YAML flows. These are the same tools and the same flow files as probe on the web and desktop, from the same `probe` command. Debug builds only.

It has two parts:

| Part | Where it runs | What it does |
|---|---|---|
| `AnateroProbe` (this Swift package) | Inside the app, in Debug builds | `ProbeRoot`, `.probeScreen`, `.probeState`, `Probe.reportEvent`: what the app reports, served on 127.0.0.1:4252. In any other configuration the same API compiles to nothing and nothing listens. |
| The runner (`Runner/`) | An XCUITest bundle on the simulator, never in the app | Probe's tools on 127.0.0.1:4250 (the simulator shares the Mac's loopback). It reads the screen in one XCUITest snapshot and taps, types and swipes. It also answers alerts and permission prompts. It asks the app for what the app reported. |

The runner works with any app. Without AnateroProbe in the app, the UI tools still work (tree, taps, typing, alerts, screenshots). The tools that read what the app reports answer 501 and say why.

## Add it to an app

1. Add the package: in Xcode, File > Add Package Dependencies > Add Local (or its Git URL), product `AnateroProbe`, to the app target. Only Debug builds compile it in. That's the `ANATERO_PROBE` flag `Package.swift` sets for the debug configuration.
2. Wrap the UI once, and name the screens and the state flows will check:

```swift
import AnateroProbe

@main
struct LanternApp: App {
    @StateObject private var router = Router()

    var body: some Scene {
        WindowGroup {
            ProbeRoot(ProbeApp("Lantern", onBack: router.back, onHome: router.home)) {
                LampsScreen()
            }
        }
    }
}

// Each screen's root view:
List { … }
    .probeScreen("Lamps", address: "lantern://lamps")   // joins the back stack while it is in the hierarchy
    .probeState("Lamps", model.state)                     // getState / waitForState read it: lamps.count, error…
```

3. Give everything a person acts on an automation id, with `.accessibilityIdentifier("lamps_screen_add_button")`. The ids are `<screen>_<what>_<kind>`, the same ones the Compose and web apps use.
4. Hand analytics events to probe where your analytics logs them: `Probe.reportEvent(name, params, sent: true)`. Screen views are `screen_view` with `screen_name`. An app with no analytics can pass `ProbeApp(…, screenViewsFromScreens: true)`, and probe logs one each time the screen on top changes.

UIKit apps call the same API without the modifiers (Lantern's `ScheduleViewController` does):

```swift
Probe.start(ProbeApp("Lantern", onBack: { nav.popViewController(animated: true) }))  // in application(_:didFinishLaunching…)
Probe.screenAppeared("Lamps", owner: self)       // viewDidAppear
Probe.screenRemoved(owner: self)                 // in deinit (or when popped or dismissed), with Probe.stateCleared(owner: self)
Probe.reportState("Lamps", viewModel.state, owner: viewModel)   // each time it may have changed
Probe.reportNavigation([ProbeRoute("Lamps"), ProbeRoute("Lamp", address: "lantern://lamps/porch")])  // or the whole stack, if your coordinator knows it
```

### What state looks like

`.probeState(name, value)` and `Probe.reportState` take any value. Probe reads it with `Mirror`, field by field, as text. A struct gives dotted paths. An enum gives its case name, with its payload under it. A collection is whole, with its `count` beside it. `nil` is `null`. Computed properties don't show, because `Mirror` only sees stored ones.

```
probe getState Lamp
  lamp.on: true · lamp.name: Porch · reminder: set
probe waitForState Lamps --field lamps.count --is 4
```

Each `.probeState` is named `<name>#<n>`, like the Compose probe's ViewModels. It lives as long as its view. A view SwiftUI doesn't draw, such as a screen under a pushed one, reports its next change when it is drawn again. So wait for the state of the screen on top.

## Run it

```bash
probe ios --app path/to/Lantern.app --device "iPhone 16" &   # or --app com.example.lantern, if it's installed
probe dumpUiTree
probe tap --id lamps_screen_porch_row
probe getState Lamp
probe run-flow probe/flows/*.yaml --ios path/to/Lantern.app --device "iPhone 16" --report build/probe
```

- `probe ios` picks the simulator (`--device` takes a name or a UDID; otherwise it uses a booted iPhone, else the newest). It boots it and installs the app. It then builds the runner (the first time takes a minute; later builds are incremental, in `~/Library/Caches/anatero-probe/ios-runner`), starts it, and waits until it answers.
- A run that is stopped (Ctrl+C, a timeout) stops its runner, and a runner an earlier run left behind is stopped when the next one starts.
- `run-flow --ios` does the same once, then runs each case from a fresh launch. Given the `.app`, it also gives each case a fresh install, so permission prompts are asked again and nothing saved leaks between cases. Cases run one by one.
- The runner's project is found in `ios/` beside the `probe` command (its zip carries it), in a anatero-cmp-probe checkout above the working directory, or at `$PROBE_IOS_RUNNER`.
- Ports: the runner listens on `--port` (4250) and the app on `--app-port` (4252). The runner launches the app with `ANATERO_PROBE_APP_PORT`, so two simulators can each have their own.
- Both answer only the `probe` command: a call to `127.0.0.1` or `localhost` on their own port, with no `Origin`, bringing the run's token (the main README, "Who can call it"). `probe ios` makes a new token each start and hands it to the runner (`TEST_RUNNER_PROBE_TOKEN`), which launches the app with it in `ANATERO_PROBE_TOKEN`. An app with no token answers nothing. The runner checks that the app answering on its port is the one it drives, by bundle id. Another app's debug build left running holds the port, and a suspended app never answers. In both cases the app's tools say so and the UI tools still work.

To build the sample and run its flows:

```bash
cd ios/Samples/Lantern
xcodebuild build -project Lantern.xcodeproj -scheme Lantern -destination "platform=iOS Simulator,name=iPhone 16" -derivedDataPath build
probe run-flow probe/flows/*.yaml --ios build/Build/Products/Debug-iphonesimulator/Lantern.app --device "iPhone 16"
```

## The tools on iOS

| Tool | On iOS |
|---|---|
| `dumpUiTree` | One XCUITest snapshot, only what is on screen: id (`accessibilityIdentifier`), role (from the element type), name (the label, or a field's placeholder), text (a field's value), bounds in points, enabled, `checked` for switches, `selected`. `focused` is always false: XCUITest doesn't say which field has the keyboard |
| `tap`, `doubleTap`, `longPress` | XCUITest taps at the element's center. A switch with its label is tapped at its trailing end, where the switch is |
| `setText` | Taps the end of the field, deletes what is there, types |
| `scroll`, `swipe`, `fling`, `drag` | XCUITest drags at different speeds; `drag` holds first |
| `pressKey` | Characters, `Enter`, `Tab`, `Backspace`, `Space`. Others answer 501 |
| `showSoftKeyboard`, `hideSoftKeyboard` | Taps the field; the app resigns the first responder (needs AnateroProbe) |
| `getScreenshot` | The simulator's screen, at its pixel scale |
| `waitForElement`, `assertVisible`, `assertNotVisible`, `getToggleState` | ✓ |
| `getCurrentRoute`, `getBackStack`, `getNavigationMap` | From the app (`.probeScreen`, `Probe.reportNavigation`, `Probe.reportScreens`); the map's actions from the runner |
| `pressBack` | The app's `onBack`, else the navigation bar's back button |
| `pressHome` | The app's `onHome` |
| `navigate` | A deep link with its scheme (`lantern://lamps/hall`). A flow's `open:` without one is skipped |
| `dumpAnalyticsEvents`, `dumpScreenViews`, `clearScreenViews` | From the app |
| `dumpViewModels`, `getState`, `waitForState`, `dumpTrace` | From the app's `.probeState` and `Probe.reportState`. `loading` is always false |
| `systemAccessStatus`, `armSystemAccess`, `disarmSystemAccess` | Always armed: iOS alerts wait until they are answered |
| `systemDumpTree`, `systemTap`, `systemSetText`, `systemWaitFor`, `systemAssertVisible` | The springboard's alerts and permission prompts, and the app's own alerts |
| `systemAcceptDialog`, `systemDismissDialog` | The alert's Allow/OK, or Don't Allow/Cancel; else its last or first button |
| `systemBack` | 501: iOS has no system Back |
| `appInfo`, `logs` | The app's, with the runner's beside them |

Not yet: `seed:` steps on iOS (no way to hand the app a session yet), video, real devices (they need `iproxy`), several cases at once, and the `--sizes` of the web (a simulator is its own size).

## Layout

```
Package.swift                    AnateroProbe (in the app) and AnateroProbeKit (shared: HTTP, JSON, targets, state)
Sources/AnateroProbe             ProbeRoot, .probeScreen, .probeState, Probe, the app's server
Sources/AnateroProbeKit          No UIKit: the HTTP server, the state recorder, the screen stack, the navigation map
Runner/ProbeRunner.xcodeproj     The XCUITest runner (ProbeRunner.swift, Driver.swift)
Samples/Lantern                  The sample app and its flows (probe/flows)
Tests                            swift test, on the Mac
```

Test: `swift test` here. The flows: as above, on a simulator.
