package chronicle.storage.mongodb

import chronicle.*
import java.util.UUID
import org.bson.BsonNull
import ponygirls.auth.{IndexingChoice,IndexingService}
import ponygirls.mongodb.{MongoStore,Query,ServerSuite,WriteUnit}
import ponygirls.retrieval.{RetrievalReads,RetrievalUnit}
import ponygirls.retrieval.mongodb.MongoRetrieval
import scala.collection.mutable
import scala.util.Using

private[mongodb] final class MongoHeldMixedInstallFixture(driver: MongoStore) extends HeldMixedInstallFixture with munit.Assertions {
  import HeldMixedInstallFixture.{HeadOnly,ReceiptOnly}

  def plantReceipt(plant: ReceiptOnly): Unit = driver.write { unit =>
    val key=MongoHeldRestoreJournal.currentKey(plant.source)
    val rows=MongoHeldRestoreJournal.collection.in(unit)
    val before=rows.get(key).get
    assertEquals(MongoHeldRestoreRows.read(before),plant.sealedRow)
    val changed=before.clone()
    val receipt=MongoHeldRestoreRows.document(key,plant.sealedRow.copy(receipt=Some(plant.receipt))).get("receipt")
    val _=changed.put("receipt",receipt)
    rows.put(changed)
  }
  def eraseReceipt(plant: HeadOnly): Unit = driver.write { unit =>
    val key=MongoHeldRestoreJournal.currentKey(plant.source)
    val rows=MongoHeldRestoreJournal.collection.in(unit)
    val before=rows.get(key).get
    assertEquals(MongoHeldRestoreRows.read(before),plant.installedRow)
    val changed=before.clone()
    val _=changed.put("receipt",BsonNull.VALUE)
    rows.put(changed)
  }
}

