import { useCallback, useEffect, useLayoutEffect, useMemo, useRef, useState, useSyncExternalStore, type ReactNode } from "react";
import { Api } from "./api.ts";
import { Connect } from "./Connect.tsx";
import { connectionTone, Masthead, SignedOutMasthead, UiIcon, type ConnectionView } from "./Masthead.tsx";
import { RoomList, RoomsFailure } from "./RoomList.tsx";
import { Composer, ComposerReplaced } from "./Composer.tsx";
import { JoinDialog, JoinForm } from "./JoinDialog.tsx";
import { EMPTY_ROOM } from "./participation.ts";
import type { PendingView } from "./Timeline.tsx";
import { RoomPage, roomArchived, UpdateNotice, type AdminView, type ConnectionBar } from "./RoomPage.tsx";
import { ModerationDialog, type ModerationAct } from "./Moderation.tsx";
import type { Participant } from "@ponygirls/blabber-api/blabber/api/Participant.js";
import { ParticipantKind } from "@ponygirls/blabber-api/blabber/api/ParticipantKind.js";
import { isForeignHash, isModelsHash, parseRoute, ROOMS_HASH, roomHash, SEARCH_HASH, type ModelsView, type Route } from "./router.ts";
import { readModelsView } from "./models-view.ts";
import { SearchPage, type SearchActions } from "./SearchPage.tsx";
import type { LiveRuntime, SocketLike } from "./live.ts";
import { broadcastNotices, type IdentityNotices } from "./notices.ts";
import { LIVE_PATH } from "./wire.ts";
import { outlookLine, pageTitle, personHandle, sendRefusalWords } from "./words.ts";
import { Presence } from "@ponygirls/blabber-api/blabber/api/Presence.js";
import { Shell, SHELL_TIMING, type OwnOperation, type ShellState } from "./shell.ts";
import { WORKSPACE_TIMING, type Clock, type Workspace } from "./workspace.ts";

/** The browser's side of the page: its clock, its sockets, its fetch. Tests of the logic give their own. */
export interface Environment {
  api: Api;
  clock: Clock;
  live: LiveRuntime;
  notices: IdentityNotices;
  /** Whether the server has a Models view (`models-view.ts`). */
  modelsView(): Promise<boolean>;
}

/** A browser `WebSocket` seen through the connection's narrower interface. */
function socket(url: string): SocketLike {
  const raw = new WebSocket(url);
  raw.binaryType = "arraybuffer";
  const adapter: SocketLike = {
    get readyState() { return raw.readyState; },
    send: (bytes) => raw.send(bytes),
    close: (code, reason) => raw.close(code, reason),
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
    modelsView: () => readModelsView((input, init) => fetch(input, init), clock),
  };
}

/** The route shown now; fragments of the account module (`#account…`) and of the Models view (`#models…`, unless the
 * server is known to have none: `modelsView`) leave it as it is. `replace` replaces the fragment without a history
 * entry, and the route follows it (a replacement fires no `hashchange`). */
function useRoute(modelsView: ModelsView): { route: Route; replace(hash: string): void } {
  const read = (): Route => parseRoute(location.hash) ?? { name: "home" };
  const [route, setRoute] = useState<Route>(read);
  const replace = useCallback((hash: string) => {
    history.replaceState(history.state, "", hash);
    setRoute(parseRoute(hash) ?? { name: "rooms" });
  }, []);
  const models = useRef(modelsView);
  models.current = modelsView;
  const changed = useCallback(() => {
    if (isForeignHash(location.hash, models.current)) return;
    const parsed = parseRoute(location.hash);
    if (parsed === null) { history.replaceState(history.state, "", ROOMS_HASH); setRoute({ name: "rooms" }); return; }
    setRoute(parsed);
  }, []);
  useEffect(() => {
    changed();
    window.addEventListener("hashchange", changed);
    return () => window.removeEventListener("hashchange", changed);
  }, [changed]);
  // The server has answered that it has no Models view: a models fragment the page stands on, left alone until then,
  // is read now, as every fragment that is no route. No other address is read again.
  useEffect(() => { if (modelsView === false && isModelsHash(location.hash)) changed(); }, [modelsView, changed]);
  return { route, replace };
}

/** Whether the server has a Models view: asked once for each workspace (`serial`), never on a timer; `null` while
 * there is no workspace and until the server has answered for this one. */
