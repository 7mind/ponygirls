package manure.storage.mongodb

import cats.effect.IO
import com.mongodb.ConnectionString
import java.net.URLEncoder
import java.nio.charset.StandardCharsets.UTF_8
import java.util.concurrent.ThreadLocalRandom
import java.util.concurrent.atomic.AtomicReference
import manure.*
import manure.storage.RootLease
import org.bson.BsonDocument
import ponygirls.auth.mongodb.MongoAccounts
import ponygirls.mongodb.{Doc,MongoEndpoint,MongoFailure,MongoStore,Query,ReadUnit,Stored,WriteUnit}
import ponygirls.retrieval.mongodb.MongoRetrieval
import ponygirls.storage.{StorageFailure,StorageFailureClass}
import scala.jdk.CollectionConverters.*
import scala.util.control.NonFatal

private[mongodb] object RootDocuments:
  import Collections.*
  val Layout = "layout"
  private val Version = 1
  private val Destination = "destination"
  private val Identity = "identity"
  private val Number = "number"
  private val Plan = "plan"
  private val Digest = "digest"
  private val Status = "status"

  def number(view: ReadUnit): Option[Long] = view.in(Root).get(Layout).map { document =>
    val stored = Stored(Root,document)
    val number = stored.long(Number)
    if stored.int(Layout) != Version || number <= 0 then throw MongoFailure(MongoFailure.Kind.Layout)
    number
  }
  def migrate(view: WriteUnit): Unit =
    if number(view).isEmpty then
      put(view,Doc("_id" -> Doc.text(Layout),Layout -> Doc.int(Version),Number -> Doc.long(ThreadLocalRandom.current().nextLong(1,Long.MaxValue))))

  private def fields[A](code: String)(read: => A): A =
    try read
    catch case failure: MongoFailure if failure.kind == MongoFailure.Kind.StoredRow => throw DomainError(code)
  def binding(document: BsonDocument): Array[Byte] = fields("root-binding-invalid")(Stored(Root,document).bytes(Identity))
  def binding(bytes: Array[Byte]): BsonDocument = Doc("_id" -> Doc.text(Binding),Identity -> Doc.bytes(bytes))
  def receipt(document: BsonDocument): StoredRootMigration =
    val stored = Stored(Root,document)
    val (bytes,digest,status) = fields("migration-receipt-invalid")((stored.bytes(Plan),stored.text(Digest),stored.text(Status)))
    Require(bytes.length <= RootMigrationPlan.MaximumBytes,"migration-receipt-invalid")
    val plan = RootMigrationPlan.decode(CurrentWire.parse(Exact.string(bytes)))
    Require(plan.sha256 == digest && java.util.Arrays.equals(bytes,plan.bytes) &&
      (status == StoredRootMigration.Pending || status == StoredRootMigration.Applied),"migration-receipt-invalid")
    StoredRootMigration(plan,status)
  def receipt(plan: RootMigrationPlan,status: String): BsonDocument =
    Doc("_id" -> Doc.text(Receipt),Plan -> Doc.bytes(plan.bytes),Digest -> Doc.text(plan.sha256),Status -> Doc.text(status))
  def destination(record: ImportedDestination): BsonDocument = Doc("_id" -> Doc.text(Destination),
    "id" -> Doc.text(record.id),"root" -> Doc.text(record.root),"source" -> Doc.text(record.source),"writesStarted" -> Doc.flag(record.writesStarted))
  def destination(view: ReadUnit): Option[ImportedDestination] = view.in(Root).get(Destination).map { document =>
    val stored = Stored(Root,document)
    fields("migration-required")(ImportedDestination(stored.text("id"),stored.text("root"),stored.text("source"),stored.flag("writesStarted")))
  }
  def observe(view: ReadUnit,receipt: Option[BsonDocument]): RootOwnershipState =
    val owner = MongoTransfer.owner(view)
    number(view)
    RootOwnershipState(destination(view),view.in(Root).get(Binding).map(row => RootBinding.decode(binding(row))),
      view.in(Artifacts).first(Query.all).isEmpty,receipt.map(RootDocuments.receipt),owner)
  def put(view: WriteUnit,document: BsonDocument): Unit =
    view.admit(1,1)
    view.in(Root).put(document)

