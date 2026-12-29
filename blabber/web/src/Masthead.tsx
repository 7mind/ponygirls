import { useEffect, useRef, useState, useSyncExternalStore } from "react";
import type { Identity } from "@ponygirls/blabber-api/blabber/api/Identity.js";
import type { RoomEntry } from "@ponygirls/blabber-api/blabber/api/RoomEntry.js";
import { isComposingEvent } from "ui-web/query-combobox.js";
import { focusMenu, menuKeys, useOverlay } from "./overlay.ts";
import { CONNECT_HASH, ROOMS_HASH, roomHash, SEARCH_HASH } from "./router.ts";
import { countText, localClock } from "./words.ts";
import type { LiveState } from "./live.ts";

/** An icon of the shared design system, from the sprite the build emits (shared/ui-web/README.md, "Consumption"). */
export function UiIcon({ name, small }: { name: string; small?: boolean }) {
  return <svg className={small === true ? "icon icon-sm" : "icon"} aria-hidden="true"><use href={`/ui/icons.svg#${name}`} /></svg>;
}

function Brand() {
  return <a className="brand" href={ROOMS_HASH}><span className="brand-mark"><UiIcon name="hash" /></span><span className="brand-name">blabber</span></a>;
}

type ThemeChoice = "system" | "light" | "dark";
const THEME_CHOICES: ReadonlyArray<{ choice: ThemeChoice; label: string; icon: string }> = [
  { choice: "system", label: "System", icon: "monitor" }, { choice: "light", label: "Light", icon: "sun" }, { choice: "dark", label: "Dark", icon: "moon" },
];
// theme-init.js is the only writer of these attributes (shared/ui-web/README.md, "Theme").
function readTheme(): string { const root = document.documentElement; return `${root.dataset.themeChoice ?? ""}:${root.dataset.theme ?? ""}`; }
function subscribeTheme(listener: () => void): () => void {
  const observer = new MutationObserver(listener);
  observer.observe(document.documentElement, { attributes: true, attributeFilter: ["data-theme", "data-theme-choice"] });
  return () => observer.disconnect();
}

function ThemeMenu() {
  const [choice, resolved] = useSyncExternalStore(subscribeTheme, readTheme).split(":");
  if (!THEME_CHOICES.some((entry) => entry.choice === choice) || (resolved !== "light" && resolved !== "dark")) throw new Error("theme-init.js must set <html data-theme-choice data-theme>");
  const overlay = useOverlay();
  const menu = useRef<HTMLDivElement>(null);
  useEffect(() => { if (overlay.open) focusMenu(menu.current); }, [overlay.open]);
  const choose = (value: ThemeChoice) => {
    document.dispatchEvent(new CustomEvent("ui:theme-choice", { detail: value }));
    overlay.close(true);
  };
  return <div className="anchor" ref={overlay.anchor}>
    <button type="button" ref={overlay.trigger} className="btn btn-ghost btn-icon" aria-label="Theme" title="Theme" aria-haspopup="menu" aria-expanded={overlay.open}
      onClick={overlay.toggle}><UiIcon name={resolved === "dark" ? "moon" : "sun"} /></button>
    {overlay.open && <div className="menu" role="menu" aria-label="Theme" ref={menu} onKeyDown={menuKeys}>
      {THEME_CHOICES.map((entry) => <button key={entry.choice} type="button" className="menu-item" role="menuitemradio" aria-checked={choice === entry.choice}
        tabIndex={-1} onClick={() => choose(entry.choice)}><UiIcon name={entry.icon} />{entry.label}</button>)}
    </div>}
  </div>;
}

