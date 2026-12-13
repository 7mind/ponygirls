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

  def messageRow(c: PostgresFrozenTransferArchive.UnitRead, id: RevisionId, position: Int): Query = {
    import PostgresFrozenTransferArchive.{LegacyPositions, RevisionWhere, revArgs}
    // Like snapshot extraction, charge the actual expanded JSONB, not an upper bound on TOAST expansion.
    Query(s"SELECT value #> '{}'::text[] FROM ONLY ${c.table(LegacyPositions)} WHERE $RevisionWhere AND position=?",
      revArgs(id) :+ position)
  }

  /** The source produces one exact revision's array; projected is restricted to that revision and keyed by
    * position. No value crosses JDBC. A point lookup per ordinal and a separately capped reverse count
    * prove inclusion in both directions. MATERIALIZED prevents a containing-snapshot extraction per ordinal.
    */
  private[chronicle] def census(source: Query, projected: Query): Query = {
    val length = "CASE WHEN pg_catalog.jsonb_typeof(a.messages)='array' THEN pg_catalog.jsonb_array_length(a.messages) END"
    val maxDepth = PostgresTransferFrozenBudget.MaxDepth
    val beyondRenderer = s"strict $$.**{${maxDepth + 1}}"
    val numbers = s"strict $$.**{0 to $maxDepth} ? (@.type() == \"number\")"
    // The function scan may pack small elements into short varlena headers. Measure both values expanded.
    val emptyPath = "#> '{}'::text[]"
    // Equal JSONB trees print identically except for numeric display scales. Walk matching numeric slots
    // in native JSONB order without formatting them: rendering their text here could allocate precisely
    // the giant decimal representations the renderer refuses. Deeper values also keep the old path.
    // An element the renderer refuses on size is never walked, here or below: its revision keeps the snapshot
    // path, where the renderer's own admission ends the transfer. The guard reads the expanded size that the
    // equality test already measures, with the renderer's own bound and its four-byte header charge.
    // CASE orders the guard before the walks; the planner may reorder the operands of AND.
    val sameText = s"""CASE WHEN pg_catalog.pg_column_size(e.value $emptyPath) + ${java.lang.Integer.BYTES} <= ${PostgresTransferDatumRenderer.NativeCap}
      THEN NOT pg_catalog.jsonb_path_exists(e.value,'$beyondRenderer') AND NOT EXISTS (
      SELECT FROM ROWS FROM (pg_catalog.jsonb_path_query(e.value,'$numbers'),
        pg_catalog.jsonb_path_query(m.value,'$numbers')) AS pair(snapshot_number,row_number)
      WHERE pg_catalog.scale(pair.snapshot_number::numeric) IS DISTINCT FROM pg_catalog.scale(pair.row_number::numeric)) ELSE false END"""
    Query(s"""WITH legacy_array(messages) AS MATERIALIZED (${source.sql})
      SELECT ($length) AS expected, compared.present, compared.equivalent,
        (SELECT count(*) FROM (SELECT p.position FROM (${projected.sql}) p ORDER BY p.position
          LIMIT coalesce(($length)::bigint+1,0)) AS bounded) AS native
      FROM legacy_array a CROSS JOIN LATERAL (
        SELECT count(m.position) AS present, count(*) FILTER (WHERE CASE WHEN m.position IS NOT NULL
          AND (e.value -> 'id') IS NOT DISTINCT FROM pg_catalog.to_jsonb(m.message_id)
          AND m.message_id IS NOT NULL AND e.value IS NOT DISTINCT FROM m.value
          AND pg_catalog.pg_column_size(e.value $emptyPath)=pg_catalog.pg_column_size(m.value $emptyPath)
          THEN $sameText ELSE false END) AS equivalent
        FROM pg_catalog.jsonb_array_elements(CASE WHEN ($length) IS NULL THEN '[]'::jsonb ELSE a.messages END)
          WITH ORDINALITY AS e(value, ordinal)
        LEFT JOIN LATERAL (SELECT p.position,p.message_id,p.value $emptyPath AS value FROM (${projected.sql}) p
          WHERE p.position=(e.ordinal-1)::integer LIMIT 1) m ON true
      ) compared""", source.args ++ projected.args ++ projected.args)
  }

  def projectionQuery(c: PostgresFrozenTransferArchive.UnitRead, id: RevisionId): Query = {
    import PostgresFrozenTransferArchive.{LegacyPositions, Revisions, RevisionWhere, revArgs}
    val args = revArgs(id)
    census(Query(s"SELECT snapshot -> 'messages' FROM ONLY ${c.table(Revisions)} WHERE $RevisionWhere AND epoch IS NULL", args),
      Query(s"SELECT position,message_id,value FROM ONLY ${c.table(LegacyPositions)} WHERE $RevisionWhere", args))
  }

  final case class Projection(end: Int, renderEquivalent: Boolean)
  def projection(c: PostgresFrozenTransferArchive.UnitRead, q: Query): Projection = c.must(q) { r =>
    val expected = r.getInt(1)
    c.need(!r.wasNull() && expected >= 0)
    c.need(r.getLong(2) == expected && r.getLong(4) == expected, Refusal.InvalidDensity)
    Projection(expected, r.getLong(3) == expected)
  }

  // Use the native tuple lower bound and take the prefix before probing any parent revision.
  def positions(c: PostgresFrozenTransferArchive.UnitRead, after: Option[(RevisionId, Int)], limit: Int): Query = {
    import PostgresFrozenTransferArchive.{LegacyPositions, revArgs}
    val where = after.fold("")(_ => "WHERE (session_id,revision,position)>(?,?,?)")
    Query(s"""SELECT session_id,revision,position FROM ONLY ${c.table(LegacyPositions)} $where
      ORDER BY session_id,revision,position LIMIT ?""", after.toVector.flatMap((id,n) => revArgs(id) :+ n) :+ limit)
  }

  def projectionParents(c: PostgresFrozenTransferArchive.UnitRead, ids: Vector[RevisionId]): Query = {
    import PostgresFrozenTransferArchive.{Revisions, revArgs}
    val points = ids.map(_ => "(?::uuid,?::integer)").mkString(",")
    Query(s"""SELECT r.session_id,r.revision,r.epoch
      FROM (VALUES $points) AS w(session_id,revision)
      LEFT JOIN LATERAL (SELECT session_id,revision,epoch FROM ONLY ${c.table(Revisions)}
        WHERE session_id=w.session_id AND revision=w.revision LIMIT 2) r ON true""", ids.flatMap(revArgs))
  }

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