function useModelsView(ask: () => Promise<boolean>, serial: number | null): ModelsView {
  const [answer, setAnswer] = useState<{ serial: number; has: boolean } | null>(null);
  useEffect(() => {
    if (serial === null) return;
    let current = true;
    void ask().then((has) => { if (current) setAnswer({ serial, has }); });
    return () => { current = false; };
  }, [ask, serial]);
  return answer !== null && answer.serial === serial ? answer.has : null;
}

/** A form of the account module's own session change while it submits: the password section's, or the form of a link
 * redeemed in the signed-in outlet. The module marks a submitting form `aria-busy`, from its preparatory reads on, and
 * leaves a redeemed link's form so while it reloads the page; neither attribute is part of its host contract (the
 * session cases pin them). */
const OWN_OPERATION = '[data-account-outlet] [data-view="password"] form[aria-busy="true"], [data-account-outlet] form[data-view="enrollment"][aria-busy="true"]';
const ownOperation: OwnOperation = {
  inFlight: () => document.querySelector(OWN_OPERATION) !== null,
  watch: (changed) => {
    const observer = new MutationObserver(changed);
    observer.observe(document.body, { subtree: true, childList: true, attributes: true, attributeFilter: ["aria-busy"] });
    return () => observer.disconnect();
  },
};

const signedOutEvent = () => document.dispatchEvent(new CustomEvent("account:invalidate", { detail: { reason: "signed-out" } }));

export function App({ environment }: { environment: Environment }) {
  const { shell, echo } = useMemo(() => {
    // The module answers the page's own sign-out with `account:changed` while it is dispatched: that is no notice.
    const echo = { dispatching: false };
    const shell = new Shell({
      api: environment.api, clock: environment.clock, identity: SHELL_TIMING, live: environment.live, timing: WORKSPACE_TIMING,
      // Every operation of the account module that changes the session reloads the page (sign-in, sign-up, recovery, an
      // enrollment or reset redeemed), fires `account:changed` (sign-out) or settles its own form (a password change; a
      // link redeemed in the outlet that failed): a page announces its first definitive identification after its load,
      // and the identification the module's event or an own operation's settlement caused (P9: with the user and
      // credential ids it established, or signed out).
      identified: (notice) => environment.notices.announce(notice),
      own: ownOperation,
      signedOut: () => { echo.dispatching = true; try { signedOutEvent(); } finally { echo.dispatching = false; } },
      reconnected: () => document.dispatchEvent(new CustomEvent("account:invalidate")),
    });
    return { shell, echo };
  }, [environment]);
  const state = useSyncExternalStore(shell.subscribe, shell.snapshot);
  const modelsView = useModelsView(environment.modelsView, state.kind === "signed-in" || state.kind === "held" ? state.serial : null);
  const { route, replace } = useRoute(modelsView);
  useEffect(() => {
    shell.identify();
    // The account module's own event (a sign-out completed here, its area torn down): this tab reads the identity and
    // tells the other tabs what it established (P9). Another tab's notice: compared with this tab's identity.
    const changed = () => { if (echo.dispatching) return; shell.moduleChanged(); };
    const online = () => shell.online();
    const stopNotices = environment.notices.listen((notice) => shell.noticed(notice));
    document.addEventListener("account:changed", changed);
    window.addEventListener("online", online);
    return () => {
      stopNotices();
      document.removeEventListener("account:changed", changed);
      window.removeEventListener("online", online);
      shell.dispose();
    };
  }, [shell, echo, environment]);
  // Another account's workspace starts on the room list (view 3e).
  useEffect(() => { if (state.kind === "signed-in" && state.previous !== null) location.hash = ROOMS_HASH; }, [state]);

  // One element for the workspace and its hold: the account outlet stays the same node when the hold begins. The
  // Models view is of a signed-in page on a server that has it: a hold has no outlet for it (the view's own refused
  // read would tell the account module to verify again, which a hold does not do).
  const models = state.kind === "signed-in" && modelsView === true;
  if (state.kind === "signed-in" || state.kind === "held") return <Session key={state.serial} workspace={state.workspace} models={models}>
    {state.kind === "held" ? <Held /> : <SignedIn workspace={state.workspace} previous={state.previous} route={route} replace={replace} now={environment.clock.now} models={models} />}
  </Session>;
  return <SignedOut state={state} retry={() => shell.identify()} />;
}

