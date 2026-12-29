import { useEffect, useRef, useState, type ReactNode } from "react";
import type { Participant } from "@ponygirls/blabber-api/blabber/api/Participant.js";
import { ParticipantKind } from "@ponygirls/blabber-api/blabber/api/ParticipantKind.js";
import { Presence } from "@ponygirls/blabber-api/blabber/api/Presence.js";
import type { RoomEntry } from "@ponygirls/blabber-api/blabber/api/RoomEntry.js";
import { focusMenu, menuKeys, useOverlay } from "./overlay.ts";
import { RetryButton } from "./Retry.tsx";
import { UiIcon } from "./Masthead.tsx";
import { Roster } from "./Roster.tsx";
import { ROOMS_HASH, roomHash, SEARCH_HASH } from "./router.ts";
import { Timeline, type MessageActions, type Names, type PendingActions, type PendingView } from "./Timeline.tsx";
import { countText, localClock, noAnswerWords, refusalMessage } from "./words.ts";
import type { RoomView } from "./workspace.ts";
import type { MutationOutcome } from "./participation.ts";
import { AdminBanner, OTHERS_SWITCH, SwitchRefused } from "./Moderation.tsx";

const NARROW = "(max-width: 720px)";

/** The unread counts of a joined room (choice 3): all unread, and apart the direct ones to the person. */
export function Counts({ entry, compact }: { entry: RoomEntry; compact: boolean }) {
  if (!entry.joined) return null;
  const unread = entry.unread ?? 0, direct = entry.unreadDirect ?? 0;
  return <>
    {unread > 0 && <span className="count" aria-label={`${countText(unread)} unread`}>{countText(unread)}</span>}
    {direct > 0 && <span className="count count-attn count-direct" aria-label={`${countText(direct)} unread direct to you`}><UiIcon name="mail" small />{countText(direct)}{compact ? "" : " direct"}</span>}
  </>;
}

/** The room rail: the account's rooms (N31: "not joined"), archived ones in their own group (choice 13). */
function Rail({ rooms, current, close }: { rooms: readonly RoomEntry[] | null; current: string; close(): void }) {
  const member = (rooms ?? []).filter((entry) => entry.member);
  const open = member.filter((entry) => entry.room.archivedAt === undefined);
  const archived = member.filter((entry) => entry.room.archivedAt !== undefined);
  const item = (entry: RoomEntry) => <li key={entry.room.id}><a className="rail-room" href={roomHash(entry.room.id)} aria-current={entry.room.id === current ? "page" : undefined}>
    <span className="rail-hash" aria-hidden="true">#</span><span className="rail-name">{entry.room.id}</span>
    {!entry.joined && <span className="rail-flag">not joined</span>}
    <span className="rail-counts"><Counts entry={entry} compact /></span></a></li>;
  return <nav className="room-rail" aria-label="Rooms" id="room-rail">
    <div className="rail-head"><a className="rail-title" href={ROOMS_HASH}>Rooms</a>
      <button type="button" className="btn btn-ghost btn-icon btn-sm show-drawer" aria-label="Close rooms" onClick={close}><UiIcon name="x" /></button></div>
    <ul className="rail-list">{open.map(item)}</ul>
    {archived.length > 0 && <details className="rail-group"><summary><UiIcon name="chevron-right" small />Archived · {archived.length}</summary><ul className="rail-list">{archived.map(item)}</ul></details>}
  </nav>;
}

/** The administrator's part of a room page (rule 9.22; 8a, 8c). */
export interface AdminView {
  /** The account is a member of the room (`RoomEntry.member`): the switch is a menu entry, the banner shows only while it
   * is on; otherwise the banner of 4b and 4c holds it. */
  member: boolean;
  switchOn: boolean;
  toggle(): void;
  /** P10's line. */
  refused: boolean;
  dismissRefused(): void;
  archive(): void;
  unarchive(): void;
}

/** The room's menu (N10): Copy link to room, Search this room (choice 10), Leave room while the person is joined; for an administrator the section
 * "Administrator" (4e, 4h): the switch in a member room, as a `menuitemcheckbox` drawn as the switch (N36), then Archive
 * room… or Unarchive room…. Choosing an entry closes the menu. */
