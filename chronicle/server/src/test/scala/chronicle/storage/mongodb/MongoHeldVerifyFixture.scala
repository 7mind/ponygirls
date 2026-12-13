package chronicle.storage.mongodb

import cats.effect.IO
import cats.effect.unsafe.implicits.global
import chronicle.*
import java.lang.management.ManagementFactory
import java.util.UUID
import org.bson.BsonDocument
import ponygirls.auth.{IndexingChoice, IndexingService}
import ponygirls.mongodb.ServerSuite
import ponygirls.retrieval.{ManifestHead, RetrievalReads}
import scala.util.Using

private[mongodb] object MongoHeldVerifyFixture extends munit.Assertions {
  import HeldRestorePreparation.Outcome
  import PiecesPreparationContract.{Owner, request, rows}

  val earlier: Config = MongoHeldFixture.config
  val later: Config = MongoHeldFixture.newer
  private val vector = MongoHeldFixture.vector

  def timed[A](name: String)(run: => A): A = {
    val host = ManagementFactory.getOperatingSystemMXBean
    val load = host.getSystemLoadAverage
    val start = System.nanoTime()
    try run finally println(f"MongoDB held verify $name: ${(System.nanoTime() - start) / 1e9}%.3f s; load $load%.2f -> ${host.getSystemLoadAverage}%.2f (1 min)")
  }

  type Image = (Long, Map[String, (Vector[BsonDocument], Set[(String, BsonDocument, Boolean)])])
  def image(db: MongoFixture, storage: MongoStorage): Image =
    storage.reading(_.head) -> db.collections.iterator.map(name => name -> (db.db.rows(name), db.indexes(name))).toMap

  def settings(db: MongoFixture, config: Config): MongoSearchReady.Settings =
    MongoSearchReady.Settings(db.db.endpoint, config, ServerSuite.Limits, Limits.production, MongoSearchReady.Placement.Native)

  final class Started(val db: MongoFixture, val startup: MongoSearchStartup, val resolved: MongoSearchStartup.Resolved, val config: Config) {
    def storage: MongoStorage = startup.storage
    def catalog: IndexProfileCatalog = startup.catalog
    def lane: HeldSearchVerify.Lane = MongoHeldReading.open(storage, catalog, resolved)
    def switch: MongoHeldRestoreSwitch = new MongoHeldRestoreSwitch(storage, catalog, resolved)
    def command: MongoSearchCommands = new MongoSearchCommands(settings(db, config), resolved)
    def index[A](read: RetrievalReads => A): A = storage.searchUnits.get.readForVerify((_, _, pieces, _) => read(pieces))
    def head(id: UUID): Option[ManifestHead] = index(_.manifestHead(id.toString))
    def snapshot: Image = image(db, storage)
    def preference(choice: IndexingChoice): Unit = {
      val _ = storage.accounts.write(_.accounts.indexing(IndexingService.Chronicle, config.indexingPolicy).setChoice(Owner, choice))
    }
  }

  def started[A](db: MongoFixture, config: Config)(use: Started => A): A =
    Using.resource(MongoSearchStartup.open(db.db.endpoint, config, ServerSuite.Limits)) { startup =>
      def resolve() = { val saved = startup.saved(); saved.resolve(EmbeddingResolution.declared(config, saved.adoption)) }
      val _ = startup.start(resolve(), _ => ())
      startup.storage.direct { direct =>
        Vector(MongoPiecesJournalDocs.collection, MongoHeldPiecesJournal.collection, MongoHeldRestoreJournal.collection)
          .foreach(c => direct.ensure(c.name, c.indexes))
      }
      use(new Started(db, startup, resolve(), config))
    }

  def publish(storage: MongoStorage, config: Config, size: Int)(switch: (() => Boolean) => Boolean): UUID = {
    val receipt = storage.ingest(Owner, request(size, None, 0))
    val claim = storage.claim(Set(config.profile), ClaimScope.Owner(Owner), 300).get
    val content = rows(claim, 2, vector)
    assert(switch(() => storage.publishProblems(claim, content)))
    receipt.sessionId
  }

  def planted[A](sizes: Int*)(use: (Started, Vector[UUID]) => A): A = MongoFixture { db =>
    val old = new MongoPiecesFixture.Case(db, earlier, IndexProfileCatalog.current(earlier))
    val ids = sizes.toVector.map(n => publish(old.archive, earlier, n)(run => old.withoutPreparation(run())))
    started(db, later) { current =>
      current.preference(IndexingChoice.Disable)
      use(current, ids)
    }
  }

  def prepare(lane: MongoHeldRestoreSwitch, id: UUID, page: Int): Outcome = {
    val writer = new HeldRestoreWriter(lane.preparation)
    var result = writer.open(id)
    var steps = 0
    while (result.isInstanceOf[Outcome.More] && steps < 128) {
      val Outcome.More(at) = result: @unchecked
      result = writer.advance(at, page)
      steps += 1
    }
    result
  }

  def install(on: Started, id: UUID, page: Int = 128): HeldRestoreJournal.Receipt = {
    val lane = on.switch
    prepare(lane, id, page) match {
      case prepared: Outcome.Prepared => new HeldRestoreSwitch(lane).install(prepared)
      case other => fail(s"expected prepared held restoration, got $other")
    }
  }

  def checked(run: (HeldSearchVerify.Finding => Unit) => IO[Boolean]): (Boolean, Vector[HeldSearchVerify.Finding]) = {
    val findings = Vector.newBuilder[HeldSearchVerify.Finding]
    val clean = run(f => { val _ = findings.addOne(f) }).unsafeRunSync()
    clean -> findings.result()
  }

  def verify(on: Started, secondLook: IO[Unit] = IO.unit): (Boolean, Vector[HeldSearchVerify.Finding]) =
    checked(new MongoHeldSearchVerify(on.lane, secondLook).run)

  def currentKey(id: UUID): String = Keys.of(Keys.id(id), Keys.text("current"))
}
