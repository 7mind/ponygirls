package chronicle.storage.mongodb

import cats.effect.IO
import cats.syntax.all.*
import chronicle.{EmbeddingLedger, EmbeddingSpaceChange, OwnerTarget, PostgresTransferFrozenBudget}
import chronicle.storage.transfer.*
import chronicle.storage.transfer.Manifest.*
import chronicle.storage.transfer.ImportClosure.*
import io.circe.Json
import java.nio.ByteBuffer
import java.nio.charset.{CharacterCodingException, StandardCharsets}
import java.time.Instant
import org.bson.BsonDocument
import ponygirls.mongodb.{Doc, MongoFailure, ReadUnit, WriteUnit}
import ponygirls.retrieval.{EmbeddingManifest, ManifestLedger, ManifestSource, RetrievalError}
import ponygirls.retrieval.mongodb.{MongoManifestLedger, MongoRetrieval}

private[mongodb] final class MongoTransferRegistryImport(bounds: Bounds) extends MongoTransferKindSeam {
  import MongoTransferKindSeam.*
  import MongoTransferRegistryImport.*
  private val ledger = new MongoManifestLedger(EmbeddingLedger.namespace)
  private val staged = new MongoTransferStage(ShapeBinding, _ => this)
  val family = FamilyOrder.Registry
  val kinds = Set(Kind.Adoption, Kind.Space, Kind.Profile, Kind.OwnerTarget, Kind.SpaceChange)
  val collections = Vector(Manifests, Registry.spaces, Registry.profiles, Targets.collection, SpaceChanges.collection)

  def stage(row: Record): NativeRow = NativeRow(MongoTransferRegistryImportRows.stage(row), Vector.empty)
  def restore(kind: Kind, native: BsonDocument): Record = MongoTransferRegistryImportRows.restore(kind, native)

  def cost(row: Record, input: FrozenRecord): IO[Cost] = located(row)(IO.defer {
    val measure = row match {
      case r: Record.Adoption =>
        val (_, _, document) = adoption(r)
        predecessor(r, input.source, bounds).map { prior =>
          adjacency(r, prior)
          room(r, stageBytes(r) + prior.fold(0L)(stageBytes))
          val size = AdoptionFixedBson + utf8(document).size.toLong
          val budget = nativeReadback(r, size)
          budget.admit(r.kind, rangeOf(key(r)), LedgerDocumentAllocation * document.length)
          costing(r, Manifests, size, budget)
        }
      case r if value(r).nonEmpty => descriptorCost(r, input)
      case r => IO {
        joinRoom(r, stageBytes(r), 0L)
        val (collection, doc) = native(r, None)
        val size = ContentRows.size(doc)
        costing(r, collection, size, nativeReadback(r, size))
      }
    }
    measure
  })

  /** Validate local inverses on the bound scratch. Control has already checked every typed forward link and reference. */
  def validate(view: StageView, row: Record, more: Option[Bytes]): Option[Bytes] = checked(row) {
    row match {
      case r if blockedDescriptor(r).nonEmpty && more.isEmpty =>
        // Control has just walked the same windows for hash/semantic closure. Recheck the native
        // inverse in a fresh bounded step, not by reading the whole value twice in that unit.
        Some(NativeInverse)
      case r if value(r).nonEmpty =>
        need(more == blockedDescriptor(r).map(_ => NativeInverse), Refusal.InvalidCursor, r)
        val budget = new MongoTransferRegistryValues.Budget
        val (collection, doc) = native(r, descriptor(r, view, budget))
        inverse(r, collection, doc, budget)
        None
      case r: Record.Adoption =>
        need(more.isEmpty, Refusal.InvalidCursor, r)
        adoption(r)
        val prior = if (r.position == 1) None else {
          val before = Option.when(r.position > 2)(adoptionKey(r.position - 2))
          view.next(Kind.Adoption, Vector(Part.Text(EmbeddingLedger.namespace)), before)
        }
        adjacency(r, prior)
        None
      case r =>
        need(more.isEmpty, Refusal.InvalidCursor, r)
        native(r, None)
        None
    }
  }

  def coverage(view: StageView, position: Option[Bytes]): Option[Bytes] = {
    val at = position.map { bytes =>
      val c = decodeCursor(decode(bytes, Refusal.InvalidCursor, Kind.OwnerTarget))
      c.check(Kind.OwnerTarget, view.binding)
      c.position match {
        case CursorPosition.Keyset(last @ Key(Kind.OwnerTarget, Vector(Part.Text(_)))) => last
        case _ => throw TransferFailure(Refusal.InvalidCursor, Some(Kind.OwnerTarget))
      }
    }
    val expected = view.next(Kind.User, Vector.empty, at.map(_.copy(kind = Kind.User))).map(key(_).copy(kind = Kind.OwnerTarget))
    val actual = view.next(Kind.OwnerTarget, Vector.empty, at).map(key)
    val next = try cover(CoverageStep(Kind.OwnerTarget, at, expected, actual))
    catch {
      case e: TransferFailure => throw TransferFailure(e.code, e.kind, expected.orElse(actual).map(rangeOf))
    }
    next.map(coverageCursor(view.binding, _))
  }

  def promote(unit: WriteUnit, view: StageView, row: Record, more: Option[Bytes]): Promotion = checked(row) {
    need(more.isEmpty, Refusal.InvalidCursor, row)
    row match {
      case r: Record.Adoption =>
        val (manifest, source, _) = adoption(r)
        val written = ledger.on(unit).adopt(manifest, source, r.adoptedAt)
        need(written.manifest == manifest && written.source == source && written.adoptedAt == r.adoptedAt, Refusal.InvalidRecord, r)
      case r: Record.OwnerTarget => Targets.insert(unit, r.owner, target(r))
      case r: Record.SpaceChange => SpaceChanges.insert(unit, r.id, change(r))
      case r =>
        val (collection, doc) = native(r, descriptor(r, view, new MongoTransferRegistryValues.Budget))
        collection.in(unit).insert(doc)
    }
    Promotion(None, Vector.empty)
  }

  def page(unit: ReadUnit, at: ExportWitness.Target, kind: Kind, after: Option[Cursor], limits: Bounds): Page = {
    // The ledger's size-first seek fetches its admitted native prefix as a batch. Keep that
    // prefix to one adoption: never allocate or parse the following manifest for this page.
    val requested = if (kind == Kind.Adoption) Bounds(1, limits.bytes) else limits
    val read = MongoTransferRegistry.page(unit, at, kind, after, requested)
    read.records.foreach(MongoTransferRegistry.validateProduct(unit, _))
    read
  }
  def productBlock(unit: ReadUnit, at: ExportWitness.Target, obligation: BlockObligation, offset: Long): Bytes =
    MongoTransferRegistry.block(unit, at, obligation.parent, obligation.field, obligation.ref, offset).bytes
  def checkProducts(unit: ReadUnit, at: ExportWitness.Target, after: Option[Bytes], limits: Bounds): Option[Bytes] =
    MongoTransferRegistry.checkProducts(unit, at, after, limits)

  private def stageBytes(row: Record): Long = ContentRows.size(MongoTransferStage.envelope(ShapeBinding, row, stage(row)))
  private def room(row: Record, size: Long): Unit = need(size <= bounds.bytes, Refusal.Limit, row)
  private def nativeReadback(row: Record, size: Long): MongoTransferRegistryValues.Budget = {
    val budget = new MongoTransferRegistryValues.Budget
    budget.admitNative(row.kind, rangeOf(key(row)), size)
    budget
  }
  private def costing(row: Record, collection: Collection, size: Long, budget: MongoTransferRegistryValues.Budget): Cost = {
    val framed = encode(row).size.toLong
    room(row, framed)
    // MongoTransferRegistry.finish charges the frame on top of the fetched BSON and any rendering work.
    budget.admit(row.kind, rangeOf(key(row)), FrameReadbackAllocation * framed)
    val continuation = row match {
      case r: Record.OwnerTarget => coverageCursor(ShapeBinding, key(r)).size
      case r if blockedDescriptor(r).nonEmpty => NativeInverse.size
      case _ => 0
    }
    Cost(1L, collection.entries.toLong, size, size, continuationBytes = continuation)
  }
  /** Stage reads include the control's forward probes. None of those probes materializes a blocked peer.
    * An exact oversized join would require a source lookup port; leave room for the
    * largest admissible linked rows rather than changing the frozen cursor or adding a staging index. */
  private def joinRoom(row: Record, focus: Long, windows: Long): Unit = {
    val forUser = maximumUserStage(bounds)
    val join = bounds.bytes - forUser
    val targetRoom = join / 8
    val profileRoom = join - targetRoom
    row match {
      case _: Record.Space => need(focus <= bounds.bytes / 2L, Refusal.Limit, row); room(row, focus + windows)
      case _: Record.Profile => need(focus <= profileRoom, Refusal.Limit, row); room(row, focus + windows + bounds.bytes / 2L)
      case _: Record.OwnerTarget => need(focus <= targetRoom, Refusal.Limit, row)
      case _ => room(row, focus)
    }
  }
  private def descriptorCost(row: Record, input: FrozenRecord): IO[Cost] = value(row) match {
    case Some(Value.Blocked(ValueForm.SemanticJson, ref)) =>
      val budget = new MongoTransferRegistryValues.Budget
      admitBlock(row, ref, budget)
      val offsets = (0L until ref.length by BlockBytes.toLong).toVector
      offsets.traverse(input.block(ValueField.Descriptor, _)).map { windows =>
        val (c, doc) = native(row, Some(materialize(row, ref, offsets.iterator.zip(windows.iterator), budget)))
        inverse(row, c, doc, budget)
        costing(row, c, ContentRows.size(doc), budget)
      }
    case Some(Value.SemanticJson(json)) => IO {
      val budget = new MongoTransferRegistryValues.Budget
      chargeText(row, json.noSpaces, budget)
      joinRoom(row, stageBytes(row), 0L)
      val (c, doc) = native(row, Some(json))
      inverse(row, c, doc, budget)
      costing(row, c, ContentRows.size(doc), budget)
    }
    case _ => IO.raiseError(failure(row, Refusal.InvalidRecord))
  }
  private def admitBlock(row: Record, ref: ValueRef, budget: MongoTransferRegistryValues.Budget): Unit = {
    need(ref.length > BlockBytes, Refusal.InvalidBytes, row)
    val count = (ref.length - 1L) / BlockBytes + 1L
    need(ref.length <= bounds.bytes && count < bounds.records, Refusal.Limit, row)
    val window = Record.ValueBlock(key(row), ValueField.Descriptor, 0L, Vector(0.toByte))
    val overhead = ContentRows.size(staged.document(window)) - 1L
    joinRoom(row, stageBytes(row), ref.length + count * overhead)
    budget.admit(row.kind, rangeOf(key(row)), ref.length * BlockWorkBytes)
  }
  private def descriptor(row: Record, view: StageView, budget: MongoTransferRegistryValues.Budget): Option[Json] = value(row).map {
    case Value.SemanticJson(json) => json
    case Value.Blocked(ValueForm.SemanticJson, ref) =>
      admitBlock(row, ref, budget)
      val offsets = 0L until ref.length by BlockBytes.toLong
      materialize(row, ref, offsets.iterator.map(at => at -> view.block(key(row), ValueField.Descriptor, at)), budget)
    case _ => throw failure(row, Refusal.InvalidRecord)
  }
  private def inverse(row: Record, collection: Collection, doc: BsonDocument, budget: MongoTransferRegistryValues.Budget): Unit = {
    val range = rangeOf(key(row))
    budget.admitNative(row.kind, range, ContentRows.size(doc))
    val rendered = MongoTransferRegistryValues.render(row.kind, collection, doc, range, budget)
    need(encode(row) == encode(rendered.row), Refusal.InvalidRecord, row)
  }
  private def materialize(row: Record, ref: ValueRef, windows: Iterator[(Long, Record.ValueBlock)], budget: MongoTransferRegistryValues.Budget): Json = {
    val hash = new ByteCheck(ref)
    val raw = new Array[Byte](ref.length.toInt)
    windows.foreach { (offset, b) =>
      need(b.parent == key(row) && b.field == ValueField.Descriptor && b.offset == offset, Refusal.InvalidBytes, row)
      hash.block(offset, b.bytes)
      b.bytes.copyToArray(raw, offset.toInt)
    }
    hash.finish()
    val text = decode(raw, Refusal.InvalidBytes, row.kind)
    chargeText(row, text, budget)
    val json = io.circe.parser.parse(text).getOrElse(throw failure(row, Refusal.InvalidBytes))
    need(canonicalJson(json).iterator.sameElements(raw.iterator), Refusal.InvalidBytes, row)
    json
  }
}

