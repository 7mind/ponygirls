package ponygirls.retrieval.mongodb

import java.util.{UUID, WeakHashMap}
import org.bson.{BsonDocument, BsonNull}
import ponygirls.mongodb.{Doc, MongoFailure, MongoLimits, MongoStore, ReadUnit, Stored}
import ponygirls.retrieval.{Incarnation, ManifestHead, ReadDeadline, RetrievalChecks, RetrievalError, RetrievalLayout, SourceAdmission, StageToken, UnavailableReason}
import ponygirls.retrieval.mongodb.MongoManifestReverse.{ByteBudget, FirstSlot, PageRequest, RangePosition, RowLimit, SlotCount}
import scala.concurrent.duration.*
import scala.util.control.NonFatal

/** Physical evidence for the readback of an import into an explicitly bound Manifest namespace. It reads; it neither
  * verifies an import nor decides what an import should have written. Everything it returns is materialized: no
  * borrow, cursor or session outlives a call. The consumer compares the facts with its own frozen witness.
  *
  * What it adds to the forward readers (which start from sources and installed heads and compare dense samples):
  *  - [[Reader.lives]]: the stored life rows by a strict exclusive physical seek: a life without an installed head and
  *    a purged life are rows like the rest. The source is decoded from the stored key by validated canonical decoding,
  *    never taken from an expected source. [[Reader.life]] tells a stored row from the initial incarnation that the
  *    forward readers report for a source that has none.
  *  - [[Reader.ranges]]: the physical ranges of the installed root (through [[MongoManifestReverse]]), checked against the
  *    caller's token, whole head and declared count on every call, with the end that an empty physical page attests.
  *  - [[Reader.addresses]]: for each chunk of a window of logical slots, the physical address that the retrieval of
  *    that chunk by id uses, compared with the address resolved independently through the ranges and the pieces.
  *
  * Bounds. Every call is bounded by its [[PageRequest]] and all calls on one borrowed unit, together with those of
  * [[MongoManifestReverse]] that this object makes, share ONE account of the unit's work: [[UnitDocuments]] documents
  * and [[UnitIndexEntries]] index entries (the store's write ceiling, applied to reads) and [[UnitBytes]] bytes. A call
  * that would go beyond it, or beyond its own rows or bytes, fails whole with `CapacityExceeded` before sending anything
  * it cannot afford; an expired caller or store time fails `DeadlineExceeded`; evidence that is not as written fails
  * `Incomplete`. Nothing is exhaustion but a successful empty page. The account lives in this object, not in the unit:
  * calls of [[MongoManifestReverse]] made directly on the same unit are counted by that reader's own account only.
  *
  * Positions do not pin a snapshot. Across borrows the caller rebinds source, incarnation, head and installed token
  * (every call here does, against the stored rows) and decides what a difference means. */
object MongoManifestImportEvidence {
  /** A slot of a version's dense logical order. */
  final case class LogicalSlot(value: Int)
  /** A slot within one origin's physical pieces; a carried range starts at its offset, not at 0. */
  final case class PhysicalSlot(value: Int)
  /** The identity of the physical origin that holds pieces. */
  final case class OriginId(value: String)
  /** The bytes and time a point read may use. */
  final case class Bound(bytes: ByteBudget, deadline: ReadDeadline = ReadDeadline.StoreDefault)

  final class LifePosition private[MongoManifestImportEvidence] (
      private[MongoManifestImportEvidence] val namespace: String,
      private[MongoManifestImportEvidence] val key: String)

  /** One stored life row. `incarnation.live == false` is a purged (detached) life. */
  final case class StoredLife(source: String, incarnation: Incarnation, position: LifePosition)

  enum LifeState {
    /** A row is stored, even where it equals [[Incarnation.Initial]]. */
    case Stored(incarnation: Incarnation)
    /** No row: the forward readers report [[Incarnation.Initial]] for this source by default. */
    case InitialByDefault
  }

  /** What the caller expects of the installed root: its own frozen witness. Compared with the stored rows, never
    * completed from them. */
  final case class RangeBinding(token: StageToken, head: ManifestHead, declared: SlotCount)

  final case class RangeFact(first: FirstSlot, count: SlotCount)

