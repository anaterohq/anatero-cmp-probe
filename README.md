# anatero-cmp-probe

[![Maven Central](https://img.shields.io/maven-central/v/com.anatero.cmp/probe?label=Maven%20Central)](https://central.sonatype.com/artifact/com.anatero.cmp/probe)
[![npm](https://img.shields.io/npm/v/@anatero/probe-web?label=npm)](https://www.npmjs.com/package/@anatero/probe-web)
[![CI](https://github.com/anaterohq/anatero-cmp-probe/actions/workflows/ci.yml/badge.svg)](https://github.com/anaterohq/anatero-cmp-probe/actions/workflows/ci.yml)
[![Kotlin](https://img.shields.io/badge/dynamic/toml?url=https://raw.githubusercontent.com/anaterohq/anatero-gradle-plugins/main/gradle/libs.versions.toml&query=%24.versions.kotlin&label=Kotlin&logo=kotlin&color=7F52FF)](https://kotlinlang.org)
[![Platforms](https://img.shields.io/badge/platforms-android%2024%2B%20%7C%20iOS%20%7C%20JVM%20%7C%20wasm-lightgrey)](#install)
[![API reference](https://javadoc.io/badge2/com.anatero.cmp/probe/API%20reference.svg)](https://javadoc.io/doc/com.anatero.cmp/probe)
[![License](https://img.shields.io/badge/license-Apache%202.0-blue)](LICENSE)

Lets an agent, or a person, see and drive a running Compose Multiplatform app, check what it reports (screens, back stack, analytics events and screen views), and run end-to-end flows written in YAML. In debug builds only.

Artifacts: `com.anatero.cmp:probe` (in the app, debug builds), `com.anatero.cmp:probe-noop` (the same API for release builds, doing nothing), `com.anatero.cmp:probe-model` (shared), and the `probe` command. Package: `com.anatero.cmp.probe`.

Web apps not written in Compose (React first) use [`@anatero/probe-web`](web/README.md): the same tools and flows, with the page's DOM read directly and `data-testid` as ids.

## Why it exists

An agent that changes a screen should check it the way a person would: open it, read it, tap, type and look, then check that the app reported the right screen view. Compose draws on a canvas, so web tools see one picture, and UI test frameworks need a test written and compiled first. Without a shared tool, each project, and each agent, works around that with screenshots and guessed coordinates.

`probe` reads what's on screen as a short list (automation id, role, name, text, bounds, states), acts on elements by id or name, shows what the app reports as it reports it, and runs YAML flows that stay in the repo as end-to-end tests. The same flow file runs on the web, desktop and Android.

Don't use it instead of unit tests: a flow checks a path through the app, not every case. Never ship it: release builds take `probe-noop`.

## Install

```kotlin
kotlin.sourceSets.commonMain.dependencies {
    // Debug builds take probe, everything else probe-noop: pick by build type, or by a Gradle property.
    implementation(if (debug) "com.anatero.cmp:probe:1.0.0" else "com.anatero.cmp:probe-noop:1.0.0")
}
```

On Android, the app module picks by build type, so nothing of probe reaches a release APK (no server, no accessibility service, no `INTERNET` permission):

```kotlin
dependencies {
    debugImplementation("com.anatero.cmp:probe:1.0.0")
    releaseImplementation("com.anatero.cmp:probe-noop:1.0.0")
}
```

A shared module whose targets are JVM and Android only can call probe too: it compiles against `probe-noop` with `compileOnly` and lets each app pick, since the two artifacts have the same classes (`sample/lantern`). Native and web targets can't take a `compileOnly` dependency.

Then make one `Probe` per process, where the app keeps its other app-wide objects (by hand or in any DI framework: probe depends on none), and report to it. Make it there, not in a composable: a recreated Android activity would make a second one, which can't take the port the first still holds. Back and Home reach the navigator the app shows now through a holder the app keeps current:

```kotlin
val probe = Probe(ProbeApp("Tidepool", version, homeAddress = "#/", onBack = { holder.navigator?.back() }, onHome = { holder.navigator?.navigate(Home) }))
ProbeRoot(probe) { AppContent() }                   // how probe reaches Compose: reading, input, screenshots
probe.reportScreens(allScreens)                    // every place and its address, for the navigation map
LaunchedEffect(stack) { probe.reportNavigation(stack.map { ProbeRoute(it.name, it.address) }) }
analytics.observe { event, sent -> probe.reportEvent(event.name, event.params, sent) }   // com.anatero.kmp:analytics
```

And every ViewModel's state, through `com.anatero.kmp:mvi`'s observer (0.1.0 or later), which whatever hands a screen its ViewModel attaches; no ViewModel changes. An app on Koin, for example, adds the optional `mvi-koin`, gets ViewModels with `koinMviViewModel()`, and gives Koin this observer in a debug build:

```kotlin
single<MviObserver> {
    val viewModels = probe.viewModels
    object : MviObserver {
        override fun onCreated(viewModel: MVIViewModel<*, *>, state: Any?) = viewModels.created(viewModel, state)
        override fun onState(viewModel: MVIViewModel<*, *>, old: Any?, new: Any?) = viewModels.state(viewModel, old, new)
        override fun onLoadStarted(viewModel: MVIViewModel<*, *>) = viewModels.loadStarted(viewModel)
        override fun onLoadStopped(viewModel: MVIViewModel<*, *>, cause: Throwable?) = viewModels.loadStopped(viewModel, cause)
        override fun onCleared(viewModel: MVIViewModel<*, *>) = viewModels.cleared(viewModel)
    }
}
```

Name the UI with [`com.anatero.cmp:automation-context`](https://github.com/anaterohq/anatero-cmp-automation-context), so every element has a stable id.

The `probe` command: download `probe-<version>.zip` from the [releases](https://github.com/anaterohq/anatero-cmp-probe/releases), unzip it, run `bin/probe`. It needs Java 17. On first use on the web it downloads Chromium.

Targets: `android · iosArm64 · iosSimulatorArm64 · jvm · wasmJs`. Android and iOS compile, and Android has its driver. A Compose app on iOS hasn't been tried with the iOS runner (`ios/`) yet.

## Use

```bash
probe web --url http://localhost:8080 &          # web: a browser of its own, on 127.0.0.1:4250
probe dumpUiTree                                  # desktop: the app listens on 4251, add --port 4251
probe dumpUiTree --serial emulator-5554           # Android: probe forwards a port to the app through adb
#   7  [welcome_screen_sign_in_tab_button] button "Sign in"     @578,317 75x32
#  10  [welcome_screen_email_text_field] textbox                @442,397 396x64
probe tap --id welcome_screen_sign_in_tab_button
probe setText "ada@example.com" --id welcome_screen_email_text_field
probe pressKey Enter
probe getCurrentRoute
probe dumpScreenViews
probe dumpViewModels                              # the ViewModels alive now, and their state
probe getState TaskViewModel                      # one state, field by field
#   "projects.refreshing": "false", "error": "null", …
probe waitForState HomeViewModel --field projects.refreshing --is false   # until it reads that, 5 s at most
probe dumpTrace --since 40                        # what happened, in order: screens, loads, changed fields
#   41 state HomeViewModel#1  projects.refreshing: false → true
#   42 loadStopped HomeViewModel#1 (failed: IOException: timeout)
probe watch                                       # screen changes, analytics events and ViewModel changes, live
```

| Group | Tools |
|---|---|
| The screen | `dumpUiTree`, `getScreenshot`, `waitForElement`, `assertVisible`, `assertNotVisible`, `getToggleState` |
| Acting | `tap`, `longPress`, `doubleTap`, `setText`, `scroll`, `swipe`, `fling`, `drag`, `pressKey`, `showSoftKeyboard`, `hideSoftKeyboard` |
| Navigation, as the app reports it | `getCurrentRoute`, `getBackStack`, `getNavigationMap`, `pressBack`, `pressHome`, `navigate` |
| What the app reports to analytics | `dumpAnalyticsEvents`, `dumpScreenViews`, `clearScreenViews` |
| Outside the app | `systemAccessStatus`, `armSystemAccess`, `disarmSystemAccess`, `systemDumpTree`, `systemTap`, `systemSetText`, `systemWaitFor`, `systemAssertVisible`, `systemBack`, `systemAcceptDialog`, `systemDismissDialog` |
| The app's ViewModels | `dumpViewModels`, `getState`, `waitForState`, `dumpTrace` |
| The app | `appInfo`, `logs` |

A target is `--id` (an automation id), `--role` and `--name` (exact), `--text` (contained), `--index` among matches, or `--x`/`--y`. `probe help` describes each tool.

### Who can call it

Every probe server (a desktop or Android app's debug build, `probe web`, and on iOS the runner and the app) listens on 127.0.0.1 only, and answers a call only when all three hold, else it answers 403:

- its `Host` is `127.0.0.1:<port>` or `localhost:<port>`, the server's own, so a web page that points its own name at 127.0.0.1 (DNS rebinding) gets nothing;
- it carries no `Origin` header, which browsers add to the calls pages make and the `probe` command never sends;
- it brings the run's token in `X-Anatero-Probe-Token`: 32 random bytes the `probe` command makes, so no other program can guess it.

The `probe` command sends the token by itself. Where it comes from:

| Server | The token |
|---|---|
| `probe web`, `probe ios` | A new one each time they start, kept in `~/.anatero/probe/<port>.token` (readable by you alone) for the commands that follow. `run-flow --url` makes one per case and keeps it in memory. |
| Desktop app | The command makes `~/.anatero/probe/<port>.token` the first time, and the app reads it on every call. Delete the file for a new one. |
| Android app | The command sets the device property `debug.anatero.probe.token` through adb (only adb's shell may set it) the first time, and the app reads it. It lasts until the device restarts. |
| iOS app | The runner launches the app with its own token, in `ANATERO_PROBE_TOKEN`. |

`ANATERO_PROBE_TOKEN`, set for the `probe` command and for the app, wins over all of these: for an app you start some other way (on iOS, with the runner's `PROBE_LAUNCH=0`), set the same value for both.

`navigate` on the web opens only `http` and `https` addresses, never a `file:` or the browser's own pages.

A flow, `probe/flows/sign-in.yaml`, is one tool per step:

```yaml
name: Sign in
open: /
steps:
  - getCurrentRoute: { is: SignIn }
  - tap: { id: welcome_screen_sign_in_tab_button }
  - setText: { into: { id: welcome_screen_email_text_field }, text: ada@example.com }
  - setText: { into: { id: welcome_screen_password_text_field }, text: correct horse battery }
  - tap: { id: welcome_screen_submit_button }
  - waitForElement: Your projects
  - dumpScreenViews: { last: Home }
  - waitForState: { viewModel: HomeViewModel, fields: { projects.refreshing: false, error: null }, timeoutMs: 5000 }
  - getScreenshot: signed-in
```

```bash
probe run-flow probe/flows/*.yaml --url http://localhost:8080     # web, with a video
probe run-flow probe/flows/*.yaml --port 4251                     # desktop
probe run-flow probe/flows/*.yaml --serial emulator-5554          # Android
```

Before an action, probe scrolls an element that's out of view into it (Compose doesn't place, or in a lazy list compose, what's off screen), and waits until it stops moving, so a dialog that's still opening takes the tap.

After an action that loads something, use `waitForState`: it reads the state until every field matches, so the flow doesn't race the load. `getState` takes the same `fields`, or `field` and `is`, and checks once. A field is its dotted path in the state, as `getState` prints it, and values compare as text (`false`, `null`, `Unreachable`). When it times out, it says which fields still differ.

It stops a flow at its first failed step, saves a screenshot of that moment, runs the other flows, and exits non-zero.

### Cases, sizes and reports

A flow can say which task it checks and the sizes it runs at, and each step can carry a name for people and a picture choice:

```yaml
name: Create a task
task: PROJ-16                      # optional
sizes: [wide, phone]              # optional, default [wide]
steps:
  - seed: { fixture: project-with-tasks }
  - tap: { id: new_task_button }
    name: Tap New task            # optional, shown in reports
    screenshot: false             # optional: keep a picture after this step, or not
```

```bash
probe run-flow probe/flows/*.yaml --url http://localhost:8080 --server http://localhost:8081 \
  --sizes wide,phone --parallel 4 --retry 1 --report build/probe
```

| Option | What it does |
|---|---|
| `--sizes wide,phone` | The sizes to run at (default `wide`): `wide` is 1280×800, `phone` 390×844. Each flow runs at each of its own `sizes` in this list, a case each; a flow with none is skipped. A `<w>x<h>` here, or `--size`, runs every flow at that size. |
| `--parallel N` | Runs N cases at once (default 1). With `--url` every case gets a browser of its own, so storage and state never leak between cases. Against a desktop app (`--port`) cases run one by one, at the app's own size. |
| `--retry N` | Runs a failed case again, up to N times (default 0). One that passes on a retry is `flaky`, which doesn't fail the run. |
| `--server URL` | The test server, for `seed:` steps. |
| `--report DIR` | Writes `DIR/report.json` and the files it names. |

**`seed:`** calls `POST <server>/test/seed` with `{"fixture": "project-with-tasks"}`. The server answers `{"storage": {"<key>": "<value>"}, "cookies": [{"name": "session", "value": "…", "path": "/auth", "httpOnly": true, "secure": false, "sameSite": "Lax", "expires": 1767225600}], "open": "#/optional/address"}`; every field is optional, and other fields are ignored. On the web, probe puts each pair in the page's localStorage before the app's scripts run and each cookie in the browser for the app's own host (the `--url` address), then opens `open` (or the flow's `open:`, or the app's address) in a fresh load, so the case starts signed in on its own data. A cookie keeps its `path` (default `/`), `httpOnly` and `secure` (default false), `sameSite` (`Strict`, `Lax` or `None`, default `Lax`) and `expires` (epoch seconds; none makes a session cookie), so an HttpOnly session cookie the app never reads still goes with its requests. Desktop apps can't take a seeded session yet: the step fails with "seed needs the web driver".

**The report.** Paths are relative to `DIR`; `<slug>` is the flow's path under `probe/flows`, with `/` as `-` and no extension.

```json
{ "version": 2, "probe": "1.0.0", "startedAt": "…", "finishedAt": "…",
  "flows": [ { "file": "probe/flows/tasks/create.yaml", "name": "Create a task", "task": "PROJ-16",
      "size": "wide", "width": 1280, "height": 800, "status": "passed | failed | flaky | skipped",
      "attempts": 1, "durationMs": 4210, "failedStep": null, "video": "tasks-create/wide/video.webm",
      "steps": [ …,
                 { "index": 1, "name": "Tap New task", "tool": "tap", "args": { "id": "new_task_button" },
                   "status": "passed | failed | notRun", "durationMs": 320, "message": null,
                   "picture": "tasks-create/wide/step-1.png", "screen": "task",
                   "buttons": [ { "id": "save_button", "x": 1040, "y": 24, "width": 96, "height": 40 } ],
                   "pressed": { "id": "new_task_button", "screen": "tasks", "picture": "tasks-create/wide/step-0.png",
                                "bounds": { "x": 1100, "y": 24, "width": 140, "height": 40 } },
                   "videoMs": 1840, "press": { "x": 1170, "y": 44, "videoMs": 1905 } } ],
      "navigationMap": { "screens": [ … ] },
      "failure": null } ],
  "screens": [ { "size": "wide", "screen": "tasks", "address": "#/tasks", "visited": true,
                 "picture": "tasks-create/wide/step-0.png",
                 "buttons": [ { "id": "new_task_button", "bounds": { "x": 1100, "y": 24, "width": 140, "height": 40 },
                                "pressedBy": [ "probe/flows/tasks/create.yaml" ] } ] } ] }
```

- **Steps.** A flow's `open:` is listed first, as `tool: "open"`, `args: {"address": …}`; `index` and `failedStep` count it. `args` is the step's map, or `{"value": …}` for a plain value (`pressKey: Enter`). Steps after a failure are `notRun`.
- **Pictures** (PNG) follow every step that changes the screen: actions, keys, Back and Home, navigation, `open:`, `seed:`, the soft keyboard, the system actions, `waitForElement` and `waitForState`. Reads and checks take none, unless `screenshot: true`. A picture identical to the one before names the earlier file instead.
- **A failed case** keeps a picture of the failed step, `failure.uiTree` (`dumpUiTree`), `failure.trace` (`dumpTrace`, null when the app reports no ViewModels) and `failure.logs`. A flaky case keeps its passing attempt.
- **The video** (WebM, on the web): every case that ran keeps the one of the attempt that counts, passing or not. It is recorded at the case's own size, one pixel for each CSS pixel, as fast as the flow ran, so most steps go by in a blink: a player paces it with the report. A step's `videoMs` is where in the video it started, and `press` is where it pressed the page and when, for a press by id, text, role or point alike. Both are null for a step that never ran, and `press` for one that pressed nothing. They are right to within a few frames.
- **A skipped case** has `size`, `width` and `height` null, `attempts` 0, and every step `notRun`. Against a desktop app, `size` is null too and the files go in `<slug>/app/`.
- **The navigation map.** Each picture is read with `dumpUiTree` as it's taken: the step names the `screen` the app was on and lists its `buttons`, the navigation map's actions (an automation id, enabled, and a role a person acts on or an id ending in `_button`, `_row`, `_chip`...), with their bounds in the picture's own pixels. A picture's buttons are listed on the first step that kept it. A step that presses a button by id (`tap`, `doubleTap`, `longPress`, `setText`'s `into`) has `pressed`: the button, the screen it was pressed on, and where it was on that screen's last picture before the press (null when that picture didn't show it). A case keeps the app's `getNavigationMap` after it ran, as `navigationMap`.
- **`screens`** merges it all per size, so an app can draw a screen's picture with a pin on each button: every screen the app declared (`reportScreens`) or showed, whether a flow reached it, the one of its pictures that shows the most buttons, and each button's bounds on it and the flows that pressed it. A button seen only on another picture of the screen, or pressed where no picture showed it, has `bounds` null.
- **What it can't see.** A button with no automation id isn't counted. A button that only shows in a state no flow reached isn't seen. A button that moves after its picture (an animation, a late layout) keeps the bounds it had on the picture. An id seen several times on one picture, as a list's rows are, counts once, at its first place.
- **Units.** `dumpUiTree` answers in the app's own units, with a `window` in the same units where they aren't the picture's: CSS pixels on the web, points on iOS. The report scales the bounds by the picture's width over the window's. On Android and desktop the tree is already in the picture's pixels, and there's no `window`.

## The sample: Lantern

`sample/` is Lantern in Compose, the same app as `@anatero/probe-web`'s React sample, with the same ids: `sample/lantern` (the screens), `sample/android` and `sample/desktop`. `sample/flows/rename-lantern.yaml` passes, unchanged, on the web (against the React Lantern), on desktop and on Android; `discard-changes.yaml` adds a dialog and a menu. On Android, `lantern://lanterns/3` is a deep link for `navigate`.

```bash
./gradlew :sample:android:installDebug        # then open Lantern on the device
probe run-flow sample/flows/*.yaml --serial emulator-5554
./gradlew :sample:desktop:run &
probe run-flow sample/flows/*.yaml --port 4251
```

## Contribute

```bash
./gradlew check
```

See [CONTRIBUTING.md](CONTRIBUTING.md).
