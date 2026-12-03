package chronicle.storage.clickhouse

import chronicle.{ArchiveProjection, Check, DomainError, ExpressionHintBounds, ExpressionHintStore, HintField, HintValues, RecordedYoloProfile, TextFold, TextOrder}
import chronicle.api.*
import java.nio.charset.StandardCharsets.UTF_8
import java.time.{Clock, Instant, ZoneOffset}
import java.time.format.DateTimeFormatter
import ponygirls.clickhouse.{ReadLimits, ReadView, SnapshotTable}
import scala.concurrent.duration.FiniteDuration

/** `ExpressionHintStore` on the ClickHouse storage (slice A4a of the design): the values of a field that a reader may
  * be offered. The store keeps no rows for them: a read is one unit that only reads, and its values are those of the
  * rows that Activity reads ([[ClickHouseActivity]]), evaluated in the process as Activity's reads are.
  *
  *  - In the archive: of the heads of the reader's own sources (the sources of an owner that shares with the reader
  *    come with groups, slice A5), each head revision's description: its owner, project, branch, producer, model,
  *    recorded yolo profile, tags and latest time. The tags of a published generation come with publications (slice
  *    A3): until then a head's tags are its description's.
  *  - Of Activity's collectors: the ids of the reader's reported collectors and of the collectors its heads are under,
  *    and the times its reports were received, in microseconds.
  *  - Of Activity's jobs, in a scope and under a collector where one is given: what the job list shows of each job
  *    (`ActivityRows`): its collector, its profile, the code of its last failure, and of its own revision's
  *    description what the archive offers of a head's.
  *
  * A value is a candidate when its fold begins with the fold of the prefix; candidates are distinct as they are
  * stored; those of 1 to `ExpressionHintBounds.literalBytes` bytes are returned, by their folds and then by
  * themselves, both in the order of their code points, the first `limit`; `truncated` tells that a candidate was left
  * out for its size (the port's sentence). `clock`: the instant a read observes at.
  *
  * '''A hint's own statements end after 5 seconds''' ([[statement]]: the bound of an admitted read's statement,
  * `StorageLimits.admittedStatement`), whatever else bounds the read, as PostgreSQL's hint store ends each of its
  * statements (`statement_timeout`, `PostgresExpressionHintStore.statementMillis`). They are the pages of the
  * reader's heads and of its jobs ([[Paged]]). One that the server ended fails the read `DeadlineExceeded` (the
  * engine's `unit-too-long`), the class that PostgreSQL's cancelled statement has. The engine's reads of the same
  * unit keep the engine's bound of every statement (20 s in production, then `Unavailable`): the reader's row, the
  * collectors' range and the revisions' rows by key. The engine gives `get`, `range` and `getAll` no bound of their
  * own, only a statement of the storage's (`SnapshotQuery.within`).
  *
  * '''Left to A4c''', with the statements on the server: those reads of the engine's, which A4c replaces by
  * statements of its own, so that every statement of a hint has the 5 seconds; and the heap. A hint's read keeps
  * every row it read until it answers, as Activity's does ([[ClickHouseActivity]], ''Left, and where''), and
  * nothing ends an earlier hint's read when the next keystroke starts another: what one read may hold and what
  * becomes of concurrent hint reads are A4c's. */