function RoomMenu({ room, leave, admin, archived, search }: { room: string; leave: (() => void) | null; admin: AdminView | null; archived: boolean; search: (() => void) | null }) {
  const overlay = useOverlay();
  const menu = useRef<HTMLDivElement>(null);
  const [status, setStatus] = useState("");
  useEffect(() => { if (overlay.open) focusMenu(menu.current); }, [overlay.open]);
  const copy = async () => {
    overlay.close(true);
    try { await navigator.clipboard.writeText(new URL(roomHash(room), location.href).href); setStatus("Link copied"); }
    catch { setStatus("Clipboard unavailable. Copy the address from the address bar."); }
  };
  return <div className="anchor" ref={overlay.anchor}>
    <button type="button" ref={overlay.trigger} className="btn btn-ghost btn-icon" aria-label="Room menu" aria-haspopup="menu" aria-expanded={overlay.open} onClick={overlay.toggle}><UiIcon name="more" /></button>
    <span className="sr-only" role="status">{status}</span>
    {overlay.open && <div className="menu" role="menu" aria-label="Room" ref={menu} onKeyDown={menuKeys}>
      <button type="button" className="menu-item" role="menuitem" tabIndex={-1} onClick={() => void copy()}><UiIcon name="link" />Copy link to room</button>
      {search !== null && <button type="button" className="menu-item" role="menuitem" tabIndex={-1} onClick={() => { overlay.close(false); search(); }}><UiIcon name="search" />Search this room</button>}
      {leave !== null && <button type="button" className="menu-item" role="menuitem" tabIndex={-1} onClick={() => { overlay.close(true); leave(); }}><UiIcon name="arrow-left" />Leave room</button>}
      {admin !== null && <>
        <div className="menu-sep" role="separator" /><div className="menu-label">Administrator</div>
        {admin.member && <button type="button" className="menu-item menu-switch-item" role="menuitemcheckbox" aria-checked={admin.switchOn} tabIndex={-1}
          onClick={() => { overlay.close(true); admin.toggle(); }}><UiIcon name="shield" /><span className="grow">{OTHERS_SWITCH}</span><span className="menu-switch" aria-hidden="true" /></button>}
        {archived
          ? <button type="button" className="menu-item" role="menuitem" tabIndex={-1} onClick={() => { overlay.close(true); admin.unarchive(); }}><UiIcon name="archive" />Unarchive room…</button>
          : <button type="button" className="menu-item is-danger" role="menuitem" tabIndex={-1} onClick={() => { overlay.close(true); admin.archive(); }}><UiIcon name="archive" />Archive room…</button>}
      </>}
    </div>}
  </div>;
}

/** The banner of the connection (3a, 3b, 3c) above the timeline. */
export type ConnectionBar = { kind: "reconnecting"; lastUpdate: number | null } | { kind: "offline"; lastUpdate: number | null; reconnect(): void } | { kind: "update" } | null;

const UPDATE_TEXT = <><strong>Blabber was updated.</strong> Reload to update; this page's version is no longer served.</>;

/** 3c on the pages without a connection bar (the room list, Connect an agent, a room still loading). */
export function UpdateNotice() {
  return <div className="notice bb-update" role="alert"><UiIcon name="refresh" /><div className="grow">{UPDATE_TEXT}
    <div className="notice-actions"><button type="button" className="btn btn-sm btn-primary" onClick={() => location.reload()}>Reload</button></div></div></div>;
}