private[mongodb] final class MongoRootBinding(store: MongoStore,root: RootLease,fence: RootFence,
    prepareServiceCollections: () => Unit,initializeSearch: WriteUnit => (() => Unit)) extends RootBindingStore:
  import Collections.*
  private val observed = new AtomicReference(Option.empty[Option[BsonDocument]])

  def observe(): IO[RootOwnershipState] = IO.blocking(store.read { view => root.run {
    val receipt = view.in(Root).get(Receipt)
    val state = RootDocuments.observe(view,receipt)
    observed.set(Some(receipt))
    state
  }})

  def migrate(): IO[Unit] = IO.blocking {
    if store.direct.prepared then store.read(MongoTransfer.requireServable)
    store.direct.prepare()
    store.direct.ensure(Root,Nil)
    prepareServiceCollections()
    MongoAccounts.prepareCollections(store)
    MongoRetrieval.prepareCollections(store)
    store.write { view =>
      MongoTransfer.requireServable(view)
      RootDocuments.migrate(view)
    }
  }

  def initialize(work: RootBindingUnit => Unit): IO[Unit] = IO.blocking {
    val (accepted,open) = store.write { view =>
      val result = root.run {
        MongoTransfer.requireServable(view)
        if RootDocuments.number(view).isEmpty then throw MongoFailure(MongoFailure.Kind.Layout)
        val unit = new BindingUnit(view)
        val receipt = view.in(Root).get(Receipt)
        if observed.get().exists(_ != receipt) then throw new RootBindingChanged()
        receipt.foreach(RootDocuments.receipt)
        work(unit)
        MongoAccounts.initializeLayout(view)
        MongoRetrieval.initialize(view)
        (RootAccepted(receipt,unit.accepted),initializeSearch(view))
      }
      root.validate()
      result
    }
    open()
    fence.accept(accepted)
  }

private final class BindingUnit(view: WriteUnit) extends RootBindingUnit:
  private def read = view.in(Collections.Root).get(Collections.Binding)
  private var last = Option.empty[Option[BsonDocument]]
  def accepted: Option[Option[BsonDocument]] = last
  def stored: Option[Array[Byte]] =
    val found = read
    last = Some(found)
    found.map(RootDocuments.binding)
  def adopt(binding: RootBinding): Unit =
    last = Some(read.orElse {
      val document = RootDocuments.binding(binding.bytes)
      RootDocuments.put(view,document)
      Some(document)
    })

/** Root-identity commands use the runtime's write fence instead of a server client sample. */
final class MongoRootMigration(store: MongoStore,endpoint: MongoEndpoint) extends RootMigrationStore:
  import Collections.*
  // Driver options can carry credentials, so build the plan address from only the parsed topology.
  private val address =
    val uri = try new ConnectionString(endpoint.uri) catch case NonFatal(_) => throw new IllegalArgumentException("invalid MongoDB URI")
    val scheme = if uri.isSrvProtocol then "mongodb+srv" else "mongodb"
    val replica = Option(uri.getRequiredReplicaSetName).fold("")(name => "?replicaSet=" + URLEncoder.encode(name,UTF_8))
    s"$scheme://${uri.getHosts.asScala.mkString(",")}/$replica"
  private def rows(view: ReadUnit): RootRows = RootRows(view.in(Root).get(Binding),view.in(Root).get(Receipt))
  private def found(view: ReadUnit,held: RootRows,unlaid: => Nothing): RootMigrationView =
    MongoTransfer.requireServable(view)
    val number = RootDocuments.number(view).getOrElse(unlaid)
    val binding = held.binding.map(row => RootBinding.decode(RootDocuments.binding(row))).getOrElse(throw DomainError("migration-required"))
    RootMigrationView(RootMigrationDatabase(address,endpoint.login.fold("")(_.user),endpoint.database,number),binding,
      RootDocuments.destination(view),held.receipt.map(RootDocuments.receipt))

  def snapshot[A](work: RootMigrationView => A): IO[A] = IO.blocking(store.read { view =>
    work(found(view,rows(view),throw DomainError("migration-required")))
  })
  def read[A](work: RootMigrationView => A): IO[A] = snapshot(work)
  def exclusive[A](work: RootMigrationUnit => A): IO[A] = IO.blocking {
    val (result,unchanged) = store.write { view =>
      val held = rows(view)
      val unit = new MigrationUnit(view,found(view,held,throw MongoFailure(MongoFailure.Kind.Layout)))
      val result = work(unit)
      (result,Option.unless(view.wrote)(held))
    }
    unchanged.foreach { held =>
      if store.read(rows) != held then throw StorageFailure(StorageFailureClass.ConflictWithWriter,None)
    }
    result
  }

private final case class RootRows(binding: Option[BsonDocument],receipt: Option[BsonDocument])

private final class MigrationUnit(writer: WriteUnit,val view: RootMigrationView) extends RootMigrationUnit:
  private var binding = view.binding.bytes
  private var receipt = view.migration
  def begin(plan: RootMigrationPlan): Unit =
    if receipt.nonEmpty || plan.bytes.length > RootMigrationPlan.MaximumBytes then throw MongoFailure(MongoFailure.Kind.Fault)
    RootDocuments.put(writer,RootDocuments.receipt(plan,StoredRootMigration.Pending))
    receipt = Some(StoredRootMigration(plan,StoredRootMigration.Pending))
  def finish(plan: RootMigrationPlan): Unit =
    Require(java.util.Arrays.equals(binding,plan.legacy.bytes),"migration-plan-stale")
    val held = receipt.getOrElse(throw MongoFailure(MongoFailure.Kind.Fault))
    Require(held.status == StoredRootMigration.Pending && held.plan.sha256 == plan.sha256,"migration-receipt-invalid")
    val portable = plan.portable.bytes
    RootDocuments.put(writer,RootDocuments.binding(portable))
    RootDocuments.put(writer,RootDocuments.receipt(held.plan,StoredRootMigration.Applied))
    binding = portable
    receipt = Some(held.copy(status=StoredRootMigration.Applied))
