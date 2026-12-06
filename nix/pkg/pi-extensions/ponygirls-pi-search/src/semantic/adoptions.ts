// The record of the manifests an index has adopted. It lives with the vectors: its table has their prefix, so it
// stays when the text half is emptied for other versions and goes when the vectors do.
import type { StatementSync } from 'node:sqlite';
import { text, type Row, type Store } from '../search-index.ts';

/** One adoption: the id of the manifest's space, the manifest's document, and the time by the clock given. */
export interface RecordedAdoption { readonly space: string; readonly manifest: string; readonly adoptedAt: number }

const TABLE = 'vector_adoption';
// Ids ascend with the adoptions: the last one adopted is the one of the highest id, whatever the clock said.
const SCHEMA = `CREATE TABLE IF NOT EXISTS ${TABLE}(id INTEGER PRIMARY KEY AUTOINCREMENT, space TEXT NOT NULL, manifest TEXT NOT NULL, adopted_at REAL NOT NULL) STRICT`;

function adoptionOf(row: Row): RecordedAdoption {
  const adoptedAt = row['adopted_at'];
  if (typeof adoptedAt !== 'number') throw new TypeError('the time of an adoption is not a number');
  return { space: text(row, 'space'), manifest: text(row, 'manifest'), adoptedAt };
}

const SELECT_LAST = `SELECT space, manifest, adopted_at FROM ${TABLE} ORDER BY id DESC LIMIT 1`;

/** The adoption that the index made last, read without writing: null before the first, and for an index that
 *  has no table of adoptions yet. */
export function lastAdoptionOf(store: Store): RecordedAdoption | null {
  return store.reading(() => {
    if (store.database.prepare("SELECT 1 FROM sqlite_schema WHERE type = 'table' AND name = ?").get(TABLE) === undefined) return null;
    const row = store.database.prepare(SELECT_LAST).get();
    return row === undefined ? null : adoptionOf(row);
  });
}

/** The adoptions of one index. An index made before there were adoptions gains their table here. */
export class Adoptions {
  private readonly store: Store;
  private readonly selectLast: StatementSync;
  private readonly insert: StatementSync;

  constructor(store: Store) {
    this.store = store;
    // Read first: opening must not wait for another connection's write transaction where the table is there.
    const held = store.reading(() => store.database.prepare("SELECT 1 FROM sqlite_schema WHERE type = 'table' AND name = ?").get(TABLE) !== undefined);
    if (!held) store.writing(() => store.database.exec(SCHEMA));
    this.selectLast = store.database.prepare(SELECT_LAST);
    this.insert = store.database.prepare(`INSERT INTO ${TABLE}(space, manifest, adopted_at) VALUES(?, ?, ?)`);
  }

  /** The adoption made last; null before the first. */
  last(): RecordedAdoption | null {
    return this.store.reading(() => {
      const row = this.selectLast.get();
      return row === undefined ? null : adoptionOf(row);
    });
  }

  /** Adopts the manifest of `space` at `at`, and answers the adoption that is the last one then. A manifest of the
   *  space adopted last is not adopted again: nothing is written, and that adoption is the answer. */
  adopt(space: string, manifest: string, at: number): RecordedAdoption {
    return this.store.writing(() => {
      const last = this.last();
      if (last !== null && last.space === space) return last;
      this.insert.run(space, manifest, at);
      return { space, manifest, adoptedAt: at };
    });
  }
}
