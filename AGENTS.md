# anatero-cmp-probe

Read the README first. Apache-2.0: a new dependency must be Apache-2.0, MIT or BSD.

- Modules: `probe-model` (shared, plain Kotlin), `probe` (in the app, debug builds), `probe-noop` (the same public API, doing nothing: keep the two in step), `probe-cli` (JVM app).
- `web/`: `@anatero/probe-web`, the npm library for DOM apps (React first), with its no-op twin `noop.ts` (keep the two in step), the Lantern sample in `web/sample/` and the skill draft in `web/skill/`. Test with `cd web && npm test`; the sample's flow is the end-to-end check (`web/README.md`). It isn't part of `./gradlew check`. The CLI reads it in `WebDriver.kt`'s DOM mode.
- `ios/`: probe for iOS in Swift (`ios/README.md`): the `AnateroProbe` package in the app, the XCUITest runner the CLI starts (`probe ios`, `run-flow --ios`, `IosRunner.kt`), and the Lantern sample. Test with `swift test` in `ios/`, and Lantern's flows on a simulator.
- Every tool is in `Tool` (probe-model). A new one needs: the iOS runner (`ios/Runner/ProbeRunner/Driver.swift`, or `ProbeState.swift` when the app answers it), the web driver (`probe-cli/.../WebDriver.kt`, and `web/` when a DOM app answers it), desktop and Android (what they share is `probe/src/jvmAndAndroidMain`, then `Probe.jvm.kt` and `Probe.android.kt` for what's each one's), the CLI's argument mapping and flows (`Main.kt`, `Flow.kt`), and the plan's table.
- Public API needs `explicitApi()` modifiers and KDoc.
- Context parameters are for scopes and other ambient UI context (such as a LookaheadScope, SharedTransitionScope or AnimatedVisibilityScope), never for injected dependencies: those stay constructor parameters. A property that exposes a read-only view of a mutable value uses an explicit backing field.
- `sample/`: Lantern in Compose, on Android and desktop, with flows in `sample/flows`: the end-to-end check for both drivers (README, "The sample").
- The public API is recorded in `api/`. After changing it on purpose, run `./gradlew updateKotlinAbi` and commit `api/`; `check` fails on any change that is not recorded.
- Test: `./gradlew check`.
- Release: bump `version` in version.properties and `web/package.json` together, merge, then push the tag `v<version>`. The `release` workflow checks that the three agree, publishes probe-model, probe and probe-noop to https://maven.anatero.com (signed), puts `probe-<version>.zip`, its `.sha256` and `anatero-probe-web-<version>.tgz` on the GitHub release, and publishes `@anatero/probe-web` to npm. AnateroProbe for iOS is read from the tag through the root `Package.swift`, which points at `ios/` (keep its targets in step with `ios/Package.swift`).
