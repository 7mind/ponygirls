package chronicle.storage.clickhouse

import chronicle.{DomainError, GenerationRows, ManifestSearch, ReadBudget, StorageFailure, StorageFailureClass, Wire}
import chronicle.api.Chunk
import io.circe.Json
import java.util.UUID
import ponygirls.clickhouse.{AnswerTooLarge, ClickHouseFailure, Columns, Found, Parameter, ReadLimits, ReadView, Record, Row, SnapshotQuery, SnapshotTable}
import scala.concurrent.duration.FiniteDuration

/** Native slot evidence. Directory cardinality is proved independently of staged rows: a second claim cannot
  * disappear merely because it names a stage without a row for this owner and source. */
private[clickhouse] object ClickHouseManifestPayload {
  import ChronicleKinds.{Batch, LSeg, Pub, Rev}
  import ManifestSearch.mismatch
  private val Lane = GenerationRows.Kind.Piece
  private val ScanRows = 65536L
  private val ScanBytes = 32L * 1024 * 1024
  private val MemoryBytes = 64L * 1024 * 1024
  private val AnswerBytes = 32L * 1024 * 1024
  private val StatementBudget = 64
  private val LimitCodes = Set(158, 241, 307)
  /** The physical limits that every statement of the payload reader carries; the meter of a test knows its statements by them. */
  private[clickhouse] val Settings = s" SETTINGS max_threads=1, max_rows_to_read=$ScanRows, max_bytes_to_read=$ScanBytes, " +
    s"max_memory_usage=$MemoryBytes, read_overflow_mode='throw'"

  private def refuse(): Nothing = throw DomainError("read-budget", "search payload exceeds the native read envelope")
  def bounded[A](read: => A): A = try read catch {
    case _: AnswerTooLarge => refuse()
    case e: ClickHouseFailure if e.exception.exists(LimitCodes) => refuse()
  }
  def one[A](rows: Vector[A]): A = rows match { case Vector(row) => row; case _ => mismatch() }
  def requireProof(ok: Boolean): Unit = if (!ok) mismatch()

  // Pay for each physical read envelope (including the remaining prefix and whole granules), not the number of
  // matches. Reserve hydration statements and framed body bytes too, before any body's statement is issued.
  final class Work(view: ReadView, within: Option[FiniteDuration]) {
    private var statements = StatementBudget
    private var bytes = AnswerBytes
    private def reserve(n: Int): Unit = {
      if (n > statements) refuse()
      statements -= n
    }
    def bodies(rawSizes: Iterator[Long]): Unit = rawSizes.foreach { size =>
      val framing = 128L
      requireProof(size >= 0L)
      val room = bytes.min(view.maxAnswerBytes)
      if (room < framing || size > (room - framing) / 6L) refuse()
      bytes -= framing + 6L * size
      reserve(1)
    }
    def read[A](query: SnapshotQuery)(decode: Record => A): Vector[A] = {
      reserve(1)
      body(query)(decode)
    }
    def body[A](query: SnapshotQuery)(decode: Record => A): Vector[A] = bounded {
      view.select(query.copy(text = query.text + Settings, within = within))(decode)
    }
  }

  final case class Revision(binding: String, cost: Long, bytes: Long)
  private def revisionQuery(source: UUID, revision: Int, fields: String): SnapshotQuery = {
    val key = RevRow.key(source, revision)
    SnapshotQuery(s"SELECT $fields FROM revisions WHERE key = {key:String}", List(SnapshotTable("revisions", Rev.name, key)),
      List("key" -> Parameter.Text(key)))
  }
  def revision(work: Work, source: UUID, revision: Int): Revision = one(work.read(revisionQuery(source, revision,
    "JSONExtractString(body,'binding') AS binding, n2 AS cost, length(body) AS bytes")) { r =>
    val cost = r.whole("cost")
    requireProof(cost > 0L)
    Revision(r.text("binding"), cost, r.whole("bytes"))
  })
  def description(work: Work, source: UUID, revision: Int): StoredRevision = one(work.body(revisionQuery(source, revision, "key, body")) { r =>
    decode(RevRow.value(Row(Rev.name, r.text("key"), r.text("body"), Columns.empty)))
  })

  final case class Slot(batch: StoredBatch, ordinal: Int, cost: Long, bytes: Long)
  // The optimizer can evaluate the predicate on rows of unrelated keys before alias filters.
  private val Covers = "(toInt64OrNull(a1[1]),toInt64OrNull(a1[2])) <= (0,{slot:Int64}) AND (toInt64OrNull(a1[3]),toInt64OrNull(a1[4])) > (0,{slot:Int64})"
  private def origin(work: Work, gen: StoredGeneration, ordinal: Int): UUID = gen.version match {
    case None => gen.id
    case Some(version) =>
      val q = SnapshotQuery(s"SELECT key, s1, n1, n2, a1 FROM segments WHERE n1 <= {version:Int64} AND n2 > {version:Int64} AND $Covers LIMIT 2",
        List(SnapshotTable("segments", LSeg.name, LSeg.prefix(gen.lineage, Lane.sql))),
        List("version" -> Parameter.Whole(version.toLong), "slot" -> Parameter.Whole(ordinal.toLong)))
      val segment = one(work.read(q) { r =>
        decode(LSegRow.value(Row(LSeg.name, r.text("key"), "", Columns.empty.copy(s1 = r.text("s1"), n1 = r.whole("n1"), n2 = r.whole("n2"), a1 = r.texts("a1")))))
      })
      requireProof(segment.lineage == gen.lineage && segment.kind == Lane && segment.lo._1 == 0 &&
        (segment.hi == Points.Open || segment.hi._1 == 0) && (version != 0 || segment.origin == gen.id))
      segment.origin
  }
  /** The batch's proof for the slot it is asked for: a point of its range. A flat or root batch (its origin is its lineage) holds a row for
    * every point of its range. A child version's batch holds fewer: `ChroniclePublication.pieces` records a part's range as
    * `(0, last + 1)` to `(0, fresh.max + 1)` with `last` before the first piece at a child's first part, so the range also spans the
    * slots the child inherits (and those between its rewritten windows), whose rows are their origins' (`ChronicleGenerations.Held.query`
    * clips every batch by its segment for the same reason). What this reader can check of such a batch without another read is that its
    * stored count is at least one and no more than its range; the row of the slot itself is proved by the piece query that follows. */
  private def holds(b: StoredBatch, slot: Int): Boolean = {
    val range = b.hi._2 - b.lo._2
    b.lo._2 <= slot && slot < b.hi._2 && (if (b.origin == b.lineage) b.rows == range else b.rows >= 1L && b.rows <= range)
  }
  private def address(work: Work, gen: StoredGeneration, from: UUID, ordinal: Int): StoredBatch = {
    val q = SnapshotQuery(s"SELECT key, body, s1, s2, a1, a2 FROM batches WHERE $Covers LIMIT 2",
      List(SnapshotTable("batches", Batch.name, BatchRow.of(gen.lineage, Lane, from))), List("slot" -> Parameter.Whole(ordinal.toLong)))
    one(work.read(q) { r =>
      val row = Row(Batch.name, r.text("key"), r.text("body"), Columns.empty.copy(s1 = r.text("s1"), s2 = r.text("s2"), a1 = r.texts("a1"), a2 = r.texts("a2")))
      val b = decode(BatchRow.value(row))
      requireProof(BatchRow.row(b) == row && b.lineage == gen.lineage && b.kind == Lane && b.origin == from &&
        b.lo._1 == 0 && b.hi._1 == 0 && b.lo._2 >= 0 && holds(b, ordinal) &&
        ClickHouseTransferSources.stageName(b.stage) && ClickHouseTransferSources.stageName(b.second))
      b
    })
  }
  private def pieceQuery(source: StoredSource, batch: StoredBatch, slot: Int, fields: String): SnapshotQuery = {
    val key = BatchRow.row(batch).key
    SnapshotQuery(s"SELECT $fields FROM ${ChronicleTables.Pieces.name} WHERE namespace = {owner:String} AND source = {source:String} " +
      "AND stage = {stage:String} AND ordinal = {slot:UInt32} AND stage IN (SELECT s1 FROM named_batch WHERE key = {key:String}) LIMIT 2",
      List(SnapshotTable("named_batch", Batch.name, key)), List("owner" -> Parameter.Text(source.owner), "source" -> Parameter.Text(source.id.toString),
        "stage" -> Parameter.Text(batch.stage), "slot" -> Parameter.Whole(slot.toLong), "key" -> Parameter.Text(key)))
  }
  def slot(view: ReadView, work: Work, source: StoredSource, gen: StoredGeneration, ref: ManifestSearch.Ref): Slot = {
    val from = origin(work, gen, ref.slot)
    if (from != gen.id) {
      val ancestor = evidence(CohortRetirement.generation(view, gen.source, from)).getOrElse(mismatch())
      requireProof(ancestor.id == from && ancestor.source == gen.source && ancestor.published && ancestor.lineage == gen.lineage &&
        ancestor.profile == gen.profile && !ancestor.retired && ancestor.revision <= gen.revision && ref.slot < ancestor.pieces &&
        ancestor.version.exists(v => v >= 0 && gen.version.exists(_ > v)))
      lineage(view, ancestor)
    }
    val batch = address(work, gen, from, ref.slot)
    val q = pieceQuery(source, batch, ref.slot, "JSONExtractString(value,'id') AS id, JSONExtractString(value,'sessionId') AS session, " +
      "toInt64OrNull(cost) AS measured, length(value) AS bytes")
    one(work.read(q) { r =>
      requireProof(r.text("id") == ref.chunk.toString && r.text("session") == source.id.toString)
      val cost = decode(r.whole("measured"))
      requireProof(cost > 0L)
      Slot(batch, ref.slot, cost, r.whole("bytes"))
    })
  }
  // Pub is the independent legacy-ranking directory (exact owner/session key). A covering run
  // must name both physical stages. The returned ordinal comes from the proved native slot, not the hit.
  def ties(work: Work, source: StoredSource, g: StoredGeneration, slots: Map[Int, Slot]): Map[Int, Option[Int]] = {
    val key = PubRow.key(source.owner, source.id)
    val asked = slots.keysIterator.mkString("[", ",", "]")
    val q = SnapshotQuery(s"SELECT wanted, s1, s2, n2, a1[${PubRow.Lineage}] AS lineage, a1[${PubRow.Version}] AS version, " +
      "length(a2) % 4 AS incomplete, arrayMap(i -> 4*i + 1, range(toUInt32(intDiv(length(a2),4)))) AS runs, " +
      "arrayAll(i -> ifNull(toInt64OrNull(a2[i+2]) >= 0 AND toInt64OrNull(a2[i+2]) < toInt64OrNull(a2[i+3]),0), runs) AS valid, " +
      "arrayFilter(i -> toInt64OrZero(a2[i+2]) <= wanted AND toInt64OrZero(a2[i+3]) > wanted, runs) AS covering, " +
      "length(covering) AS claims, if(claims = 1, a2[covering[1]], '') AS stage, " +
      s"if(claims = 1, a2[covering[1]+1], '') AS vectors FROM (SELECT *, arrayJoin(CAST($asked,'Array(Int64)')) AS wanted FROM rank_runs WHERE key={key:String})",
      List(SnapshotTable("rank_runs", Pub.name, key)), List("key" -> Parameter.Text(key)))
    val rows = work.read(q) { r =>
      val slot = slots.getOrElse(r.whole("wanted").toInt, mismatch())
      requireProof(r.text("s1") == g.id.toString && r.text("s2") == g.profile && r.whole("n2") == g.revision &&
        r.text("lineage") == g.lineage.toString && g.version.forall(v => r.text("version") == v.toString) && r.whole("incomplete") == 0L && r.whole("valid") == 1L)
      slot.ordinal -> (r.whole("claims") match {
        case 1L if r.text("stage") == slot.batch.stage && r.text("vectors") == slot.batch.second => Some(slot.ordinal)
        case 0L => None
        case _ => mismatch()
      })
    }
    val result = rows.toMap
    requireProof(result.keySet == slots.keySet && result.size == rows.size)
    result
  }
  def chunk(work: Work, source: StoredSource, slot: Slot): Chunk = one(work.body(pieceQuery(source, slot.batch, slot.ordinal, "value")) { r =>
    val value = decode(Wire.parse(r.text("value")))
    requireProof(ReadBudget.bytes(Json.obj("value" -> value)) == slot.cost)
    decode(Wire.decode(Chunk.codecJson, value))
  })
  def lineage(view: ReadView, gen: StoredGeneration): Unit = lineage(gen)(view.get)
  /** The lineage proof on the row that `read` finds at a kind and key: no row, or any row but the whole stored
    * version of this generation, is a mismatch. A flat generation has no lineage point. */
  def lineage(gen: StoredGeneration)(read: (String, String) => Option[Row]): Unit = gen.version.foreach { version =>
    requireProof(if (version == 0) gen.lineage == gen.id && gen.parent.isEmpty else version > 0 && gen.parent.nonEmpty)
    requireProof(read(ChronicleKinds.LVer.name, ChronicleKinds.LVer.key(gen.lineage, version)).map(row => decode(LVerRow.value(row)))
      .contains(StoredVersion(gen.lineage, version, gen.id, gen.publishingRun, gen.publishingJob)))
  }
  /** Whether the generation's pin is retired, as `CohortRetirement.retired` says it, on the marker row that `read`
    * finds: the inline mark needs no row, and a marker is retirement only when its named root activates its ticket
    * (that root is read on `view`, as it always was). */
  def retired(view: ReadView, pinned: StoredGeneration)(read: (String, String) => Option[Row]): Boolean =
    pinned.retired || read(ChronicleKinds.PinRetirement.name, ChronicleKinds.PinRetirement.key(pinned.source, pinned.id)).map(PinRetirementRow.value)
      .exists(marker => CohortRetirement.active(view, pinned.source, marker.witness))
  /** The kind and key of the lineage's version row that a versioned generation is proved by. */
  def lineageKey(gen: StoredGeneration): Option[(String, String)] =
    gen.version.filter(_ >= 0).map(v => ChronicleKinds.LVer.name -> ChronicleKinds.LVer.key(gen.lineage, v))
  /** The kind and key of the marker row that a pin not retired inline is read by. */
  def markerKey(gen: StoredGeneration): Option[(String, String)] =
    Option.when(!gen.retired)(ChronicleKinds.PinRetirement.name -> ChronicleKinds.PinRetirement.key(gen.source, gen.id))

  /** Exact points of a plan, read together on the borrow that holds them. A point that the plan names and that is
    * not yet held is read with the next `ReadLimits.MaxKeys` points of the plan in ONE statement, where it is first
    * asked: never earlier, so that a proof that fails or is not reached sends no more than it did point by point.
    * Each key is a kind and a key of identities and numbers, a hundred bytes, so the call's count is what bounds its
    * request. A point outside the plan is read by `scalar`. Points whose rows together measure more than one call
    * may be answered are refused whole, `read-budget` (the engine's `AnswerTooLarge` through `bounded`): there is no
    * second read of them. The rows are the raw optional rows of the keys, one place for each key asked and never
    * joined or mapped by anything but that key: what a row proves is decided by its caller, where the point was
    * read before. */
  final class Together(plan: Vector[(String, String)], together: Vector[(String, String)] => Found, scalar: (String, String) => Option[Row]) {
    private val position = plan.zipWithIndex.reverseIterator.toMap
    private val held = scala.collection.mutable.Map.empty[(String, String), Option[Row]]
    def get(kind: String, key: String): Option[Row] = {
      val point = kind -> key
      if (!held.contains(point)) position.get(point).foreach { at =>
        val group = plan.slice(at, at + ReadLimits.MaxKeys).filterNot(held.contains).distinct
        val found = bounded(evidence(together(group)))
        requireProof(found.ranges.isEmpty && found.rows.size == group.size)
        group.zip(found.rows).foreach((asked, row) => held(asked) = row)
      }
      held.getOrElse(point, scalar(kind, key))
    }
  }
  def evidence[A](read: => A): A = try read catch {
    case error: StorageFailure if error.failureClass == StorageFailureClass.Fault && error.state.contains("stored-row") => mismatch()
  }
  private def decode[A](read: => A): A = try read catch { case scala.util.control.NonFatal(_) => mismatch() }

  // The Archive groups exact evidence requests before any of their bodies. One row per requested
  // identity is still required: two rows are enough to disprove an address, never to answer it.
  private def complete[K, V](rows: Vector[(K, V)], keys: Set[K]): Map[K, V] = {
    val got = rows.toMap
    requireProof(got.size == rows.size && got.keySet == keys)
    got
  }
  private def packed(values: Iterable[Json]): Parameter = Parameter.Text(Json.fromValues(values).noSpaces)
  private def numbered(slots: Iterable[Int]): String = slots.mkString("[", ",", "]")

  final case class RevisionKey(source: UUID, revision: Int) {
    def key: String = RevRow.key(source, revision)
  }
  def revisionRows(work: Work, keys: Vector[RevisionKey]): Map[String, Revision] = {
    val names = keys.map(_.key).distinct
    val q = SnapshotQuery("SELECT key, JSONExtractString(body,'binding') AS binding, n2 AS cost, length(body) AS bytes " +
      "FROM revisions WHERE has(JSONExtract({keys:String},'Array(String)'), key)",
      List(SnapshotTable.under("revisions", Rev.name, names.toList)), List("keys" -> packed(names.map(Json.fromString))))
    complete(work.read(q) { r =>
      val cost = r.whole("cost")
      requireProof(cost > 0L)
      r.text("key") -> Revision(r.text("binding"), cost, r.whole("bytes"))
    }, names.toSet)
  }
  def revisions(work: Work, keys: Vector[RevisionKey]): Map[String, String] = revisionRows(work, keys).view.mapValues(_.binding).toMap

  def slots(view: ReadView, work: Work, source: StoredSource, gen: StoredGeneration, refs: Vector[ManifestSearch.Ref]): Map[Int, Slot] = {
    val asked = refs.map(_.slot).toSet
    requireProof(refs.size == asked.size && asked.nonEmpty && asked.size <= SnapshotTable.MaxPrefixes)
    val covered = Covers.replace("{slot:Int64}", "request.slot")
    val origins = gen.version.fold(refs.map(_.slot -> gen.id).toMap) { version =>
      val q = SnapshotQuery(s"SELECT request.slot AS wanted, key,s1,n1,n2,a1 FROM segments CROSS JOIN " +
        s"(SELECT arrayJoin(CAST(${numbered(asked)},'Array(Int64)')) AS slot) request WHERE n1 <= {version:Int64} " +
        s"AND n2 > {version:Int64} AND $covered LIMIT 2 BY wanted",
        List(SnapshotTable("segments", LSeg.name, LSeg.prefix(gen.lineage, Lane.sql))), List("version" -> Parameter.Whole(version.toLong)))
      complete(work.read(q) { r =>
        val segment = decode(LSegRow.value(Row(LSeg.name, r.text("key"), "", Columns.empty.copy(s1 = r.text("s1"), n1 = r.whole("n1"), n2 = r.whole("n2"), a1 = r.texts("a1")))))
        requireProof(segment.lineage == gen.lineage && segment.kind == Lane && segment.lo._1 == 0 &&
          (segment.hi == Points.Open || segment.hi._1 == 0) && (version != 0 || segment.origin == gen.id))
        r.whole("wanted").toInt -> segment.origin
      }, asked)
    }
    origins.toVector.filter(_._2 != gen.id).groupMap(_._2)(_._1).foreach { (from, slots) =>
      val ancestor = evidence(CohortRetirement.generation(view, gen.source, from)).getOrElse(mismatch())
      requireProof(ancestor.id == from && ancestor.source == gen.source && ancestor.published && ancestor.lineage == gen.lineage &&
        ancestor.profile == gen.profile && !ancestor.retired && ancestor.revision <= gen.revision && slots.max < ancestor.pieces &&
        ancestor.version.exists(v => v >= 0 && gen.version.exists(_ > v)))
      lineage(view, ancestor)
    }
    val prefixes = origins.map((at, id) => at -> BatchRow.of(gen.lineage, Lane, id))
    val q = SnapshotQuery(s"SELECT request.slot AS wanted, key,body,s1,s2,a1,a2 FROM batches CROSS JOIN " +
      "(SELECT pair.1 AS slot,pair.2 AS prefix FROM (SELECT arrayJoin(JSONExtract({choices:String},'Array(Tuple(Int64,String))')) AS pair)) request " +
      s"WHERE startsWith(key,request.prefix) AND $covered LIMIT 2 BY wanted",
      List(SnapshotTable.under("batches", Batch.name, prefixes.valuesIterator.toList.distinct)),
      List("choices" -> packed(prefixes.map((at, prefix) => Json.arr(Json.fromInt(at), Json.fromString(prefix))))))
    val batches = complete(work.read(q) { r =>
      val at = r.whole("wanted").toInt
      val row = Row(Batch.name, r.text("key"), r.text("body"), Columns.empty.copy(s1 = r.text("s1"), s2 = r.text("s2"), a1 = r.texts("a1"), a2 = r.texts("a2")))
      val b = decode(BatchRow.value(row))
      requireProof(BatchRow.row(b) == row && b.lineage == gen.lineage && b.kind == Lane && b.origin == origins(at) &&
        b.lo._1 == 0 && b.hi._1 == 0 && b.lo._2 >= 0 && holds(b, at) &&
        ClickHouseTransferSources.stageName(b.stage) && ClickHouseTransferSources.stageName(b.second))
      at -> b
    }, asked)
    val intended = refs.map(r => r.slot -> r.chunk.toString).toMap
    // Pin each staged read to its proved source and stage; LIMIT BY only bounds contradictory replies.
    val pieces = SnapshotQuery(s"SELECT ordinal AS wanted, JSONExtractString(value,'id') AS id, JSONExtractString(value,'sessionId') AS session, " +
      s"toInt64OrNull(cost) AS measured, length(value) AS bytes FROM ${ChronicleTables.Pieces.name} " +
      "WHERE namespace={owner:String} AND source={source:String} AND (ordinal,stage) IN " +
      "(SELECT arrayJoin(JSONExtract({choices:String},'Array(Tuple(UInt32,String))'))) AND stage IN (SELECT s1 FROM named_batches) LIMIT 2 BY wanted",
      List(SnapshotTable.under("named_batches", Batch.name, batches.valuesIterator.map(b => BatchRow.row(b).key).toList.distinct)),
      List("owner" -> Parameter.Text(source.owner), "source" -> Parameter.Text(source.id.toString),
        "choices" -> packed(batches.map((at, b) => Json.arr(Json.fromInt(at), Json.fromString(b.stage))))))
    complete(work.read(pieces) { r =>
      val at = r.whole("wanted").toInt
      requireProof(intended.get(at).contains(r.text("id")) && r.text("session") == source.id.toString)
      val cost = decode(r.whole("measured"))
      requireProof(cost > 0L)
      at -> Slot(batches(at), at, cost, r.whole("bytes"))
    }, asked)
  }

  /** The slots asked of one publication: its source and generation, and a reference for each slot. */
  final case class Wanted(source: StoredSource, gen: StoredGeneration, refs: Vector[ManifestSearch.Ref])
  private final case class Request(at: Int, group: Int, wanted: Wanted, ref: ManifestSearch.Ref) {
    def gen: StoredGeneration = wanted.gen
    def slot: Int = ref.slot
  }

  /** `slots` over several publications: the same three statements (the segments of the versions, the batches, the
    * staged postings), whatever the number of publications, so that what a restored Archive request meters to prove
    * the locators of its contributors does not grow with the publications that it names. The requests, a slot of a
    * publication each, are at most `SnapshotTable.MaxPrefixes`; the caller splits more. Every key predicate is the
    * total one of `slots`: a segment under one of the lineages' prefixes, a batch under one of the origins', a
    * posting by the whole of its key (namespace, source, stage, ordinal) and by a stage that a batch of the
    * statement names. */
  def slotsAcross(view: ReadView, work: Work, asked: Vector[Wanted]): Vector[Map[Int, Slot]] = {
    val requests = asked.zipWithIndex.flatMap((w, group) => w.refs.map(ref => (group, w, ref))).zipWithIndex
      .map { case ((group, w, ref), at) => Request(at, group, w, ref) }
    requireProof(requests.nonEmpty && requests.size <= SnapshotTable.MaxPrefixes)
    requireProof(asked.forall(w => w.refs.map(_.slot).distinct.size == w.refs.size) && asked.map(_.gen.source).distinct.size == asked.size)
    val covered = Covers.replace("{slot:Int64}", "request.slot")
    val byAt = requests.map(r => r.at -> r).toMap
    val versioned = requests.filter(_.gen.version.isDefined)
    val origins: Map[Int, UUID] = requests.filter(_.gen.version.isEmpty).map(r => r.at -> r.gen.id).toMap ++ (if (versioned.isEmpty) Map.empty[Int, UUID] else {
      val prefix = (r: Request) => LSeg.prefix(r.gen.lineage, Lane.sql)
      val q = SnapshotQuery("SELECT request.idx AS wanted, key,s1,n1,n2,a1 FROM segments CROSS JOIN " +
        "(SELECT pair.1 AS idx, pair.2 AS prefix, pair.3 AS version, pair.4 AS slot FROM " +
        "(SELECT arrayJoin(JSONExtract({choices:String},'Array(Tuple(UInt32,String,Int64,Int64))')) AS pair)) request " +
        s"WHERE startsWith(key,request.prefix) AND n1 <= request.version AND n2 > request.version AND $covered LIMIT 2 BY wanted",
        List(SnapshotTable.under("segments", LSeg.name, versioned.map(prefix).distinct.toList)),
        List("choices" -> packed(versioned.map(r => Json.arr(Json.fromInt(r.at), Json.fromString(prefix(r)),
          Json.fromLong(r.gen.version.getOrElse(mismatch()).toLong), Json.fromInt(r.slot))))))
      complete(work.read(q) { r =>
        val at = r.whole("wanted").toInt
        val gen = byAt.getOrElse(at, mismatch()).gen
        val segment = decode(LSegRow.value(Row(LSeg.name, r.text("key"), "", Columns.empty.copy(s1 = r.text("s1"), n1 = r.whole("n1"), n2 = r.whole("n2"), a1 = r.texts("a1")))))
        requireProof(segment.lineage == gen.lineage && segment.kind == Lane && segment.lo._1 == 0 &&
          (segment.hi == Points.Open || segment.hi._1 == 0) && (!gen.version.contains(0) || segment.origin == gen.id))
        at -> segment.origin
      }, versioned.map(_.at).toSet)
    })
    requests.filter(r => origins(r.at) != r.gen.id).groupBy(r => (r.group, origins(r.at))).foreach { case ((_, from), carried) =>
      val gen = carried.head.gen
      val ancestor = evidence(CohortRetirement.generation(view, gen.source, from)).getOrElse(mismatch())
      requireProof(ancestor.id == from && ancestor.source == gen.source && ancestor.published && ancestor.lineage == gen.lineage &&
        ancestor.profile == gen.profile && !ancestor.retired && ancestor.revision <= gen.revision && carried.map(_.slot).max < ancestor.pieces &&
        ancestor.version.exists(v => v >= 0 && gen.version.exists(_ > v)))
      lineage(view, ancestor)
    }
    val prefixes = requests.map(r => r.at -> BatchRow.of(r.gen.lineage, Lane, origins(r.at))).toMap
    val q = SnapshotQuery("SELECT request.idx AS wanted, key,body,s1,s2,a1,a2 FROM batches CROSS JOIN " +
      "(SELECT pair.1 AS idx, pair.2 AS slot, pair.3 AS prefix FROM (SELECT arrayJoin(JSONExtract({choices:String},'Array(Tuple(UInt32,Int64,String))')) AS pair)) request " +
      s"WHERE startsWith(key,request.prefix) AND $covered LIMIT 2 BY wanted",
      List(SnapshotTable.under("batches", Batch.name, prefixes.valuesIterator.toList.distinct)),
      List("choices" -> packed(requests.map(r => Json.arr(Json.fromInt(r.at), Json.fromInt(r.slot), Json.fromString(prefixes(r.at)))))))
    val batches = complete(work.read(q) { r =>
      val at = r.whole("wanted").toInt
      val forSlot = byAt.getOrElse(at, mismatch())
      val gen = forSlot.gen
      val row = Row(Batch.name, r.text("key"), r.text("body"), Columns.empty.copy(s1 = r.text("s1"), s2 = r.text("s2"), a1 = r.texts("a1"), a2 = r.texts("a2")))
      val b = decode(BatchRow.value(row))
      requireProof(BatchRow.row(b) == row && b.lineage == gen.lineage && b.kind == Lane && b.origin == origins(at) &&
        b.lo._1 == 0 && b.hi._1 == 0 && b.lo._2 >= 0 && holds(b, forSlot.slot) &&
        ClickHouseTransferSources.stageName(b.stage) && ClickHouseTransferSources.stageName(b.second))
      at -> b
    }, requests.map(_.at).toSet)
    val intended = requests.map(r => (r.wanted.source.id.toString, r.slot) -> r).toMap
    // Each posting is pinned to its proved source and stage; LIMIT BY only bounds contradictory replies.
    val pieces = SnapshotQuery(s"SELECT namespace AS owner, source AS origin, ordinal AS wanted, JSONExtractString(value,'id') AS id, JSONExtractString(value,'sessionId') AS session, " +
      s"toInt64OrNull(cost) AS measured, length(value) AS bytes FROM ${ChronicleTables.Pieces.name} " +
      "WHERE (namespace, source, stage, ordinal) IN (SELECT arrayJoin(JSONExtract({choices:String},'Array(Tuple(String,String,String,UInt32))'))) " +
      "AND stage IN (SELECT s1 FROM named_batches) LIMIT 2 BY namespace, source, ordinal",
      List(SnapshotTable.under("named_batches", Batch.name, batches.valuesIterator.map(b => BatchRow.row(b).key).toList.distinct)),
      List("choices" -> packed(requests.map(r => Json.arr(Json.fromString(r.wanted.source.owner), Json.fromString(r.wanted.source.id.toString),
        Json.fromString(batches(r.at).stage), Json.fromInt(r.slot))))))
    val postings = complete(work.read(pieces) { r =>
      val key = (r.text("origin"), r.whole("wanted").toInt)
      val request = intended.getOrElse(key, mismatch())
      requireProof(request.ref.chunk.toString == r.text("id") && r.text("session") == request.wanted.source.id.toString && r.text("owner") == request.wanted.source.owner)
      val cost = decode(r.whole("measured"))
      requireProof(cost > 0L)
      key -> Slot(batches(request.at), request.slot, cost, r.whole("bytes"))
    }, intended.keySet)
    asked.indices.map(group => requests.filter(_.group == group).map(r => r.slot -> postings((r.wanted.source.id.toString, r.slot))).toMap).toVector
  }
}
