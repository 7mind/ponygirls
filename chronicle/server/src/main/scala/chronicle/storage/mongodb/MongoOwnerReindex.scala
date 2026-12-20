package chronicle.storage.mongodb

import chronicle.{Check, Claim, ClaimRule, DomainError, IndexProfileCatalog, OwnerProfileSwitch, OwnerReindex, OwnerReindexOutcome, OwnerReindexPreview, OwnerTarget, Wire}
import chronicle.api.{JobState, ReindexStatusResult}
import com.mongodb.client.model.Filters
import io.circe.Json
import java.util.UUID
import ponygirls.mongodb.{Doc, Index, Query, ReadUnit, Stored, WriteUnit}

private[mongodb] final class MongoOwnerReindex(storage: StorageUnits, profiles: IndexProfileCatalog) extends OwnerReindex {
  import MongoTransferWorkCohortsRows.{Request, bind, broken, memberDocument, requestDocument}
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
        published.fold(Json.Null)(p => Json.arr(Json.fromString(p.id.toString), Json.fromString(p.profile), Json.fromInt(p.revision), Json.fromBoolean(p.retired),
          p.publishingRun.fold(Json.Null)(run => Json.fromString(run.toString))))).noSpaces)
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
      val row = readRequest(doc)
      Check(row.outcome.targetProfile == profile && row.hash == hash, "conflict", "rebuild request ID bound to another selection")
      row.outcome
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
          retryEpoch = 0L, lane = None, prefix = None))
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
      selection.sources.zip(jobs).foreach { (source, entry) =>
        val job = entry._1
        JobDocs.put(view, job)
        members.in(view).insert(memberDocument(captured(owner, request, OwnerTarget(profile, epoch), job, source)))
      }
      val invalidated = unfinished.count(_.state == JobState.Running).toLong
      val outcome = OwnerReindexOutcome(request, profile, plan.heads, plan.heads, 0L, invalidated)
      requests.in(view).insert(requestDocument(Request(owner, request, profile, hash, view.now, outcome, 0L, 0L)))
      outcome
    }
  }

  def status(view: ReadUnit, owner: String, request: UUID): ReindexStatusResult = {
    enabled(view, owner)
    val key = requestKey(owner, request)
    val row = requests.in(view).get(key).map(readRequest).getOrElse(throw DomainError("not-found", "rebuild request not found"))
    val current = target(view, owner)
    val judged = JobDocs.judged(view)
    val outcomes = members.in(view).all(Query(Keys.under(Keys.text(key)))).map { doc =>
      val member = bind(readMember(doc), row.binding)
      if (member.completion.fulfilled) "complete"
      else {
        val source = Sources.get(view, member.source)
        if (source.exists(_.owner != owner)) broken(members, "source")
        source.filterNot(_.tombstone) match {
          case None => "superseded"
          case Some(live) =>
            val job = JobDocs.get(view, member.job)
            job.foreach(checkJob(member, _))
            val leases = job.exists(j => ClaimRule.leased(j.state, j.until, judged))
            if ((live.head != member.revision && !leases) || !job.exists(_.run == member.run) || current != OwnerTarget(row.profile, member.epoch)) "superseded"
            else if (job.exists(_.state == JobState.Failed)) "failed"
            else "pending"
        }
      }
    }
    val total = row.purgedComplete + row.purgedSuperseded + outcomes.size.toLong
    ReindexStatusResult(request, row.profile, total, row.purgedComplete + outcomes.count(_ == "complete"),
      row.purgedSuperseded + outcomes.count(_ == "superseded"), outcomes.count(_ == "failed").toLong, outcomes.count(_ == "pending").toLong)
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

  import MongoTransferWorkCohortsRows.{Binding, Member, PublicationId, Request, bind, broken, memberDocument, readBinding, requestDocument}
  export MongoTransferWorkCohortsRows.{insertingMember, insertingRequest, readMember, readRequest}

  def checkJob(row: Member, job: StoredJob): Unit = {
    if (row.job != job.id || row.source != job.source || row.owner != job.owner || row.revision != job.revision || row.profile != job.profile)
      broken(members, "job")
  }
  def captured(owner: String, request: UUID, target: OwnerTarget, job: StoredJob, source: StoredSource): Member = {
    if (source.id != job.source || source.owner != owner || source.tombstone || job.profile != target.profile) broken(members, "source")
    Member(owner, request, source.id, job.revision, job.id, job.run, target.epoch, target.profile, PublicationId.Recorded(source.published.map(_.generation)),
      PublicationId.Recorded(None), PublicationId.Recorded(None))
  }

  /** A renewal names the actual source pointer at the unchanged epoch, including epoch zero. A mass retry
    * without renewals does not call this writer and creates no cohort. */
  def renewed(view: WriteUnit, owner: String, request: UUID, target: OwnerTarget, hash: String, jobs: Vector[StoredJob]): Unit = {
    val sources = Sources.all(view, jobs.map(_.source))
    jobs.foreach { job =>
      val source = sources.getOrElse(job.source, broken(members, "source"))
      members.in(view).insert(memberDocument(captured(owner, request, target, job, source)))
    }
    val heads = jobs.size.toLong
    val outcome = OwnerReindexOutcome(request, target.profile, heads, heads, 0L, 0L)
    requests.in(view).insert(requestDocument(Request(owner, request, target.profile, hash, view.now, outcome, 0L, 0L)))
  }

  private def parent(view: ReadUnit, row: Member): Binding =
    requests.in(view).first(Query.id(row.parent).projected(ContentRows.only("owner", "request", "profile"))).map(readBinding)
      .getOrElse(broken(members, "requestKey"))

  /** Several requests can have members at a source's same epoch. The request's selected profile, not
    * the receipt profile or today's target, binds the stored member to that epoch. */
  private def at(view: ReadUnit, source: UUID, target: OwnerTarget): Vector[Member] = {
    val parents = scala.collection.mutable.Map.empty[String, Binding]
    members.in(view).all(Query(Filters.and(Filters.eq("source", source.toString), Filters.eq("epoch", Doc.long(target.epoch)))))
      .map { doc =>
        val row = readMember(doc)
        bind(row, parents.getOrElseUpdate(row.parent, parent(view, row)))
      }.filter(_.profile == target.profile)
  }
  private def membersAt(view: ReadUnit, claim: Claim): Vector[Member] =
    at(view, claim.sessionId, OwnerTarget(claim.profile, claim.targetEpoch)).map { row =>
      if (row.owner != claim.owner) broken(members, "source")
      row
    }
  private def byRun(view: ReadUnit, job: UUID, run: UUID): Option[Member] = members.in(view)
    .first(Query(Filters.and(Filters.eq("job", job.toString), Filters.eq("run", run.toString)))).map { doc =>
      val row = readMember(doc)
      bind(row, parent(view, row))
    }
  def currentMember(view: ReadUnit, target: OwnerTarget, job: StoredJob): Boolean = target.profile == job.profile &&
    byRun(view, job.id, job.run).exists { row => checkJob(row, job); row.epoch == target.epoch }

  private def exact(row: Member, claim: Claim): Boolean = row.job == claim.jobId && row.run == claim.runId
  private def retiring(row: Member, claim: Claim): Boolean = !row.retirement.fulfilled && row.revision <= claim.revision
  // Exact run identity affects root/reuse independently of target epoch, including epoch zero.
  def exact(view: ReadUnit, claim: Claim): Boolean = byRun(view, claim.jobId, claim.runId).exists { row =>
    if (row.owner != claim.owner || row.source != claim.sessionId || row.revision != claim.revision || row.profile != claim.profile) broken(members, "job")
    true
  }
  def requiresRoot(view: ReadUnit, claim: Claim): Boolean = exact(view, claim) || membersAt(view, claim).exists(retiring(_, claim))

  /** Keep aggregate rebuild history without retaining a purged source's cohort link. */
  def eraseSource(view: WriteUnit, source: UUID, bounds: UnitBounds): Boolean = members.in(view)
    .first(Query(Filters.eq("source", source.toString))).exists { doc =>
      val row = readMember(doc)
      val request = requests.in(view).get(row.parent).map(readRequest).getOrElse(broken(members, "requestKey"))
      bind(row, request.binding)
      val bucket = if (row.completion.fulfilled) "purgedComplete" else "purgedSuperseded"
      if (request.purgedComplete + request.purgedSuperseded >= request.outcome.heads) broken(requests, bucket)
      bounds.admit(2, requests.entries + members.entries)
      Check(requests.in(view).update(Filters.eq("_id", row.parent), Doc("$inc" -> Doc(bucket -> Doc.long(1L)))),
        "internal", "a cohort member has no rebuild request")
      members.in(view).delete(row.id)
      true
    }

  val retirementEntries: Int = GenerationDocs.collection.entries + Leftovers.collection.entries
  private final case class Pin(id: UUID, format: Option[String], flat: Boolean)

  /** Use the publication codec's eligibility for both forms. The held-type predicate just discards staged
    * rows before fetching candidates. An admitted retirement can never write more than two rows per pin. */
  private def prior(view: ReadUnit, source: UUID, bounds: UnitBounds, switching: Option[UUID], checkedPrevious: Option[StoredGeneration]): Vector[Pin] = {
    val pins = GenerationDocs.collection
    val select = Filters.and(Filters.eq("source", source.toString), Filters.eq("retired", false), Filters.`type`(GenerationDocs.HeldField, org.bson.BsonType.DOCUMENT))
    val eligible = switching.fold(select)(id => Filters.and(select, Filters.ne("_id", id.toString)))
    val maximum = math.min(bounds.documents / 2, bounds.indexEntries / retirementEntries)
    val found = pins.in(view).all(Query(eligible).hinted(GenerationDocs.BySource.keys).projected(ContentRows.only("format", "version", "lineage")).limited(maximum + 1))
    bounds.admit(found.size * 2L, found.size.toLong * retirementEntries)
    found.map { doc =>
      val row = Stored(pins.name, doc)
      val id = ContentRows.uuid(pins, "_id", row.id)
      val previous = checkedPrevious.filter(_.id == id)
      val published = previous.fold(GenerationDocs.ownsPublishedPayload(view, id).contains(true))(_.published)
      if (!published) broken(pins, GenerationDocs.HeldField)
      Pin(id, row.textOption("format"), row.intOption("version").isEmpty && row.textOption("lineage").isEmpty)
    }
  }

  /** Both admissions run before any cohort writes, and count the same published pins as the switch. */
  def admitRetirements(view: ReadUnit, sources: Vector[StoredSource], limits: PublicationLimits, bounds: UnitBounds): Unit =
    sources.foreach { source =>
      val older = prior(view, source.id, bounds, None, None).size.toLong
      Publication.admitRetirement(older, members = 1L, limits, bounds)
    }

  def admitRenewals(view: ReadUnit, sources: Vector[UUID], target: OwnerTarget, limits: PublicationLimits, bounds: UnitBounds): Unit =
    sources.foreach { source =>
      val older = prior(view, source, bounds, None, None).size.toLong
      val waiting = at(view, source, target).count(row => !row.retirement.fulfilled)
      Publication.admitRetirement(older, members = 1L + waiting, limits, bounds)
    }

  final case class Retirement(members: Long, publications: Long)
  private def completing(row: Member, claim: Claim): Boolean = exact(row, claim) && row.revision == claim.revision && !row.completion.fulfilled
  def retirement(view: ReadUnit, claim: Claim): Retirement = {
    val rows = membersAt(view, claim)
    Retirement(rows.count(row => completing(row, claim) || retiring(row, claim)).toLong,
      if (rows.exists(retiring(_, claim))) prior(view, claim.sessionId, UnitBounds.production, None, None).size.toLong else 0L)
  }

  /** Exact completion and revision-or-later retirement are separate, write-once historical witnesses.
    * The switch owns both the new ID and the checked pointer it replaces, even for an unversioned pin. */
  def published(view: ReadUnit, claim: Claim, root: Boolean, generation: UUID, previous: Option[StoredGeneration]): JobWrites = {
    val rows = membersAt(view, claim)
    val written = rows.flatMap { row =>
      val complete = completing(row, claim)
      val retire = retiring(row, claim)
      Option.when(complete || retire)(row.copy(
        completion = if (complete) PublicationId.Recorded(Some(generation)) else row.completion,
        retirement = if (retire) PublicationId.Recorded(Some(generation)) else row.retirement))
    }
    if (written.isEmpty) JobWrites.none
    else {
      val retires = rows.exists(retiring(_, claim))
      Check(!retires || root, "internal", "an explicit rebuild's publication is not a root of its lineage")
      val older = if (retires) prior(view, claim.sessionId, UnitBounds.production, Some(generation), previous) else Vector.empty
      JobWrites(written.size + older.size * 2L, written.size.toLong * members.entries + older.size.toLong * retirementEntries, write => {
        older.foreach { pin =>
          if (pin.flat) GenerationDocs.retireFlat(write, pin.id, pin.format)
          else GenerationDocs.mark(write, pin.id, pin.format, retired = true)
          Leftovers.put(write, Leftover.Rebuilt(claim.sessionId, pin.id))
        }
        written.foreach { row => members.in(write).put(memberDocument(row)) }
      })
    }
  }
}
