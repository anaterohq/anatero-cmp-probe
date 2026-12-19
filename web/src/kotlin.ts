/**
 * Fields of a Kotlin state read from its data class `toString()`, the same way the Compose probe reads them
 * (`StateDiff` in probe-model), so a flow's `getState` and `waitForState` name the same paths on both:
 * `HomeUiState(projects=Content(data=[…], refreshing=true), query=)` gives `projects.@type`, `projects.data`,
 * `projects.refreshing` and `query`. A state that isn't shaped like a data class is one field, `value`.
 */
export function kotlinFields(state: string): Record<string, string> {
  const out: Record<string, string> = {};
  flatten("", state, out);
  return out;
}

/**
 * `{ "projects.refreshing": { from: "false", to: "true" } }`. Two data classes of the same type compare field by
 * field; anything else that changed is one entry with both values whole, like `null` to `Unreachable(…)`.
 */
export function kotlinChanges(old: string, next: string): Record<string, { from: string | null; to: string | null }> {
  const out: Record<string, { from: string | null; to: string | null }> = {};
  diff("", old, next, out);
  return out;
}

function diff(path: string, old: string, next: string, out: Record<string, { from: string | null; to: string | null }>): void {
  if (old === next) return;
  const a = dataClass(old);
  const b = dataClass(next);
  if (a == null || b == null || a.length === 0 || b.length === 0 || before(old, "(") !== before(next, "(")) {
    out[path || "value"] = { from: old, to: next };
    return;
  }
  const from = new Map(a);
  const to = new Map(b);
  for (const key of new Set([...from.keys(), ...to.keys()])) {
    const field = path ? `${path}.${key}` : key;
    const x = from.get(key);
    const y = to.get(key);
    if (x === undefined || y === undefined) {
      if (x !== y) out[field] = { from: x ?? null, to: y ?? null };
    } else {
      diff(field, x, y, out);
    }
  }
}

function flatten(prefix: string, value: string, out: Record<string, string>): void {
  const parts = dataClass(value);
  // Not a data class, or one with no fields (an object): the value is its text.
  if (parts == null || parts.length === 0) {
    out[prefix || "value"] = value;
    return;
  }
  const name = before(value, "(");
  if (prefix && name) out[`${prefix}.@type`] = name;
  for (const [k, v] of parts) flatten(prefix ? `${prefix}.${k}` : k, v, out);
}

const NAME = /^[A-Za-z0-9_.]+$/;
const KEY = /^[A-Za-z0-9_]+$/;
const FIELD = /^[A-Za-z_][A-Za-z0-9_]*=/;

/** `Name(a=1, b=X(c=2))` as `[["a", "1"], ["b", "X(c=2)"]]`, or null when [s] isn't shaped like one. */
function dataClass(s: string): Array<[string, string]> | null {
  const open = s.indexOf("(");
  if (open <= 0 || !s.endsWith(")") || !NAME.test(s.slice(0, open))) return null;
  const inner = s.slice(open + 1, -1);
  if (inner === "") return [];
  const parts: string[] = [];
  let depth = 0;
  let start = 0;
  for (let i = 0; i < inner.length; i++) {
    const c = inner[i];
    if (c === "(" || c === "[" || c === "{") depth++;
    else if (c === ")" || c === "]" || c === "}") depth--;
    // A comma splits fields only before `name=`: a field's text may hold ", " of its own.
    else if (c === "," && depth === 0 && inner.startsWith(", ", i) && FIELD.test(inner.slice(i + 2))) {
      parts.push(inner.slice(start, i));
      start = i + 2;
      i++;
    }
  }
  parts.push(inner.slice(start));
  const out: Array<[string, string]> = [];
  for (const part of parts) {
    const eq = part.indexOf("=");
    if (eq <= 0 || !KEY.test(part.slice(0, eq))) return null;
    out.push([part.slice(0, eq), part.slice(eq + 1)]);
  }
  return out;
}

function before(s: string, c: string): string {
  const i = s.indexOf(c);
  return i < 0 ? s : s.slice(0, i);
}
