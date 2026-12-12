package chronicle

import chronicle.api.*
import chronicle.storage.memory.{MemoryArchive,MemoryReading,MemoryStorage,MemoryVectorForm}
import java.time.Instant
import java.util.UUID
import ponygirls.auth.{IndexingChoice,IndexingService}
import scala.util.Using

private[chronicle] object ManifestArchiveBaselineFixtures {
  val epoch = "2026-01-01T00:00:00Z"
  val east = List(1d,0d,0d)
  val far = List(-1d,0d,0d)
  def angle(theta: Double): List[Double] = List(math.cos(theta),math.sin(theta),0d)
  val summary = "field notes"
  val claimLeaseSeconds = 300

  final case class Note(text: String,vector: List[Double]=east,tags: List[String]=Nil,summary: String=ManifestArchiveBaselineFixtures.summary)
  final case class Plant(role: String,owner: String,request: IngestRequest,id: UUID,head: ContentView,published: Option[ContentView])

  /** The observed read handles over the seeded state, for a paired door to open its joined adapter. */
  enum Reads {
    case Memory(storage: MemoryStorage)
    case Postgres(database: Database)
  }
  trait Backend {
    def name: String
    def config: Config
    def readClock: java.time.Clock
    def archive: SessionArchive & SessionReads
    def accounts: AccountUnits
    def mutations: OwnerMutations
    def form: SpaceForm
    def index: ArchiveIndex
    def reads: Reads
    def traffic: ManifestArchiveBaselineTraffic
    def under(config: Config)(run: Backend => Unit): Unit
  }

  // One catalog/start per deployment, but the same real archive, including on an embedding-space change.
  def memory(config: Config)(run: Backend => Unit): Unit = {
    memory(config,false)(run)
  }
  def memory(config: Config,observeJoined: Boolean)(run: Backend => Unit): Unit = {
    val clock = new StoreClock(Instant.parse(epoch))
    val observer = new ManifestArchiveBaselineTraffic(jdbc=false)
    def baselineState(): MemoryArchive = {
    val state = new MemoryArchive(config,IndexProfileCatalog.current(config),clock,MemoryVectorForm.Text) {
      override protected def reading(reader: String): MemoryReading = {
        val snapshot = super.reading(reader)
        observer.presented(snapshot)
        snapshot
      }
    }
    state
    }
    val state = if(observeJoined) new storage.memory.RehearsalMemoryArchive(config,clock,observer) else baselineState()
    def deployment(declared: Config): Backend = new Backend {
      val name = "memory"
      val config = declared
      def readClock: java.time.Clock = clock
      val form = SpaceForm.Text
      private val catalog = IndexProfileCatalog.current(declared)
      private val storage = new MemoryStorage(state,declared,catalog,clock,UploadPolicy.production,RawStream.Policy.production.epochWindowBytes,new JobBudget(JobLimits.production,clock))
      storage.lifecycle.start(ArchiveDeclaration.of(declared,catalog),_ => ())
      def archive: SessionArchive & SessionReads = storage.archive
      def accounts: AccountUnits = storage.accounts
      def mutations: OwnerMutations = storage.mutations
      def index: ArchiveIndex = storage.archiveIndex
      def reads: Reads = Reads.Memory(storage)
      def traffic: ManifestArchiveBaselineTraffic = observer
      def under(config: Config)(run: Backend => Unit): Unit = run(deployment(config))
    }
    run(deployment(config))
  }

  def postgres(run: Backend => Unit): Unit = {
    // Do not let PostgresAdapter's standalone missing-database convention skip this leg.
    Check(PostgresAdapter.named().isDefined,"test","Archive baseline needs an owned PostgreSQL database")
    def deployment(s: PostgresStore)(run: Backend => Unit): Unit = {
      val observer = new ManifestArchiveBaselineTraffic(jdbc=true)
      Using.resource(Database.withFactory(s.config,s.catalog,observer)) { read =>
        run(new Backend {
          val name = "postgresql"
          def config: Config = s.config
          def readClock: java.time.Clock = java.time.Clock.systemUTC()
          val form = s.form
          def archive: SessionArchive & SessionReads = s.archive
          def accounts: AccountUnits = s.accounts
          def mutations: OwnerMutations = s.mutations
          val index: ArchiveIndex = new PostgresArchiveIndex(read,new PostgresArchive(read,s.config),s.config)
          def reads: Reads = Reads.Postgres(read)
          def traffic: ManifestArchiveBaselineTraffic = observer
          def under(config: Config)(run: Backend => Unit): Unit = deployment(s.under(config))(run)
        })
      }
    }
    PostgresAdapter.database(Fixtures.config())(s => deployment(s)(run))
  }

  /** Fixed source roles; IDs and generation pins come back from the real writes. Never read them from an Archive page. */
  final class Corpus(val backend: Backend) {
    private val byRole = scala.collection.mutable.LinkedHashMap.empty[String,Plant]
    private val pins = scala.collection.mutable.Map.empty[UUID,Vector[ContentView]]
    private val jobs = scala.collection.mutable.Map.empty[(UUID,Int,String),UUID]
    def jobIdentity(id: UUID,revision: Int,profile: String): Option[UUID] = jobs.get((id,revision,profile))
    private def rememberJob(id: UUID,revision: Int,profile: String,job: UUID): Unit = {
      val key = (id,revision,profile)
      Check(jobs.get(key).forall(_==job),"test",s"fixture ingest and claim disagree on job identity for $key")
      jobs(key) = job
    }
    def publications(id: UUID): Vector[ContentView] = pins.getOrElse(id,Vector.empty)
    def plant(role: String): Plant = byRole(role)
    def all: List[Plant] = byRole.values.toList
    def roles: Map[UUID,String] = all.map(p => p.id -> p.role).toMap

    def head(role: String,title: String,project: Option[String]=Some("lab"),texts: List[String]=Nil,owner: String="a",
        branch: String="main",tags: List[String]=Nil,time: Option[String]=Some(epoch)): Plant = {
      val base = Fixtures.snapshot()
      val request = snapshot(base.copy(metadata=base.metadata.copy(title=title,project=project,gitBranch=Some(branch),
        tags=tags,startedAt=time,endedAt=None)),texts,time)
      Check(!byRole.contains(role),"test",s"duplicate fixture role $role")
      val receipt = backend.archive.ingest(owner,request)
      Check(receipt.revision==1,"test",s"first fixture ingest did not create revision one: $role")
      rememberJob(receipt.sessionId,receipt.revision,backend.config.profile,receipt.jobId)
      val p = Plant(role,owner,request,receipt.sessionId,ContentView(1,None),None)
      byRole(role) = p
      p
    }

    /** One source span per planted piece. The publication helper validates the coverage of both pieces and Context. */
    def publish(role: String,title: String,notes: List[Note],project: String="lab",owner: String="a",tags: List[String]=Nil,
        time: Option[String]=Some(epoch),context: List[String]=Nil): Plant = {
      val p = head(role,title,Some(project),notes.map(_.text)++context,owner,tags=tags,time=time)
      finish(backend,p,notes)
    }

    def advance(role: String,texts: List[String]): Plant = {
      val p = plant(role)
      val request = snapshot(p.request.copy(requestId=UUID.randomUUID(),expectedRevision=p.head.revision),texts,p.request.metadata.startedAt)
      val receipt = backend.archive.ingest(p.owner,request)
      Check(receipt.sessionId==p.id,"test","advance replaced fixture source")
      Check(receipt.revision==p.head.revision+1,"test",s"fixture advance did not create the next revision: $role")
      rememberJob(receipt.sessionId,receipt.revision,backend.config.profile,receipt.jobId)
      val newer = p.copy(request=request,head=ContentView(p.head.revision+1,None))
      byRole(role) = newer
      newer
    }

    def claim(store: Backend,owner: String): Option[Claim] =
      store.archive.claim(Set(store.config.profile),ClaimScope.Owner(owner),claimLeaseSeconds)
        .map { taken =>
          rememberJob(taken.sessionId,taken.revision,taken.profile,taken.jobId)
          taken
        }
    def finish(store: Backend,p: Plant,notes: List[Note]): Plant = {
      val taken = claim(store,p.owner).getOrElse(throw DomainError("test",s"no claim for ${p.role}"))
      publishClaim(store,taken,p,notes)
    }

    def publishClaim(store: Backend,taken: Claim,p: Plant,notes: List[Note]): Plant = {
      Check(taken.sessionId==p.id && taken.revision==p.head.revision,"test",s"wrong claim for ${p.role}")
      val chunks = taken.messages.decoded.take(notes.size).zip(notes).map { (message,note) =>
        val pieces = Fragments.split(List(message))
        Check(pieces.size==1 && message.text==note.text,"test",s"fixture piece does not cover its planted message: ${p.role}")
        IndexedChunk(pieces.head.copy(sessionId=p.id,tags=note.tags,summary=note.summary),note.vector)
      }
      Check(chunks.size==notes.size && store.archive.publish(taken,chunks),"test",s"fixture publication failed: ${p.role}")
      val view = store.archive.session(p.owner,p.id).view
      Check(view.revision==p.head.revision && view.generationId.nonEmpty,"test",s"no serving pin after publication: ${p.role}")
      pins(p.id) = publications(p.id) :+ view
      val published = p.copy(published=Some(view))
      byRole(p.role) = published
      published
    }

    def share(owner: String,reader: String): Unit = {
      val group = UUID.randomUUID(); val invitation = UUID.randomUUID()
      backend.mutations.mutate(owner) { unit => unit.created(group,"Archive fixture"); unit.invited(invitation,group,reader) }
      backend.mutations.mutate(reader) { unit =>
        Check(unit.invitation(invitation).contains(group),"test","fixture invitation not found")
        unit.accepted(invitation,group)
      }
    }

    def consent(owner: String,on: Boolean): Unit = backend.accounts.write { unit =>
      unit.accounts.indexing(IndexingService.Chronicle,backend.config.indexingPolicy)
        .setChoice(owner,if(on) IndexingChoice.Enable else IndexingChoice.Disable)
      ()
    }

    def purge(p: Plant): Unit =
      Check(backend.mutations.mutate(p.owner)(_.purge(p.id)),"test",s"fixture purge failed: ${p.role}")

    private def snapshot(base: IngestRequest,texts: List[String],time: Option[String]): IngestRequest = {
      val messages = texts.zipWithIndex.map((text,i) => Message(s"m$i",None,"user",text,time,i+1))
      val raw = ("{\"id\":\"header\",\"type\":\"session\"}" :: messages.map(Wire.encode(Message.codecJson,_).noSpaces)).mkString("","\n","\n")
      val digest = Wire.hash(raw)
      base.copy(messages=messages,files=List(RawFile("session.jsonl",digest,raw)),digest=digest)
    }
  }
}

package storage.memory {
  private[chronicle] final class RehearsalMemoryArchive(config: Config,clock: StoreClock,observer: ManifestArchiveBaselineTraffic)
      extends MemoryArchive(config,IndexProfileCatalog.current(config),clock,MemoryVectorForm.Text) {
    override protected def reading(reader: String): MemoryReading = {
      val snapshot = super.reading(reader)
      observer.presented(snapshot)
      snapshot
    }
    override private[memory] def archiveDoorRows(reader: String,ids: Option[Set[String]]): Iterator[ManifestArchiveFields.Entry] = {
      observer.fieldStatement()
      super.archiveDoorRows(reader,ids).map { entry =>
        observer.fieldHead(entry.row.head.metadata)
        new ManifestArchiveFields.Entry(entry.row,entry.indexing,() => {
          val tags = entry.tagged.tags
          observer.fieldTags(tags)
          tags
        })
      }
    }
  }
}
