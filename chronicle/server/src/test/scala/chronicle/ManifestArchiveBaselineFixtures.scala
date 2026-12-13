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

  /** A separate plant: no ordinary piece install for the publication the replay must restore. */
  object HeldArchiveReplay extends munit.Assertions {
    import storage.memory.{ManifestArchiveJoined,MemoryHeldRestoreSwitch,MemoryPublications,MemorySearchVerify}
    import PiecesPreparationContract.{Fixture,Owner,claim,request,rows}
    import scala.concurrent.duration.*
    final case class Piece(id: UUID,message: String,tie: Option[Int])
    final case class Earlier(id: UUID,source: SourceIdentity,published: ContentView,pieces: List[Piece],oldWord: String)
    val direction=List(3d,4d,0d)
    private val clock=ManifestSearchAdapter.clock
    private val settings=SearchDoor.SharedIndex(ArchiveSearchPolicy.statementDeadlineMillis.millis,SearchDoor.Scan.Exact)

    def plant(f: Fixture,a: Config): Earlier = f.archive match {
      case pg: PostgresArchive =>
        val first=request(2,None,0)
        val id=f.archive.ingest(Owner,first).sessionId
        val c=claim(f,a)
        assert(f.withoutPreparation(f.archive.publishProblems(c,rows(c,2,direction))))
        val view=f.archive.session(Owner,id).view; val generation=view.generationId.get
        val ids=f.archive.readSession(Owner,id,Some(view)).chunks.map(_.id)
        assertEquals(ids.size,2)
        pg.db.transaction { conn =>
          assertEquals(Sql.exec(conn,"UPDATE ch_search_chunks SET ordinal=NULL WHERE id=? AND generation=? AND ordinal=0",ids.head,generation),1)
          assertEquals(Sql.exec(conn,"UPDATE ch_search_chunks SET ordinal=37 WHERE id=? AND generation=? AND ordinal=1",ids(1),generation),1)
        }
        Earlier(id,first.source,view,List(Piece(ids.head,"n0",None),Piece(ids(1),"n1",Some(37))),PiecesPreparationContract.Marker)
      case _: MemoryArchive =>
        val line=new PiecesCarryFixture.Line(f,a,direction,Vector(4,6),true)
        val root=line.next(1); assert(f.withoutPreparation(f.archive.publishProblems(root,line.root(root,4,Vector(0,3)))))
        val parent=f.archive.readSession(Owner,line.session,Some(line.view)).chunks.map(_.id)
        val child=line.next(2); assert(f.withoutPreparation(f.archive.publishProblems(child,line.child(child,6,Vector.empty,Vector.empty))))
        val view=line.view
        val chunks=f.archive.readSession(Owner,line.session,Some(view)).chunks
        assertEquals(chunks.size,6)
        assertEquals(chunks.head.id,parent.head)
        assert(chunks.exists(chunk=> !parent.contains(chunk.id)))
        val pieces=chunks.zipWithIndex.map((chunk,i)=>Piece(chunk.id,chunk.spans.head.messageId,Some(i)))
        Earlier(line.session,child.snapshot.source,view,pieces,"\"dense finding 0\"")
    }

    def ordinary(f: Fixture,active: SessionArchive,a: Config): UUID = {
      val who="b"; val group=UUID.randomUUID(); val invitation=UUID.randomUUID()
      f.verifyOwners.mutate(who) { u => u.created(group,"rollback control"); u.invited(invitation,group,Owner) }
      f.verifyOwners.mutate(Owner)(_.accepted(invitation,group))
      val control=request(1,None,0)
      // No start time: on the legacy in-memory Table every semantic window member scores alike and equal times fall to the
      // random session id, so the control is given none and sorts after the restored session on every reader.
      val id=active.ingest(who,control.copy(metadata=control.metadata.copy(title="Z ordinary",startedAt=None))).sessionId
      val c=active.claim(Set(a.profile),ClaimScope.Owner(who),300).get
      assertEquals(c.sessionId,id)
      assert(active.publishProblems(c,rows(c,2,List(1d,0d,0d))))
      id
    }

    def lane(active: SessionArchive): HeldRestoreSwitch.Lane = active match {
      case pg: PostgresArchive => new PostgresHeldRestoreSwitch(pg.db)
      case mem: MemoryArchive => new MemoryHeldRestoreSwitch(mem)
    }
    def prepare(l: HeldRestoreSwitch.Lane,id: UUID): HeldRestorePreparation.Outcome.Prepared = {
      import HeldRestorePreparation.Outcome
      val writer=new HeldRestoreWriter(l.preparation)
      var out=writer.open(id); var steps=0
      while(out.isInstanceOf[Outcome.More] && steps<100) {
        out=writer.advance(out.asInstanceOf[Outcome.More].cursor,8); steps+=1
      }
      out match { case p: Outcome.Prepared => p; case other => fail(s"held writer did not prepare: $other") }
    }
    def verifier(active: SessionArchive): HeldSearchVerify.Lane = active match {
      case pg: PostgresArchive => PostgresSearchVerify.held(pg.db)
      case mem: MemoryArchive => new MemorySearchVerify(mem).heldLane
    }
    def legacyIndex(active: SessionArchive,c: Config): ArchiveIndex = active match {
      case pg: PostgresArchive => new PostgresArchiveIndex(pg.db,new PostgresArchive(pg.db,c),c)
      case mem: MemoryArchive => mem // The request adapter is reopened, not the owning in-memory state.
    }
    def joined(active: SessionArchive,c: Config): ManifestArchiveInterfaces.Joined = active match {
      case pg: PostgresArchive => ManifestArchiveRanks.postgres(pg,c.indexingPolicy,settings,clock)
      case mem: MemoryArchive => new ManifestArchiveJoined(mem.publicationSearchUnits,clock,()=>System.nanoTime(),ManifestArchiveRanks.rank,settings.within)
    }
    def legacyState(active: SessionArchive,p: Earlier): Any = active match {
      case pg: PostgresArchive => pg.db.transaction { conn =>
        val generation=p.published.generationId.get
        val chunks=Sql.rows(conn,"SELECT to_jsonb(ch)::text FROM ch_chunks ch WHERE generation=? ORDER BY ordinal,id",generation)(_.getString(1))
        val postings=Sql.rows(conn,"SELECT to_jsonb(s)::text FROM ch_search_chunks s WHERE session_id=? ORDER BY id",p.id)(_.getString(1))
        val counts=Sql.rows(conn,"SELECT tag,pieces FROM ch_lineage_tags WHERE lineage=? ORDER BY tag",generation)(r=>(r.getString(1),r.getLong(2)))
        (chunks,postings,counts)
      }
      case mem: MemoryArchive => mem.locked {
        val stored=classOf[MemoryArchive].getDeclaredMethod("generations").invoke(mem).asInstanceOf[scala.collection.mutable.Map[UUID,Product]]
        val publications=classOf[MemoryArchive].getDeclaredMethod("publications").invoke(mem).asInstanceOf[MemoryPublications]
        val entries=p.pieces.map(x=>publications.entries(x.id))
        val generations=(p.published.generationId.toList++entries.map(_.origin)).distinct
        (generations.map(stored),entries,generations.map(publications.generatedTags))
      }
    }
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
