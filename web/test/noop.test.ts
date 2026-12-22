import { describe, expect, it } from "vitest";
import * as debug from "../src/index.js";
import * as release from "../src/noop.js";

describe("noop", () => {
  it("has the same API as the debug entry", () => {
    expect(Object.keys(release).sort()).toEqual(Object.keys(debug).sort());
    expect(Object.keys(release.Probe).sort()).toEqual(Object.keys(debug.Probe).sort());
    expect(release.Probe.enabled).toBe(false);
  });

  it("writes nothing into the page", () => {
    delete globalThis.__anateroProbe;
    release.Probe.start({ name: "Lantern" });
    release.Probe.reportEvent("x");
    release.useProbeScreen("Home");
    expect(globalThis.__anateroProbe).toBeUndefined();
  });
});
