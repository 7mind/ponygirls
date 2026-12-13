package ponygirls.retrieval.mongodb

import java.util.{UUID, WeakHashMap}
import org.bson.{BsonDocument, BsonNull}
import ponygirls.mongodb.{Doc, MongoFailure, MongoLimits, MongoStore, ReadUnit, Stored}
import ponygirls.retrieval.{ManifestHead, ReadDeadline, RetrievalChecks, RetrievalError, RetrievalLayout, SourceAdmission, StageToken, UnavailableReason}
import scala.concurrent.duration.*
import scala.util.control.NonFatal

/** Physical evidence for an explicitly bound Manifest namespace, not a verification verdict. */
object MongoManifestReverse {
  final case class RowLimit(value: Int)
  final case class ByteBudget(value: Long)
  final case class FirstSlot(value: Int)
  final case class SlotCount(value: Int)
  final case class PageRequest(rows: RowLimit, bytes: ByteBudget, deadline: ReadDeadline = ReadDeadline.StoreDefault)

  final class HeadPosition private[MongoManifestReverse] (
      private[MongoManifestReverse] val namespace: String,
      private[MongoManifestReverse] val key: String)
  final class RangePosition private[MongoManifestReverse] (
      private[MongoManifestReverse] val token: StageToken,
      private[MongoManifestReverse] val head: ManifestHead,
      private[MongoManifestReverse] val key: String)

  final case class Head(installed: StageToken, head: ManifestHead, position: HeadPosition)
  final case class StoredRange(first: FirstSlot, count: SlotCount, position: RangePosition)

  /** Pass a unit from `MongoStore.read`. Each call materializes its result in that one snapshot. `after` is exclusive, and
    * only a successful empty result proves exhaustion: follow the last position even after a short page.
    * Positions belong to their namespace (heads) or exact installation (ranges); a mismatch is not EOF.
    * Excess or corrupt evidence fails the entire call with CapacityExceeded or Incomplete, respectively;
    * a timed-out read keeps a typed deadline failure.
    *
    * Positions do not pin a snapshot. On reopen the caller must rebind the occurrence, source,
    * incarnation, head and exact installed token; compare forward and reverse heads including EOF.
    * The caller checks coverage, gaps, overlap and surplus in the physical ranges, through an empty page.
    */
  trait Reader {
    def heads(unit: ReadUnit, namespace: MongoRetrieval, after: Option[HeadPosition], request: PageRequest): Vector[Head]
    def ranges(unit: ReadUnit, namespace: MongoRetrieval, token: StageToken, after: Option[RangePosition],
        request: PageRequest): Vector[StoredRange]
  }

  private val MaxRows = 1024
  private val MaxBytes = 2L * 1024 * 1024
  private val Layouts = MongoRetrieval.Layouts
  private val Staged = MongoRetrieval.Staged
  private val Ascending = StagedKeys.ascending
  private val HeadFields = fields("source", "encoded", "incarnation.epoch", "incarnation.live",
    "head.pin.version", "head.pin.id", "head.revision", "root")
  private val LifeFields = fields("epoch", "live")
  private val StageFields = fields("token.namespace", "token.source", "token.incarnation.epoch", "token.incarnation.live",
    "token.version", "token.id", "retired", "verified.sealed")
  private val VersionFields = fields("latest.namespace", "latest.source", "latest.incarnation.epoch", "latest.incarnation.live",
    "latest.version", "latest.id", "installed")
  private val RangeFields = fields("first", "count")
  private def fields(names: String*): BsonDocument = Doc(("_id" +: names).map(_ -> Doc.int(1))*)
  private val Size = Doc("$group" -> Doc("_id" -> BsonNull.VALUE, "rows" -> Doc("$sum" -> Doc.int(1)),
    "bytes" -> Doc("$sum" -> Doc("$toLong" -> Doc("$bsonSize" -> Doc.text("$$ROOT"))))))
  private val SizeReplyBytes = Encoded.bytes(Doc("_id" -> BsonNull.VALUE, "rows" -> Doc.int(0), "bytes" -> Doc.long(0L)))

  private def capacity(): Nothing = throw RetrievalError.unavailable(UnavailableReason.CapacityExceeded)
  private def incomplete(): Nothing = throw RetrievalError.unavailable(UnavailableReason.Incomplete)
  private def corruptUnless(ok: Boolean): Unit = if (!ok) incomplete()
  private def decode[A](work: => A): A = try work catch {
    case failure: MongoFailure if failure.kind == MongoFailure.Kind.StoredRow => incomplete()
    case failure: RetrievalError if failure.code == "invalid" => incomplete()
  }

