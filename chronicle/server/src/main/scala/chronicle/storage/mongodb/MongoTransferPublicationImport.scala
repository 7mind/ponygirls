package chronicle.storage.mongodb

import cats.effect.IO
import chronicle.storage.transfer.{ExportView, ExportWitness, Refusal}
import chronicle.storage.transfer.ImportClosure.{BlockObligation, FamilyOrder}
import chronicle.storage.transfer.Manifest.*
import java.nio.ByteBuffer
import java.util.UUID
import org.bson.BsonDocument
import ponygirls.mongodb.{Query, ReadUnit, WriteUnit}

private[mongodb] final class MongoTransferPublicationImport(bounds: Bounds) extends MongoTransferKindSeam {
  import MongoTransferKindSeam.*
  import MongoTransferPublicationImportValues.*
  import MongoTransferPublicationImportCore as Core
  import MongoTransferPublicationImportTags as Tags
  import MongoTransferPublicationImportPieces as PiecesImport
  import MongoTransferPublicationImportFrozen.Intervals

  val family = FamilyOrder.Publication
  // 40 (flat staging) has no native inverse; 50 is not wire-eligible without it. Leave both
  // out of dispatch so the control refuses their nonempty summaries before opening any records.
  val kinds: Set[Kind] = Set(Kind.Generation, Kind.Interval, Kind.Passage, Kind.Span, Kind.Context, Kind.PublicationTag, Kind.LineageTag, Kind.Piece, Kind.PieceLink)
  val collections: Vector[Collection] = Vector(GenerationDocs.collection, PassageDocs.collection, SpanDocs.collection, Published.collection,
    TagCounts.counts.collection, PieceDocs.collection, SearchDocs.words, SearchDocs.vectors)
  override val groups = Map(Kind.Interval -> GroupLimit(2, MongoTransferPublicationCoreOrder.IntervalGroup, bounds.bytes),
    Kind.LineageTag -> GroupLimit(1, MongoTransferPublicationTags.GroupRows, bounds.bytes))
  private val NativeInverse: Bytes = Vector(0.toByte)

  def stage(row: Record): NativeRow = {
    val document = row.kind match {
      case Kind.Piece | Kind.PieceLink => MongoTransferPublicationImportPieceRows.stage(row)
      case _ => MongoTransferPublicationImportRows.stage(row)
    }
    NativeRow(document, Vector.empty)
  }
  def restore(kind: Kind, native: BsonDocument): Record = kind match {
    case Kind.Piece | Kind.PieceLink => MongoTransferPublicationImportPieceRows.restore(kind, native)
    case _ => MongoTransferPublicationImportRows.restore(kind, native)
  }
  private def stageBytes(row: Record): Long = ContentRows.size(MongoTransferStage.envelope(Shape, row, stage(row)))

  // Cache only a completed sparse census, not a cursor/read unit. Identity of the source handle ties it
  // to a single frozen walk; a new view gets a new census even when the freeze witness is the same.
  private final case class Frozen(core: Intervals, tags: Tags.Census, pieces: PiecesImport.Frozen)
  private var frozen = Option.empty[(java.lang.ref.WeakReference[ExportView], Frozen)]
  private def directory(source: ExportView): IO[Frozen] = IO.defer {
    synchronized(frozen.collect { case (ref, data) if ref.get() eq source => data }) match {
      case Some(found) => IO.pure(found)
      case None => (for {
        core <- MongoTransferPublicationImportFrozen.intervals(source, bounds, stageBytes)
        tags <- Tags.census(source, bounds, stageBytes, core.materialize(source, _, bounds))
        pieces <- PiecesImport.census(source, bounds, core, stageBytes)
      } yield Frozen(core, tags, pieces)).flatTap { data => IO {
        synchronized { frozen = Some(new java.lang.ref.WeakReference(source) -> data) }
      } }
    }
  }
  private def measured(row: Record, collection: Collection, doc: BsonDocument): Cost = {
    val bytes = ContentRows.size(doc)
    need(bytes + encode(row).size <= bounds.bytes, row, Refusal.Limit)
    val position = if (row.kind == Kind.Generation) MongoTransferPublicationImportCoverage.ContinuationBytes
      else if (hasBlocks(row)) NativeInverse.size else 0
    Cost(1L, collection.entries.toLong, bytes, bytes, continuationBytes = position)
  }
  private val NoProduct = Cost(0L, 0L, 0L, 0L)
  def cost(row: Record, input: FrozenRecord): IO[Cost] = IO.defer {
    row match {
      case r: Record.Generation =>
        need(r.retired || r.lineage.nonEmpty, r, Refusal.UnrepresentableStaging)
        directory(input.source).flatMap { order =>
          val history = r.lineage.toVector.flatMap(l => order.core.byParent.getOrElse(l.id, Vector.empty))
          val stageReads = r.lineage.flatMap(l => order.core.stageBytes.get(l.id)).getOrElse(0L)
          val tagReads = r.lineage.flatMap(l => order.tags.countStageBytes.get(l.id)).getOrElse(0L)
          val payloadReads = values(r).collect { case (_, Value.Blocked(_, ref)) => ref.length }.sum
          need(stageReads + payloadReads + stageBytes(r) <= bounds.bytes, r, Refusal.Limit)
          MongoTransferPublicationImportValues.frozen(r, input, bounds).flatMap { data =>
            val document = Core.generation(r, data.get(ValueField.Cut), Core.membership(r, history))
            val generation = measured(r, GenerationDocs.collection, document)
            order.core.heads.get(r.id.session).filter(_.id == r.id.id) match {
              case None => IO.pure(generation)
              case Some(head) => order.core.described(input.source, r, bounds).map { request =>
                need(stageReads + tagReads + payloadReads + stageBytes(r) <= bounds.bytes, r, Refusal.Limit)
                val scope = MongoTransferPublicationImportScope.versioned(r, document, head.owner, request, order.tags.scopeTags(r))
                val bytes = ContentRows.size(Published.document(scope))
                generation.copy(documents = generation.documents + 1L, indexEntries = generation.indexEntries + Published.collection.entries,
                  bsonBytes = generation.bsonBytes + bytes, largestDocument = generation.largestDocument.max(bytes))
              }
            }
          }
        }
      case r: Record.Interval => IO { Core.interval(r); NoProduct }
      case r: Record.Passage => MongoTransferPublicationImportValues.frozen(r, input, bounds).map { data => measured(r, PassageDocs.collection, Core.passage(r, data)) }
      // The physical passage ordinal is provided by its typed alias during validation and by its product
      // index during promotion. Keys.number is fixed width, so it does not affect the native charge.
      case r: Record.Span => IO(measured(r, SpanDocs.collection, Core.span(r, 0)))
      case r: Record.Context => IO(measured(r, SpanDocs.collection, Core.context(r)))
      case r: Record.Piece => directory(input.source).flatMap(_.pieces.cost(r, input, bounds))
      case _: Record.PieceLink => directory(input.source).as(NoProduct)
      case r: Record.PublicationTag => directory(input.source).as(NoProduct)
      case r: Record.LineageTag => directory(input.source).as(Tags.cost(r, bounds))
      case r => IO(fail(r, Refusal.UnrepresentableStaging))
    }
  }.adaptError(located(row))

  private def history(view: StageView, r: Record.Generation): Vector[Record.Interval] =
    r.lineage.filter(_ => !r.retired).toVector.flatMap { l =>
      SegmentKind.values.toVector.flatMap { lane =>
        view.group(Kind.Interval, Vector(Part.Id(l.id), Part.Num(lane.ordinal))).map {
          case i: Record.Interval => i
          case other => fail(other, Refusal.InvalidRecord)
        }
      }
    }
  private def generation(view: StageView, r: Record.Generation): BsonDocument =
    Core.generation(r, staged(r, view).get(ValueField.Cut), Core.membership(r, history(view, r)))
  private def passageOf(view: StageView, r: Record.Span): Record.Passage = view.get(Link.PassageId(r.origin, r.passage)).collect {
    case p: Record.Passage => p
  }.getOrElse(fail(r, Refusal.MissingLink))
  private def own(view: StageView, r: Record, origin: UUID, lane: chronicle.GenerationRows.Kind, point: Points.Point): Record.Generation = {
    import scala.math.Ordering.Implicits.*
    val gen = view.get(Link.Generation(origin)).collect { case g: Record.Generation => g }.getOrElse(fail(r, Refusal.MissingLink))
    need(!gen.retired, r, Refusal.InvalidRecord)
    val slice = Core.membership(gen, history(view, gen)).getOrElse(PublicationMembership.root(gen.id.id))
    need(slice.of(lane).exists(a => a.run.origin == origin && a.run.lo <= point && point < a.run.hi), r, Refusal.InvalidInterval)
    gen
  }

  def validate(view: StageView, row: Record, position: Option[Bytes]): Option[Bytes] = checked(row) {
    if (hasBlocks(row) && position.isEmpty) Some(NativeInverse)
    else {
      need(position == Option.when(hasBlocks(row))(NativeInverse), row, Refusal.InvalidCursor)
      row match {
        case r: Record.Generation => generation(view, r); ()
        case r: Record.Interval => Core.interval(r)
        case r: Record.Passage =>
          val gen = own(view, r, r.origin, chronicle.GenerationRows.Kind.Passage, (0, r.position.toLong))
          need(r.position.toLong < gen.passageCount, r, Refusal.InvalidDensity)
          Core.passage(r, staged(r, view)); ()
        case r: Record.Span =>
          val passage = passageOf(view, r)
          own(view, r, r.origin, chronicle.GenerationRows.Kind.Span, (passage.position, r.position))
          need(r.position < passage.spanCount, r, Refusal.InvalidDensity)
          Core.span(r, passage.position); ()
        case r: Record.Context =>
          own(view, r, r.origin, chronicle.GenerationRows.Kind.Context, (0, r.position))
          Core.context(r); ()
        case r: Record.Piece =>
          // Frozen cost verified the native codec with the bound registered space. The stage must
          // independently close its physical origin and positional link, not guess either from payload.
          own(view, r, r.id.origin, chronicle.GenerationRows.Kind.Piece, (0, r.id.ordinal.toLong))
          PiecesImport.link(view, r).foreach(l => need(l.position == r.id.ordinal, l, Refusal.MissingLink))
        case _: Record.PieceLink => () // Control closes both aliases; the piece's reverse lookup checked its ordinal.
        case r: Record.PublicationTag =>
          need(TagCounts.valid(r.tag), r, Refusal.InvalidRecord)
          val gen = view.get(Link.Generation(r.generation)).collect { case g: Record.Generation => g }
          need(gen.exists(g => !g.retired && g.lineage.nonEmpty), r, Refusal.MissingLink)
        case r: Record.LineageTag =>
          val gen = view.get(Link.Generation(r.lineage)).collect { case g: Record.Generation => g }
          need(gen.exists(g => !g.retired && g.lineage.exists(l => l.id == r.lineage && l.version == 0)), r, Refusal.MissingLink)
          Tags.cost(r, bounds); ()
        case r => fail(r, Refusal.UnrepresentableStaging)
      }
      None
    }
  }
  def coverage(view: StageView, position: Option[Bytes]): Option[Bytes] =
    MongoTransferPublicationImportCoverage.step(view, position, r =>
      Core.membership(r, history(view, r)).getOrElse(PublicationMembership.root(r.id.id)))

  private def promotedPassage(unit: ReadUnit, r: Record.Span): Int = {
    val collection = PassageDocs.collection
    val byId = PassageDocs.ofId(r.passage)
    val within = com.mongodb.client.model.Filters.and(byId.filter, Keys.under(Keys.id(r.origin)))
    val found = collection.in(unit).all(byId.copy(filter = within).projected(PassageDocs.identityFields).limited(2))
    need(found.nonEmpty, r, Refusal.MissingLink)
    need(found.size == 1, r, Refusal.Duplicate)
    PassageDocs.named(found.head)._2
  }
  def promote(unit: WriteUnit, view: StageView, row: Record, position: Option[Bytes]): Promotion = checked(row) {
    need(position.isEmpty, row, Refusal.InvalidCursor)
    row match {
      case r: Record.Generation =>
        val document = generation(view, r)
        GenerationDocs.collection.in(unit).insert(document)
        val source = Sources.get(unit, r.id.session).getOrElse(fail(r, Refusal.MissingLink))
        source.published.filter(_.generation == r.id.id).foreach { point =>
          need(r.lineage.exists(l => point == PublishedGeneration.Lineage(r.id.id, r.revision, l.id, l.version)) && !source.tombstone,
            r, Refusal.InvalidRecord)
          val revision = Revisions.collection.in(unit).first(Query.id(Revisions.key(r.id.session, r.revision)).projected(Revisions.describedFields))
            .getOrElse(fail(r, Refusal.MissingLink))
          Published.put(unit, MongoTransferPublicationImportScope.versioned(r, document, source.owner, Revisions.described(revision).request, Tags.scopeTags(view, r)))
        }
      case _: Record.Interval => () // Its binding is now part of its generation's native membership.
      case r: Record.Passage => PassageDocs.collection.in(unit).insert(Core.passage(r, staged(r, view)))
      case r: Record.Span => SpanDocs.collection.in(unit).insert(Core.span(r, promotedPassage(unit, r)))
      case r: Record.Context => SpanDocs.collection.in(unit).insert(Core.context(r))
      case r: Record.Piece =>
        val data = json(r, staged(r, view)(ValueField.Payload))
        val plan = MongoTransferPublicationPieces.checkedWrite(unit, r, data, PiecesImport.link(view, r))
        PieceWrite.insert(unit, Vector(plan))
      case _: Record.PieceLink => () // The piece already owns its positional link.
      case _: Record.PublicationTag => () // The own-origin inverse was checked by preflight.
      case r: Record.LineageTag => Tags.write(unit, r, bounds)
      case r => fail(r, Refusal.UnrepresentableStaging)
    }
    Promotion(None, Vector.empty)
  }

  // Only completed locator directories survive the reads that prepared them. An export at a different
  // native head never uses either directory, and direct generation and passage seeks need no directory.
  private val nativeCore = new MongoTransferPublicationCore()
  private var coreOrder = Option.empty[(ExportWitness.Target, MongoTransferPublicationCore)]
  private var tagOrder = Option.empty[(ExportWitness.Target, MongoTransferPublicationTags)]
  private def orderedCore(at: ExportWitness.Target): Option[MongoTransferPublicationCore] =
    synchronized(coreOrder.collect { case (`at`, reader) => reader })
  private def orderedTags(at: ExportWitness.Target): Option[MongoTransferPublicationTags] =
    synchronized(tagOrder.collect { case (`at`, reader) => reader })
  private def rememberCore(at: ExportWitness.Target, order: MongoTransferPublicationCoreOrder): MongoTransferPublicationCore = synchronized {
    val ready = new MongoTransferPublicationCore(Some(order.result()))
    coreOrder = Some(at -> ready)
    ready
  }
  private def rememberTags(at: ExportWitness.Target, order: MongoTransferPublicationTagsOrder): MongoTransferPublicationTags = synchronized {
    val ready = new MongoTransferPublicationTags(order.result())
    tagOrder = Some(at -> ready)
    ready
  }

  override def preparePage(at: ExportWitness.Target, kind: Kind, after: Option[Cursor], limits: Bounds)(
    held: (ReadUnit => Boolean) => IO[Boolean]): IO[Unit] = IO.defer {
    after.foreach(_.check(kind, at.snapshot))
    def finish(step: ReadUnit => Boolean)(ready: => Unit): IO[Unit] =
      held(step).flatMap(done => if (done) IO(ready) else IO.defer(finish(step)(ready)))
    kind match {
      case Kind.Interval | Kind.Span | Kind.Context if orderedCore(at).isEmpty =>
        val order = new MongoTransferPublicationCoreOrder(at)
        finish(order.step(_, at, limits)) { rememberCore(at, order); () }
      case Kind.PublicationTag | Kind.LineageTag if orderedTags(at).isEmpty =>
        val order = new MongoTransferPublicationTagsOrder(at, MongoTransferPublicationTagsOrder.DirectoryBytes)
        finish(order.step(_, at, limits)) { rememberTags(at, order); () }
      case _ => IO.unit
    }
  }

  // The independent closure sweep still inventories the whole product at the witnessed head.
  private var product = Option.empty[ProductSweep]
  private enum ReadPhase { case CoreOrder, CoreCoverage, TagsOrder, TagsCoverage, PiecesCoverage, Done }
  private final class ProductSweep(val at: ExportWitness.Target) {
    val order = new MongoTransferPublicationCoreOrder(at)
    val tagOrder = new MongoTransferPublicationTagsOrder(at, MongoTransferPublicationTagsOrder.DirectoryBytes)
    var reader = Option.empty[MongoTransferPublicationCore]
    var tags = Option.empty[MongoTransferPublicationTags]
    var phase = ReadPhase.CoreOrder
    var step = 0L
  }
  private def ticket(step: Long): Bytes = ByteBuffer.allocate(8).putLong(step).array().toVector
  def checkProducts(unit: ReadUnit, at: ExportWitness.Target, after: Option[Bytes], limits: Bounds): Option[Bytes] = synchronized {
    val sweep = if (after.isEmpty) {
      val current = new ProductSweep(at); product = Some(current); current
    } else product.filter(p => p.at == at && after.exists(_.startsWith(ticket(p.step))))
      .getOrElse(MongoTransferPublicationCore.refuse(Refusal.InvalidCursor, Kind.Generation))
    import ReadPhase.*
    val previous = after.filter(_.size > 8).map(_.drop(8))
    sweep.step += 1
    def continue(bytes: Bytes = Vector.empty): Option[Bytes] = Some(ticket(sweep.step) ++ bytes)
    sweep.phase match {
      case CoreOrder =>
        if (sweep.order.step(unit, at, limits)) {
          sweep.reader = Some(rememberCore(at, sweep.order))
          sweep.phase = CoreCoverage
        }
        continue()
      case CoreCoverage => sweep.reader.get.checkProducts(unit, at, previous, limits) match {
        case Some(next) => continue(next)
        case None => sweep.phase = TagsOrder; continue()
      }
      case TagsOrder =>
        if (sweep.tagOrder.step(unit, at, limits)) {
          sweep.tags = Some(rememberTags(at, sweep.tagOrder))
          sweep.phase = TagsCoverage
        }
        continue()
      case TagsCoverage => sweep.tags.get.checkProducts(unit, at, previous, limits) match {
        case Some(next) => continue(next)
        case None => sweep.phase = PiecesCoverage; continue()
      }
      case PiecesCoverage => MongoTransferPublicationPieces.checkProducts(unit, at, previous, limits) match {
        case Some(next) => continue(next)
        case None => sweep.phase = Done; None
      }
      case Done => MongoTransferPublicationCore.refuse(Refusal.InvalidCursor, Kind.Generation)
    }
  }
  def page(unit: ReadUnit, at: ExportWitness.Target, kind: Kind, after: Option[Cursor], limits: Bounds): Page = kind match {
    case Kind.PublicationTag | Kind.LineageTag =>
      orderedTags(at).getOrElse(MongoTransferPublicationCore.refuse(Refusal.NotReady, kind)).page(unit, at, kind, after, limits)
    case Kind.Piece | Kind.PieceLink => MongoTransferPublicationPieces.page(unit, at, kind, after, limits)
    case Kind.Interval | Kind.Span | Kind.Context =>
      orderedCore(at).getOrElse(MongoTransferPublicationCore.refuse(Refusal.NotReady, kind)).page(unit, at, kind, after, limits)
    case _ => nativeCore.page(unit, at, kind, after, limits)
  }
  def productBlock(unit: ReadUnit, at: ExportWitness.Target, obligation: BlockObligation, offset: Long): Bytes =
    if (obligation.parent.kind == Kind.Piece) MongoTransferPublicationPieces.productBlock(unit, at, obligation, offset)
    else nativeCore.block(unit, at, obligation.parent, obligation.field, offset).bytes
}
