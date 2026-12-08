package chronicle.storage.mongodb

import chronicle.{ActivityClaimOrderView, ActivityIndex, ActivityTestData, ArchiveDeclaration, CollectorProgressStore, Fixtures, IndexProfileCatalog, IndexingStage, MessageChain, Wire}
import chronicle.api.{CollectorProgressUpdate, Completion, IngestRequest, JobInfo}
import java.time.{Clock, Instant, ZoneOffset}
import java.util.UUID
import ponygirls.mongodb.WriteUnit

/** What the cases of Activity and of the collectors ask of this store (`ContractStore`, `ActivityHooks`): the two
  * ports over the store, and Activity as another deployment on the store has it. The ports are the storage's
  * ([[ActivityPorts]]). */
trait MongoActivityHooks {
  protected def storage: MongoStorage
  /** A storage over a store of its own on the case's database, as a process of `executed`'s profiles has one. */
  protected def deployment(executed: IndexProfileCatalog): MongoStorage
  def collectors: CollectorProgressStore = storage.collectors
  def activity(view: ActivityClaimOrderView, clock: Clock): ActivityIndex = storage.activity(view, clock)
  /** Another deployment on the store: a storage of another catalog over the same database, which no start of its
    * own prepared. */
  def activityOf(executed: IndexProfileCatalog)(run: ((ActivityClaimOrderView, Clock) => ActivityIndex) => Unit): Unit = {
    val other = deployment(executed)
    run((view, clock) => other.activity(view, clock))
  }
}

/** Documents that no port writes, for the seeds of the suites that read what Activity reads: each written through
  * the writer of the concern that keeps it, in a unit of the caller's, which bounds how many it plants in one. */
object MongoPlanting {
  /** A revision of `source` that holds no content, described as `described` describes it (its metadata, its source
    * identity, its completion and whether it is redacted): an epoch of its own, no message and no raw file. `last`:
    * the latest time of its messages, as an ingest would have found it. */
  def revision(unit: WriteUnit, source: UUID, revision: Int, described: IngestRequest, last: Option[Instant]): Unit = {
    val request = described.copy(messages = Nil, files = Nil)
    Revisions.insert(unit, StoredRevision(source, revision, UUID.randomUUID(), revision, 0, Nil, MessageChain.initial.toVector, extendable = false, last.map(_.toString),
      Revisions.described(request), Revisions.envelope(request)))
  }
  /** A source of `owner` whose head is `head`, a revision that `described` describes; removed where `tombstone`.
    * `published`: the revision of its published generation, a generation and a lineage of the planting's own. */
  def source(unit: WriteUnit, id: UUID, owner: String, head: Int, described: IngestRequest, tombstone: Boolean, published: Option[Int]): Unit =
    Sources.insert(unit, StoredSource(id, owner, Wire.hash(s"planted $id"), head, tombstone, described.source.producerSessionId, described.source.subagentId,
      published.map(revision => PublishedGeneration(UUID.randomUUID(), revision, UUID.randomUUID(), 1))))
  /** A job of the source `source` of `owner` as a list of jobs shows it, of `profile`, with `until` as the end of its
    * lease or of its hold: under its first fence, in a run of its own, in the indexing epoch `indexingEpoch`, without
    * a class or a time since which it waits, as an older release would have queued it. */
  def job(unit: WriteUnit, owner: String, shown: JobInfo, profile: String, until: Option[Instant], indexingEpoch: Long): Unit = JobDocs.put(unit, StoredJob(shown.id, shown.sessionId, owner,
    shown.revision, profile, shown.state, 1L, UUID.randomUUID(), shown.attempts, until, shown.error,
    shown.failureStage.map(stage => IndexingStage.values.find(_.toString == stage.toString).getOrElse(throw new IllegalArgumentException(s"no stage of a job is $stage"))),
    shown.completedWindows, shown.totalWindows, indexingEpoch, 0L, None, None, 0, 0L))
  /** A collector's report as the store keeps it, whatever the owner and however many collectors the owner has. */
  def report(unit: WriteUnit, owner: String, report: CollectorProgressUpdate, received: Instant): Unit = Collectors.put(unit, owner, report, received)
}

/** The adapter's entry of Activity (`StoreAdapter.activity`): an index over a store that holds what a seed plants,
  * observed at the seed's instant. The store is started with the suites' configuration, the seed's disabled users are
  * disabled, and then the seed is planted ([[MongoPlanting]]): for every head a source, removed where the seed says
  * so, with a revision for each revision up to its head, described as the seed describes it and without content; the
  * seed's jobs as their documents keep them; the seed's reports. */
trait MongoActivitySeed {
  def activity(seed: ActivityTestData.Seed)(run: ActivityIndex => Unit): Unit = MongoFixture { fixture =>
    val config = Fixtures.config()
    val storage = fixture.storage(config)
    storage.start(ArchiveDeclaration.of(config, IndexProfileCatalog.current(config)), _ => ())
    seed.disabled.foreach(user => storage.writing(Users.enable(_, user, false)))
    def described(head: ActivityTestData.Head, revision: Int): IngestRequest =
      Fixtures.snapshot().copy(source = ActivityTestData.source(head, revision), metadata = ActivityTestData.metadata(head, revision), completion = Completion.Quiescent, redacted = false)
    seed.heads.grouped(MongoActivitySeed.HeadsAUnit).foreach(heads => storage.writing { unit =>
      heads.foreach { head =>
        (1 to head.revision).foreach(revision => MongoPlanting.revision(unit, head.id, revision, described(head, revision), None))
        MongoPlanting.source(unit, head.id, head.owner, head.revision, described(head, head.revision), head.tombstone, None)
      }
    })
    seed.jobs.grouped(MongoActivitySeed.JobsAUnit).foreach(jobs => storage.writing { unit =>
      jobs.foreach(job => seed.heads.find(_.id == job.info.sessionId).foreach(head => MongoPlanting.job(unit, head.owner, job.info, job.profile, job.lease, 0L)))
    })
    storage.writing(unit => seed.reports.foreach(report => MongoPlanting.report(unit, report.owner, report.value, report.received)))
    run(storage.activity(ActivityClaimOrderView.of(config), Clock.fixed(seed.observedAt, ZoneOffset.UTC)))
  }
}
object MongoActivitySeed {
  /** How many of a seed's heads and jobs one unit plants: a head is a source and a few revisions, a job one document
    * with the entries of its collection's indexes, so a unit stays far below the bounds of a unit. */
  private val HeadsAUnit = 100
  private val JobsAUnit = 200
}
