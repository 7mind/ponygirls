import { useCallback, useEffect, useMemo, useState, useSyncExternalStore } from "react";
import type { Identity } from "@ponygirls/blabber-api/blabber/api/Identity.js";
import { Aborted, Api, ApiFailure, FAILURE_CODE, NetworkFailure } from "./api.ts";
import { Connect } from "./Connect.tsx";
import { connectionTone, Masthead, SignedOutMasthead, UiIcon, type ConnectionView } from "./Masthead.tsx";
import { RoomList } from "./RoomList.tsx";
import { RoomPage, type ConnectionBar } from "./RoomPage.tsx";
import { isAccountHash, parseRoute, ROOMS_HASH, roomHash, type Route } from "./router.ts";
import type { LiveRuntime, SocketLike } from "./live.ts";
import { LIVE_PATH } from "./wire.ts";
import { pageTitle } from "./words.ts";
import { Workspace, WORKSPACE_TIMING, type Clock, type WorkspaceEnd } from "./workspace.ts";

/** The browser's side of the page: its clock, its sockets, its fetch. Tests of the logic give their own. */
export interface Environment {
  api: Api;
  clock: Clock;
  live: LiveRuntime;
}

/** A browser `WebSocket` seen through the connection's narrower interface. */
function socket(url: string): SocketLike {
  const raw = new WebSocket(url);
  const adapter: SocketLike = {
    get readyState() { return raw.readyState; },
    send: (text) => raw.send(text),
    close: (code) => raw.close(code),
    onopen: null, onmessage: null, onclose: null,
  };
  raw.onopen = () => adapter.onopen?.();
  raw.onmessage = (event) => adapter.onmessage?.({ data: event.data });
  raw.onclose = (event) => adapter.onclose?.({ code: event.code });
  return adapter;
}

export function browserEnvironment(): Environment {
  const clock: Clock = { now: () => Date.now(), setTimeout: (fn, ms) => window.setTimeout(fn, ms), clearTimeout: (id) => window.clearTimeout(id) };
  const url = `${location.protocol === "https:" ? "wss:" : "ws:"}//${location.host}${LIVE_PATH}`;
  return {
    api: new Api((input, init) => fetch(input, init), ""),
    clock,
    live: { ...clock, random: () => Math.random(), nonce: () => crypto.randomUUID(), open: () => socket(url) },
  };
}

type Shell =
  | { kind: "booting" }
  | { kind: "signed-out" }
  | { kind: "unreachable"; message: string }
  | { kind: "signed-in"; workspace: Workspace; previous: string | null };

/** The route shown now; fragments of the account module (`#account…`) leave it as it is. */
function useRoute(): Route {
  const read = (): Route => parseRoute(location.hash) ?? { name: "home" };
  const [route, setRoute] = useState<Route>(read);
  useEffect(() => {
    const changed = () => {
      if (isAccountHash(location.hash)) return;
      const parsed = parseRoute(location.hash);
      if (parsed === null) { history.replaceState(history.state, "", ROOMS_HASH); setRoute({ name: "rooms" }); return; }
      setRoute(parsed);
    };
    changed();
    window.addEventListener("hashchange", changed);
    return () => window.removeEventListener("hashchange", changed);
  }, []);
  return route;
}

const signedOutEvent = () => document.dispatchEvent(new CustomEvent("account:invalidate", { detail: { reason: "signed-out" } }));

export function App({ environment }: { environment: Environment }) {
  const [shell, setShell] = useState<Shell>({ kind: "booting" });
  const route = useRoute();

  const start = useCallback((identity: Identity, previous: string | null) => {
    const workspace: Workspace = new Workspace(identity, {
      api: environment.api, clock: environment.clock, live: environment.live, timing: WORKSPACE_TIMING,
      ended: (end: WorkspaceEnd) => {
        if (end.kind === "signed-out") { signedOutEvent(); setShell({ kind: "signed-out" }); }
        else { location.hash = ROOMS_HASH; start(end.identity, identity.userId); }
      },
      reconnected: () => document.dispatchEvent(new CustomEvent("account:invalidate")),
    });
    setShell({ kind: "signed-in", workspace, previous });
  }, [environment]);

  /** Who is signed in: at boot, and when the account module says it changed. */
  const identify = useCallback(async (current: Shell) => {
    try {
      const identity = await environment.api.call("whoami", null, undefined, new AbortController().signal);
      if (current.kind === "signed-in") {
        const previous = current.workspace.snapshot().identity.userId;
        if (previous === identity.userId) return;
        current.workspace.dispose();
        location.hash = ROOMS_HASH;
        start(identity, previous);
      } else start(identity, null);
    } catch (error) {
      if (current.kind === "signed-in") current.workspace.dispose();
      if (error instanceof ApiFailure && error.code === FAILURE_CODE.unauthorized) setShell({ kind: "signed-out" });
      else if (error instanceof ApiFailure || error instanceof NetworkFailure) setShell({ kind: "unreachable", message: error.message });
      else if (!(error instanceof Aborted)) throw error;
    }
  }, [environment, start]);

  useEffect(() => { void identify({ kind: "booting" }); }, [identify]);
  useEffect(() => {
    const changed = () => { void identify(shell); };
    document.addEventListener("account:changed", changed);
    return () => document.removeEventListener("account:changed", changed);
  }, [identify, shell]);
  useEffect(() => () => { if (shell.kind === "signed-in") shell.workspace.dispose(); }, [shell]);

  if (shell.kind === "signed-in") return <SignedIn key={shell.workspace.snapshot().identity.userId} workspace={shell.workspace} previous={shell.previous} route={route} now={environment.clock.now} />;
  return <SignedOut shell={shell} retry={() => { setShell({ kind: "booting" }); void identify({ kind: "booting" }); }} />;
}