/** A new kept ledger occurrence is borrowed for every deployment, even when returning to the first space. */
private[mongodb] final class MongoHeldMixedBackend extends PiecesPreparationContract.Backend {
  import PiecesPreparationContract.Fixture
  val forms=MongoPiecesFixture.forms
  val pieceCountSealCursor=MongoPiecesFixture.pieceCountSealCursor
  private val current=new ThreadLocal[World]
  def world: World = Option(current.get()).getOrElse(throw new IllegalStateException("no owned held fixture"))

  final class Deployment(val storage: MongoStorage,val config: Config,val catalog: IndexProfileCatalog,
    val kept: MongoSearchStartup.Resolved,val submission: Submission) {
    def switch: HeldRestoreSwitch.Lane = new MongoHeldRestoreSwitch(storage,catalog,kept)
    def auth: Auth = Auth.over(storage.accounts,storage.mutations,config,new JobBudget(JobLimits.production,storage.accountClock),storage.accountClock)
  }
  final class World(db: MongoFixture,manager: Using.Manager,val earlier: MongoPiecesFixture.Case) {
    private val byArchive=mutable.Map.empty[SessionArchive,Deployment]
    private var running=Option.empty[Deployment]
    def active: Deployment=running.get
    lazy val damage: HeldMixedInstallFixture = new MongoHeldMixedInstallFixture(db.store())
    def deployment(a: SessionArchive): Deployment = byArchive(a)
    def startEarlier(config: Config): Unit = byArchive(earlier.archive)=start(config)
    def start(config: Config): Deployment = {
      val submission=new Submission
      val startup=manager(MongoSearchStartup.open(db.db.endpoint,config,ServerSuite.Limits,seam=submission))
      def resolve(): MongoSearchStartup.Resolved = {
        val saved=startup.saved()
        saved.resolve(EmbeddingResolution.declared(config,saved.adoption))
      }
      val started=startup.start(resolve(),_ => ())
      startup.storage.direct { direct =>
        Vector(MongoPiecesJournalDocs.collection,MongoHeldPiecesJournal.collection,MongoHeldRestoreJournal.collection)
          .foreach(c => direct.ensure(c.name,c.indexes))
      }
      val kept=resolve()
      require(startup.reopen(kept)==started)
      val opened=new Deployment(startup.storage,config,startup.catalog,kept,submission)
      byArchive(opened.storage)=opened
      running=Some(opened)
      opened
    }
  }

  /** A callback can lose the real outcome without this seam, but this control specifically fails
    * the named native unit before submission and must not reach its after-commit hook. */
  final class Submission extends UnitSeam {
    private var stop=Option.empty[IllegalStateException]
    private var aborted=0
    private var committed=0
    def unit[A](name: String,work: WriteUnit => A): WriteUnit => A =
      if(name!=MongoHeldRestoreSwitch.Install || stop.isEmpty) work
      else unit => {
        val _=work(unit)
        require(unit.wrote)
        aborted+=1
        throw stop.get
      }
    def left(name: String): Unit = if(name==MongoHeldRestoreSwitch.Install && stop.nonEmpty) committed+=1
    def part(part: StagedPart): Unit = ()
    def abort[A](work: => A)(supplied: StorageFailure): Nothing = {
      val sentinel=new IllegalStateException("abort the native switch unit")
      require(stop.isEmpty)
      stop=Some(sentinel); aborted=0; committed=0
      try {
        val _=work
        throw new AssertionError("the native switch unit returned")
      } catch { case e: IllegalStateException if e eq sentinel =>
        require(aborted==1 && committed==0 && e.getSuppressed.isEmpty)
        throw supplied
      } finally stop=None
    }
  }

  def use(config: Config,form: SpaceForm)(work: Fixture => Unit): Unit = {
    require(forms.contains(form))
    withAlternate(config,IndexProfileCatalog.current(config))(work)
  }
  def withAlternate(config: Config,catalog: IndexProfileCatalog)(work: Fixture => Unit): Unit = MongoFixture { db =>
    Using.Manager { manager =>
      val delegate=new MongoPiecesFixture.Case(db,config,catalog)
      val owned=new World(db,manager,delegate)
      require(current.get()==null)
      current.set(owned)
      try {
        owned.startEarlier(config)
        work(new Fixture {
          export delegate.{startTransitionProfile as _,fillFrom as _,verifyJoined as _,verifyPlantHead as _,verifyDescriptionRequest as _,
            verifyWrite as _,readTransition as _,readIndex as _,indexing as _,purgeFilled as _,*}
          private def search=owned.active.storage.searchUnits.get
          def indexing(on: Boolean): Unit = owned.active.storage.accounts.write { unit =>
            val _=unit.accounts.indexing(IndexingService.Chronicle,owned.active.config.indexingPolicy)
              .setChoice(PiecesPreparationContract.Owner,if(on) IndexingChoice.Enable else IndexingChoice.Disable)
          }
          def purgeFilled(id: UUID): Unit = MongoAccountHooks.purge(owned.active.storage,id)
          def readIndex[A](work: (RetrievalReads,RetrievalReads) => A): A = search.readForFill((_,_,pieces,heads) => work(pieces,heads))
          def verifyWrite[A](work: (RetrievalUnit,RetrievalUnit) => A): A =
            search.writeJoined(MongoSearchUnits.Switches(pieces=1,heads=2))((_,_,pieces,heads) => work(pieces,heads))
          def readTransition[A](work: (PiecesPreparationJournal.Journal,RetrievalReads,RetrievalReads,AnyRef) => A): A =
            search.writeJoined(MongoSearchUnits.Switches.Facts) { (native,_,pieces,heads) =>
              val drafted=native.in(MongoRetrieval.Staged).all(Query.all.sorted(ContentRows.ascending))
              work(MongoPiecesJournal.write(native),pieces,heads,drafted)
            }
          override def verifyJoined[A](work: (PiecesPreparationJournal.Journal,RetrievalUnit) => A): A = delegate.verifyJoined(work)
          override def verifyPlantHead(heads: RetrievalUnit,owner: String,id: UUID,revision: Int,request: chronicle.api.IngestRequest): Unit =
            delegate.verifyPlantHead(heads,owner,id,revision,request)
          override def verifyDescriptionRequest(attempt: PiecesPreparationJournal.Attempt): String = delegate.verifyDescriptionRequest(attempt)
          def startTransitionProfile(config: Config): (SessionArchive,Auth) = {
            val active=owned.start(config)
            active.storage -> active.auth
          }
          def fillFrom(a: SessionArchive,id: UUID,limit: Int): PiecesFill.Outcome = {
            val active=owned.deployment(a)
            PiecesFill.run(id,new MongoPiecesFill(active.storage,active.catalog,id),limit)
          }
        })
      } finally current.remove()
    }.get
  }
}
