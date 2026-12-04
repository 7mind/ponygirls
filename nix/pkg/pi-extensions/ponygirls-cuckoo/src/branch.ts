import type { SessionEntry } from '@earendil-works/pi-coding-agent';
import { COMMENTS_TYPE, COMMENT_TYPE, savedComments, undeliveredComments, type SavedComment } from './comments.ts';
import { CurrentSetFold, type CurrentSet } from './current.ts';
import { QUESTIONS_TYPE } from './questions.ts';
import { REPORT_TYPE, checkpointRequestIds, checkpoints, closedCheckpoints, lastCheckpointTime, type Checkpoint } from './report.ts';
import { INQUIRY_TYPE, STATE_TYPE, stateOnBranch, type State } from './state.ts';

/** The part of pi's session manager the reader uses. */
export interface BranchSource {
  getSessionId(): string;
  getLeafEntry(): SessionEntry | undefined;
  getEntry(id: string): SessionEntry | undefined;
}

type Outcome<T> = { readonly failed: false; readonly value: T } | { readonly failed: true; readonly error: unknown };

function settled<T>(outcome: Outcome<T>): T {
  if (outcome.failed) throw outcome.error;
  return outcome.value;
}
function attempt<T>(derive: () => T): Outcome<T> {
  try { return { failed: false, value: derive() }; }
  catch (error) { return { failed: true, error }; }
}

/** What a model request answers: the inquiry, or a message of the conversation. */
function isInput(entry: SessionEntry): boolean {
  return entry.type === 'custom_message' ? entry.customType === INQUIRY_TYPE : entry.type === 'message' && entry.message.role !== 'system';
}

/**
 * What Cuckoo's folds hold after the entries of one branch, root first. Each fold reads its own records and passes
 * over the rest, so the folds that are cheap run unchanged over the records kept here; decoding the reports and
 * building the current set are continued entry by entry. A fold that failed keeps its failure: the entry that
 * caused it stays on every branch these entries are continued to. Nothing handed out is changed afterwards.
 */
class BranchRecords {
  private length = 0;
  private state: SessionEntry | undefined = undefined;
  private input: SessionEntry | undefined = undefined;
  private reports: readonly SessionEntry[] = [];
  private decoded: Outcome<readonly Checkpoint[]> = { failed: false, value: [] };
  private closed: ReadonlyMap<string, Checkpoint | null> = new Map();
  private comments: readonly SessionEntry[] = [];
  private undelivered: Outcome<readonly SavedComment[]> | null = null;
  private questions: readonly SessionEntry[] = [];
  private readonly fold = new CurrentSetFold();
  private set: Outcome<CurrentSet> | null = null;

  add(entry: SessionEntry): void {
    const position = this.length++;
    if (isInput(entry)) this.input = entry;
    if (this.set === null || !this.set.failed) {
      try { if (this.fold.add(entry, position)) this.set = null; }
      catch (error) { this.set = { failed: true, error }; }
    }
    if (entry.type === 'custom_message' && entry.customType === COMMENTS_TYPE) { this.comments = [...this.comments, entry]; this.undelivered = null; }
    if (entry.type !== 'custom') return;
    if (entry.customType === STATE_TYPE) this.state = entry;
    else if (entry.customType === QUESTIONS_TYPE) this.questions = [...this.questions, entry];
    else if (entry.customType === COMMENT_TYPE) { this.comments = [...this.comments, entry]; this.undelivered = null; }
    else if (entry.customType === REPORT_TYPE) {
      this.reports = [...this.reports, entry];
      if (!this.decoded.failed) {
        const earlier = this.decoded.value;
        this.decoded = attempt(() => [...earlier, ...checkpoints([entry])]);
      }
      const closed = closedCheckpoints([entry]);
      if (closed.size > 0) this.closed = new Map([...this.closed, ...closed]);
    }
  }