final class ClickHouseExpressionHints private[clickhouse] (storage: ClickHouseStorage, activity: ClickHouseActivity, clock: Clock) extends ExpressionHintStore {
  import ChronicleKinds.{Rev, SrcBy, User}
  /** After how long the server ends a statement of a hint's own. */
  private def statement: FiniteDuration = storage.limits.admittedStatement
  private val received = DateTimeFormatter.ofPattern("uuuu-MM-dd'T'HH:mm:ss.SSSSSS'Z'").withZone(ZoneOffset.UTC)
  /** What a description offers of `field`. */
  private def described(owner: String, metadata: Metadata, source: SourceIdentity, last: Option[String], field: HintField): List[String] = field match {
    case HintField.User => List(owner)
    case HintField.Project => metadata.project.toList
    case HintField.Branch => metadata.gitBranch.toList
    case HintField.Producer => List(metadata.producer)
    case HintField.Model => metadata.model.toList
    case HintField.YoloProfile => RecordedYoloProfile.fromRootId(source.discoveryRootId).toList
    case HintField.Tag | HintField.Tags => metadata.tags
    case HintField.After | HintField.Before => last.toList
    case _ => throw DomainError("internal", "unsupported hint field")
  }
  /** The heads of the reader's sources, each with its head revision's description and latest time, in the unit `view`. */
  private def heads(view: ReadView, reader: String): List[(Metadata, SourceIdentity, Option[String])] = {
    val found = Paged.all(view, SnapshotTable("heads", SrcBy.name, SrcBy.prefix(reader)), "n1", storage.limits.rowBytes, Some(statement))(record => RevRow.key(Stored.id(SrcBy, Stored.parts(SrcBy, record.text("key"))(1)), record.whole("n1").toInt))
    found.grouped(ReadLimits.MaxKeys).toList.flatMap(group => Reads.all(view, group.map(Rev.name -> _)).rows.flatten).map(RevRow.value).map { revision =>
      val request = revision.request
      (request.metadata, request.source, revision.messageTime.orElse(ArchiveProjection.parsedTime(request.metadata.endedAt).map(_.toString)).orElse(ArchiveProjection.parsedTime(request.metadata.startedAt).map(_.toString)))
    }
  }
  /** One unit that only reads, whatever is asked: the reader, `unauthorized` unless it is an enabled user, and the rows
    * the field's values come from, of one state. */
  def read(reader: String, target: ExpressionHintTarget, field: Option[HintField], prefix: String, limit: Int): HintValues = {
    val now = clock.instant()
    def enabled(view: ReadView): Unit = Check(Keys.fits(reader) && view.get(User.name, User.key(reader)).map(UserRow.value).exists(_.enabled), "unauthorized", "reader disabled")
    val universe: List[String] = field match {
      case None => storage.reading(enabled); Nil
      case Some(selected) => target match {
        case _: ExpressionHintTarget.Archive => storage.reading { view => enabled(view); heads(view, reader) }.flatMap((metadata, source, last) => described(reader, metadata, source, last, selected))
        case _: ExpressionHintTarget.ActivityCollectors =>
          val rows = activity.read(reader, now, statement)
          selected match {
            case HintField.Collector => rows.reports.map(_._1.collectorId) ++ rows.heads.map(_._2)
            case HintField.After | HintField.Before => rows.reports.map(report => received.format(report._2))
            case _ => throw DomainError("internal", "unsupported collector hint field")
          }
        case ExpressionHintTarget.ActivityJobs(scope, collector) =>
          activity.read(reader, now, statement).jobs.filter { job =>
            val current = job.classification == ActivityJobClass.Current
            (scope == ActivityJobScope.All || ((scope == ActivityJobScope.Current) == current)) && collector.forall(_ == job.collectorId)
          }.flatMap { job => selected match {
            case HintField.Collector => List(job.collectorId)
            case HintField.Profile => List(job.profile)
            case HintField.Reason => job.job.error.toList
            case _ => described(job.session.ownerId, job.session.metadata, job.session.source, job.lastTimestamp, selected)
          }}
      }
    }
    val folded = TextFold.fold(prefix)
    val distinct = universe.distinct.filter(value => TextFold.fold(value).startsWith(folded))
    def bytes(value: String): Int = value.getBytes(UTF_8).length
    val candidates = distinct.filter(value => bytes(value) >= 1 && bytes(value) <= ExpressionHintBounds.literalBytes)
      .sortBy(value => TextFold.fold(value) -> value)(using Ordering.Tuple2(using TextOrder.codePoints, TextOrder.codePoints)).take(limit)
    HintValues(now, candidates, distinct.exists(value => value.isEmpty || bytes(value) > ExpressionHintBounds.literalBytes))
  }
}
