package manure.storage.mongodb

import cats.effect.IO
import cats.syntax.all.*
import com.mongodb.client.model.{Filters,Sorts}
import manure.*
import manure.storage.*
import org.bson.RawBsonDocument
import org.bson.codecs.BsonDocumentCodec
import ponygirls.auth.IndexingService
import ponygirls.auth.mongodb.{MongoAccountReadBack,MongoAccounts}
import ponygirls.mongodb.{Doc,MongoStore,Query,ReadUnit,Stored,WriteUnit}
import ponygirls.retrieval.EmbeddingManifest
import ponygirls.retrieval.mongodb.{MongoManifestLedger,MongoRetrieval,RetrievalLimits}
import ponygirls.storage.{StorageFailure,StorageFailureClass}

private[manure] final class MongoTransfer(store: MongoStore,config: Config,root: RootLease) extends StoreImport:
  import MongoTransfer.*
  import MetadataDocuments.*
  private val ledger = new MongoManifestLedger(MongoStorage.Namespace)
  private def empty(view: ReadUnit): Boolean =
    !(All.map(_.collection) :+ Collections.Root).exists(view.in(_).first(Query.all).nonEmpty) &&
      !MongoAccounts.hasData(view) && !MongoRetrieval.hasData(view)

  def state: IO[ImportState] = IO.blocking {
    if !store.direct.prepared then ImportState.Empty
    else store.read(view => marker(view).fold(if empty(view) then ImportState.Empty else ImportState.Occupied)(ImportState.Present(_)))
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

  def begin(source: ImportSource): IO[Unit] = IO.blocking {
    store.direct.prepare()
    store.direct.ensure(Collections.Root,Nil)
    MetadataDocuments.prepare(store)
    MongoAccounts.prepareCollections(store)
    MongoRetrieval.prepareCollections(store)
    store.write { view =>
      root.validate()
      if !empty(view) then throw TransferFailure.Occupied
      // Malformed as a serving layout by design, so previous binaries refuse to open it as well.
      RootDocuments.put(view,Doc("_id" -> Doc.text(RootDocuments.Layout),"importing" -> Doc.flag(true)))
      MongoAccounts.initializeLayout(view)
      MongoRetrieval.initialize(view)
      save(view,ImportMarker(source,ImportMarker.initial,false))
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
    RootDocuments.put(view,Doc("_id" -> Doc.text(WitnessKey),"nonce" -> Doc.text(nonce)))
    TransferFence(head,Some(nonce))
  })

  def confirmReservation(source: ImportSource): IO[Unit] = anchor { view =>
    if !marker(view).exists(mark => !mark.complete && mark.source == source) then throw TransferFailure.Changed
  }.void

  override def verifying[A](mark: ImportMarker)(work: ExportView => IO[A]): IO[A] = anchor { view =>
    if !mark.progress.finished || ImportMarker.importing(marker(view),mark.progress) != mark then throw TransferFailure.Changed
  }.flatMap(held => work(snapshot(held)))

  def take(mark: ImportMarker,page: TransferPage): IO[Unit] = IO.blocking(store.write { view =>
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
        values.foreach(v => Values.insert(view,value(id,v)))
      case TransferRow.ReceiptRow(r) => Receipts.insert(view,receipt(r))
      case TransferRow.SingleUse(g) => OneTime.insert(view,oneTime(g))
      case TransferRow.Reusable(g) => Content.insert(view,content(g))
      case TransferRow.EditRow(e) => Edits.insert(view,edit(e))
      case TransferRow.Account(_) => throw TransferFailure.Invalid
    }
    save(view,mark.copy(progress = mark.progress.next(page)))
    root.validate()
  })

  def exporting[A](work: ExportView => IO[A]): IO[A] = IO.blocking(store.read { opened =>
    if marker(opened).isEmpty then throw TransferFailure.Invalid
    TransferFence(opened.head,None)
  }).flatMap(held => work(snapshot(held)))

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

  def complete(mark: ImportMarker,verified: TransferFence): IO[Unit] = IO.blocking(store.write { view =>
    root.validate()
    requireFence(view,verified)
    if verified.witness.isEmpty || !mark.progress.finished || ImportMarker.importing(marker(view),mark.progress) != mark then
      throw TransferFailure.Changed
    view.admit(1,1)
    view.in(Collections.Root).delete(RootDocuments.Layout)
    RootDocuments.migrate(view)
    save(view,mark.copy(complete = true))
  }).adaptError {
    case failure if ponygirls.storage.StorageFailure.classOf(failure).contains(ponygirls.storage.StorageFailureClass.ConflictWithWriter) =>
      TransferFailure.Changed
  }

private[manure] object MongoTransfer:
  private case object ProjectionChecked extends RuntimeException with scala.util.control.NoStackTrace
  private val WitnessKey = "store-transfer-witness-v1"
  private def requireFence(view: ReadUnit,held: TransferFence): Unit =
    if view.head != held.head || held.witness.exists(nonce => !view.in(Collections.Root).get(WitnessKey)
      .exists(row => Stored(Collections.Root,row).text("nonce") == nonce)) then throw TransferFailure.Changed
  private val Key = "store-transfer-v1"
  private def marker(view: ReadUnit): Option[ImportMarker] = view.in(Collections.Root).get(Key).map(row =>
    ImportMarker.read(Stored(Collections.Root,row).text("value")))
  private def save(view: WriteUnit,mark: ImportMarker): Unit =
    RootDocuments.put(view,Doc("_id" -> Doc.text(Key),"value" -> Doc.text(mark.text)))
  def owner(view: ReadUnit): Option[String] = marker(view).map { mark =>
    if !mark.complete then throw TransferFailure.Pending
    mark.source.owner
  }
  def requireServable(view: ReadUnit): Unit = { owner(view); () }
