package chronicle.storage.clickhouse

import chronicle.{ActivityClaimOrderView, ActivityEvaluation, ActivityOrder, ActivityPositionKind, ActivityQueueSql, ActivityRows, ArchiveProjection, Check, DomainError, IndexProfileCatalog,
  MemoryActivityQueue, QueueSnapshot}
import chronicle.api.*
import java.time.{Clock, Instant}
import java.time.temporal.ChronoUnit
import java.util.UUID
import ponygirls.clickhouse.{Parameter, ReadLimits, ReadView, Record, SnapshotQuery, SnapshotTable}
import scala.concurrent.duration.FiniteDuration

/** The rows of a table of a unit's state, read whole however many they are: statement after statement in the order
  * of the keys, each from where the one before ended. A statement answers the longest run of rows whose keys and
  * bodies measure at most `bytes` together (512 bytes a row, its key and its body: a key holds an owner's id, which
  * may be long), never fewer than one and at most `rows`. A row measures at most a sixth of what the engine answers
  * ([[StorageLimits.rowBytes]]), so with that for `bytes` no statement's answer exceeds the engine's bound, whatever
  * the table holds. All of them are statements of one unit: one state, and one unit's duration (the engine ends a
  * unit's snapshot that long after its opening read, 60 s in production: a statement sent later fails
  * `unit-too-long`).
  *
  * `within`: the time bound of each statement, which its caller states. With one, the server ends a statement that
  * has run that long and the read fails `unit-too-long`, which the storage hands on as `DeadlineExceeded`; with
  * None a statement has the engine's bound of every statement (20 s in production) and fails `Unavailable` after
  * it. */
private[clickhouse] object Paged {
  val Rows = 10000
  def all[A](view: ReadView, table: SnapshotTable, columns: String, bytes: Long, within: Option[FiniteDuration], rows: Int = Rows)(decode: Record => A): Vector[A] = {
    val found = Vector.newBuilder[A]
    var after = ""
    var more = true
    while (more) {
      val page = view.select(SnapshotQuery(s"SELECT key, $columns, toUInt64(seen) AS seen FROM (SELECT key, $columns, sum(toInt64(length(body)) + toInt64(length(key)) + 512) OVER (ORDER BY key ASC ROWS BETWEEN UNBOUNDED PRECEDING AND CURRENT ROW) AS total, " +
        s"row_number() OVER (ORDER BY key ASC) AS place, count() OVER () AS seen FROM (SELECT key, body, s1, s2, n1, n2, t1, a1, a2 FROM ${table.name} WHERE key > {after:String} ORDER BY key ASC LIMIT {most:UInt64})) " +
        "WHERE total <= {bytes:Int64} OR place = 1 ORDER BY key ASC", List(table), List("after" -> Parameter.Text(after), "most" -> Parameter.Whole(rows.toLong), "bytes" -> Parameter.Whole(bytes)), within))(record =>
        (record.text("key"), decode(record), record.whole("seen")))
      found ++= page.map(_._2)
      // The table ends where a statement answers every row it saw, and saw fewer than it may see.
      more = page.nonEmpty && !(page.size.toLong == page.head._3 && page.head._3 < rows)
      page.lastOption.foreach(last => after = last._1)
    }
    found.result()
  }
}

