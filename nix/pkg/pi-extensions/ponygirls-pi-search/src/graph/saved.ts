// The record of the saved graphs of an index: one row a space, which names the file that readers map and a writer
// resumes from. The table has the prefix of the vectors' tables, so it goes when the vectors do. A file is what
// the row says or it is not used: the row is written after the file is whole and on the disk, and the file's last
// bytes are its own name, which no other save has.
import type { StatementSync } from 'node:sqlite';
import { join } from 'node:path';
import { integer, text, type Row, type Store } from '../search-index.ts';
import type { AddonIndex } from './addon.ts';
import { TOKEN_FORM, type GraphFiles } from './files.ts';
import { GRAPH_CONNECTIVITY } from './settings.ts';

/** A saved graph as the store names it. `frontier`: the last vector id its graph took in, so every live vector
 *  that it does not hold has an id above it. `vectors`: the keys it holds. `bytes`: the size of its file. */
export interface SavedGraph { readonly generation: number; readonly frontier: number; readonly vectors: number; readonly bytes: number }
/** The row of a space: the saved graph, the version of its form, and the part of its file's name that is its own. */
export interface NamedGraph { readonly format: number; readonly token: string; readonly saved: SavedGraph }

/** Why the file that the store names is not used: the row is of another version of a saved graph; there is no
 *  such file; the file is shorter than the row says; or it is not the graph the row says (longer, not ending in
 *  its own name, not a graph of the addon, of other dimensions or another number of keys). */
export type UnusableGraphFile = 'another-format' | 'missing' | 'cut-short' | 'another-graph';

const TABLE = 'vector_graph';
// The space is the row of `vector_space`, which is given to no second space: a space dropped and held again is
// another one. No foreign key: an engine that does not know this table drops a space without it.
const SCHEMA = `CREATE TABLE IF NOT EXISTS ${TABLE}(
  space INTEGER PRIMARY KEY, format INTEGER NOT NULL, generation INTEGER NOT NULL, token TEXT NOT NULL,
  frontier INTEGER NOT NULL, keys INTEGER NOT NULL, bytes INTEGER NOT NULL) STRICT`;
const COLUMNS = 'format, generation, token, frontier, keys, bytes';
const FILE_PREFIX = 'graph-';
const FILE_SUFFIX = '.usearch';
const FILE_NAME = /^graph-[0-9]+-[0-9a-f-]{1,64}\.usearch$/u;
const UTF8 = 'utf8';

/** The name of the file of a saved graph in its directory. */
export function fileNameOf(generation: number, token: string): string {
  if (!TOKEN_FORM.test(token)) throw new Error('the token of a saved graph is not of the form of a token');
  return `${FILE_PREFIX}${generation}-${token}${FILE_SUFFIX}`;
}

/** What a saved graph's file ends with, after the graph as the addon writes it: its own name. The addon reads a
 *  graph from the start of a file and leaves what follows alone, so the file says of itself which save wrote it:
 *  a whole file of another space or another generation under this name does not end so. */
export function trailerOf(generation: number, token: string): Uint8Array {
  return Buffer.from(fileNameOf(generation, token), UTF8);
}

/** Whether a name in a directory is of the form of a saved graph's file. */
export function isGraphFileName(name: string): boolean {
  return FILE_NAME.test(name);
}

/** The graph of the file that `named` names in `directory`, mapped (`view`: it cannot be changed) or read into
 *  memory (`load`), where the file is what the row says; else why it is not. `empty`: a graph of the engine's
 *  settings to open the file with. */
