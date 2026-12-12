package chronicle.storage.mongodb

import chronicle.{ArchiveProjection, Check, DomainError, ExpressionHintBounds, ExpressionHintStore, HintField, HintValues, RecordedYoloProfile, StorageFailure, StorageFailureClass, TextFold, TextOrder}
import chronicle.api.*
import java.nio.charset.StandardCharsets.UTF_8
import java.time.{Clock, Instant, ZoneOffset}
import java.time.format.DateTimeFormatter
import java.util.concurrent.TimeoutException
import ponygirls.mongodb.ReadUnit
import scala.concurrent.duration.*
import scala.util.control.NonFatal

/** One cooperative clock for a hint, not a new timer per statement or snapshot. The runtime can wait in
  * admission or inside a statement; the hint checks again as soon as control returns. */
private[mongodb] final class MongoHintDeadline(budget: FiniteDuration, nanoTime: () => Long) {
  private val started = nanoTime()
  private def left: Long = budget.toNanos - (nanoTime() - started)
  private def expired(): Nothing = throw StorageFailure(StorageFailureClass.DeadlineExceeded, None, new TimeoutException("MongoDB expression hint deadline exceeded"))
  def check(): Unit = if (left <= 0L) expired()
  def within: Option[FiniteDuration] = {
    val millis = left.nanos.toMillis
    // The runtime would round a positive sub-millisecond request up to a millisecond.
    if (millis < 1L) expired()
    Some(millis.millis)
  }
  def step[A](work: => A): A = {
    check()
    val answer = work
    check()
    answer
  }
}

/** `ExpressionHintStore` on the MongoDB storage: the values of a field that a reader may be offered. The store keeps
  * no document for them: a read is one unit that only reads, and its values are those of the documents that Activity
  * reads ([[MongoActivity]]) and of the scope documents of what is published, evaluated in the process as Activity's
  * reads are.
  *
  *  - In the archive: of the heads of the sources that the reader may read ([[Users.readable]]), each head revision's description: its owner, project, branch, producer, model, recorded yolo profile, tags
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
  * A hint has a single cooperative deadline from entry to answer, including evaluation and both epoch checks
  * when it offers generated tags. Server statements are given the time remaining at the step that issues them.
  * Admission, client margin and helpers that make multiple statements cannot be interrupted by this deadline.
  * No bound on corpus size or retained bytes is imposed here. */
