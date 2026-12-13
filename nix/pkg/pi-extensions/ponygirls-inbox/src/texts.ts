/** Texts the model reads about an item; the pane has its own. */
import { TOOL_NAME } from "./delivery.ts";
import { awaitsMarker, blockerOf, currentActivity, isOpen, type InboxItem } from "./store.ts";

export const ACTIVITY_PAGE_SIZE = 5;

const origin = (item: InboxItem, sessionId: string): string => (item.sessionId === sessionId ? "current session" : "other session");

/** What an item is listed by: a question's question, an operator action's request, the question an answer answers. */
export function title(item: InboxItem): string {
  return item.kind === "action" ? item.request : item.question;
}

export function summary(item: InboxItem, sessionId: string): string {
  return `${item.id} [${item.status}] ${title(item)}\nOrigin: ${origin(item, sessionId)}`;
}

function recentActivity(item: InboxItem): string[] {
  const present = item.activity.slice(-ACTIVITY_PAGE_SIZE);
  const latestBlock = present.findLast((entry) => entry.kind === "block");
  const blocker = blockerOf(item);
  const lines = present.map((entry) => entry.kind === "unblock" ? "Blocker cleared."
    : `${entry.kind === "comment" ? "User follow-up" : entry === latestBlock && blocker !== null ? "Current blocker" : "Earlier blocker"}:\n${entry.comment}`);
  if (blocker !== null && latestBlock === undefined) lines.unshift(`Current blocker:\n${blocker}`);
  if (item.activity.length > present.length) lines.push(`Earlier activity is available with ${TOOL_NAME} get.`);
  return lines;
}

/** The message the requesting session receives when its item changes. */
export function notice(item: InboxItem, sessionId: string): string {
  const activity = recentActivity(item);
  if (item.kind === "answer") {
    return [
      `Inbox answer follow-up\nProject: ${item.project}\nID: ${item.id}\nOrigin: ${origin(item, sessionId)}`,
      `Original question:\n${item.question}`, ...activity,
      `Use ${TOOL_NAME} get ${item.id} for the original answer and context. This follow-up is already recorded. If it asks a further question, use ${TOOL_NAME} respond without an id for its answer; do not overwrite the original entry.`,
    ].join("\n\n");
  }
  const head = `${item.kind === "question" ? "Decision update" : "Operator action update"}\nProject: ${item.project}\nID: ${item.id}\nRevision: ${item.revision}\nStatus: ${item.status}\nOrigin: ${origin(item, sessionId)}`;
  const subject = item.kind === "question" ? `Question:\n${item.question}` : `Requested action:\n${item.request}`;
  const update = currentActivity(item);
  if (update !== undefined) {
    const outcome = update.kind === "block" ? "The user marked this item blocked. It remains open."
      : update.kind === "unblock" ? "The user cleared the blocker. The item is pending."
      : `The user added a follow-up. The item is still ${item.status}.`;
    const next = isOpen(item.status) ? "Continue only independent work." : `Use ${TOOL_NAME} get ${item.id} for the existing outcome.`;
    return [head, subject, outcome, ...activity,
      `This update is not an answer, approval, or a completion report. ${next}`].join("\n\n");
  }
  const discussion = activity.length === 0 ? [] : ["Recent discussion (not a resolution):", ...activity];
  if (item.kind === "question") {
    return [
      head, subject, ...discussion,
      item.status === "answered" ? `User answer:\n${item.answer}` : item.status === "dismissed"
        ? "This question was dismissed without an answer. This is not approval."
        : "The user reopened this question. Any previous answer has been withdrawn; it is pending again.",
      "Apply this only to the question's scope. Do not treat an answer as broader authorization.",
    ].join("\n\n");
  }
  const note = item.note === null ? [] : [`User's note:\n${item.note}`];
  const outcome = item.closedOnMarker
    ? [`The inbox closed this request itself: its completion marker appeared (${item.marker}). The user did not report completion.`,
      "The marker says that the action ended, not that it succeeded. Read its result before relying on it. An attempt that failed or was cancelled is over: another one needs a new request. This gives no broader authorization."]
    : item.status === "done"
    ? ["The user reports this action as done.", ...note, "Check the result where it can be observed before relying on it. A report on this action gives no broader authorization."]
    : item.status === "dismissed"
      ? ["The user dismissed this request: the action was not performed.", ...note, "This is not approval to perform the action or to reach its effect another way."]
      : ["The user reopened this request. Any previous report has been withdrawn; the action is pending again."];
  return [head, subject, ...discussion, ...outcome].join("\n\n");
}

/** Replaces a notice whose revision is no longer the item's current one. */
export function superseded(item: InboxItem, historicalRevision: unknown): string {
  if (item.kind === "answer") return `Inbox answer ${item.id}: follow-up at revision ${String(historicalRevision)} is superseded. Use ${TOOL_NAME} get ${item.id} for the latest discussion.`;
  const [name, response] = item.kind === "question" ? ["Decision", "answer"] : ["Operator action", "report"];
  const consequence = item.status === "blocked" ? "This item is open and blocked; the historical update is not approval."
    : item.status === "pending" ? currentActivity(item) === undefined ? `Any previous ${response} has been withdrawn; it is pending again.`
      : "This item is still open; the historical update is not approval."
    : `Do not act on the historical ${response}.`;
  return `${name} ${item.id}: historical revision ${String(historicalRevision)} is superseded. Current status: ${item.status} (revision ${item.revision}). ${consequence} Use ${TOOL_NAME} get for current details.`;
}

export const UNVERIFIED = `Inbox verification is unavailable. Historical answers and reports in this notification are not current evidence. Do not act on them until ${TOOL_NAME} get succeeds.`;

/** `chatShowsCall`: the user's interface shows a respond call with its answer (the terminal interface does). */
export function created(item: InboxItem, chatShowsCall: boolean): string {
  if (item.kind === "answer") {
    return chatShowsCall
      ? `${item.id} saved (${item.status}). The user reads the answer in the inbox, and the chat shows this call with it: do not repeat the answer in your reply; name ${item.id} instead.`
      : `${item.id} saved (${item.status}). This interface does not show the call to the user: give the answer in your reply as well.`;
  }
  return item.kind === "question"
    ? `${item.id} created (${item.status}). The user can answer via /inbox or chat; record explicit chat responses with answer/dismiss. Continue independent work; this is not an answer or approval.`
    : !awaitsMarker(item)
      ? `${item.id} created (${item.status}). The user can report it done via /inbox or chat; record explicit chat reports with done/dismiss. Continue independent work; a pending action is neither performed nor approved.`
      : `${item.id} created (${item.status}). When ${item.marker} appears, the inbox closes it and resumes this session: arm no other watcher for it and do not close it yourself. The user can also report it via /inbox or chat; record explicit chat reports with done/dismiss. Continue independent work; a pending action is neither performed nor approved.`;
}