/** A workspace's views and its account outlet, the outlet after them (a sibling of their `<main>`); and after it,
 * where `models`, the routed outlet of the shared Models view, a sibling of the same `<main>` under the same parent
 * for as long as it is rendered. */
function Session({ workspace, models, children }: { workspace: Workspace; models: boolean; children: ReactNode }) {
  const snapshot = useSyncExternalStore(workspace.subscribe, workspace.snapshot);
  // While an own operation is in flight the outlet is not replaced (its request would be aborted): the reduction's new
  // node follows at the settlement.
  const operating = useSyncExternalStore(ownOperation.watch, ownOperation.inFlight);
  const [outlet, setOutlet] = useState(snapshot.authority);
  if (!operating && outlet !== snapshot.authority) setOutlet(snapshot.authority);
  return <>
    {children}
    {/* A new node at every reduction of authority: the shared module has no unmount of its own; it ends the area of an
        outlet that left the document (its reads aborted, nothing it rendered kept) and mounts a new one afresh. */}
    <div key={`account-outlet:${outlet}`} data-account-outlet="" data-account-user-id={snapshot.identity.userId} hidden />
    {models && <div key="models-outlet" data-models-outlet="routed" hidden />}
  </>;
}

/** The hold (`held`): nothing of the ended workspace, only the masthead without an account and the account outlet. */
function Held() {
  useBody("on-canvas");
  useEffect(() => { document.title = "Blabber"; }, []);
  return <SignedOutMasthead />;
}

/** No workspace: booting, the server unreachable or refusing the page, or signed out (the shared module's sign-in
 * renders into the mount). */
function SignedOut({ state, retry }: { state: Exclude<ShellState, { kind: "signed-in" | "held" }>; retry(): void }) {
  useBody("on-canvas");
  useEffect(() => { document.title = "Blabber"; }, []);
  if (state.kind === "unreachable" || state.kind === "server-error" || state.kind === "refused") return <><SignedOutMasthead /><main className="page page-narrow" id="main">
    <div className="notice notice-danger" role="alert"><UiIcon name="alert" /><div className="grow">
      <div className="notice-title">{state.kind === "unreachable" ? "Blabber cannot reach its server" : state.kind === "server-error" ? "The server answered with an error" : "The server refused this page"}</div>{state.message}
      <div className="notice-actions"><button type="button" className="btn btn-sm" onClick={retry}><UiIcon name="refresh" />Retry</button></div></div></div>
  </main></>;
  if (state.kind === "booting") return <><SignedOutMasthead /><main className="page page-narrow" id="main" aria-busy="true" /></>;
  // A new element (its own key): the module notices the mount by the insertion, not by an attribute of an element reused.
  return <><SignedOutMasthead /><main key="account-auth" id="main" data-account-auth="" /></>;
}

function useBody(className: string): void {
  useEffect(() => { document.body.className = className; }, [className]);
}

