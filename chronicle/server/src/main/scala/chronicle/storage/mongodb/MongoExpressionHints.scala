package chronicle.storage.mongodb

import chronicle.{ArchiveProjection, Check, DomainError, ExpressionHintBounds, ExpressionHintStore, HintField, HintValues, RecordedYoloProfile, TextFold, TextOrder}
import chronicle.api.*
import com.mongodb.client.model.Filters
import java.nio.charset.StandardCharsets.UTF_8
import java.time.{Clock, ZoneOffset}
import java.time.format.DateTimeFormatter
import ponygirls.mongodb.{Doc, Query, ReadUnit}
import scala.concurrent.duration.FiniteDuration

/** `ExpressionHintStore` on the MongoDB storage: the values of a field that a reader may be offered. The store keeps
  * no document for them: a read is one unit that only reads, and its values are those of the documents that Activity
  * reads ([[MongoActivity]]) and of the scope documents of what is published, evaluated in the process as Activity's
  * reads are.
  *
  *  - In the archive: of the heads of the sources that the reader may read ([[Users.readable]]: an enabled user its
  *    own), each head revision's description: its owner, project, branch, producer, model, recorded yolo profile, tags
  *    and latest time; and for the tag fields the tags of the published generation of each of those sources, while
  *    the owners' indexing is on ([[published]]).
  *  - Of Activity's collectors: the ids of the reader's reported collectors and of the collectors its heads are
  *    under, and the times its reports were received, in microseconds.
  *  - Of Activity's jobs, in a scope and under a collector where one is given: what the job list shows of each job
  *    (`ActivityRows`): its collector, its profile, the code of its last failure, and of its own revision's
  *    description what the archive offers of a head's.
  *
  * A value is a candidate when its fold begins with the fold of the prefix; candidates are distinct as they are
  * stored; those of 1 to `ExpressionHintBounds.literalBytes` bytes are returned, by their folds and then by
  * themselves, both in the order of their code points, the first `limit`; `truncated` tells that a candidate was left
  * out for its size (the port's sentence). `clock`: the instant a read observes at.
  *
  * '''A hint's own statements end after 5 seconds''' ([[SearchLimits.admittedStatement]]), whatever else bounds the
  * read, as PostgreSQL's hint store ends each of its statements: the reader's sources, the descriptions of their head
  * revisions, a thousand a statement, the published tags, and Activity's own statements. One that the server ended
  * fails the read `DeadlineExceeded`. The read of the reader's user by its id runs under the store's bound.
  *
  * '''What a read holds has no bound:''' it reads the description of every head of the reader at every call and
  * keeps them until it answers, as Activity's reads do and as on ClickHouse. */
final class MongoExpressionHints private[mongodb] (storage: StorageUnits, activity: MongoActivity, clock: Clock) extends ExpressionHintStore {
  /** After how long the server ends a statement of a hint's own. */
  private def statement: FiniteDuration = storage.limits.search.admittedStatement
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
  /** The owners whose sessions the reader may read: `unauthorized` for a reader that is no enabled user. */
  private def readable(unit: ReadUnit, reader: String): Vector[String] = {
    val owners = Users.readable(unit, reader)
    Check(owners.nonEmpty, "unauthorized", "reader disabled")
    owners
  }
  /** What the heads of the sources of `owners` that were not removed offer of `field`: each head revision's
    * description with its latest time, which is its messages' where they have one, before the end and the start of
    * its description. */
  private def heads(unit: ReadUnit, owners: Vector[String], field: HintField): List[String] = {
    val sources = Sources.collection.in(unit).all(Query(Filters.and(Filters.in("owner", owners*), Filters.eq("tombstone", Doc.flag(false)))).within(statement)).map(Sources.source)
    val owner = sources.map(source => source.id -> source.owner).toMap
    sources.map(source => source.id -> source.head).grouped(MongoActivity.IdsAStatement).toList.flatMap { keys =>
      Revisions.collection.in(unit).all(Query(Filters.in("_id", keys.map(Revisions.key(_, _))*)).projected(Revisions.describedFields).within(statement)).map(Revisions.described)
    }.flatMap { revision =>
      val request = revision.request
      val last = revision.last.orElse(ArchiveProjection.parsedTime(request.metadata.endedAt).map(_.toString)).orElse(ArchiveProjection.parsedTime(request.metadata.startedAt).map(_.toString))
      described(owner(revision.source), request.metadata, request.source, last, field)
    }
  }
  /** The archive's fields whose values include the tags of what is published (PostgreSQL's `generatedTagFields`). */
  private val generatedTagFields: Set[HintField] = Set(HintField.Tag, HintField.Tags)
  /** The tags of the published generations of the sources of `owners` that the archive's tag fields offer beside the
    * heads' own, while the owners' indexing is on: those whose fold begins with `folded`, the first `limit` that a
    * hint can carry, and whether another was left out for its size, by one statement ([[SearchStatements.generated]]).
    * As PostgreSQL's hint store, the read is refused `unavailable` while a publication of the reader's corpus is not
    * in a current format (and not retired). */
  private def published(unit: ReadUnit, owners: Vector[String], folded: String, limit: Int): (Vector[String], Boolean) = if (!storage.ownersIndexing.allowed) (Vector.empty, false) else {
    val (tags, omitted, facts) = SearchStatements.generated(owners, folded, ExpressionHintBounds.literalBytes, limit).in(unit, Some(statement))
    Check(facts.stale == 0L, "unavailable", "a visible publication is not in the current passage format")
    (tags, omitted)
  }
  /** One unit that only reads, whatever is asked: the reader, `unauthorized` unless it is an enabled user, and the
    * documents that the field's values come from, of one state. A read that offers the tags of what is published is a
    * read of indexed content: it ends with a second unit that reads the indexing epoch again. */
  def read(reader: String, target: ExpressionHintTarget, field: Option[HintField], prefix: String, limit: Int): HintValues = {
    val now = clock.instant()
    val folded = TextFold.fold(prefix)
    // The published generations' own tags that the archive's tag fields offer beside the heads' ([[published]]).
    var generated = (Vector.empty[String], false)
    val universe: List[String] = field match {
      case None => storage.reading(readable(_, reader)); Nil
      case Some(selected) => target match {
        case _: ExpressionHintTarget.Archive if generatedTagFields(selected) =>
          val (own, offered) = SearchPorts.indexed(storage) { unit =>
            val owners = readable(unit, reader)
            (heads(unit, owners, selected), published(unit, owners, folded, limit))
          }
          generated = offered
          own
        case _: ExpressionHintTarget.Archive => storage.reading(unit => heads(unit, readable(unit, reader), selected))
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
    val distinct = universe.distinct.filter(value => TextFold.fold(value).startsWith(folded))
    def bytes(value: String): Int = value.getBytes(UTF_8).length
    // The published tags come as candidates already: the first `limit` of them in this order, so the first `limit`
    // of the union are among the two lists' first `limit`.
    val candidates = (distinct.filter(value => bytes(value) >= 1 && bytes(value) <= ExpressionHintBounds.literalBytes) ++ generated._1).distinct
      .sortBy(value => TextFold.fold(value) -> value)(using Ordering.Tuple2(using TextOrder.codePoints, TextOrder.codePoints)).take(limit)
    HintValues(now, candidates, generated._2 || distinct.exists(value => value.isEmpty || bytes(value) > ExpressionHintBounds.literalBytes))
  }
}
