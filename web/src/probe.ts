import { StateRecorder } from "./state.js";

/** The app this is, for `appInfo`, and what probe's `pressBack` and `pressHome` do in it. */
export interface ProbeApp {
  name: string;
  version?: string;
  /** Where `pressHome` goes when there's no [onHome], such as `/`. */
  homeAddress?: string;
  /** The app's own Back. Without it, `pressBack` uses the browser's history, never leaving the app. */
  onBack?: () => void;
  /** Shows the home screen. Without it, `pressHome` opens [homeAddress]. */
  onHome?: () => void;
}

/** A place in the app: its [screen] name, its address pattern (`/lanterns/{id}`), and whether it needs sign-in. */
export interface ProbeScreen {
  screen: string;
  address?: string;
  signIn?: boolean;
}

/** A screen on the back stack, with its address filled in (`/lanterns/2`). */
export interface ProbeRoute {
  screen: string;
  address?: string | null;
}

/**
 * Who logs screen views: `auto`, probe logs a `screen_view` each time the screen on top changes (marked `sent: false`,
 * since no analytics sent it); `analytics`, the app's own analytics does, through [Probe.reportEvent].
 */
export type ScreenViews = "auto" | "analytics";

interface LoggedEvent {
  name: string;
  params: Record<string, unknown>;
  sent: boolean;
  atMillis: number;
}

interface NavEntry {
  key: string;
  url: string | null;
  index: number;
}

interface NavigationLike {
  entries(): NavEntry[];
  currentEntry: NavEntry | null;
  addEventListener(type: string, listener: () => void): void;
  removeEventListener(type: string, listener: () => void): void;
}

interface Registry {
  app: Record<string, unknown>;
  screens: ProbeScreen[];
  backStack: ProbeRoute[];
  events: LoggedEvent[];
  logs: string[];
  ids: Record<string, unknown>;
  clear: () => void;
  back: (() => void) | null;
  home: (() => void) | null;
  viewModels: () => string;
  state: (which?: string | null) => string;
  trace: (since?: number, limit?: number, which?: string | null) => string;
}

const MAX = 1000;
const SETTLE_MS = 100;
const SCREEN_VIEW = "screen_view";
const SCREEN_NAME = "screen_name";

declare global {
  // eslint-disable-next-line no-var
  var __anateroProbe: Registry | undefined;
}

function navigationApi(): NavigationLike | null {
  const nav = (globalThis as { navigation?: NavigationLike }).navigation;
  return nav && typeof nav.entries === "function" ? nav : null;
}

/** The page's address inside the app: path, query and hash. */
export function currentAddress(): string {
  if (typeof location === "undefined") return "/";
  return location.pathname + location.search + location.hash;
}

function addressOf(url: string | null): string | null {
  if (!url) return null;
  try {
    const u = new URL(url);
    return u.pathname + u.search + u.hash;
  } catch {
    return url;
  }
}

