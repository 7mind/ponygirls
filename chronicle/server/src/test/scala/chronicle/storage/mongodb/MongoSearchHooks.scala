package chronicle.storage.mongodb

import chronicle.{ActivityClaimOrderView, ArchiveDeclaration, ExpressionHintIndex, Fixtures, HintFixture, HintTestData, IndexProfileCatalog, OwnerTarget, SearchRows, StorePart}
import chronicle.api.{CollectorCounters, CollectorPhase, CollectorProgressUpdate, Completion, IngestRequest, JobInfo, JobState}
import java.time.{Clock, Instant, ZoneOffset}
import java.util.UUID
import ponygirls.mongodb.{Doc, WriteUnit}

/** What the cases of the search index read of this store beside its port (`ContractStore`): what the store keeps to
  * answer searches from. */
trait MongoSearchHooks {
  protected def storage: MongoStorage
  /** `entries`: the documents of the search entries, one for each piece that the unit of a part made searchable and
    * that no retirement has removed since, whatever generation wrote it. `tags`: the documents of the lineages' tag
    * counts, one for each tag that a piece of a lineage's latest version carries. Two statements of one state, each
    * a count of a whole collection. */
  def searchRows: SearchRows = storage.reading(unit => SearchRows(Math.toIntExact(SearchDocs.words.in(unit).count(Doc(), None)), Math.toIntExact(TagCounts.counts.collection.in(unit).count(Doc(), None))))
}
object MongoSearchHooks {
  /** The parts of the archive that this concern has built (`MongoAdapter.parts`): the search index. */
  val parts: Set[StorePart] = Set(StorePart.Search)
}

/** The adapter's entry of the expression hints (`StoreAdapter.hints`): an index of hints over a store that holds what
  * a seed plants, with the changes its cases make afterwards. The store is started with the suites' configuration and
  * then planted, each document through the writer of the concern that keeps it ([[MongoPlanting]],
  * [[MongoSearchCorpus]]): the seed's users (those that the configuration does not declare too), each with the seed's
  * target profile, the disabled ones disabled; for each head a source at its latest revision, removed where the seed
  * says so, with every revision's description and time; for a head with published tags that was not removed, a
  * published generation of its first revision without a piece, as its switch leaves it: the generation's own
  * document, the source's name of it, and the scope document with the published tags beside those of the first
  * revision that are not among them; the seed's jobs, failed with their reasons; the collectors' reports. Not
  * planted: what is shared (the account plane, which is not built on MongoDB). The index observes at the seed's
  * instant. */
trait MongoHintSeed {
  def hints(seed: HintTestData.Seed)(run: HintFixture => Unit): Unit = MongoFixture { fixture =>
    val config = Fixtures.config()
    val storage = fixture.storage(config)
    storage.start(ArchiveDeclaration.of(config, IndexProfileCatalog.current(config)), _ => ())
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
        val first = head.revisions.minBy(_.number)
        MongoPlanting.source(unit, head.id, head.owner, head.current.number, described(head.current), head.tombstone, None)
        if (head.publishedTags.nonEmpty && !head.tombstone) {
          MongoSearchCorpus.switched(unit, head.owner, head.id, UUID.randomUUID(), first.number, HintTestData.target, described(first), None, 0, head.publishedTags)
          ()
        }
      }
      seed.jobs.foreach(job => seed.heads.find(_.id == job.session).foreach(head =>
        MongoPlanting.job(unit, head.owner, JobInfo(job.id, job.session, job.revision, JobState.Failed, 1, Some(job.reason), 0, None, None), job.profile, None, 0L)))
      seed.reports.foreach(report => reported(unit, report.owner, report.collector, report.received))
    }
    seed.disabled.foreach(user => storage.writing(Users.enable(_, user, false)))
    seed.shared.foreach((reader, owner) => MongoAccountHooks.sharing(storage, owner, reader, enabled = true))
    var heads = seed.heads.map(head => head.id -> head).toMap
    run(new HintFixture {
      val index: ExpressionHintIndex = storage.hints(ActivityClaimOrderView.of(config), Clock.fixed(HintTestData.now, ZoneOffset.UTC))
      def ingest(owner: String, request: IngestRequest): chronicle.api.IngestReceipt = storage.ingest(owner, request)
      def sharing(reader: String, owner: String, enabled: Boolean): Unit = MongoAccountHooks.sharing(storage, owner, reader, enabled)
      def enabled(user: String, value: Boolean): Unit = storage.writing(Users.enable(_, user, value))
      def purge(id: UUID): Unit = MongoAccountHooks.purge(storage, id)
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
