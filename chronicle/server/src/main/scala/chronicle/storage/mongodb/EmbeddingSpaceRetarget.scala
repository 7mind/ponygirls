package chronicle.storage.mongodb

import chronicle.{Check, EmbeddingSpaceChange, IndexProfileCatalog, OwnerTarget}
import chronicle.api.JobState
import com.mongodb.client.model.Filters
import java.util.UUID
import ponygirls.mongodb.{Query, ReadUnit, Stored, WriteUnit}
import scala.collection.mutable

/** Plans the entire switch in the installation snapshot. A page is a bound on the read, not on the selection.
  * Every retained action claims its part of the one cumulative budget before it is added to the plan. */
private[mongodb] object EmbeddingSpaceRetarget {
  private val Page = 256
  private final case class PublishedAt(profile: String, revision: Int)

  private def publications(unit: ReadUnit, sources: Iterable[StoredSource]): Map[UUID, PublishedAt] = {
    val ids = sources.iterator.flatMap(_.published).map(_.generation.toString).toSet.toVector
    if (ids.isEmpty) Map.empty else {
      val collection = GenerationDocs.collection
      collection.in(unit).all(Query(Filters.in("_id", ids*)).projected(ContentRows.only("_id", "profile", "revision"))).map { doc =>
        val row = Stored(collection.name, doc)
        StoredKeys.id(collection, "_id", row.id) -> PublishedAt(row.text("profile"), row.int("revision"))
      }.toMap
    }
  }

  def matchingPublication(unit: ReadUnit, jobs: Vector[StoredJob], sources: Map[UUID, StoredSource]): Set[UUID] = {
    val published = publications(unit, jobs.flatMap(job => sources.get(job.source)).distinctBy(_.id))
    if (published.isEmpty) Set.empty else {
      val profiles = Registry.all(unit).iterator.map(held => held.profile -> held).toMap
      jobs.iterator.filter { job => (for {
        point <- sources.get(job.source).flatMap(_.published)
        stamped <- published.get(point.generation)
        earlier <- profiles.get(stamped.profile)
        current <- profiles.get(job.profile)
      } yield earlier.space != current.space && Registry.identifies(earlier, current)).contains(true) }.map(_.id).toSet
    }
  }

  private def keys(unit: ReadUnit, sources: Vector[StoredJob], profile: String): Map[UUID, StoredJob] =
    if (sources.isEmpty) Map.empty else {
      val selected = Filters.or(sources.map(of => Filters.and(Filters.eq("source", of.source.toString), Filters.eq("revision", of.revision), Filters.eq("profile", profile)))*)
      JobDocs.collection.in(unit).all(Query(selected).hinted(JobDocs.Key.keys)).map(JobDocs.job).map(job => job.source -> job).toMap
    }

  def plan(unit: WriteUnit, admitting: AccountWrites, profiles: IndexProfileCatalog, targets: Map[String, OwnerTarget],
    cleanupBound: Int): Option[(EmbeddingSpaceChange.Record, WriteUnit => Unit)] = {
    val profile = profiles.preferred.profile
    val registry = Registry.all(unit).iterator.map(row => row.profile -> row).toMap ++ profiles.profiles.map { of =>
      of.profile -> StoredProfile(of.profile, of.embedding.id, of.policy.toString, of.descriptor)
    }
    val preferred = registry(profile)
    def identifies(other: String): Boolean = registry.get(other).exists(Registry.identifies(preferred, _))
    val moving = targets.iterator.filter { (_, old) => identifies(old.profile) && registry(old.profile).space != preferred.space }.toVector
      .sortBy(_._1)(using Keys.textOrder)
    if (moving.isEmpty) return None

    val at = unit.now
    val actions = Vector.newBuilder[WriteUnit => Unit]
    def add(writes: JobWrites): Unit = {
      admitting.admit(writes.documents, writes.indexEntries)
      actions += writes.write
    }
    def put(before: Option[StoredJob], after: StoredJob): Unit =
      add(JobWrites(1L, before.fold(JobDocs.collection.entries)(JobDocs.changeEntries(_, after)).toLong, JobDocs.put(_, after)))

    admitting.admit(1L + moving.size, SpaceChanges.collection.entries + moving.size.toLong * Targets.collection.entries)
    val ended = mutable.LinkedHashMap.empty[UUID, StoredJob]
    val reused = mutable.LinkedHashMap.empty[UUID, StoredJob]
    var queued = 0
    var carried = 0
    var continuing = 0
    moving.foreach { (owner, old) =>
      Check(old.epoch < Long.MaxValue, "internal", "owner target epoch overflow")
      actions += (Targets.put(_, owner, OwnerTarget(profile, old.epoch + 1)))
      def read(after: Option[String]): Vector[StoredJob] = {
        val owned = JobDocs.owned(Seq(owner))
        val filter = after.fold(owned.filter)(tail => Filters.and(owned.filter, Filters.gt("_id", tail)))
        JobDocs.collection.in(unit).all(owned.copy(filter = filter).limited(Page)).map(JobDocs.job)
      }
      var page = read(None)
      while (page.nonEmpty) {
        val sources = Sources.all(unit, page.map(_.source)).filter((_, source) => source.owner == owner && !source.tombstone)
        val live = page.filter(job => job.profile != profile && sources.contains(job.source))
        val atHead = live.filter(job => job.profile == old.profile && sources(job.source).head == job.revision)
        val published = publications(unit, atHead.map(job => sources(job.source)))
        def publication(job: StoredJob): Option[PublishedAt] =
          sources(job.source).published.flatMap(point => published.get(point.generation)).filter(_.revision == job.revision)
        val making = atHead.filter { job =>
          val held = publication(job)
          !held.exists(_.profile == profile) && (job.state != JobState.Complete || held.exists(of => identifies(of.profile)))
        }
        val destinations = keys(unit, making, profile)
        live.foreach { job =>
          if (job.unfinished) {
            put(Some(job), job.superseded.copy(error = Some(EmbeddingSpaceChange.superseded), fence = Math.addExact(job.fence, 1L), run = UUID.randomUUID(), lane = None, prefix = None))
            ended(job.id) = job
          } else if (job.state == JobState.Failed && job.revision == sources(job.source).head) {
            put(Some(job), job.copy(run = UUID.randomUUID(), lane = None, prefix = None))
          }
        }
        making.foreach { job =>
          val carry = job.state == JobState.Failed && !publication(job).exists(of => identifies(of.profile))
          val before = destinations.get(job.source)
          val next = StoredJob(before.fold(UUID.randomUUID())(_.id), job.source, owner, job.revision, profile,
            if (carry) JobState.Failed else JobState.Queued, before.fold(0L)(was => Math.addExact(was.fence, 1L)), UUID.randomUUID(),
            if (carry) job.attempts else 0, None, if (carry) job.error else None, if (carry) job.failureStage else None, 0, None, 0L, 0L,
            Some(if (job.unfinished) job.waitingSince.getOrElse(at) else at), Some(!job.unfinished || job.bulk.contains(true)), 0, 0L)
          put(before, next)
          before.foreach(was => reused(was.id) = was)
          if (carry) carried += 1 else queued += 1
          if (job.state != JobState.Complete) {
            add(ContinuedRuns.link(job.source, next.id -> next.run, job.id -> job.run))
            continuing += 1
          }
        }
        page = if (page.size == Page) read(Some(page.last.id.toString)) else Vector.empty
      }
    }

    // First replace any old job-wide tickets; subsequent drain work must never name a newly reactivated job ID.
    WindowLeftovers.detaching(unit, reused.keySet.toSet)(add)
    val combined = ended.toMap ++ reused
    var chains = 0
    var room = cleanupBound
    // Windows of a still-held head may be of any retry budget (or an earlier run). Skip scopes already owed to
    // the exact deferred drain. Use the existing exact writer for each other occupied scope, with one inline budget.
    combined.keysIterator.toVector.sortBy(_.toString).grouped(Windows.JobsAsked).foreach { jobs =>
      val ranges = jobs.map(id => Keys.under(Keys.id(id)))
      val query = Query(Filters.or(ranges*)).sorted(StoredKeys.ascending)
      var current = Option.empty[(UUID, UUID, Long)]
      var dropping = false
      Windows.collection.in(unit).foreach(query) { doc =>
        val window = Windows.window(doc)
        val scope = (window.job, window.run, window.epoch)
        if (!current.contains(scope)) {
          current = Some(scope)
          val key = Keys.of(Keys.id(window.job), Keys.id(window.run), Keys.number(window.epoch))
          val alreadyEnded = EndedWindows.collection.in(unit).get(key).nonEmpty
          dropping = !alreadyEnded && ended.contains(window.job)
          if (!alreadyEnded) {
            val exact = combined(window.job).copy(run = window.run, retryEpoch = window.epoch)
            val cleanup = EndedWindows.ending(unit, Seq(exact), room)
            add(cleanup)
            room -= math.min(room.toLong, cleanup.documents).toInt
          }
        }
        if (dropping && window.partial.nonEmpty) chains = Math.addExact(chains, 1)
      }
    }
    val record = EmbeddingSpaceChange.Record(at, profile, preferred.space, moving.iterator.map(_._2.profile).toSet.size, moving.size,
      ended.size, queued, carried, continuing, chains)
    val staged = actions.result()
    Some(record -> { (write: WriteUnit) =>
      staged.foreach(_(write))
      SpaceChanges.append(write, record)
    })
  }
}
