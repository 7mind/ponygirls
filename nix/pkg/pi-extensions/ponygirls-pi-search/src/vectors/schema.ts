// The tables of the vectors, and what the text half of the store does to them. A vector names its document by key
// and digest and its chunk by start and length, not by the rows of the text tables: those are dropped when the
// text versions change, and the vectors, which are expensive to make, stay.

/** The version of the stored form of a vector: unit length, 2-byte floats, little-endian. */
export const VECTOR_FORM_VERSION = 1;

/** Every table of the vectors has this prefix, and no table of the text half has it: emptying the text half drops
 *  the tables without it. */
export const VECTOR_TABLE_PREFIX = 'vector';

// Ids are never used again (AUTOINCREMENT): a graph index built from them must not take a later vector for an
// earlier one. `chunk_start` finds the chunk a vector names without reading every chunk of its document.
export const VECTOR_SCHEMA = `
  CREATE TABLE vector_version(stored_form INTEGER NOT NULL, chunk_rule INTEGER NOT NULL) STRICT;
  CREATE TABLE vector_space(id INTEGER PRIMARY KEY AUTOINCREMENT, name TEXT NOT NULL UNIQUE, dimensions INTEGER NOT NULL) STRICT;
  CREATE TABLE vector(
    id INTEGER PRIMARY KEY AUTOINCREMENT, space INTEGER NOT NULL REFERENCES vector_space(id), key TEXT NOT NULL, digest TEXT NOT NULL,
    start INTEGER NOT NULL, length INTEGER NOT NULL, value BLOB NOT NULL, UNIQUE(space, key, start, length)) STRICT;
  CREATE INDEX vector_key ON vector(key);
  CREATE INDEX IF NOT EXISTS chunk_start ON chunk(document, start);
`;
/** The highest id a vector was ever given. SQLite forgets it when the table is dropped, so it is carried over. */
export const SELECT_HIGHEST_VECTOR_ID = "SELECT seq FROM sqlite_sequence WHERE name = 'vector'";
export const INSERT_HIGHEST_VECTOR_ID = "INSERT INTO sqlite_sequence(name, seq) VALUES('vector', ?)";
export const INSERT_VECTOR_VERSION = 'INSERT INTO vector_version(stored_form, chunk_rule) VALUES(?, ?)';
export const SELECT_VECTOR_VERSION = 'SELECT stored_form, chunk_rule FROM vector_version';

/** A document put under a key takes away the vectors made from another text of that key. */
export const DELETE_VECTORS_OF_OTHER_DIGESTS = 'DELETE FROM vector WHERE key = ? AND digest <> ?';
/** The vectors that were kept for a text that the index did not hold, and are live again now that it is put again.
 *  They are deleted and stored anew, in the order of their ids, so that each has a new id: an id is live once, and
 *  whoever read up to an id has missed nothing below it. */
export const SELECT_VECTORS_OF_DOCUMENT = 'SELECT space, start, length, value FROM vector WHERE key = ? AND digest = ? ORDER BY id';
export const DELETE_VECTORS_OF_DOCUMENT = 'DELETE FROM vector WHERE key = ? AND digest = ?';
export const INSERT_VECTOR = 'INSERT INTO vector(space, key, digest, start, length, value) VALUES(?, ?, ?, ?, ?, ?)';
/** A document removed takes its vectors with it. */
export const DELETE_VECTORS_OF_KEY = 'DELETE FROM vector WHERE key = ?';

/** A vector `v` is live while the index has a document of its key with its digest and a chunk of its start and
 *  length. The joins are CROSS so that SQLite reads the vectors first, in the order the statement asks them in. */
export const LIVE_CHUNK = `
  CROSS JOIN document d ON d.key = v.key AND d.digest = v.digest
  CROSS JOIN chunk c ON c.document = d.id AND c.start = v.start AND c.length = v.length
`;
export const LIVE_VECTORS = `FROM vector v ${LIVE_CHUNK}`;

/** The rows of the groups that a JSON array names. A name that is no group's names none. */
export const GROUPS_NAMED = 'SELECT g.id FROM document_group g WHERE g.name IN (SELECT value FROM json_each(?))';
/** The live vectors of a space under the groups named, found from the groups: the documents of each group, their
 *  chunks, and the vector of each chunk. It reads no vector of another group, where `LIVE_VECTORS` under a filter
 *  reads them all. */
export const LIVE_VECTORS_OF_GROUPS = `
  FROM document d
  CROSS JOIN chunk c ON c.document = d.id
  CROSS JOIN vector v ON v.space = ? AND v.key = d.key AND v.start = c.start AND v.length = c.length AND v.digest = d.digest
  WHERE d.document_group IN (${GROUPS_NAMED})
`;
