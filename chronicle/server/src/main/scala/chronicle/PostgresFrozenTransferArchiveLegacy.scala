package chronicle

import chronicle.storage.transfer.*
import chronicle.storage.transfer.Manifest.*
import PostgresFrozenTransferRead.{Query, requireRead}
import PostgresTransferFence.ReadSession

/** Legacy JSONB is a containing value, not one semantic message. PostgreSQL's entire snapshot is detoasted
  * on each invocation, but only the selected container is copied by #> and only the selected string by #>>.
  * see PostgreSQL jsonfuncs.c: get_jsonb_path_all/jsonb_get_element; jsonb_util.c: JsonbValueToJsonb;
  * utils/jsonb.h: JENTRY_OFFLENMASK, utils/memutils.h: MaxAllocSize. These are native structural bounds,
  * not archive admission caps. No snapshot or raw file crosses JDBC or survives this checked unit.
  */
private[chronicle] object PostgresFrozenTransferArchiveLegacy {
  val Relation = "ch_revisions"
  private def select(s: ReadSession, id: RevisionId, expr: String, args: Sql.Param*): Query =
    Query(s"SELECT $expr FROM ONLY ${s.table(Relation)} WHERE session_id=? AND revision=?", args ++ Seq(id.session, id.revision))

  def message(s: ReadSession, id: RevisionId, position: Int): Query =
    select(s, id, "snapshot #> ARRAY['messages', ?::text]", position)

  def envelope(s: ReadSession, id: RevisionId): Query =
    select(s, id, "CASE WHEN epoch IS NULL THEN snapshot - ARRAY['messages', 'files'] ELSE envelope END")

  def count(s: ReadSession, id: RevisionId, files: Boolean): Query = {
    val path = if (files) "strict $.files.size()" else "strict $.messages.size()"
    select(s, id, s"(pg_catalog.jsonb_path_query_first(snapshot,'$path') #>> '{}')::integer")
  }

  final case class FileMetadata(size: Query, payload: Query)
  def fileMetadata(s: ReadSession, id: RevisionId, ordinal: Int): FileMetadata = {
    import PostgresFrozenTransferRead.{accountFieldBytes, charge}
    requireRead(ordinal >= 0, Refusal.InvalidRecord, Kind.RevisionFile)
    val path = s"snapshot #>> ARRAY['files', '$ordinal', 'path']"
    val hash = s"snapshot #>> ARRAY['files', '$ordinal', 'sha256']"
    val length = s"pg_catalog.octet_length(snapshot #>> ARRAY['files', '$ordinal', 'content'])"
    FileMetadata(select(s, id, charge(accountFieldBytes(path), accountFieldBytes(hash))), select(s, id, s"$path,$hash,$length"))
  }

  def raw(s: ReadSession, id: RevisionId, file: Int, from: Long, length: Int): Query = {
    requireRead(file >= 0 && from >= 0 && length > 0 && length <= BlockBytes && from <= Int.MaxValue.toLong - length,
      Refusal.InvalidBytes, Kind.FileBlock)
    select(s, id, "pg_catalog.substring(pg_catalog.convert_to(snapshot #>> ARRAY['files', ?::text, 'content'], 'UTF8'), ?, ?)",
      file, (from + 1).toInt, length)
  }

  def window(s: ReadSession, id: RevisionId, file: Int, from: Long, length: Int): Bytes = {
    val q = raw(s, id, file, from, length)
    val result = Sql.one(s.connection, q.sql, q.args*)(r => Option(r.getBytes(1))).flatten
    requireRead(result.exists(_.length == length), Refusal.InvalidBytes, Kind.FileBlock)
    result.get.toVector
  }
}
