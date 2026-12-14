package chronicle.storage.clickhouse

import chronicle.*
import chronicle.ManifestArchiveInterfaces.*
import chronicle.api.*
import io.circe.Json
import java.math.{BigDecimal as Decimal}
import java.net.URLEncoder
import java.util.UUID
import java.nio.charset.StandardCharsets.UTF_8
import ponygirls.auth.IndexingPolicy
import ponygirls.retrieval.{MemberRef, RankedRef, ValueCorpus}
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
  private lazy val enabled = {
    Check(Keys.fits(reader), "unauthorized", "reader disabled")
    val key = User.key(reader)
    one(SnapshotQuery("SELECT countIf(JSONExtractBool(body,'enabled')) AS enabled FROM field_reader WHERE key={field_reader_key:String}",
      List(SnapshotTable("field_reader", User.name, key)), List("field_reader_key" -> Parameter.Text(key))))(_.whole("enabled")) == 1
  }
  // A disabled reader reads an empty universe on the table (cards refuse it: the joined unit says so before any read).
  private def empty: Boolean = page.surface == Surface.Table && !enabled
  private lazy val access = {
    Check(enabled, "unauthorized", "reader disabled")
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
  private def position(budget: ReadBudget): Option[ArchiveCursor] = page.cursor.map { p => p.anchor.fold(p) { saved =>
    val id = p.id.toString
    val point = SnapshotQuery("SELECT s1 AS owner, n1 AS revision FROM anchor_source WHERE NOT JSONExtractBool(body,'tombstone')",
      List(SnapshotTable("anchor_source", Src.name, id)), Nil)
    val head = select(point)(r => Head(SrcBy.key(r.text("owner"), p.id), Math.toIntExact(r.whole("revision"))))
      .headOption.filter(_.revision >= saved.revision).getOrElse(conflict())
    val read = anchor(access, head, saved.revision, query.sort)
    budget.admit(select(anchorCost(read))(_.whole("bytes")).headOption.getOrElse(conflict()))
    val key = select(read) { r =>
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

  def browse(): ArchiveResult = browse(ReadBudget.unrestricted)
  private def browse(admission: ReadBudget): ArchiveResult = {
    ArchivePaging.page(query.limit)
    val tree = page.parsed.expression
    val cursor = { access; position(admission) }
    val source = corpus(needs(tree, query.sort == ArchiveSort.Tags, query.sort == ArchiveSort.Status))
    val candidates = select(source.page(tree, query, cursor, replyBytes)) { row =>
      if (row.whole("admitted") == 0L) budget()
      val next = Option.when(row.whole("later") == 1L)(Head(row.text("address"), Math.toIntExact(row.whole("revision"))))
      next -> row.whole("total")
    }
    val total = candidates.headOption.fold(0L)(_._2)
    val after = candidates.flatMap(_._1)
    val picked = after.take(query.limit)
    val read = if (admission == ReadBudget.Unrestricted) picked else after
    countCharge(admission, total)
    val delivered = if (read.isEmpty) Nil else hydrate(read, admission)
    val rows = delivered.take(picked.size)
    val next = Option.when(after.size > picked.size) {
      val last = rows.last
      val key = ArchiveRows.key(query.sort, last).map(_.text)
      ArchivePaging.cursor(query, reader, key, last.head.id, last.head.revision)
    }
    ArchiveResult(rows, total, next, ArchiveTextScope.ExactLexical, None, false)
  }

  /** The joined unit supplies the one card budget and remaining allowance shared with hydration.
    * Table reads are uncharged; the existing native reply/scan envelope still applies. */
  def operations(hydration: ManifestArchiveClickHouseHydration, budget: ReadBudget): Fields = new Fields {
    private val admission = if (page.surface == Surface.Cards) budget else ReadBudget.unrestricted
    private def nothing(ranked: Boolean): Selection = Selection(result(Nil, 0L, None, ranked), Map.empty)
    def browse(): ArchiveResult = if (empty) ArchiveResult(Nil, 0L, None, ArchiveTextScope.ExactLexical, None, false) else ManifestArchiveClickHouseFields.this.browse(admission)
    def qualifyingIds(fields: ArchiveExpression): QualifyingIds = if (empty) Vector.empty else ManifestArchiveClickHouseFields.this.qualifyingIds(fields)
    def finishList(facts: Facts): Selection = {
      if (page.route != ClauseRoute.Statements) projection()
      if (empty) return nothing(ArchiveExpression.relevanceOrdered(query, page.parsed))
      finish(facts, None, hydration, admission)
    }
    def finishClauses(facts: Facts): Selection = if (empty) nothing(true) else page.route match {
      case ClauseRoute.Clauses(Nil) =>
        remaining(); view.head; access
        if (facts.words.nonEmpty || facts.candidates.nonEmpty) projection()
        Selection(result(Nil, 0L, None, ranked = true), Map.empty)
      case ClauseRoute.Clauses(clauses) => finish(facts, Some(clauses), hydration, admission)
      case _ => projection()
    }
  }

  private def countCharge(admission: ReadBudget, total: Long): Unit =
    admission.admit(JsonUtf8Size(Json.obj("total" -> Json.fromLong(total))))

  private def result(rows: List[ArchiveRow], total: Long, next: Option[String], ranked: Boolean): ArchiveResult = {
    val scope = ManifestArchiveRules.countScope(page)
    ArchiveResult(rows, total, next, scope, Option.when(scope == ArchiveTextScope.BoundedCandidateSets)(SearchPolicy.candidatesPerLeg), ranked)
  }

  private final case class Pick(head: Head, score: Int, positiveHead: Boolean, positivePiece: Boolean, clauses: Set[Int])

  private def finish(input: Facts, clauses: Option[List[ArchiveClause]], hydration: ManifestArchiveClickHouseHydration,
      admission: ReadBudget): Selection = {
    val idOf: String => UUID = ManifestArchiveClickHouseHydration.uuid
    val termCount = clauses.fold(page.parsed.terms.size)(_.size)
    val ids = factIds(input, termCount, clauses.nonEmpty)
    val eligible = if (ids.isEmpty) { access; Set.empty[String] } else {
      val found = select(indexedIds(access, ids, replyBytes)) { row =>
        if (row.whole("admitted") == 0L) budget()
        row.text("indexed_id")
      }
      if (found.distinct.size != found.size || !found.toSet.subsetOf(ids.toSet)) projection()
      found.toSet
    }
    val facts = Facts(input.words.filter(w => eligible(w.source)), input.candidates.filter(c => eligible(c.ref.source)))
    val ranked = clauses.nonEmpty || ArchiveExpression.relevanceOrdered(query, page.parsed)
    val cursor = position(admission)
    val cursorScore = Option.when(ranked)(cursor.map(c => new Decimal(c.relevanceScore.getOrElse(projection())))).flatten
    val positives = ArchiveExpression.positiveTerms(page.parsed).toSet
    val scores = if (clauses.nonEmpty) facts.candidates.groupMapReduce(_.ref.source) { candidate =>
      val r = candidate.ref
      ManifestArchiveRules.pieceScore(r.score, idOf(r.source), idOf(r.chunkId))
    }((a,b) => a.max(b)) else if (ranked) ManifestArchiveRules.listScores(page.parsed, facts) else Map.empty[String, Decimal]
    val scorebook = new Scorebook(scores.valuesIterator ++ cursorScore.iterator)
    val words = facts.words.groupBy(_.source)
    val pieces = facts.candidates.groupBy(_.ref.source)
    val flags = ids.filter(eligible).map { id =>
      val ws = words.getOrElse(id, Vector.empty)
      val ps = pieces.getOrElse(id, Vector.empty)
      val terms = (ws.iterator.map(_.index) ++ (if (clauses.isEmpty) ps.iterator.map(_.index) else Iterator.empty)).toVector.distinct
      val h = ws.exists(w => w.corpus == ValueCorpus.Heads && positives(w.index))
      val p = if (clauses.nonEmpty) ps.nonEmpty else ps.exists(c => positives(c.index)) || ws.exists(w => w.corpus == ValueCorpus.Publications && positives(w.index))
      Flag(id, terms, h, p, scorebook.ordinal(scores.getOrElse(id, Decimal.ZERO)))
    }
    val required = clauses match {
      case None => needs(page.parsed.expression, query.sort == ArchiveSort.Tags, query.sort == ArchiveSort.Status)
      case Some(cs) => needs(cs.iterator.map(_.filter).foldLeft[ArchiveExpression](ArchiveExpression.True)(ArchiveExpression.And.apply), tags = false, job = false)
    }
    val selection = corpus(required.copy(publication = true)).mixed(page, clauses, flags, ranked, scorebook.ordinal(Decimal.ZERO),
      scorebook.ordinal(ManifestArchiveRules.flatScore), cursor, cursorScore.map(scorebook.ordinal), replyBytes)
    // Refuse an oversized encoded request before issuing publication proof reads for it.
    admitRequest(selection)
    hydration.confirm(ManifestPublicationAuthority.identities(facts).map((source, version, pin) => (idOf(source), version, pin)))
    val found = select(selection) { row =>
      if (row.whole("admitted") == 0L) budget()
      val key = Option.when(row.whole("later") == 1L) {
        Pick(Head(row.text("address"), Math.toIntExact(row.whole("revision"))), Math.toIntExact(row.whole("relevance")),
          row.whole("head_hit") == 1L, row.whole("piece_hit") == 1L, row.wholes("clause_flags").map(Math.toIntExact).toSet)
      }
      key -> row.whole("total")
    }
    val total = found.headOption.fold(0L)(_._2)
    val after = found.flatMap(_._1)
    val keys = if (clauses.nonEmpty) after.take(query.limit) else after
    if (clauses.isEmpty) countCharge(admission, total)
    val rows = if (keys.isEmpty) Nil else hydrate(keys.map(_.head), admission)
    val returned = rows.take(query.limit).zip(keys)
    val next = Option.when(after.size > returned.size) {
      val (last, key) = returned.last
      val id = last.head.id
      val time = ArchiveRows.key(ArchiveSort.LastTimestamp, last).map(_.text)
      if (clauses.nonEmpty) ManifestArchiveRules.clauseCursor(query, reader, ArchiveClauseSession(id, scorebook.value(key.score), time, Nil))
      else if (ranked) ManifestArchiveRules.listCursor(query, reader, scorebook.value(key.score), time, id)
      else ArchivePaging.cursor(query, reader, ArchiveRows.key(query.sort, last).map(_.text), id, last.head.revision)
    }
    val witnessed = returned.map { (row, selected) =>
      val id = row.head.id
      val ws = words.getOrElse(id.toString, Vector.empty).filter(w => clauses.isEmpty || selected.clauses(w.index))
      val cs = pieces.getOrElse(id.toString, Vector.empty)
      val wordAddresses = ws.map(w => w -> hydration.address(w.corpus, id, w.version, w.publication, w.hit.ordinal, w.hit.chunkId))
      val pieceAddresses = cs.map { c =>
        val r = c.ref
        c -> hydration.address(ValueCorpus.Publications, id, r.version, r.publication, r.ordinal, r.chunkId)
      }
      val addresses = (wordAddresses.map(_._2) ++ pieceAddresses.map(_._2)).distinct
      if (addresses.filter(_.corpus == ValueCorpus.Publications).groupBy(_.id).valuesIterator.exists(_.map(_.slot).distinct.size != 1)) projection()
      val bound = addresses.iterator.map(a => a -> hydration.bind(a)).toMap
      val chosen = clauses match {
        case None =>
          ManifestArchiveRules.listPlaces(page.parsed, wordAddresses.map((w, a) => w.index -> bound(a)).toList,
            pieceAddresses.map((c, a) => (c.index, c.ref.distance.getOrElse(projection()), bound(a))).toList)
        case Some(cs) =>
          val proven = pieceAddresses.map { (c, a) =>
            val piece = idOf(a.id)
            ArchiveClausePiece(c.index, id, piece, bound(a).tieOrdinal, ManifestArchiveRules.pieceScore(c.ref.score, id, piece), c.ref.matched) -> bound(a)
          }
          val head = ArchiveClauseHead(id, ArchiveRows.key(ArchiveSort.LastTimestamp, row).map(_.text), selected.clauses,
            Option.when(selected.positiveHead)(ManifestArchiveRules.flatScore))
          val merged = ArchiveClauseMerge.sessions(proven.map(_._1).toList, List(head)).head
          if (merged.score.compareTo(scorebook.value(selected.score)) != 0) projection()
          ManifestArchiveRules.clausePlaces(cs, merged, proven.map((p, b) => (p.clause, p.id) -> b).toMap)
      }
      // Browse hides retired publications. Cards nevertheless deliver the exact bound retirement
      // through piece(), not a missing-view error or an inferred replacement view.
      val named = if (page.surface == Surface.Cards && selected.positivePiece && row.publishedView.isEmpty)
        chosen.headOption.flatMap(place => hydration.retiredView(place.ref)).fold(row)(view => row.copy(publishedView = Some(view)))
      else row
      val matched = named.copy(matchedView = ManifestArchiveRules.matchedView(named, selected.positiveHead, selected.positivePiece))
      ManifestArchiveRules.checkPlaces(matched, chosen)
      matched -> chosen
    }
    val places = witnessed.collect { case (row, chosen) if chosen.nonEmpty => row.head.id -> chosen }.toMap
    val pageResult = result(witnessed.map(_._1), total, next, ranked)
    if (page.surface == Surface.Cards) {
      ArchiveSearchPolicy.result(ArchiveSearchResult(pageResult, Nil))
      hydration.reserveDelivery(witnessed.iterator.flatMap(_._2.iterator.map(_.ref)))
    }
    Selection(pageResult, places)
  }

  private def hydrate(picked: Vector[Head], admission: ReadBudget): List[ArchiveRow] = {
    // Request size is checked before the statement. In particular a page cannot turn many long
    // owner keys into an unbounded IN list; no fallback sends the rest of the corpus over the wire.
    val source = new Corpus(access, picked, Needs(tags = true, job = true, publication = true))
    val (count, bytes, bad) = one(source.preflight)(r => (r.whole("n"), r.whole("bytes"), r.whole("bad")))
    if (bytes > LogicalBytes) budget()
    if (count != picked.size || bad != 0L) projection()
    val delivery = source.selected(replyBytes)
    admission.admit(one(source.selectedCost(delivery)) { r =>
      if (r.whole("admitted") == 0L) budget()
      if (r.whole("valid") == 0L || r.whole("n") != picked.size) projection()
      r.whole("bytes")
    })
    val got = select(delivery) { r =>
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
    // The published format is the stored generation's own, read for the generations of this page in one statement: a leftover
    // label that is not the current one fails the projection (the scope row's flag says it too, but is not what is read).
    val generations = got.values.flatMap(row => row.publishedView.flatMap(_.generationId).map(GenRow.key(row.head.id, _))).toVector.distinct
    if (generations.nonEmpty) {
      val current = SnapshotQuery("SELECT count() AS n, countIf(JSONExtractString(body, 'format') = {field_format:String}) AS current FROM field_generations",
        List(SnapshotTable.under("field_generations", Gen.name, generations.toList)), List("field_format" -> Parameter.Text(PassageFormat.ContextAwareProblems.toString)))
      if (one(current)(r => (r.whole("n"), r.whole("current"))) != (generations.size.toLong, generations.size.toLong)) projection()
    }
    picked.map(got).toList
  }
}

private[clickhouse] object ManifestArchiveClickHouseFields {
  val FactRows = 2048
  private val FactTextBytes = 512L * 1024
  /** The joined unit can share one meter across each membership fold and rank window, before
    * handing refs to the neutral consumer. Finishing also checks the fully numbered facts. */
  final class FactAdmission {
    private var rows = 0
    private var room = FactTextBytes
    private def text(s: String): Unit = {
      if (s.length.toLong > room) budget()
      room -= s.getBytes(UTF_8).length.toLong
      if (room < 0L) budget()
    }
    private[ManifestArchiveClickHouseFields] def one(source: String, version: String, publication: Option[String], id: String): Unit = {
      if (rows == FactRows) budget()
      rows += 1
      text(source); text(version); publication.foreach(text); text(id)
    }
    def member(ref: MemberRef): Unit = ref.matches.foreach(m => one(ref.source, ref.version, ref.publication, m.chunkId))
    def ranked(ref: RankedRef): Unit = one(ref.source, ref.version, ref.publication, ref.chunkId)
  }
  private def factIds(facts: Facts, terms: Int, clauses: Boolean): Vector[String] = {
    if (facts.words.size.toLong + facts.candidates.size > FactRows) budget()
    val admitted = new FactAdmission
    def check(i: Int, source: String, version: String, publication: Option[String], id: String): String = {
      admitted.one(source, version, publication, id)
      if (i < 0 || i >= terms) projection()
      ManifestArchiveClickHouseHydration.uuid(source).toString
    }
    (facts.words.iterator.map { w =>
      if (clauses && w.corpus != ValueCorpus.Heads) projection()
      check(w.index, w.source, w.version, w.publication, w.hit.chunkId)
    } ++ facts.candidates.iterator.map { c =>
      val r = c.ref
      check(c.index, r.source, r.version, r.publication, r.chunkId)
    }).toVector.distinct
  }

  // Compare exact numerics once in the JVM for the score dictionary, not the rows. The order,
  // equality and seek of scores are then all done by the statement with dense integer ordinals.
  private final class Scorebook(values: Iterator[Decimal]) {
    private val ordered = (values ++ Iterator(Decimal.ZERO, ManifestArchiveRules.flatScore)).map(_.stripTrailingZeros()).toVector.distinct.sorted
    private val ranks = ordered.zipWithIndex.toMap
    def ordinal(score: Decimal): Int = ranks.getOrElse(score.stripTrailingZeros(), projection())
    def value(ordinal: Int): Decimal = ordered.lift(ordinal).getOrElse(projection())
  }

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
