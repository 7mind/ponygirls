package chronicle.storage.clickhouse

import chronicle.{GenerationRows, Wire}
import chronicle.storage.transfer.{Refusal, TransferFailure}
import chronicle.storage.transfer.Manifest.{Kind as Logical, *}
import java.util.UUID
import scala.collection.mutable
import ponygirls.clickhouse.{AnswerTooLarge, ClickHouseFailure, Columns, Parameter, ReadView, Row, SnapshotQuery, SnapshotTable}

private[clickhouse] object ClickHouseTransferPublicationTagsRead {
  import ClickHouseTransferPublicationTagsFacts.*
  import ChronicleKinds.{Batch, GCount, Gen, LSeg, LTag, Pub, PubTag, Rev, Src, SrcBy}
  private val FamilyKey = Key(Logical.PublicationTag, Vector.empty)
  private val MaxPhysicalRows = 100000L
  private val MaxPhysicalBytes = 32L * 1024 * 1024
  private val MaxMemory = 64L * 1024 * 1024
  private val EscapeRoom = 8L
  private val ReadLimitCodes = Set(158, 241, 307)
  private val settings = s" SETTINGS max_threads=1, max_rows_to_read=$MaxPhysicalRows, max_bytes_to_read=$MaxPhysicalBytes, max_memory_usage=$MaxMemory, read_overflow_mode='throw'"

  // Core owns the cut, its syntax and its windows. A tag census projects only the members
  // used by the generation codec's identity/count checks, not the materialized native cut.
  private val generationBody = {
    val fields = Vector("revision", "profile", "format", "lineage", "version", "run", "job", "parent", "passages", "pieces",
      "retired", "publishedBy", "retiredBy")
    val members = fields.map(n => s"""'"$n":', ifNull(nullIf(JSONExtractRaw(body, '$n'), ''), 'null')""")
    s"concat('{', ${members.mkString(", ',', ")}, '}')"
  }

  def answerRoom(answer: Long): Long = answer / EscapeRoom

  def address(r: Record): Option[Row] = r match {
    case x: Record.LineageTag => Some(TagCounts.row(LTag, x.lineage, x.tag, x.pieces))
    case x: Record.TagDelta => Some(TagCounts.row(GCount, x.generation, x.tag, x.delta))
    case _ => None
  }
  private def kindOf(k: Logical): Kind = if (k == Logical.LineageTag) LTag else GCount

  final class Products(view: ReadView) {
    private val answer = answerRoom(view.maxAnswerBytes)
    // A portable piece/passage expands to a batch name and a payload; counters expand to an
    // audited key, a native row and a logical order key. Budget the combined sweep separately
    // from the answer allowance of any one statement.
    private val work = new Budget(4 * CensusRows, 4L * CensusBytes)
    private def run[A](k: Key, sql: String, kind: Kind, prefix: String, params: List[(String, Parameter)] = Nil)
      (decode: ponygirls.clickhouse.Record => A): Vector[A] = try {
      view.select(SnapshotQuery(sql + settings, List(SnapshotTable("held", kind.name, prefix)), params))(decode)
    } catch {
      case e: ClickHouseFailure if e.exception.exists(ReadLimitCodes) => refuse(k, Refusal.Limit)
      case _: AnswerTooLarge => refuse(k, Refusal.Limit)
    }

    /** Price the complete prefix before returning any payload. Both statements can read the remaining prefix
      * and surrounding granules; the physical settings apply to both, independently of the answer cap. */
    private def charged[A](k: Key, kind: Kind, prefix: String, where: String, params: List[(String, Parameter)],
      weight: String, fields: String, sort: String, rowCap: Int, bytesCap: Long)(decode: ponygirls.clickhouse.Record => A): Vector[A] = {
      val (n, bytes) = run(k, s"SELECT count() AS n, sum($weight) AS bytes $where", kind, prefix, params)(r => r.whole("n") -> r.whole("bytes")).head
      requireAt(n <= rowCap && bytes <= bytesCap.min(answer), k, Refusal.Limit)
      val rows = if (n == 0L) Vector.empty else run(k, s"SELECT $fields $where ORDER BY $sort LIMIT ${n + 1L}", kind, prefix, params)(decode)
      requireAt(rows.size == n, k, Refusal.InvalidDensity)
      rows
    }
    private def read(k: Key, kind: Kind, prefix: String, cap: Int, bytes: Long): Vector[Row] = {
      val overhead = Measure.HeaderBytes + kind.name.length
      val body = if (kind == Gen) generationBody else "body"
      val weight = s"$overhead + length(key) + length($body) + length(s1) + length(s2) + " +
        "arraySum(arrayMap(x -> length(x) + 16, a1)) + arraySum(arrayMap(x -> length(x) + 16, a2))"
      charged(k, kind, prefix, "FROM held", Nil, weight, s"key, $body AS payload, s1, s2, n1, n2, t1, a1, a2", "key", cap, bytes) { r =>
        val row = Row(kind.name, r.text("key"), r.text("payload"), Columns(r.text("s1"), r.text("s2"), r.whole("n1"), r.whole("n2"),
          r.whole("t1"), r.texts("a1"), r.texts("a2")))
        work.add(k, Measure.of(row)); row
      }
    }
    private def point(k: Key, kind: Kind, native: String): Row = read(k, kind, native, GroupRows, GroupBytes)
      .find(_.key == native).getOrElse(refuse(k, Refusal.MissingLink))

    lazy val generations: Vector[StoredGeneration] = {
      val rows = read(FamilyKey, Gen, "", CensusRows, CensusBytes).map(r => checked(FamilyKey)(GenRow.value(r)))
      requireAt(rows.forall(_.published) && rows.map(_.id).distinct.size == rows.size, FamilyKey, Refusal.InvalidRecord)
      rows
    }
    private lazy val byId = generations.map(g => g.id -> g).toMap
    private val sources = mutable.Map.empty[UUID, StoredSource]
    private def source(g: StoredGeneration, k: Key): StoredSource = sources.getOrElseUpdate(g.source, {
      val r = checked(k)(SrcRow.value(point(k, Src, Src.key(g.source))))
      requireAt(!r.tombstone, k, Refusal.MissingLink); r
    })
    private def fact(g: StoredGeneration): Generation = Generation(g.id, g.source, g.lineage, g.version, g.parent, g.pieces.toLong, g.retired)
    def root(lineage: UUID): StoredGeneration = {
      val k = groupKey(Logical.LineageTag, lineage)
      val g = byId.getOrElse(lineage, refuse(k, Refusal.MissingLink))
      requireAt(g.lineage == lineage && g.version.contains(0) && !g.retired, k, Refusal.MissingLink); g
    }
    private def live(g: StoredGeneration, k: Key): Option[(StoredSource, StoredGeneration)] = {
      val s = source(g, k)
      s.published match {
        case Some(p: PublishedGeneration.Lineage) if p.lineage == g.lineage =>
          val active = byId.getOrElse(p.generation, refuse(k, Refusal.MissingLink))
          requireAt(active.source == s.id && active.lineage == p.lineage && active.version.contains(p.version) &&
            active.revision == p.revision, k, Refusal.MissingLink)
          Option.unless(active.retired)(s -> active)
        case _ => None
      }
    }
    private def projection(s: StoredSource, g: StoredGeneration, tags: Iterable[String], k: Key): Row = {
      val revision = checked(k)(RevRow.value(point(k, Rev, RevRow.key(g.source, g.revision))))
      val row = PubTagRow.row(PubTagRow.of(s.owner, s.id, tags, metadata(k, revision.envelope)))
      requireAt(Measure.of(row) <= GroupBytes.min(answer), k, Refusal.Limit)
      row
    }
    def projection(lineage: UUID, tags: Iterable[String]): Option[Row] = {
      val k = groupKey(Logical.LineageTag, lineage)
      live(root(lineage), k).map((s, g) => projection(s, g, tags, k))
    }
    private def checkProjection(s: StoredSource, g: StoredGeneration, tags: Iterable[String], k: Key): Unit = {
      // Legacy tag queries join both the serving scope and the live owner head.
      val liveHead = checked(k)(SrcByRow.value(point(k, SrcBy, SrcBy.key(s.owner, s.id))))
      requireAt(liveHead.revision == s.head, k, Refusal.MissingLink)
      val scope = checked(k)(PubRow.value(point(k, Pub, PubRow.key(s.owner, s.id))))
      requireAt(s.published.contains(g.pointer) && scope.generation == g.id && scope.revision == g.revision && scope.lineage == g.lineage &&
        scope.version == g.version.getOrElse(0) && !scope.retired && scope.current == g.current, k, Refusal.ManifestMismatch)
      val expected = projection(s, g, tags, k)
      requireAt(point(k, PubTag, expected.key) == expected, k, Refusal.ManifestMismatch)
    }

    private def unpackKey(k: Key, native: Kind, stored: String): UUID = checked(k) {
      val p = Stored.parts(native, stored)
      val id = Stored.id(native, p.head)
      val digest = Digest.parse(p(1))
      requireAt(native.key(id, digest.hex) == stored, k, Refusal.InvalidRecord)
      id
    }
    /** The whole-kind audit must precede narrowing by UUID; a malformed extra must not disappear. */
    private def audit(kind: Logical): Vector[(String, UUID)] = {
      val k = Key(kind, Vector.empty); val native = kindOf(kind)
      charged(k, native, "", "FROM held", Nil, s"length(key) + ${Measure.HeaderBytes}", "key", "key", CensusRows, CensusBytes) { r =>
        val stored = r.text("key")
        work.add(k, utf8(stored).size.toLong + Measure.HeaderBytes)
        stored -> unpackKey(k, native, stored)
      }
    }
    private def counter(native: Kind, kind: Logical, id: UUID, r: Row): Record = {
      val tag = r.columns.s1
      val k = tagKey(kind, id, tag)
      val count = r.columns.n1
      requireAt(r == TagCounts.row(native, id, tag, count), k, Refusal.InvalidRecord)
      if (kind == Logical.LineageTag) {
        requireAt(count > 0L, k, Refusal.InvalidRecord)
        Record.LineageTag(id, tag, count)
      } else Record.TagDelta(id, tag, count)
    }
    def group(kind: Logical, id: UUID): Vector[Record] = {
      val k = groupKey(kind, id); val native = kindOf(kind)
      val room = new Budget(GroupRows, GroupBytes.min(answer))
      read(k, native, native.prefix(id), GroupRows, GroupBytes).map { r =>
        val out = counter(native, kind, id, r)
        val size = orderBytes(key(out)) + Measure.of(r)
        room.add(key(out), size); work.add(key(out), size)
        out
      }
    }
    def counters(kind: Logical): Vector[Record] = audit(kind).groupMap(_._2)(_._1).iterator.flatMap { (id, keys) =>
      val k = groupKey(kind, id)
      val rows = group(kind, id)
      requireAt(rows.iterator.flatMap(address).map(_.key).toSet == keys.toSet, k, Refusal.InvalidRecord)
      if (kind == Logical.LineageTag) root(id) else refuse(k, Refusal.UnrepresentableStaging)
      rows
    }.toVector

    private val payloads = mutable.Map.empty[(UUID, GenerationRows.Kind), Vector[Points]]
    private def owned(g: StoredGeneration, lane: GenerationRows.Kind): Vector[Points] = payloads.getOrElseUpdate(g.id -> lane, {
      val k = groupKey(Logical.PublicationTag, g.id)
      val prefix = BatchRow.of(g.lineage, lane, g.id)
      val batches = read(k, Batch, prefix, GroupRows, GroupBytes).map(r => checked(k) {
        val b = BatchRow.value(r)
        requireAt(BatchRow.row(b) == r && b.lo._1 == 0 && b.hi._1 == 0 && b.lo._2 >= 0L && b.hi._2 > b.lo._2 && b.rows > 0L,
          k, Refusal.InvalidInterval)
        b
      })
      requireAt(batches.map(_.stage).distinct.size == batches.size && batches.zip(batches.drop(1)).forall((a, b) => a.hi._2 <= b.lo._2), k, Refusal.InvalidInterval)
      val owner = if (batches.isEmpty) "" else source(g, k).owner
      batches.flatMap { b =>
        val table = Generations.table(lane)
        val params = List("owner" -> Parameter.Text(owner), "source" -> Parameter.Text(g.source.toString), "stage" -> Parameter.Text(b.stage),
          "batch" -> Parameter.Text(BatchRow.row(b).key))
        val from = s"FROM ${table.name} WHERE namespace = {owner:String} AND source = {source:String} AND stage = {stage:String} " +
          "AND stage IN (SELECT s1 FROM held WHERE key = {batch:String})"
        val fields = if (lane == GenerationRows.Kind.Passage) "ordinal, passage_id, value" else "ordinal, value"
        val rows = charged(k, Batch, prefix, from, params, s"length(value) + ${Measure.HeaderBytes}", fields, "ordinal", GroupRows, GroupBytes) { r =>
          val ord = r.whole("ordinal"); val raw = r.text("value")
          work.add(k, utf8(raw).size.toLong + Measure.HeaderBytes)
          val tags = checked(k) {
            // A native closed row keeps its opening beside the description (the payload part's representation).
            if (lane == GenerationRows.Kind.Passage) passage(k, Wire.encode(chronicle.api.PassageInfo.codecJson, Generations.closedValue(raw)._1), UUID.fromString(r.text("passage_id")), ord)
            else piece(k, Wire.parse(raw), None)
          }
          Points(g.id, ord, tags)
        }
        requireAt(rows.size == b.rows && rows.map(_.ordinal).distinct.size == rows.size, k, Refusal.InvalidDensity)
        rows.filter(p => p.ordinal >= b.lo._2 && p.ordinal < b.hi._2)
      }
    })
    def memberships(): Vector[Record] = {
      val order = new Budget(CensusRows, CensusBytes.min(answer))
      generations.filterNot(_.retired).flatMap { g =>
        val tags = membership(fact(g), owned(g, GenerationRows.Kind.Passage),
          if (g.parent.isEmpty) owned(g, GenerationRows.Kind.Piece) else Vector.empty)
        val group = new Budget(GroupRows, GroupBytes.min(answer))
        tags.iterator.map { tag =>
          val out = Record.PublicationTag(g.id, tag); val k = key(out)
          val size = orderBytes(k) + encode(out).size
          group.add(k, size); order.add(k, size); out
        }.toVector
      }
    }
    def check(): Unit = {
      val own = memberships().collect { case t: Record.PublicationTag => t }.groupMap(_.generation)(_.tag)
      generations.filter(g => g.flat && !g.retired).foreach { g =>
        val k = groupKey(Logical.PublicationTag, g.id)
        val s = source(g, k)
        if (s.published.exists(_.generation == g.id)) checkProjection(s, g, own.getOrElse(g.id, Vector.empty), k)
      }
      counters(Logical.TagDelta)
      val actual = counters(Logical.LineageTag).collect { case t: Record.LineageTag => t }.groupBy(_.lineage)
      val versions = generations.filter(g => !g.retired && g.version.nonEmpty).groupBy(_.lineage)
      versions.foreach { (id, bindings) =>
        val k = groupKey(Logical.LineageTag, id)
        val held = actual.getOrElse(id, Vector.empty).map(r => r.tag -> r.pieces).toMap
        val latest = bindings.maxBy(_.version.get)
        val active = live(root(id), k)
        requireAt(active.forall(_._2.id == latest.id), k, Refusal.InvalidInterval)
        if (held.nonEmpty || active.nonEmpty) {
          val windows = read(k, LSeg, LSeg.prefix(id, GenerationRows.Kind.Piece.sql), CensusRows, CensusBytes).flatMap { r =>
            val s = checked(k)(LSegRow.value(r))
            requireAt(LSegRow.row(s) == r, k, Refusal.InvalidInterval)
            Option.when(s.since <= latest.version.get && s.until > latest.version.get)(window(k, s.origin, s.lo, s.hi))
          }
          val rows = windows.map(_.origin).distinct.flatMap(origin => {
            val g = byId.getOrElse(origin, refuse(k, Refusal.MissingLink))
            requireAt(g.lineage == id && g.source == latest.source && !g.retired, k, Refusal.MissingLink)
            owned(g, GenerationRows.Kind.Piece)
          })
          checkCounts(fact(latest), rows, windows, held, complete = active.nonEmpty)
          active.foreach { (s, g) => checkProjection(s, g, held.keys, k) }
        }
      }
    }
  }
}
