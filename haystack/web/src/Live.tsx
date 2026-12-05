import { createContext, useContext, useEffect, useRef, useState, type ReactNode } from "react";
import { ConnectionManager, connectionLabel, type ConnectionStats, type ConnectionTone } from "./connection";
import { useOverlay, type Overlay } from "./overlay";
import { uuidv7 } from "./api";

/**
 * What the live connection last said: the record `key` changed, or (`key` null) the connection was resynchronised.
 * `interrupted` says of a resynchronisation that the connection was not live at some time since the one before it, so
 * that changes may have been missed; the replacement of a connection that stayed live is none. `version` counts all
 * events, `changes` those after which records may have changed: changed records and interrupted resynchronisations.
 */
interface Invalidation { version: number; changes: number; key: string | null; revision: number | null; interrupted: boolean }
const NOTHING_YET: Invalidation = { version: 0, changes: 0, key: null, revision: null, interrupted: false };
const LiveContext = createContext<Invalidation>(NOTHING_YET);
/** The live connection as the masthead indicator and the lists show it; `details` is the indicator's popover. */
interface ConnectionView { stats: ConnectionStats | null; retry: () => void; details: Overlay }
const ConnectionContext = createContext<ConnectionView | null>(null);
export function useLiveUpdates(): Invalidation { return useContext(LiveContext); }
export function useConnection(): ConnectionView {
  const connection = useContext(ConnectionContext);
  if (connection === null) throw new Error("useConnection requires LiveProvider");
  return connection;
}

export function LiveProvider({ children, onAuthLost }: { children: ReactNode; onAuthLost: () => void }) {
  const manager = useRef<ConnectionManager | null>(null);
  const [stats, setStats] = useState<ConnectionStats | null>(null);
  const [invalidation, setInvalidation] = useState<Invalidation>(NOTHING_YET);
  // The first resynchronisation follows the page's load: nothing was shown before it that could have missed a change.
  const verified = useRef(false);
  const interrupted = useRef(false);
  // Owned here, not by the indicator: a list's failure notice opens the same details.
  const details = useOverlay();
  useEffect(() => {
    const url = new URL("/api/v1/live", location.href);
    url.protocol = location.protocol === "https:" ? "wss:" : "ws:";
    const connection = new ConnectionManager(url.href, {
      status: (next) => { if (next.state !== "ALIVE") interrupted.current = true; setStats(next); },
      resync: () => {
        const since = verified.current && interrupted.current;
        verified.current = true;
        interrupted.current = false;
        setInvalidation((v) => ({ version: v.version + 1, changes: since ? v.changes + 1 : v.changes, key: null, revision: null, interrupted: since }));
      },
      changed: (key, revision) => setInvalidation((v) => ({ version: v.version + 1, changes: v.changes + 1, key, revision, interrupted: false })),
      authLost: onAuthLost,
    }, {
      now: () => Date.now(), random: () => Math.random(), nonce: uuidv7,
      open: (address) => new WebSocket(address),
      interval: (callback, ms) => window.setInterval(callback, ms), cancelInterval: (id) => window.clearInterval(id),
      page: document, window, network: "connection" in navigator && navigator.connection instanceof EventTarget ? navigator.connection : null,
    });
    manager.current = connection;
    return () => { manager.current = null; connection.destroy(); document.title = "Haystack"; };
  }, [onAuthLost]);
  return <LiveContext.Provider value={invalidation}>
    <ConnectionContext.Provider value={{ stats, retry: () => { if (manager.current !== null) manager.current.retry(); }, details }}>
      {children}
    </ConnectionContext.Provider>
  </LiveContext.Provider>;
}

const EVENT_LOG_TAIL = 6;
const CLOCK: Intl.DateTimeFormatOptions = { hour: "2-digit", minute: "2-digit", second: "2-digit", hourCycle: "h23" };
const RTT_WINDOW_S = 30;
const SECOND_MS = 1_000;
const MINUTE_S = 60;
const HOUR_MIN = 60;
const STATUS_CLASS: Record<ConnectionTone, string> = { live: "status-ok", connecting: "status-warn", reconnecting: "status-warn", stale: "status-warn", offline: "status-danger" };

