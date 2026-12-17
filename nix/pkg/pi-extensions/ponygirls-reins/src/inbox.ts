import { createHash } from "node:crypto";
import { Activity } from "@ponygirls/reins-api/reins/api/Activity.js";
import { Change_Answer, Change_Dismiss, Change_Done, Change_FollowUp } from "@ponygirls/reins-api/reins/api/Change.js";
import { Command_ListInbox, Command_ReadItem, type Command_UpdateItem } from "@ponygirls/reins-api/reins/api/Command.js";
import { Content_Answer, Content_OperatorAction, Content_Question } from "@ponygirls/reins-api/reins/api/Content.js";
import { Failure } from "@ponygirls/reins-api/reins/api/Failure.js";
import { Item } from "@ponygirls/reins-api/reins/api/Item.js";
import { ItemStatus } from "@ponygirls/reins-api/reins/api/ItemStatus.js";
import { type Result, Result_Detail, Result_Page, Result_Refused, Result_Saved } from "@ponygirls/reins-api/reins/api/Result.js";
import { Summary } from "@ponygirls/reins-api/reins/api/Summary.js";
import { blockerOf, InboxStoreError, isWaiting, type InboxItem, type InboxStore } from "../../ponygirls-inbox/src/store.ts";
import { abbreviated, MAX_I32 } from "./protocol.ts";

const ITEMS_PER_PAGE = 25;
const ACTIVITY_PER_PAGE = 5;
const TITLE_LENGTH = 256;
const STATUS: Readonly<Record<InboxItem["status"], ItemStatus>> = {
  pending: ItemStatus.Pending, blocked: ItemStatus.Blocked, answered: ItemStatus.Answered, done: ItemStatus.Done,
  dismissed: ItemStatus.Dismissed, asked: ItemStatus.Asked, unread: ItemStatus.Unread, viewed: ItemStatus.Viewed,
};

function title(item: InboxItem): string {
  return item.kind === "action" ? item.request : item.question;
}

function summary(item: InboxItem): Summary {
  if (item.revision > MAX_I32) throw new Error("Inbox revision exceeds the wire range");
  return new Summary(item.id, item.revision, STATUS[item.status], abbreviated(title(item), TITLE_LENGTH), item.updatedAt, item.sessionId, item.createdAt);
}

function detail(item: InboxItem, offset: number): Item {
  const content = item.kind === "question"
    ? new Content_Question(item.options, item.recommended, item.recommendation, item.answer ?? undefined)
    : item.kind === "action"
      ? new Content_OperatorAction(item.instructions, item.note ?? undefined)
      : new Content_Answer(item.answer ?? undefined);
  const end = Math.max(0, item.activity.length - offset);
  const start = Math.max(0, end - ACTIVITY_PER_PAGE);
  const activity = item.activity.slice(start, end).map(event =>
    new Activity(event.kind, event.kind === "unblock" ? "" : event.comment, event.at));
  return new Item(summary(item), title(item), item.context, blockerOf(item) ?? undefined, content, activity,
    start === 0 ? undefined : item.activity.length - start);
}

type InboxCommand = Command_ListInbox | Command_ReadItem | Command_UpdateItem;

/** The one project bound at startup is the only address a Dispatch can use. */
export class ProjectInbox {
  private readonly store: InboxStore;
  private readonly project: string;
  private generation: string | null = null;
  private version = "";

  constructor(store: InboxStore, project: string) {
    this.store = store;
    this.project = project;
  }

  private list(): InboxItem[] {
    const generation = this.store.generation();
    const items = this.store.list(this.project);
    // generation covers every project in the database, and must never cross the wire.
    this.version = createHash("sha256").update(JSON.stringify(items.map(item => [item.id, item.revision]))).digest("hex");
    this.generation = generation;
    return items;
  }

  inboxVersion(): string {
    if (this.store.generation() !== this.generation) this.list();
    return this.version;
  }

  execute(command: InboxCommand): Result {
    try {
      if (command instanceof Command_ListInbox) {
        const { offset, pendingOnly } = command;
        const items = pendingOnly ? this.list().filter(isWaiting) : this.list().reverse();
        const page = items.slice(offset, offset + ITEMS_PER_PAGE).map(summary);
        const next = offset + page.length;
        return new Result_Page(page, next < items.length ? next : undefined);
      }
      if (command instanceof Command_ReadItem) return new Result_Detail(detail(this.store.get(this.project, command.id), command.activityOffset));
      const { id, revision, change } = command;
      const saved = change instanceof Change_FollowUp
        ? this.store.discuss(this.project, id, revision, { kind: "comment", comment: change.text })
        : this.store.resolve(this.project, id, revision,
          change instanceof Change_Answer ? { status: "answered", answer: change.text } :
          change instanceof Change_Done ? { status: "done", note: change.note ?? null } :
          change instanceof Change_Dismiss ? { status: "dismissed", note: change.note ?? null } :
          { status: "viewed" });
      return new Result_Saved(saved.id, saved.revision);
    } catch (error) {
      if (error instanceof InboxStoreError) {
        switch (error.code) {
          case "conflict": return new Result_Refused(Failure.Conflict);
          case "not_found": return new Result_Refused(Failure.NotFound);
          case "validation": return new Result_Refused(Failure.Invalid);
        }
      }
      return new Result_Refused(command instanceof Command_ReadItem || command instanceof Command_ListInbox ? Failure.Unavailable : Failure.Uncertain);
    }
  }

  close(): void { this.store.close(); }
}
