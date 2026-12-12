package chronicle.storage.mongodb

import chronicle.{Check, Claim, ClaimRule, DomainError, IndexProfileCatalog, OwnerProfileSwitch, OwnerReindex, OwnerReindexOutcome, OwnerReindexPreview, OwnerTarget, Wire}
import chronicle.api.{JobState, ReindexStatusResult}
import com.mongodb.client.model.{Accumulators, Aggregates, Filters}
import io.circe.Json
import java.util.UUID
import ponygirls.mongodb.{Doc, Index, Query, ReadUnit, Stored, WriteUnit}

private[mongodb] final class MongoOwnerReindex(storage: StorageUnits, profiles: IndexProfileCatalog) extends OwnerReindex {
  import Rebuilds.*

  def preview(owner: String): OwnerReindexPreview = storage.reading(view => preview(view, owner))
  def apply(owner: String, request: UUID, profile: String, hash: String, confirm: Boolean): OwnerReindexOutcome = storage.writing { view =>
    rebuild(view, new AccountWrites(view, storage.limits.unit), owner, request, profile, hash, confirm)
  }
  def status(owner: String, request: UUID): ReindexStatusResult = storage.reading(view => status(view, owner, request))
  def completed(owner: String): Boolean = storage.reading { view =>
    enabled(view, owner)
    requests.in(view).first(Query(Filters.eq("owner", owner)).sorted(Doc("created" -> Doc.int(-1), "request" -> Doc.int(-1))))
      .exists { row =>
        val request = uuid(requests, Stored(requests.name, row), "request")
        val state = status(view, owner, request)
        state.total == state.complete
      }
  }

  private def enabled(view: ReadUnit, owner: String): Unit =
    Check(Users.get(view, owner).exists(_.enabled), "unauthorized", "owner disabled")
  private def target(view: ReadUnit, owner: String): OwnerTarget =
    Targets.get(view, owner).getOrElse(throw DomainError("internal", "missing owner target"))
  private def indexingEpoch(view: ReadUnit, owner: String): Long = {
    val indexing = storage.ownerIndexing(view, owner, None)
    Check(indexing.allowed, "forbidden", "indexing is disabled for this account")
    indexing.epoch
  }
  private def registered(view: ReadUnit, profile: String): StoredProfile = Registry.get(view, profile)
    .getOrElse(throw DomainError("unavailable", "index profile has no verified descriptor"))

  private case class Selection(plan: OwnerReindexPreview, sources: Vector[StoredSource], jobs: Vector[StoredJob])
  private def selected(view: ReadUnit, owner: String, current: OwnerTarget): Selection = {
    val epoch = indexingEpoch(view, owner)
    val destination = profiles.preferred.profile
    registered(view, destination)
    val sources = Sources.owned(view, owner, None).sortBy(_.id.toString)
    val ids = sources.iterator.map(_.id).toSet
    val jobs = JobDocs.read(view, JobDocs.owned(Seq(owner))).filter(job => ids(job.source))
    val digest = java.security.MessageDigest.getInstance("SHA-256")
    def add(text: String): Unit = digest.update(text.getBytes(java.nio.charset.StandardCharsets.UTF_8))
    val version = if (epoch == 0L) "finite-current-rebuild-v1" else s"finite-current-rebuild-v1:indexing-epoch:$epoch"
    add(Json.arr(Json.fromString(version), Json.fromString(owner), Json.fromString(current.profile), Json.fromLong(current.epoch), Json.fromString(destination)).noSpaces)
    sources.foreach { source =>
      val head = Revisions.collection.in(view).first(Query.id(Revisions.key(source.id, source.head)).projected(ContentRows.only("binding")))
        .getOrElse(throw DomainError("internal", "head revision of a live source is missing"))
      val published = source.published.map(p => GenerationDocs.get(view, p.generation, None)
        .getOrElse(throw DomainError("internal", "a published source has no generation")))
      add(Json.arr(Json.fromString(source.id.toString), Json.fromInt(source.head), Json.fromString(Stored(Revisions.collection.name, head).text("binding")),
        published.fold(Json.Null)(p => Json.arr(Json.fromString(p.id.toString), Json.fromString(p.profile), Json.fromInt(p.revision), Json.fromBoolean(p.retired), Json.fromString(p.run.toString)))).noSpaces)
    }
    jobs.foreach { job =>
      add(Json.arr(Json.fromString(job.id.toString), Json.fromString(job.source.toString), Json.fromInt(job.revision), Json.fromString(job.profile),
        Json.fromString(job.state.toString), Json.fromString(job.run.toString), Json.fromLong(job.fence), Json.fromInt(job.attempts),
        job.until.fold(Json.Null)(v => Json.fromLong(Doc.micros(v))), job.error.fold(Json.Null)(Json.fromString),
        job.failureStage.fold(Json.Null)(v => Json.fromString(v.toString)), Json.fromInt(job.completed), job.total.fold(Json.Null)(Json.fromInt)).noSpaces)
    }
    val hash = java.util.HexFormat.of().formatHex(digest.digest())
    Selection(OwnerReindexPreview(current.profile, destination, hash, sources.size.toLong, 0L, sources.size.toLong), sources, jobs)
  }

  def preview(view: ReadUnit, owner: String): OwnerReindexPreview = {
    enabled(view, owner)
    selected(view, owner, target(view, owner)).plan
  }
  def rebuild(view: WriteUnit, changes: AccountWrites, owner: String, request: UUID, profile: String, hash: String, confirm: Boolean): OwnerReindexOutcome = {
    Check(request != null && confirm && hash != null && hash.matches("[0-9a-f]{64}"), "invalid", "valid rebuild selection and explicit confirmation required")
    enabled(view, owner)
    val current = target(view, owner)
    val key = requestKey(owner, request)
    requests.in(view).get(key).map { doc =>
      val row = Stored(requests.name, doc)
      Check(row.text("profile") == profile && row.text("hash") == hash, "conflict", "rebuild request ID bound to another selection")
      val heads = row.long("heads")
      OwnerReindexOutcome(request, profile, heads, heads, 0L, row.long("invalidated"))
    }.getOrElse {
      val selection = selected(view, owner, current)
      val plan = selection.plan
      Check(profile == plan.targetProfile && hash == plan.selectionHash, "conflict", "owner reindex selection changed; preview again")
      Check(current.epoch < Long.MaxValue, "internal", "owner target epoch overflow")
      val epoch = current.epoch + 1
      val existing = selection.jobs.iterator.map(job => (job.source, job.revision, job.profile) -> job).toMap
      val waiting = Some(view.now)
      val jobs = selection.sources.map { source =>
        val job = existing.get((source.id, source.head, profile))
        val run = UUID.randomUUID()
        val next = job.fold(StoredJob(UUID.randomUUID(), source.id, owner, source.head, profile, JobState.Queued, 0L, run, 0, None, None, None,
          0, None, 0L, 0L, waiting, Some(true), 0, 0L))(job => job.copy(state = JobState.Queued, fence = job.fence + (if (job.unfinished) 2L else 1L),
          run = run, attempts = 0, until = None, error = None, failureStage = None, completed = 0, total = None, waitingSince = waiting, bulk = Some(true), consecutive = 0,
          retryEpoch = 0L))
        next -> job.fold(JobDocs.collection.entries)(JobDocs.changeEntries(_, next))
      }
      val nextIds = jobs.iterator.map(_._1.id).toSet
      val unfinished = selection.jobs.filter(_.unfinished)
      val ended = unfinished.filterNot(job => nextIds(job.id)).map(job => job -> job.superseded.copy(error = Some("explicit-rebuild-superseded")))
      val removal = EndedWindows.ending(view, unfinished, storage.limits.jobs.checkpoints.superseded)
      changes.admit(2L + jobs.size * 2L + ended.size + removal.documents,
        requests.entries + Targets.collection.entries + jobs.iterator.map((_, entries) => members.entries.toLong + entries).sum +
          ended.iterator.map((before, after) => JobDocs.changeEntries(before, after).toLong).sum + removal.indexEntries)
      admitRetirements(view, selection.sources, storage.limits.publications, storage.limits.unit)
      Targets.put(view, owner, OwnerTarget(profile, epoch))
      ended.foreach((_, job) => JobDocs.put(view, job))
      removal.write(view)
      jobs.foreach { (job, _) =>
        JobDocs.put(view, job)
        members.in(view).insert(Doc("_id" -> Doc.text(memberKey(key, job.source)), "source" -> Doc.text(job.source.toString), "requestKey" -> Doc.text(key), "job" -> Doc.text(job.id.toString),
          "revision" -> Doc.int(job.revision), "run" -> Doc.text(job.run.toString), "epoch" -> Doc.long(epoch), "profile" -> Doc.text(profile),
          "completed" -> Doc.flag(false), "retired" -> Doc.flag(false)))
      }
      val invalidated = unfinished.count(_.state == JobState.Running).toLong
      requests.in(view).insert(Doc("_id" -> Doc.text(key), "owner" -> Doc.text(owner), "request" -> Doc.text(request.toString), "profile" -> Doc.text(profile),
        "hash" -> Doc.text(hash), "created" -> Doc.instant(view.now), "heads" -> Doc.long(plan.heads), "invalidated" -> Doc.long(invalidated), "purgedComplete" -> Doc.long(0L), "purgedSuperseded" -> Doc.long(0L)))
      OwnerReindexOutcome(request, profile, plan.heads, plan.heads, 0L, invalidated)
    }
  }

  def status(view: ReadUnit, owner: String, request: UUID): ReindexStatusResult = {
    enabled(view, owner)
    val key = requestKey(owner, request)
    val row = requests.in(view).get(key).map(Stored(requests.name, _)).getOrElse(throw DomainError("not-found", "rebuild request not found"))
    val profile = row.text("profile")
    val current = target(view, owner)
    val judged = JobDocs.judged(view)
    val outcomes = members.in(view).all(Query(Keys.under(Keys.text(key)))).map { doc =>
      val member = Stored(members.name, doc)
      if (member.flag("completed")) "complete"
      else {
        val source = Sources.get(view, uuid(members, member, "source"))
        val job = JobDocs.get(view, uuid(members, member, "job"))
        val leases = job.exists(j => ClaimRule.leased(j.state, j.until, judged))
        if (!source.exists(s => !s.tombstone && (s.head == member.int("revision") || leases)) ||
            !job.exists(_.run == uuid(members, member, "run")) || current != OwnerTarget(profile, member.long("epoch"))) "superseded"
        else if (job.exists(_.state == JobState.Failed)) "failed"
        else "pending"
      }
    }
    ReindexStatusResult(request, profile, row.long("heads"), row.long("purgedComplete") + outcomes.count(_ == "complete"),
      row.long("purgedSuperseded") + outcomes.count(_ == "superseded"), outcomes.count(_ == "failed").toLong, outcomes.count(_ == "pending").toLong)
  }

  def switchPlan(view: ReadUnit, owner: String): OwnerProfileSwitch.Preview = {
    enabled(view, owner)
    switchPlan(view, owner, target(view, owner))
  }
  private def switchPlan(view: ReadUnit, owner: String, current: OwnerTarget): OwnerProfileSwitch.Preview = {
    val destination = profiles.preferred.profile
    val space = registered(view, destination).space
    Check(space == profiles.preferred.embedding.id && registered(view, current.profile).space == space, "unavailable", "incompatible embedding space for profile switch")
    val selection = Json.arr(Json.fromString("owner-profile-switch-selection-v1"), Json.fromString(owner), Json.fromString(current.profile),
      Json.fromLong(current.epoch), Json.fromString(destination))
    OwnerProfileSwitch.Preview(owner, current.profile, destination, Wire.hash(selection.noSpaces))
  }
  def switch(view: WriteUnit, changes: AccountWrites, owner: String, request: OwnerProfileSwitch.Apply): Unit = {
    val current = target(view, owner)
    val plan = switchPlan(view, owner, current)
    Check(current.profile != plan.targetProfile && request.targetProfile == plan.targetProfile && request.selectionHash == plan.selectionHash,
      "conflict", "profile switch selection changed or already current")
    Check(current.epoch < Long.MaxValue, "unavailable", "owner target epoch overflow")
    val ending = JobDocs.read(view, JobDocs.owned(Seq(owner))).filter(job => job.unfinished && job.profile != plan.targetProfile &&
      Sources.get(view, job.source).exists(!_.tombstone))
    val removal = EndedWindows.ending(view, ending, storage.limits.jobs.checkpoints.superseded)
    val ended = ending.map(job => job -> job.superseded.copy(error = Some(OwnerProfileSwitch.superseded)))
    changes.admit(1L + ending.size + removal.documents,
      Targets.collection.entries + ended.iterator.map((before, after) => JobDocs.changeEntries(before, after).toLong).sum + removal.indexEntries)
    Targets.put(view, owner, OwnerTarget(plan.targetProfile, current.epoch + 1))
    ended.foreach((_, job) => JobDocs.put(view, job))
    removal.write(view)
  }
}