  enum Fault {
    /** The next range starts after the end of the cover so far, before the declared end. */
    case Gap(expected: FirstSlot, found: FirstSlot)
    /** The next range starts inside the cover so far. */
    case Overlap(expected: FirstSlot, found: FirstSlot)
    /** A range lies, or reaches, beyond the declared end. */
    case Surplus(first: FirstSlot, count: SlotCount)
  }

  /** What the ranges read so far (in this call and the calls before it) show. Only `Exact` certifies the declared end,
    * and only the call that read an empty physical page can return it. */
  enum Coverage {
    /** The ranges so far tile `[0, through)` exactly and nothing was read after them yet. */
    case Open(through: SlotCount)
    /** An empty page follows a cover of exactly the declared count. */
    case Exact
    /** An empty page follows a cover that stops before the declared count. */
    case Short(through: SlotCount)
    /** The first fault found; later pages cannot repair it. */
    case Faulted(fault: Fault)
  }

  final class RangeCursor private[MongoManifestImportEvidence] (
      private[MongoManifestImportEvidence] val binding: RangeBinding,
      private[MongoManifestImportEvidence] val after: RangePosition,
      private[MongoManifestImportEvidence] val through: Int,
      private[MongoManifestImportEvidence] val fault: Option[Fault])

  /** `exhausted` is true exactly when this call read an empty physical page after its cursor. `cursor` is where to
    * continue (also after an empty page); it is None only while nothing was read yet. */
  final case class RangePage(ranges: Vector[RangeFact], coverage: Coverage, exhausted: Boolean, cursor: Option[RangeCursor])

  final case class AddressWindow(first: LogicalSlot, count: SlotCount)

  enum Marker {
    /** The stored by-id address names the independently resolved origin and physical slot. */
    case Agrees
    /** No by-id address row exists for the chunk's id in this root. */
    case Missing
    /** A well-formed by-id address row names another origin or slot than the one the chunk occupies. */
    case Elsewhere(origin: OriginId, slot: PhysicalSlot)
  }

  /** One visited chunk: where the ranges and offsets put it, and what the by-id address says. */
  final case class ChunkAddress(logical: LogicalSlot, chunk: String, origin: OriginId, physical: PhysicalSlot, marker: Marker) {
    def agrees: Boolean = marker == Marker.Agrees
  }

  trait Reader {
    /** The life row of one source: stored, or absent (initial by default). */
    def life(unit: ReadUnit, namespace: MongoRetrieval, source: String, bound: Bound): LifeState

    /** Up to `request.rows` stored life rows in physical key order after `after` (exclusive). An empty result is the end. */
    def lives(unit: ReadUnit, namespace: MongoRetrieval, after: Option[LifePosition], request: PageRequest): Vector[StoredLife]

    /** The next physical ranges of the installed root named by `binding`. The stored head must be exactly
      * `binding.head`, the root `binding.token.id` and its declared count `binding.declared`; otherwise `Incomplete`
      * (a replaced or retired installation is not an end). The first call has no cursor; a cursor of another binding is
      * `Incomplete`. */
    def ranges(unit: ReadUnit, namespace: MongoRetrieval, binding: RangeBinding, after: Option[RangeCursor],
        request: PageRequest): RangePage

    /** The address of each chunk of the window, in logical order, one element per slot (`request.rows` bounds the
      * window's count). The window must lie inside the declared count. Faults of the stored rows that make a slot
      * unresolvable are `Incomplete`; a by-id address that disagrees is an element, not an exception. */
    def addresses(unit: ReadUnit, namespace: MongoRetrieval, binding: RangeBinding, window: AddressWindow,
        request: PageRequest): Vector[ChunkAddress]
  }

  val UnitDocuments: Int = MongoStore.UnitDocuments
  val UnitIndexEntries: Int = MongoStore.UnitIndexEntries
  val UnitBytes: Long = 16L * 1024 * 1024
  val MaxRows: Int = StagedView.PageRows
  val MaxBytes: Long = 2L * 1024 * 1024
  /** The most key bytes one statement of exact keys carries. */
  private val KeyBatchBytes = 256 * 1024

