import { basename, isAbsolute, win32 } from "node:path";
import { err } from "./errors.ts";

export const MAX_SCOPE_PATTERNS = 64;
export const MAX_SCOPE_PATTERN_BYTES = 256;

/** Self-contained: the broker also embeds this function in the isolated find/grep scripts. */
export function pathMatcher(pattern: string, name: (path: string) => string): (relative: string) => boolean {
  function source(g: string): string {
    let r = "";
    for (let i = 0; i < g.length; i++) {
      const c = g[i]!;
      if (c === "*") {
        if (g[i + 1] !== "*") r += "[^/]*";
        else {
          i++;
          if (g[i + 1] === "/") { i++; r += "(?:.*/)?"; }
          else r += ".*";
        }
      } else if (c === "?") r += "[^/]";
      else if (c === "[") {
        const j = g.indexOf("]", i + 2);
        if (j < 0) { r += "\\["; continue; }
        let cls = g.slice(i + 1, j);
        if (cls[0] === "!") cls = "^" + cls.slice(1);
        r += "[" + cls.replace(/\\/g, "\\\\") + "]";
        i = j;
      } else if (c === "{") {
        let depth = 0, j = i;
        for (; j < g.length; j++) {
          if (g[j] === "{") depth++;
          else if (g[j] === "}" && --depth === 0) break;
        }
        if (j >= g.length) { r += "\\{"; continue; }
        const parts = [];
        let cur = "";
        for (const ch of g.slice(i + 1, j)) {
          if (ch === "," && depth === 0) { parts.push(cur); cur = ""; continue; }
          if (ch === "{") depth++;
          if (ch === "}") depth--;
          cur += ch;
        }
        parts.push(cur);
        r += "(?:" + parts.map(source).join("|") + ")";
        i = j;
      } else r += c.replace(/[.+^${}()|[\]\\]/g, "\\$&");
    }
    return r;
  }
  const re = new RegExp("^" + source(pattern) + "$");
  return pattern.includes("/") ? rel => re.test(rel) : rel => re.test(name(rel));
}

export function validateScope(raw: unknown): string[] {
  if (!Array.isArray(raw) || raw.length > MAX_SCOPE_PATTERNS) throw err("INVALID", `scope must be a list of at most ${MAX_SCOPE_PATTERNS} patterns`);
  for (const pattern of raw) {
    if (typeof pattern !== "string" || !pattern || Buffer.byteLength(pattern) > MAX_SCOPE_PATTERN_BYTES ||
        isAbsolute(pattern) || win32.isAbsolute(pattern) || pattern.includes("..") || pattern.includes("\0")) {
      throw err("INVALID", `scope requires nonempty relative patterns without .. or NUL, at most ${MAX_SCOPE_PATTERN_BYTES} bytes each`);
    }
    try { pathMatcher(pattern, basename); }
    catch { throw err("INVALID", "invalid scope pattern"); }
  }
  return [...raw];
}

export const SCOPE_CHECK_ID = "scope";
export const MAX_SCOPE_REF_BYTES = 1024;
export interface ScopePolicy { ref?: string }
export interface ScopeSnapshot { head: string; base: string }

/** Git refname rules, without revision syntax or a subprocess at registration. */
export function validScopeRef(ref: string): boolean {
  return ref.length > 0 && Buffer.byteLength(ref) <= MAX_SCOPE_REF_BYTES && ref !== "@" && !ref.startsWith("-") && !ref.endsWith(".") &&
    !ref.includes("..") && !ref.includes("@{") && !/[\x00-\x20\x7f~^:?*\[\\]/.test(ref) && ref.isWellFormed() &&
    ref.split("/").every(part => part.length > 0 && !part.startsWith(".") && !part.endsWith(".lock"));
}
