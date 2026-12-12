package chronicle.storage.mongodb

import chronicle.EmbeddingLedger
import chronicle.storage.transfer.*
import chronicle.storage.transfer.Manifest.*
import com.mongodb.client.model.{Aggregates, Filters}
import java.nio.charset.StandardCharsets.UTF_8
import org.bson.BsonDocument
import org.bson.conversions.Bson
import ponygirls.mongodb.{Doc, MongoFailure, Query, ReadUnit, Stored}
import ponygirls.retrieval.ManifestSource
import ponygirls.retrieval.mongodb.{MongoManifestHistory, MongoManifestLedger}

/** Registry readback, not a transfer source or a serving surface. Control supplies the majority read unit,
  * verifies the whole head and catalog (including simple collation) and composes auxiliary blocks. No nested
  * snapshot, transfer rows, current deployment substitution or registry cache. */
private[mongodb] object MongoTransferRegistry {
  private val Ledger = new MongoManifestLedger(EmbeddingLedger.namespace)
  private val AdoptionRange = rangeOf(Key(Kind.Adoption, Vector(Part.Text(Ledger.namespace), Part.Num(1L))))
  private val NativeBytes = Bounds.Production.bytes
  // Bound FETCH too, even on a collection of near-document-limit rows not made by a registry writer.
  private val NativeCandidates = 16
  private val Size = "nativeBytes"
  private val KeyFragment = "keyFragment"
  private val IdType = "idType"
  private val StringType = "string"
  private val Descending = Doc("_id" -> Doc.int(-1))
  private val NativeId = Doc.text("$_id")
  private val NativeIdType = Doc("$type" -> NativeId)
  // One extra code point distinguishes an oversized, malformed change key from a valid prefix.
  private val ChangeKeyProbe = SpaceChanges.key(Long.MaxValue).length + 1
  private def sizeProjection(keyChars: Int, idsOnly: Boolean): Bson = {
    val payload = if (idsOnly) Doc("_id" -> NativeId) else Doc.text("$$ROOT")
    Aggregates.project(Doc("_id" -> Doc.int(0), Size -> Doc("$bsonSize" -> payload), IdType -> NativeIdType,
      KeyFragment -> Doc("$cond" -> Doc.array(Vector(Doc("$eq" -> Doc.array(Vector(NativeIdType, Doc.text(StringType)))),
        Doc("$substrCP" -> Doc.array(Vector(NativeId, Doc.int(0), Doc.int(keyChars)))), Doc.text(""))))))
  }

  final case class Measured(page: Page, candidates: Int, examinedBson: Long, fetchedBson: Long, canonicalPeak: Int, allocationCharge: Long, framed: Long)
  private final case class Sized(bytes: Long, range: Int)
  private final case class Native(admitted: Vector[Sized], more: Boolean, candidates: Int, examinedBson: Long)

  private def check(ok: Boolean, code: Refusal, kind: Kind, range: Option[Int] = None): Unit =
    if (!ok) throw TransferFailure(code, Some(kind), range)
  private def checked[A](kind: Kind)(f: => A): A = try f catch {
    case error: MongoFailure if error.kind == MongoFailure.Kind.StoredRow => throw TransferFailure(Refusal.InvalidRecord, Some(kind))
  }
  private def head(unit: ReadUnit, at: ExportWitness.Target, kind: Kind): Unit =
    check(at.head.target.backend == Backend.MongoDB && at.head.target == at.reservation.target && unit.head == at.head.generation, Refusal.TargetChanged, kind)
  private def registry(kind: Kind): Collection = kind match {
    case Kind.Space => Registry.spaces
    case Kind.Profile => Registry.profiles
    case Kind.OwnerTarget => Targets.collection
    case Kind.SpaceChange => SpaceChanges.collection
    case _ => throw TransferFailure(Refusal.InvalidRecord, Some(kind))
  }

  private def position(kind: Kind, after: Option[Cursor], at: ExportWitness.Target): Option[Key] = after.map { cursor =>
    try cursor.check(kind, at.snapshot) catch { case _: TransferFailure => throw TransferFailure(Refusal.InvalidCursor, Some(kind)) }
    cursor.position match {
      case CursorPosition.Keyset(last) => last
      case _ => throw TransferFailure(Refusal.InvalidCursor, Some(kind))
    }
  }
  private def adoptAfter(after: Option[Key]): Option[Long] = after.map(_.parts match {
    case Vector(Part.Text(namespace), Part.Num(n)) if namespace == Ledger.namespace && n > 0 => n
    case _ => throw TransferFailure(Refusal.InvalidCursor, Some(Kind.Adoption))
  })
  private def nativeKey(kind: Kind, key: Key, code: Refusal): String = key.parts match {
    case Vector(Part.Num(id)) if kind == Kind.SpaceChange && id > 0 => SpaceChanges.key(id)
    case Vector(Part.Text(id)) if kind != Kind.SpaceChange && key.kind == kind && id.length.toLong <= NativeBytes &&
      UTF_8.newEncoder().canEncode(id) && utf8(id).size.toLong <= NativeBytes => id
    case _ => throw TransferFailure(code, Some(kind))
  }
  private def ofText(text: String): Int =
    if (text.isEmpty) 0 else utf8(text.substring(0, Character.charCount(text.codePointAt(0)))).head & 255

  // These are also the actual statements explained by the owned-store cases.
  private[mongodb] def ordered(filter: Bson, ask: Int): Vector[Bson] =
    Vector(Aggregates.`match`(filter), Aggregates.sort(StoredKeys.ascending), Aggregates.limit(ask))
  private[mongodb] val sizes: Bson = sizeProjection(1, idsOnly = false)
  private[mongodb] def payload(filter: Bson): Vector[Bson] = ordered(filter, 1)

  private def seek(unit: ReadUnit, collection: Collection, kind: Kind, filter: Bson, bounds: Bounds,
    firstPage: Boolean, idsOnly: Boolean = false, lookup: Boolean = false): Native = {
    val in = collection.in(unit)
    // Mongo ranges bracket by BSON type. Without this census from the top of the index, a resume
    // after a text key would miss a bad `_id` which sorts after all strings. The first ascending
    // size probe detects a bad key below strings. As always, control checks the collection options.
    if (firstPage && !lookup) {
      val high = in.aggregate(Vector(Aggregates.sort(Descending), Aggregates.limit(1),
        Aggregates.project(Doc("_id" -> Doc.int(0), IdType -> NativeIdType))), None)
      check(high.forall(Stored(collection.name, _).text(IdType) == StringType), Refusal.InvalidRecord, kind)
    }
    val ask = math.min(bounds.records, NativeCandidates)
    // Reverse coverage never admits a user's login or credential as payload. If the server does
    // inspect whole documents, its document limit and this candidate cap bound that inspection separately.
    val size = if (idsOnly) sizeProjection(1, idsOnly = true)
      else if (kind == Kind.SpaceChange) sizeProjection(ChangeKeyProbe, idsOnly = false) else sizes
    val candidates = in.aggregate(ordered(filter, ask) :+ size, None).map { doc =>
      val row = Stored(collection.name, doc)
      check(row.text(IdType) == StringType, Refusal.InvalidRecord, kind)
      val fragment = row.text(KeyFragment)
      val range = if (kind == Kind.SpaceChange) rangeOf(Key(kind, Vector(Part.Num(SpaceChanges.decodeKey(fragment))))) else ofText(fragment)
      Sized(row.int(Size).toLong, range)
    }
    val max = if (idsOnly) bounds.bytes else NativeBytes
    var used = 0L
    val admitted = candidates.takeWhile { candidate =>
      val fits = candidate.bytes <= max - used
      if (fits) used += candidate.bytes
      fits
    }
    if (admitted.isEmpty && candidates.nonEmpty) throw TransferFailure(Refusal.Limit, Some(kind), Some(candidates.head.range))
    Native(admitted, admitted.size < candidates.size || candidates.size == ask, candidates.size, candidates.iterator.map(_.bytes).sum)
  }

  private def one(unit: ReadUnit, collection: Collection, kind: Kind, filter: Bson, candidate: Sized,
    budget: MongoTransferRegistryValues.Budget): BsonDocument = {
    budget.admitNative(kind, candidate.range, candidate.bytes)
    collection.in(unit).aggregate(payload(filter), None).headOption.getOrElse(throw TransferFailure(Refusal.TargetChanged, Some(kind)))
  }

  def page(unit: ReadUnit, at: ExportWitness.Target, kind: Kind, after: Option[Cursor], bounds: Bounds): Page =
    measured(unit, at, kind, after, bounds).page

  def measured(unit: ReadUnit, at: ExportWitness.Target, kind: Kind, after: Option[Cursor], bounds: Bounds): Measured = checked(kind) {
    head(unit, at, kind)
    val last = position(kind, after, at)
    if (kind == Kind.Adoption) {
      val prior = adoptAfter(last)
      val batch = MongoManifestHistory.seek(unit, Ledger, prior, math.min(bounds.records, NativeCandidates), NativeBytes)
      check(batch.rows.nonEmpty || !batch.more, Refusal.Limit, kind, Some(AdoptionRange))
      var ordinal = prior.getOrElse(0L)
      val budget = new MongoTransferRegistryValues.Budget
      budget.admitNative(kind, AdoptionRange, batch.nativeBytes)
      val rows = batch.rows.iterator.map { row =>
        check(ordinal < Long.MaxValue && row.ordinal == ordinal + 1, Refusal.InvalidDensity, kind, Some(AdoptionRange))
        ordinal = row.ordinal
        val adoption = row.adoption
        budget.admit(kind, AdoptionRange, 24L * row.document.length)
        Record.Adoption(Ledger.namespace, row.ordinal, adoption.manifest.id, Value.Opaque(utf8(row.document)),
          adoption.source == ManifestSource.Reported, adoption.adoptedAt)
      }
      finish(kind, after, at, bounds, rows, batch.more, batch.candidates, batch.examinedBytes, batch.nativeBytes, budget)
    } else {
      val collection = registry(kind)
      val filter = last.fold(Query.all.filter)(k => Filters.gt("_id", nativeKey(kind, k, Refusal.InvalidCursor)))
      val batch = seek(unit, collection, kind, filter, bounds, firstPage = last.isEmpty)
      val budget = new MongoTransferRegistryValues.Budget
      var fetched = 0L
      var nextFilter = filter
      // Only fetch a payload when it is this candidate's turn, in the same snapshot. Charge the
      // fetch before it happens, independently of any unconsumed neighbors in the sizing window.
      val rows = batch.admitted.iterator.map { candidate =>
        val doc = one(unit, collection, kind, nextFilter, candidate, budget)
        fetched += candidate.bytes
        nextFilter = Filters.gt("_id", Stored(collection.name, doc).id)
        val range = candidate.range
        kind match {
          case Kind.Space | Kind.Profile => MongoTransferRegistryValues.render(kind, collection, doc, range, budget).row
          case Kind.OwnerTarget =>
            val (owner, target) = Targets.decode(doc)
            check(target.epoch >= 0L, Refusal.InvalidRecord, kind, Some(range))
            Record.OwnerTarget(owner, target.profile, target.epoch)
          case Kind.SpaceChange =>
            val (n, c) = SpaceChanges.decode(doc)
            Record.SpaceChange(n, c.at, c.profile, c.space, c.earlierProfiles, c.owners, c.jobsEnded, c.jobsQueued,
              c.failuresCarried, c.runsContinued, c.chainsDropped)
          case _ => throw TransferFailure(Refusal.InvalidRecord, Some(kind))
        }
      }
      finish(kind, after, at, bounds, rows, batch.more, batch.candidates, batch.examinedBson, fetched, budget)
    }
  }

  private def finish(kind: Kind, after: Option[Cursor], at: ExportWitness.Target, bounds: Bounds,
    rows: Iterator[Record], more: Boolean, candidates: Int, examined: Long, fetched: => Long, budget: MongoTransferRegistryValues.Budget): Measured = {
    var framed = 0L
    var count = 0
    var cut = false
    val result = Vector.newBuilder[Record]
    while (!cut && rows.hasNext) {
      try {
        val row = rows.next()
        val bytes = encode(row).size.toLong
        val range = rangeOf(key(row))
        check(bytes <= bounds.bytes - framed, Refusal.Limit, kind, Some(range))
        budget.admit(kind, range, 16L * bytes)
        framed += bytes
        result += row
        count += 1
      } catch {
        case error: TransferFailure if error.code == Refusal.Limit && count > 0 => cut = true
      }
    }
    val records = result.result()
    val next = Option.when(more || cut)(Cursor(kind, at.snapshot, CursorPosition.Keyset(key(records.last))))
    val page = Page(records, next)
    page.check(kind, after, at.snapshot, bounds)
    Measured(page, candidates, examined, fetched, budget.peakCanonical, budget.allocated, framed)
  }

  /** A composer walks parents in order, then their reference grid. No discovery cursor that can advance
    * on an empty block page, no cross-unit cache, and no bytes derived from the supplied reference. */
  def block(unit: ReadUnit, at: ExportWitness.Target, parent: Key, field: ValueField, expected: ValueRef, offset: Long): Record.ValueBlock = {
    val kind = parent.kind
    checked(kind) {
      head(unit, at, kind)
      check((kind == Kind.Space || kind == Kind.Profile) && field == ValueField.Descriptor, Refusal.InvalidRecord, kind)
      check(expected.length > BlockBytes && offset >= 0L && offset < expected.length && offset % BlockBytes == 0L, Refusal.InvalidBytes, kind)
      val collection = registry(kind)
      val filter = Query.id(nativeKey(kind, parent, Refusal.InvalidRecord)).filter
      val batch = seek(unit, collection, kind, filter, Bounds(1, NativeBytes), firstPage = false, lookup = true)
      val candidate = batch.admitted.headOption.getOrElse(throw TransferFailure(Refusal.MissingLink, Some(kind)))
      val budget = new MongoTransferRegistryValues.Budget
      val raw = one(unit, collection, kind, filter, candidate, budget)
      val rendered = MongoTransferRegistryValues.render(kind, collection, raw, candidate.range, budget)
      check(key(rendered.row) == parent && rendered.reference.contains(expected), Refusal.InvalidBytes, kind)
      val length = math.min(expected.length - offset, BlockBytes.toLong).toInt
      Record.ValueBlock(parent, field, offset, rendered.canonical.slice(offset.toInt, offset.toInt + length))
    }
  }

  /** Forward links for the projected records. Only ids are read, so this does not materialize linked descriptors. */
  def validateProduct(unit: ReadUnit, row: Record): Unit = {
    def holds(collection: Collection, id: String): Boolean = collection.in(unit).first(Query.id(id).projected(ContentRows.only("_id"))).nonEmpty
    val closed = row match {
      case profile: Record.Profile => holds(Registry.spaces, profile.space)
      case target: Record.OwnerTarget => holds(Users.collection, target.owner) && holds(Registry.profiles, target.profile)
      case _ => true
    }
    check(closed, Refusal.MissingLink, row.kind, Some(rangeOf(key(row))))
  }

  /** Reverse coverage: every product user, including a disabled one, has one target. The outer readback
    * scans all targets in the other direction and `validateProduct` checks their forward links. */
  def checkProducts(unit: ReadUnit, at: ExportWitness.Target, after: Option[Bytes], bounds: Bounds): Option[Bytes] = checked(Kind.OwnerTarget) {
    head(unit, at, Kind.OwnerTarget)
    val cursor = after.map(raw => decodeCursor(new String(raw.toArray, UTF_8)))
    val last = position(Kind.User, cursor, at)
    val filter = last.fold(Query.all.filter)(k => Filters.gt("_id", nativeKey(Kind.User, k, Refusal.InvalidCursor)))
    val batch = seek(unit, Users.collection, Kind.OwnerTarget, filter, bounds, firstPage = last.isEmpty, idsOnly = true)
    val keys = if (batch.admitted.isEmpty) Vector.empty else Users.collection.in(unit).aggregate(
      ordered(filter, batch.admitted.size) :+ Aggregates.project(ContentRows.only("_id")), None)
    check(keys.size == batch.admitted.size, Refusal.TargetChanged, Kind.OwnerTarget)
    val owners = keys.map(Stored(Users.collection.name, _).id)
    if (owners.nonEmpty) {
      val target = Targets.collection
      val selection = Query(Filters.in("_id", owners*)).projected(ContentRows.only("_id")).limited(owners.size)
      val found = target.in(unit).all(selection).map(Stored(target.name, _).id).toSet
      owners.find(id => !found(id)).foreach(id => throw TransferFailure(Refusal.MissingLink, Some(Kind.OwnerTarget), Some(ofText(id))))
    }
    Option.when(batch.more)(utf8(encodeCursor(Cursor(Kind.User, at.snapshot, CursorPosition.Keyset(Key(Kind.User, Vector(Part.Text(owners.last))))))))
  }
}