  private val Layouts = MongoRetrieval.Layouts
  private val Staged = MongoRetrieval.Staged
  private val Ascending = StagedKeys.ascending
  private val Descending = Doc("_id" -> Doc.int(-1))
  private val LifeFields = fields("epoch", "live", "guard")
  private val HeadFields = fields("source", "encoded", "incarnation.epoch", "incarnation.live", "head.pin.version", "head.pin.id",
    "head.revision", "root", "identity.count")
  private val LeafFields = fields("first", "count", "origin", "offset")
  private val PartFields = fields("count", "references")
  private val PieceFields = fields("slot", "chunk")
  private val MarkerFields = fields("origin", "slot")
  private val Size = Doc("$group" -> Doc("_id" -> BsonNull.VALUE, "rows" -> Doc("$sum" -> Doc.int(1)),
    "bytes" -> Doc("$sum" -> Doc("$toLong" -> Doc("$bsonSize" -> Doc.text("$$ROOT"))))))
  private val SizeReplyBytes = Encoded.bytes(Doc("_id" -> BsonNull.VALUE, "rows" -> Doc.int(0), "bytes" -> Doc.long(0L)))
  private def fields(names: String*): BsonDocument = Doc(("_id" +: names).map(_ -> Doc.int(1))*)

  // What one MongoManifestReverse.ranges call reserves of its own account, from its documented accounting: six exact
  // point reads (layout marker, layout rule, head and three anchors) and the range seek, each statement sizing before
  // it reads, so twice; a point is 1 row + 1 stop key per statement, the seek `rows` + 1. The suite pins this against
  // the reverse reader's own boundary. The page's bytes are granted to it, not measured.
  private[mongodb] def reverseDocuments(rows: Int): Long = 2L * rows + 12L
  private[mongodb] def reverseKeys(rows: Int): Long = 2L * rows + 26L
  private[mongodb] def reverseBytes(rows: Int): Long = 256L * 1024 + 160L * rows

  private def capacity(): Nothing = throw RetrievalError.unavailable(UnavailableReason.CapacityExceeded)
  private def incomplete(): Nothing = throw RetrievalError.unavailable(UnavailableReason.Incomplete)
  private def corruptUnless(ok: Boolean): Unit = if (!ok) incomplete()
  private def decode[A](work: => A): A = try work catch {
    case failure: MongoFailure if failure.kind == MongoFailure.Kind.StoredRow => incomplete()
    case failure: RetrievalError if failure.code == "invalid" => incomplete()
    case _: IllegalArgumentException => incomplete()
  }
  private def canonicalId(text: String): Boolean =
    try UUID.fromString(text).toString == text catch { case _: IllegalArgumentException => false }

  // Binary string interval. Every directory ends in '/'; its immediate byte successor bounds all suffixes.
  private def interval(prefix: String, after: Option[String]): BsonDocument =
    Doc("_id" -> Doc(after.fold("$gte" -> Doc.text(prefix))(key => "$gt" -> Doc.text(key)), "$lt" -> Doc.text(prefix.dropRight(1) + "0")))

  /** The work a call may do on its unit, reserved whole before it sends anything: documents examined and index keys. */
  private[mongodb] final case class Cost(documents: Long, keys: Long) {
    def +(other: Cost): Cost = Cost(documents + other.documents, keys + other.keys)
  }
  private[mongodb] object Cost {
    /** A statement sizes before it reads, so it examines its rows twice; a seek also examines one key past its end. */
    def seek(limit: Int, stopKeys: Int = 1): Cost = Cost(2L * limit, 2L * (limit + stopKeys))
    val Point: Cost = seek(1)
    /** Exact keys in statements of at most their number each: in the worst case one statement for each key. */
    def exact(keys: Int): Cost = Cost(2L * keys, 6L * keys)
    val Bind: Cost = Point + Point
    def life: Cost = Bind + Point
    def lives(rows: Int): Cost = Bind + seek(rows)
    def ranges(rows: Int): Cost = Cost(reverseDocuments(rows), reverseKeys(rows)) + Point
    /** Layouts, head, life and the leaf holding the first slot; the leaves to the end, parts, pieces and addresses. */
    def addresses(count: Int): Cost = Bind + Point + Point + Point + seek(count + 1) + exact(count + 1) + exact(count) + exact(count)
  }