  // Binary string interval. Since every directory ends in '/', replacing it with its immediate byte
  // successor bounds *all* suffixes, including empty, non-ASCII and suffixes above '~'.
  private def interval(prefix: String, after: Option[String]): BsonDocument =
    Doc("_id" -> Doc(after.fold("$gte" -> Doc.text(prefix))(key => "$gt" -> Doc.text(key)),
      "$lt" -> Doc.text(prefix.dropRight(1) + "0")))

  // OpenUnit keys have identity equality. The value holds only counters, never a borrow, cursor or session.
  private val unitScans = new WeakHashMap[ReadUnit, ScanBudget]()
  private def scansOn(unit: ReadUnit): ScanBudget = unitScans.synchronized {
    unitScans.computeIfAbsent(unit, _ => new ScanBudget)
  }
  private final class ScanBudget {
    private var documents = 0L
    private var keys = 0L
    def reserve(limit: Int, stopKeys: Int)(reserveReplayBytes: => Unit): Unit = synchronized {
      // The first reverse statement is a single layout-marker probe. Snapshot selection can discard
      // its first reply and replay it at the committed floor, even if the collection already exists.
      val replay = if (documents == 0L) 1L else 0L
      val nextDocuments = documents + limit + replay
      val nextKeys = keys + limit + stopKeys + 2L * replay
      if (nextDocuments > MongoStore.UnitDocuments || nextKeys > MongoStore.UnitIndexEntries) capacity()
      if (replay != 0L) reserveReplayBytes
      documents = nextDocuments
      keys = nextKeys
    }
  }

  private final class Page(unit: ReadUnit, request: PageRequest, nanoTime: () => Long) {
    RetrievalChecks(request.rows.value > 0 && request.bytes.value > 0L, "invalid", "invalid Manifest reverse page bounds")
    if (request.rows.value > MaxRows || request.bytes.value > MaxBytes) capacity()
    private val caller = request.deadline.start()
    private val store = ReadDeadline.within(unit.statementLimit.min(MongoLimits.production.unit), nanoTime).start()
    private var bytes = request.bytes.value
    private val scans = scansOn(unit)

