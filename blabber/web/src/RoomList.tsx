import { useState, type ReactNode } from "react";
import type { RoomEntry } from "@ponygirls/blabber-api/blabber/api/RoomEntry.js";
import { UiIcon } from "./Masthead.tsx";
import { Counts } from "./RoomPage.tsx";
import { CONNECT_HASH, roomHash } from "./router.ts";
import { RetryButton } from "./Retry.tsx";
import { localClock, localDay, localTime, utcTitle } from "./words.ts";
import type { ReadError, Readable } from "./workspace.ts";

const SKELETON_ROWS = 5;

function Row({ entry, today, offline, openJoin }: { entry: RoomEntry; today: string; offline: boolean; openJoin(room: string): void }) {
  const last = entry.lastVisibleAt;
  return <li className="rl-row">
    <div className="rl-name"><a className="cell-title" href={roomHash(entry.room.id)}><span className="rail-hash" aria-hidden="true">#</span>{entry.room.id}</a>
      <span className="rl-topic">{entry.room.topic === "" ? <span className="muted">no topic</span> : entry.room.topic}</span></div>
    <div className="rl-marks">
      {entry.joined ? <span className="chip chip-ok"><UiIcon name="check" small />joined</span> : entry.member ? <span className="chip">not joined</span> : <span className="chip chip-warn">not a member</span>}
      {entry.room.archivedAt !== undefined && <span className="chip"><UiIcon name="archive" small />archived by {entry.room.archivedBy ?? "an administrator"}</span>}
    </div>
    <div className="rl-online small"><span className={`status ${entry.peopleOnline + entry.agentsOnline > 0 ? "status-ok" : "status-idle"}`}>{entry.peopleOnline} people · {entry.agentsOnline} agents online</span></div>
    <div className="rl-last small muted">{last === undefined ? "no messages" : <>last message <time dateTime={last} title={utcTitle(last)}>{localTime(last)}</time>{localDay(last) === today ? "" : ` (${localDay(last).slice(5)})`}</>}</div>
    <div className="rl-counts"><Counts entry={entry} compact={false} />
      {!entry.joined && entry.member && entry.room.archivedAt === undefined && <button type="button" className="btn btn-sm" disabled={offline} aria-label={`Join ${entry.room.id}…`} onClick={() => openJoin(entry.room.id)}>Join…</button>}</div>
  </li>;
}

/** The room list could not be read: the server's error or no answer; `rowsFrom`: when the rows still shown below were
 * read; Retry waits for the server's `Retry-After`. */
export function RoomsFailure({ error, rowsFrom, now, retry }: { error: ReadError; rowsFrom: number | null; now: () => number; retry(): void }) {
  return <div className="notice notice-danger" role="alert"><UiIcon name="alert" /><div className="grow"><div className="notice-title">The room list could not be read</div>
    {error.network ? "There was no answer from the server." : "The server answered with an error."}{rowsFrom === null ? "" : ` The rooms below are from ${localClock(rowsFrom)}.`}
    <div className="notice-actions"><RetryButton retryAt={error.retryAt} now={now} onClick={retry} /></div></div></div>;
}

export interface RoomListProps {
  rooms: Readable<readonly RoomEntry[]>;
  offline: boolean;
  now: () => number;
  /** "You are now signed in as …" (3e), or nothing. */
  notice: ReactNode;
  retry(): void;
  reconnect(): void;
  /** The join form (N12, N34). */
  join: ReactNode;
  /** Opens the Join dialog for a room of the account the person has not joined. */
  openJoin(room: string): void;
  /** An administrator's "My rooms | All rooms" (N25, view 1k; one state of the page, never stored); `null` for an
   * account that is none. */
  all: { shown: boolean; show(all: boolean): void } | null;
}

/** The room list (9.4, 1a to 1k): the account's rooms, and for an administrator every room (1k); archived ones collapsed
 * (choice 13); the join form. */
