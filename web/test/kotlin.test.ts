import { describe, expect, it } from "vitest";
import { kotlinChanges, kotlinFields } from "../src/kotlin.js";
import { StateRecorder } from "../src/state.js";

describe("kotlinFields", () => {
  it("reads a data class's toString by dotted path, as the Compose probe does", () => {
    expect(kotlinFields("HomeUiState(projects=Content(data=[a, b], refreshing=true), query=, error=null)")).toEqual({
      "projects.@type": "Content",
      "projects.data": "[a, b]",
      "projects.refreshing": "true",
      query: "",
      error: "null",
    });
  });

  it("keeps a field whose text holds a comma whole", () => {
    expect(kotlinFields("S(title=Hello, world, busy=false)")).toEqual({ title: "Hello, world", busy: "false" });
  });

  it("names anything else `value`", () => {
    expect(kotlinFields("Loading")).toEqual({ value: "Loading" });
    expect(kotlinFields("Empty()")).toEqual({ value: "Empty()" });
  });
});

describe("kotlinChanges", () => {
  it("compares the same data class field by field", () => {
    expect(kotlinChanges("S(a=1, b=X(c=2))", "S(a=1, b=X(c=3))")).toEqual({ "b.c": { from: "2", to: "3" } });
  });

  it("compares different types whole", () => {
    expect(kotlinChanges("S(a=Loading)", "S(a=Error(why=x))")).toEqual({ a: { from: "Loading", to: "Error(why=x)" } });
  });
});

describe("StateRecorder with Kotlin ViewModels", () => {
  it("names them by class, reads their fields and traces their loads", () => {
    const r = new StateRecorder(1000, () => 1);
    const vm = {};
    r.createdKotlin(vm, "HomeViewModel", "HomeUiState(busy=true)");
    r.loading(vm, true);
    r.stateKotlin(vm, "HomeUiState(busy=true)", "HomeUiState(busy=false)");
    r.loadStopped(vm, false, null);
    expect(r.stateOf("HomeViewModel")).toMatchObject({ id: "HomeViewModel#1", fields: { busy: "false" }, loading: false });
    expect(r.trace().entries.map((e) => e.kind)).toEqual(["created", "loadStarted", "state", "loadStopped"]);
    r.loadStopped(vm, false, "OfflineException: no answer");
    expect(r.trace().entries.at(-1)).toMatchObject({ kind: "loadFailed", detail: "failed: OfflineException: no answer" });
    r.cleared(vm);
    expect(r.viewModels().viewModels).toEqual([]);
  });
});
