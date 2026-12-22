import { useEffect, useRef, useSyncExternalStore, type ReactNode } from "react";
import { core, currentAddress, type ProbeApp, type ProbeScreen, type ScreenViews } from "./probe.js";

export interface ProbeRootProps {
  /** The app: its name and version, and what `pressBack` and `pressHome` do in it. */
  app: ProbeApp;
  /** Every place in the app, with its address pattern, for the navigation map. */
  screens?: ProbeScreen[];
  /** Who logs screen views: probe (`auto`, the default) or the app's analytics (`analytics`). */
  screenViews?: ScreenViews;
  children?: ReactNode;
}

/**
 * Wraps the app, once, at its root: starts probe and publishes what the app reports in the page, where the probe CLI
 * reads it. Ids are the elements' `data-testid`.
 */
export function ProbeRoot({ app, screens, screenViews, children }: ProbeRootProps): ReactNode {
  core.start(app, { screenViews });
  const declared = useRef<ProbeScreen[] | undefined>(undefined);
  if (screens && declared.current !== screens) {
    declared.current = screens;
    core.reportScreens(screens);
  }
  return children ?? null;
}

const subscribe = (listener: () => void) => core.subscribeAddress(listener);

/**
 * Reports that [name] is the screen showing, while the component that calls it is mounted, and again each time the
 * page's address changes under it. Call it once in each screen. [address] overrides the page's address, for apps
 * whose screens aren't in the address.
 */
export function useProbeScreen(name: string, options: { address?: string } = {}): void {
  const pageAddress = useSyncExternalStore(subscribe, currentAddress, () => "/");
  const address = options.address ?? pageAddress;
  useEffect(() => {
    // The address changes before the app's router swaps screens: a screen that leaves in that turn never reports.
    const report = setTimeout(() => core.showScreen(name, address), SCREEN_SETTLE_MS);
    return () => clearTimeout(report);
  }, [name, address]);
}

const SCREEN_SETTLE_MS = 30;

/**
 * Reports [value] as the state named [name], the web's ViewModel: `getState` and `waitForState` read its fields by
 * dotted path (`list.loading`), `dumpTrace` lists its changes. Plain data only: objects, arrays, text, numbers.
 * [options.loading] says whether it is loading, for `dumpViewModels`.
 */
export function useProbeState(name: string, value: unknown, options: { loading?: boolean } = {}): void {
  const owner = useRef<object | null>(null);
  if (owner.current === null) owner.current = {};
  const pendingClear = useRef<ReturnType<typeof setTimeout> | null>(null);
  const loading = options.loading ?? false;

  useEffect(() => {
    const me = owner.current!;
    if (pendingClear.current) {
      clearTimeout(pendingClear.current);
      pendingClear.current = null;
    }
    core.registry();
    core.states.created(me, name, value, loading);
    return () => {
      pendingClear.current = setTimeout(() => {
        pendingClear.current = null;
        core.states.cleared(me);
      }, 0);
    };
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [name]);

  useEffect(() => {
    core.states.state(owner.current!, value);
  });

  useEffect(() => {
    core.states.loading(owner.current!, loading);
  }, [loading]);
}