function duration(ms: number): string {
  const minutes = Math.floor(ms / SECOND_MS / MINUTE_S);
  if (minutes < 1) return `${Math.max(0, Math.floor(ms / SECOND_MS))} s`;
  return minutes < HOUR_MIN ? `${minutes} min` : `${Math.floor(minutes / HOUR_MIN)} h ${minutes % HOUR_MIN} min`;
}

function figures(stats: ConnectionStats, tone: ConnectionTone, now: number): Array<[string, string]> {
  const pending = stats.pool.reduce((sum, entry) => sum + entry.pending, 0);
  const pendingText = `${pending} ${pending === 1 ? "request" : "requests"}`;
  const active = stats.pool.find((entry) => entry.active);
  if (tone === "live" && active !== undefined) {
    const window = active.rtt.find((entry) => entry.seconds === RTT_WINDOW_S);
    return [
      ["Round trip", window === undefined || window.median === null ? "No samples yet" : `${Math.round(window.median)} ms median (${RTT_WINDOW_S} s)`],
      ["Uptime", duration(now - active.created)],
      ["Pending", pendingText],
    ];
  }
  const lastClose: [string, string] = ["Last close", stats.lastClose === null ? "None" : `${stats.lastClose.code} · ${stats.lastClose.reason || "no reason given"}`];
  const last = stats.events.at(-1);
  if (tone === "offline") return [lastClose, ["Offline for", last === undefined ? "—" : duration(now - last.at)], ["Pending", pendingText]];
  return [
    ["Next attempt", stats.phase !== null && stats.phase.kind === "Backoff" ? `in ${duration(stats.phase.started + stats.phase.duration - now)} (backoff)` : "—"],
    lastClose,
    ["Pending", pendingText],
  ];
}

/** Masthead live-connection indicator: dot + label; diagnostics in a popover on demand. */
export function ConnectionIndicator() {
  const { stats, retry, details: overlay } = useConnection();
  const now = Date.now();
  const view = connectionLabel(stats, now);
  useEffect(() => { document.title = `Haystack · ${view.label}`; }, [view.label]);
  const events = stats === null ? [] : stats.events;
  const shown = events.slice(-EVENT_LOG_TAIL).reverse();
  return <div className="anchor" ref={overlay.anchor}>
    <button type="button" ref={overlay.trigger} className="conn" data-state={view.tone} aria-label={`Connection: ${view.name}`}
      aria-expanded={overlay.open} aria-controls="connection-details" onClick={overlay.toggle}><span className="conn-text">{view.label}</span></button>
    {overlay.open && <section className="popover conn-popover" id="connection-details" aria-label="Connection details">
      <div className="conn-head"><strong>Connection</strong><span className={`status ${STATUS_CLASS[view.tone]}`}>{view.label}</span></div>
      <p className="conn-sentence">{view.sentence}</p>
      {stats !== null && <dl className="dl conn-figures">{figures(stats, view.tone, now).map(([term, value]) =>
        <div key={term} className="conn-figure"><dt>{term}</dt><dd>{value}</dd></div>)}</dl>}
      <details className="disclosure">
        <summary><span>Event log</span> <span className="count">{events.length}</span></summary>
        <ol className="event-log">{shown.map((event, index) =>
          <li key={`${event.at}-${index}`}><time dateTime={new Date(event.at).toISOString()}>{new Date(event.at).toLocaleTimeString([], CLOCK)}</time><span>{event.message}</span></li>)}</ol>
        {events.length > shown.length && <p className="conn-sentence">Last {shown.length} of {events.length} events</p>}
      </details>
      <div className="conn-actions"><button type="button" className={`btn btn-sm ${view.tone === "live" ? "" : "btn-primary"}`} onClick={retry}>Reconnect now</button></div>
    </section>}
  </div>;
}
