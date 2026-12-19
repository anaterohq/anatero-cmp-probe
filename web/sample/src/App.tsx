import { useState } from "react";
import { ProbeRoot, useProbeScreen, useProbeState, type ProbeScreen } from "@anatero/probe-web";
import { saveLantern, useLanterns } from "./lanterns";
import { back, go, usePath } from "./router";

const SCREENS: ProbeScreen[] = [
  { screen: "Home", address: "/" },
  { screen: "Lantern", address: "/lanterns/{id}" },
  { screen: "About", address: "/about" },
];

export function App() {
  const path = usePath();
  const lantern = /^\/lanterns\/(\d+)$/.exec(path);
  return (
    <ProbeRoot app={{ name: "Lantern", version: "0.1.0", homeAddress: "/", onHome: () => go("/") }} screens={SCREENS}>
      <main style={{ fontFamily: "system-ui, sans-serif", maxWidth: 560, margin: "0 auto", padding: 16 }}>
        {lantern ? <LanternScreen key={lantern[1]} id={Number(lantern[1])} /> : path === "/about" ? <AboutScreen /> : <HomeScreen />}
      </main>
    </ProbeRoot>
  );
}

function HomeScreen() {
  const lanterns = useLanterns();
  useProbeScreen("Home");
  useProbeState("HomeState", { lanterns: lanterns.length, lit: lanterns.filter((l) => l.lit).length });
  return (
    <section>
      <h1 data-testid="home_screen_title">Lanterns</h1>
      <p>Pick a lantern to rename it or light it.</p>
      <ul style={{ listStyle: "none", padding: 0 }}>
        {lanterns.map((l) => (
          <li key={l.id}>
            <button data-testid={`home_screen_lantern_${l.id}`} onClick={() => go(`/lanterns/${l.id}`)} style={{ width: "100%", textAlign: "left", padding: 12, margin: "4px 0" }}>
              {l.name} {l.lit ? "· lit" : ""}
            </button>
          </li>
        ))}
      </ul>
      <a data-testid="home_screen_about_link" href="/about" onClick={(e) => { e.preventDefault(); go("/about"); }}>
        About Lantern
      </a>
    </section>
  );
}

function LanternScreen({ id }: { id: number }) {
  const lantern = useLanterns().find((l) => l.id === id);
  const [name, setName] = useState(lantern?.name ?? "");
  const [lit, setLit] = useState(lantern?.lit ?? false);
  useProbeScreen("Lantern");
  useProbeState("LanternState", { id, name, lit, dirty: name !== lantern?.name || lit !== lantern?.lit });
  if (!lantern) return <p data-testid="lantern_screen_missing">No lantern {id}.</p>;
  return (
    <section>
      <button data-testid="lantern_screen_back_button" onClick={back}>Back</button>
      <h1 data-testid="lantern_screen_title">{lantern.name}</h1>
      <label style={{ display: "block", margin: "12px 0" }}>
        Name
        <input data-testid="lantern_screen_name_field" value={name} onChange={(e) => setName(e.target.value)} style={{ display: "block", width: "100%" }} />
      </label>
      <label style={{ display: "block", margin: "12px 0" }}>
        <input data-testid="lantern_screen_lit_checkbox" type="checkbox" checked={lit} onChange={(e) => setLit(e.target.checked)} />
        Lit
      </label>
      <button
        data-testid="lantern_screen_save_button"
        disabled={name.trim() === ""}
        onClick={() => {
          saveLantern({ ...lantern, name: name.trim(), lit });
          back();
        }}
      >
        Save
      </button>
    </section>
  );
}

function AboutScreen() {
  useProbeScreen("About");
  return (
    <section>
      <h1 data-testid="about_screen_title">About Lantern</h1>
      <p>A sample app for probe-web. Lanterns live in memory only.</p>
    </section>
  );
}
