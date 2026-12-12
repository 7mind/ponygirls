package chronicle

import cats.effect.IO
import chronicle.storage.transfer.*
import chronicle.storage.transfer.Manifest.*
import java.sql.{Connection, ResultSet}

/** Internal building blocks, not an ExportView. Each call finishes materializing under the fence's shared lock. */
private[chronicle] final class PostgresFrozenTransferRead(fence: PostgresTransferFence, frozen: Frozen) {
  import PostgresFrozenTransferRead.*

  val snapshot: Digest = ExportWitness.Source(frozen).snapshot
  def unit[A](read: PostgresTransferFence.ReadSession => A): IO[A] = fence.readFrozen(frozen)(read)

  def cursor(kind: Kind, after: Option[Cursor]): Option[Key] = after.map { c =>
    c.check(kind,snapshot)
    c.position match {
      case CursorPosition.Keyset(last) => last
      case _ => throw TransferFailure(Refusal.InvalidCursor,Some(kind))
    }
  }

  def result(kind: Kind, after: Option[Cursor], bounds: Bounds, records: Vector[Record], more: Boolean,
    candidates: Int, nativeBytes: Long): ReadPage = {
    var framed = 0L
    val prefix = records.takeWhile { record =>
      val length = encode(record).size.toLong
      val fits = length <= bounds.bytes-framed
      if (fits) framed += length
      fits
    }
    requireRead(prefix.nonEmpty || records.isEmpty,Refusal.Limit,kind)
    val next = Option.when(more || prefix.size < records.size) {
      Cursor(kind,snapshot,CursorPosition.Keyset(key(prefix.last)))
    }
    val page = Page(prefix,next)
    page.check(kind,after,snapshot,bounds)
    ReadPage(page,candidates,nativeBytes,framed)
  }
}

