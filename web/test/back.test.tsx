import { act, useEffect, useState } from "react";
import { createRoot } from "react-dom/client";
import { expect, it } from "vitest";
import { ProbeRoot, useProbeScreen } from "../src/index.js";

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

function Screen({ name }: { name: string }) {
  useProbeScreen(name);
  return <p>{name}</p>;
}

let goTo: (path: string) => void = () => {};

function Router() {
  const [path, setPath] = useState(location.pathname);
  useEffect(() => {
    const onPop = () => setPath(location.pathname);
    window.addEventListener("popstate", onPop);
    return () => window.removeEventListener("popstate", onPop);
  }, []);
  goTo = (p: string) => {
    history.pushState(null, "", p);
    setPath(p);
  };
  return path === "/about" ? <Screen key="about" name="About" /> : <Screen key="home" name="Home" />;
}

const settle = () => act(async () => new Promise((r) => setTimeout(r, 60)));

it("never reports the leaving screen at the address it leaves for", async () => {
  history.replaceState(null, "", "/");
  const root = createRoot(document.createElement("div"));
  await act(async () => root.render(<ProbeRoot app={{ name: "Lantern" }}><Router /></ProbeRoot>));
  await settle();
  await act(async () => goTo("/about"));
  await settle();
  // A traversal, as browsers order it: the address changes, and the router hears popstate a task later.
  await act(async () => {
    history.replaceState(null, "", "/");
    await new Promise((r) => setTimeout(r, 5));
    window.dispatchEvent(new PopStateEvent("popstate"));
  });
  await settle();
  const views = globalThis.__anateroProbe!.events.map((e) => `${e.params.screen_name} ${e.params.address}`);
  expect(views).toEqual(["Home /", "About /about", "Home /"]);
  await act(async () => root.unmount());
});