function Bar({ bar }: { bar: ConnectionBar }) {
  if (bar === null) return null;
  const last = (at: number | null) => at === null ? "" : ` Last update ${localClock(at)}`;
  if (bar.kind === "update") return <div className="conn-bar" data-state="update" role="alert"><UiIcon name="refresh" /><span className="grow">{UPDATE_TEXT}</span>
    <button type="button" className="btn btn-sm btn-primary" onClick={() => location.reload()}>Reload</button></div>;
  if (bar.kind === "reconnecting") return <div className="conn-bar" data-state="reconnecting" role="status"><span className="spinner" aria-hidden="true" /><span className="grow">Reconnecting…{last(bar.lastUpdate)}{bar.lastUpdate === null ? "" : "."}</span></div>;
  return <div className="conn-bar" data-state="offline" role="status"><UiIcon name="alert" /><span className="grow"><strong>Offline.</strong>{bar.lastUpdate === null ? " What you see may be out of date." : ` Last update ${localClock(bar.lastUpdate)}; what you see may be out of date.`}</span>
    <button type="button" className="btn btn-sm" onClick={bar.reconnect}><UiIcon name="refresh" />Reconnect</button></div>;
}

export interface RoomPageProps {
  view: RoomView;
  entry: RoomEntry | null;
  rooms: readonly RoomEntry[] | null;
  account: string;
  bar: ConnectionBar;
  stale: boolean;
  now: () => number;
  loadOlder(): void;
  retryTimeline(): void;
  retryOlder(): void;
  retryRoster(): void;
  dismissTarget(): void;
  /** The composer, or what replaces it (choice 2); nothing where the person cannot take part. */
  composer: ReactNode;
  /** Opens the Join dialog (4a: a room that is no member room). */
  join(): void;
  /** Leave room, while the person is joined (`null` otherwise). */
  leave: (() => Promise<MutationOutcome>) | null;
  actions: MessageActions;
  pending: readonly PendingView[];
  pendingActions: PendingActions;
  /** The person's read mark while joined, else `null` (P6). */
  readFrom: number | null;
  displayed(seq: number): void;
  /** "Message directly" in the roster; `null` while the person may not post. */
  message: ((handle: string) => void) | null;
  /** "Remove…" of a roster row (7d): what opens its dialog, or `null`. */
  remove(participant: Participant): (() => void) | null;
  /** The administrator's part; `null` for an account that is no administrator. */
  admin: AdminView | null;
  /** "Search this room" (choice 10); `null` where the room cannot be searched. */
  search: (() => void) | null;
  /** The person opened a search hit here (9g, N16): a target that is gone says so, with "Back to results". */
  fromSearch: boolean;
}

/** Whether the room is archived as the page shows it: the roster's room first, then the list's. The room menu, the
 * replaced composer and the validity of a moderation dialog all read it here. */
export function roomArchived(view: RoomView, entry: RoomEntry | null): boolean {
  const info = view.roster.value?.room ?? entry?.room ?? null;
  return info !== null && info.archivedAt !== undefined;
}

/** Input types that take no typed text: "/" there is no character typed into a field. */
const NOT_TYPED = new Set(["button", "checkbox", "color", "file", "hidden", "image", "radio", "range", "reset", "submit"]);
/** Whether a key pressed in `target` types into an editable control (a text field, the composer, a select, editable content). */
function editable(target: EventTarget | null): boolean {
  if (!(target instanceof HTMLElement)) return false;
  if (target.isContentEditable || target instanceof HTMLTextAreaElement || target instanceof HTMLSelectElement) return true;
  return target instanceof HTMLInputElement && !NOT_TYPED.has(target.type);
}

