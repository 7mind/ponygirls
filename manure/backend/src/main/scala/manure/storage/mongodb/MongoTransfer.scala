package manure.storage.mongodb

import cats.effect.{IO,Resource}
import cats.syntax.all.*
import com.mongodb.client.model.{Filters,Sorts}
import manure.*
import manure.storage.*
import org.bson.RawBsonDocument
import org.bson.codecs.BsonDocumentCodec
import ponygirls.auth.IndexingService
import ponygirls.auth.mongodb.{MongoAccountReadBack,MongoAccounts}
import ponygirls.mongodb.{Doc,MongoLimits,MongoStore,Query,ReadUnit,Stored,WriteUnit}
import ponygirls.retrieval.EmbeddingManifest
import ponygirls.retrieval.mongodb.{MongoManifestLedger,MongoRetrieval,RetrievalLimits}
import ponygirls.storage.{StorageFailure,StorageFailureClass}

private[manure] final class MongoTransfer private (store: MongoStore,config: Config,root: RootLease,
  placement: Option[MongoPayloadTransfer],extrasBytes: Long) extends PayloadStoreImport:
  def this(store: MongoStore,config: Config,root: RootLease) = this(store,config,root,None,MongoTransfer.ExtrasBytes)
  import MongoTransfer.*
  import MetadataDocuments.*
  private val stored = config.files == ponygirls.storage.Files.InStore
  private def payload = placement.getOrElse(throw TransferFailure.Configuration)
  def payloadLimits: Limits = MongoPayloadAdmission.limits(config.limits)
  override def payloadReceiptCapacity: Long = config.limits.receiptsPerArtifact.min(MongoPayloads.receiptCapacity(config.limits))
  override def artifactPayloadLimits(a: Artifact,source: PayloadSourceView,valueCount: Long): IO[Set[PayloadLimit]] =
    source.metadataShape(a).map(MongoPayloadAdmission.artifact(a,config.limits,payloadReceiptCapacity,valueCount,_))
  override def admissionDigest(source: ExportView): IO[TransferDigest.Content] = MongoPayloadAdmission.digest(source,extrasBytes)

  private def checkPlacement(view: ReadUnit): Unit =
    markerDoc(view) match
      case Some(doc) if isStored(doc) != stored => throw TransferFailure.StorePlacement
      case None if stored && Vector(Collections.Binding,Collections.Receipt,RootDocuments.Destination).exists(key =>
        view.in(Collections.Root).get(key).nonEmpty) => throw TransferFailure.StorePlacement
      case _ => ()

  private val ledger = new MongoManifestLedger(MongoStorage.Namespace)
  private def empty(view: ReadUnit): Boolean =
    !(All.map(_.collection) :+ Collections.Root).exists(view.in(_).first(Query.all).nonEmpty) &&
      !MongoAccounts.hasData(view) && !MongoRetrieval.hasData(view)

  def state: IO[ImportState] = IO.blocking {
    if !store.direct.prepared then ImportState.Empty
    else store.read { view =>
      checkPlacement(view)
      marker(view).fold(if empty(view) then ImportState.Empty else ImportState.Occupied)(ImportState.Present(_))
    }
  }.flatMap { found =>
    if stored && found == ImportState.Empty then payload.occupied.map(if _ then ImportState.Occupied else found)
    else IO.pure(found)
  }
  def validateArtifact(a: Artifact,receipts: Long): Unit =
    if receipts > MongoStorage.uploadReceiptCapacity ||
      new RawBsonDocument(artifact(a),new BsonDocumentCodec()).getByteBuffer.remaining() > MongoStore.DocumentBytes then
      throw TransferFailure.Oversized(a.id)

  /** BSON admission alone doesn't bound a projection: paths occur both as text and provenance, and the index
    * stores lexical data too. Check the real retrieval unit's bounds without committing any projection. For an
    * unfinished upload also reserve its finish's metadata changes, including every receipt it must clear. */
  override def validateProjections(source: ExportView,receipts: Artifact => UploadBudget): IO[Unit] =
    source.page(TransferKind.Manifest,None).flatMap { manifest =>
      val adopted = manifest.rows.collectFirst { case TransferRow.Manifest(value) => value.manifest }
      val profile = config.embedding.flatMap(_.identity match
        case EmbeddingIdentity.Declared(space) => Some(EmbeddingManifest(space,None))
        case _: EmbeddingIdentity.Reported => adopted).map(SearchProjection.profile)
      val projection = new SearchProjection(config)
      val preferences = MongoAccounts.preferenceDocuments(IndexingService.Manure,config.indexingPolicy)
      val index = new MongoRetrieval(MongoStorage.Namespace,profile,MongoRetrieval.CandidatesPerLeg,Some(preferences),RetrievalLimits.production)
      def check(a: Artifact): IO[Unit] = IO.blocking(store.write[Unit] { view =>
        root.validate()
        if a.state == UploadState.Ready then view.admit(1,Snapshots.entries)
        else
          val count = receipts(a).required
          view.admit(count + 2,count * Receipts.entries + Artifacts.entries + Snapshots.entries)
        index.on(view).put(projection.source(a.copy(state = UploadState.Ready)))
        throw ProjectionChecked
      }).recoverWith {
        case ProjectionChecked => IO.unit
        case failure if StorageFailure.classOf(failure).contains(StorageFailureClass.UnitTooLarge) =>
          IO.raiseError(TransferFailure.Oversized(a.id))
      }
      def loop(after: Option[String]): IO[Unit] = source.page(TransferKind.Artifacts,after).flatMap { page =>
        page.rows.traverse_ {
          case TransferRow.ArtifactRow(a) => check(a)
          case _ => IO.raiseError(TransferFailure.Invalid)
        } *> page.next.fold(IO.unit)(cursor => loop(Some(cursor)))
      }
      loop(None)
    }

  /** Before the durable reservation, the layout may leave only its runtime head document
    * (`ponygirls_store/_id=head`, n=0, layout=1) and the ordinary empty metadata collections and indexes.
    * No service or payload document, payload collection or companion database is prepared here;
    * a target holding just that preparation is empty to both transfer and serving startup. */
  def begin(source: ImportSource): IO[Unit] =
    IO.whenA(stored)(payload.occupied.flatMap(found => IO.raiseWhen(found)(TransferFailure.Occupied))) *> IO.blocking {
      prepareLayout(store)
      store.write { view =>
        root.validate()
        checkPlacement(view)
        if !empty(view) then throw TransferFailure.Occupied
        // Malformed as a serving layout by design, so previous binaries refuse to open it as well.
        RootDocuments.put(view,Doc("_id" -> Doc.text(RootDocuments.Layout),"importing" -> Doc.flag(true)))
        MongoAccounts.initializeLayout(view)
        MongoRetrieval.initialize(view)
        save(view,ImportMarker(source,ImportMarker.initial,false),stored)
      }
    }

  // A read unit can observe a primary's provisional transaction. The new witness is itself a write, not a
  // no-op. MongoStore returns only after majority+journal acknowledgement, and its own head write fences this
  // unit against changes since its snapshot. A confirmed suffix cannot survive without its entire prefix.
  private def anchor(check: ReadUnit => Unit): IO[TransferFence] = IO.blocking(store.write { view =>
    root.validate()
    check(view)
    val head = Math.incrementExact(view.head)
    val nonce = TransferRoot.token()
    saveWitness(view,nonce)
    TransferFence(head,Some(nonce),None)
  })

  def confirmReservation(source: ImportSource): IO[Unit] = anchor { view =>
    if !marker(view).exists(mark => !mark.complete && mark.source == source) then throw TransferFailure.Changed
  }.void

  private def requireImporting(view: ReadUnit,mark: ImportMarker): Unit =
    if ImportMarker.importing(marker(view),mark.progress) != mark then throw TransferFailure.Changed

  private def importing(mark: ImportMarker): IO[Unit] = IO.blocking(store.read(requireImporting(_,mark)))
  def preparePayloads(mark: ImportMarker): IO[Unit] = importing(mark) *> payload.prepare(mark)
  def payloadProgress(mark: ImportMarker): IO[PayloadProgress] = importing(mark) *> payload.progress(mark)
  def takePayload(mark: ImportMarker,expected: PayloadProgress,next: PayloadProgress,change: PayloadChange): IO[Unit] =
    importing(mark) *> payload.take(mark,expected,next,change)

  override def verifying[A](mark: ImportMarker)(work: ExportView => IO[A]): IO[A] =
    def check(view: ReadUnit): Unit =
      if !mark.progress.finished then throw TransferFailure.Changed
      requireImporting(view,mark)
    if stored then for
      head <- payload.snapshot(mark,true)
      held <- IO.blocking(store.read { view =>
        check(view)
        // The last metadata page installs a fresh witness in the same unit as its cursor.
        TransferFence(view.head,Some(witness(view).getOrElse(throw TransferFailure.Changed)),Some(head))
      })
      answer <- work(payloadView(snapshot(held),mark,head))
    yield answer
    else anchor(check).flatMap(held => work(snapshot(held)))

  def take(mark: ImportMarker,page: TransferPage): IO[Unit] =
    IO.whenA(stored)(payload.progress(mark).flatMap(p => IO.raiseUnless(p.finished)(TransferFailure.Changed))) *> IO.blocking(store.write { view =>
      root.validate()
      val held = ImportMarker.importing(marker(view),mark.progress)
      if held != mark then throw TransferFailure.Changed
      val kind = TransferKind.fromOrdinal(mark.progress.kind)
      if page.rows.size > kind.limit || !page.rows.forall(_.kind == kind) then throw TransferFailure.Invalid
      if kind == TransferKind.Accounts then
        MongoAccounts.imported(view,page.rows.collect { case TransferRow.Account(a) => a })
      else page.rows.foreach {
        case TransferRow.Root(binding,destination,receipt) =>
          RootDocuments.put(view,RootDocuments.binding(binding.bytes))
          destination.foreach(d => RootDocuments.put(view,RootDocuments.destination(d)))
          receipt.foreach(r => RootDocuments.put(view,RootDocuments.receipt(r.plan,r.status)))
        case TransferRow.Manifest(a) => ledger.on(view).adopt(a.manifest,a.source,a.adoptedAt); ()
        case TransferRow.ArtifactRow(a) => Artifacts.insert(view,artifact(a))
        case TransferRow.Extras(id,secret,state,values) =>
          secret.foreach(s => Passwords.insert(view,password(id,s)))
          state.foreach(e => EditingRows.insert(view,editing(e)))
          if stored then
            view.admit(values.size,values.size * Values.entries)
            view.in(Values.collection).insertAll(values.map(value(id,_)))
          else values.foreach(v => Values.insert(view,value(id,v)))
        case TransferRow.ReceiptRow(r) => Receipts.insert(view,receipt(r))
        case TransferRow.SingleUse(g) => OneTime.insert(view,oneTime(g))
        case TransferRow.Reusable(g) => Content.insert(view,content(g))
        case TransferRow.EditRow(e) => Edits.insert(view,edit(e))
        case TransferRow.Account(_) => throw TransferFailure.Invalid
      }
      val next = mark.progress.next(page)
      if stored && next.finished then saveWitness(view,TransferRoot.token())
      save(view,mark.copy(progress = next),stored)
      root.validate()
    })

  def exporting[A](work: ExportView => IO[A]): IO[A] = IO.blocking(store.read { opened =>
    (marker(opened).getOrElse(throw TransferFailure.Invalid),TransferFence(opened.head,None,None))
  }).flatMap { (mark,held) =>
    val view = snapshot(held)
    if stored then payload.snapshot(mark,false).flatMap(head => work(payloadView(view,mark,head))) else work(view)
  }

  private def payloadView(metadata: ExportView,mark: ImportMarker,head: Long): PayloadExportView = new PayloadExportView:
    def fence: Option[TransferFence] = metadata.fence
    def page(kind: TransferKind,after: Option[String]): IO[TransferPage] = metadata.page(kind,after)
    def tree(a: Artifact): IO[PayloadTree] = payload.tree(mark,head,a)

  private def snapshot(held: TransferFence): ExportView = new ExportView:
    val fence = Option.when(held.witness.nonEmpty)(held)
    def page(kind: TransferKind,after: Option[String]): IO[TransferPage] = IO.blocking(store.read { view =>
      requireFence(view,held)
      root.validate()
      val reads = new MongoMetadataReads(view,throw TransferFailure.Invalid)
      def range(docs: Documents)(read: Stored => TransferRow): TransferPage =
        val query = after.fold(Query.all)(key => Query(Filters.gt("_id",key))).sorted(Sorts.ascending("_id")).limited(kind.limit)
        TransferPage.ordered(kind,view.in(docs.collection).all(query).map { doc =>
          val row = docs.stored(doc)
          row.id -> read(row)
        })
      def singleton(rows: Vector[TransferRow]): TransferPage = TransferPage(rows,None)
      kind match
        case TransferKind.Root if stored => singleton(Vector.empty)
        case TransferKind.Root =>
          val roots = view.in(Collections.Root)
          val bytes = roots.get(Collections.Binding).map(RootDocuments.binding).getOrElse(throw TransferFailure.Invalid)
          singleton(Vector(TransferRow.Root(RootBinding.decode(bytes),RootDocuments.destination(view),roots.get(Collections.Receipt).map(RootDocuments.receipt))))
        case TransferKind.Manifest => singleton(ledger.current(view).toVector.map(TransferRow.Manifest(_)))
        case TransferKind.Accounts =>
          val p = MongoAccountReadBack.on(view,IndexingService.Manure).records(after,kind.limit)
          TransferPage(p.records.map(TransferRow.Account(_)),p.next)
        case TransferKind.Artifacts | TransferKind.Extras => TransferPage.metadata(kind,reads,after)
        case TransferKind.Receipts => range(Receipts)(r => TransferRow.ReceiptRow(receipt(r)))
        case TransferKind.OneTime => range(OneTime)(g => TransferRow.SingleUse(oneTime(g)))
        case TransferKind.Content => range(Content)(g => TransferRow.Reusable(content(g)))
        case TransferKind.Edits => range(Edits)(e => TransferRow.EditRow(edit(e)))
    })

  def complete(mark: ImportMarker,verified: TransferFence): IO[Unit] =
    IO.whenA(stored)(IO.fromOption(verified.payloadHead)(TransferFailure.Invalid).flatMap(payload.requireSnapshot(mark,_))) *>
    IO.blocking(store.write { view =>
      root.validate()
      requireFence(view,verified)
      if verified.witness.isEmpty || !mark.progress.finished || ImportMarker.importing(marker(view),mark.progress) != mark then
        throw TransferFailure.Changed
      view.admit(1,1)
      view.in(Collections.Root).delete(RootDocuments.Layout)
      RootDocuments.migrate(view)
      save(view,mark.copy(complete = true),stored)
    }).adaptError {
      case failure if ponygirls.storage.StorageFailure.classOf(failure).contains(ponygirls.storage.StorageFailureClass.ConflictWithWriter) =>
        TransferFailure.Changed
    }