private[chronicle] object PostgresFrozenTransferRead {
  final case class ReadPage(page: Page, candidates: Int, nativeBytes: Long, frameBytes: Long)
  val NativeBytes: Long = Bounds.Production.bytes
  private val TupleCharge = 256L
  private val MaxToastExpansion = 256L // pglz and lz4 encode matches shorter than this ratio, including length bytes
  private val MaxStringEscape = 6L
  final case class Ordered(relation: String, columns: Vector[String]) {
    def orderBy: String = columns.mkString(",")
    def after: String = if (columns.size == 1) s"${columns.head}>?" else s"($orderBy)>(${columns.map(_ => "?").mkString(",")})"
  }

  def requireRead(ok: Boolean, code: Refusal, kind: Kind): Unit =
    if (!ok) throw TransferFailure(code,Some(kind))

  /** A bytewise sort on a locale index isn't an index seek. Check the effective collations AND that a ready B-tree
    * serves the leading key, before reading any row. Scope and schema are not inferred from search_path. */
  def requireOrders(s: PostgresTransferFence.ReadSession, orders: Vector[Ordered]): Unit = {
    orders.foreach(o => s.table(o.relation))
    val wants = orders.map(_ => "(?::text,?::text)").mkString(",")
    val args = orders.flatMap(o => Vector(o.relation,o.orderBy)) :+ s.schema
    val count = Sql.one(s.connection,s"""WITH want(rel,cols) AS (VALUES $wants)
      SELECT count(*) FROM want w
      JOIN pg_catalog.pg_class t ON t.relname=w.rel
      JOIN pg_catalog.pg_namespace n ON n.oid=t.relnamespace AND n.nspname=?
      JOIN pg_catalog.pg_database d ON d.datname=pg_catalog.current_database()
      CROSS JOIN LATERAL (
        SELECT array_agg(a.attnum ORDER BY k.pos) AS nums,array_agg(a.attcollation ORDER BY k.pos) AS colls,
          bool_and(a.attcollation=0 OR (coll.collisdeterministic AND (
            (coll.collprovider='d' AND cn.nspname='pg_catalog' AND (d.datlocprovider='c' AND lower(d.datcollate) IN ('c','posix','c.utf8','c.utf-8') OR
              d.datlocprovider='b' AND d.datlocale IN ('C','C.UTF-8','PG_UNICODE_FAST'))) OR
            (coll.collprovider='c' AND lower(coll.collcollate) IN ('c','posix','c.utf8','c.utf-8')) OR
            (coll.collprovider='b' AND coll.colllocale IN ('C','C.UTF-8','PG_UNICODE_FAST'))))) AS bytewise
        FROM pg_catalog.unnest(pg_catalog.string_to_array(w.cols,',')) WITH ORDINALITY AS k(name,pos)
        JOIN pg_catalog.pg_attribute a ON a.attrelid=t.oid AND a.attname=k.name AND a.attnum>0 AND NOT a.attisdropped
        LEFT JOIN pg_catalog.pg_collation coll ON coll.oid=a.attcollation
        LEFT JOIN pg_catalog.pg_namespace cn ON cn.oid=coll.collnamespace
      ) AS k
      WHERE k.bytewise AND cardinality(k.nums)=cardinality(pg_catalog.string_to_array(w.cols,','))
        AND pg_catalog.current_setting('server_encoding')='UTF8'
        AND NOT EXISTS (SELECT 1 FROM pg_catalog.pg_inherits WHERE inhparent=t.oid)
        AND EXISTS (SELECT 1 FROM pg_catalog.pg_index i JOIN pg_catalog.pg_class ix ON ix.oid=i.indexrelid
          JOIN pg_catalog.pg_am am ON am.oid=ix.relam
          WHERE i.indrelid=t.oid AND i.indisvalid AND i.indisready AND i.indisunique AND i.indpred IS NULL AND am.amname='btree'
            AND i.indnkeyatts=cardinality(k.nums)
            AND NOT EXISTS (SELECT 1 FROM pg_catalog.generate_subscripts(k.nums,1) p
              WHERE i.indkey[p-1]<>k.nums[p] OR i.indcollation[p-1]<>k.colls[p] OR i.indoption[p-1]<>0
                OR NOT EXISTS (SELECT 1 FROM pg_catalog.pg_opclass oc WHERE oc.oid=i.indclass[p-1] AND oc.opcdefault)))""",args*)(_.getInt(1))
    if (!count.contains(orders.size)) throw TransferFailure(Refusal.SourceLayout)
    // Keep an indexed range even for a table small enough that the cost model prefers a sort over a heap scan.
    Sql.exec(s.connection,"SET LOCAL enable_seqscan=off")
    Sql.exec(s.connection,"SET LOCAL enable_bitmapscan=off")
    Sql.exec(s.connection,"SET LOCAL enable_sort=off")
  }

  def textBytes(column: String): String = s"coalesce(pg_catalog.octet_length($column)::bigint,0)"
  def accountFieldBytes(column: String): String = s"${textBytes(column)}*$MaxStringEscape"
  // A value stored compressed is charged by its true expanded size when its STORED size is within
  // PackedProbeStoredCap: the size comes from a function applied to the column, so the server
  // detoasts it (at most (cap+4)*256 bytes) and no byte crosses to the JVM. Above the cap, and for a column
  // whose type has no such probe, the worst case stays: (stored+4)*256. The CASE guards the detoasting
  // expression itself (a CASE branch is evaluated only when taken). Every charge keeps the string allowance.
  private val PackedProbeStoredCap = 64L * 1024
  private def packed(column: String, expanded: Option[String]): String = {
    val stored = s"pg_catalog.pg_column_size($column)::bigint"
    val worst = s"($stored+4)*$MaxToastExpansion"
    val compressed = expanded.fold(worst)(exact => s"CASE WHEN $stored <= $PackedProbeStoredCap THEN $exact ELSE $worst END")
    s"""coalesce(CASE pg_catalog.pg_column_compression($column)
      WHEN 'pglz' THEN $compressed
      WHEN 'lz4' THEN $compressed
      ELSE $stored END,0)*$MaxStringEscape"""
  }
  def packedBytes(column: String): String = packed(column, None)
  // jsonb: an empty path returns the detoasted datum (a container as it is, a scalar rebuilt once).
  def packedJsonbBytes(column: String): String =
    packed(column, Some(s"pg_catalog.pg_column_size($column OPERATOR(pg_catalog.#>) '{}'::pg_catalog.text[])::bigint"))
  // tsvector: setweight with no lexeme selected copies the detoasted value unchanged.
  def packedWordsBytes(column: String): String =
    packed(column, Some(s"pg_catalog.pg_column_size(pg_catalog.setweight($column,'D'::pg_catalog.\"char\",'{}'::pg_catalog.text[]))::bigint"))
  def charge(cols: String*): String = (TupleCharge.toString +: cols).mkString("+")

  /** Native size probes return small scalars (and optionally the already-indexed account key), not decrypted or
    * rendered values. Sum a prefix before asking JDBC for any payload. A later oversized row is not skipped. */
  def admit[A](kind: Kind, candidates: List[(A, Long)], cap: Long): (List[A], Long) = {
    var admitted = 0L
    val prefix = candidates.takeWhile { (_, bytes) =>
      val fits = bytes >= 0 && bytes <= cap-admitted
      if (fits) admitted += bytes
      fits
    }
    requireRead(prefix.nonEmpty || candidates.isEmpty,Refusal.Limit,kind)
    (prefix.map(_._1),admitted)
  }

  final case class Query(sql: String, args: Seq[Sql.Param]) {
    override def toString: String = "FrozenReadQuery(<redacted>)"
  }

  final case class RowRange(order: Ordered, table: String, after: Option[Vector[Sql.Param]], charge: String, columns: String) {
    override def toString: String = "FrozenRowRange(<redacted>)"
    private def tail = s"FROM ONLY $table${after.fold("")(_ => s" WHERE ${order.after}")} ORDER BY ${order.orderBy} LIMIT ?"
    def sizeProbe(count: Int): Query = Query(s"SELECT $charge $tail",after.toVector.flatten :+ count)
    def payload(count: Int): Query = Query(s"SELECT $columns $tail",after.toVector.flatten :+ count)

    def candidates(c: Connection, count: Int): List[(Unit,Long)] = {
      val query = sizeProbe(count)
      Sql.rows(c,query.sql,query.args*)(r => (() -> r.getLong(1)))
    }

    def read(c: Connection, kind: Kind, count: Int)(decode: ResultSet => Record): (Vector[Record], Boolean, Int, Long) = {
      val sized = candidates(c,count)
      val (prefix,charged) = admit(kind,sized,NativeBytes)
      val loaded = if (prefix.isEmpty) Vector.empty else {
        val query = payload(prefix.size)
        Sql.rows(c,query.sql,query.args*)(decode).toVector
      }
      requireRead(loaded.size == prefix.size,Refusal.SourceChanged,kind)
      (loaded,prefix.size < sized.size || sized.size == count,sized.size,charged)
    }
  }
}
