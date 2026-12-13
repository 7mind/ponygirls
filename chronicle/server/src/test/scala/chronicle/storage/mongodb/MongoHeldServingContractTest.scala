package chronicle.storage.mongodb

import chronicle.*
import java.lang.reflect.InvocationTargetException
import java.util.UUID
import com.mongodb.client.model.Filters
import ponygirls.mongodb.{Doc, MongoStore, Query, ServerSuite, Stored}
import ponygirls.retrieval.{RetrievalReads, ValueCorpus}
import scala.collection.mutable
import scala.util.Using

final class MongoHeldServingContractTest extends HeldServingContract(MongoPiecesFixture, ForeignHeldIdentity.DerivedFromBinding) {
  import ManifestArchiveInterfaces.*
  import ManifestSearchAdapter.{clock, contractDeadline}
  import MongoHeldServingFixture.Deployment

  override protected val config: Config = MongoHeldServingFixture.a
  private final class World(db: MongoFixture, manager: Using.Manager) {
    lazy val driver: MongoStore = db.db.store(ServerSuite.Limits)
    val deployments = mutable.Map.empty[SessionArchive, Deployment]
    def start(settings: Config): Deployment = {
      val startup = manager(MongoSearchStartup.open(db.db.endpoint, settings, ServerSuite.Limits))
      def resolve() = { val saved = startup.saved(); saved.resolve(EmbeddingResolution.declared(settings, saved.adoption)) }
      val _ = startup.start(resolve(), _ => ())
      startup.storage.direct { direct =>
        Vector(MongoPiecesJournalDocs.collection, MongoHeldPiecesJournal.collection, MongoHeldRestoreJournal.collection)
          .foreach(c => direct.ensure(c.name, c.indexes))
      }
      val kept = resolve()
      val _ = startup.reopen(kept)
      val deployment = new Deployment(startup.storage, settings, startup.catalog, kept)
      deployments(deployment.storage) = deployment
      deployment
    }
  }
  private val current = new ThreadLocal[World]
  private def world: World = Option(current.get()).getOrElse(fail("no owned serving fixture"))
  override protected def withServingFixture(settings: Config, form: SpaceForm)(work: PiecesPreparationContract.Fixture => Unit): Unit = {
    require(MongoPiecesFixture.forms.contains(form))
    MongoFixture { db =>
      Using.Manager { manager =>
        val earlier = new MongoPiecesFixture.Case(db, settings, IndexProfileCatalog.current(settings))
        val owned = new World(db, manager)
        assert(current.get() == null)
        current.set(owned)
        try {
          val _ = owned.start(settings)
          work(earlier)
        } finally current.remove()
      }.get
    }
  }
  override protected def deploy(f: PiecesPreparationContract.Fixture, settings: Config): SessionArchive = world.start(settings).storage
  private def deployment(archive: SessionArchive): Deployment = world.deployments(archive)
  protected def lane(archive: SessionArchive): HeldRestoreSwitch.Lane = deployment(archive).lane
  protected def readers(f: PiecesPreparationContract.Fixture, archive: SessionArchive, config: Config): (SearchIndex, Joined) = {
    val active = deployment(archive)
    active.search -> active.joined
  }
  protected def aggregateFence(t: Plant, change: () => Unit): (SearchIndex, ReadBudget) =
    (deployment(t.active).storage.manifestSearch(contractDeadline, clock, beforeFence = change), ReadBudget.unrestricted)
  override protected def seed(archive: SessionArchive, generation: UUID): Unit =
    MongoHeldServingFixture.seedTies(archive.asInstanceOf[MongoStorage], generation)
  protected def tiedMessages: List[String] = List("n1", "n0")

  private def nativeTerminal(damage: HeldServingDamage): HeldRestoreJournal.Row = damage match {
    case HeldServingDamage.ForeignBinding(row) =>
      // Only the seal inputs are stored natively. Rebuild the derived held identity, not the live installation.
      val changed = MongoHeldSwitchFixture.rebound(row.copy(receipt = None), row.seal.binding)
      val receipt = row.receipt.get
      changed.copy(receipt = Some(changed.installed(receipt.life, receipt.head)))
    case other => other.row
  }
  override protected def readTerminal[A](t: Plant, id: UUID)(read: (HeldRestoreJournal.Reader, RetrievalReads) => A): A = {
    // The row may be damaged after returning to A, when B's kept startup occurrence has ended.
    deployment(t.active).storage.searchUnits.get.readForVerify { (unit, _, index, _) =>
      read(MongoHeldRestoreJournal.read(unit, id), index)
    }
  }
  protected def overwriteTerminal(t: Plant, damage: HeldServingDamage): Unit = {
    val row = nativeTerminal(damage)
    val key = Keys.of(Keys.id(row.cursor.session), Keys.text("current"))
    world.driver.write { unit =>
      val stored = MongoHeldRestoreJournal.collection.in(unit)
      assert(stored.get(key).nonEmpty)
      stored.put(MongoHeldRestoreRows.document(key, row))
    }
  }

