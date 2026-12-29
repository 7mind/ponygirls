import type { MouseEvent } from "react";
import { summaryKey, type Evidence, type FoundRecord, type Summary } from "./api";
import { cardRevision, evidencePlace, excerptParts, rowEvidenceLabel, shortScore } from "./find-state";
import { UiIcon } from "./Masthead";
import { itemHash } from "./router";

// One found record in the two presentations of a query: a row of the list and a card of Search.

const TYPE_ICONS: Readonly<Record<string, string>> = {
  fact: "layers", todo: "list", decision: "shield", note: "file", "skill-draft": "sparkle", "github-issue": "hash", "github-pr": "branch",
};
const TYPE_FAMILIES: Readonly<Record<string, string>> = { "skill-draft": "work", "github-issue": "upstream", "github-pr": "upstream" };
const DEFAULT_TYPE_ICON = "layers";
const VISIBLE_TAGS = 2;
const DATE_FORMAT: Intl.DateTimeFormatOptions = { month: "short", day: "numeric", hour: "2-digit", minute: "2-digit", hourCycle: "h23" };
const DAY_FORMAT: Intl.DateTimeFormatOptions = { month: "short", day: "numeric" };

function Tags({ tags }: { tags: readonly string[] }) {
  if (tags.length === 0) return <span className="none">—</span>;
  const sorted = [...tags].sort();
  // At most two chips then "+N"; one chip below 1100 px (the narrow counter replaces the wide one there).
  return <div className="tags">
    {sorted.slice(0, VISIBLE_TAGS).map((tag) => <span key={tag} className="chip" title={tag}>{tag}</span>)}
    {sorted.length > VISIBLE_TAGS && <span className="tags-more tags-more-wide" title={sorted.slice(VISIBLE_TAGS).join(", ")}>+{sorted.length - VISIBLE_TAGS}</span>}
    {sorted.length > 1 && <span className="tags-more tags-more-narrow" title={sorted.slice(1).join(", ")}>+{sorted.length - 1}</span>}
  </div>;
}

function Importance({ value }: { value: string }) {
  return value === "critical" ? <span className="status status-danger">critical</span> : <span className={`importance importance-${value}`}>{value}</span>;
}

function TypeIcon({ type }: { type: string }) {
  return <span className="rec-icon" data-family={TYPE_FAMILIES[type]}><UiIcon name={TYPE_ICONS[type] ?? DEFAULT_TYPE_ICON} /></span>;
}

/** What a record's status adds to its key: archived, or a status other than the usual one. */
function StatusChip({ status }: { status: string }) {
  if (status === "archived") return <span className="chip">archived</span>;
  return status === "actual" ? null : <span className="chip chip-outline">{status}</span>;
}

/** The excerpt of an evidence entry: plain text, its marked ranges as marks. */
function Excerpt({ entry }: { entry: Evidence }) {
  return <>{excerptParts(entry).map((part, index) => part.marked ? <mark key={index}>{part.text}</mark> : part.text)}</>;
}
/** The excerpt as one text: the tooltip of a line that may be cut. */
const excerptText = (entry: Evidence) => excerptParts(entry).map((part) => part.text).join("");

export function RecordRow({ record, onOpen }: { record: FoundRecord; onOpen: (key: string) => void }) {
  const item: Summary = record.summary;
  const key = summaryKey(item);
  const archived = item.status === "archived";
  const review = item.humanAttention === "required";
  const modified = new Date(item.modifiedAt);
  const match = record.evidence[0];
  // The whole row opens the record; its button is the keyboard path and keeps text selection usable.
  const open = (event: MouseEvent<HTMLTableRowElement>) => {
    if (event.target instanceof Element && event.target.closest("button, a") !== null) return;
    if (window.getSelection()?.isCollapsed === false) return;
    onOpen(key);
  };
  const openButton = (event: MouseEvent<HTMLButtonElement>) => {
    if (event.metaKey || event.ctrlKey || event.shiftKey || event.altKey) {
      window.open(itemHash(key, false), "_blank", "noopener,noreferrer");
      return;
    }
    onOpen(key);
  };
  const openAux = (event: MouseEvent<HTMLButtonElement>) => {
    if (event.button === 1) {
      event.preventDefault();
      window.open(itemHash(key, false), "_blank", "noopener,noreferrer");
    }
  };
  return <tr data-row-id={key} className={archived ? "is-archived" : undefined} onClick={open}>
    <td><div className="rec">
      <TypeIcon type={item.type} />
      <button type="button" className="rec-open" aria-label={key} onClick={openButton} onAuxClick={openAux}>
        <span className="cell-title" title={item.title}>{item.title}</span>
        <span className="cell-sub"><span className="rec-key" title={key}>{key}</span>
          <StatusChip status={item.status} />
          {review && <span className="chip chip-warn show-sm">Needs review</span>}</span>
        {match !== undefined && <span className="cell-sub rec-match"><span title={`${rowEvidenceLabel(match, item.revision)}: ${excerptText(match)}`}>
          {rowEvidenceLabel(match, item.revision)}: <Excerpt entry={match} /></span></span>}
      </button>
    </div></td>
    <td className="hide-sm"><span className="chip chip-outline" title={item.type}>{item.type}</span></td>
    <td className="hide-md" title={item.project}>{item.project}</td>
    <td className="hide-sm"><Tags tags={item.tags ?? []} /></td>
    <td className="hide-sm">{review && <span className="chip chip-warn">Needs review</span>}</td>
    <td className="hide-sm"><Importance value={item.importance} /></td>
    <td><time dateTime={item.modifiedAt} title={item.modifiedAt}>{modified.toLocaleString(undefined, DATE_FORMAT)}</time>
      <span className="cell-sub" title={item.modifiedBy}><span>by {item.modifiedBy}</span></span></td>
    <td className="col-num hide-md" title={String(item.revision)}>{item.revision}</td>
  </tr>;
}