function UserMenu({ identity, models }: { identity: Identity; models: boolean }) {
  const overlay = useOverlay();
  const menu = useRef<HTMLDivElement>(null);
  useEffect(() => { if (overlay.open) focusMenu(menu.current); }, [overlay.open]);
  // The shared account module handles [data-account-settings] and [data-account-logout] (a document listener).
  const item = { className: "menu-item", role: "menuitem", tabIndex: -1, onClick: () => overlay.close(false) } as const;
  return <div className="anchor" ref={overlay.anchor}>
    <button type="button" ref={overlay.trigger} className="user-button" aria-label={`Account: ${identity.userId}`} aria-haspopup="menu" aria-expanded={overlay.open} onClick={overlay.toggle}>
      <span className="avatar" aria-hidden="true">{identity.userId.slice(0, 1)}</span><span className="user-name hide-sm">{identity.userId}</span><UiIcon name="chevron-down" small />
    </button>
    {overlay.open && <div className="menu" role="menu" aria-label="Account" ref={menu} onKeyDown={menuKeys}>
      <div className="menu-label">Signed in as <strong>{identity.userId}</strong>{identity.admin ? " · administrator" : ""}</div>
      <button type="button" {...item} data-account-settings=""><UiIcon name="user" />Account</button>
      <button type="button" {...item} data-account-settings="tokens"><UiIcon name="key" />Access tokens</button>
      {identity.admin && <button type="button" {...item} data-account-settings="users"><UiIcon name="users" />Users</button>}
      {models && <><div className="menu-sep" role="separator" /><a {...item} href="#models"><UiIcon name="activity" />Models</a></>}
      <div className="menu-sep" role="separator" />
      <button type="button" {...item} data-account-logout=""><UiIcon name="arrow-right" />Sign out</button>
    </div>}
  </div>;
}

/** The room switcher (9.2): the account's open rooms with their unread counts, the list, and Connect an agent (N1). */
function RoomSwitcher({ rooms, current }: { rooms: readonly RoomEntry[] | null; current: string | null }) {
  const overlay = useOverlay();
  const menu = useRef<HTMLDivElement>(null);
  useEffect(() => { if (overlay.open) focusMenu(menu.current); }, [overlay.open]);
  const open = (rooms ?? []).filter((entry) => entry.member && entry.room.archivedAt === undefined);
  return <div className="anchor room-switch" ref={overlay.anchor}>
    <button type="button" ref={overlay.trigger} className="btn btn-ghost room-switch-btn" title={current ?? undefined} aria-haspopup="menu" aria-expanded={overlay.open} onClick={overlay.toggle}>
      <UiIcon name="hash" /><span className="truncate">{current ?? "Rooms"}</span><UiIcon name="chevron-down" small />
    </button>
    {overlay.open && <div className="menu" role="menu" data-align="start" aria-label="Switch room" ref={menu} onKeyDown={menuKeys}>
      <div className="menu-label">Your rooms</div>
      {open.map((entry) => <a key={entry.room.id} className="menu-item" role="menuitem" tabIndex={-1} href={roomHash(entry.room.id)}>
        <UiIcon name="hash" /><span className="grow truncate" title={entry.room.id}>{entry.room.id}</span>
        {entry.joined && (entry.unread ?? 0) > 0 && <span className="count">{countText(entry.unread ?? 0)}</span>}
      </a>)}
      <div className="menu-sep" role="separator" />
      <a className="menu-item" role="menuitem" tabIndex={-1} href={ROOMS_HASH}><UiIcon name="list" />All rooms</a>
      <a className="menu-item" role="menuitem" tabIndex={-1} href={CONNECT_HASH}><UiIcon name="terminal" />Connect an agent</a>
    </div>}
  </div>;
}

/** The indicator's state: the socket, or a read that failed on the network (design 9.4, "Offline"). */
export type ConnectionTone = "connecting" | "connected" | "reconnecting" | "offline";
export function connectionTone(live: LiveState, networkFailed: boolean): ConnectionTone {
  // Only a socket a pong answered is "Connected"; one that ended for good (4401, stopped) is not.
  if (live.kind === "offline" || live.kind === "signed-out" || live.kind === "stopped") return "offline";
  if (live.kind === "reconnecting") return "reconnecting";
  if (live.kind === "connecting") return "connecting";
  return networkFailed ? "offline" : "connected";
}
const TONE_LABEL: Readonly<Record<ConnectionTone, string>> = { connecting: "Connecting…", connected: "Connected", reconnecting: "Reconnecting…", offline: "Offline" };
const TONE_STATUS: Readonly<Record<ConnectionTone, string>> = { connecting: "status-warn", connected: "status-ok", reconnecting: "status-warn", offline: "status-danger" };
const SECOND_MS = 1000;

export interface ConnectionView { tone: ConnectionTone; live: LiveState; lastUpdate: number | null; lastHeartbeat: number | null; reconnect(): void }