private[manure] object MongoTransfer:
  // One maximum MongoDB document's worth of BSON across the entire Extras unit.
  private[mongodb] val ExtrasBytes = MongoStore.DocumentBytes.toLong

  def resource(config: Config,root: RootLease): Resource[IO,MongoTransfer] = config.store match
    case StoreConfig.Mongo(endpoint,_) =>
      MongoStore.resource(endpoint,MongoLimits.production,"manure").flatMap(opened(_,config,root))
    case _ => Resource.eval(IO.raiseError(TransferFailure.Configuration))

  private[mongodb] def opened(store: MongoStore,config: Config,root: RootLease): Resource[IO,MongoTransfer] =
    opened(store,config,root,ExtrasBytes)

  private[mongodb] def opened(store: MongoStore,config: Config,root: RootLease,extrasBytes: Long): Resource[IO,MongoTransfer] = config.store match
    case StoreConfig.Mongo(endpoint,_) if config.files == ponygirls.storage.Files.InStore =>
      MongoStore.resource(MongoPayloadRows.endpoint(endpoint),MongoLimits.production,"manure-payload-transfer")
        .map(companion => new MongoTransfer(store,config,root,Some(new MongoPayloadTransfer(companion)),extrasBytes))
    case _: StoreConfig.Mongo => Resource.pure(new MongoTransfer(store,config,root))
    case _ => Resource.eval(IO.raiseError(TransferFailure.Configuration))

  private[mongodb] def prepareLayout(store: MongoStore): Unit =
    store.direct.prepare()
    store.direct.ensure(Collections.Root,Nil)
    MetadataDocuments.prepare(store)
    MongoAccounts.prepareCollections(store)
    MongoRetrieval.prepareCollections(store)

  def requireServingPlacement(view: ReadUnit,stored: Boolean): Unit =
    requireServable(view)
    if markerDoc(view).exists(row => isStored(row) != stored) then throw TransferFailure.StorePlacement

  def servingPayloadOwner(view: ReadUnit): Option[String] =
    requireServingPlacement(view,true)
    marker(view).map(_.source.owner)

  private case object ProjectionChecked extends RuntimeException with scala.util.control.NoStackTrace
  private val WitnessKey = "store-transfer-witness-v1"
  private def witness(view: ReadUnit): Option[String] = view.in(Collections.Root).get(WitnessKey)
    .map(row => Stored(Collections.Root,row).text("nonce"))
  private def saveWitness(view: WriteUnit,nonce: String): Unit =
    RootDocuments.put(view,Doc("_id" -> Doc.text(WitnessKey),"nonce" -> Doc.text(nonce)))
  private def requireFence(view: ReadUnit,held: TransferFence): Unit =
    if view.head != held.head || held.witness.exists(nonce => !witness(view).contains(nonce)) then throw TransferFailure.Changed
  private val Key = "store-transfer-v1"
  private val Payloads = "payloads"
  private def markerDoc(view: ReadUnit): Option[Stored] = view.in(Collections.Root).get(Key).map(Stored(Collections.Root,_))
  private def isStored(row: Stored): Boolean = row.document.containsKey(Payloads) && row.flag(Payloads)
  private def marker(view: ReadUnit): Option[ImportMarker] = markerDoc(view).map(row => ImportMarker.read(row.text("value")))
  private def save(view: WriteUnit,mark: ImportMarker,stored: Boolean): Unit =
    RootDocuments.put(view,Doc("_id" -> Doc.text(Key),"value" -> Doc.text(mark.text),Payloads -> Doc.flag(stored)))
  def owner(view: ReadUnit): Option[String] = markerDoc(view).flatMap { row =>
    val mark = ImportMarker.read(row.text("value"))
    if !mark.complete then throw TransferFailure.Pending
    Option.unless(isStored(row))(mark.source.owner)
  }
  def requireServable(view: ReadUnit): Unit = { owner(view); () }
