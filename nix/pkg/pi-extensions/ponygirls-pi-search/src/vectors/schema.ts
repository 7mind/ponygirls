// The tables of the vectors, and what the text half of the store does to them. A vector names its document by key
// and digest and its chunk by start and length, not by the rows of the text tables: those are dropped when the
// text versions change, and the vectors, which are expensive to make, stay.

/** The version of the stored form of a vector: unit length, 2-byte floats, little-endian. */
export const VECTOR_FORM_VERSION = 1;

/** Every table of the vectors has this prefix, and no table of the text half has it: emptying the text half drops
 *  the tables without it. */
export const VECTOR_TABLE_PREFIX = 'vector';

/** The table that records, for a space, the file that caches its graph: the generation that names the file, the
 *  last vector id and the number of keys the file holds, its size in bytes, and what the graph was built under. Its
 *  name has the prefix of the vector tables, so it goes when they go. */
export const VECTOR_GRAPH_TABLE = 'vector_graph';
export const VECTOR_GRAPH_SCHEMA = `
  CREATE TABLE ${VECTOR_GRAPH_TABLE}(
    space INTEGER PRIMARY KEY REFERENCES vector_space(id), generation INTEGER NOT NULL, last_id INTEGER NOT NULL, keys INTEGER NOT NULL,
    bytes INTEGER NOT NULL, built TEXT NOT NULL) STRICT;
`;
/** A space dropped takes the record of its graph file with it. */
export const DELETE_GRAPH_RECORD_OF_SPACE = `DELETE FROM ${VECTOR_GRAPH_TABLE} WHERE space IN (SELECT id FROM vector_space WHERE name = ?)`;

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
  ${VECTOR_GRAPH_SCHEMA}
`;
/** The highest id a vector was ever given. SQLite forgets it when the table is dropped, so it is carried over. */
export const SELECT_HIGHEST_VECTOR_ID = "SELECT seq FROM sqlite_sequence WHERE name = 'vector'";
export const INSERT_HIGHEST_VECTOR_ID = "INSERT INTO sqlite_sequence(name, seq) VALUES('vector', ?)";
export const INSERT_VECTOR_VERSION = 'INSERT INTO vector_version(stored_form, chunk_rule) VALUES(?, ?)';
export const SELECT_VECTOR_VERSION = 'SELECT stored_form, chunk_rule FROM vector_version';

/** A document put under a key takes away the vectors made from another text of that key. */
export const DELETE_VECTORS_OF_OTHER_DIGESTS = 'DELETE FROM vector WHERE key = ? AND digest <> ?';
/** A document removed takes its vectors with it. */
export const DELETE_VECTORS_OF_KEY = 'DELETE FROM vector WHERE key = ?';

/** A vector `v` is live while the index has a document of its key with its digest and a chunk of its start and
 *  length. The joins are CROSS so that SQLite reads the vectors first, in the order the statement asks them in. */
export const LIVE_CHUNK = `
  CROSS JOIN document d ON d.key = v.key AND d.digest = v.digest
  CROSS JOIN chunk c ON c.document = d.id AND c.start = v.start AND c.length = v.length
`;
export const LIVE_VECTORS = `FROM vector v ${LIVE_CHUNK}`;
