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
  *  - In the archive: of the heads of the reader's own and directly shared sources, each head revision's description: its owner, project, branch, producer, model,
  *    recorded yolo profile, tags and latest time; and for the tag fields the tags of the published generation of
  *    each of those sources, while the owner's indexing is on ([[published]]: slice A4b-1).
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
  private def heads(view: ReadView, owner: String): List[(Metadata, SourceIdentity, Option[String])] = {
    val found = Paged.all(view, SnapshotTable("heads", SrcBy.name, SrcBy.prefix(owner)), "n1", storage.limits.rowBytes, Some(statement))(record => RevRow.key(Stored.id(SrcBy, Stored.parts(SrcBy, record.text("key"))(1)), record.whole("n1").toInt))
    found.grouped(ReadLimits.MaxKeys).toList.flatMap(group => Reads.all(view, group.map(Rev.name -> _)).rows.flatten).map(RevRow.value).map { revision =>
      val request = revision.request
      (request.metadata, request.source, revision.messageTime.orElse(ArchiveProjection.parsedTime(request.metadata.endedAt).map(_.toString)).orElse(ArchiveProjection.parsedTime(request.metadata.startedAt).map(_.toString)))
    }
  }
  /** The archive's fields whose values include the tags of what is published (PostgreSQL's `generatedTagFields`). */
  private val generatedTagFields: Set[HintField] = Set(HintField.Tag, HintField.Tags)
  /** The tags of the published generations of the reader's sources that the archive's tag fields offer beside the
    * heads' own, while the owner's indexing is on: those whose fold begins with `folded`, the first `limit` that a
    * hint can carry, and whether another was left out for its size, by one statement of the server
    * ([[SearchStatements.generated]]). As PostgreSQL's hint store, the read is refused `unavailable` while a
    * publication of the reader's corpus is not in a current format (and not retired), and it is a read of indexed
    * content: it ends with the indexing epoch read again (`storage.indexed`). */
  private def published(view: ReadView, access: OwnerAccess.Relation, folded: String, limit: Int): (Vector[String], Boolean) = if (!access.shared && !access.own.allowed) (Vector.empty, false) else {
    val (query, decode) = SearchStatements.generated(access, folded, ExpressionHintBounds.literalBytes, limit, Some(statement))
    val (tags, omitted, facts) = view.select(query)(decode) match { case Vector(row) => row; case _ => throw DomainError("projection", "hint projection missing") }
    Check(facts.stale == 0L, "unavailable", "a visible publication is not in the current passage format")
    (tags, omitted)
  }
  /** One unit that only reads, whatever is asked: the reader, `unauthorized` unless it is an enabled user, and the rows
    * the field's values come from, of one state. */
  def read(reader: String, target: ExpressionHintTarget, field: Option[HintField], prefix: String, limit: Int): HintValues = {
    val now = clock.instant()
    val folded = TextFold.fold(prefix)
    def materialized(universe: List[String], generated: (Vector[String], Boolean)): HintValues = {
      val distinct = universe.distinct.filter(value => TextFold.fold(value).startsWith(folded))
      def bytes(value: String): Int = value.getBytes(UTF_8).length
      val candidates = (distinct.filter(value => bytes(value) >= 1 && bytes(value) <= ExpressionHintBounds.literalBytes) ++ generated._1).distinct
        .sortBy(value => TextFold.fold(value) -> value)(using Ordering.Tuple2(using TextOrder.codePoints, TextOrder.codePoints)).take(limit)
      HintValues(now, candidates, generated._2 || distinct.exists(value => value.isEmpty || bytes(value) > ExpressionHintBounds.literalBytes))
    }
    val noTags = (Vector.empty[String], false)
    def enabled(view: ReadView): Unit = Check(Users.get(view, reader).exists(_.enabled), "unauthorized", "reader disabled")
    field match {
      case None => storage.reading(enabled); materialized(Nil, noTags)
      case Some(selected) => target match {
        case _: ExpressionHintTarget.Archive =>
          def archive(view: ReadView): (HintValues, Long) = {
            Check(Keys.fits(reader), "unauthorized", "reader disabled")
            val found = Reads.all(view, Vector(User.name -> User.key(reader), ChronicleKinds.Epoch.name -> ChronicleKinds.IndexingKey, OwnerAccess.preference(reader)),
              Vector(OwnerAccess.firstGroups(reader)))
            Check(found.rows(0).map(UserRow.value).exists(_.enabled), "unauthorized", "reader disabled")
            val generated = if (!generatedTagFields(selected)) noTags else {
              val access = OwnerAccess.Relation(reader, found.ranges(0).nonEmpty, OwnerAccess.indexing(found.rows(2), storage.indexingPolicy), storage.indexingPolicy)
              published(view, access, folded, limit)
            }
            val own = OwnerAccess.readable(view, reader, found.ranges(0)).toList.flatMap(owner =>
              heads(view, owner).flatMap((metadata, source, last) => described(owner, metadata, source, last, selected)))
            materialized(own, generated) -> found.rows(1).map(EpochRow.value).getOrElse(Epochs.indexing(view))
          }
          if (generatedTagFields(selected)) storage.indexed(archive) else storage.reading(view => archive(view)._1)
        case _: ExpressionHintTarget.ActivityCollectors => activity.read(reader, now, statement) { rows =>
          val values = selected match {
            case HintField.Collector => rows.reports.map(_._1.collectorId) ++ rows.heads.map(_._2)
            case HintField.After | HintField.Before => rows.reports.map(report => received.format(report._2))
            case _ => throw DomainError("internal", "unsupported collector hint field")
          }
          materialized(values, noTags)
        }
        case ExpressionHintTarget.ActivityJobs(scope, collector) => activity.read(reader, now, statement) { rows =>
          val values = rows.jobs.filter { job =>
            val current = job.classification == ActivityJobClass.Current
            (scope == ActivityJobScope.All || ((scope == ActivityJobScope.Current) == current)) && collector.forall(_ == job.collectorId)
          }.flatMap { job => selected match {
            case HintField.Collector => List(job.collectorId)
            case HintField.Profile => List(job.profile)
            case HintField.Reason => job.job.error.toList
            case _ => described(job.session.ownerId, job.session.metadata, job.session.source, job.lastTimestamp, selected)
          }}
          materialized(values, noTags)
        }
      }
    }
  }
}