export function openedFile(
  empty: () => AddonIndex, how: 'view' | 'load', files: GraphFiles, directory: string, named: NamedGraph, format: number, dimensions: number,
): AddonIndex | UnusableGraphFile {
  if (named.format !== format) return 'another-format';
  if (!TOKEN_FORM.test(named.token)) return 'another-graph';
  const path = join(directory, fileNameOf(named.saved.generation, named.token));
  const size = files.size(path);
  if (size === null) return 'missing';
  if (size < named.saved.bytes) return 'cut-short';
  if (size > named.saved.bytes) return 'another-graph';
  const expected = trailerOf(named.saved.generation, named.token);
  const trailer = files.tail(path, expected.length);
  if (trailer === null) return 'missing';
  if (!Buffer.from(trailer).equals(expected)) return 'another-graph';
  const graph = empty();
  try {
    if (how === 'view') graph.view(path); else graph.load(path);
  } catch {
    // The addon says of a file it cannot read only that it failed: a file that is gone by now was removed since.
    return files.size(path) === null ? 'missing' : 'another-graph';
  }
  // The file itself says its dimensions, its connectivity and its number of keys.
  const same = graph.dimensions() === dimensions && graph.connectivity() === GRAPH_CONNECTIVITY && graph.size() === named.saved.vectors;
  return same ? graph : 'another-graph';
}

function namedOf(row: Row): NamedGraph {
  return {
    format: integer(row, 'format'), token: text(row, 'token'),
    saved: { generation: integer(row, 'generation'), frontier: integer(row, 'frontier'), vectors: integer(row, 'keys'), bytes: integer(row, 'bytes') },
  };
}

/** The saved graphs of one index. Its statements are made when the table is there: a reader makes no table. */
export class SavedGraphs {
  private readonly store: Store;
  private readonly selectTable: StatementSync;
  private statements: { readonly select: StatementSync; readonly selectAll: StatementSync; readonly upsert: StatementSync; readonly deleteOrphans: StatementSync } | null = null;

  constructor(store: Store) {
    this.store = store;
    this.selectTable = store.database.prepare("SELECT 1 FROM sqlite_schema WHERE type = 'table' AND name = ?");
  }

  /** Makes the table where there is none: what a writer does when it is opened. */
  ensure(): void {
    if (this.prepared() === null) this.store.writing(() => this.store.database.exec(SCHEMA));
  }

  /** What the store names for the space of that row; null where it names nothing. */
  named(space: number): NamedGraph | null {
    return this.store.reading(() => {
      const statements = this.prepared();
      const row = statements === null ? undefined : statements.select.get(space);
      return row === undefined ? null : namedOf(row);
    });
  }

  /** The names of the files that the store names, of every space. */
  fileNames(): ReadonlySet<string> {
    return this.store.reading(() => {
      const statements = this.prepared();
      const rows = statements === null ? [] : statements.selectAll.all();
      return new Set(rows.map(namedOf).filter((named) => TOKEN_FORM.test(named.token)).map((named) => fileNameOf(named.saved.generation, named.token)));
    });
  }

  /** Names `graph` for the space, and forgets the rows of spaces that are gone. Inside a write transaction. */
  name(space: number, graph: NamedGraph): void {
    const statements = this.prepared();
    if (statements === null) throw new Error('the table of the saved graphs is gone');
    statements.upsert.run(space, graph.format, graph.saved.generation, graph.token, graph.saved.frontier, graph.saved.vectors, graph.saved.bytes);
    statements.deleteOrphans.run();
  }

  /** The statements, where the table is there now: it goes with the vectors when they are removed for other
   *  versions, and a writer that comes later makes it again. */
  private prepared(): typeof this.statements {
    const database = this.store.database;
    const held = this.store.reading(() => this.selectTable.get(TABLE) !== undefined);
    if (!held) this.statements = null;
    if (!held || this.statements !== null) return this.statements;
    this.statements = {
      select: database.prepare(`SELECT ${COLUMNS} FROM ${TABLE} WHERE space = ?`),
      selectAll: database.prepare(`SELECT ${COLUMNS} FROM ${TABLE}`),
      upsert: database.prepare(`INSERT INTO ${TABLE}(space, ${COLUMNS}) VALUES(?, ?, ?, ?, ?, ?, ?) ON CONFLICT(space) DO UPDATE SET
        format = excluded.format, generation = excluded.generation, token = excluded.token, frontier = excluded.frontier, keys = excluded.keys, bytes = excluded.bytes`),
      deleteOrphans: database.prepare(`DELETE FROM ${TABLE} WHERE space NOT IN (SELECT id FROM vector_space)`),
    };
    return this.statements;
  }
}