/** `ActivityIndex` on the ClickHouse storage (slice A4a of the design). Activity keeps no rows of its own on this
  * store: what it shows of a job is the job's row under its owner (`ch.jobby`), written by every unit that changes
  * the job (`JobRows.put`: an ingest, a claim, a renewal, a progress report, a failure's record, a start), in the block
  * of that change; of a source its row under its owner (`ch.srcby`), written by the ingest that makes a revision its
  * head; of a revision its row (`ch.rev`), written once by that ingest; of a collector its row (`ch.collector`),
  * written by the unit of a newer report. A read is one unit that only reads, so all it shows is of one state.
  *
  * '''Evaluated in the process.''' The expression's predicates, the sorts with their keyset cursors, the collectors'
  * union and counts and the claim-order view are `ActivityEvaluation`'s and `MemoryActivityQueue`'s, the one
  * evaluation of the stores that have no SQL for them, over the rows that this class reads out: the owner's
  * collectors, its sources with their heads, every job of those sources, and the description of every revision that
  * a job is of. PostgreSQL filters, sorts and pages in its statements; this store reads all of an owner's rows for
  * every page. The statements are bounded each ([[Paged]]; the revisions' rows by key, as many as one statement
  * takes, and one by one where they measure too much together), so no statement of a read fails by the size of what
  * an owner has. The read as a whole is one unit and lasts as long as reading the owner's rows takes: one that is
  * still reading when the unit's duration has passed (60 s in production) fails `DeadlineExceeded` (the engine's
  * `unit-too-long`), which by the measured time is an owner of about 150,000 jobs, fewer under load. Statements
  * that filter, sort and page on the server, for Activity's reads and for the hints that read the same rows, are
  * left to a slice of their own (A4c).
  *
  * The claim-order reads also read the queue: every owner, every job that is Queued or Running (`ch.jobq`) with its
  * row and its source's.
  *
  * '''Left, and where.'''
  *  - ''The heap of a read.'' A read keeps every row it read until it answers ([[Found]]: the row of every revision
  *    that a job or a head of the owner is of, with its envelope parsed), a revision's row is bounded only at
  *    `StorageLimits.rowBytes` (11 MB in production), and the time bounds above say nothing of the heap: the
  *    measured 100,000 jobs with small envelopes are 175 MB of answers a read, and a few hundred revisions with
  *    envelopes of megabytes are gigabytes long before the unit's duration ends the read. A hint of a field of the
  *    job list or of the collectors starts such a read at every keystroke, and nothing ends the earlier ones
  *    ([[ClickHouseExpressionHints]]). What one read may hold (a budget of bytes of rows, refused beyond it) and
  *    what becomes of concurrent hint reads belong to A4c, with the statements on the server.
  *
  * `clock`: a read is judged at its instant (a lease, a hold, a report's age), not at the store's, as PostgreSQL's
  * index judges its reads by the clock it is given. `catalog`: the profiles the deployment executes; `order`: its
  * claim order. A source that its owner's prefix does not list (`ch.srcby`) is not shown, and neither are its jobs:
  * a purge removes it from there (slice A5). */
