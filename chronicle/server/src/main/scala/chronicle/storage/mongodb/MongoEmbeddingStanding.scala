package chronicle.storage.mongodb

import chronicle.{ArchiveStatus, Check, EmbeddingProgress, EmbeddingStanding, IndexProfile}
import chronicle.api.JobState
import java.util.UUID
import ponygirls.retrieval.mongodb.PreferenceDocuments
import scala.collection.mutable
import scala.concurrent.duration.*

/** Dark assembly over the authoritative archive, accounts, registry and jobs. Borrowed reads do not open
  * another snapshot: delivery callers must keep the outer fresh indexing fence (`readJoined`). */
private[mongodb] final class MongoEmbeddingStanding(storage: StorageUnits, deployment: IndexProfile, preferences: PreferenceDocuments,
    probeDeadline: FiniteDuration, readDeadline: FiniteDuration, bounds: MongoStandingRows.Bounds, observed: MongoStandingRows.Cost => Unit)
    extends EmbeddingStanding {
  import EmbeddingStanding.*
  import MongoEmbeddingStanding.*

  Check(probeDeadline.toMillis >= 1L && readDeadline.toMillis >= 1L, "config", "embedding standing requires Models deadlines of at least a millisecond")

  def on(unit: SearchNative.Reading): EmbeddingStanding = new EmbeddingStanding {
    private def withRows[A](deadline: FiniteDuration)(run: MongoStandingRows => A): A = {
      val meter = new MongoStandingRows.Meter(bounds, deadline.min(unit.statementLimit).fromNow)
      try {
        val result = run(new MongoStandingRows(unit, preferences, meter))
        meter.remaining
        result
      } finally observed(meter.cost)
    }

    def visible(reader: String): Visible = withRows(unit.statementLimit) { rows =>
      Check(rows.enabled(Vector(reader)).nonEmpty, "unauthorized", "owner disabled")
      val totals = new Totals
      val spaces = new Spaces(rows)
      def count(owners: Vector[String]): Unit = {
        visitOwners(rows, owners) { (owner, target) =>
          val unknownTarget = target.flatMap(spaces.one).isEmpty
          rows.visitSources(owner) { sources =>
            if (unknownTarget && sources.nonEmpty) totals.unknown = true
            classify(rows, spaces, sources, target, weigh = false) { (standing, _) =>
              standing match {
                case None => totals.unknown = true
                case Some(found) => totals.add(found, 0L)
              }
              false
            }
          }
        }
        ()
      }
      count(Vector(reader))
      val seen = mutable.HashSet(reader)
      rows.groups(reader).foreach { group =>
        rows.visitMembers(group) { members =>
          count(rows.enabled(members.filter(seen.add)))
          false
        }
      }
      Visible(totals.unknown, totals.sessions)
    }

    def archive: Archive = withRows(probeDeadline) { rows =>
      val totals = new Totals
      walkArchive(rows, weigh = true) { (standing, pieces) =>
        standing.foreach(totals.add(_, pieces))
        false
      }
      Archive(totals.sessions, totals.pieces)
    }
    def rebuilding: Boolean = withRows(readDeadline) { rows =>
      walkArchive(rows, weigh = false)((standing, _) => standing.contains(Class.Pending))
    }

    def status(reader: String, session: UUID): ArchiveStatus = withRows(unit.statementLimit) { rows =>
      val (owner, head) = rows.statusSource(session).getOrElse(Reads.noSession)
      val endpoints = Vector(reader, owner).distinct
      if (rows.enabled(endpoints).size != endpoints.size || (reader != owner && !rows.inAnyGroup(owner, rows.groups(reader))))
        Reads.noSession
      val job = rows.targets(Vector(owner)).get(owner).flatMap(profile => rows.jobs(Vector(session), head, profile, standing = false).get(session))
      val preference = rows.indexing(Vector(owner))(owner)
      effective(job.map(value => value.state -> value.epoch), preference.allowed, preference.epoch)
    }
  }

  private def reading[A](run: EmbeddingStanding => A): A = storage.reading(unit => SearchNative.reading(unit)(view => run(on(view))))
  def visible(reader: String): Visible = Reads.answered(storage, indexed = true)(unit => SearchNative.reading(unit)(on(_).visible(reader)))
  def archive: Archive = reading(_.archive)
  def rebuilding: Boolean = reading(_.rebuilding)
  def status(reader: String, session: UUID): ArchiveStatus = reading(_.status(reader, session))

  private def visitOwners(rows: MongoStandingRows, enabled: Vector[String])(visit: (String, Option[String]) => Boolean): Boolean = {
    val indexing = rows.indexing(enabled)
    val consenting = enabled.filter(indexing(_).allowed)
    val targets = rows.targets(consenting)
    consenting.exists(owner => visit(owner, targets.get(owner)))
  }

  private def walkArchive(rows: MongoStandingRows, weigh: Boolean)(visit: (Option[Class], Long) => Boolean): Boolean = {
    val spaces = new Spaces(rows)
    rows.visitEnabled { enabled =>
      visitOwners(rows, enabled) { (owner, target) =>
        // A non-deployment target can contribute pieces to archive, but cannot witness rebuilding.
        (weigh || target.contains(deployment.profile)) && rows.visitSources(owner) { sources =>
          classify(rows, spaces, sources, target, weigh)(visit)
        }
      }
    }
  }

  private def classify(rows: MongoStandingRows, spaces: Spaces, sources: Vector[StoredSource], target: Option[String], weigh: Boolean)
      (visit: (Option[Class], Long) => Boolean): Boolean = {
    val publications = rows.publications(sources, weigh)
    spaces.load(publications.map(_._2.profile))
    val eligible = publications.collect {
      case (source, publication) if target.contains(deployment.profile) && publication.revision == source.head &&
          spaces.cached(publication.profile).exists(_ != deployment.embedding.id) => source
    }
    val jobs = eligible.groupBy(_.head).iterator.flatMap { (revision, batch) =>
      rows.jobs(batch.map(_.id), revision, deployment.profile, standing = true)
    }.toMap
    publications.exists { (source, publication) =>
      val standing = spaces.cached(publication.profile).map { space =>
        if (space == deployment.embedding.id) Class.Embedded
        else if (jobs.get(source.id).exists(job => job.epoch == 0L && (job.state == JobState.Queued || job.state == JobState.Running))) Class.Pending
        else Class.Waiting
      }
      visit(standing, publication.pieces)
    }
  }
}