final class MongoExpressionHints private[mongodb] (storage: StorageUnits, activity: MongoActivity, clock: Clock, nanoTime: () => Long) extends ExpressionHintStore {
  private[mongodb] def this(storage: StorageUnits, activity: MongoActivity, clock: Clock) = this(storage, activity, clock, () => System.nanoTime())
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
  private def readable(unit: ReadUnit, reader: String, deadline: MongoHintDeadline): Vector[String] = {
    val owners = deadline.step(Users.readable(unit, reader, deadline.within))
    Check(owners.nonEmpty, "unauthorized", "reader disabled")
    owners
  }
  /** What the heads of the sources of `owners` that were not removed offer of `field`: each head revision's
    * description with its latest time, which is its messages' where they have one, before the end and the start of
    * its description. */
  private def heads(unit: ReadUnit, owners: Vector[String], field: HintField, deadline: MongoHintDeadline): List[String] = {
    val sources = owners.flatMap(owner => deadline.step(Sources.owned(unit, owner, deadline.within)))
    val owner = deadline.step(sources.iterator.map(source => source.id -> source.owner).toMap)
    sources.iterator.map(source => source.id -> source.head).grouped(MongoActivity.IdsAStatement).flatMap { keys =>
      deadline.step(Content.descriptions(unit, keys, deadline.within)).valuesIterator
    }.flatMap { revision =>
      deadline.check()
      val request = revision.request
      val last = revision.last.orElse(ArchiveProjection.parsedTime(request.metadata.endedAt).map(_.toString)).orElse(ArchiveProjection.parsedTime(request.metadata.startedAt).map(_.toString))
      described(owner(revision.source), request.metadata, request.source, last, field)
    }.toList
  }
  /** The archive's fields whose values include the tags of what is published (PostgreSQL's `generatedTagFields`). */
  private val generatedTagFields: Set[HintField] = Set(HintField.Tag, HintField.Tags)
  /** The tags of the published generations of the sources of `owners` that the archive's tag fields offer beside the
    * heads' own, while the owners' indexing is on: those whose fold begins with `folded`, the first `limit` that a
    * hint can carry, and whether another was left out for its size, by one statement ([[SearchStatements.generated]]).
    * As PostgreSQL's hint store, the read is refused `unavailable` while a publication of the reader's corpus is not
    * in a current format (and not retired). */
  private def published(unit: ReadUnit, owners: Vector[String], folded: String, limit: Int, deadline: MongoHintDeadline): (Vector[String], Boolean) = {
    val eligible = owners.filter(owner => deadline.step(storage.ownerIndexing(unit, owner, deadline.within)).allowed)
    if (eligible.isEmpty) return (Vector.empty, false)
    val (tags, omitted, facts) = deadline.step(SearchStatements.generated(eligible, folded, ExpressionHintBounds.literalBytes, limit).in(unit, deadline.within))
    Check(facts.stale == 0L, "unavailable", "a visible publication is not in the current passage format")
    (tags, omitted)
  }
  /** One unit that only reads, whatever is asked: the reader, `unauthorized` unless it is an enabled user, and the
    * documents that the field's values come from, of one state. A read that offers the tags of what is published is a
    * read of indexed content: it ends with a second unit that reads the indexing epoch again. */
  def read(reader: String, target: ExpressionHintTarget, field: Option[HintField], prefix: String, limit: Int): HintValues = {
    val deadline = new MongoHintDeadline(storage.limits.content.admittedStatement, nanoTime)
    try deadline.step {
      val now = deadline.step(clock.instant())
      val folded = deadline.step(TextFold.fold(prefix))
      def inSnapshot[A](work: ReadUnit => A): A = deadline.step(storage.reading(unit => deadline.step(work(unit))))
      field match {
        case None =>
          inSnapshot(readable(_, reader, deadline))
          HintValues(now, Nil, false)
        case Some(selected) =>
          val noTags = (Vector.empty[String], false)
          target match {
            case _: ExpressionHintTarget.Archive if generatedTagFields(selected) =>
              val (values, epoch) = inSnapshot { unit =>
                val owners = readable(unit, reader, deadline)
                val values = answer(now, folded, limit, heads(unit, owners, selected, deadline), published(unit, owners, folded, limit, deadline), deadline)
                values -> Epochs.indexing(unit, deadline.within)
              }
              val confirmed = inSnapshot(unit => Epochs.indexing(unit, deadline.within))
              Check(confirmed == epoch, "unavailable", "indexing policy changed during read; retry the request")
              values
            case _: ExpressionHintTarget.Archive =>
              val universe = inSnapshot(unit => heads(unit, readable(unit, reader, deadline), selected, deadline))
              answer(now, folded, limit, universe, noTags, deadline)
            case _: ExpressionHintTarget.ActivityCollectors =>
              val rows = activity.read(reader, now, deadline)
              val universe = selected match {
                case HintField.Collector => deadline.step(rows.reports.map(_._1.collectorId) ++ rows.heads.map(_._2))
                case HintField.After | HintField.Before => rows.reports.map { report => deadline.check(); received.format(report._2) }
                case _ => throw DomainError("internal", "unsupported collector hint field")
              }
              answer(now, folded, limit, universe, noTags, deadline)
            case ExpressionHintTarget.ActivityJobs(scope, collector) =>
              val universe = activity.read(reader, now, deadline).jobs.iterator.filter { job =>
                deadline.check()
                val current = job.classification == ActivityJobClass.Current
                (scope == ActivityJobScope.All || ((scope == ActivityJobScope.Current) == current)) && collector.forall(_ == job.collectorId)
              }.flatMap { job => selected match {
                case HintField.Collector => List(job.collectorId)
                case HintField.Profile => List(job.profile)
                case HintField.Reason => job.job.error.toList
                case _ => described(job.session.ownerId, job.session.metadata, job.session.source, job.lastTimestamp, selected)
              }}.toList
              answer(now, folded, limit, universe, noTags, deadline)
          }
      }
    } catch { case NonFatal(error) => deadline.check(); throw error }
  }

  private def answer(now: Instant, folded: String, limit: Int, universe: List[String], generated: (Vector[String], Boolean), deadline: MongoHintDeadline): HintValues = {
    val distinct = deadline.step(universe.distinct).filter { value =>
      deadline.check()
      TextFold.fold(value).startsWith(folded)
    }
    def bytes(value: String): Int = value.getBytes(UTF_8).length
    // The published tags come as candidates already: the first `limit` of them in this order, so the first `limit`
    // of the union are among the two lists' first `limit`.
    val (fit, omitted) = distinct.partition { value =>
      deadline.check()
      val size = bytes(value)
      size >= 1 && size <= ExpressionHintBounds.literalBytes
    }
    val combined = deadline.step((fit ++ generated._1).distinct)
    val order = Ordering.Tuple2(using TextOrder.codePoints, TextOrder.codePoints)
    val candidates = combined.map { value => deadline.check(); TextFold.fold(value) -> value }
    val first = deadline.step(candidates.sorted(using order).take(limit).map(_._2))
    HintValues(now, first, generated._2 || omitted.nonEmpty)
  }
}