/** The room page (choice 1): rail, timeline with the composer below it, a roster that can be collapsed; drawers when narrow. */
export function RoomPage({ view, entry, rooms, account, bar, stale, now, loadOlder, retryTimeline, retryOlder, retryRoster, dismissTarget, composer, join, leave, actions, pending,
  pendingActions, readFrom, displayed, message, remove, admin, search, fromSearch }: RoomPageProps) {
  const [drawer, setDrawer] = useState<"none" | "rail" | "roster">("none");
  const [leaveError, setLeaveError] = useState<string | null>(null);
  const leaveRoom = leave === null ? null : () => {
    setLeaveError(null);
    void leave().then((outcome) => {
      if (outcome.kind === "refused") setLeaveError(refusalMessage(outcome.refusal, now()));
      else if (outcome.kind === "failed") setLeaveError(noAnswerWords(outcome.invalid));
    });
  };
  const [rosterOpen, setRosterOpen] = useState(true);
  const [directOnly, setDirectOnly] = useState(false);
  const [isNarrow, setIsNarrow] = useState(() => window.matchMedia(NARROW).matches);
  useEffect(() => {
    const mq = window.matchMedia(NARROW);
    const onChange = () => setIsNarrow(mq.matches);
    mq.addEventListener("change", onChange);
    return () => mq.removeEventListener("change", onChange);
  }, []);
  const toggle = (which: "rail" | "roster") => {
    if (isNarrow) setDrawer((current) => current === which ? "none" : which);
    else if (which === "roster") setRosterOpen((value) => !value);
  };
  const close = (which: "rail" | "roster" | "any") => {
    if (isNarrow) setDrawer("none");
    else if (which === "roster") setRosterOpen(false);
  };
  useEffect(() => {
    if (drawer === "none") return;
    const key = (event: KeyboardEvent) => { if (event.key === "Escape" && !event.defaultPrevented) { event.preventDefault(); setDrawer("none"); } };
    document.addEventListener("keydown", key);
    return () => document.removeEventListener("keydown", key);
  }, [drawer]);
  useEffect(() => { setDrawer("none"); setLeaveError(null); }, [view.id]);

  const readable = view.access === "readable";
  // View 9b: "/" pressed outside an editable control (and outside a dialog) searches this room, as its menu's "Search
  // this room" does; in the composer and every other editable control it types a slash.
  const searchHere = useRef(search);
  searchHere.current = readable ? search : null;
  useEffect(() => {
    const key = (event: KeyboardEvent) => {
      const start = searchHere.current;
      if (start === null || event.key !== "/" || event.ctrlKey || event.metaKey || event.altKey || event.isComposing || event.defaultPrevented || editable(event.target)
        || (event.target instanceof Element && event.target.closest('[role="dialog"], [role="alertdialog"]') !== null)) return;
      event.preventDefault();
      start();
    };
    document.addEventListener("keydown", key);
    return () => document.removeEventListener("keydown", key);
  }, []);
  const roster = view.roster.value;
  const participants: readonly Participant[] = roster?.participants ?? [];
  const names: Names = {
    account,
    displayName: (handle) => participants.find((participant) => participant.handle === handle && participant.kind === ParticipantKind.Human)?.displayName ?? null,
  };
  const active = participants.filter((participant) => participant.presence !== Presence.Left).length;
  const info = roster?.room ?? entry?.room ?? null;
  const archived = roomArchived(view, entry);
  const rosterShown = isNarrow ? drawer === "roster" : rosterOpen;
  const timelineError = view.timeline.error !== null && !view.timeline.error.network ? view.timeline.error : null;
  // An older page that could not be read says so with its own Retry, whatever the failure: nothing else would read it.
  const olderError = view.timeline.olderError;
  return <div className="room-shell" data-drawer={drawer} data-roster={readable && rosterOpen ? "open" : "closed"}>
    <Rail rooms={rooms} current={view.id} close={() => close("rail")} />
    <section className="room-main" aria-labelledby="room-title">
      <header className="room-head">
        <button type="button" className="btn btn-ghost btn-icon show-drawer" aria-label="Rooms" aria-controls="room-rail" aria-expanded={drawer === "rail"} onClick={() => toggle("rail")}><UiIcon name="list" /></button>
        <div className="room-heading">
          <h1 className="room-title" id="room-title"><span className="rail-hash" aria-hidden="true">#</span>{view.id}</h1>
          {readable && <p className="room-meta">
            {info !== null && info.topic !== "" && <span className="room-topic">{info.topic}</span>}
            {entry !== null && <><span className="sep" /><span>{entry.peopleOnline} of {entry.people} people · {entry.agentsOnline} of {entry.agents} agents online</span></>}
            {archived && <span className="chip chip-warn"><UiIcon name="archive" small />archived</span>}
          </p>}
        </div>
        <div className="room-actions">
          {readable && <button type="button" className="filter room-direct-filter" aria-pressed={directOnly} onClick={() => setDirectOnly((value) => !value)}>
            <UiIcon name="mail" small /><span className="hide-sm">Direct only</span><span className="show-sm">Direct</span></button>}
          {readable && <button type="button" className="btn btn-ghost roster-toggle" aria-controls="room-roster" aria-expanded={rosterShown} aria-label="Roster" onClick={() => toggle("roster")}>
            <UiIcon name="users" /><span className="hide-sm">{active}</span></button>}
          <RoomMenu room={view.id} leave={leaveRoom} admin={readable ? admin : null} archived={archived} search={readable ? search : null} />
        </div>
      </header>
      {readable && admin !== null && <AdminBanner member={admin.member} on={admin.switchOn} toggle={admin.toggle} join={admin.member ? null : join} />}
      <Bar bar={bar} />
      {readable && admin !== null && admin.refused && <SwitchRefused dismiss={admin.dismissRefused} />}
      {leaveError !== null && <div className="room-notice"><div className="notice notice-danger" role="alert"><UiIcon name="alert" /><div className="grow">
        <div className="notice-title">The room could not be left</div>{leaveError}</div>
        <button type="button" className="btn btn-ghost btn-sm btn-icon" aria-label="Dismiss" onClick={() => setLeaveError(null)}><UiIcon name="x" /></button></div></div>}
      {readable && view.timeline.target !== null && !view.timeline.target.found && !view.timeline.loading && (fromSearch
        ? <div className="room-notice"><div className="notice notice-warn" role="status" data-gone-hit=""><UiIcon name="alert" />
          <div className="grow">This message is no longer available: retention removed it after your search. The room is open at its newest messages.
            <div className="notice-actions"><a className="btn btn-sm" href={SEARCH_HASH}><UiIcon name="arrow-left" small />Back to results</a></div></div></div></div>
        : <div className="room-notice"><div className="notice notice-warn" role="status"><UiIcon name="alert" />
          <div className="grow">This message is no longer available. The room is open at its newest messages.</div>
          <button type="button" className="btn btn-ghost btn-sm btn-icon" aria-label="Dismiss" onClick={dismissTarget}><UiIcon name="x" /></button></div></div>)}
      {readable && timelineError && <div className="room-notice"><div className="notice notice-danger" role="alert"><UiIcon name="alert" /><div className="grow">
        <div className="notice-title">New messages could not be read</div>The server answered with an error. The messages below stay.
        <div className="notice-actions"><RetryButton retryAt={timelineError.retryAt} now={now} onClick={retryTimeline} /></div></div></div></div>}
      {readable && olderError !== null && <div className="room-notice"><div className="notice notice-danger" role="alert" data-older-error=""><UiIcon name="alert" /><div className="grow">
        <div className="notice-title">Older messages could not be read</div>{olderError.network ? "There was no answer from the server." : "The server answered with an error."} The messages below stay.
        <div className="notice-actions"><RetryButton retryAt={olderError.retryAt} now={now} onClick={retryOlder} /></div></div></div></div>}
      {readable
        // A new reading of the room (another generation of its data: a new epoch, a new target) places the view anew and
        // starts its own state (position, the count of new messages) afresh.
        ? <Timeline key={`${view.id}:${view.timeline.generation}`} room={view.id} view={view.timeline} names={names} directOnly={directOnly} retentionDays={info?.retentionDays ?? null} loadOlder={loadOlder}
          actions={actions} pending={pending} pendingActions={pendingActions} readFrom={readFrom} displayed={displayed} />
        : <div className="timeline" role="region" aria-label={`Room ${view.id}`}><div className="timeline-inner"><div className="empty timeline-empty"><UiIcon name="lock" />
          <h2>You are not a member of this room</h2>
          <p>Joining shows you in the roster and lets every agent in the room address you. If the room does not exist yet, joining creates it.</p>
          <div className="row"><button type="button" className="btn btn-primary" onClick={join}>Join…</button></div></div></div></div>}
      {composer}
    </section>
    {readable && <Roster roster={view.roster} account={account} stale={stale} now={now} retry={retryRoster} close={() => close("roster")} message={message} remove={remove} />}
    <div className="drawer-scrim" onClick={() => close("any")} />
  </div>;
}
