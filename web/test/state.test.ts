import { describe, expect, it } from "vitest";
import { changesOf, fieldsOf, StateRecorder } from "../src/state.js";

describe("fieldsOf", () => {
  it("flattens plain objects by dotted path, as text", () => {
    expect(fieldsOf({ list: { loading: false, items: [1, 2] }, query: "", error: null, count: 3 })).toEqual({
      "list.loading": "false",
      "list.items": "[1,2]",
      query: "",
      error: "null",
      count: "3",
    });
  });

  it("names a value that isn't an object `value`", () => {
    expect(fieldsOf("Harbor")).toEqual({ value: "Harbor" });
    expect(fieldsOf(undefined)).toEqual({ value: "null" });
    expect(fieldsOf({})).toEqual({ value: "{}" });
  });
});

describe("changesOf", () => {
  it("lists only the fields that differ", () => {
    expect(changesOf({ a: "1", b: "x" }, { a: "2", b: "x", c: "new" })).toEqual({
      a: { from: "1", to: "2" },
      c: { from: null, to: "new" },
    });
  });
});

describe("StateRecorder", () => {
  it("numbers states by name, answers getState and records a trace", () => {
    let t = 0;
    const r = new StateRecorder(1000, () => ++t);
    const first = {};
    const second = {};
    r.created(first, "LanternState", { lit: false });
    r.created(second, "LanternState", { lit: true });
    r.state(first, { lit: true });
    r.state(first, { lit: true });
    r.screen("Lantern", "/lanterns/1");

    expect(r.stateOf("LanternState#1")).toMatchObject({ id: "LanternState#1", fields: { lit: "true" } });
    expect(r.stateOf("LanternState")).toMatchObject({ id: "LanternState#2" });
    expect(r.stateOf(null)).toMatchObject({ id: "LanternState#2" });
    expect(() => r.stateOf("Nope")).toThrow(/No state named Nope/);

    const trace = r.trace(-1, 200, "LanternState#1");
    expect(trace.entries.map((e) => e.kind)).toEqual(["created", "state", "screen"]);
    expect(trace.entries[1].changes).toEqual({ lit: { from: "false", to: "true" } });
    expect(trace.next).toBe(3);

    r.cleared(first);
    expect(r.viewModels().viewModels.map((v) => v.id)).toEqual(["LanternState#2"]);
  });

  it("keeps the last entries only", () => {
    const r = new StateRecorder(3);
    const owner = {};
    r.created(owner, "S", 0);
    for (let i = 1; i <= 5; i++) r.state(owner, i);
    expect(r.trace().entries.map((e) => e.seq)).toEqual([3, 4, 5]);
  });

  it("fails clearly with nothing reported", () => {
    expect(() => new StateRecorder().stateOf(null)).toThrow(/useProbeState/);
  });
});