/** `models`: whether the server has a Models view, which the user menu then offers. */
function SignedIn({ workspace, previous, route, replace, now, models }: {
  workspace: Workspace; previous: string | null; route: Route; replace(hash: string): void; now: () => number; models: boolean;
}) {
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
  // Closing the tab with a message that is sending or not confirmed asks first (9.6).
  useEffect(() => {
    const leaving = (event: BeforeUnloadEvent) => { if (workspace.unconfirmed()) event.preventDefault(); };
    window.addEventListener("beforeunload", leaving);
    return () => window.removeEventListener("beforeunload", leaving);
  }, [workspace]);
  // One Join dialog at a time; each opening is an instance of its own, and only it closes itself (U16-11). It belongs to
  // the actor, so it lasts as long as this workspace (P1).
  const [joining, setJoining] = useState<{ room: string; instance: number; losses: number } | null>(null);
  const instances = useRef(0);
  const [focusKey, setFocusKey] = useState(0);
  // The Models page covers `<main>` as an account page does; the shared module says when it opens and closes. While it
  // is open the page is a document that scrolls, also over a room, whose split shell does not.
  const [modelsOpen, setModelsOpen] = useState(false);
  useLayoutEffect(() => {
    const onRoute = (event: Event) => {
      if (!(event instanceof CustomEvent) || typeof event.detail !== "object" || event.detail === null || typeof event.detail.open !== "boolean")
        throw new Error("models:route requires detail.open");
      setModelsOpen(event.detail.open);
    };
    document.addEventListener("models:route", onRoute);
    return () => document.removeEventListener("models:route", onRoute);
  }, []);
  useBody(shown.name === "room" && !modelsOpen ? "split-shell bb-room" : "on-canvas");
  useEffect(() => { document.title = pageTitle(snapshot.rooms.value, room); }, [snapshot.rooms.value, room]);
  useEffect(() => {
    const onKey = (event: KeyboardEvent) => {
      if ((event.ctrlKey || event.metaKey) && !event.altKey && !event.shiftKey && event.key.toLowerCase() === "k") {
        if (modelsOpen || document.querySelector("[data-account-view]:not([hidden])") !== null) return;
        const target = document.querySelector<HTMLInputElement>("#search-form input, .mast-search input");
        if (target !== null && !target.disabled && target.offsetParent !== null) {
          event.preventDefault();
          target.focus();
          target.select();
        }
      }
    };
    document.addEventListener("keydown", onKey);
    return () => document.removeEventListener("keydown", onKey);
  }, [modelsOpen]);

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
  // Search (U18): the masthead's field searches its query string as typed (without a room: term every room of which the
  // account is a member); a room's menu opens the page with that room's term as the draft (choice 10).
  const searchOrigin = room ?? (shown.name === "search" ? snapshot.search.origin : null);
  const mastSearch = {
    offline, updateRequired: snapshot.updateRequired,
    search: (query: string) => {
      workspace.submitSearchAfresh(searchOrigin, query);
      location.hash = SEARCH_HASH;
    },
  };
  const searchActions: SearchActions = useMemo(() => ({
    submit: (query) => workspace.submitSearch(query), page: (offset) => workspace.searchPage(offset), retry: () => workspace.retrySearch(),
    open: (id, seq) => workspace.openHit(id, seq), wantModes: () => workspace.wantSearchModes(),
  }), [workspace]);

  const openJoin = (id: string) => setJoining({ room: id, instance: ++instances.current, losses: snapshot.participation.losses.get(id) ?? 0 });
  // A room's Join dialog ends with the room's acts on a confirmed loss of the room (U16-07).
  const dialogLost = joining !== null && (snapshot.participation.losses.get(joining.room) ?? 0) !== joining.losses;
  useEffect(() => { if (dialogLost) setJoining(null); }, [dialogLost]);
  const join = (id: string, about: string, topic: string | null) => workspace.join(id, about, topic);
  // An administrator's "All rooms" (1k): one state of the page, never stored.
  const [allRooms, setAllRooms] = useState(false);
  // The dialog of one moderation act, frozen at its opening (room, participant). It is open only while the control that
  // opened it would be offered now, for the same thing, by what the page renders now (`offers`, from the data that renders
  // the opener); once closed it never comes back by itself. An act already sent is not cancelled by that (P1): its request
  // completes, and the next roster or list read shows its result. Whether the actor may act is the server's to decide
  // when the act is sent: a refusal stays shown in it.
  const [moderating, setModerating] = useState<{ act: ModerationAct; instance: number } | null>(null);
  const openAct = (act: ModerationAct) => setModerating({ act, instance: ++instances.current });
  let offers: (act: ModerationAct) => boolean = () => false;
  const runAct = (act: ModerationAct) => act.kind === "remove" ? workspace.detach(act.room, act.handle) : workspace.archive(act.room, act.kind === "archive");
  // Whether the account is a member of a room, as the last list that named it said: an administrator's page waits for
  // it before it shows a room, so that a room of others is never shown without its banner (rule 9.22.4).
  const membership = useRef(new Map<string, boolean>());
  for (const known of snapshot.rooms.value ?? []) membership.current.set(known.room.id, known.member);
  let page;
  const member = room === null ? null : membership.current.get(room) ?? null;
  if (shown.name === "room" && snapshot.room !== null && snapshot.room.id === shown.room && !(identity.admin && member === null && snapshot.room.access === "readable")) {
    const view = snapshot.room;
    const id = view.id;
    const part = snapshot.participation.rooms.get(id) ?? EMPTY_ROOM;
    const participants = view.roster.value?.participants ?? [];
    const archived = roomArchived(view, entry);
    // P7: after Leave succeeded the person is not joined, whatever a list read started before still says.
    const joined = entry !== null && entry.joined && !snapshot.departed.has(id);
    const canPost = view.access === "readable" && joined && !archived;
    const paced = snapshot.paced.get("say") ?? null;
    const held = new Set(view.timeline.messages.map((message) => message.seq));
    const left = (to: readonly string[]) => to.filter((handle) => !participants.some((participant) => participant.handle === handle && participant.presence !== Presence.Left));
    // A confirmed message the timeline holds is shown once, at its sequence, with its outlook line.
    const pending: PendingView[] = part.outgoing.filter((outgoing) => !(outgoing.state.kind === "sent" && held.has(outgoing.state.result.seq))).map((outgoing) => ({
      requestId: outgoing.send.requestId, to: outgoing.send.to, body: outgoing.send.body, replyTo: outgoing.send.reply === null ? null : outgoing.send.reply.seq,
      state: outgoing.state.kind === "sending" ? { kind: "sending" }
        : outgoing.state.kind === "uncertain" ? { kind: "uncertain", answered: outgoing.state.why !== "no-answer",
          refused: outgoing.state.refusal === null ? null : sendRefusalWords(outgoing.state.refusal, outgoing.send.body, identity.limits, left(outgoing.send.to), now()) }
        : outgoing.state.kind === "refused" ? { kind: "refused", words: sendRefusalWords(outgoing.state.refusal, outgoing.send.body, identity.limits, left(outgoing.send.to), now()), retryable: outgoing.state.retryable }
        : { kind: "sent", outlook: outlookLine(outgoing.state.result, outgoing.send.to.length > 0, identity.userId) },
    }));
    const outlooks = new Map(part.outgoing.flatMap((outgoing) => outgoing.state.kind === "sent" ? [[outgoing.state.result.seq, outlookLine(outgoing.state.result, outgoing.send.to.length > 0, identity.userId)] as const] : []));
    const unarchive = identity.admin ? () => openAct({ kind: "unarchive", room: id }) : null;
    const composer = view.access !== "readable" || entry === null ? null
      : archived ? <ComposerReplaced kind="archived" join={() => openJoin(id)} unarchive={unarchive} />
      : !joined ? <ComposerReplaced kind="join" join={() => openJoin(id)} unarchive={null} />
      : <Composer key={id} room={id} account={identity.userId} limits={identity.limits} part={part} participants={participants} paced={paced}
          offline={offline} updateRequired={snapshot.updateRequired} now={now} focusKey={focusKey} actions={{
            setText: (text) => workspace.setDraft(id, text), add: (handle) => workspace.addRecipient(id, handle), remove: (handle) => workspace.removeRecipient(id, handle),
            unlink: () => workspace.unlinkReply(id), cancelReply: () => workspace.cancelReply(id), chooseRoom: () => workspace.chooseRoom(id), send: () => workspace.send(id),
          }} />;
    // The roster offers Remove on an active participant: the account's own, and any to an administrator (9.7); never the
    // person, who leaves by "Leave room".
    const removable = (participant: Participant) => participant.presence !== Presence.Left && participant.handle !== personHandle(identity.userId)
      && (participant.owner === identity.userId || identity.admin);
    const remove = (participant: Participant) => removable(participant)
      ? () => openAct({ kind: "remove", room: id, handle: participant.handle, agent: participant.kind === ParticipantKind.Agent, session: participant.agent?.sessionId ?? null })
      : null;
    // Remove: the same participant (handle, kind, an agent's session) active on a row that offers it; Archive and
    // Unarchive: an administrator's page of a room whose archived state is the one the act changes.
    offers = (act) => act.room === id && view.access === "readable" && (act.kind === "remove"
      ? participants.some((participant) => removable(participant) && participant.handle === act.handle
        && (participant.kind === ParticipantKind.Agent) === act.agent && (participant.agent?.sessionId ?? null) === act.session)
      : identity.admin && archived === (act.kind === "unarchive"));
    const admin: AdminView | null = identity.admin ? {
      member: member === true, switchOn: snapshot.othersDirect, toggle: () => workspace.setOthersDirect(!snapshot.othersDirect),
      refused: snapshot.switchRefused, dismissRefused: () => workspace.dismissSwitchRefusal(),
      archive: () => openAct({ kind: "archive", room: id }), unarchive: () => openAct({ kind: "unarchive", room: id }),
    } : null;
    page = <main className="bb-room-main" id="main" tabIndex={-1}>
      <RoomPage view={view} entry={entry} rooms={snapshot.rooms.value} account={identity.userId} bar={bar} stale={offline} now={now}
        loadOlder={() => workspace.loadOlder(id)} retryTimeline={() => workspace.retryTimeline(id)} retryOlder={() => workspace.retryOlder(id)}
        retryRoster={() => workspace.retryRoster(id)}
        dismissTarget={() => { workspace.dismissTarget(id); replace(roomHash(id)); }} composer={composer}
        join={() => openJoin(id)} leave={joined ? () => workspace.leave(id) : null}
        actions={{ reply: canPost ? (seq) => { workspace.reply(id, seq); setFocusKey((key) => key + 1); } : null, outlooks }}
        pending={pending} pendingActions={{ retry: (requestId) => workspace.retrySend(id, requestId), dismiss: (requestId) => workspace.dismissSend(id, requestId), retryAt: paced, now,
          takeBack: canPost && part.draft.text === "" ? (requestId) => workspace.takeBack(id, requestId) : null }}
        readFrom={entry !== null && joined && entry.readSeq !== undefined ? entry.readSeq : null} displayed={(seq) => workspace.displayed(id, seq)} message={canPost ? (handle) => workspace.addRecipient(id, handle) : null}
        remove={remove} admin={admin} search={() => { workspace.beginSearch(id, true); location.hash = SEARCH_HASH; }}
        fromSearch={snapshot.search.opened !== null && snapshot.search.opened.room === id && snapshot.search.opened.seq === target} />
    </main>;
  } else if (shown.name === "connect") page = <Connect account={identity.userId} origin={location.origin} notice={update} />;
  // An administrator's search in a room the last list did not show as a member room is the search of 9i.
  else if (shown.name === "search") page = <SearchPage key={snapshot.search.generation} search={snapshot.search} account={identity.userId} rooms={snapshot.rooms.value}
    privileged={(id) => identity.admin && membership.current.get(id) !== true} pacedUntil={snapshot.paced.get("search") ?? null} offline={offline}
    updateRequired={snapshot.updateRequired} notice={update} now={now} actions={searchActions} />;
  // An administrator's room whose membership no list has told yet: the list's failure, with its Retry, while it fails.
  else if (shown.name === "room" && identity.admin && member === null && snapshot.rooms.error !== null) page = <main className="bb-room-main" id="main" tabIndex={-1}>
    <div className="room-notice">{update}<RoomsFailure error={snapshot.rooms.error} rowsFrom={null} now={now} retry={() => workspace.retryRooms()} /></div></main>;
  else if (shown.name === "room") page = <main className="bb-room-main" id="main" aria-busy="true">{update}</main>;
  else {
    const notice = previous === null ? null : <div className="notice" role="status"><UiIcon name="info" /><div className="grow">
      You are now signed in as {identity.userId}. What was shown for {previous} has been cleared, with {previous}'s drafts and unconfirmed messages.</div></div>;
    page = <RoomList rooms={snapshot.rooms} offline={offline} now={now} notice={<>{update}{notice}</>} retry={() => workspace.retryRooms()} reconnect={connection.reconnect}
      join={<JoinForm limits={identity.limits} offline={offline} join={join} opened={(id) => { location.hash = roomHash(id); }} now={now} />} openJoin={openJoin}
      all={identity.admin ? { shown: allRooms, show: setAllRooms } : null} />;
  }
  const actOpen = moderating !== null && offers(moderating.act);
  useEffect(() => { if (moderating !== null && !actOpen) setModerating(null); }, [moderating, actOpen]);
  return <>
    <a className="skip-link" href="#/" onClick={(event) => { event.preventDefault(); document.getElementById("main")?.focus(); }}>Skip to content</a>
    <Masthead identity={identity} rooms={snapshot.rooms.value} current={room} connection={connection} now={now} search={mastSearch} models={models} />
    {page}
    {joining !== null && !dialogLost && <JoinDialog key={joining.instance} room={joining.room} limits={identity.limits} join={join} now={now}
      close={() => { const instance = joining.instance; setJoining((current) => current !== null && current.instance === instance ? null : current); }} />}
    {moderating !== null && actOpen && <ModerationDialog key={`act:${moderating.instance}`} act={moderating.act} run={runAct} now={now}
      close={() => { const instance = moderating.instance; setModerating((current) => current !== null && current.instance === instance ? null : current); }} />}
  </>;
}