private[mongodb] object Rebuilds {
  val requests = Collection("ch_rebuilds", Vector(Index("latest", Doc("owner" -> Doc.int(1), "created" -> Doc.int(-1), "request" -> Doc.int(-1)), unique = false)))
  val members = Collection("ch_rebuild_members", Vector(Index("source_epoch", Doc("source" -> Doc.int(1), "epoch" -> Doc.int(1)), unique = false),
    Index("run", Doc("job" -> Doc.int(1), "run" -> Doc.int(1)), unique = true)))
  def requestKey(owner: String, request: UUID): String = Keys.of(Keys.text(owner), Keys.id(request))
  def memberKey(request: String, source: UUID): String = Keys.of(Keys.text(request), Keys.id(source))
  def uuid(collection: Collection, row: Stored, field: String): UUID = ContentRows.uuid(collection, field, row.text(field))
  /** The state of the storage's failure of an owner's mass retry that renews a job under a request id under which
    * a cohort's request of the owner stands (`OwnerRetry.mass`). */
  val RequestHeld = "cohort-request-held"

  /** The cohort of an owner's mass retry: the request's document and a member for each job that the mass retry
    * renewed, `jobs`, each as the apply writes it, in its new run. They are the documents of a rebuild's cohort
    * ([[MongoOwnerReindex.rebuild]] writes its own), which [[MongoOwnerReindex.status]], [[published]] and
    * [[eraseSource]] read: the request with the plan's hash, the renewed jobs as its heads and no invalidated claim;
    * a member neither completed nor retired, at `target`, the owner's target as it stands, which a mass retry does
    * not move. So a source that was renewed before under the same target has another member at this epoch. */
  def renewed(view: WriteUnit, owner: String, request: UUID, target: OwnerTarget, hash: String, jobs: Vector[StoredJob]): Unit = {
    val key = requestKey(owner, request)
    jobs.foreach { job =>
      members.in(view).insert(Doc("_id" -> Doc.text(memberKey(key, job.source)), "source" -> Doc.text(job.source.toString), "requestKey" -> Doc.text(key), "job" -> Doc.text(job.id.toString),
        "revision" -> Doc.int(job.revision), "run" -> Doc.text(job.run.toString), "epoch" -> Doc.long(target.epoch), "profile" -> Doc.text(target.profile),
        "completed" -> Doc.flag(false), "retired" -> Doc.flag(false)))
    }
    requests.in(view).insert(Doc("_id" -> Doc.text(key), "owner" -> Doc.text(owner), "request" -> Doc.text(request.toString), "profile" -> Doc.text(target.profile),
      "hash" -> Doc.text(hash), "created" -> Doc.instant(view.now), "heads" -> Doc.long(jobs.size.toLong), "invalidated" -> Doc.long(0L), "purgedComplete" -> Doc.long(0L), "purgedSuperseded" -> Doc.long(0L)))
  }
  /** Every member of the claim's source at the claim's target, its profile and its epoch. A rebuild gives a source
    * one member, at the epoch that it moves its owner's target to. An owner's mass retry gives the source of each job
    * that it renews one more at the owner's unchanged epoch, which can be 0: a source can have several at one epoch,
    * and what a publication completes and retires is decided over all of them. */
  private def membersAt(view: ReadUnit, claim: Claim): Vector[Stored] =
    members.in(view).all(Query(Filters.and(Filters.eq("source", claim.sessionId.toString), Filters.eq("epoch", Doc.long(claim.targetEpoch)))))
      .map(Stored(members.name, _)).filter(_.text("profile") == claim.profile)
  /** Whether the job in its run is a member at its owner's target: the one member of that job and run stands at
    * the target's epoch and profile. */
  def currentMember(view: ReadUnit, target: OwnerTarget, job: StoredJob): Boolean = target.profile == job.profile && members.in(view)
    .first(Query(Filters.and(Filters.eq("job", job.id.toString), Filters.eq("run", job.run.toString))).projected(ContentRows.only("epoch", "profile")))
    .map(Stored(members.name, _)).exists(row => row.long("epoch") == target.epoch && row.text("profile") == target.profile)
  private def exact(row: Stored, claim: Claim): Boolean = row.text("job") == claim.jobId.toString && row.text("run") == claim.runId.toString
  private def retiring(row: Stored, claim: Claim): Boolean = !row.flag("retired") && row.int("revision") <= claim.revision
  // Exact run identity is independent of the target epoch, and is asked at every epoch: a rebuild's member stands
  // above epoch zero, and the member that an owner's mass retry makes of a job stands at its owner's unchanged
  // epoch, which is zero for an owner whose target nothing has moved.
  def exact(view: ReadUnit, claim: Claim): Boolean = members.in(view)
    .first(Query(Filters.and(Filters.eq("job", claim.jobId.toString), Filters.eq("run", claim.runId.toString))).projected(ContentRows.only("_id"))).nonEmpty
  def requiresRoot(view: ReadUnit, claim: Claim): Boolean = exact(view, claim) || membersAt(view, claim).exists(retiring(_, claim))

  /** Keep aggregate rebuild history without retaining a purged source's cohort link. */
  def eraseSource(view: WriteUnit, source: UUID, bounds: UnitBounds): Boolean = members.in(view)
    .first(Query(Filters.eq("source", source.toString))).exists { doc =>
      val member = Stored(members.name, doc)
      val bucket = if (member.flag("completed")) "purgedComplete" else "purgedSuperseded"
      bounds.admit(2, requests.entries + members.entries)
      Check(requests.in(view).update(Filters.eq("_id", member.text("requestKey")), Doc("$inc" -> Doc(bucket -> Doc.long(1L)))),
        "internal", "a cohort member has no rebuild request")
      members.in(view).delete(member.id)
      true
    }

  private val Source = "source"
  private val RetirementCount = "publications"
  private val SourcesPerStatement = 1000
  private def unretired = Filters.and(Filters.gte("version", Doc.int(0)), Filters.eq("retired", false))
  private def priorPublications(claim: Claim) = Filters.and(Filters.eq(Source, claim.sessionId.toString), unretired)
  val retirementEntries: Int = GenerationDocs.collection.entries + Leftovers.collection.entries

  /** A rebuild that cannot retire one of its members' pins must not queue any member. The largest count in each
    * batch is sufficient: the same monotone budget applies to every source's eventual retiring switch. */
  def admitRetirements(view: ReadUnit, sources: Vector[StoredSource], limits: PublicationLimits, bounds: UnitBounds): Unit =
    sources.iterator.map(_.id.toString).grouped(SourcesPerStatement).foreach { batch =>
      val largest = GenerationDocs.collection.in(view).aggregate(Seq(
        Aggregates.`match`(Filters.and(Filters.in(Source, batch*), unretired)),
        Aggregates.group(s"$$$Source", Accumulators.sum(RetirementCount, Doc.long(1L))),
        Aggregates.sort(Doc(RetirementCount -> Doc.int(-1))), Aggregates.limit(1)), None)
      // A rebuild gives each of its sources one member at its new epoch: that one is what the source's switch writes.
      largest.headOption.foreach(row =>
        Publication.admitRetirement(Stored(GenerationDocs.collection.name, row).long(RetirementCount), members = 1L, limits, bounds))
    }

  /** A mass retry that cannot retire the pins of one of the sources whose job it renews must not queue any job, as
    * a rebuild must not ([[admitRetirements]]). The publication of a renewed job is a root that retires its source's
    * earlier publications and writes, with the job's own member, every member of the source at `target` that still
    * waits for its retirement: the renewed job is of its source's head, so each of them waits at its revision or an
    * earlier one. The reservation of each source's switch is admitted here by its own two numbers, since a source
    * with the most earlier publications need not be the one with the most waiting members: two statements for
    * every [[SourcesPerStatement]] sources. A source without an earlier publication and without another member that
    * waits has no reservation ([[Publication.admitRetirement]]): the publication of its renewed job retires nothing
    * and writes the job's own member alone, an ordinary root's switch with one document more, which is checked at
    * that switch as every publication's is. */
  def admitRenewals(view: ReadUnit, sources: Vector[UUID], target: OwnerTarget, limits: PublicationLimits, bounds: UnitBounds): Unit =
    sources.iterator.map(_.toString).grouped(SourcesPerStatement).foreach { batch =>
      val older = GenerationDocs.collection.in(view).aggregate(Seq(
        Aggregates.`match`(Filters.and(Filters.in(Source, batch*), unretired)),
        Aggregates.group(s"$$$Source", Accumulators.sum(RetirementCount, Doc.long(1L)))), None)
        .map(Stored(GenerationDocs.collection.name, _)).map(row => row.id -> row.long(RetirementCount)).toMap
      val waiting = members.in(view).all(Query(Filters.and(Filters.in(Source, batch*), Filters.eq("epoch", Doc.long(target.epoch)))).projected(ContentRows.only(Source, "profile", "retired")))
        .map(Stored(members.name, _)).filter(row => row.text("profile") == target.profile && !row.flag("retired")).groupMapReduce(_.text(Source))(_ => 1L)(_ + _)
      batch.foreach(source => Publication.admitRetirement(older.getOrElse(source, 0L), members = 1L + waiting.getOrElse(source, 0L), limits, bounds))
    }

  /** What [[published]] will write for the cohorts at the switch of the claim's publication, as far as it is known
    * before the publication: `members`, the members of the claim's source that it completes or retires, and
    * `publications`, the source's earlier publications, which it retires where one of those members waits for
    * its retirement. */
  final case class Retirement(members: Long, publications: Long)
  private def completing(row: Stored, claim: Claim): Boolean = exact(row, claim) && !row.flag("completed")
  def retirement(view: ReadUnit, claim: Claim): Retirement = {
    val rows = membersAt(view, claim)
    Retirement(rows.count(row => completing(row, claim) || retiring(row, claim)).toLong,
      if (rows.exists(retiring(_, claim))) GenerationDocs.collection.in(view).count(priorPublications(claim), None) else 0L)
  }

  /** The cohorts' part of a switch, decided over every member of the claim's source at the claim's target.
    * Completion is of the one member of the claim's job and run. Retirement is of the source: every member that
    * still waits for it at the claim's revision or an earlier one is fulfilled by this publication, whichever job
    * publishes, and where there is one the publication must be a root and the source's earlier publications are
    * retired, once. Each member that is written is one document of the unit. */
  def published(view: ReadUnit, claim: Claim, root: Boolean): JobWrites = {
    val rows = membersAt(view, claim)
    val completed = rows.filter(completing(_, claim)).map(_.id).toSet
    val retired = rows.filter(retiring(_, claim)).map(_.id).toSet
    val written = rows.filter(row => completed(row.id) || retired(row.id))
    if (written.isEmpty) JobWrites.none
    else {
      Check(retired.isEmpty || root, "internal", "an explicit rebuild's publication is not a root of its lineage")
      val older = if (retired.nonEmpty) GenerationDocs.collection.in(view).all(Query(priorPublications(claim))
        .projected(ContentRows.only("_id", "format"))).map { doc =>
          val stored = Stored(GenerationDocs.collection.name, doc)
          ContentRows.uuid(GenerationDocs.collection, "_id", stored.id) -> stored.text("format")
        } else Vector.empty
      JobWrites(written.size + older.size * 2L, written.size.toLong * members.entries + older.size.toLong * retirementEntries, write => {
        older.foreach { (id, format) =>
          GenerationDocs.mark(write, id, format, retired = true)
          Leftovers.put(write, Leftover.Rebuilt(claim.sessionId, id))
        }
        written.foreach { row =>
          members.in(write).update(Filters.eq("_id", row.id), Doc("$set" -> Doc("completed" -> Doc.flag(completed(row.id) || row.flag("completed")),
            "retired" -> Doc.flag(retired(row.id) || row.flag("retired")))))
        }
      })
    }
  }
}
