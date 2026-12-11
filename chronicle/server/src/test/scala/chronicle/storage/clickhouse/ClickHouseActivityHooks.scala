package chronicle.storage.clickhouse

import chronicle.*
import chronicle.api.*
import java.time.{Clock, Instant}
import java.util.UUID

trait ClickHouseActivityHooks { self: ClickHouseStore =>
  def activity(view: ActivityClaimOrderView, clock: Clock): ActivityIndex = new ClickHouseActivity(storage, catalog, view, clock)
  def activityOf(executed: IndexProfileCatalog)(run: ((ActivityClaimOrderView, Clock) => ActivityIndex) => Unit): Unit = {
    val other = deployment(executed)
    run((view, clock) => new ClickHouseActivity(other, executed, view, clock))
  }
}

trait ClickHouseActivitySeed { self: StoreAdapter =>
  /** Activity over a store that holds what `seed` plants: its heads, each a source with a row for every revision up
    * to its head (a tombstoned one is not listed under its owner, as a purge leaves it), its jobs as their rows keep
    * them, its collectors' reports; the users of the configuration, the seed's disabled ones disabled. The index
    * observes at the seed's instant. */
  def activity(seed: ActivityTestData.Seed)(run: ActivityIndex => Unit): Unit = ClickHouseFixture { fixture =>
    val config = Fixtures.config()
    val catalog = IndexProfileCatalog.current(config)
    val storage = fixture.storage(fixture.engine(), config, fixture.limits)
    storage.start(ArchiveDeclaration.of(config, catalog), _ => ())
    seed.disabled.foreach(user => storage.writing(Users.enable(_, user, false)))
    storage.writing { view =>
      seed.heads.foreach { head =>
        val epoch = UUID.randomUUID()
        (1 to head.revision).foreach { revision =>
          val request = Fixtures.snapshot().copy(source = ActivityTestData.source(head, revision), metadata = ActivityTestData.metadata(head, revision), completion = Completion.Quiescent, redacted = false,
            messages = Nil, files = Nil)
          view.put(RevRow.row(StoredRevision(head.id, revision, UUID.randomUUID(), epoch, 0, 0, 0, 0L, 0L, Nil, "0" * 64, None, None, RevRow.described(request), chronicle.Wire.parse(EpochWriter.envelope(request)))))
        }
        view.put(SrcRow.row(StoredSource(head.id, head.owner, s"seed-${head.id}", head.revision, epoch, None, head.tombstone)))
        if (!head.tombstone) view.put(SrcByRow.row(HeadDescription(head.owner, head.id, head.revision, 0, ActivityTestData.activity(head, head.revision).map(_.toString), "")))
      }
    }
    seed.jobs.grouped(200).foreach(jobs => storage.writing { view =>
      jobs.foreach(job => seed.heads.find(_.id == job.info.sessionId).foreach { head =>
        JobRows.put(view, StoredJob(job.info.id, job.info.sessionId, head.owner, job.info.revision, job.profile, job.info.state, 1L, UUID.randomUUID(), job.info.attempts, job.lease.map(_.toEpochMilli),
          job.info.error, job.info.failureStage.map(_.toString), job.info.completedWindows, job.info.totalWindows, 0L, 0L, None, None, 0))
      })
    })
    storage.writing(view => seed.reports.foreach(report => view.put(CollectorRow.row(StoredReport(report.owner, report.value, report.received)))))
    run(new ClickHouseActivity(storage, catalog, ActivityClaimOrderView.of(config), Clock.fixed(seed.observedAt, java.time.ZoneOffset.UTC)))
  }
}
