import { useSyncExternalStore } from "react";
import { Probe } from "@anatero/probe-web";

export interface Lantern {
  id: number;
  name: string;
  lit: boolean;
}

const NAMED = ["Orchard lantern", "Harbor lantern", "Ridge lantern", "Meadow lantern"];

let lanterns: Lantern[] = Array.from({ length: 24 }, (_, i) => ({
  id: i + 1,
  name: NAMED[i] ?? `Lantern ${i + 1}`,
  lit: i % 3 === 0,
}));
const listeners = new Set<() => void>();

export function useLanterns(): Lantern[] {
  return useSyncExternalStore(
    (l) => {
      listeners.add(l);
      return () => listeners.delete(l);
    },
    () => lanterns,
  );
}

export function saveLantern(lantern: Lantern): void {
  lanterns = lanterns.map((l) => (l.id === lantern.id ? lantern : l));
  listeners.forEach((l) => l());
  logEvent("lantern_saved", { lantern_id: lantern.id, lit: lantern.lit });
}

function logEvent(name: string, params: Record<string, unknown>): void {
  Probe.reportEvent(name, params, true);
}