  private def posting(chunk: UUID): Stored = {
    val c = SearchDocs.words
    val rows = world.driver.read(unit => c.in(unit).all(Query(Filters.eq(SearchEntry.Id, chunk.toString)).limited(2)))
    assertEquals(rows.size, 1)
    val stored = Stored(c.name, rows.head)
    assertEquals(stored.id, PieceDocs.key(UUID.fromString(stored.text(SearchEntry.Generation)), stored.int(SearchEntry.Ordinal)))
    stored
  }
  protected def postingReader(archive: SessionArchive, id: UUID): () => Option[HeldPostingWriter] = {
    val key = posting(id).id
    val c = SearchDocs.words
    () => world.driver.read(unit => c.in(unit).get(key)).map { doc =>
      HeldPostingWriter(UUID.fromString(Stored(c.name, doc).text(SearchEntry.Generation)), None)
    }
  }
  private def misattribute(before: Stored, writer: UUID): Unit = {
    assertNotEquals(before.text(SearchEntry.Generation), writer.toString)
    val c = SearchDocs.words
    val changed = before.document.clone()
    val _ = changed.put(SearchEntry.Generation, Doc.text(writer.toString))
    world.driver.write(unit => c.in(unit).put(changed))
    assertEquals(world.driver.read(unit => c.in(unit).get(before.id)), Some(changed))
  }
  protected def damage(archive: SessionArchive, id: UUID, damage: HeldPostingDamage): Unit = {
    val before = posting(id)
    damage match {
      case HeldPostingDamage.Misattribute(writer) => misattribute(before, writer)
      case HeldPostingDamage.Delete => assert(world.driver.write(unit => SearchDocs.words.in(unit).delete(before.id)))
    }
  }
  protected def claimCarried(archive: SessionArchive, id: UUID, child: UUID): Unit = misattribute(posting(id), child)

  protected def observeBodies[A](t: Plant, chunk: UUID)(work: (Joined, () => Int, () => Int) => A): A = {
    val active = deployment(t.active)
    val began = mutable.ArrayBuffer.empty[UUID]
    val delivered = mutable.ArrayBuffer.empty[UUID]
    var validated = 0
    val real = new ManifestArchiveMongoJoined(active.storage, t.deployed, active.catalog.preferred, ManifestArchiveMongoFixture.options, clock,
      observer = new ManifestArchiveMongoJoined.Observer {
        override def fetched(id: UUID): Unit = { began += id; () }
      })
    // Observe the actual bound places and available chunks inside the real, final borrower's snapshot.
    // Its observer announces a fetch before the call; that alone does not establish delivery.
    val readMethod = classOf[ManifestArchiveMongoJoined].getDeclaredMethod("read", classOf[String], classOf[Page], classOf[ReadBudget], classOf[Function1[?, ?]])
    val joined = new Joined {
      protected def read[A](reader: String, page: Page, budget: ReadBudget)(use: ReadUnit => A): A = {
        val observed: ReadUnit => A = unit => use(new ReadUnit {
          export unit.{members, now, rank, remaining, semantic}
          val fields: Fields = new Fields {
            private val underlying = unit.fields
            export underlying.{browse, qualifyingIds, finishClauses}
            def finishList(facts: Facts): Selection = {
              val selected = underlying.finishList(facts)
              validated += selected.places.valuesIterator.flatten.count { place =>
                val address = place.ref.address
                address.corpus == ValueCorpus.Publications && address.id == chunk.toString
              }
              selected
            }
          }
          val hydration: Hydration = new Hydration {
            def bind(address: Address): Bound = unit.hydration.bind(address)
            def piece(ref: Bound): PieceRead = {
              val result = unit.hydration.piece(ref)
              result match {
                case PieceRead.Available(value) => delivered += value.id; ()
                case PieceRead.Retired(_) => ()
              }
              result
            }
          }
        })
        try readMethod.invoke(real, reader, page, budget, observed).asInstanceOf[A]
        catch { case e: InvocationTargetException => throw e.getCause }
      }
    }
    val result = work(joined, () => began.size, () => validated)
    assertEquals(delivered.toVector, Vector(chunk))
    assertEquals(delivered.toVector, began.toVector)
    result
  }

  override def munitTestTransforms: List[TestTransform] = super.munitTestTransforms :+
    new TestTransform("MongoDB serving elapsed time and host load", t =>
      t.withBody(() => MongoHeldServingFixture.timed(t.name)(t.body())))
}
