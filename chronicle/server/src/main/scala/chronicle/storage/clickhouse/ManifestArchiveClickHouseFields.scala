package chronicle.storage.clickhouse

import chronicle.*
import chronicle.ManifestArchiveInterfaces.{Page, QualifyingIds}
import chronicle.api.*
import java.net.URLEncoder
import java.nio.charset.StandardCharsets.UTF_8
import ponygirls.auth.IndexingPolicy
import ponygirls.clickhouse.{AnswerTooLarge, ClickHouseFailure, Columns, Parameter, ReadView, Record, RequestLimits, Row, SnapshotQuery, SnapshotTable}
import scala.concurrent.duration.FiniteDuration

/** Dark primitives only. The caller owns the borrowed view, its deadline, caller admission and any
  * fresh veto after it leaves the snapshot. No retrieval or piece payload is accessed here. */
private[clickhouse] final class ManifestArchiveClickHouseFields(view: ReadView, reader: String, page: Page,
    policy: IndexingPolicy, remaining: () => Option[FiniteDuration]) {
  import ChronicleKinds.*
  import ManifestArchiveClickHouseFieldSql.*
  import ManifestArchiveClickHouseFields.*

  private def select[A](q: SnapshotQuery)(decode: Record => A): Vector[A] = {
    admitRequest(q)
    try view.select(q.copy(text = q.text + Settings, within = remaining()))(decode)
    catch {
      case e: ClickHouseFailure if e.exception.exists(LimitCodes) => budget()
      case _: AnswerTooLarge => budget()
    }
  }
  private def one[A](q: SnapshotQuery)(decode: Record => A): A = select(q)(decode) match {
    case Vector(value) => value
    case _ => projection()
  }
  private lazy val access = {
    Check(Keys.fits(reader), "unauthorized", "reader disabled")
    val key = User.key(reader)
    val enabled = one(SnapshotQuery("SELECT countIf(JSONExtractBool(body,'enabled')) AS enabled FROM field_reader WHERE key={field_reader_key:String}",
      List(SnapshotTable("field_reader", User.name, key)), List("field_reader_key" -> Parameter.Text(key))))(_.whole("enabled"))
    Check(enabled == 1, "unauthorized", "reader disabled")
    val shared = select(SnapshotQuery("SELECT 1 AS found FROM reader_groups LIMIT 1",
      List(SnapshotTable("reader_groups", MemberOf.name, MemberOf.prefix(reader))), Nil))(_.whole("found")).nonEmpty
    val (kind, pref) = OwnerAccess.preference(reader)
    val preferences = select(SnapshotQuery("SELECT s1,s2,n1 FROM reader_pref", List(SnapshotTable("reader_pref", kind, pref)), Nil)) { record =>
      Row(kind, pref, "", Columns.empty.copy(s1 = record.text("s1"), s2 = record.text("s2"), n1 = record.whole("n1")))
    }
    OwnerAccess.Relation(reader, shared, OwnerAccess.indexing(preferences.headOption, policy), policy)
  }
  private def replyBytes: Long = view.maxAnswerBytes.min(ReplyBytes)
  private lazy val admitted = one(census(access, replyBytes)) { row =>
    val count = row.whole("n")
    if (count > HeadKeys || row.whole("bytes") > LogicalBytes) budget()
    val keys = row.texts("keys")
    val revisions = row.texts("revisions")
    val hint = row.whole("hints_fit") == 1L
    if (keys.size != revisions.size || keys.size != (if (hint) count.min(ExactPrefixes) else 0L)) projection()
    val points = if (count <= ExactPrefixes && keys.iterator.map(wireSize).sum <= PrefixBytes)
      keys.zip(revisions).map((k, v) => Head(k, v.toIntOption.filter(_ > 0).getOrElse(projection()))) else Vector.empty
    count -> points
  }
  private def corpus(needs: Needs): Corpus = {
    val (size, exact) = admitted
    val source = new Corpus(access, exact, needs)
    val (count, bytes, bad) = one(source.preflight)(r => (r.whole("n"), r.whole("bytes"), r.whole("bad")))
    if (count > HeadKeys || bytes > LogicalBytes) budget()
    if (count != size || bad != 0L) projection()
    source
  }
  private val query = page.query
  private def position: Option[ArchiveCursor] = page.cursor.map { p => p.anchor.fold(p) { saved =>
    val id = p.id.toString
    val point = SnapshotQuery("SELECT s1 AS owner, n1 AS revision FROM anchor_source WHERE NOT JSONExtractBool(body,'tombstone')",
      List(SnapshotTable("anchor_source", Src.name, id)), Nil)
    val head = select(point)(r => Head(SrcBy.key(r.text("owner"), p.id), Math.toIntExact(r.whole("revision"))))
      .headOption.filter(_.revision >= saved.revision).getOrElse(conflict())
    val key = select(anchor(access, head, saved.revision, query.sort)) { r =>
      Option.when(r.whole("present") == 1L)(TextFold.fold(r.text("value")))
    }.headOption.getOrElse(conflict())
    p.copy(last = RevisionSortAnchor.resolve(saved, key), anchor = None)
  }}

  def qualifyingIds(fields: ArchiveExpression): QualifyingIds = {
    val source = corpus(needs(fields, tags = false, job = false))
    val ids = select(source.ids(fields, replyBytes)) { r =>
      if (r.whole("admitted") == 0L) budget()
      Stored.id(SrcBy, r.text("chosen")).toString
    }
    if (ids.size > admitted._1 || ids.distinct.size != ids.size) projection()
    ids
  }

  def browse(): ArchiveResult = {
    ArchivePaging.page(query.limit)
    val tree = page.parsed.expression
    val cursor = { access; position }
    val source = corpus(needs(tree, query.sort == ArchiveSort.Tags, query.sort == ArchiveSort.Status))
    val candidates = select(source.page(tree, query, cursor, replyBytes)) { row =>
      if (row.whole("admitted") == 0L) budget()
      val next = Option.when(row.whole("later") == 1L)(Head(row.text("address"), Math.toIntExact(row.whole("revision"))))
      next -> row.whole("total")
    }
    val total = candidates.headOption.fold(0L)(_._2)
    val after = candidates.flatMap(_._1)
    val picked = after.take(query.limit)
    val rows = if (picked.isEmpty) Nil else hydrate(picked)
    val next = Option.when(after.size > picked.size) {
      val last = rows.last
      val key = ArchiveRows.key(query.sort, last).map(_.text)
      ArchivePaging.cursor(query, reader, key, last.head.id, last.head.revision)
    }
    ArchiveResult(rows, total, next, ArchiveTextScope.ExactLexical, None, false)
  }

  private def hydrate(picked: Vector[Head]): List[ArchiveRow] = {
    // Request size is checked before the statement. In particular a page cannot turn many long
    // owner keys into an unbounded IN list; no fallback sends the rest of the corpus over the wire.
    val source = new Corpus(access, picked, Needs(tags = true, job = true, publication = true))
    val (count, bytes, bad) = one(source.preflight)(r => (r.whole("n"), r.whole("bytes"), r.whole("bad")))
    if (bytes > LogicalBytes) budget()
    if (count != picked.size || bad != 0L) projection()
    val got = select(source.selected(replyBytes)) { r =>
      if (r.whole("admitted") == 0L) budget()
      if (r.whole("valid") == 0L) projection()
      val point = Head(r.text("head_key"), Math.toIntExact(r.whole("revision")))
      val id = point.id
      val owner = r.text("owner")
      val indexed = Option.when(r.whole("indexed") > 0L)(Math.toIntExact(r.whole("indexed")))
      val published = Option(r.text("generation")).filter(_.nonEmpty).map(g => ContentView(indexed.getOrElse(projection()), Some(Stored.id(Pub, g))))
      val metadata = Wire.decode(Metadata.codecJson, Wire.parse(r.text("shown_metadata")))
      val identity = Wire.decode(SourceIdentity.codecJson, Wire.parse(r.text("shown_source")))
      val completion = Completion.parse(r.text("completion")).getOrElse(projection())
      val info = SessionInfo(ContentView(point.revision, None), id, owner, point.revision, indexed, metadata, identity, completion, r.whole("redacted") == 1L)
      val job = Option.when(r.text("shown_job").nonEmpty) {
        val stored = JobRows.value(JobBy, r.text("shown_job"))
        if (stored.source != id || stored.revision != point.revision || stored.owner != owner) projection()
        (if (r.whole("parked") == 1L) stored.parked else stored).info
      }
      point -> ArchiveRow(info, published, None, Option(r.text("last_at")).filter(_.nonEmpty), Math.toIntExact(r.whole("messages")),
        r.texts("tags").toList, job, published.map(_ => PassageFormat.ContextAwareProblems))
    }.toMap
    if (got.keySet != picked.toSet) projection()
    picked.map(got).toList
  }
}

