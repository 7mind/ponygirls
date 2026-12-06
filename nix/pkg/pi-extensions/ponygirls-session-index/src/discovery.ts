import { readdirSync, statSync, type Dirent } from 'node:fs';
import { join } from 'node:path';
import type { Origin } from './setting.ts';

const SESSION_SUFFIX = '.jsonl';
const MAIN_TREE = 'sessions';
const SUBAGENT_TREE = 'subagents';
const NOT_THERE = 'ENOENT';
const NOT_A_DIRECTORY = 'ENOTDIR';

/** What `stat` says of a file. Device, inode and the times are kept as decimal text: they can exceed what a
 *  number holds exactly. */
export interface FileStatus { readonly device: string; readonly inode: string; readonly size: number; readonly modified: string; readonly changed: string }

/** A session file as it was found: for a subagent's, `governing` is the name of the directory its tree stands
 *  under, which is the id of the session that governed it. */
export interface FoundFile { readonly path: string; readonly origin: Origin; readonly governing: string | null; readonly status: FileStatus }

export function statusOf(stats: { dev: bigint; ino: bigint; size: bigint; mtimeNs: bigint; ctimeNs: bigint }): FileStatus {
  return { device: String(stats.dev), inode: String(stats.ino), size: Number(stats.size), modified: String(stats.mtimeNs), changed: String(stats.ctimeNs) };
}

function gone(error: unknown): boolean {
  const code = (error as NodeJS.ErrnoException).code;
  return code === NOT_THERE || code === NOT_A_DIRECTORY;
}
function entriesOf(directory: string): Dirent[] {
  try { return readdirSync(directory, { withFileTypes: true }); } catch (error) { if (gone(error)) return []; throw error; }
}
const directoriesOf = (directory: string): string[] => entriesOf(directory).filter((item) => item.isDirectory()).map((item) => item.name);

function* sessionFilesIn(directory: string, origin: Origin, governing: string | null): Generator<FoundFile> {
  for (const item of entriesOf(directory)) {
    if (!item.isFile() || !item.name.endsWith(SESSION_SUFFIX)) continue;
    const path = join(directory, item.name);
    let status: FileStatus;
    // A file may be removed between the listing and this look.
    try { status = statusOf(statSync(path, { bigint: true })); } catch (error) { if (gone(error)) continue; throw error; }
    yield { path, origin, governing, status };
  }
}

/** Every session file of the two trees of an agent directory: `sessions/<directory>/*.jsonl` and
 *  `subagents/<governing session id>/sessions/<agent>/*.jsonl`. Only names are read here, and each file's status. */
export function sessionFiles(agentDirectory: string): FoundFile[] {
  const found: FoundFile[] = [];
  const main = join(agentDirectory, MAIN_TREE);
  for (const directory of directoriesOf(main)) found.push(...sessionFilesIn(join(main, directory), 'main', null));
  const subagents = join(agentDirectory, SUBAGENT_TREE);
  for (const governing of directoriesOf(subagents)) {
    const sessions = join(subagents, governing, MAIN_TREE);
    for (const agent of directoriesOf(sessions)) found.push(...sessionFilesIn(join(sessions, agent), 'subagent', governing));
  }
  return found;
}