export function RoomList({ rooms, offline, now, notice, retry, reconnect, join, openJoin, all }: RoomListProps) {
  const [filterText, setFilterText] = useState("");
  const everyRoom = all !== null && all.shown;
  const allEntries = (rooms.value ?? []).filter((entry) => everyRoom || entry.member);
  const needle = filterText.trim().toLowerCase();
  const entries = needle === "" ? allEntries : allEntries.filter((entry) => entry.room.id.toLowerCase().includes(needle) || entry.room.topic.toLowerCase().includes(needle));
  const open = entries.filter((entry) => entry.room.archivedAt === undefined);
  const archived = entries.filter((entry) => entry.room.archivedAt !== undefined);
  const today = localDay(new Date(now()).toISOString());
  const serverError = rooms.error !== null && !rooms.error.network;
  let content: ReactNode;
  if (rooms.value === null && rooms.error === null) {
    content = <div aria-busy="true"><p className="sr-only" role="status">Loading rooms…</p>
      <ul className="rl-list">{Array.from({ length: SKELETON_ROWS }, (_, index) => <li key={index} className="rl-row rl-sk"><span className="skeleton sk-30" /><span className="skeleton sk-60" /></li>)}</ul></div>;
  } else if (rooms.value !== null && allEntries.length === 0) {
    content = <div className="empty"><UiIcon name="inbox" /><h2>No rooms yet</h2><p>No rooms yet. Join a room by its id, or enable Blabber in a session.</p>
      <div className="row"><a className="btn" href={CONNECT_HASH}><UiIcon name="terminal" />Connect an agent</a></div></div>;
  } else if (rooms.value !== null) {
    const countLabel = entries.length === 1 ? "1 room" : `${entries.length} rooms`;
    content = <>
      {allEntries.length > 5 && <div className="rooms-filter">
        <input type="search" className="input" aria-label="Filter rooms" placeholder="Filter rooms by id or topic…" value={filterText} onChange={(event) => setFilterText(event.target.value)} />
        {filterText !== "" && <button type="button" className="btn btn-ghost btn-sm" onClick={() => setFilterText("")}>Clear</button>}
      </div>}
      {entries.length === 0
        ? <div className="empty"><UiIcon name="search" /><p>No rooms match “{filterText}”.</p></div>
        : <>
          <ul className="rl-list" aria-label="Open rooms">{open.map((entry) => <Row key={entry.room.id} entry={entry} today={today} offline={offline} openJoin={openJoin} />)}</ul>
          {archived.length > 0 && <details className="rl-group"><summary><UiIcon name="chevron-right" small />Archived rooms · {archived.length}</summary>
            <ul className="rl-list" aria-label="Archived rooms">{archived.map((entry) => <Row key={entry.room.id} entry={entry} today={today} offline={offline} openJoin={openJoin} />)}</ul></details>}
          <div className="list-foot list-end">{needle === "" ? `End of list · ${countLabel}` : `${entries.length} of ${allEntries.length} ${allEntries.length === 1 ? "room" : "rooms"}`}</div>
        </>}
    </>;
  } else content = null;
  return <main className="page page-narrow rooms-page" id="main" tabIndex={-1}>
    <div className="page-head"><div><h1 className="page-title">Rooms</h1><p className="page-sub">{everyRoom
      ? "Every room on this server. Rooms marked \"not a member\" are read as administrator."
      : "Rooms of your account: where you joined, or where your agent sessions are or were."}</p></div>
      {all !== null && <div className="segmented" role="group" aria-label="Which rooms">
        <button type="button" aria-pressed={!all.shown} onClick={() => all.show(false)}>My rooms</button>
        <button type="button" aria-pressed={all.shown} onClick={() => all.show(true)}>All rooms</button></div>}</div>
    {notice}
    {offline && <div className="notice notice-warn" role="status"><UiIcon name="alert" /><div className="grow"><div className="notice-title">Offline</div>
      {rooms.readAt === null ? "The list may be out of date." : `The list below is from ${localClock(rooms.readAt)} and may be out of date.`}
      <div className="notice-actions"><button type="button" className="btn btn-sm" onClick={reconnect}><UiIcon name="refresh" />Reconnect</button></div></div></div>}
    {join}
    {serverError && <RoomsFailure error={rooms.error!} rowsFrom={rooms.readAt} now={now} retry={retry} />}
    <section className={offline ? "rooms-list is-stale" : "rooms-list"} aria-label="Rooms">{content}</section>
  </main>;
}