/** The connection indicator and its popover (N11): the last update, the heartbeat, the next attempt. */
function ConnectionIndicator({ view, now }: { view: ConnectionView; now: () => number }) {
  const overlay = useOverlay();
  const [, tick] = useState(0);
  useEffect(() => {
    if (!overlay.open) return;
    const timer = window.setInterval(() => tick((value) => value + 1), SECOND_MS);
    return () => window.clearInterval(timer);
  }, [overlay.open]);
  const label = TONE_LABEL[view.tone];
  const at = now();
  const heartbeat = view.tone === "connected" && view.lastHeartbeat !== null ? `answered ${Math.max(0, Math.round((at - view.lastHeartbeat) / SECOND_MS))} s ago` : "no answer";
  const next = view.live.kind === "reconnecting" ? view.live.nextAttemptAt : null;
  return <div className="anchor" ref={overlay.anchor}>
    <button type="button" ref={overlay.trigger} className="conn" data-state={view.tone} aria-label={`Connection: ${label}`} aria-haspopup="dialog" aria-expanded={overlay.open}
      onClick={overlay.toggle}><span className="conn-text hide-sm">{label}</span></button>
    {overlay.open && <section className="popover conn-popover" aria-label="Connection details">
      <div className="row row-between"><strong>Connection</strong><span className={`status ${TONE_STATUS[view.tone]}`}>{label}</span></div>
      <dl className="dl dl-fixed small">
        <dt>Last update</dt><dd>{view.lastUpdate === null ? "none yet" : localClock(view.lastUpdate)}</dd>
        <dt>Heartbeat</dt><dd>{heartbeat}</dd>
        {view.live.kind === "reconnecting" && <><dt>Next attempt</dt><dd>{next === null ? "now" : `in ${Math.max(0, Math.ceil((next - at) / SECOND_MS))} s`}</dd></>}
      </dl>
      {view.tone !== "connected" && view.tone !== "connecting" && <button type="button" className="btn btn-sm" onClick={() => { view.reconnect(); overlay.close(true); }}><UiIcon name="refresh" />Reconnect</button>}
    </section>}
  </div>;
}

/** The masthead's search field (9.8, choice 10): Enter searches its query string as typed (`query.ts`; without a
 * `room:` term every room of which the account is a member); never while typing. Offline (9m) and once the page's version is no longer served (N14) it searches nothing. Narrow, an icon opens the
 * search page instead (N13). */
function MastSearch({ offline, updateRequired, search }: { offline: boolean; updateRequired: boolean; search(query: string): void }) {
  const [query, setQuery] = useState("");
  const composing = useRef(false);
  return <form className="mast-search hide-sm" role="search" aria-label="Search all your rooms"
    onSubmit={(event) => { event.preventDefault(); if (!offline && !updateRequired && !composing.current) search(query); }}>
    <div className="querybar"><UiIcon name="search" /><input type="search" aria-label="Search messages in all your rooms" placeholder="Search messages" value={query}
      disabled={offline || updateRequired} title={offline ? "Offline: search needs the server" : undefined}
      onCompositionStart={() => { composing.current = true; }}
      onCompositionEnd={() => { composing.current = false; }}
      onKeyDown={(event) => { if (event.key === "Enter" && isComposingEvent(event, composing.current)) event.preventDefault(); }}
      onChange={(event) => setQuery(event.target.value)} /></div>
  </form>;
}

export interface MastheadSearch { offline: boolean; updateRequired: boolean; search(query: string): void }

/** `models`: whether the server has a Models view, which the user menu then offers. */
export function Masthead({ identity, rooms, current, connection, now, search, models }: {
  identity: Identity; rooms: readonly RoomEntry[] | null; current: string | null; connection: ConnectionView; now: () => number; search: MastheadSearch;
  models: boolean;
}) {
  return <header className="masthead bb-masthead">
    <Brand />
    <RoomSwitcher rooms={rooms} current={current} />
    <MastSearch offline={search.offline} updateRequired={search.updateRequired} search={search.search} />
    <div className="masthead-end">
      <a className="btn btn-ghost btn-icon show-sm" href={SEARCH_HASH} aria-label="Search"><UiIcon name="search" /></a>
      <ConnectionIndicator view={connection} now={now} />
      <ThemeMenu />
      <UserMenu identity={identity} models={models} />
    </div>
  </header>;
}

export function SignedOutMasthead() {
  return <header className="masthead bb-masthead"><Brand /><div className="masthead-end"><ThemeMenu /></div></header>;
}