/** Whether [address] fits [pattern], where `{name}` stands for one path segment. */
export function matchesPattern(pattern: string, address: string): boolean {
  const path = address.split(/[?#]/)[0] || "/";
  const source = pattern
    .split(/[?#]/)[0]
    .split(/(\{[^}]+\})/)
    .map((part) => (part.startsWith("{") ? "[^/]+" : part.replace(/[.*+?^${}()|[\]\\]/g, "\\$&")))
    .join("");
  return new RegExp(`^${source}/?$`).test(path);
}

/**
 * What the app reports to probe, written into the page's `globalThis.__anateroProbe`, where the probe CLI reads it
 * through the browser: the same contract as the Compose probe's web registry, marked `toolkit: "dom"` so the CLI reads
 * the page's DOM, with `data-testid` as ids, instead of Compose's accessibility tree.
 */
export class ProbeCore {
  readonly states = new StateRecorder(MAX);
  private app: ProbeApp | null = null;
  private screens: ProbeScreen[] = [];
  private events: LoggedEvent[] = [];
  private logs: string[] = [];
  private manualStack: ProbeRoute[] | null = null;
  private readonly screenByKey = new Map<string, string>();
  private lastScreen: { screen: string; address: string | null } | null = null;
  private lastTop: string | null = null;
  private screenViews: ScreenViews = "auto";
  private listeners = new Set<() => void>();
  private watching = false;
  private settle: ReturnType<typeof setTimeout> | null = null;

  /** Starts probe for [app]. Call it once, early; later calls update what changed. */
  start(app: ProbeApp, options: { screenViews?: ScreenViews } = {}): void {
    this.app = app;
    if (options.screenViews) this.screenViews = options.screenViews;
    const reg = this.registry();
    reg.app = this.appInfo();
    reg.back = app.onBack ? () => app.onBack?.() : null;
    reg.home = app.onHome ? () => app.onHome?.() : null;
  }

  /** Every place in the app, for `getNavigationMap`, and to name history entries a screen hasn't reported yet. */
  reportScreens(screens: ProbeScreen[]): void {
    this.screens = screens.map((s) => ({ screen: s.screen, address: s.address, signIn: s.signIn ?? false }));
    this.registry().screens = this.screens;
    this.publish();
  }

  /**
   * The back stack, bottom first, for apps that keep their own (an in-memory router). Without it probe reads the
   * browser's history, named by the screens that reported themselves with `useProbeScreen`.
   */
  reportNavigation(backStack: ProbeRoute[]): void {
    this.manualStack = backStack.map((r) => ({ screen: r.screen, address: r.address ?? null }));
    this.publish();
  }

  /** [screen] is showing, at [address] (the page's address when left out). `useProbeScreen` calls it. */
  showScreen(screen: string, address?: string | null): void {
    const addr = address ?? currentAddress();
    this.lastScreen = { screen, address: addr };
    this.screenByKey.set(this.entryKey(), screen);
    this.publish();
  }

  /** An analytics event the app logged, and whether its analytics sent it. Screen views are named `screen_view`. */
  reportEvent(name: string, params: Record<string, unknown> = {}, sent = true): void {
    this.events.push({ name, params, sent, atMillis: Date.now() });
    while (this.events.length > MAX) this.events.shift();
    this.registry().events = [...this.events];
  }

  /** A line for probe's `logs`. */
  log(line: string): void {
    this.logs.push(line);
    while (this.logs.length > MAX) this.logs.shift();
    this.registry().logs = [...this.logs];
  }

  /** Calls [listener] each time the page's address changes in the app, until the returned function is called. */
  subscribeAddress(listener: () => void): () => void {
    this.watchHistory();
    this.listeners.add(listener);
    return () => this.listeners.delete(listener);
  }

  /** The back stack as probe sees it, bottom first. */
  backStack(): ProbeRoute[] {
    if (this.manualStack) return this.manualStack;
    const nav = navigationApi();
    const current = nav?.currentEntry;
    if (nav && current) {
      return nav
        .entries()
        .slice(0, current.index + 1)
        .map((e) => {
          const address = addressOf(e.url);
          return { screen: this.screenByKey.get(e.key) ?? this.screenFor(address), address };
        });
    }
    return this.lastScreen ? [this.lastScreen] : [];
  }

  /** Creates the page's registry, once. */
  registry(): Registry {
    const existing = globalThis.__anateroProbe;
    if (existing && (existing.app as { toolkit?: string } | undefined)?.toolkit === "dom") return existing;
    const answer = (block: () => unknown): string => {
      try {
        return JSON.stringify(block());
      } catch (e) {
        return JSON.stringify({ error: e instanceof Error ? e.message : String(e) });
      }
    };
    const reg: Registry = {
      app: this.appInfo(),
      screens: this.screens,
      backStack: [],
      events: [],
      logs: [],
      ids: {},
      clear: () => {
        this.events = [];
        reg.events = [];
      },
      back: null,
      home: null,
      viewModels: () => answer(() => this.states.viewModels()),
      state: (which) => answer(() => this.states.stateOf(which ?? null)),
      trace: (since, limit, which) => answer(() => this.states.trace(since ?? -1, limit ?? 200, which ?? null)),
    };
    globalThis.__anateroProbe = reg;
    this.watchHistory();
    return reg;
  }

  private appInfo(): Record<string, unknown> {
    return {
      name: this.app?.name ?? (typeof document !== "undefined" ? document.title : "") ?? "",
      version: this.app?.version ?? "",
      homeAddress: this.app?.homeAddress ?? null,
      platform: "web",
      toolkit: "dom",
    };
  }

  private publish(): void {
    const reg = this.registry();
    // Until the app names a screen, the address may be one it is about to leave (a page that needs sign-in, on its
    // way to sign-in): an empty stack tells probe the app hasn't settled yet, rather than naming that address.
    const stack = this.lastScreen || this.manualStack ? this.backStack() : [];
    reg.backStack = stack;
    const top = stack[stack.length - 1];
    if (!top || !this.isNamed(top.screen)) return;
    const key = `${top.screen} ${top.address ?? ""}`;
    if (key === this.lastTop) return;
    this.lastTop = key;
    this.states.screen(top.screen, top.address ?? null);
    if (this.screenViews === "auto") this.reportEvent(SCREEN_VIEW, { [SCREEN_NAME]: top.screen, address: top.address ?? null, source: "probe" }, false);
  }

  private isNamed(screen: string): boolean {
    return screen === this.lastScreen?.screen || [...this.screenByKey.values()].includes(screen) || this.screens.some((s) => s.screen === screen);
  }

  private screenFor(address: string | null): string {
    if (address == null) return "(unknown)";
    return this.screens.find((s) => s.address != null && matchesPattern(s.address, address))?.screen ?? address;
  }

  private entryKey(): string {
    return navigationApi()?.currentEntry?.key ?? currentAddress();
  }

  private addressChanged = (): void => {
    for (const listener of [...this.listeners]) listener();
    if (this.settle) clearTimeout(this.settle);
    this.settle = setTimeout(() => {
      this.settle = null;
      this.publish();
    }, SETTLE_MS);
  };

  private watchHistory(): void {
    if (this.watching || typeof window === "undefined") return;
    this.watching = true;
    const nav = navigationApi();
    if (nav) {
      nav.addEventListener("currententrychange", this.addressChanged);
      return;
    }
    window.addEventListener("popstate", this.addressChanged);
    window.addEventListener("hashchange", this.addressChanged);
    for (const method of ["pushState", "replaceState"] as const) {
      const original = history[method].bind(history);
      history[method] = (...args: Parameters<History["pushState"]>) => {
        original(...args);
        this.addressChanged();
      };
    }
  }
}

/**
 * Probe inside the app. This is the debug entry, `@anatero/probe-web`; release builds take `@anatero/probe-web/noop`,
 * which has the same API and does nothing, so the app's code is the same in both.
 */
export const core = new ProbeCore();

export const Probe = {
  /** True with this entry; false with `@anatero/probe-web/noop`. */
  enabled: true as boolean,
  start: (app: ProbeApp, options?: { screenViews?: ScreenViews }): void => core.start(app, options),
  reportScreens: (screens: ProbeScreen[]): void => core.reportScreens(screens),
  reportNavigation: (backStack: ProbeRoute[]): void => core.reportNavigation(backStack),
  reportEvent: (name: string, params?: Record<string, unknown>, sent?: boolean): void => core.reportEvent(name, params, sent),
  log: (line: string): void => core.log(line),
  viewModels: {
    created: (viewModel, name, state) => {
      core.registry();
      core.states.createdKotlin(viewModel, name, state);
    },
    state: (viewModel, name, old, next) => {
      core.registry();
      core.states.createdKotlin(viewModel, name, old);
      core.states.stateKotlin(viewModel, old, next);
    },
    loadStarted: (viewModel, name) => {
      core.registry();
      core.states.createdKotlin(viewModel, name, "null");
      core.states.loading(viewModel, true);
    },
    loadStopped: (viewModel, cancelled, failure) => core.states.loadStopped(viewModel, cancelled, failure),
    cleared: (viewModel) => core.states.cleared(viewModel),
  } as KotlinViewModels,
};

/**
 * Where an app whose ViewModels are Kotlin (a Kotlin/JS bridge under React) reports them, as the Compose probe's
 * `ProbeViewModels` does: from the MVI library's observer, states as their data class `toString()`, so `getState` and
 * `waitForState` name the same fields as on Compose. [name] is the ViewModel's class name, which numbers it:
 * `HomeViewModel#1`. A ViewModel first seen after it was made shows up at its first report.
 */
export interface KotlinViewModels {
  created(viewModel: object, name: string, state: string): void;
  state(viewModel: object, name: string, old: string, next: string): void;
  loadStarted(viewModel: object, name: string): void;
  /** [failure] is null when `load()` completed or was [cancelled], else why it failed. */
  loadStopped(viewModel: object, cancelled: boolean, failure: string | null): void;
  cleared(viewModel: object): void;
}
