package chronicle.storage.mongodb

import chronicle.*
import com.mongodb.client.MongoClients
import com.mongodb.client.model.{Filters,Updates}
import java.util.UUID
import org.bson.{BsonDocument,BsonNull,BsonValue}
import ponygirls.mongodb.{Doc,MongoStore,ServerSuite,WriteUnit}
import ponygirls.retrieval.RetrievalUnit
import scala.collection.mutable
import scala.util.Using

private[mongodb] object MongoHeldOmissionContractFixture extends PiecesPreparationContract.Backend with HeldOmissionDamageFixture {
  import HeldOmissionDamage.*
  import HeldRestoreJournal.Row
  import PiecesPreparationContract.Fixture

  val forms = List(SpaceForm.Piece)
  val pieceCountSealCursor = false

  /** A held lane over a deployment's own startup, and beside it the ordinary writer, a second handle on the same
    * database with the count limit and the switch faults of a case: the omission is not made by the lane's storage. */
  private final class Deployment(val lane: MongoHeldRestoreSwitch, val writer: MongoStorage, val seam: PublicationSwitch)

  private final class World(val db: MongoFixture, manager: Using.Manager) {
    lazy val driver: MongoStore = db.store()
    val deployments = mutable.Map.empty[SessionArchive,Deployment]

    def start(config: Config): Deployment = {
      val seam = new PublicationSwitch
      val endpoint = db.db.endpoint
      val startup = manager(MongoSearchStartup.open(endpoint, config, ServerSuite.Limits))
      def resolve() = { val saved = startup.saved(); saved.resolve(EmbeddingResolution.declared(config, saved.adoption)) }
      val _ = startup.start(resolve(), _ => ())
      startup.storage.direct { direct =>
        Vector(MongoHeldPiecesJournal.collection, MongoHeldRestoreJournal.collection)
          .foreach(c => direct.ensure(c.name, c.indexes))
      }
      val kept = resolve()
      val handle = manager(MongoStore.open(endpoint, ServerSuite.Limits, "held-omission-writer"))
      val writer = MongoStorage.withSearchUnits(handle, config, startup.catalog, Limits.production, seam,
        MongoSearchUnits.Hooks.none, MongoFilePlacement.Native, MongoPiecesPreparation.Hooks(countLimit = () => seam.limit))
      writer.reading(MongoSearchStartup.reopenOn(_, kept, startup.catalog))
      val result = new Deployment(new MongoHeldRestoreSwitch(startup.storage, startup.catalog, kept), writer, seam)
      deployments(writer) = result
      result
    }
  }
  /** The case's world is read by the peer thread that holds the writer, so it is not thread-local; a suite runs its cases one at a time. */
  @volatile private var current = Option.empty[World]
  private def world: World = current.getOrElse(fail("no owned omission fixture"))
  private def deployment(a: SessionArchive): Deployment = world.deployments.getOrElse(a, fail("no deployment of this archive"))

  def use(config: Config, form: SpaceForm)(work: Fixture => Unit): Unit = {
    require(forms.contains(form))
    owned(config, IndexProfileCatalog.current(config), earlier = false)(work)
  }
  /** The historical case starts its own deployment before it plants, on the archive of the earlier profile. */
  def withAlternate(config: Config, catalog: IndexProfileCatalog)(work: Fixture => Unit): Unit = owned(config, catalog, earlier = true)(work)
  private def owned(config: Config, catalog: IndexProfileCatalog, earlier: Boolean)(work: Fixture => Unit): Unit = MongoFixture { db =>
    Using.Manager { manager =>
      val kept = new World(db, manager)
      val first = new MongoPiecesFixture.Case(db, config, catalog)
      if (earlier) kept.deployments(first.archive) = kept.start(config)
      assert(current.isEmpty)
      current = Some(kept)
      try work(first) finally current = None
    }.get
  }
  def deploy(config: Config): SessionArchive = world.start(config).writer
  def lane(a: SessionArchive): MongoHeldRestoreSwitch = deployment(a).lane
  def reconciliation(a: SessionArchive): HeldOmissionReconcile.Lane = new MongoHeldOmissionReconcile(deployment(a).writer)

  private final case class Lost(commit: Boolean, failure: StorageFailure, ended: () => Unit)

  /** The fault is raised in the real switch callback (rollback), or after its acknowledgement and before recovery.
    * Each fault is raised once; the lost-reply cases count that their callback was reached. */
  private final class PublicationSwitch extends UnitSeam {
    @volatile var limit: Int = RetrievalUnit.MaxManifestPieces
    private var next = Option.empty[Lost]
    def losing(loss: Lost)(work: => Boolean): Boolean = {
      assert(next.isEmpty)
      next = Some(loss)
      try work finally next = None
    }
    def unit[A](name: String, work: WriteUnit => A): WriteUnit => A = next match {
      case Some(loss) if name == Units.PublishSwitch && !loss.commit => unit => {
        next = None
        val _ = work(unit)
        loss.ended()
        throw loss.failure
      }
      case _ => work
    }
    def left(name: String): Unit = next.filter(loss => name == Units.PublishSwitch && loss.commit).foreach { loss =>
      next = None
      loss.ended()
      throw loss.failure
    }
    def part(part: StagedPart): Unit = ()
  }

  def countLimited(a: SessionArchive)(work: => Boolean): Boolean = {
    val seam = deployment(a).seam
    seam.limit = 0
    try work finally seam.limit = RetrievalUnit.MaxManifestPieces
  }
  def lose(a: SessionArchive,commit: Boolean,failure: StorageFailure)(ended: () => Unit)(work: => Boolean): Boolean =
    deployment(a).seam.losing(Lost(commit,failure,ended))(work)

  /** A writer that is still in its commit window: an independent transaction, of a client of its own, that holds the open
    * change of the store's head, which the fence of every other writing unit changes last. The observation of the lost
    * reply cannot conclude beside it (its fence fails with a conflict), and the peer never submits its change. */
  def holdWriter(id: UUID)(work: => Unit): Unit = {
    world.driver.read(unit => assert(Sources.get(unit,id).flatMap(_.published).nonEmpty))
    val database = world.db.db
    Using.resource(MongoClients.create(database.server.uri)) { client =>
      Using.resource(client.startSession()) { session =>
        session.startTransaction()
        try {
          val head = client.getDatabase(database.name).getCollection("ponygirls_store",classOf[BsonDocument])
          assert(head.findOneAndUpdate(session,Filters.eq("_id","head"),Updates.inc("n",1L)) != null)
          work
        } finally if (session.hasActiveTransaction) session.abortTransaction()
      }
    }
  }

  /** A birth is an input to the stored seal; its request is that seal rebuilt, by the proof's own rows, over the chosen birth. */
  override def birthRequest(original: Row,binding: HeldPiecesProof.Binding,proof: => HeldPiecesWork.Row): ponygirls.retrieval.RestoreSpec = {
    val real = proof
    assertEquals(HeldPiecesWork.seal(original.seal.binding,real),original.seal)
    HeldPiecesWork.seal(binding,real).request
  }

  private val terminal = MongoHeldRestoreJournal.collection
  private def stored(row: Row): Option[BsonDocument] = world.driver.read(unit => terminal.in(unit).get(MongoHeldRestoreJournal.currentKey(row.cursor.session)))
  private def damaged(damage: HeldOmissionDamage,expected: Row): (String,BsonValue) = damage match {
    case MissingReceipt => "receipt" -> BsonNull.VALUE
    case Birth(_) => "binding.birth" -> Doc.text(expected.seal.binding.source.firstRevision.toString)
    case Life(_) => "receipt.life.epoch" -> Doc.long(expected.receipt.get.life.epoch)
    case Metadata(_) => "receipt.head.description" -> Doc.text(expected.receipt.get.head.metadataRevision)
    case OriginPin(_) | AttemptAuthority(_) => fail("the stored binding derives the origin pin and target authority")
  }
  def plant(archive: SessionArchive,lane: HeldRestoreSwitch.Lane,original: Row,damage: HeldOmissionDamage): Unit = {
    val (path0,value0) = damage match {
      case MissingReceipt => "receipt" -> BsonNull.VALUE
      case Birth(revision) => "binding.birth" -> Doc.text(revision.toString)
      case Life(epoch) => "receipt.life.epoch" -> Doc.long(epoch)
      case Metadata(revision) => "receipt.head.description" -> Doc.text(revision)
      case OriginPin(_) | AttemptAuthority(_) => fail("the stored binding derives the origin pin and target authority")
    }
    def fix(name: String) = sys.env.get("NM2_FIX").contains(name)
    val (path,value) = if (fix("wrong") && damage.isInstanceOf[Life]) ("receipt.head.description" -> Doc.text("wrong")) else (path0,value0)
    if (fix("delete")) world.driver.write { unit => assert(terminal.in(unit).delete(MongoHeldRestoreJournal.currentKey(original.cursor.session))) }
    else if (!fix("noop")) world.driver.write { unit =>
      assert(terminal.in(unit).update(Filters.and(Filters.eq("_id",MongoHeldRestoreJournal.currentKey(original.cursor.session)),
        Filters.eq("attempt",original.cursor.attempt.toString)),Updates.set(path,value)))
    }
  }

  /** The stored document before the plant, with the one field the damage names set to the expected row's value, is
    * what the native read must show afterwards, beside the decoded row. */
  override def witness(archive: SessionArchive,lane: HeldRestoreSwitch.Lane,original: Row,damage: HeldOmissionDamage,expected: Row): () => Unit = {
    val (path,value) = damaged(damage,expected)
    val doc = stored(original).get.clone()
    val fields = path.split('.')
    val _ = fields.dropRight(1).foldLeft(doc)((parent,field) => parent.getDocument(field)).put(fields.last,value)
    val decoded = super.witness(archive,lane,original,damage,expected)
    () => { assertEquals(stored(original),Some(doc)); decoded() }
  }

  private val generations = GenerationDocs.collection
  def publishedCount(archive: SessionArchive,id: UUID,generation: UUID): Int = world.driver.read { unit =>
    assertEquals(Sources.get(unit,id).flatMap(_.published).map(_.generation),Some(generation))
    generations.in(unit).get(generation.toString).get.getInt32("pieces").getValue
  }
  def changePublishedCount(id: UUID,generation: UUID,before: Int,after: Int): Unit = {
    val driver = world.driver
    val key = generation.toString
    val expected = driver.read(unit => generations.in(unit).get(key)).get.clone()
    val _ = expected.put("pieces",Doc.int(after))
    driver.write { unit =>
      assert(generations.in(unit).update(Filters.and(Filters.eq("_id",key),Filters.eq("source",id.toString),
        Filters.eq("pieces",before)),Updates.set("pieces",after)))
    }
    assertEquals(driver.read(unit => generations.in(unit).get(key)),Some(expected))
  }
}
