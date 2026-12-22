import { afterEach, beforeEach, describe, expect, it } from "vitest";
import { matchesPattern, ProbeCore } from "../src/probe.js";

function fresh(): ProbeCore {
  delete globalThis.__anateroProbe;
  return new ProbeCore();
}

describe("registry", () => {
  beforeEach(() => history.replaceState(null, "", "/"));

  it("writes the same contract as the Compose web registry, marked as the DOM toolkit", () => {
    const core = fresh();
    let backs = 0;
    core.start({ name: "Lantern", version: "1.0", homeAddress: "/", onBack: () => backs++ });
    const reg = globalThis.__anateroProbe!;
    expect(reg.app).toEqual({ name: "Lantern", version: "1.0", homeAddress: "/", platform: "web", toolkit: "dom" });
    expect(reg.ids).toEqual({});
    reg.back!();
    expect(backs).toBe(1);
    expect(reg.home).toBeNull();
  });

  it("answers state and trace as JSON, and errors as { error }", () => {
    const core = fresh();
    core.registry();
    const reg = globalThis.__anateroProbe!;
    expect(JSON.parse(reg.state(null))).toEqual({ error: expect.stringContaining("No state") });
    core.states.created({}, "HomeState", { lanterns: 3 });
    expect(JSON.parse(reg.state("HomeState"))).toMatchObject({ id: "HomeState#1", fields: { lanterns: "3" } });
    expect(JSON.parse(reg.viewModels()).viewModels).toHaveLength(1);
    expect(JSON.parse(reg.trace(-1, 10, null)).entries[0]).toMatchObject({ kind: "created", viewModel: "HomeState#1" });
  });

  it("logs events, and clear() empties them", () => {
    const core = fresh();
    core.reportEvent("lantern_lit", { lantern: "1" });
    expect(globalThis.__anateroProbe!.events).toMatchObject([{ name: "lantern_lit", params: { lantern: "1" }, sent: true }]);
    globalThis.__anateroProbe!.clear();
    expect(globalThis.__anateroProbe!.events).toEqual([]);
  });
});

describe("screens", () => {
  beforeEach(() => history.replaceState(null, "", "/"));

  it("logs one screen view per screen on top, and names the back stack", () => {
    const core = fresh();
    core.start({ name: "Lantern" });
    core.showScreen("Home");
    core.showScreen("Home");
    history.pushState(null, "", "/lanterns/2");
    core.showScreen("Lantern");
    const reg = globalThis.__anateroProbe!;
    expect(reg.events.map((e) => e.params.screen_name)).toEqual(["Home", "Lantern"]);
    expect(reg.events[0].sent).toBe(false);
    expect(reg.backStack[reg.backStack.length - 1]).toEqual({ screen: "Lantern", address: "/lanterns/2" });
  });

  it("publishes no back stack until the app names a screen", () => {
    const core = fresh();
    core.start({ name: "Lantern" });
    core.reportScreens([{ screen: "Lantern", address: "/lanterns/{id}" }]);
    history.pushState(null, "", "/lanterns/2");
    core.reportScreens([{ screen: "Lantern", address: "/lanterns/{id}" }]);
    expect(globalThis.__anateroProbe!.backStack).toEqual([]);
    core.showScreen("Lantern");
    expect(globalThis.__anateroProbe!.backStack.at(-1)).toEqual({ screen: "Lantern", address: "/lanterns/2" });
  });

  it("leaves screen views to the app's analytics when asked", () => {
    const core = fresh();
    core.start({ name: "Lantern" }, { screenViews: "analytics" });
    core.showScreen("Home");
    expect(globalThis.__anateroProbe!.events).toEqual([]);
  });

  it("takes the app's own back stack when it reports one", () => {
    const core = fresh();
    core.reportNavigation([{ screen: "Home", address: "/" }, { screen: "Settings", address: "/settings" }]);
    expect(globalThis.__anateroProbe!.backStack).toEqual([
      { screen: "Home", address: "/" },
      { screen: "Settings", address: "/settings" },
    ]);
  });
});

describe("the Navigation API", () => {
  const saved = (globalThis as { navigation?: unknown }).navigation;
  afterEach(() => {
    (globalThis as { navigation?: unknown }).navigation = saved;
  });

  it("reads the whole stack from the browser's entries, naming them by screen or address pattern", () => {
    const entries = [
      { key: "a", url: "http://localhost/", index: 0 },
      { key: "b", url: "http://localhost/lanterns/7", index: 1 },
      { key: "c", url: "http://localhost/about", index: 2 },
    ];
    const nav = { entries: () => entries, currentEntry: entries[1], addEventListener() {}, removeEventListener() {} };
    (globalThis as { navigation?: unknown }).navigation = nav;
    const core = fresh();
    core.reportScreens([{ screen: "Home", address: "/" }, { screen: "Lantern", address: "/lanterns/{id}" }]);
    expect(core.backStack()).toEqual([
      { screen: "Home", address: "/" },
      { screen: "Lantern", address: "/lanterns/7" },
    ]);
    core.showScreen("LanternDetail", "/lanterns/7");
    expect(core.backStack()[1].screen).toBe("LanternDetail");
  });
});

describe("matchesPattern", () => {
  it("matches {params} to one segment, ignoring query and hash", () => {
    expect(matchesPattern("/lanterns/{id}", "/lanterns/2?x=1#top")).toBe(true);
    expect(matchesPattern("/lanterns/{id}", "/lanterns/2/edit")).toBe(false);
    expect(matchesPattern("/", "/")).toBe(true);
    expect(matchesPattern("/a.b", "/axb")).toBe(false);
  });
});
