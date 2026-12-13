package chronicle

import chronicle.api.*
import chronicle.storage.memory.MemoryStorage
import java.time.{Clock,Instant,ZoneId,ZoneOffset}
import java.util.UUID

/** Seed only stored rows; all index reads run through MemoryStorage. */
private object MemoryActivitySeeds {
  private def storage(config: Config,clock: Clock): (DummyArchive,MemoryStorage) = {
    val catalog=IndexProfileCatalog.current(config)
    val archive=new DummyArchive(config,catalog,clock,SpaceForm.registered(config))
    val store=new MemoryStorage(archive,config,catalog,clock,UploadPolicy.production,RawStream.Policy.production.epochWindowBytes,new JobBudget(JobLimits.production,clock))
    (archive,store)
  }
  def activity(seed: ActivityTestData.Seed)(run: ActivityIndex => Unit): Unit = {
    val (archive,store)=storage(Fixtures.config(),Clock.fixed(seed.observedAt,ZoneOffset.UTC))
    val empty=Fixtures.snapshot().copy(messages=Nil,files=Nil)
    seed.heads.foreach { head =>
      val rows=(1 to head.revision).map { revision =>
        revision -> empty.copy(source=ActivityTestData.source(head,revision),metadata=ActivityTestData.metadata(head,revision))
      }.toList
      archive.plantHead(head.id,head.owner,rows,head.tombstone)
    }
    val owners=seed.heads.map(head => head.id -> head.owner).toMap
    seed.jobs.foreach(job => archive.plantJob(job.info,owners(job.info.sessionId),job.profile,job.lease))
    seed.reports.foreach(report => store.collectors.update(report.owner,report.value,report.received))
    seed.disabled.foreach(archive.setEnabled(_,false))
    run(store.activity)
  }
  def hints(seed: HintTestData.Seed)(run: HintFixture => Unit): Unit = {
    val base=Fixtures.config()
    val config=base.copy(users=seed.users.zipWithIndex.map { case (id,n) => UserConfig(id,s"hint-login-$n",base.users.head.passwordHashFile,true,false) })
    val (archive,store)=storage(config,Clock.fixed(HintTestData.now,ZoneOffset.UTC))
    val request=Fixtures.snapshot()
    seed.users.foreach(archive.retainTarget(_,HintTestData.target))
    seed.heads.foreach { head =>
      val revisions=head.revisions.map { row =>
        row.number -> request.copy(source=row.source,metadata=row.metadata,messages=List(request.messages.head.copy(timestamp=Some(row.time))),files=Nil)
      }
      archive.plantHead(head.id,head.owner,revisions,head.tombstone)
      if(!head.tombstone && head.publishedTags.nonEmpty) archive.plantPublishedTags(head.id,revisions.map(_._1).min,HintTestData.target,head.publishedTags)
    }
    val owners=seed.heads.map(head => head.id -> head.owner).toMap
    seed.jobs.foreach { job =>
      val info=JobInfo(job.id,job.session,job.revision,JobState.Failed,1,Some(job.reason),0,None,None)
      archive.plantJob(info,owners(job.session),job.profile,None)
    }
    def put(owner: String,collector: String,at: java.time.Instant): Unit = {
      val sequence=store.collectors.status(owner).find(_._1.collectorId==collector).fold(1L)(_._1.sequence+1)
      val report=CollectorProgressUpdate(collector,sequence,UUID.randomUUID(),CollectorPhase.Idle,at.toString,
        CollectorCounters(0,0,0,0,0,0,0,0,0,0,0,0,0L),0L,0L,None,None)
      store.collectors.update(owner,report,at)
      ()
    }
    seed.reports.foreach(report => put(report.owner,report.collector,report.received))
    seed.disabled.foreach(archive.setEnabled(_,false))
    seed.shared.foreach((reader,owner) => archive.share(owner,reader))
    run(new HintFixture {
      val index: ExpressionHintIndex = store.hints
      def ingest(owner: String,request: IngestRequest): IngestReceipt = store.archive.ingest(owner,request)
      def sharing(reader: String,owner: String,enabled: Boolean): Unit = if(enabled) archive.share(owner,reader) else archive.revokeSharing(owner,reader)
      def enabled(user: String,value: Boolean): Unit = archive.setEnabled(user,value)
      def purge(id: UUID): Unit = archive.purge(id)
      def append(id: UUID,project: String): Unit = archive.appendDescription(id,project)
      def report(owner: String,collector: String): Unit = put(owner,collector,HintTestData.now)
      def target(owner: String,profile: String): Unit = archive.retainTarget(owner,profile)
    })
  }
}

/** A clock that can reenter a port once; recursive calls just return the fixed time. */
private final class ReenteringArchiveClock(at: Instant) extends Clock {
  private var callback=Option.empty[() => Unit]
  def once(run: => Unit): Unit = { callback=Some(() => run) }
  def getZone: ZoneId = ZoneOffset.UTC
  override def withZone(zone: ZoneId): Clock = Clock.fixed(at,zone)
  def instant(): Instant = {
    val next=callback; callback=None
    next.foreach(_())
    at
  }
  def startedStore(): MemoryStorage = {
    val config=Fixtures.config(); val catalog=IndexProfileCatalog.current(config)
    val store=new MemoryStorage(config,catalog,this,UploadPolicy.production,RawStream.Policy.production.epochWindowBytes,new JobBudget(JobLimits.production,this))
    store.lifecycle.start(ArchiveDeclaration.of(config,catalog),_ => ())
    store
  }
}
