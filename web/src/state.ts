import { kotlinChanges, kotlinFields } from "./kotlin.js";

/**
 * Every leaf of [value] by dotted path (`list.loading`), as text, the way probe compares fields: strings as they
 * are, `null` and `undefined` as `null`, arrays and anything else that isn't a plain object as JSON. A value that
 * isn't an object is one field, `value`.
 */
export function fieldsOf(value: unknown): Record<string, string> {
  const out: Record<string, string> = {};
  flatten("", value, out);
  return out;
}

function flatten(prefix: string, value: unknown, out: Record<string, string>): void {
  if (isPlainObject(value) && Object.keys(value).length > 0) {
    for (const [key, v] of Object.entries(value)) {
      if (typeof v === "function") continue;
      flatten(prefix ? `${prefix}.${key}` : key, v, out);
    }
    return;
  }
  out[prefix || "value"] = text(value);
}

/** A value as probe compares it: the text a flow writes, `is: false` or `is: Harbor lantern`. */
export function text(value: unknown): string {
  if (value === null || value === undefined) return "null";
  if (typeof value === "string") return value;
  if (typeof value === "number" || typeof value === "boolean" || typeof value === "bigint") return String(value);
  return stateText(value);
}

/** The whole state as text, for `getState`'s `state` and the trace. */
export function stateText(value: unknown): string {
  if (value === undefined) return "null";
  try {
    return JSON.stringify(value, (_, v) => (typeof v === "bigint" ? String(v) : v)) ?? "null";
  } catch {
    return String(value);
  }
}

/** The fields that differ between two states: `{ "list.loading": { from: "true", to: "false" } }`. */
export function changesOf(old: Record<string, string>, next: Record<string, string>): Record<string, { from: string | null; to: string | null }> {
  const out: Record<string, { from: string | null; to: string | null }> = {};
  for (const key of new Set([...Object.keys(old), ...Object.keys(next)])) {
    const from = old[key] ?? null;
    const to = next[key] ?? null;
    if (from !== to) out[key] = { from, to };
  }
  return out;
}

function isPlainObject(value: unknown): value is Record<string, unknown> {
  if (value === null || typeof value !== "object" || Array.isArray(value)) return false;
  const proto = Object.getPrototypeOf(value);
  return proto === Object.prototype || proto === null;
}

/** One line of the trace, the same shape as the Compose probe's. */
export interface TraceEntry {
  seq: number;
  atMillis: number;
  kind: "created" | "state" | "loadStarted" | "loadStopped" | "loadFailed" | "cleared" | "screen";
  viewModel?: string;
  screen?: string;
  state?: string;
  changes?: Record<string, { from: string | null; to: string | null }>;
  detail?: string;
  address?: string | null;
}

interface Live {
  id: string;
  name: string;
  state: string;
  fields: Record<string, string>;
  loading: boolean;
  sinceMillis: number;
}

/**
 * The named states the app reports (`useProbeState`), the web's ViewModels: the ones alive now, and one numbered
 * trace of their changes mixed with the screens the app showed.
 */
export class StateRecorder {
  private readonly live = new Map<object, Live>();
  private readonly counters = new Map<string, number>();
  private readonly entries: TraceEntry[] = [];
  private seq = 0;

  constructor(private readonly capacity = 1000, private readonly now: () => number = Date.now) {}

  created(owner: object, name: string, value: unknown, loading = false): void {
    if (this.live.has(owner)) return;
    const n = (this.counters.get(name) ?? 0) + 1;
    this.counters.set(name, n);
    const state = stateText(value);
    const entry: Live = { id: `${name}#${n}`, name, state, fields: fieldsOf(value), loading, sinceMillis: this.now() };
    this.live.set(owner, entry);
    this.add({ kind: "created", viewModel: entry.id, state });
  }

