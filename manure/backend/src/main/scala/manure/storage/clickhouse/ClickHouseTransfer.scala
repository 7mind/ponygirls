package manure.storage.clickhouse

import cats.effect.IO
import manure.*
import manure.storage.*
import ponygirls.auth.IndexingService
import ponygirls.auth.clickhouse.{AccountKinds,ClickHouseAccounts}
import ponygirls.clickhouse.{ClickHouseEngine,KeyRange,ReadView,WriteView}
import ponygirls.retrieval.clickhouse.{ClickHouseManifestLedger,ClickHouseRetrieval}

private[manure] final class ClickHouseTransfer(engine: ClickHouseEngine,config: Config,root: RootLease) extends StoreImport:
  import ClickHouseTransfer.*
  import ManureKinds.*
  import MetadataRows.{given,*}
  private val index = ClickHouseStorage.index(config,None)
  private val ledger = new ClickHouseManifestLedger(index.namespace)
  private val projection = new SearchProjection(config)

  private def empty(view: ReadView): Boolean =
    !(ManureKinds.All ++ AccountKinds.All ++ ClickHouseRetrieval.Kinds :+ ClickHouseManifestLedger.Kind)
      .exists(kind => view.range(KeyRange(kind,"",None,1,false)).nonEmpty)

  def state: IO[ImportState] = StoreLayout.readable(engine).flatMap {
    case false => IO.pure(ImportState.Empty)
    case true => engine.read(view => marker(view).fold(if empty(view) then ImportState.Empty else ImportState.Occupied)(ImportState.Present(_)))
  }
  def validateArtifact(a: manure.Artifact,receipts: Long): Unit =
    if receipts > UnitBound.Engine.receiptsPerArtifact || Exact.utf8(a.manifestJson).length > UnitBound.Engine.requestBodyBytes then
      throw TransferFailure.Oversized(a.id)

  def begin(source: ImportSource): IO[Unit] = engine.createTables(index.tables) *> engine.writeHolding { view =>
    root.validate()
    ClickHousePayloadLease.requireFilesystem(view)
    if !empty(view) || marker(view).nonEmpty then throw TransferFailure.Occupied
    // Earlier binaries also refuse the staging layout.
    view.put(text(Layout,LayoutKey,ImportingLayout))
    ClickHouseAccounts.initialize(view)
    if index.migrate(view,None).nonEmpty then throw TransferFailure.Invalid
    save(view,ImportMarker(source,ImportMarker.initial,false))
  }

  def confirmReservation(source: ImportSource): IO[Unit] = engine.read { view =>
    if !marker(view).exists(mark => !mark.complete && mark.source == source) then throw TransferFailure.Changed
  }

  def take(mark: ImportMarker,page: TransferPage): IO[Unit] = engine.writeHolding { view =>
    root.validate()
    val held = ImportMarker.importing(marker(view),mark.progress)
    if held != mark then throw TransferFailure.Changed
    val rows = UnitRows.importing(view)
    // Metadata helpers write the exact serving format, without creating any search projection.
    val write = new MetadataWriting(new WritingUnit(rows,noAuth),projection,() => throw TransferFailure.Invalid)
    val kind = TransferKind.fromOrdinal(mark.progress.kind)
    if page.rows.size > kind.limit || !page.rows.forall(_.kind == kind) then throw TransferFailure.Invalid
    if kind == TransferKind.Accounts then
      ClickHouseAccounts.imported(view,page.rows.collect { case TransferRow.Account(a) => a })
    else page.rows.foreach {
      case TransferRow.Root(binding,destination,receipt) =>
        rows.put(ManureRows.binding(binding.bytes))
        destination.foreach(d => rows.put(ManureRows.destination(d)))
        receipt.foreach(r => rows.put(ManureRows.receipt(r.plan,r.status)))
      case TransferRow.Manifest(a) => ledger.on(view).adopt(a.manifest,a.source,a.adoptedAt); ()
      case TransferRow.ArtifactRow(a) => write.putMetadata(a)
      case TransferRow.Extras(id,password,editing,values) =>
        password.foreach(s => write.putExternalPassword(id,Some(s)))
        editing.foreach(write.putEditing)
        values.foreach(v => rows.put(encode(Value,prefix(id) + prefix(v.key),v)))
      case TransferRow.ReceiptRow(r) => write.putReceipt(r)
      case TransferRow.SingleUse(g) => write.putOneTime(g)
      case TransferRow.Reusable(g) => write.putContent(g)
      case TransferRow.EditRow(e) => rows.put(encode(Edit,editKey(e.artifactId,e.revision),e))
      case TransferRow.Account(_) => throw TransferFailure.Invalid
    }
    save(view,held.copy(progress = mark.progress.next(page)))
    root.validate()
  }

  def exporting[A](work: ExportView => IO[A]): IO[A] = engine.read { opened =>
    if marker(opened).isEmpty then throw TransferFailure.Invalid
    val verifiedHead = opened.head
    new ExportView:
      val fence = Some(TransferFence(verifiedHead,None))
      def page(kind: TransferKind,after: Option[String]): IO[TransferPage] = engine.read { view =>
        if view.head != verifiedHead then throw TransferFailure.Changed
        root.validate()
        val rows = UnitRows.reading(view)
        val reads = new MetadataReading(rows,throw TransferFailure.Invalid)
        def range(k: String)(read: ponygirls.clickhouse.Row => TransferRow): TransferPage =
          TransferPage.ordered(kind,rows.range(KeyRange(k,"",after,kind.limit,false)).map(row => row.key -> read(row)))
        def singleton(rows: Vector[TransferRow]): TransferPage = TransferPage(rows,None)
        kind match
          case TransferKind.Root => singleton(Vector(TransferRow.Root(
            view.get(Root,BindingKey).map(row => RootBinding.decode(ManureRows.binding(row))).getOrElse(throw TransferFailure.Invalid),
            view.get(Root,DestinationKey).map(ManureRows.destination),view.get(Root,ReceiptKey).map(ManureRows.receipt))))
          case TransferKind.Manifest => singleton(ledger.current(view).toVector.map(TransferRow.Manifest(_)))
          case TransferKind.Accounts =>
            val p = ClickHouseAccounts.exported(view,IndexingService.Manure).records(after,kind.limit)
            TransferPage(p.records.map(TransferRow.Account(_)),p.next)
          case TransferKind.Artifacts | TransferKind.Extras => TransferPage.metadata(kind,reads,after)
          case TransferKind.Receipts => range(Receipt)(row => TransferRow.ReceiptRow(decode[manure.Receipt](row)))
          case TransferKind.OneTime => range(Onetime)(row => TransferRow.SingleUse(reads.oneTime(row.key).getOrElse(throw TransferFailure.Invalid)))
          case TransferKind.Content => range(Content)(row => TransferRow.Reusable(reads.content(row.key).getOrElse(throw TransferFailure.Invalid)))
          case TransferKind.Edits => range(Edit)(row => TransferRow.EditRow(decode[manure.Edit](row)))
      }
  }.flatMap(work)

  def complete(mark: ImportMarker,verified: TransferFence): IO[Unit] = engine.writeHolding { view =>
    root.validate()
    if view.head != verified.head || verified.witness.nonEmpty || !mark.progress.finished || !ImportMarker.importing(marker(view),mark.progress).equals(mark) then
      throw TransferFailure.Changed
    if !view.get(Layout,LayoutKey).exists(_.body == ImportingLayout) then throw TransferFailure.Invalid
    view.delete(Layout,LayoutKey)
    StoreLayout.settle(view)
    save(view,mark.copy(complete = true))
  }.adaptError {
    case failure if ponygirls.storage.StorageFailure.classOf(failure).contains(ponygirls.storage.StorageFailureClass.ConflictWithWriter) =>
      TransferFailure.Changed
  }

private[manure] object ClickHouseTransfer:
  private[clickhouse] val Key = "store-transfer-v1"
  private val ImportingLayout = "unfinished transfer"
  private def noAuth: AuthTxn = throw TransferFailure.Invalid
  private def marker(view: ReadView): Option[ImportMarker] = view.get(ManureKinds.Root,Key).map(row => ImportMarker.read(row.body))
  private def save(view: WriteView,mark: ImportMarker): Unit = view.put(MetadataRows.text(ManureKinds.Root,Key,mark.text))
  def owner(view: ReadView): Option[String] = owner(view.get(ManureKinds.Root,Key))
  def owner(row: Option[ponygirls.clickhouse.Row]): Option[String] = row.map(r => ImportMarker.read(r.body)).map { mark =>
    if !mark.complete then throw TransferFailure.Pending
    mark.source.owner
  }
  def requireServable(view: ReadView): Unit = { owner(view); () }