private[clickhouse] object ManifestArchiveClickHouseFields {
  val HeadKeys = 2048L
  private val LogicalBytes = 8L * 1024 * 1024
  private val ReplyBytes = 4L * 1024 * 1024
  private val ScanRows = 262144L
  private val ScanBytes = 128L * 1024 * 1024
  private val ScanMemory = 256L * 1024 * 1024
  private val PrefixBytes = 32768L
  private val LimitCodes = Set(158, 241, 307)
  // Control prefixes read whole granules and may see many versions of one live key. These physical
  // limits are independent of LIMIT and of the census of live keys. Never use break/partial modes.
  private val Settings = s" SETTINGS max_threads=1, max_rows_to_read=$ScanRows, max_bytes_to_read=$ScanBytes, " +
    s"max_memory_usage=$ScanMemory, read_overflow_mode='throw', join_use_nulls=0"

  private def budget(): Nothing = throw DomainError("read-budget", "Archive fields exceed the native read envelope")
  private def conflict(): Nothing = throw DomainError("conflict", "sort cursor anchor unavailable; restart query")
  private def projection(): Nothing = throw DomainError("projection", "inconsistent native Archive fields")
  private def wireSize(s: String): Long = URLEncoder.encode(s, UTF_8).length.toLong +
    3L * s.count(c => c == '\\' || c == '\n' || c == '\t' || c == '\r' || c == '\u0000')
  private def admitRequest(q: SnapshotQuery): Unit = {
    val limits = RequestLimits.server
    val fields = q.parameters.map(_._2 match {
      case Parameter.Text(value) => wireSize(value)
      case Parameter.Whole(value) => value.toString.length.toLong
    }) ++ q.tables.flatMap(t => (t.kind :: t.prefix :: t.also).map(wireSize))
    val reserveFields = 24
    val reserveLine = 2L * limits.valueBytes
    val nameOverhead = 96L
    if (fields.size + reserveFields > limits.fields || fields.exists(_ > limits.valueBytes) ||
      fields.iterator.map(_ + nameOverhead).sum + reserveLine > limits.lineBytes) budget()
  }
}
