export interface User {
  id: string;
  actor: string;
  displayName: string;
  login: string;
}

export interface Session {
  key: string;
  id: string;
  host: string;
  name: string;
  project: string;
  projectName: string;
  busy: boolean;
  busySince: number | null;
  inbox: boolean;
  prompts: boolean;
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
}
export type NetworkFailure = 'unreachable' | 'refused' | 'approval-pending' | 'magicdns-off' | 'https-off' | 'node-invalid' | 'timeout' | 'internal';
/** failure: why a failed enrollment failed, when the gateway said. detail: the tailnet's own words, with a refusal only. */
export interface Network { state: 'off' | 'connecting' | 'online' | 'failed'; url: string; failure: NetworkFailure | null; detail: string | null }
export type NetworkAction = 'status' | 'disconnect' | { authKey: string };

export interface Live {
  read(item: Summary): Promise<Answer<Detail>>;
  update(item: Summary, change: Change, text: string): Promise<Answer<{ rev: number }>>;
  prompt(session: Session, text: string): Promise<Answer<{ busy: boolean }>>;
  network(action: NetworkAction): Promise<Answer<Network>>;
  refresh(): void;
  close(): void;
}