final class ClickHouseActivity private[clickhouse] (storage: ClickHouseStorage, catalog: IndexProfileCatalog, order: ActivityClaimOrderView, clock: Clock) extends ActivityEvaluation(clock) {
  import ChronicleKinds.{Job, JobBy, JobQ, Profile, Rev, Src, SrcBy, Target, User}
  private def instant(milliseconds: Long): Instant = Instant.ofEpochMilli(milliseconds)
  /** The viewing owner: `unauthorized` unless it is an enabled user with a target; where the read is Activity's own
    * (`registered`), `unavailable` when its target is no profile the store has registered: the profile's row
    * (`ch.profile`), which a start of some deployment put, read in this unit. Whether this deployment executes the
    * profile is another question, which the ordinary reads ask of their catalog ([[rows]]) and the claim-order reads
    * do not: a retained target that this deployment does not run is theirs to show. */
  private def viewer(view: ReadView, owner: String, registered: Boolean): (QueueSnapshot.Owner, Long) = {
    Check(Keys.fits(owner), "unauthorized", "owner disabled")
    val rows = view.getAll(Vector(User.name -> User.key(owner), Target.name -> Target.key(owner), OwnerAccess.preference(owner), ChronicleKinds.Epoch.name -> ChronicleKinds.IndexingKey), Nil).rows
    val target = rows(0).map(UserRow.value).filter(_.enabled).flatMap(_ => rows(1)).map(TargetRow.value(_)._2).getOrElse(throw DomainError("unauthorized", "owner disabled"))
    Check(!registered || view.get(Profile.name, Profile.key(target.profile)).nonEmpty, "unavailable", "index profile has no verified descriptor")
    val indexing = OwnerAccess.indexing(rows(2), storage.indexingPolicy)
    QueueSnapshot.Owner(owner, true, target.profile, target.epoch, indexing.allowed, indexing.epoch) -> rows(3).map(EpochRow.value).getOrElse(Epochs.indexing(view))
  }
  /** The rows of `keys` of one kind, read as many at once as a statement takes. */
  private def byKey(view: ReadView, kind: Kind, keys: Vector[String]): Vector[ponygirls.clickhouse.Row] =
    keys.grouped(ReadLimits.MaxKeys).toVector.flatMap(group => Reads.all(view, group.map(kind.name -> _)).rows.flatten)
  /** What a read found of the viewer: its collectors' reports, its sources with their heads, the jobs of those
    * sources, and the revisions that the jobs and the heads are of. `within`: the time bound of the read's own
    * statements, the pages of the heads and of the jobs ([[Paged]]); the engine's reads (the viewer's rows, the
    * collectors' range, the revisions' rows by key) take none and have the engine's bound of every statement. */
  private final case class Found(viewer: QueueSnapshot.Owner, epoch: Long, reports: List[(CollectorProgressUpdate, Instant)], heads: Map[UUID, Int], published: Map[UUID, Int], jobs: Vector[StoredJob], revisions: Map[(UUID, Int), StoredRevision])
  private def found(view: ReadView, owner: String, registered: Boolean, within: Option[FiniteDuration]): Found = {
    val (of, epoch) = viewer(view, owner, registered)
    val bytes = storage.limits.rowBytes
    val reports = Collectors.of(view, owner).map(kept => kept.report -> kept.received)
    val heads = Paged.all(view, SnapshotTable("heads", SrcBy.name, SrcBy.prefix(owner)), "n1", bytes, within)(record => Stored.id(SrcBy, Stored.parts(SrcBy, record.text("key"))(1)) -> record.whole("n1").toInt).toMap
    val jobs = Paged.all(view, SnapshotTable("jobs", JobBy.name, JobBy.prefix(owner)), "body", bytes, within)(record => JobRows.value(JobBy, record.text("body"))).filter(job => heads.contains(job.source))
    val wanted = (jobs.map(job => job.source -> job.revision) ++ heads.toVector).distinct
    val keys = wanted.map((source, revision) => Rev.name -> RevRow.key(source, revision)) ++
      (if (of.allowed) heads.keysIterator.map(source => Src.name -> Src.key(source)).toVector else Vector.empty)
    val rows = keys.grouped(ReadLimits.MaxKeys).toVector.flatMap(group => Reads.all(view, group).rows.flatten)
    val revisions = rows.filter(_.kind == Rev.name).map(RevRow.value).map(revision => (revision.source, revision.revision) -> revision).toMap
    val published = rows.filter(_.kind == Src.name).map(SrcRow.value).flatMap(source => source.published.map(p => source.id -> p.revision)).toMap
    Found(of, epoch, reports, heads, published, jobs, revisions)
  }
  /** `heads` and `jobs` of PostgreSQL's corpus with what its job page joins to them: the viewer's sources, each under
    * the collector of its head revision's namespace, and every job of theirs, of whatever revision and profile, with
    * its own revision's description and its read-side state (a Running attempt that its owner's indexing no longer
    * admits reads as parked, [[Statuses.shown]]). */
  private def corpus(read: Found, now: Instant): ActivityRows = {
    val collectors = read.heads.flatMap((source, head) => read.revisions.get((source, head)).map(revision => source -> collector(revision.request.source.collectorNamespace, read.reports)))
    val indexing = Ingest.Indexing(read.viewer.allowed, read.viewer.indexingEpoch)
    val described = scala.collection.mutable.Map.empty[(UUID, Int), (IngestRequest, Option[String])]
    val jobs = read.jobs.toList.flatMap { job =>
      for (collectorId <- collectors.get(job.source); stored <- read.revisions.get((job.source, job.revision))) yield {
        val (request, last) = described.getOrElseUpdate((job.source, job.revision), {
          val request = stored.request
          request -> stored.messageTime.orElse(ArchiveProjection.parsedTime(request.metadata.endedAt).map(_.toString)).orElse(ArchiveProjection.parsedTime(request.metadata.startedAt).map(_.toString))
        })
        val head = read.heads(job.source)
        val session = SessionInfo(ContentView(job.revision, None), job.source, read.viewer.id, head, read.published.get(job.source), request.metadata, request.source, request.completion, request.redacted)
        listed(Statuses.shown(job, indexing), job.profile, job.revision == head, job.profile == read.viewer.profile, if (Statuses.parked(job, indexing)) None else job.until.map(instant), now, collectorId, session, last)
      }
    }
    ActivityRows(collectors.toList, jobs, read.reports)
  }
  /** What the job list and the collectors' union are made of, for the hints of an expression ([[ClickHouseExpressionHints]]):
    * of an enabled owner whatever its target profile, as PostgreSQL's hints read their corpus. `within`: the time
    * bound of a hint's own statements ([[found]]). These metadata hints need no final indexing-epoch check. */
  private[clickhouse] def read[A](owner: String, now: Instant, within: FiniteDuration)(evaluate: ActivityRows => A): A =
    storage.reading(view => evaluate(corpus(found(view, owner, registered = false, Some(within)), now)))
  /** The ordinary reads: only of an owner whose target profile this deployment executes. Activity's own statements
    * have no bound of their own, as PostgreSQL's Activity gives its statements none: the engine's bound of every
    * statement ends one, and the unit's duration the read. */
  protected def rows(owner: String, now: Instant): ActivityRows = evaluateRows(owner, now)(identity)
  override protected def evaluateRows[A](owner: String, now: Instant)(evaluate: ActivityRows => A): A = storage.indexed { view =>
    val read = found(view, owner, registered = true, None)
    catalog.resolve(read.viewer.profile)
    evaluate(corpus(read, now)) -> read.epoch
  }
  /** The queue as the claim-order view reads it, with the viewer's rows: every user that has a target as an owner; the
    * viewer's jobs, of whatever state; and every other job that is Queued or Running, each with its source's owner and
    * head. A job that is neither Queued nor Running is no candidate of a claim and holds up none, so the view of the
    * viewer's jobs is the same without the other owners' finished ones. The owners are in the order in which this
    * store's claim asks them ([[Claims.pairs]], [[Claims.textOrder]]: the bytes of their ids), so the ranks of today's
    * order (`ahead`, `largeAhead`), which are counted owner by owner, are the ranks of this store's claims. */
  private def queue(view: ReadView, read: Found, at: Instant): QueueSnapshot = {
    val bytes = storage.limits.rowBytes
    val rows = view.getAll(Nil, Vector(Target.page()(None, Users.PageRows), User.page()(None, Users.PageRows), OwnerAccess.preferenceRows(None))).ranges
    val targets = Users.rest(view, Target, rows(0)).map(TargetRow.value).toMap
    val users = Users.rest(view, User, rows(1)).map(UserRow.value).filter(user => targets.contains(user.id))
    val preferences = OwnerAccess.byPreference(view, rows(2), storage.indexingPolicy)
    val owners = users.map { user =>
      val (target, indexing) = (targets(user.id), preferences(user.id))
      user.id -> QueueSnapshot.Owner(user.id, user.enabled, target.profile, target.epoch, indexing.allowed, indexing.epoch)
    }.toMap
    val own = read.jobs.map(_.id).toSet
    val unfinished = Paged.all(view, SnapshotTable("q", JobQ.name, ""), "n1", bytes, None)(record => Stored.id(JobQ, record.text("key"))).filterNot(own)
    val others = byKey(view, Job, unfinished.map(id => Job.key(id))).map(row => JobRows.value(Job, row.body)).filter(_.unfinished)
    val sources = byKey(view, Src, others.map(_.source).distinct.map(source => Src.key(source))).map(SrcRow.value).map(source => source.id -> source).toMap
    QueueSnapshot(at, read.jobs.toList.map(job => QueueSnapshot.Row(job.ruled, read.viewer.id, read.heads(job.source), false)) ++
      others.toList.flatMap(job => sources.get(job.source).map(source => QueueSnapshot.Row(job.ruled, source.owner, source.head, source.tombstone))), owners, Claims.textOrder)
  }
  /** The claim-order reads: the owner's authority only (a retained target that this deployment does not execute is
    * no failure of the read), in one unit with the queue, and an observation instant of microseconds at which the
    * lease flags, the reasons, the candidates and the ranks are all judged. */
  private def claimReading[A](owner: String)(evaluate: (Found, MemoryActivityQueue, Instant) => A): A = storage.indexed { view =>
    val now = clock.instant().truncatedTo(ChronoUnit.MICROS)
    val read = found(view, owner, registered = true, None)
    val snapshot = queue(view, read, now)
    evaluate(read, new MemoryActivityQueue(snapshot, read.viewer, catalog.knownProfiles, order, now), now) -> read.epoch
  }
  def claimOrderSummary(user: UserInfo): ActivityClaimOrderSummaryResult = claimReading(user.id) { (_, queue, now) =>
    ActivityClaimOrderSummaryResult(now.toString, queue.summary)
  }
  def claimOrderJobs(owner: String, query: ActivityClaimOrderJobsQuery): ActivityClaimOrderJobsResult = claimReading(owner) { (read, queue, now) =>
    val q = query.jobs
    val expression = parsed(q)
    // A claim-order column's sort key of a row, and the kind of its cursor positions (PostgresActivity.claimOrderColumn).
    val ordered = query.order.map[(ActivityOrder, ActivityJob => Option[Value])] {
      case ActivityClaimOrderSort.WaitingSince => (ActivityOrder("", ActivityPositionKind.Time, true), row => time(queue.entry(row.job.id).job.waitingSince.map(_.toString)))
      case ActivityClaimOrderSort.JobClass => (ActivityOrder("", ActivityPositionKind.Text, true), row => queue.entry(row.job.id).job.bulk.flatMap(bulk => text(if (bulk) "bulk" else "fresh")))
      case ActivityClaimOrderSort.WaitingReason => (ActivityOrder("", ActivityPositionKind.Count, true), row => queue.entry(row.job.id).waiting.flatMap(reason => number(ActivityQueueSql.reasonOrder.indexOf(reason) + 1L)))
    }
    val page = jobPage(owner, q, expression, now, corpus(read, now).jobs, Some(query.order), ordered)
    ActivityClaimOrderJobsResult(page, ActivityQueueSql.claimOrder(order.mode), page.jobs.map(row => queue.claimOrder(row.job.id)))
  }
}
