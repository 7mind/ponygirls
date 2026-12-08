package chronicle.storage.mongodb

import chronicle.{ActivityClaimOrderView, ArchiveDeclaration, ExpressionHintIndex, Fixtures, HintFixture, HintTestData, IndexProfileCatalog, OwnerTarget, SearchRows, StorePart, Wire}
import chronicle.api.{CollectorCounters, CollectorPhase, CollectorProgressUpdate, Completion, IngestRequest, JobInfo, JobState}
import java.time.{Clock, Instant, ZoneOffset}
import java.util.UUID
import ponygirls.mongodb.WriteUnit

/** What the cases of the search index read of this store beside its port (`ContractStore`): what the store keeps to
  * answer searches from, in rows of its own. Unit C5 builds it in this file. */
trait MongoSearchHooks {
  protected def storage: MongoStorage
  private def later(what: String): Nothing = throw new NotBuilt(what, Some("C5"))
  def searchRows: SearchRows = later("ContractStore.searchRows")
}
object MongoSearchHooks {
  /** The parts of the archive that this concern has built (`MongoAdapter.parts`): none yet. Unit C5 states here
    * `StorePart.Search`. */
  val parts: Set[StorePart] = Set.empty
}

/** The adapter's entry of the expression hints (`StoreAdapter.hints`): an index of hints over a store that holds what
  * a seed plants, with the changes its cases make afterwards. The store is started with the suites' configuration and
  * then planted, each document through the writer of the concern that keeps it ([[MongoPlanting]]): the seed's users
  * (those that the configuration does not declare too), each with the seed's target profile, the disabled ones
  * disabled; for each head a source at its latest revision, removed where the seed says so, with every revision's
  * description and time; for a head with published tags that was not removed, a published generation of its first
  * revision without a piece, as a switch leaves it for a search: the source names it and its scope document holds the
  * published tags beside the first revision's own; the seed's jobs, failed with their reasons; the collectors'
  * reports. Not planted: what is shared (the account plane, which is not built on MongoDB). The index observes at the
  * seed's instant. */
trait MongoHintSeed {
  def hints(seed: HintTestData.Seed)(run: HintFixture => Unit): Unit = MongoFixture { fixture =>
    val config = Fixtures.config()
    val storage = fixture.storage(config)
    storage.start(ArchiveDeclaration.of(config, IndexProfileCatalog.current(config)), _ => ())
    MongoSearchCorpus.laid(storage)
    def described(of: HintTestData.Revision): IngestRequest = Fixtures.snapshot().copy(source = of.source, metadata = of.metadata, completion = Completion.Quiescent, redacted = false)
    def revision(unit: WriteUnit, head: UUID, of: HintTestData.Revision): Unit = MongoPlanting.revision(unit, head, of.number, described(of), Some(Instant.parse(of.time)))
    def reported(unit: WriteUnit, owner: String, collector: String, received: Instant): Unit = MongoPlanting.report(unit, owner,
      CollectorProgressUpdate(collector, 1L, UUID.randomUUID(), CollectorPhase.Uploading, received.toString, CollectorCounters(0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0L), 0L, 0L, None, None), received)
    storage.writing { unit =>
      val known = Users.all(unit).map(_.id).toSet
      seed.users.filterNot(known).foreach(user => Users.put(unit, None, StoredUser(user, user, true, false, "seeded")))
      seed.users.foreach(user => Targets.put(unit, user, OwnerTarget(HintTestData.target, 0L)))
      seed.heads.foreach { head =>
        head.revisions.foreach(revision(unit, head.id, _))
        val (first, current) = (head.revisions.minBy(_.number), head.current)
        val published = Option.when(head.publishedTags.nonEmpty) { val generation = UUID.randomUUID(); PublishedGeneration(generation, first.number, generation, 0) }
        Sources.insert(unit, StoredSource(head.id, head.owner, Wire.hash(s"planted ${head.id}"), current.number, head.tombstone, current.source.producerSessionId, current.source.subagentId, published))
        published.filterNot(_ => head.tombstone).foreach(of => SearchReads.published.in(unit).insert(
          MongoSearchCorpus.scope(head.owner, head.id, of.generation, of.revision, HintTestData.target, described(first), Nil, head.publishedTags, current = true, retired = false)))
      }
      seed.jobs.foreach(job => seed.heads.find(_.id == job.session).foreach(head =>
        MongoPlanting.job(unit, head.owner, JobInfo(job.id, job.session, job.revision, JobState.Failed, 1, Some(job.reason), 0, None, None), job.profile, None, 0L)))
      seed.reports.foreach(report => reported(unit, report.owner, report.collector, report.received))
    }
    seed.disabled.foreach(user => storage.writing(Users.enable(_, user, false)))
    var heads = seed.heads.map(head => head.id -> head).toMap
    run(new HintFixture {
      val index: ExpressionHintIndex = storage.hints(ActivityClaimOrderView.of(config), Clock.fixed(HintTestData.now, ZoneOffset.UTC))
      def sharing(reader: String, owner: String, enabled: Boolean): Unit = throw new NotBuilt("groups and their members", None)
      def enabled(user: String, value: Boolean): Unit = storage.writing(Users.enable(_, user, value))
      def purge(id: UUID): Unit = throw new NotBuilt("OwnerMutations.purge", None)
      def append(id: UUID, project: String): Unit = {
        val head = heads(id)
        val next = head.current.copy(number = head.current.number + 1, metadata = head.current.metadata.copy(project = Some(project)))
        heads = heads.updated(id, head.copy(revisions = head.revisions :+ next))
        storage.writing { unit => revision(unit, id, next); Sources.advance(unit, id, next.number) }
      }
      def report(owner: String, collector: String): Unit = storage.writing(reported(_, owner, collector, HintTestData.now))
      def target(owner: String, profile: String): Unit = storage.writing(Targets.put(_, owner, OwnerTarget(profile, 1L)))
    })
  }
}