  state(owner: object, value: unknown): void {
    const entry = this.live.get(owner);
    if (!entry) return;
    const state = stateText(value);
    if (state === entry.state) return;
    const fields = fieldsOf(value);
    const changes = changesOf(entry.fields, fields);
    entry.state = state;
    entry.fields = fields;
    this.add({ kind: "state", viewModel: entry.id, changes });
  }

  loading(owner: object, loading: boolean): void {
    const entry = this.live.get(owner);
    if (!entry || entry.loading === loading) return;
    entry.loading = loading;
    this.add(loading ? { kind: "loadStarted", viewModel: entry.id } : { kind: "loadStopped", viewModel: entry.id, detail: "completed" });
  }

  /** A Kotlin ViewModel appeared, named after its class, with its first state as its `toString()`. */
  createdKotlin(owner: object, name: string, state: string): void {
    if (this.live.has(owner)) return;
    const n = (this.counters.get(name) ?? 0) + 1;
    this.counters.set(name, n);
    const entry: Live = { id: `${name}#${n}`, name, state, fields: kotlinFields(state), loading: false, sinceMillis: this.now() };
    this.live.set(owner, entry);
    this.add({ kind: "created", viewModel: entry.id, state });
  }

  /** A Kotlin ViewModel's state went from [old] to [next], both their `toString()`. */
  stateKotlin(owner: object, old: string, next: string): void {
    const entry = this.live.get(owner);
    if (!entry) return;
    entry.state = next;
    entry.fields = kotlinFields(next);
    this.add({ kind: "state", viewModel: entry.id, changes: kotlinChanges(old, next) });
  }

  /** A Kotlin ViewModel's `load()` stopped: completed, [cancelled], or failed with [failure]. */
  loadStopped(owner: object, cancelled: boolean, failure: string | null): void {
    const entry = this.live.get(owner);
    if (!entry) return;
    entry.loading = false;
    if (failure != null) this.add({ kind: "loadFailed", viewModel: entry.id, detail: `failed: ${failure}` });
    else this.add({ kind: "loadStopped", viewModel: entry.id, detail: cancelled ? "cancelled" : "completed" });
  }

  cleared(owner: object): void {
    const entry = this.live.get(owner);
    if (!entry) return;
    this.live.delete(owner);
    this.add({ kind: "cleared", viewModel: entry.id });
  }

  screen(screen: string, address: string | null): void {
    this.add({ kind: "screen", screen, address });
  }

  viewModels(): { viewModels: Array<Record<string, unknown>> } {
    return {
      viewModels: [...this.live.values()].map((e) => ({ id: e.id, name: e.name, loading: e.loading, sinceMillis: e.sinceMillis, state: e.state })),
    };
  }

  /** The state [which] names, by id (`LanternState#2`) or name, the newest when several share it; null picks the newest. */
  stateOf(which: string | null): Record<string, unknown> {
    const all = [...this.live.values()];
    if (all.length === 0) throw new Error("No state is reported. Does a screen call useProbeState?");
    const entry = which == null ? all[all.length - 1] : [...all].reverse().find((e) => e.id === which || e.name === which);
    if (!entry) throw new Error(`No state named ${which}. Reported: ${all.map((e) => e.id).join(", ")}`);
    return { id: entry.id, name: entry.name, loading: entry.loading, state: entry.state, fields: { ...entry.fields } };
  }

  trace(since = -1, limit = 200, which: string | null = null): { entries: TraceEntry[]; next: number } {
    const picked = this.entries.filter(
      (e) => e.seq > since && (which == null || e.kind === "screen" || e.viewModel === which || e.viewModel?.split("#")[0] === which),
    );
    return { entries: picked.slice(-Math.max(0, limit)), next: this.seq - 1 };
  }

  private add(entry: Omit<TraceEntry, "seq" | "atMillis">): void {
    this.entries.push({ seq: this.seq++, atMillis: this.now(), ...entry });
    while (this.entries.length > this.capacity) this.entries.shift();
  }
}
