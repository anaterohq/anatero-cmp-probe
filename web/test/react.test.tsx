import { act, StrictMode, useState } from "react";
import { createRoot } from "react-dom/client";
import { describe, expect, it } from "vitest";
import { ProbeRoot, useProbeScreen, useProbeState } from "../src/index.js";

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

let toggle: () => void = () => {};

function Home() {
  const [lit, setLit] = useState(false);
  toggle = () => setLit((l) => !l);
  useProbeScreen("Home");
  useProbeState("HomeState", { lit, lanterns: ["Harbor"] });
  return <p data-testid="home_title">Lanterns</p>;
}

describe("React", () => {
  it("reports the screen and its state once under StrictMode, and clears the state on unmount", async () => {
    delete globalThis.__anateroProbe;
    history.replaceState(null, "", "/");
    const div = document.createElement("div");
    const root = createRoot(div);
    await act(async () => {
      root.render(
        <StrictMode>
          <ProbeRoot app={{ name: "Lantern" }} screens={[{ screen: "Home", address: "/" }]}>
            <Home />
          </ProbeRoot>
        </StrictMode>,
      );
    });
    await act(async () => new Promise((r) => setTimeout(r, 50)));
    const reg = globalThis.__anateroProbe!;
    expect(reg.app.name).toBe("Lantern");
    expect(reg.events.filter((e) => e.name === "screen_view").map((e) => e.params.screen_name)).toEqual(["Home"]);
    expect(JSON.parse(reg.viewModels()).viewModels.map((v: { id: string }) => v.id)).toEqual(["HomeState#1"]);

    await act(async () => toggle());
    expect(JSON.parse(reg.state("HomeState")).fields).toEqual({ lit: "true", lanterns: '["Harbor"]' });

    await act(async () => root.unmount());
    await act(async () => new Promise((r) => setTimeout(r, 5)));
    expect(JSON.parse(reg.viewModels()).viewModels).toEqual([]);
  });
});