  // One account per borrowed unit (OpenUnit has identity equality). It holds counters only.
  private val accounts = new WeakHashMap[ReadUnit, Account]()
  private def accountOn(unit: ReadUnit): Account = accounts.synchronized { accounts.computeIfAbsent(unit, _ => new Account) }
  private final class Account {
    private var documents = 0L
    private var keys = 0L
    private var bytes = 0L
    private var started = false
    def remainingBytes: Long = synchronized(UnitBytes - bytes)
    /** Reserves a call's work whole; a refused reservation counts nothing. The unit's first statement may be replayed
      * by the snapshot at its committed floor, so the first reservation also holds one more document and two more
      * keys. Whether this was the first. */
    def reserve(cost: Cost): Boolean = synchronized {
      val replay = if (started) 0L else 1L
      val nextDocuments = documents + cost.documents + replay
      val nextKeys = keys + cost.keys + 2L * replay
      if (nextDocuments > UnitDocuments || nextKeys > UnitIndexEntries) capacity()
      documents = nextDocuments
      keys = nextKeys
      val first = !started
      started = true
      first
    }
    def spend(amount: Long): Unit = synchronized { bytes += amount }
  }

  private def checkRequest(request: PageRequest): Unit = {
    RetrievalChecks(request.rows.value > 0 && request.bytes.value > 0L, "invalid", "invalid Manifest import evidence bounds")
    if (request.rows.value > MaxRows || request.bytes.value > MaxBytes) capacity()
  }

  private final class Meter(unit: ReadUnit, request: PageRequest, plan: Cost, nanoTime: () => Long) {
    private val account = accountOn(unit)
    private val caller = request.deadline.start()
    private val store = ReadDeadline.within(unit.statementLimit.min(MongoLimits.production.unit), nanoTime).start()
    private val grant = math.min(request.bytes.value, account.remainingBytes)
    private var bytes = grant
    private var leftDocuments = plan.documents
    private var leftKeys = plan.keys
    // Reserved before anything is sent: a call that cannot afford its whole plan is refused whole. A unit's FIRST
    // call that is then refused for its byte budget keeps this reservation: the unit's count errs on the conservative
    // side for the calls that follow.
    if (account.reserve(plan)) {
      // The discarded first summary may be replayed; admit it as well as the one that reaches the reader.
      if (bytes < 2L * SizeReplyBytes) capacity()
      bytes -= SizeReplyBytes
    }
    /** Bytes of this call are spent in the account whether it ends or fails. */
    def close(): Unit = account.spend(grant - bytes)

    def checkTime(): Unit = { caller.check(); store.check() }
    def within(): FiniteDuration = {
      val storeNanos = store.remainingNanos.get
      val left = caller.remainingNanos.fold(storeNanos)(nanos => math.min(nanos, storeNanos)).nanos
      if (left < 1.milli) throw RetrievalError.unavailable(UnavailableReason.DeadlineExceeded)
      left
    }
    /** The caller's time left, for a nested reader that restarts the clock of the deadline it is given. */
    def remainingDeadline(): ReadDeadline = request.deadline match {
      case ReadDeadline.StoreDefault => ReadDeadline.StoreDefault
      case _ => ReadDeadline.within(within(), nanoTime)
    }
    private def charge(amount: Long): Unit = {
      if (amount > bytes) capacity()
      bytes -= amount
    }
    /** What a statement may examine comes out of the call's reservation; a plan that is too small is a refusal, never
      * work beyond it. */
    private def spendPlan(documents: Long, indexKeys: Long): Unit = {
      if (documents > leftDocuments || indexKeys > leftKeys) capacity()
      leftDocuments -= documents
      leftKeys -= indexKeys
    }
    /** The work a nested reader does under its own account, taken out of this call's reservation, and its bytes. */
    def nested(cost: Cost, granted: Long): Long = {
      if (granted > bytes) capacity()
      spendPlan(cost.documents, cost.keys)
      charge(granted)
      granted
    }

    def seek(collection: String, filter: BsonDocument, limit: Int, projection: BsonDocument, sort: BsonDocument = Ascending,
        stopKeys: Int = 1): Vector[BsonDocument] = {
      // A projection of nothing but the key is `_id` alone; a point whose whole row is its key is read unprojected.
      val steps = Vector(Doc("$match" -> filter), Doc("$sort" -> sort), Doc("$limit" -> Doc.int(limit))) ++
        Option.unless(projection.isEmpty)(Doc("$project" -> projection))
      val rows = unit.in(collection)
      def read(stages: Vector[BsonDocument]): Vector[BsonDocument] = {
        val remaining = within()
        spendPlan(limit, limit + stopKeys)
        val result = try rows.aggregate(stages, Some(remaining)) catch {
          case NonFatal(error) => checkTime(); throw error
        }
        checkTime()
        result
      }
      if (SizeReplyBytes > bytes) capacity()
      read(steps :+ Size) match {
        case Vector() => Vector.empty
        case Vector(summary) => decode {
          val cost = Stored(collection, summary)
          val n = cost.int("rows")
          val total = cost.long("bytes")
          corruptUnless(n > 0 && n <= limit && total > 0L)
          charge(SizeReplyBytes)
          charge(total)
          val found = read(steps)
          corruptUnless(found.size == n)
          found
        }
        case _ => incomplete()
      }
    }

