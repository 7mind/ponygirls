package chronicle.storage.clickhouse

import chronicle.{Check, DomainError, IndexProfileCatalog, IndexProfiles, OwnerProfileSwitch, OwnerTarget, StorageFailure, StorageFailureClass, Wire}
import chronicle.api.JobState
import io.circe.Json
import java.nio.charset.StandardCharsets.UTF_8
import java.util.UUID
import ponygirls.clickhouse.{Parameter, ReadLimits, ReadView, SnapshotQuery, SnapshotTable, WriteView}

private[clickhouse] final class ClickHouseProfileSwitch(catalog: IndexProfileCatalog) extends OwnerProfileSwitchHandler {
  import ChronicleKinds.{Job, JobBy, JobQ, Partial, Profile, Space, SrcBy, Target}
  import OwnerOperationChange.{Delete, Put}

  private val SelectionVersion = "owner-profile-switch-selection-v1"
  private val PageRows = ReadLimits.MaxKeys
  // Only ASCII UUIDs, fixed-width numbers and field names, or a fixed-format partial key, travel in these pages.
  private val LocatorBytes = 256L
  private final case class Selected(id: UUID, source: UUID, revision: Long, state: Long, fence: Long, bodyBytes: Long)

  private def target(view: ReadView, owner: String, missing: String): OwnerTarget = {
    Check(Users.get(view, owner).exists(_.enabled), "unauthorized", "owner disabled")
    view.get(Target.name, Target.key(owner)).map(TargetRow.value(_)._2)
      .getOrElse(throw DomainError(missing, "missing owner target profile"))
  }

  private def selection(view: ReadView, owner: String, current: OwnerTarget): OwnerProfileSwitch.Preview = {
    def unavailable = DomainError("unavailable", "index profile has no verified descriptor")
    val preferred = catalog.preferred
    val profiles = Vector(current.profile, preferred.profile).distinct
    Check(profiles.forall(Keys.fits), "unavailable", "index profile has no verified descriptor")
    // A few descriptors that fit separately need not fit the stricter aggregate getAll answer limit.
    val registered = profiles.map { profile =>
      val row = view.get(Profile.name, Profile.key(profile)).getOrElse(throw unavailable)
      profile -> ProfileRow.value(row).space
    }.toMap
    val spaces = registered.valuesIterator.toVector.distinct
    Check(spaces.forall(Keys.fits), "unavailable", "index profile has no verified descriptor")
    spaces.foreach { space =>
      val row = view.get(Space.name, Space.key(space)).getOrElse(throw unavailable)
      val descriptor = io.circe.parser.parse(row.body).getOrElse(throw unavailable)
      IndexProfiles.verifiedSpace(space, descriptor)
    }
    val space = registered(preferred.profile)
    Check(space == preferred.embedding.id && registered(current.profile) == space,
      "unavailable", "incompatible embedding space for profile switch")
    val selected = Json.arr(Json.fromString(SelectionVersion), Json.fromString(owner), Json.fromString(current.profile),
      Json.fromLong(current.epoch), Json.fromString(preferred.profile))
    OwnerProfileSwitch.Preview(owner, current.profile, preferred.profile, Wire.hash(selected.noSpaces))
  }

  def plan(view: ReadView, owner: String): OwnerProfileSwitch.Preview = selection(view, owner, target(view, owner, "internal"))

  def apply(view: WriteView, owner: String, request: OwnerProfileSwitch.Apply): Unit =
    applyWithCompanions(view, owner, request, Iterator.empty)

  /** The caller supplies the actual final companion versions it will write (or has buffered), not placeholder receipt
    * sizes. This method neither writes those rows nor decides replay. The engine still sizes the whole final block. */
  def applyWithCompanions(view: WriteView, owner: String, request: OwnerProfileSwitch.Apply,
      finalChanges: Iterator[OwnerOperationChange]): Unit = {
    val current = target(view, owner, "unavailable")
    val plan = selection(view, owner, current)
    Check(current.profile != plan.targetProfile && request.targetProfile == plan.targetProfile && request.selectionHash == plan.selectionHash,
      "conflict", "profile switch selection changed or already current")
    Check(current.epoch < Long.MaxValue, "unavailable", "owner target epoch overflow")
    val next = Put(TargetRow.row(owner -> OwnerTarget(plan.targetProfile, Math.incrementExact(current.epoch))))
    val draft = Vector.newBuilder[OwnerOperationChange]
    val changes = Iterator.single(next) ++ obsolete(view, owner, plan.targetProfile).flatMap { selected =>
      canonical(view, owner, plan.targetProfile, selected).grouped(SnapshotTable.MaxPrefixes).flatMap { jobs =>
        jobs.iterator.flatMap { job =>
          if (job.fence == Long.MaxValue) throw StorageFailure(StorageFailureClass.Fault, Some("profile-switch-fence"),
            new ArithmeticException("profile switch job fence overflow"))
          val ended = job.superseded.copy(error = Some(OwnerProfileSwitch.superseded), kept = false)
          JobRows.rows(ended).iterator.map(Put.apply) ++ Iterator.single(Delete(JobQ.name, JobQ.key(job.id)))
        } ++ partials(view, jobs.filter(_.kept)).map(key => Delete(Partial.name, key))
      }
    }
    // Measurement consumes the draft lazily, so both enumerations stop at the first unfit change. No staging, puts,
    // or deletes of the switch have happened even if the caller catches that refusal inside its writer.
    OwnerOperationBudget.requireFits(view.unitLimits, finalChanges ++ changes.map { change => draft += change; change })
    draft.result().foreach {
      case Put(row) => view.put(row)
      case Delete(kind, key) => view.delete(kind, key)
    }
  }

  private def pages[A](view: ReadView)(first: String)(read: (String, Long) => Vector[A])(key: A => String): Iterator[Vector[A]] = {
    val size = (view.maxAnswerBytes / LocatorBytes).min(PageRows.toLong).max(1L)
    Iterator.iterate(read(first, size)) { previous =>
      if (previous.size.toLong == size) read(key(previous.last), size) else Vector.empty
    }.takeWhile(_.nonEmpty)
  }

  private def obsolete(view: ReadView, owner: String, destination: String): Iterator[Vector[Selected]] = {
    val prefix = JobBy.prefix(owner)
    val tables = List(SnapshotTable("jobs", JobBy.name, prefix), SnapshotTable("heads", SrcBy.name, SrcBy.prefix(owner)))
    val queued = JobRows.state(JobState.Queued)
    val running = JobRows.state(JobState.Running)
    pages(view)(prefix) { (after, size) =>
      view.select(SnapshotQuery(s"""SELECT substring(j.key, -36) AS id, j.s2 AS source, j.n1 AS state,
        JSONExtractInt(j.body, 'revision') AS revision, JSONExtractInt(j.body, 'fence') AS fence, length(j.body) AS body_bytes
        FROM jobs AS j ALL INNER JOIN heads AS h ON j.s2 = substring(h.key, -36)
        WHERE j.key > {after:String} AND j.n1 IN ($queued, $running) AND JSONExtractString(j.body, 'profile') != {destination:String}
        ORDER BY j.key LIMIT {size:UInt64}""", tables,
        List("after" -> Parameter.Text(after), "destination" -> Parameter.Text(destination), "size" -> Parameter.Whole(size)))) { row =>
        Selected(Stored.id(JobBy, row.text("id")), Stored.id(JobBy, row.text("source")), row.whole("revision"), row.whole("state"),
          row.whole("fence"), row.whole("body_bytes"))
      }
    }(selected => JobBy.key(owner, selected.id))
  }

  private def canonical(view: ReadView, owner: String, destination: String, selected: Vector[Selected]): Iterator[StoredJob] = {
    val limit = ReadLimits.of(view.maxAnswerBytes)
    val ownerBytes = owner.getBytes(UTF_8).length.toLong
    val pending = selected.iterator.buffered
    def weight(row: Selected): Long = Measure.deletion(Job.name, Job.key(row.id)) + row.bodyBytes + ownerBytes + row.source.toString.length
    Iterator.unfold(()) { _ => Option.when(pending.hasNext) {
      val batch = Vector.newBuilder[Selected]
      var remaining = limit.answerBytes
      var count = 0
      while (pending.hasNext && count < limit.keys && weight(pending.head) <= remaining) {
        val row = pending.next()
        batch += row
        remaining -= weight(row)
        count += 1
      }
      val keys = if (count == 0) Vector(pending.next()) else batch.result()
      val found = if (count == 0) Vector(view.get(Job.name, Job.key(keys.head.id)))
        else view.getAll(keys.map(row => Job.name -> Job.key(row.id)), Nil).rows
      val jobs = keys.zip(found).map { (index, row) =>
        val job = JobRows.value(Job, row.getOrElse(Stored.broken(Job)).body)
        if (job.id != index.id || job.owner != owner || job.source != index.source || job.revision.toLong != index.revision ||
            JobRows.state(job.state) != index.state || job.fence != index.fence || !job.unfinished || job.profile == destination) Stored.broken(JobBy)
        job
      }
      jobs -> ()
    }}.flatten
  }

  private def partials(view: ReadView, jobs: Seq[StoredJob]): Iterator[String] = if (jobs.isEmpty) Iterator.empty else {
    val prefixes = jobs.iterator.map(job => Partial.prefix(job.id)).toList
    val table = SnapshotTable.under("partials", Partial.name, prefixes)
    pages(view)("") { (after, size) =>
      view.select(SnapshotQuery("SELECT key FROM partials WHERE key > {after:String} ORDER BY key LIMIT {size:UInt64}",
        List(table), List("after" -> Parameter.Text(after), "size" -> Parameter.Whole(size))))(_.text("key"))
    }(identity).flatten
  }
}
