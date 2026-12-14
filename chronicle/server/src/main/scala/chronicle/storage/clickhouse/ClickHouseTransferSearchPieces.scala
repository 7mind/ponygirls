package chronicle.storage.clickhouse

import cats.effect.IO
import chronicle.{ArchiveDeclaration, SearchPolicy, SearchUnits}
import chronicle.storage.transfer.*
import chronicle.storage.transfer.ImportClosure.{BlockObligation, FamilyOrder}
import chronicle.storage.transfer.Manifest.{Kind as Logical, *}
import io.circe.Json
import java.nio.ByteBuffer
import java.util.UUID
import ponygirls.auth.IndexingService
import ponygirls.auth.clickhouse.IndexingPreferenceLayout
import ponygirls.clickhouse.{EngineConfig, ReadView, StagedTable}
import ponygirls.retrieval.*
import ponygirls.retrieval.clickhouse.{ClickHouseManifestReverse as Reverse, ClickHouseRetrieval, PreferenceRows}

/** A bounded offline product binding, explicitly supplied by the pieces-only transfer leg. It does
  * not own the heads namespace or act as a serving entrance. */
private[clickhouse] final class ClickHouseTransferSearchPieces private (declaration: ArchiveDeclaration, val indexingDefault: Boolean,
  config: EngineConfig, bounds: Bounds, parents: Option[ClickHouseTransferArchiveParents]) extends ClickHouseTransfer.FrozenAdmission {
  def this(declaration: ArchiveDeclaration, indexingDefault: Boolean, config: EngineConfig, bounds: Bounds) =
    this(declaration, indexingDefault, config, bounds, None)
  import ClickHouseTransferKindSeam.*
  import ClickHouseTransferSearchPiecesRows.*
  import ClickHouseTransferSearchPiecesPolicy.{all, exact, generation, source as sourceKey}
  import ClickHouseTransferSearchPiecesPromotion.{NoProduct, seeded, priceOmission}
  import ClickHouseTransferSearchOmissions as Omissions

  val family = FamilyOrder.Search
  val kinds = ClickHouseTransferSearchPiecesRows.kinds
  val groups = Map.empty[Logical, GroupLimit]
  private val preferences = Some(PreferenceRows(IndexingPreferenceLayout.Kind, IndexingPreferenceLayout.prefix(IndexingService.Chronicle),
    IndexingPreferenceLayout.key, IndexingPreferenceLayout.Enabled, IndexingPreferenceLayout.Epoch, indexingDefault))
  private def retrieval(p: chronicle.IndexProfile) = new ClickHouseRetrieval(namespace, Some(SearchUnits.profile(p)),
    SearchPolicy.candidatesPerLeg, preferences, RetrievalLayout.Manifest)
  private val index = retrieval(declaration.profiles.preferred)
  // The actual adapter declarations include the shared held table and both Range naming rules.
  // Executable widths are explicit; undeployed held spaces do not need a width-specific insert.
  val tables: Vector[StagedTable] = declaration.profiles.profiles.toVector.flatMap(retrieval(_).tables).distinct.sortBy(_.name)
  private val policy = new ClickHouseTransferSearchPiecesPolicy(declaration, indexingDefault)
  private val native = new ClickHouseTransferSearchPiecesRead(declaration, policy, index, parents)
  private val promotion = new ClickHouseTransferSearchPiecesPromotion(index, native, config)
  private val lifePageRows = bounds.records.min(Reverse.MaxPageRows)
  private val lifePageBytes = bounds.bytes.min(Reverse.MaxPageBytes)
  private val lifeRowBytes = 1024L // row framing, fixed UUID address and pieces namespace

  def stage(row: Record): NativeRow = ClickHouseTransferSearchPiecesRows.stage(row)
  def restore(kind: Logical, value: Json): Record = ClickHouseTransferSearchPiecesRows.restore(kind, value)
  def cost(row: Record, input: FrozenRecord): IO[Cost] = IO.delay(refuse(key(row), Refusal.NotImporting))
  def admitFrozen(source: ExportView, manifest: SealedManifest): IO[ClickHouseTransfer.FrozenPlan] =
    admitNamespace(source, manifest, None)

  private[clickhouse] def admitNamespace(source: ExportView, manifest: SealedManifest,
    dispatch: Option[ClickHouseTransferSearchDispatch.Census]): IO[ClickHouseTransfer.FrozenPlan] = IO.defer {
    val prices = scala.collection.mutable.Map.empty[Key, Cost]
    ClickHouseTransferSearchPiecesPolicy.census(source, manifest, bounds, dispatch) { view =>
      all(view, Logical.Source, Vector.empty, First).foreach(r => policy.complete(view, r.asInstanceOf[Record.Source]))
      val lives = all(view, Logical.IndexExpectation, prefix, First).count {
        case e: Record.IndexExpectation => Incarnation(e.incarnation, e.live) != Incarnation.Initial
        case _ => false
      }
      val answer = ponygirls.clickhouse.ReadLimits.of(config.maxAnswerBytes).answerBytes
      need(lives.min(lifePageRows) * lifeRowBytes <= lifePageBytes.min(answer), First, Refusal.Limit)
      kinds.toVector.sortBy(_.id).foreach { kind => all(view, kind, prefix, Key(kind, prefix)).foreach { r =>
        val at = key(r)
        policy.prove(view, r)
        val c = located(at)(r match {
          case i: Record.IndexInstallation =>
            val g = exact(view, generation(i.id.session, candidate(i.id, at)), at).asInstanceOf[Record.Generation]
            val slots = policy.slots(view, i)
            val read = (slots :+ i).iterator.map(r => ClickHouseTransferStage.prepare(r, view.binding, _ => dispatch.fold[ClickHouseTransferKindSeam](this)(_.seam)).frameBytes).sum
            need(read <= bounds.bytes / 3, at, Refusal.Limit)
            promotion.price(view, i, policy.mode(view, i), seeded(i, g.id.id, g.profile, g.lineage.flatMap(_.parent)), slots)
          case o: Record.IndexOmission => priceOmission(Omissions.attempt(o))
          case e: Record.IndexExpectation => promotion.priceLife(e)
          case _ => NoProduct
        })
        prices.put(at, c)
      }}
    }.map { records => new ClickHouseTransfer.FrozenPlan {
      def cost(row: Record, input: FrozenRecord): IO[Cost] = IO {
        val k = key(row)
        need(records.get(k).exists(saved => encode(saved) == encode(row)), k, Refusal.SourceChanged)
        prices.getOrElse(k, refuse(k, Refusal.MissingLink))
      }
    }}
  }
  def validate(stage: StageView, row: Record, pos: Option[Bytes]): Option[Bytes] = {
    need(pos.isEmpty, key(row), Refusal.InvalidCursor)
    policy.prove(stage, row)
    None
  }
  def coverage(stage: StageView, pos: Option[Bytes]): Option[Bytes] = {
    val last = pos.map { b =>
      need(b.size == 2 * java.lang.Long.BYTES, First, Refusal.InvalidCursor)
      val p = ByteBuffer.wrap(b.toArray)
      sourceKey(new UUID(p.getLong(), p.getLong()))
    }
    stage.next(Logical.Source, Vector.empty, last).map { r =>
      val s = r.asInstanceOf[Record.Source]
      policy.complete(stage, s)
      ByteBuffer.allocate(2 * java.lang.Long.BYTES).putLong(s.session.getMostSignificantBits).putLong(s.session.getLeastSignificantBits).array().toVector
    }
  }
  def promote(unit: ReadView, stage: StageView, row: Record, pos: Option[Bytes]): Promotion = located(key(row)) {
    val at = key(row)
    row match {
      case i: Record.IndexInstallation =>
        val c = native.archive(unit, i.id.session, candidate(i.id, at), at)
        val a = seeded(i, c.g.id, c.g.profile, c.g.parent)
        val mode = native.checkInstall(unit, c, i, a, fresh = true)
        pos match {
          case None => promotion.start(stage, i, mode, a)
          case Some(position) =>
            // Prefixes: the UUID's life and head, the exact logical (source, life, version),
            // then its bound stage and description. No native coordinate enters the continuation.
            val open = Reverse.openStage(unit, index, i.id.session.toString, Incarnation(i.incarnation, true), i.id.version)
              .getOrElse(refuse(at, Refusal.TargetChanged))
            promotion.advance(unit, stage, i, mode, a, open, position, policy.slots(stage, i))
        }
      case o: Record.IndexOmission =>
        need(pos.isEmpty, at, Refusal.InvalidCursor)
        promotion.omission(unit, o)
      case e: Record.IndexExpectation =>
        need(pos.isEmpty, at, Refusal.InvalidCursor)
        // An absent life is written against the installed Archive: the row the staged validation proved, read again here.
        // A published one is checked by its installation or omission, which require the life this writes.
        if (e.policy == IndexPolicy.Absent) native.unpublished(unit, e.session, e.owner, at)
        promotion.establish(e)
      case _: Record.IndexPiece =>
        need(pos.isEmpty, at, Refusal.InvalidCursor)
        Promotion(Vector.empty, (_, _) => (), None, Vector.empty)
      case _ => refuse(at, Refusal.InvalidRecord)
    }
  }
  def page(unit: ReadView, at: ExportWitness.Target, kind: Logical, after: Option[Cursor], b: Bounds): Page =
    located(Key(kind, prefix))(native.page(unit, at, kind, after, b))
  def productBlock(unit: ReadView, at: ExportWitness.Target, b: BlockObligation, offset: Long): Bytes =
    refuse(b.parent, Refusal.UnrepresentableStaging)
  def checkProducts(unit: ReadView, at: ExportWitness.Target, after: Option[Bytes], b: Bounds): Option[Bytes] = located(First) {
    import chronicle.PiecesPreparationJournal.Receipt
    ClickHouseTransferPublicationPiecesRead.fixed(unit, at, First, parents)
    need(after.isEmpty, First, Refusal.InvalidCursor)
    val heads = native.heads(unit)
    val installs = heads.map { h =>
      val (c, i, _) = native.installed(unit, h)
      need(Reverse.probeRangeEnd(unit, index, h.source, h.incarnation, h.head.pin).isEmpty, key(i), Refusal.ManifestMismatch)
      c.attempt.get
    }.toSet
    native.journals(unit).foreach { a => a.receipt match {
      case Some(_: Receipt.Installed) => need(installs(a), expectation(a.key.session), Refusal.ManifestMismatch)
      case Some(_: Receipt.NotIndexed) => native.omitted(unit, a)
      case None => refuse(expectation(a.key.session), Refusal.ManifestMismatch)
    }}
    val expected = native.expected(unit, heads.map(h => UUID.fromString(h.source) -> h).toMap)
    val pending = scala.collection.mutable.Map.from(expected.flatMap { e =>
      val life = Incarnation(e.incarnation, e.live)
      Option.when(life != Incarnation.Initial)(e.session.toString -> life)
    })
    val observed = expected.map(e => e.session.toString -> e).toMap
    // Namespace prefix, same caller snapshot on every page; cursor is internal to this audit.
    var pos = Option.empty[Reverse.LifeCursor]
    var more = true
    while (more) {
      val life = Reverse.pageLives(unit, index, pos, lifePageRows, lifePageBytes)
      life.rows.foreach { r =>
        val k = observed.get(r.source).fold(First)(key)
        // Every stored life, dead ones included, equals the forward record read by point; the initial life is never stored.
        need(r.incarnation != Incarnation.Initial && pending.remove(r.source).contains(r.incarnation), k, Refusal.ManifestMismatch)
        val e = observed(r.source)
        // A source without a publication (Absent) holds a dead life and has no journal to join.
        e.publication.foreach { g =>
          val journal = native.archive(unit, e.session, g, k).attempt
          need(e.installation.nonEmpty || journal.exists(_.receipt.exists(_.isInstanceOf[Receipt.NotIndexed])), k, Refusal.ManifestMismatch)
        }
        need(e.publication.nonEmpty || e.policy == IndexPolicy.Absent, k, Refusal.ManifestMismatch)
      }
      pos = life.next
      more = pos.nonEmpty
    }
    need(pending.isEmpty, First, Refusal.ManifestMismatch)
    None
  }
}

private[clickhouse] object ClickHouseTransferSearchPieces {
  /** The Files entrance: `parents` is built for the selected directory placement and reservation. */
  def files(declaration: ArchiveDeclaration, indexingDefault: Boolean, config: EngineConfig, bounds: Bounds,
      parents: ClickHouseTransferArchiveParents): ClickHouseTransferSearchPieces =
    new ClickHouseTransferSearchPieces(declaration, indexingDefault, config, bounds, Some(parents))
}
