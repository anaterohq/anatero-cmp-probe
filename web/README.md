# @anatero/probe-web

Probe for web apps not written in Compose, React first. With it, the `probe` command reads and drives the page, and checks what the app reports, with the same tools and the same flow YAML as a Compose app. In debug builds only.

## What it adds

`probe web` already drives a page in Chromium. With `@anatero/probe-web` in the app, the page also tells probe what a person can't see:

| Probe reads | From |
|---|---|
| Elements, by id | The DOM: roles from tags and ARIA, names from labels and text, `data-testid` as the id |
| The current screen and the back stack | `useProbeScreen(name)` in each screen, named on the browser's history (the Navigation API); or the app's own stack, through `Probe.reportNavigation` |
| Screen views | One `screen_view` each time the screen on top changes, or the app's analytics through `Probe.reportEvent` |
| Analytics events | `Probe.reportEvent(name, params, sent)` |
| State, the web's ViewModels | `useProbeState(name, value)`: fields by dotted path for `getState` and `waitForState`, changes for `dumpTrace` |

It writes them into `globalThis.__anateroProbe`, the same contract as the Compose probe's web registry, marked `toolkit: "dom"`. The CLI sees that mark and reads the DOM instead of Compose's accessibility tree.

## Add it

1. Install it, and give release builds the no-op twin, which has the same API and writes nothing:

   ```bash
   npm install @anatero/probe-web
   ```

   ```ts
   // vite.config.ts: PROBE=true picks probe; every other build, deploys included, takes the no-op.
   resolve: { alias: process.env.PROBE === "true" ? {} : { "@anatero/probe-web": "@anatero/probe-web/noop" } }
   ```

2. Wrap the app, once:

   ```tsx
   <ProbeRoot
     app={{ name: "Lantern", version, homeAddress: "/", onHome: () => navigate("/") }}
     screens={[{ screen: "Home", address: "/" }, { screen: "Lantern", address: "/lanterns/{id}" }]}
   >
     <App />
   </ProbeRoot>
   ```

3. In each screen, name it and report its state:

   ```tsx
   function LanternScreen({ id }: { id: number }) {
     useProbeScreen("Lantern");
     useProbeState("LanternState", { id, name, lit, dirty });
     …
   }
   ```

4. Give every element a person acts on a `data-testid`, `<screen>_<element>_<type>`: `lantern_screen_save_button`.

5. If the app has analytics, call `Probe.reportEvent(name, params, sent)` where it logs each event (`sent: false` when it dropped one, before consent for example), and use `<ProbeRoot screenViews="analytics">` when it logs its own screen views.

6. If the app's ViewModels are Kotlin, behind a Kotlin/JS bridge, report them from the MVI library's observer to `Probe.viewModels` (`created`, `state`, `loadStarted`, `loadStopped`, `cleared`), with each state as its data class `toString()`. Probe reads their fields as the Compose probe does (`projects.refreshing`, `projects.@type`) and names them by class (`HomeViewModel#1`), so `getState` and `waitForState` steps are the same on both apps.

`onBack` and `onHome` are optional: without them `pressBack` uses the browser's history (never leaving the app) and `pressHome` opens `homeAddress`.

## Run it

The DOM mode is in the `probe` command from 0.1.2 on. `--host-rules` (0.1.3) keeps a run off every host it doesn't need, analytics included: `--host-rules "MAP * ~NOTFOUND, EXCLUDE localhost, EXCLUDE 127.0.0.1"`.

```bash
PROBE=true npx vite build && npx vite preview --port 4317        # a debug build, served with SPA fallback
probe run-flow probe/flows/*.yaml --url http://localhost:4317
probe web --url http://localhost:4317 &                          # or by hand
probe dumpUiTree
#   0  [lantern_screen_back_button] button "Back"                       @360,24 45x21
#   3  [lantern_screen_name_field] textbox "Name" = "Harbor lantern"    @360,130 568x21
#   5  [lantern_screen_lit_checkbox] checkbox "Lit" (off)               @364,166 13x13
```

`probe web --dom` reads a page's DOM even without the library: elements and ids work, the screen is its address, and there are no events or state.

## The sample: Lantern

`sample/` is a small React app with three screens, and `sample/flows/rename-lantern.yaml` drives all of it: ids, text, roles, a field with text in it, a checkbox, state, screen views, Back, Home, an address, and a link below the fold.

```bash
cd web && npm install && npm test && npm run build    # the library's tests, then dist/ for the sample
cd sample && npm install && npm run build:probe && npm run preview:probe &
probe run-flow flows/rename-lantern.yaml --url http://localhost:4317 --sizes wide,phone
```

The sample takes the package as an app would, through its `exports` and the alias above. `npm run build` makes the release build: it contains no `__anateroProbe`.