/** No workspace: booting, the server unreachable, or signed out (the shared module's sign-in renders into the mount). */
function SignedOut({ shell, retry }: { shell: Exclude<Shell, { kind: "signed-in" }>; retry(): void }) {
  useBody("on-canvas");
  useEffect(() => { document.title = "Blabber"; }, []);
  if (shell.kind === "unreachable") return <><SignedOutMasthead /><main className="page page-narrow" id="main">
    <div className="notice notice-danger" role="alert"><UiIcon name="alert" /><div className="grow"><div className="notice-title">Blabber cannot reach its server</div>{shell.message}
      <div className="notice-actions"><button type="button" className="btn btn-sm" onClick={retry}><UiIcon name="refresh" />Retry</button></div></div></div>
  </main></>;
  if (shell.kind === "booting") return <><SignedOutMasthead /><main className="page page-narrow" id="main" aria-busy="true" /></>;
  // A new element (its own key): the module notices the mount by the insertion, not by an attribute of an element reused.
  return <><SignedOutMasthead /><main key="account-auth" id="main" data-account-auth="" /></>;
}

function useBody(className: string): void {
  useEffect(() => { document.body.className = className; }, [className]);
}

function SignedIn({ workspace, previous, route, now }: { workspace: Workspace; previous: string | null; route: Route; now: () => number }) {
  const snapshot = useSyncExternalStore(workspace.subscribe, workspace.snapshot);
  const identity = snapshot.identity;
  const [lastRoom, setLastRoom] = useState<string | null>(null);
  const shown: Route = route.name === "home" ? (lastRoom === null ? { name: "rooms" } : { name: "room", room: lastRoom, target: null }) : route;
  const room = shown.name === "room" ? shown.room : null;
  const target = shown.name === "room" ? shown.target : null;

  useEffect(() => {
    if (room === null) { workspace.leaveRoom(); return; }
    setLastRoom(room);
    workspace.openRoom(room, target);
  }, [workspace, room, target]);
  useEffect(() => {
    const visibility = () => workspace.setVisible(document.visibilityState === "visible");
    const online = () => workspace.online();
    document.addEventListener("visibilitychange", visibility);
    window.addEventListener("online", online);
    visibility();
    return () => { document.removeEventListener("visibilitychange", visibility); window.removeEventListener("online", online); };
  }, [workspace]);
  useBody(shown.name === "room" ? "split-shell bb-room" : "on-canvas");
  useEffect(() => { document.title = pageTitle(snapshot.rooms.value, room); }, [snapshot.rooms.value, room]);

  const networkFailed = (snapshot.rooms.error?.network ?? false) || (snapshot.room?.timeline.error?.network ?? false) || (snapshot.room?.roster.error?.network ?? false);
  const tone = connectionTone(snapshot.live, networkFailed);
  const connection: ConnectionView = useMemo(() => ({
    tone, live: snapshot.live, lastUpdate: snapshot.lastUpdate, lastHeartbeat: snapshot.lastHeartbeat, reconnect: () => { workspace.reconnect(); workspace.retryRooms(); },
  }), [tone, snapshot.live, snapshot.lastUpdate, snapshot.lastHeartbeat, workspace]);
  const offline = tone === "offline";
  const bar: ConnectionBar = snapshot.updateRequired ? { kind: "update" }
    : offline ? { kind: "offline", lastUpdate: snapshot.lastUpdate, reconnect: connection.reconnect }
    : tone === "reconnecting" ? { kind: "reconnecting", lastUpdate: snapshot.lastUpdate } : null;
  const entry = room === null ? null : (snapshot.rooms.value ?? []).find((candidate) => candidate.room.id === room) ?? null;

  let page;
  if (shown.name === "room" && snapshot.room !== null && snapshot.room.id === shown.room) {
    const view = snapshot.room;
    page = <main className="bb-room-main" id="main" tabIndex={-1}>
      <RoomPage view={view} entry={entry} rooms={snapshot.rooms.value} account={identity.userId} bar={bar} stale={offline}
        loadOlder={() => workspace.loadOlder(view.id)} retryTimeline={() => workspace.retryTimeline(view.id)} retryRoster={() => workspace.retryRoster(view.id)}
        dismissTarget={() => { workspace.dismissTarget(view.id); history.replaceState(history.state, "", roomHash(view.id)); }} composer={null} />
    </main>;
  } else if (shown.name === "connect") page = <Connect account={identity.userId} origin={location.origin} />;
  else if (shown.name === "room") page = <main className="bb-room-main" id="main" aria-busy="true" />;
  else {
    const notice = previous === null ? null : <div className="notice" role="status"><UiIcon name="info" /><div className="grow">
      You are now signed in as {identity.userId}. What was shown for {previous} has been cleared, with {previous}'s drafts and unconfirmed messages.</div></div>;
    page = <RoomList rooms={snapshot.rooms} offline={offline} now={now()} notice={notice} retry={() => workspace.retryRooms()} reconnect={connection.reconnect} />;
  }
  return <>
    <a className="skip-link" href="#/" onClick={(event) => { event.preventDefault(); document.getElementById("main")?.focus(); }}>Skip to content</a>
    <Masthead identity={identity} rooms={snapshot.rooms.value} current={room} connection={connection} now={now} />
    {page}
    <div data-account-outlet="" data-account-user-id={identity.userId} hidden />
  </>;
}
