package manure.storage.clickhouse

import cats.effect.IO
import manure.*
import manure.storage.*
import ponygirls.auth.IndexingService
import ponygirls.auth.clickhouse.{AccountKinds,ClickHouseAccounts}
import ponygirls.clickhouse.{ClickHouseEngine,Columns,KeyRange,ReadView,WriteView}
import ponygirls.retrieval.clickhouse.{ClickHouseManifestLedger,ClickHouseRetrieval}

private[manure] final class ClickHouseTransfer(engine: ClickHouseEngine,config: Config,root: RootLease) extends PayloadStoreImport:
  import ClickHouseTransfer.*
  import ManureKinds.*
  import MetadataRows.{given,*}
  private val index = ClickHouseStorage.index(config,None)
  private val ledger = new ClickHouseManifestLedger(index.namespace)
  private val projection = new SearchProjection(config)
  private val stored = config.files == ponygirls.storage.Files.InStore
  def payloadLimits: Limits = config.limits.copy(maxFileBytes=ClickHousePayloads.effectiveFileBytes(config.limits))
  private def checkPlacement(view: ReadView): Unit =
    val held = view.get(Root,Key)
    if held.exists(r => (r.columns.n1 == PayloadMarker) != stored) then throw TransferFailure.StorePlacement
    if !stored then ClickHousePayloadLease.requireFilesystem(view)
    else if held.isEmpty then
      val evidence = view.getAll(Vector(Store -> StartKey,Root -> BindingKey,Root -> DestinationKey,Root -> ReceiptKey),Nil).rows
      if evidence.tail.exists(_.nonEmpty) || (evidence.head.nonEmpty && ClickHousePayloadLease.placement(view).isEmpty) then
        throw TransferFailure.StorePlacement
  private def save(view: WriteView,mark: ImportMarker): Unit =
    view.put(text(Root,Key,mark.text).copy(columns=Columns.empty.copy(n1=if stored then PayloadMarker else 0L)))

  private def empty(view: ReadView): Boolean =
    !(ManureKinds.All ++ AccountKinds.All ++ ClickHouseRetrieval.Kinds :+ ClickHouseManifestLedger.Kind)
      .exists(kind => view.range(KeyRange(kind,"",None,1,false)).nonEmpty)

  def state: IO[ImportState] = StoreLayout.readable(engine).flatMap {
    case false => IO.pure(ImportState.Empty)
    case true => engine.read { view =>
      if stored || view.get(Root,Key).exists(_.columns.n1 == PayloadMarker) then checkPlacement(view)
      marker(view).fold {
        if empty(view) && (!stored || !ClickHousePayloadTransfer.occupied(view)) then ImportState.Empty else ImportState.Occupied
      }(ImportState.Present(_))
    }
  }.flatMap { state =>
    if stored && state == ImportState.Empty then config.store match
      case settings: StoreConfig.ClickHouse => ClickHousePayloadTransfer.unnamedBytes(settings)
        .map(occupied => if occupied then ImportState.Occupied else state)
      case _ => IO.raiseError(TransferFailure.Configuration)
    else IO.pure(state)
  }
  def validateArtifact(a: manure.Artifact,receipts: Long): Unit =
    if receipts > UnitBound.Engine.receiptsPerArtifact || Exact.utf8(a.manifestJson).length > UnitBound.Engine.requestBodyBytes then
      throw TransferFailure.Oversized(a.id)

  /** Reserves the target. For a store-backed transfer:
    * Before the durable reservation the command writes no row and creates no table other than the engine's
    * own two empty tables, which every start creates as well; a target that holds only those is an empty target
    * to a rerun and to a server's start.
    */
  def begin(source: ImportSource): IO[Unit] =
    // Prepare only the control log for a store-backed reservation. A filesystem service may have won the
    // race since state: the mere existence of the staged payload table would disable its collection.
    val control = if stored then StoreLayout.readable(engine).flatMap(exists => IO.unlessA(exists)(engine.createTables(Nil)))
      else engine.createTables(index.tables)
    control *> engine.writeHolding { view =>
      root.validate()
      checkPlacement(view)
      if !empty(view) || marker(view).nonEmpty || (stored && ClickHousePayloadTransfer.occupied(view)) then throw TransferFailure.Occupied
      if stored then
        ClickHousePayloadLease.markStore(view)
        savePayload(view,PayloadProgress.initial)
      // Earlier binaries also refuse the staging layout.
      view.put(text(Layout,LayoutKey,ImportingLayout))
      ClickHouseAccounts.initialize(view)
      if index.migrate(view,None).nonEmpty then throw TransferFailure.Invalid
      save(view,ImportMarker(source,ImportMarker.initial,false))
    }

  def confirmReservation(source: ImportSource): IO[Unit] = engine.read { view =>
    if !marker(view).exists(mark => !mark.complete && mark.source == source) then throw TransferFailure.Changed
  }

  private def importing(view: ReadView,mark: ImportMarker): ImportMarker =
    val held = ImportMarker.importing(marker(view),mark.progress)
    if held != mark then throw TransferFailure.Changed
    held
  private def payload(view: ReadView): PayloadProgress =
    view.get(Root,PayloadKey).map(row => PayloadProgress.read(row.body)).getOrElse(throw TransferFailure.Invalid)
  private def savePayload(view: WriteView,value: PayloadProgress): Unit = view.put(text(Root,PayloadKey,value.text))
  def preparePayloads(mark: ImportMarker): IO[Unit] = engine.read { view =>
    checkPlacement(view)
    if !stored || ClickHousePayloadLease.placement(view).isEmpty then throw TransferFailure.Changed
    importing(view,mark)
  } *> engine.createTables(index.tables :+ ClickHousePayloads.Table)

  def payloadProgress(mark: ImportMarker): IO[PayloadProgress] = engine.read { view =>
    importing(view,mark)
    payload(view)
  }
  def takePayload(mark: ImportMarker,expected: PayloadProgress,next: PayloadProgress,change: PayloadChange): IO[Unit] = engine.writeHolding { view =>
    importing(view,mark)
    if !stored || mark.progress != ImportMarker.initial || expected.finished || payload(view) != expected then throw TransferFailure.Changed
    ClickHousePayloadTransfer.take(view,change)
    savePayload(view,next)
  }

  def take(mark: ImportMarker,page: TransferPage): IO[Unit] = engine.writeHolding { view =>
    root.validate()
    val held = importing(view,mark)
    if stored && !payload(view).finished then throw TransferFailure.Changed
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
    new PayloadExportView:
      def tree(a: Artifact): IO[PayloadTree] =
        if !stored then IO.raiseError(TransferFailure.Invalid)
        else ClickHousePayloadTransfer.tree(engine,verifiedHead,a)
      val fence = Some(TransferFence(verifiedHead,None,None))
      def page(kind: TransferKind,after: Option[String]): IO[TransferPage] = engine.read { view =>
        if view.head != verifiedHead then throw TransferFailure.Changed
        root.validate()
        val rows = UnitRows.reading(view)
        val reads = new MetadataReading(rows,throw TransferFailure.Invalid)
        def range(k: String)(read: ponygirls.clickhouse.Row => TransferRow): TransferPage =
          TransferPage.ordered(kind,rows.range(KeyRange(k,"",after,kind.limit,false)).map(row => row.key -> read(row)))
        def singleton(rows: Vector[TransferRow]): TransferPage = TransferPage(rows,None)
        kind match
          case TransferKind.Root if stored =>
            if List(BindingKey,DestinationKey,ReceiptKey).exists(key => view.get(Root,key).nonEmpty) then throw TransferFailure.Differs
            singleton(Vector.empty)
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
    if stored && !payload(view).finished then throw TransferFailure.Changed
    if !view.get(Layout,LayoutKey).exists(_.body == ImportingLayout) then throw TransferFailure.Invalid
    view.delete(Layout,LayoutKey)
    if stored then StoreLayout.settlePayload(view) else StoreLayout.settle(view)
    save(view,mark.copy(complete = true))
  }.adaptError {
    case failure if ponygirls.storage.StorageFailure.classOf(failure).contains(ponygirls.storage.StorageFailureClass.ConflictWithWriter) =>
      TransferFailure.Changed
  }

private[manure] object ClickHouseTransfer:
  private[clickhouse] val Key = "store-transfer-v1"
  private val PayloadKey = "payload-transfer-v1"
  private val PayloadMarker = 1L
  private val ImportingLayout = "unfinished transfer"
  private def noAuth: AuthTxn = throw TransferFailure.Invalid
  private def marker(view: ReadView): Option[ImportMarker] = view.get(ManureKinds.Root,Key).map(row => ImportMarker.read(row.body))
  def owner(view: ReadView): Option[String] = owner(view.get(ManureKinds.Root,Key))
  def owner(row: Option[ponygirls.clickhouse.Row]): Option[String] = row.flatMap { r =>
    val mark = ImportMarker.read(r.body)
    if !mark.complete then throw TransferFailure.Pending
    Option.unless(r.columns.n1 == PayloadMarker)(mark.source.owner)
  }
  def requireServable(view: ReadView): Unit = { owner(view); () }