function EvidenceLine({ entry, currentRevision }: { entry: Evidence; currentRevision: number }) {
  const place = evidencePlace(entry);
  const revision = cardRevision(entry, currentRevision);
  const source = `${place.field}${place.pointer === null ? "" : ` ${place.pointer}`}${revision === null ? "" : ` · ${revision}`}`;
  return <div className="hit-row-evidence" data-match={entry.kind.toLowerCase()}>
    <span className={entry.kind === "Meaning" ? "chip chip-accent" : "chip"}>{entry.kind}</span>
    <span className="hit-row-source" title={source}>{place.field}{place.pointer !== null && <> <code>{place.pointer}</code></>}{revision !== null && ` · ${revision}`}</span>
    <span className="hit-row-excerpt" title={excerptText(entry)}><Excerpt entry={entry} /></span>
  </div>;
}

export function RecordCard({ record, onOpen }: { record: FoundRecord; onOpen: (key: string) => void }) {
  const item = record.summary;
  const key = summaryKey(item);
  const tags = [...(item.tags ?? [])].sort();
  // The link opens the record in this tab through the in-app history (Back returns here); modified clicks keep the browser's behaviour.
  const open = (event: MouseEvent<HTMLAnchorElement>) => {
    if (event.button !== 0 || event.metaKey || event.ctrlKey || event.shiftKey || event.altKey) return;
    event.preventDefault();
    onOpen(key);
  };
  return <li className="hit-row" data-hit-key={key}>
    <div className="hit-row-head hit-row-head-record">
      <TypeIcon type={item.type} />
      <a className="hit-row-title" href={itemHash(key, false)} title={item.title} onClick={open}>{item.title === "" ? key : item.title}</a>
      {record.score !== undefined && <span className="hit-row-score" title={`score ${record.score}`}>score {shortScore(record.score)}</span>}
    </div>
    <div className="hit-row-facts">
      <span className="rec-key" title={key}>{key}</span>
      <span className="sep" title={`${item.type} · project ${item.project}`}>{item.type} · project {item.project}</span>
      <StatusChip status={item.status} />
      {item.humanAttention === "required" && <span className="chip chip-warn">Needs review</span>}
      {tags.slice(0, VISIBLE_TAGS).map((tag) => <span key={tag} className="chip" title={tag}>{tag}</span>)}
      {tags.length > VISIBLE_TAGS && <span className="tags-more" title={tags.slice(VISIBLE_TAGS).join(", ")}>+{tags.length - VISIBLE_TAGS}</span>}
      <span className="sep" title={`modified ${item.modifiedAt} by ${item.modifiedBy}`}>modified <time dateTime={item.modifiedAt}>{new Date(item.modifiedAt).toLocaleDateString(undefined, DAY_FORMAT)}</time> by {item.modifiedBy}</span>
    </div>
    {record.evidence.map((entry, index) => <EvidenceLine key={index} entry={entry} currentRevision={item.revision} />)}
    {record.evidence.length === 0 && record.description !== undefined && record.description.text !== "" &&
      <p className="hit-row-description" title={record.description.text}>{record.description.text}{record.description.cut && "…"}</p>}
  </li>;
}