    def checkTime(): Unit = { caller.check(); store.check() }
    private def within(): Option[FiniteDuration] = {
      val storeNanos = store.remainingNanos.get
      val left = caller.remainingNanos.fold(storeNanos)(nanos => math.min(nanos, storeNanos)).nanos
      if (left < 1.milli) throw RetrievalError.unavailable(UnavailableReason.DeadlineExceeded)
      Some(left)
    }
    private def charge(amount: Long): Unit = {
      if (amount > bytes) capacity()
      bytes -= amount
    }
    def seek(collection: String, filter: BsonDocument, limit: Int, projection: Option[BsonDocument], stopKeys: Int = 1): Vector[BsonDocument] = {
      val steps = Vector(Doc("$match" -> filter), Doc("$sort" -> Ascending), Doc("$limit" -> Doc.int(limit))) ++
        projection.map(p => Doc("$project" -> p))
      val rows = unit.in(collection)
      def read(stages: Vector[BsonDocument]): Vector[BsonDocument] = {
        val remaining = within()
        scans.reserve(limit, stopKeys) {
          // Admit the discarded summary as well as the one that may reach the reader.
          if (bytes < 2L * SizeReplyBytes) capacity()
          charge(SizeReplyBytes)
        }
        val result = try rows.aggregate(stages, remaining) catch {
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

    def point(collection: String, key: String, projection: Option[BsonDocument]): Stored = {
      val raw = seek(collection, Doc("_id" -> Doc.text(key)), 1, projection).headOption.getOrElse(incomplete())
      val row = Stored(collection, raw)
      decode { corruptUnless(row.id == key) }
      row
    }

    def anchors(keys: Vector[String], projection: BsonDocument): Map[String, Stored] = keys match {
      case Vector() => Map.empty
      case Vector(key) => Map(key -> point(Staged, key, Some(projection)))
      case many =>
        val filter = Doc("_id" -> Doc("$in" -> Doc.texts(many)))
        // Disjoint point intervals can each examine a stop key, plus the end of the scan.
        val rows = seek(Staged, filter, many.size, Some(projection), stopKeys = many.size + 1)
        val found = rows.iterator.map(raw => Stored(Staged, raw)).map(s => s.id -> s).toMap
        corruptUnless(found.keySet == many.toSet)
        found
    }

    def bind(namespace: MongoRetrieval): Unit = {
      RetrievalChecks(namespace.layout == RetrievalLayout.Manifest, "config", "an explicit Manifest namespace is required")
      // Same explicit marker and exact rule as requireBound; no unbound-namespace occupancy scan.
      val layout = point(Layouts, MongoRetrieval.LayoutId, Some(fields(MongoRetrieval.LayoutField)))
      corruptUnless(layout.document.get(MongoRetrieval.LayoutField) == Doc.int(MongoRetrieval.Layout))
      val expected = StagedView.layoutRule(namespace.ns)
      corruptUnless(point(Layouts, expected.getString("_id").getValue, None).document == expected)
    }
  }

  private def installed(namespace: MongoRetrieval, keys: StagedKeys, row: Stored): Head = decode {
    val source = row.text("source")
    SourceAdmission.checkKey(source)
    val key = row.id
    corruptUnless(key == keys.head(source) && row.text("encoded") == Keys.base64(source))
    val life = StagedDocuments.life(row.nested("incarnation"))
    val head = StagedDocuments.head(row.nested("head"))
    StagedView.valid(head)
    val root = row.text("root")
    // Stage IDs are issued by the writer; in particular a forged root cannot contain a directory delimiter.
    val canonicalRoot = try UUID.fromString(root).toString catch { case _: IllegalArgumentException => incomplete() }
    corruptUnless(life.live && life.epoch >= 0L && root == canonicalRoot && root == head.pin.id)
    Head(StageToken(namespace.namespace, source, life, head.pin.version, root), head, new HeadPosition(namespace.namespace, key))
  }

  private def proveInstallations(page: Page, keys: StagedKeys, tokens: Vector[StageToken]): Unit = decode {
    val lives = page.anchors(tokens.map(t => keys.life(t.source)), LifeFields)
    val stages = page.anchors(tokens.map(keys.stage), StageFields)
    val versions = page.anchors(tokens.map(keys.version), VersionFields)
    tokens.foreach { token =>
      val life = lives(keys.life(token.source))
      val stage = stages(keys.stage(token))
      val version = versions(keys.version(token))
      corruptUnless(StagedDocuments.life(life) == token.incarnation && StagedDocuments.stageToken(stage.nested("token")) == token &&
        !stage.flag("retired") && stage.nested("verified").flag("sealed") && version.flag("installed") &&
        StagedDocuments.stageToken(version.nested("latest")) == token)
    }
  }

  /** The read-only implementation; it opens no session and binds no rule. */
  val reader: Reader = readerWithClock(() => System.nanoTime())

  private[mongodb] def readerWithClock(nanoTime: () => Long): Reader = new Reader {
    override def heads(unit: ReadUnit, namespace: MongoRetrieval, after: Option[HeadPosition], request: PageRequest): Vector[Head] = {
      val page = new Page(unit, request, nanoTime)
      corruptUnless(after.forall(_.namespace == namespace.namespace))
      page.bind(namespace)
      val keys = new StagedKeys(namespace.ns)
      var previous = after.map(_.key)
      val result = page.seek(Staged, interval(keys.headPrefix, previous), request.rows.value, Some(HeadFields)).map { raw =>
        val found = installed(namespace, keys, Stored(Staged, raw))
        corruptUnless(previous.forall(_ < found.position.key))
        previous = Some(found.position.key)
        found
      }
      proveInstallations(page, keys, result.map(_.installed))
      page.checkTime()
      result
    }

    override def ranges(unit: ReadUnit, namespace: MongoRetrieval, token: StageToken, after: Option[RangePosition],
        request: PageRequest): Vector[StoredRange] = {
      val page = new Page(unit, request, nanoTime)
      corruptUnless(token.namespace == namespace.namespace && after.forall(_.token == token))
      SourceAdmission.checkKey(token.source)
      page.bind(namespace)
      val keys = new StagedKeys(namespace.ns)
      val current = installed(namespace, keys, page.point(Staged, keys.head(token.source), Some(HeadFields)))
      corruptUnless(current.installed == token && after.forall(_.head == current.head))
      proveInstallations(page, keys, Vector(token))
      var previous = after.map(_.key)
      val result = page.seek(Staged, interval(keys.ranges(token.id), previous), request.rows.value, Some(RangeFields)).map { raw => decode {
        val row = Stored(Staged, raw)
        val first = row.int("first")
        val count = row.int("count")
        val key = row.id
        corruptUnless(first >= 0 && count > 0 && first.toLong + count <= Int.MaxValue && key == keys.range(token.id, first) &&
          previous.forall(_ < key))
        previous = Some(key)
        StoredRange(FirstSlot(first), SlotCount(count), new RangePosition(token, current.head, key))
      } }
      page.checkTime()
      result
    }
  }
}
