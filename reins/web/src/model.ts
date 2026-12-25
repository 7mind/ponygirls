export interface User {
  id: string;
  actor: string;
  displayName: string;
  login: string;
}

/** `cwd`: the directory Pi runs in, as its host writes it, the user's home as `~`. `name`: the name the person gave
 * the session, or empty. `firstMessage`: the beginning of its first prompt on one line, or empty; what Pi itself lists
 * an unnamed session by. `started`: when the session was created. `since`: when it began to work, or came to rest. */
export interface Session {
  key: string;
  id: string;
  host: string;
  user: string;
  cwd: string;
  name: string;
  firstMessage: string;
  project: string;
  projectName: string;
  started: number | null;
  busy: boolean;
  since: number | null;
  inbox: boolean;
  prompts: boolean;
}

/** The server's bounds of a session's recent conversation, in entries and in UTF-16 units of text: the page holds
 * no more of a session than the server does. */
export const TAIL_ENTRIES = 200;
export const TAIL_SIZE = 256 * 1024;

/** One entry of a session's recent conversation. `key` tells entries apart for as long as their session is
 * watched; `label` is the tool of a call or of its output, or the sort of a note. */
export interface Entry {
  key: number;
  at: number | null;
  kind: 'user' | 'assistant' | 'thinking' | 'call' | 'output' | 'note';
  label: string;
  text: string;
  cut: boolean;
  failed: boolean;
}
/** The recent conversation of the one session being watched, oldest first. `entries` is `null` until the server
 * has said what it holds, and empty for a session that has sent it nothing. */
export interface Transcript {
  session: string;
  entries: Entry[] | null;
}

export interface Summary {
  key: string;
  project: string;
  projectName: string;
  host: string;
  id: string;
  kind: 'q' | 'oa' | 'a';
  status: 'pending' | 'blocked' | 'answered' | 'done' | 'dismissed' | 'asked' | 'unread' | 'viewed';
  session: string;
  rev: number;
  title: string;
  created: number;
  updated: number;
}

export interface Detail extends Summary {
  context: string;
  options: string[];
  /** Indices in `options`, zero-based. */
  recommended: number[];
  recommendation: string;
  instructions: string;
  answer: string | null;
  blocker: string | null;
  activity: { kind: string; text: string; at: number }[];
}

export type Problem = 'offline' | 'conflict' | 'invalid' | 'unavailable' | 'uncertain' | 'notfound' | 'busy';
export type Answer<T> = { ok: true; value: T } | { ok: false; error: Problem };
export type Change = 'answer' | 'done' | 'dismiss' | 'followup' | 'viewed';
export interface Snapshot {
  connection: 'connecting' | 'live' | 'lost' | 'signed-out' | 'incompatible';
  sessions: Session[];
  items: Summary[];
  loading: boolean;
  error: Problem | null;
  transcript: Transcript | null;
}
export type NetworkFailure = 'unreachable' | 'refused' | 'approval-pending' | 'magicdns-off' | 'https-off' | 'node-invalid' | 'timeout' | 'internal';
/** failure: why a failed enrollment failed, when the gateway said. detail: the tailnet's own words, with a refusal only. */
export interface Network { state: 'off' | 'connecting' | 'online' | 'failed'; url: string; failure: NetworkFailure | null; detail: string | null }
export type NetworkAction = 'status' | 'disconnect' | { authKey: string };

export interface Live {
  read(item: Summary): Promise<Answer<Detail>>;
  /** Sends one change of an item. When Pi has saved it, the snapshot lists the item so before the answer is here. */
  update(item: Summary, change: Change, text: string): Promise<Answer<{ rev: number }>>;
  prompt(session: Session, text: string): Promise<Answer<{ busy: boolean }>>;
  /** Gives the session a name, or with an empty one takes its name away. The answer holds the name Pi set. */
  rename(session: Session, name: string): Promise<Answer<{ name: string }>>;
  network(action: NetworkAction): Promise<Answer<Network>>;
  /** Names the one session whose recent conversation the snapshot should carry, or none. A session that has left
   * has none. */
  watch(session: Session | null): void;
  refresh(): void;
  close(): void;
}