  stateOnBranch(): State | null { return stateOnBranch(this.state === undefined ? [] : [this.state]); }
  lastInput(): SessionEntry | undefined { return this.input; }
  checkpoints(): readonly Checkpoint[] { return settled(this.decoded); }
  closedCheckpoints(): ReadonlyMap<string, Checkpoint | null> { return this.closed; }
  checkpointRequestIds(): Set<string> { return checkpointRequestIds(this.reports); }
  lastCheckpointTime(): string | null { return lastCheckpointTime(this.reports); }
  currentSet(): CurrentSet {
    if (this.set === null) this.set = attempt(() => this.fold.set());
    return settled(this.set);
  }
  savedComments(): SavedComment[] { return savedComments(this.comments); }
  undeliveredComments(): readonly SavedComment[] {
    if (this.undelivered === null) { const comments = this.comments; this.undelivered = attempt(() => undeliveredComments(comments)); }
    return settled(this.undelivered);
  }
  questionRecords(): readonly SessionEntry[] { return this.questions; }
}

/**
 * Cuckoo's view of the branch that ends at the session's leaf, derived once per leaf.
 *
 * pi's `getBranch()` walks from the leaf to the root and builds a new array on every call, and every fold then reads
 * the whole branch; a long session holds tens of thousands of entries and Cuckoo reads its branch at every agent
 * event. The reader therefore keeps what the folds hold for the leaf it saw. The same leaf again costs one lookup.
 * Another leaf is walked towards the root only until the leaf seen before: when the walk meets it, the entries passed
 * are what the branch gained, and they continue the folds; when it does not (another branch, another session, a
 * journal read again), everything derived is discarded and the branch is folded from its root.
 *
 * This is exact without knowing how the leaf moved: an entry and its parent never change, a journal that is read
 * again holds new entry objects, and the leaf is compared as an object, so the entries above a known leaf are the
 * ones already folded. Each method returns or throws what the fold of the same name does over `getBranch()`.
 */
export class CuckooBranch {
  private source: BranchSource | null = null;
  private sessionId = '';
  private leaf: SessionEntry | undefined = undefined;
  private records = new BranchRecords();

  private at(source: BranchSource): BranchRecords {
    const sessionId = source.getSessionId();
    const leaf = source.getLeafEntry();
    const known = this.source === source && this.sessionId === sessionId;
    if (known && this.leaf === leaf) return this.records;
    const added: SessionEntry[] = [];
    let current = leaf;
    while (current !== undefined && !(known && current === this.leaf)) {
      added.push(current);
      // The walk of pi's getBranch: it ends at an entry without a parent, or with one the journal does not hold.
      current = current.parentId ? source.getEntry(current.parentId) : undefined;
    }
    const records = current === undefined ? new BranchRecords() : this.records;
    // Nothing is known until the folds hold every added entry.
    this.source = null;
    for (let index = added.length - 1; index >= 0; index--) records.add(added[index]);
    this.source = source; this.sessionId = sessionId; this.leaf = leaf; this.records = records;
    return records;
  }

  /** Drop what was derived; the next read folds the branch from its root. */
  forget(): void { this.source = null; this.sessionId = ''; this.leaf = undefined; this.records = new BranchRecords(); }

  stateOnBranch(source: BranchSource): State | null { return this.at(source).stateOnBranch(); }
  /** The last entry of the branch that a model request answers: the inquiry, or a message of the conversation. */
  lastInput(source: BranchSource): SessionEntry | undefined { return this.at(source).lastInput(); }
  checkpoints(source: BranchSource): readonly Checkpoint[] { return this.at(source).checkpoints(); }
  closedCheckpoints(source: BranchSource): ReadonlyMap<string, Checkpoint | null> { return this.at(source).closedCheckpoints(); }
  checkpointRequestIds(source: BranchSource): Set<string> { return this.at(source).checkpointRequestIds(); }
  lastCheckpointTime(source: BranchSource): string | null { return this.at(source).lastCheckpointTime(); }
  currentSet(source: BranchSource): CurrentSet { return this.at(source).currentSet(); }
  savedComments(source: BranchSource): SavedComment[] { return this.at(source).savedComments(); }
  undeliveredComments(source: BranchSource): readonly SavedComment[] { return this.at(source).undeliveredComments(); }
  /** The branch's records of the session's standing questions: all that `SessionQuestionStore` reads of a branch. */
  questionRecords(source: BranchSource): readonly SessionEntry[] { return this.at(source).questionRecords(); }
}
