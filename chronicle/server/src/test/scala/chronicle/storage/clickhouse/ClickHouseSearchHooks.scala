package chronicle.storage.clickhouse

import chronicle.*
import chronicle.api.*
import java.time.{Clock, Instant}
import java.util.UUID

trait ClickHouseSearchHooks { self: ClickHouseStore =>
  def search: SearchIndex = storage
  /** `tags`: the rows of the lineages' tag counts, one for each distinct tag of a lineage. `entries`: this store
    * keeps no search entry beside a piece (a publication has no last phase): the pieces that the published
    * generations hold, the sum of the runs of the scope rows. A case that asserts entries of what is not published
    * is a case of the stores that have the phase. */
  def searchRows: SearchRows = storage.reading { view =>
    val published = Users.rest(view, PubRow.kind, view.range(PubRow.kind.page()(None, Users.PageRows))).map(PubRow.value)
    SearchRows(Math.toIntExact(published.iterator.flatMap(_.runs).map(run => run.hi - run.lo).sum), Users.rest(view, ChronicleKinds.LTag, view.range(ChronicleKinds.LTag.page()(None, Users.PageRows))).size)
  }
}

trait ClickHouseHintSeed { self: StoreAdapter =>
  /** The hints of an expression over a store that holds what `seed` plants of what this storage has: its heads with
    * every revision's description and time (a tombstoned one is not listed under its owner), its jobs with their
    * reasons, its collectors' reports, every user of the seed with the seed's target profile, the disabled ones disabled; and
    * for a head with published tags a published generation of its first revision with the rows a switch writes for
    * search (slice A4b-1). Sharing changes use the same membership rows and epochs as the account hooks.
    * The index observes at the seed's instant. */
  def hints(seed: HintTestData.Seed)(run: HintFixture => Unit): Unit = ClickHouseFixture { fixture =>
    val config = Fixtures.config()
    val catalog = IndexProfileCatalog.current(config)
    val storage = fixture.storage(fixture.engine(), config, fixture.limits)
    storage.start(ArchiveDeclaration.of(config, catalog), _ => ())
    val clock = Clock.fixed(HintTestData.now, java.time.ZoneOffset.UTC)
    def revision(view: ponygirls.clickhouse.WriteView, head: UUID, epoch: UUID, of: HintTestData.Revision): Unit = {
      val request = Fixtures.snapshot().copy(source = of.source, metadata = of.metadata, completion = Completion.Quiescent, redacted = false, messages = Nil, files = Nil)
      view.put(RevRow.row(StoredRevision(head, of.number, UUID.randomUUID(), epoch, 0, 0, 0, 0L, 0L, Nil, "0" * 64, None, Some(of.time), RevRow.described(request), chronicle.Wire.parse(EpochWriter.envelope(request)))))
    }
    def reported(view: ponygirls.clickhouse.WriteView, owner: String, collector: String, received: Instant): Unit = view.put(CollectorRow.row(StoredReport(owner,
      CollectorProgressUpdate(collector, 1L, UUID.randomUUID(), CollectorPhase.Uploading, received.toString, CollectorCounters(0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0L), 0L, 0L, None, None), received)))
    val epochs = seed.heads.map(head => head.id -> UUID.randomUUID()).toMap
    // What each head with published tags has published: a generation of its first revision, version 0 of a lineage of its own.
    val planted = seed.heads.filter(_.publishedTags.nonEmpty).map { head => val generation = UUID.randomUUID(); head.id -> PublishedGeneration(generation, 1, generation, 0) }.toMap
    storage.writing { view =>
      // The seed's users that the configuration does not declare are users of the store all the same, enabled.
      val known = Users.all(view).map(_.id).toSet
      seed.users.filterNot(known).foreach(user => Users.put(view, None, StoredUser(user, user, true, false, "seeded")))
      seed.users.foreach(user => view.put(TargetRow.row(user -> OwnerTarget(HintTestData.target, 0L))))
      seed.heads.foreach { head =>
        head.revisions.foreach(revision(view, head.id, epochs(head.id), _))
        view.put(SrcRow.row(StoredSource(head.id, head.owner, s"seed-${head.id}", head.current.number, epochs(head.id), planted.get(head.id), head.tombstone)))
        if (!head.tombstone) view.put(SrcByRow.row(HeadDescription(head.owner, head.id, head.current.number, 0, Some(head.current.time), "")))
        // The published tags of a head: a published generation of its first revision without pieces, with the rows a
        // switch writes for search (a purged source has none of them).
        planted.get(head.id).filterNot(_ => head.tombstone).foreach { published =>
          val first = head.revisions.minBy(_.number)
          val request = Fixtures.snapshot().copy(source = first.source, metadata = first.metadata, completion = Completion.Quiescent, redacted = false, messages = Nil, files = Nil)
          view.put(GenRow.row(StoredGeneration(head.id, published.generation, published.revision, HintTestData.target, PassageFormat.ContextAwareProblems.toString, published.lineage, Some(0),
            UUID.randomUUID(), UUID.randomUUID(), None, 0, 0, None, retired = false, published = true, pieceForm = ponygirls.retrieval.ManifestVectorForm.Float32)))
          head.publishedTags.distinct.foreach(tag => view.put(TagCounts.row(ChronicleKinds.LTag, published.lineage, tag, 1L)))
          view.put(PubRow.row(PublishedScope(head.owner, head.id, published.generation, published.revision, published.lineage, 0, HintTestData.target, current = true, retired = false,
            RevRow.described(request), first.metadata.startedAt.flatMap(SearchPolicy.microsecond), first.metadata.project, first.metadata.gitBranch, Vector.empty)))
          view.put(PubTagRow.row(PubTagRow.of(head.owner, head.id, head.publishedTags, first.metadata.tags)))
        }
      }
      seed.jobs.foreach(job => seed.heads.find(_.id == job.session).foreach(head =>
        JobRows.put(view, StoredJob(job.id, job.session, head.owner, job.revision, job.profile, JobState.Failed, 1L, UUID.randomUUID(), 1, None, Some(job.reason), None, 0, None, 0L, 0L, None, None, 0))))
      seed.reports.foreach(report => reported(view, report.owner, report.collector, report.received))
    }
    seed.disabled.foreach(user => storage.writing(Users.enable(_, user, false)))
    seed.shared.foreach((reader, owner) => ClickHouseAccountHooks.sharing(storage, owner, reader, enabled = true))
    var heads = seed.heads.map(head => head.id -> head).toMap
    run(new HintFixture {
      val index: ExpressionHintIndex = new CorpusExpressionHintIndex(new ClickHouseExpressionHints(storage, new ClickHouseActivity(storage, catalog, ActivityClaimOrderView.of(config), clock), clock))
      def ingest(owner: String, request: IngestRequest): chronicle.api.IngestReceipt = storage.ingest(owner, request)
      def sharing(reader: String, owner: String, enabled: Boolean): Unit = ClickHouseAccountHooks.sharing(storage, owner, reader, enabled)
      def enabled(user: String, value: Boolean): Unit = storage.writing(Users.enable(_, user, value))
      def purge(id: UUID): Unit = ClickHouseAccountHooks.purge(storage, id)
      def append(id: UUID, project: String): Unit = {
        val head = heads(id)
        val next = head.current.copy(number = head.current.number + 1, metadata = head.current.metadata.copy(project = Some(project)))
        heads = heads.updated(id, head.copy(revisions = head.revisions :+ next))
        storage.writing { view =>
          revision(view, id, epochs(id), next)
          view.put(SrcRow.row(StoredSource(id, head.owner, s"seed-$id", next.number, epochs(id), planted.get(id), head.tombstone)))
          if (!head.tombstone) view.put(SrcByRow.row(HeadDescription(head.owner, id, next.number, 0, Some(next.time), "")))
        }
      }
      def report(owner: String, collector: String): Unit = storage.writing(reported(_, owner, collector, HintTestData.now))
      def target(owner: String, profile: String): Unit = storage.writing(_.put(TargetRow.row(owner -> OwnerTarget(profile, 1L))))
    })
  }
}