private[mongodb] object MongoEmbeddingStanding {
  private enum Class { case Embedded, Pending, Waiting }
  private final class Totals {
    var unknown = false
    private val sessionCounts = new Array[Long](Class.values.length)
    private val pieceCounts = new Array[Long](Class.values.length)
    def add(standing: Class, weight: Long): Unit = {
      sessionCounts(standing.ordinal) += 1
      pieceCounts(standing.ordinal) += weight
    }
    private def progress(counts: Array[Long]): EmbeddingProgress =
      EmbeddingProgress(counts(Class.Embedded.ordinal), counts(Class.Pending.ordinal), counts(Class.Waiting.ordinal))
    def sessions: EmbeddingProgress = progress(sessionCounts)
    def pieces: EmbeddingProgress = progress(pieceCounts)
  }
  private final class Spaces(rows: MongoStandingRows) {
    private val known = mutable.HashMap.empty[String, Option[String]]
    def load(profiles: Vector[String]): Unit = {
      val sought = profiles.distinct.filterNot(known.contains)
      val found = rows.spaces(sought)
      sought.foreach(profile => known(profile) = found.get(profile))
    }
    def cached(profile: String): Option[String] = known(profile)
    def one(profile: String): Option[String] = { load(Vector(profile)); cached(profile) }
  }
}
