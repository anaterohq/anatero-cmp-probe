---
name: probe-web
description: Add probe to a React (or other DOM) web app so an agent can read and drive it and run end-to-end flows in YAML — @anatero/probe-web in debug builds only with its no-op twin for release, <ProbeRoot>, useProbeScreen and useProbeState in every screen, data-testid on every element a person acts on, and a flow that runs with probe run-flow. Use when adding probe to a web app that isn't Compose, adding a screen to one, or writing its flows.
---

# probe-web

Probe lets you check a change the way a person would, then leave a flow behind that checks it again on every later change. For a web app not written in Compose, the app carries `@anatero/probe-web` in debug builds; the `probe` command reads the page and drives it. The tools and the flow YAML are the same as for a Compose app, so one flow can test the same app on any stack.

## Add it to an app (once)

1. **Debug builds only.** Release builds take `@anatero/probe-web/noop`: the same API, doing nothing, writing nothing into the page. Pick it in the bundler, for example with Vite:

   ```ts
   resolve: { alias: process.env.PROBE === "true" ? {} : { "@anatero/probe-web": "@anatero/probe-web/noop" } }
   ```

   Check it: build for release and search the output for `__anateroProbe`. It must not be there.

2. **Wrap the app** at its root, with every screen and its address pattern:

   ```tsx
   <ProbeRoot app={{ name: "Lantern", version, homeAddress: "/" }} screens={[{ screen: "Home", address: "/" }, { screen: "Lantern", address: "/lanterns/{id}" }]}>
   ```

3. **Analytics.** Where the app logs an event, also call `Probe.reportEvent(name, params, sent)`. If the app logs its own screen views, add `screenViews="analytics"` to `ProbeRoot`; otherwise probe logs one `screen_view` per screen.

## In every screen

```tsx
useProbeScreen("Lantern");                                     // its name, once, at the top
useProbeState("LanternState", { id, name, lit, dirty });       // what it shows and why: plain data
```

- Name the screen as it appears in `ProbeRoot`'s `screens`.
- Report the state the screen draws from, as plain data (objects, arrays, text, numbers, booleans). Flows read it by dotted path, `list.loading`, compared as text.
- Give every element a person acts on, and every one a flow checks, a `data-testid`: `<screen>_<element>_<type>`, like `lantern_screen_save_button`. Never reuse one on the same screen.
- A field needs a `<label>` (or `aria-label`): it is the field's name in the tree.

## Check it by hand

```bash
probe web --url http://localhost:4317 &
probe dumpUiTree                 # every element: [id] role "name" = "value" @x,y
probe tap --id lantern_screen_save_button
probe getCurrentRoute
probe getState LanternState
```

Serve a debug build with SPA fallback (`vite preview` does), or deep addresses answer 404.

## Leave a flow

One file per path through the app, in `probe/flows/`, one tool per step:

```yaml
name: Rename and light a lantern
sizes: [wide, phone]
open: /
steps:
  - tap: { id: home_screen_lantern_2 }
  - getCurrentRoute: { is: Lantern }
  - setText: { into: { id: lantern_screen_name_field }, text: Quay lantern }
  - tap: { id: lantern_screen_lit_checkbox }
  - waitForState: { viewModel: LanternState, fields: { name: Quay lantern, lit: true } }
  - tap: { id: lantern_screen_save_button }
  - dumpScreenViews: { last: Home }
```

```bash
probe run-flow probe/flows/*.yaml --url http://localhost:4317 --sizes wide,phone
```

- Target by id. Use `text` or `role` and `name` only for what a person reads (a title, a row).
- After an action that loads or saves, wait with `waitForState` or `waitForElement`, never `wait`.
- A failed step keeps a picture, the tree and the trace: read them before changing the flow.

## Don't

- Don't import `@anatero/probe-web` in a release build, and don't put secrets or personal data in `useProbeState` or event params: it is readable from the page.
- Don't add ids by position (`row_3`) when the data has its own (`row_<id>`).
- Don't replace unit tests with flows: a flow checks one path, not every case.