    def point(collection: String, key: String, projection: BsonDocument): Option[Stored] =
      seek(collection, Doc("_id" -> Doc.text(key)), 1, projection).headOption.map { raw =>
        val row = Stored(collection, raw)
        decode { corruptUnless(row.id == key) }
        row
      }
    def required(collection: String, key: String, projection: BsonDocument): Stored = point(collection, key, projection).getOrElse(incomplete())

    /** Exact keys in as many statements as their number and encoded size need. With `all`, a missing key is `Incomplete`. */
    def exact(collection: String, wanted: Vector[String], projection: BsonDocument, all: Boolean): Map[String, Stored] = {
      val found = Map.newBuilder[String, Stored]
      var batch = Vector.empty[String]
      var size = 0L
      def flush(): Unit = if (batch.nonEmpty) {
        val keys = batch
        val rows = if (keys.size == 1) seek(collection, Doc("_id" -> Doc.text(keys.head)), 1, projection)
          else seek(collection, Doc("_id" -> Doc("$in" -> Doc.texts(keys))), keys.size, projection, stopKeys = keys.size + 1)
        // Disjoint point intervals can each examine a stop key, plus the end of the scan.
        val stored = rows.iterator.map(raw => Stored(collection, raw)).map(s => decode(s.id) -> s).toMap
        corruptUnless(stored.keySet.subsetOf(keys.toSet) && (!all || stored.keySet == keys.toSet))
        found ++= stored
        batch = Vector.empty
        size = 0L
      }
      wanted.distinct.foreach { key =>
        val encoded = key.getBytes(java.nio.charset.StandardCharsets.UTF_8).length.toLong + 16L
        if (encoded > KeyBatchBytes) capacity()
        if (batch.size == MaxRows || size + encoded > KeyBatchBytes) flush()
        batch = batch :+ key
        size += encoded
      }
      flush()
      found.result()
    }

    def bind(namespace: MongoRetrieval): Unit = {
      RetrievalChecks(namespace.layout == RetrievalLayout.Manifest, "config", "an explicit Manifest namespace is required")
      // The same explicit marker and exact rule as requireBound; no unbound-namespace occupancy scan.
      val layout = required(Layouts, MongoRetrieval.LayoutId, fields(MongoRetrieval.LayoutField))
      corruptUnless(layout.document.get(MongoRetrieval.LayoutField) == Doc.int(MongoRetrieval.Layout))
      val expected = StagedView.layoutRule(namespace.ns)
      corruptUnless(required(Layouts, expected.getString("_id").getValue, new BsonDocument()).document == expected)
    }

    /** The installed head row as the caller's witness names it: source, incarnation, whole head, root and declared count. */
    def installed(keys: StagedKeys, binding: RangeBinding): Unit = decode {
      val token = binding.token
      SourceAdmission.checkKey(token.source)
      val row = required(Staged, keys.head(token.source), HeadFields)
      val head = StagedDocuments.head(row.nested("head"))
      StagedView.valid(head)
      val identityCount = row.nested("identity").int("count")
      corruptUnless(row.text("source") == token.source && row.text("encoded") == Keys.base64(token.source) &&
        StagedDocuments.life(row.nested("incarnation")) == token.incarnation && token.incarnation.live &&
        row.text("root") == token.id && head == binding.head && head.pin.id == token.id && head.pin.version == token.version &&
        identityCount == binding.declared.value)
    }
  }

  /** The read-only implementation; it opens no session and binds no rule. */
  val reader: Reader = readerWithClock(() => System.nanoTime())

