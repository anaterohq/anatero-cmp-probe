import type { ReactNode } from "react";
import type { KotlinViewModels, ProbeApp, ProbeRoute, ProbeScreen, ScreenViews } from "./probe.js";

export type { KotlinViewModels, ProbeApp, ProbeRoute, ProbeScreen, ScreenViews } from "./probe.js";

export interface ProbeRootProps {
  app: ProbeApp;
  screens?: ProbeScreen[];
  screenViews?: ScreenViews;
  children?: ReactNode;
}

/** Release builds: the same API as `@anatero/probe-web`, doing nothing. Nothing is written into the page. */
export const Probe = {
  enabled: false as boolean,
  start: (_app: ProbeApp, _options?: { screenViews?: ScreenViews }): void => {},
  reportScreens: (_screens: ProbeScreen[]): void => {},
  reportNavigation: (_backStack: ProbeRoute[]): void => {},
  reportEvent: (_name: string, _params?: Record<string, unknown>, _sent?: boolean): void => {},
  log: (_line: string): void => {},
  viewModels: {
    created: () => {},
    state: () => {},
    loadStarted: () => {},
    loadStopped: () => {},
    cleared: () => {},
  } as KotlinViewModels,
};

export function ProbeRoot({ children }: ProbeRootProps): ReactNode {
  return children ?? null;
}

export function useProbeScreen(_name: string, _options: { address?: string } = {}): void {}

export function useProbeState(_name: string, _value: unknown, _options: { loading?: boolean } = {}): void {}