private[mongodb] object MongoTransferRegistryImport {
  private val NativeInverse: Bytes = Vector(0.toByte)
  private val ShapeBinding = Digest.hash(Vector.empty)
  private val Manifests = Collection(MongoRetrieval.Manifests, MongoRetrieval.Collections.toMap.apply(MongoRetrieval.Manifests).toVector)
  private val UTF8 = StandardCharsets.UTF_8
  // Chronicle's ledger namespace key, 64-digit id, source tag, microsecond timestamp and BSON
  // framing (including the document field's length): all fixed once the document octets are removed.
  private val AdoptionFixedBson = 168L
  // Allocation charges used by the registry reader for a ledger document's text and for each emitted frame.
  private val LedgerDocumentAllocation = 24L
  private val FrameReadbackAllocation = 16L
  private val BlockWorkBytes = 16L
  private val NanosPerMicro = 1000
  private val EmptyUser = Record.User("", "", false, "")
  private val Authority = new MongoTransferAuthority(Map.empty, None)
  private val BlankUser = Authority.stage(EmptyUser)
  private val BlankUserProduct = ContentRows.size(BlankUser.document)
  private val BlankUserStage = ContentRows.size(MongoTransferStage.envelope(ShapeBinding, EmptyUser, BlankUser))
  // Product BSON contains one copy of each text. The envelope at most quadruples it in hex (the id in
  // the primary and uniqueness keys, the login in the uniqueness alias). Preflight charges both copies.
  private val UserStageFactor = 5L
  private def maximumUserStage(bounds: Bounds): Long =
    ((UserStageFactor * (bounds.bytes - BlankUserProduct) + BlankUserStage) / (UserStageFactor + 1L)).min(bounds.bytes)

  private def failure(row: Record, code: Refusal): TransferFailure = TransferFailure(code, Some(row.kind), Some(rangeOf(key(row))))
  private def need(ok: Boolean, code: Refusal, row: Record): Unit = if (!ok) throw failure(row, code)
  private def locate(row: Record): PartialFunction[Throwable, Throwable] = {
    case e: TransferFailure if e.range.isEmpty => failure(row, e.code)
    case e: MongoFailure if e.kind == MongoFailure.Kind.StoredRow => failure(row, Refusal.InvalidRecord)
    case _: ArithmeticException | _: RetrievalError => failure(row, Refusal.InvalidRecord)
  }
  private def located[A](row: Record)(work: IO[A]): IO[A] = work.adaptError(locate(row))
  private def checked[A](row: Record)(work: => A): A = try work catch { case e if locate(row).isDefinedAt(e) => throw locate(row)(e) }
  private def decode(raw: Array[Byte], code: Refusal, kind: Kind): String =
    try UTF8.newDecoder().decode(ByteBuffer.wrap(raw)).toString
    catch { case _: CharacterCodingException => throw TransferFailure(code, Some(kind)) }
  private def decode(bytes: Bytes, code: Refusal, kind: Kind): String = decode(bytes.toArray, code, kind)
  private def adoptionKey(ordinal: Long): Key = Key(Kind.Adoption, Vector(Part.Text(EmbeddingLedger.namespace), Part.Num(ordinal)))
  private def predecessor(row: Record.Adoption, source: ExportView, bounds: Bounds): IO[Option[Record]] = {
    if (row.position == 1) IO.pure(None)
    else {
      val after = Option.when(row.position > 2)(Cursor(Kind.Adoption, source.witness.snapshot, CursorPosition.Keyset(adoptionKey(row.position - 2))))
      source.page(Kind.Adoption, after).map { page =>
        page.check(Kind.Adoption, after, source.witness.snapshot, bounds)
        page.records.headOption
      }
    }
  }
  private def adjacency(row: Record.Adoption, previous: Option[Record]): Unit = {
    need(if (row.position == 1) previous.isEmpty else previous.exists { case p: Record.Adoption =>
      p.namespace == row.namespace && p.position == row.position - 1L
      case _ => false
    }, Refusal.InvalidDensity, row)
    need(!previous.exists { case p: Record.Adoption => p.id == row.id; case _ => false }, Refusal.InvalidRecord, row)
  }
  private def adoption(row: Record.Adoption): (EmbeddingManifest, ManifestSource, String) = {
    need(row.namespace == EmbeddingLedger.namespace, Refusal.InvalidRecord, row)
    need(row.position > 0L && row.position < Long.MaxValue, Refusal.InvalidDensity, row)
    exactTime(row.adoptedAt, row)
    need(!row.adoptedAt.isBefore(ManifestLedger.FirstTime) && !row.adoptedAt.isAfter(ManifestLedger.LastTime), Refusal.InvalidRecord, row)
    val bytes = row.document match {
      case Value.Opaque(b) => b
      case _ => throw failure(row, Refusal.InvalidRecord)
    }
    need(bytes.size <= EmbeddingManifest.MaxBytes, Refusal.Limit, row)
    val text = decode(bytes, Refusal.InvalidBytes, row.kind)
    val manifest = EmbeddingManifest.parse(text)
    need(manifest.id == row.id && utf8(manifest.json.noSpaces) == bytes, Refusal.InvalidRecord, row)
    (manifest, if (row.reported) ManifestSource.Reported else ManifestSource.Declared, text)
  }
  private def exactTime(at: Instant, row: Record): Unit =
    need(at.getNano % NanosPerMicro == 0 && Doc.ofMicros(Doc.micros(at)) == at, Refusal.InvalidRecord, row)
  private def target(row: Record.OwnerTarget): OwnerTarget = {
    need(row.epoch >= 0L && row.epoch < Long.MaxValue, Refusal.InvalidRecord, row)
    OwnerTarget(row.profile, row.epoch)
  }
  private def change(row: Record.SpaceChange): EmbeddingSpaceChange.Record = {
    need(row.id > 0L && row.id < Long.MaxValue, Refusal.InvalidRecord, row)
    exactTime(row.changedAt, row)
    EmbeddingSpaceChange.Record(row.changedAt, row.profile, row.space, row.earlierProfiles, row.owners, row.jobsEnded, row.jobsQueued,
      row.failuresCarried, row.runsContinued, row.chainsDropped)
  }
  private def native(row: Record, json: Option[Json]): (Collection, BsonDocument) = {
    def descriptor = json.getOrElse(throw failure(row, Refusal.InvalidRecord))
    row match {
      case r: Record.Space => Registry.spaces -> Registry.spaceDocument(r.id, descriptor)
      case r: Record.Profile => Registry.profiles -> Registry.profileDocument(StoredProfile(r.id, r.space, r.policy, descriptor))
      case r: Record.OwnerTarget =>
        val expected = target(r)
        val doc = Targets.document(r.owner, expected)
        need(Targets.decode(doc) == (r.owner -> expected), Refusal.InvalidRecord, r)
        Targets.collection -> doc
      case r: Record.SpaceChange =>
        val expected = change(r)
        val doc = SpaceChanges.document(r.id, expected)
        need(SpaceChanges.decode(doc) == (r.id -> expected), Refusal.InvalidRecord, r)
        SpaceChanges.collection -> doc
      case _ => throw failure(row, Refusal.InvalidRecord)
    }
  }
  private def value(row: Record): Option[Value] = row match {
    case r: Record.Space => Some(r.descriptor)
    case r: Record.Profile => Some(r.descriptor)
    case _ => None
  }
  private def blockedDescriptor(row: Record): Option[ValueRef] = value(row).collect { case Value.Blocked(ValueForm.SemanticJson, ref) => ref }
  private def coverageCursor(binding: Digest, key: Key): Bytes = utf8(encodeCursor(Cursor(Kind.OwnerTarget, binding, CursorPosition.Keyset(key))))
  private def chargeText(row: Record, text: String, budget: MongoTransferRegistryValues.Budget): Unit = {
    val charge = PostgresTransferFrozenBudget.preflight(row.kind, text, window = false)
    budget.admit(row.kind, rangeOf(key(row)), charge.heap + BlockWorkBytes * charge.output)
  }
}
