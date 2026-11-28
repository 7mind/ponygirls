import { useCallback, useEffect, useMemo, useState, useSyncExternalStore } from "react";
import { Api } from "./api.ts";
import { Connect } from "./Connect.tsx";
import { connectionTone, Masthead, SignedOutMasthead, UiIcon, type ConnectionView } from "./Masthead.tsx";
import { RoomList } from "./RoomList.tsx";
import { RoomPage, UpdateNotice, type ConnectionBar } from "./RoomPage.tsx";
import { isAccountHash, parseRoute, ROOMS_HASH, roomHash, type Route } from "./router.ts";
import type { LiveRuntime, SocketLike } from "./live.ts";
import { broadcastNotices, type IdentityNotices } from "./notices.ts";
import { LIVE_PATH } from "./wire.ts";
import { pageTitle } from "./words.ts";
import { Shell, type ShellState } from "./shell.ts";
import { WORKSPACE_TIMING, type Clock, type Workspace } from "./workspace.ts";

/** The browser's side of the page: its clock, its sockets, its fetch. Tests of the logic give their own. */
export interface Environment {
  api: Api;
  clock: Clock;
  live: LiveRuntime;
  notices: IdentityNotices;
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

const NONCE_BYTES = 16;
/** An unguessable heartbeat nonce from `crypto.getRandomValues`, which every context has; `crypto.randomUUID` exists only
 * in a secure context, and an opted-in plain-HTTP origin is none. */
function nonce(): string {
  return [...crypto.getRandomValues(new Uint8Array(NONCE_BYTES))].map((byte) => byte.toString(16).padStart(2, "0")).join("");
}

export function browserEnvironment(): Environment {
  const clock: Clock = { now: () => Date.now(), setTimeout: (fn, ms) => window.setTimeout(fn, ms), clearTimeout: (id) => window.clearTimeout(id) };
  const url = `${location.protocol === "https:" ? "wss:" : "ws:"}//${location.host}${LIVE_PATH}`;
  return {
    api: new Api((input, init) => fetch(input, init), ""),
    clock,
    live: { ...clock, random: () => Math.random(), nonce, open: () => socket(url) },
    notices: broadcastNotices(),
  };
}

/** The route shown now; fragments of the account module (`#account…`) leave it as it is. `replace` replaces the fragment
 * without a history entry, and the route follows it (a replacement fires no `hashchange`). */
function useRoute(): { route: Route; replace(hash: string): void } {
  const read = (): Route => parseRoute(location.hash) ?? { name: "home" };
  const [route, setRoute] = useState<Route>(read);
  const replace = useCallback((hash: string) => {
    history.replaceState(history.state, "", hash);
    setRoute(parseRoute(hash) ?? { name: "rooms" });
  }, []);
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
  return { route, replace };
}

const signedOutEvent = () => document.dispatchEvent(new CustomEvent("account:invalidate", { detail: { reason: "signed-out" } }));

/** A form of the account module's signed-out views: a sign-in, its second step, sign-up, recovery, enrollment. */
function signInForm(target: EventTarget | null): boolean {
  return target instanceof HTMLFormElement && (target.matches("[data-account-login]") || target.closest("[data-account-auth]") !== null);
}

export function App({ environment }: { environment: Environment }) {
  const { shell, echo } = useMemo(() => {
    // The module answers the page's own sign-out with `account:changed` while it is dispatched: that is no notice.
    const echo = { dispatching: false };
    const shell = new Shell({
      api: environment.api, clock: environment.clock, live: environment.live, timing: WORKSPACE_TIMING,
      signedOut: () => { echo.dispatching = true; try { signedOutEvent(); } finally { echo.dispatching = false; } },
      reconnected: () => document.dispatchEvent(new CustomEvent("account:invalidate")),
    });
    return { shell, echo };
  }, [environment]);
  const state = useSyncExternalStore(shell.subscribe, shell.snapshot);
  const { route, replace } = useRoute();
  useEffect(() => {
    shell.identify();
    // The account module's notice (a sign-out completed here, another account found): this tab ends what it showed and
    // reads the identity; the other tabs are told. A sign-in completes with a reload of this tab: the others are told
    // as it goes, once the answer that set the cookie has arrived.
    let signingIn = false;
    const changed = () => { if (echo.dispatching) return; environment.notices.announce(); shell.noticed(); };
    const submitted = (event: Event) => { if (signInForm(event.target)) signingIn = true; };
    const leaving = () => { if (signingIn) environment.notices.announce(); };
    const stopNotices = environment.notices.listen(() => shell.noticed());
    document.addEventListener("account:changed", changed);
    document.addEventListener("submit", submitted, true);
    window.addEventListener("pagehide", leaving);
    return () => {
      stopNotices();
      document.removeEventListener("account:changed", changed);
      document.removeEventListener("submit", submitted, true);
      window.removeEventListener("pagehide", leaving);
      shell.dispose();
    };
  }, [shell, echo, environment]);
  // Another account's workspace starts on the room list (view 3e).
  useEffect(() => { if (state.kind === "signed-in" && state.previous !== null) location.hash = ROOMS_HASH; }, [state]);

  if (state.kind === "signed-in") return <SignedIn key={state.serial} workspace={state.workspace} previous={state.previous} route={route} replace={replace} now={environment.clock.now} />;
  return <SignedOut state={state} retry={() => shell.identify()} />;
}

/** No workspace: booting, the server unreachable or refusing the page, or signed out (the shared module's sign-in
 * renders into the mount). */
function SignedOut({ state, retry }: { state: Exclude<ShellState, { kind: "signed-in" }>; retry(): void }) {
  useBody("on-canvas");
  useEffect(() => { document.title = "Blabber"; }, []);
  if (state.kind === "unreachable" || state.kind === "refused") return <><SignedOutMasthead /><main className="page page-narrow" id="main">
    <div className="notice notice-danger" role="alert"><UiIcon name="alert" /><div className="grow">
      <div className="notice-title">{state.kind === "unreachable" ? "Blabber cannot reach its server" : "The server refused this page"}</div>{state.message}
      <div className="notice-actions"><button type="button" className="btn btn-sm" onClick={retry}><UiIcon name="refresh" />Retry</button></div></div></div>
  </main></>;
  if (state.kind === "booting") return <><SignedOutMasthead /><main className="page page-narrow" id="main" aria-busy="true" /></>;
  // A new element (its own key): the module notices the mount by the insertion, not by an attribute of an element reused.
  return <><SignedOutMasthead /><main key="account-auth" id="main" data-account-auth="" /></>;
}

function useBody(className: string): void {
  useEffect(() => { document.body.className = className; }, [className]);
}

function SignedIn({ workspace, previous, route, replace, now }: { workspace: Workspace; previous: string | null; route: Route; replace(hash: string): void; now: () => number }) {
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
    const online = () => workspace.reconnect();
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
    tone, live: snapshot.live, lastUpdate: snapshot.lastUpdate, lastHeartbeat: snapshot.lastHeartbeat, reconnect: () => workspace.reconnect(),
  }), [tone, snapshot.live, snapshot.lastUpdate, snapshot.lastHeartbeat, workspace]);
  const offline = tone === "offline";
  const bar: ConnectionBar = snapshot.updateRequired ? { kind: "update" }
    : offline ? { kind: "offline", lastUpdate: snapshot.lastUpdate, reconnect: connection.reconnect }
    : tone === "reconnecting" ? { kind: "reconnecting", lastUpdate: snapshot.lastUpdate } : null;
  const entry = room === null ? null : (snapshot.rooms.value ?? []).find((candidate) => candidate.room.id === room) ?? null;
  // 3c on every route: the room page has it in its connection bar, the other pages as their first notice.
  const update = snapshot.updateRequired ? <UpdateNotice /> : null;

  let page;
  if (shown.name === "room" && snapshot.room !== null && snapshot.room.id === shown.room) {
    const view = snapshot.room;
    page = <main className="bb-room-main" id="main" tabIndex={-1}>
      <RoomPage view={view} entry={entry} rooms={snapshot.rooms.value} account={identity.userId} bar={bar} stale={offline} now={now}
        loadOlder={() => workspace.loadOlder(view.id)} retryTimeline={() => workspace.retryTimeline(view.id)} retryOlder={() => workspace.retryOlder(view.id)}
        retryRoster={() => workspace.retryRoster(view.id)}
        dismissTarget={() => { workspace.dismissTarget(view.id); replace(roomHash(view.id)); }} composer={null} />
    </main>;
  } else if (shown.name === "connect") page = <Connect account={identity.userId} origin={location.origin} notice={update} />;
  else if (shown.name === "room") page = <main className="bb-room-main" id="main" aria-busy="true">{update}</main>;
  else {
    const notice = previous === null ? null : <div className="notice" role="status"><UiIcon name="info" /><div className="grow">
      You are now signed in as {identity.userId}. What was shown for {previous} has been cleared, with {previous}'s drafts and unconfirmed messages.</div></div>;
    page = <RoomList rooms={snapshot.rooms} offline={offline} now={now} notice={<>{update}{notice}</>} retry={() => workspace.retryRooms()} reconnect={connection.reconnect} />;
  }
  return <>
    <a className="skip-link" href="#/" onClick={(event) => { event.preventDefault(); document.getElementById("main")?.focus(); }}>Skip to content</a>
    <Masthead identity={identity} rooms={snapshot.rooms.value} current={room} connection={connection} now={now} />
    {page}
    <div data-account-outlet="" data-account-user-id={identity.userId} hidden />
  </>;
}