  private[mongodb] def readerWithClock(nanoTime: () => Long): Reader = new Reader {
    private val reverse = MongoManifestReverse.readerWithClock(nanoTime)

    /** `plan` checks the call's arguments and prices it; the unit's account holds its whole price before a statement is sent. */
    private def measured[A](unit: ReadUnit, request: PageRequest)(plan: => Cost)(work: Meter => A): A = {
      checkRequest(request)
      val meter = new Meter(unit, request, plan, nanoTime)
      try work(meter) finally meter.close()
    }

    override def life(unit: ReadUnit, namespace: MongoRetrieval, source: String, bound: Bound): LifeState = {
      measured(unit, PageRequest(RowLimit(1), bound.bytes, bound.deadline)) { SourceAdmission.checkKey(source); Cost.life } { meter =>
        meter.bind(namespace)
        val keys = new StagedKeys(namespace.ns)
        val found = meter.point(Staged, keys.life(source), LifeFields).map(row => decode(stored(namespace, keys, row, source)))
        meter.checkTime()
        found.fold[LifeState](LifeState.InitialByDefault)(life => LifeState.Stored(life.incarnation))
      }
    }

    // A stored life row: the source decoded from the key must re-encode to the key's own text, and the fields the
    // writer gives it must have the writer's types. The row is read through a projection of those fields (`LifeFields`):
    // a further field of a raw-written row is not seen here.
    private def stored(namespace: MongoRetrieval, keys: StagedKeys, row: Stored, expected: String): StoredLife = {
      val prefix = keys.life("")
      val key = row.id
      corruptUnless(key.startsWith(prefix))
      val tail = key.substring(prefix.length)
      val source = Keys.text(tail)
      SourceAdmission.checkKey(source)
      corruptUnless(Keys.base64(source) == tail && key == keys.life(source) && (expected.isEmpty || expected == source))
      val epoch = row.long("epoch")
      val live = row.flag("live")
      corruptUnless(epoch >= 0L && row.text("guard").nonEmpty)
      StoredLife(source, Incarnation(epoch, live), new LifePosition(namespace.namespace, key))
    }

    override def lives(unit: ReadUnit, namespace: MongoRetrieval, after: Option[LifePosition], request: PageRequest): Vector[StoredLife] =
      measured(unit, request) { corruptUnless(after.forall(_.namespace == namespace.namespace)); Cost.lives(request.rows.value) } { meter =>
        val keys = new StagedKeys(namespace.ns)
        val prefix = keys.life("")
        meter.bind(namespace)
        var previous = after.map(_.key)
        val result = meter.seek(Staged, interval(prefix, previous), request.rows.value, LifeFields).map { raw =>
          val found = decode(stored(namespace, keys, Stored(Staged, raw), ""))
          corruptUnless(previous.forall(_ < found.position.key))
          previous = Some(found.position.key)
          found
        }
        meter.checkTime()
        result
      }

    override def ranges(unit: ReadUnit, namespace: MongoRetrieval, binding: RangeBinding, after: Option[RangeCursor],
        request: PageRequest): RangePage = measured(unit, request) {
      RetrievalChecks(binding.declared.value >= 0, "invalid", "invalid declared slot count")
      corruptUnless(binding.token.namespace == namespace.namespace && after.forall(_.binding == binding))
      Cost.ranges(request.rows.value)
    } { meter =>
      val declared = binding.declared.value
      val rows = request.rows.value
      val granted = meter.nested(Cost(reverseDocuments(rows), reverseKeys(rows)), math.min(reverseBytes(rows), MaxBytes))
      val found = reverse.ranges(unit, namespace, binding.token, after.map(_.after),
        PageRequest(RowLimit(rows), ByteBudget(granted), meter.remainingDeadline()))
      val keys = new StagedKeys(namespace.ns)
      meter.installed(keys, binding)
      var through = after.fold(0)(_.through)
      var fault = after.flatMap(_.fault)
      val facts = found.map { range =>
        val first = range.first.value
        val count = range.count.value
        if (fault.isEmpty) {
          if (first < through) fault = Some(Fault.Overlap(FirstSlot(through), range.first))
          else if (first > through) fault = Some(
            if (through >= declared) Fault.Surplus(range.first, range.count) else Fault.Gap(FirstSlot(through), range.first))
          else if (first.toLong + count > declared) fault = Some(Fault.Surplus(range.first, range.count))
          else through = first + count
        }
        RangeFact(range.first, range.count)
      }
      meter.checkTime()
      val exhausted = found.isEmpty
      val coverage = fault match {
        case Some(f) => Coverage.Faulted(f)
        case None if !exhausted => Coverage.Open(SlotCount(through))
        case None if through == declared => Coverage.Exact
        case None => Coverage.Short(SlotCount(through))
      }
      val cursor = found.lastOption.map(last => new RangeCursor(binding, last.position, through, fault)).orElse(after)
      RangePage(facts, coverage, exhausted, cursor)
    }

    override def addresses(unit: ReadUnit, namespace: MongoRetrieval, binding: RangeBinding, window: AddressWindow,
        request: PageRequest): Vector[ChunkAddress] = measured(unit, request) {
      RetrievalChecks(window.first.value >= 0 && window.count.value > 0 && window.count.value <= request.rows.value &&
        window.first.value.toLong + window.count.value <= binding.declared.value, "invalid", "invalid address window")
      corruptUnless(binding.token.namespace == namespace.namespace)
      Cost.addresses(window.count.value)
    } { meter =>
      val first = window.first.value
      val count = window.count.value
      meter.bind(namespace)
      val keys = new StagedKeys(namespace.ns)
      meter.installed(keys, binding)
      val lifeRow = meter.required(Staged, keys.life(binding.token.source), LifeFields)
      corruptUnless(decode(StagedDocuments.life(lifeRow)) == binding.token.incarnation)
      val root = binding.token.id
      val end = first + count
      val leaves = decode {
        // The leaf holding `first` may start before it: the greatest range key at or below it. Then every leaf to `end`.
        val prefix = keys.ranges(root)
        val start = meter.seek(Staged, Doc("_id" -> Doc("$gte" -> Doc.text(prefix), "$lte" -> Doc.text(keys.range(root, first)))), 1,
          fields(), sort = Descending).headOption.map(raw => Stored(Staged, raw).id).getOrElse(incomplete())
        meter.seek(Staged, Doc("_id" -> Doc("$gte" -> Doc.text(start), "$lt" -> Doc.text(keys.range(root, end)))), count + 1, LeafFields)
          .map { raw =>
            val leaf = Stored(Staged, raw)
            val at = leaf.int("first")
            val n = leaf.int("count")
            val offset = leaf.int("offset")
            val origin = leaf.text("origin")
            corruptUnless(at >= 0 && n > 0 && n <= StagedView.PageRows && offset >= 0 && offset.toLong + n <= Int.MaxValue &&
              leaf.id == keys.range(root, at) && canonicalId(origin))
            Leaf(at, n, offset, origin)
          }
      }
      // Logical slot -> origin and physical slot, from the ranges alone.
      val placed = Vector.newBuilder[(Int, String, Int)]
      var next = first
      leaves.foreach { leaf =>
        val lo = math.max(leaf.first, first)
        val hi = math.min(leaf.first.toLong + leaf.count, end.toLong).toInt
        corruptUnless(lo == next && hi > lo)
        (lo until hi).foreach(slot => placed += ((slot, leaf.origin, leaf.offset + (slot - leaf.first))))
        next = hi
      }
      corruptUnless(next == end)
      val slots = placed.result()
      val parts = meter.exact(Staged, leaves.map(l => keys.part(l.origin)), PartFields, all = true)
      decode {
        leaves.foreach { leaf =>
          val part = parts(keys.part(leaf.origin))
          corruptUnless(leaf.offset.toLong + leaf.count <= part.int("count") && part.int("count") <= StagedView.PageRows && part.int("references") > 0)
        }
      }
      val pieces = meter.exact(Staged, slots.map((_, origin, slot) => keys.piece(origin, slot)), PieceFields, all = true)
      val chunks = decode {
        slots.map { (logical, origin, slot) =>
          val piece = pieces(keys.piece(origin, slot))
          val chunk = piece.text("chunk")
          corruptUnless(piece.int("slot") == slot && chunk.nonEmpty)
          chunk
        }
      }
      val markers = meter.exact(Staged, chunks.map(keys.seen(root, _)), MarkerFields, all = false)
      meter.checkTime()
      decode {
        slots.zip(chunks).map { case ((logical, origin, slot), chunk) =>
          val state = markers.get(keys.seen(root, chunk)).fold[Marker](Marker.Missing) { marker =>
            val (at, where) = (marker.text("origin"), marker.int("slot"))
            if (at == origin && where == slot) Marker.Agrees else Marker.Elsewhere(OriginId(at), PhysicalSlot(where))
          }
          ChunkAddress(LogicalSlot(logical), chunk, OriginId(origin), PhysicalSlot(slot), state)
        }
      }
    }

    private final case class Leaf(first: Int, count: Int, offset: Int, origin: String)
  }
}
