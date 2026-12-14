package chronicle.storage.clickhouse

import chronicle.*
import chronicle.api.{JobState, ReindexStatusResult}
import io.circe.Json
import java.nio.charset.StandardCharsets.UTF_8
import java.security.MessageDigest
import java.util.{HexFormat, UUID}
import ponygirls.auth.IndexingPolicy
import ponygirls.clickhouse.{Columns, Parameter, ReadLimits, ReadView, Record, Row, SnapshotQuery, SnapshotTable, WriteView}
import scala.collection.mutable

private[clickhouse] object ClickHouseOwnerReindex {
  import ChronicleKinds.*
  import OwnerOperationChange.*

  /** The caller can encode its receipt from the outcome and pass the final companion changes for sizing. `write`
    * buffers only the rebuild changes, on the same view that prepared them; the caller owns the companions. */
  final case class Draft(outcome: OwnerReindexOutcome, changes: Vector[OwnerOperationChange]) {
    def write(view: WriteView, companions: Iterable[OwnerOperationChange]): Unit = {
      if (companions.nonEmpty) {
        val finalChanges = mutable.LinkedHashMap.empty[(String, String), OwnerOperationChange]
        (changes.iterator ++ companions.iterator).foreach {
          case change @ Put(row) => finalChanges.update((row.kind, row.key), change)
          case change @ Delete(kind, key) => finalChanges.update((kind, key), change)
        }
        OwnerOperationBudget.requireFits(view.unitLimits, finalChanges.valuesIterator)
      }
      changes.foreach {
        case Put(row) => view.put(row)
        case Delete(kind, key) => view.delete(kind, key)
      }
    }
  }

  private val SelectionFormat = "finite-current-rebuild-v1"
  private val Superseded = "explicit-rebuild-superseded"
  private val HeadPage = SnapshotTable.MaxPrefixes.min(ReadLimits.MaxKeys)
  private val JobProjectionBytes = 512L
  // The generation projection carries at most one profile name plus fixed-width facts.
  private val HeadProjectionBytes = Keys.MaxText.toLong * ReadLimits.AnswerShare + 512L

  /** A published generation's selected facts: `facts` are its bound profile, historical run (null where it has none), retired
    * flag and the two tickets, in the order the selection hash has always taken them. */
  private final case class Published(revision: Long, lineage: UUID, version: Option[Int], parentless: Boolean, facts: Vector[Json])
  private def uuid(id: UUID): Json = Json.fromString(id.toString)
  private def selectPage[A](prefix: String, size: Int)(read: (String, Int) => Vector[(String, A)]): Iterator[Vector[A]] = {
    Iterator.iterate(read(prefix, size)) { previous =>
      if (previous.size < size) Vector.empty else read(previous.last._1, size)
    }.takeWhile(_.nonEmpty).map(_.map(_._2))
  }
  private def bounds(after: String, size: Int): List[(String, Parameter)] =
    List("after" -> Parameter.Text(after), "size" -> Parameter.Whole(size.toLong))
  // These are complete keys in kinds whose components after the source UUID have fixed widths.
  private def projection[A](view: ReadView, kind: Kind, keys: List[String], fields: String)(decode: Record => A): Map[String, A] =
    if (keys.isEmpty) Map.empty else view.select(SnapshotQuery(s"SELECT key, $fields FROM selected",
      List(SnapshotTable.under("selected", kind.name, keys)), Nil))(record => record.text("key") -> decode(record)).toMap

  private final class Selection(view: ReadView, owner: String, current: OwnerTarget, destination: String, indexingEpoch: Long) {
    private val sourcePrefix = SrcBy.prefix(owner)
    private val heads = SnapshotTable("heads", SrcBy.name, sourcePrefix)
    private val digest = MessageDigest.getInstance("SHA-256")
    private val rowDigest = MessageDigest.getInstance("SHA-256")
    private def bind(value: Json): Unit = {
      digest.update(value.noSpaces.getBytes(UTF_8))
      digest.update('\n'.toByte)
    }
    private def pageSize(max: Int, bytes: Long): Int = (view.maxAnswerBytes / bytes).min(max.toLong).max(1L).toInt

    def read(onHead: StoredSource => Unit, onJob: StoredJob => Unit): OwnerReindexPreview = {
      bind(Json.arr(Json.fromString(SelectionFormat), Json.fromString(owner), Json.fromString(current.profile), Json.fromLong(current.epoch),
        Json.fromString(destination), Json.fromLong(indexingEpoch)))
      val foundHeads = selectPage(sourcePrefix, pageSize(HeadPage, HeadProjectionBytes)) { (after, size) =>
        view.select(SnapshotQuery("SELECT substring(key, -36) AS id, n1 FROM heads WHERE key > {after:String} ORDER BY key LIMIT {size:UInt64}",
          List(heads), bounds(after, size))) { record =>
          val id = Stored.id(SrcBy, record.text("id"))
          SrcBy.key(owner, id) -> (id, record.whole("n1"))
        }
      }
      var total = 0L
      foundHeads.foreach { selected =>
        val canonical = Reads.all(view, selected.map((source, _) => Src.name -> Src.key(source))).rows
        val sources = selected.zip(canonical).map { case ((id, revision), row) =>
          val source = row.map(SrcRow.value).getOrElse(Stored.broken(SrcBy))
          if (source.id != id || source.owner != owner || source.tombstone || source.head != revision) Stored.broken(SrcBy)
          source
        }
        val revisions = projection(view, Rev, sources.map(source => RevRow.key(source.id, source.head)).toList,
          "JSONExtractString(body, 'binding') AS binding, s1 AS epoch")(row =>
          Stored.id(Rev, row.text("binding")) -> Stored.id(Rev, row.text("epoch")))
        // A flat generation (the importer writes one) has no version or parent, and perhaps no run. Absence is only the exact text
        // `null` of the stored body (the run column is empty): any other text that is not a whole number is a broken row.
        val published = projection(view, Gen, sources.flatMap(source => source.published.map(p => GenRow.key(source.id, p.generation))).toList,
          "s1 AS state, s2 AS run, JSONExtractString(body, 'lineage') AS lineage, JSONExtractInt(body, 'revision') AS revision, " +
          "JSONExtractRaw(body, 'version') AS version, toUInt8(JSONExtractRaw(body, 'parent') = 'null') AS parentless, " +
          "JSONExtractString(body, 'profile') AS profile, " +
          "JSONExtractRaw(body, 'retired') AS retired, JSONExtractString(body, 'publishedBy') AS publisher, JSONExtractString(body, 'retiredBy') AS retiree") { row =>
          val version = row.text("version") match { case "null" => None; case text => Some(text.toIntOption.getOrElse(Stored.broken(Gen))) }
          val retired = row.text("retired") match { case "true" => true; case "false" => false; case _ => Stored.broken(Gen) }
          val parentless = row.whole("parentless") match { case 1L => true; case 0L => false; case _ => Stored.broken(Gen) }
          if (row.text("state") != GenRow.Published) Stored.broken(Gen)
          val run = Option(row.text("run")).filter(_.nonEmpty).map(text => uuid(Stored.id(Gen, text))).getOrElse(Json.Null)
          Published(row.whole("revision"), Stored.id(Gen, row.text("lineage")), version, parentless, Vector(Json.fromString(row.text("profile")),
            run, Json.fromBoolean(retired), Json.fromString(row.text("publisher")), Json.fromString(row.text("retiree"))))
        }
        sources.foreach { source =>
          val (binding, epoch) = revisions.getOrElse(RevRow.key(source.id, source.head), Stored.broken(Rev))
          if (epoch != source.epoch) Stored.broken(Rev)
          val publication = source.published.fold(Json.Null) { pointer =>
            val stored = published.getOrElse(GenRow.key(source.id, pointer.generation), Stored.broken(Gen))
            if (stored.revision != pointer.revision) Stored.broken(Gen)
            pointer match {
              // The facts of a lineage selection are as they were: a bound historical run is the same text.
              case PublishedGeneration.Lineage(_, _, lineage, version) =>
                if (stored.lineage != lineage || !stored.version.contains(version)) Stored.broken(Gen)
                Json.arr(stored.facts*)
              // A flat is the generation's own batch namespace without version or parent, as StoredGeneration.flat holds.
              case PublishedGeneration.Flat(generation, _) =>
                if (stored.lineage != generation || stored.version.nonEmpty || !stored.parentless) Stored.broken(Gen)
                Json.arr((Json.fromString("flat") +: stored.facts)*)
            }
          }
          bind(Json.arr(Json.fromString("head"), uuid(source.id), Json.fromString(SrcRow.row(source).body), uuid(binding), publication))
          onHead(source)
          total = Math.incrementExact(total)
        }
      }

      val jobPrefix = JobBy.prefix(owner)
      val jobs = SnapshotTable("jobs", JobBy.name, jobPrefix)
      val foundJobs = selectPage(jobPrefix, pageSize(ReadLimits.MaxKeys, JobProjectionBytes)) { (after, size) =>
        view.select(SnapshotQuery("SELECT substring(j.key, -36) AS id, j.s2 AS source, j.n1 AS state, lower(hex(SHA256(j.body))) AS digest " +
          "FROM (SELECT * FROM jobs WHERE key > {after:String}) AS j ALL INNER JOIN heads AS h ON j.s2 = substring(h.key, -36) " +
          "ORDER BY j.key LIMIT {size:UInt64}", List(jobs, heads), bounds(after, size))) { record =>
          val id = Stored.id(JobBy, record.text("id"))
          JobBy.key(owner, id) -> (id, Stored.id(JobBy, record.text("source")), record.whole("state"), record.text("digest"))
        }
      }
      foundJobs.foreach { selected =>
        val canonical = Reads.all(view, selected.map((job, _, _, _) => Job.name -> Job.key(job))).rows
        selected.zip(canonical).foreach { case ((id, source, state, hash), row) =>
          val body = row.getOrElse(Stored.broken(JobBy)).body
          val job = JobRows.value(Job, body)
          if (job.id != id || job.owner != owner || job.source != source || JobRows.state(job.state) != state || HexFormat.of().formatHex(rowDigest.digest(body.getBytes(UTF_8))) != hash) Stored.broken(JobBy)
          bind(Json.arr(Json.fromString("job"), Json.fromString(body)))
          onJob(job)
        }
      }
      OwnerReindexPreview(current.profile, destination, HexFormat.of().formatHex(digest.digest()), total, 0L, total)
    }
  }

  private def enabled(view: ReadView, owner: String): Unit =
    Check(Users.get(view, owner).exists(_.enabled), "unauthorized", "owner disabled")
  private def target(view: ReadView, owner: String): OwnerTarget = view.get(Target.name, Target.key(owner)).map(TargetRow.value(_)._2)
    .getOrElse(throw DomainError("internal", "missing owner target"))
  private def jobChanges(job: StoredJob, brandNew: Boolean): Iterator[OwnerOperationChange] = {
    val key = Option.when(brandNew)(Put(Row(JobKey.name, JobKey.key(job.source, job.revision, job.profile), Job.key(job.id), Columns.empty)))
    key.iterator ++ JobRows.rows(job).iterator.map(Put.apply) ++
      Iterator(if (job.unfinished) Put(JobRows.queue(job)) else Delete(JobQ.name, JobQ.key(job.id)))
  }
}

private[clickhouse] final class ClickHouseOwnerReindex(catalog: IndexProfileCatalog, policy: IndexingPolicy, reservation: RetirementReservation)
  extends OwnerReindexHandler {
  import ChronicleKinds.{CohortMember as _, *}
  import ClickHouseOwnerReindex.*
  import OwnerOperationChange.*

  private def indexing(view: ReadView, owner: String): Ingest.Indexing = OwnerAccess.indexing(view, owner, policy)
  private def consent(view: ReadView, owner: String): Long = {
    val current = indexing(view, owner)
    Check(current.allowed, "forbidden", "indexing is disabled for this account")
    current.epoch
  }
  private def selection(view: ReadView, owner: String, current: OwnerTarget, indexingEpoch: Long): Selection = {
    val destination = catalog.preferred
    val registered = Reads.all(view, Vector(Profile.name -> Profile.key(destination.profile), Space.name -> Space.key(destination.embedding.id))).rows
    Check(registered(0).exists(ProfileRow.same(_, destination)) && registered(1).exists(SpaceRow.same(_, destination)),
      "unavailable", "index profile has no verified descriptor")
    new Selection(view, owner, current, destination.profile, indexingEpoch)
  }

  def plan(view: ReadView, owner: String): OwnerReindexPreview = {
    enabled(view, owner)
    val current = target(view, owner)
    selection(view, owner, current, consent(view, owner)).read(_ => (), _ => ())
  }

  def apply(view: WriteView, owner: String, request: UUID, profile: String, selectionHash: String, confirm: Boolean): OwnerReindexOutcome = {
    val draft = prepare(view, owner, request, profile, selectionHash, confirm)
    draft.write(view, Nil)
    draft.outcome
  }

  /** Read, check and reserve the complete draft, without buffering or staging anything. */
  def prepare(view: WriteView, owner: String, request: UUID, profile: String, selectionHash: String, confirm: Boolean): Draft = {
    Check(request != null && confirm && selectionHash != null && OwnerOperationRows.isDigest(selectionHash), "invalid", "valid rebuild selection and explicit confirmation required")
    enabled(view, owner)
    CohortRows.request(view, owner, request) match {
      case Some(prior) =>
        val answer = prior.answer
        Check(prior.family == RequestFamily.Rebuild && answer.targetProfile == profile && prior.selectionHash == selectionHash,
          "conflict", "rebuild request ID bound to another selection")
        Draft(answer, Vector.empty)
      case None => fresh(view, owner, request, profile, selectionHash)
    }
  }

  private def fresh(view: WriteView, owner: String, request: UUID, profile: String, hash: String): Draft = {
    val indexingEpoch = consent(view, owner)
    val current = target(view, owner)
    val heads = Vector.newBuilder[StoredSource]
    val jobs = Vector.newBuilder[StoredJob]
    val selected = selection(view, owner, current, indexingEpoch).read(heads += _, jobs += _)
    Check(profile == selected.targetProfile && hash == selected.selectionHash, "conflict", "owner reindex selection changed; preview again")
    Check(current.epoch >= 0L && current.epoch < Long.MaxValue, "internal", "owner target epoch overflow")
    val epoch = current.epoch + 1L
    val sources = heads.result()
    val allJobs = jobs.result()
    val stamp = view.stamp
    val recorded = CohortRequest(owner, request, RequestFamily.Rebuild, profile, hash, selected.heads,
      allJobs.iterator.count(_.state == JobState.Running).toLong, stamp, 0L, 0L)
    val latest = recorded.latest
    val movesLatest = CohortRows.latest(view, owner).forall(latest.after)
    val owningHeads = sources.iterator.map(source => source.id -> source.head).toMap
    val (candidates, others) = allJobs.partition(job => job.profile == profile && owningHeads.get(job.source).contains(job.revision))
    val existing = candidates.iterator.map(job => job.source -> job).toMap
    if (existing.size != candidates.size) Stored.broken(JobKey)

    val members = Vector.newBuilder[CohortMember]
    val changes = Vector.newBuilder[OwnerOperationChange]
    def nextFence(job: StoredJob, count: Int): Long = {
      Check(job.fence >= 0L && job.fence <= Long.MaxValue - count, "internal", "job fence overflow")
      job.fence + count
    }
    changes += Put(TargetRow.row(owner -> OwnerTarget(profile, epoch)))
    changes += Put(CohortRequestRow.row(recorded))
    if (movesLatest) changes += Put(LatestRequestRow.row(owner -> latest))
    others.iterator.filter(_.unfinished).foreach { job =>
      changes ++= jobChanges(job.copy(state = JobState.Failed, fence = nextFence(job, 1), until = None, error = Some(Superseded),
        failureStage = None, kept = false), brandNew = false)
    }
    allJobs.iterator.filter(job => job.kept && (job.unfinished || existing.get(job.source).contains(job))).foreach { job =>
      changes ++= OwnerOperationRows.rows(view, Partial, Partial.prefix(job.id)).map(row => Delete(Partial.name, row.key))
    }
    sources.grouped(ReadLimits.MaxKeys).foreach { group =>
      val keys = group.map(source => JobKey.name -> JobKey.key(source.id, source.head, profile))
      group.zip(Reads.all(view, keys).rows).foreach { (source, key) =>
        val prior = existing.get(source.id)
        if (key.map(row => Stored.id(JobKey, row.body)) != prior.map(_.id)) Stored.broken(JobKey)
        val job = StoredJob(prior.fold(UUID.randomUUID())(_.id), source.id, owner, source.head, profile, JobState.Queued,
          prior.fold(0L)(old => nextFence(old, if (old.unfinished) 2 else 1)), UUID.randomUUID(), 0, None, None, None, 0, None,
          indexingEpoch, epoch, Some(JobWait.fromMillis(stamp)), Some(true), 0)
        val member = CohortMember(MemberRef(owner, request, source.id), source.head, profile, epoch, job.id, job.run,
          source.published.map(_.generation), MemberWitness.empty, MemberWitness.empty)
        members += member
        changes ++= jobChanges(job, prior.isEmpty)
        changes ++= CohortRows.memberRows(member).map(Put.apply)
      }
    }
    val finalChanges = changes.result()
    OwnerOperationBudget.requireFits(view.unitLimits, finalChanges.iterator)
    reservation.reserve(view, view.unitLimits, members.result().iterator)
    Draft(recorded.answer, finalChanges)
  }

  def status(view: ReadView, owner: String, request: UUID): ReindexStatusResult = {
    enabled(view, owner)
    val recorded = CohortRows.request(view, owner, request).getOrElse(throw DomainError("not-found", "rebuild request not found"))
    progress(view, recorded)
  }

  def completed(view: ReadView, owner: String): Boolean = {
    enabled(view, owner)
    CohortRows.latest(view, owner).exists { latest =>
      val state = progress(view, CohortRows.request(view, owner, latest.request).getOrElse(Stored.broken(ReindexLatest)))
      state.complete == state.total
    }
  }

  private def progress(view: ReadView, recorded: CohortRequest): ReindexStatusResult = {
    val owner = recorded.owner
    var complete = recorded.purgedComplete
    var superseded = recorded.purgedSuperseded
    var failed = 0L
    var pending = 0L
    lazy val current = target(view, owner)
    CohortRows.byRequest(view, owner, recorded.request).grouped(ReadLimits.MaxKeys / 2).foreach { group =>
      val standing = group.filterNot { member =>
        val done = member.completion.materialized.nonEmpty || member.completion.conditional.exists { witness =>
          view.get(Gen.name, GenRow.key(member.ref.source, witness.root)).exists(row => GenRow.value(row).activates(witness))
        }
        if (done) complete = Math.incrementExact(complete)
        done
      }.filter { member =>
        val matches = !member.identityOnly && current == OwnerTarget(member.profile, member.targetEpoch)
        if (!matches) superseded = Math.incrementExact(superseded)
        matches
      }.toVector
      val keys = standing.flatMap(member => Vector(SrcBy.name -> SrcBy.key(owner, member.ref.source), JobBy.name -> JobBy.key(owner, member.job)))
      if (keys.nonEmpty) standing.zip(Reads.all(view, keys).rows.grouped(2)).foreach { (member, rows) =>
        val matching = rows(1).map(row => JobRows.value(JobBy, row.body)).filter(job =>
          job.owner == owner && job.id == member.job && job.source == member.ref.source && job.revision == member.revision &&
            job.profile == member.profile && job.run == member.run)
        def leased(job: StoredJob): Boolean = job.state == JobState.Running && job.until.exists(_ > ClickHouseJobTimes.fromMillis(view.stamp))
        if (rows(0).isEmpty || matching.isEmpty || (rows(0).exists(_.columns.n1 != member.revision) && !matching.exists(leased)))
          superseded = Math.incrementExact(superseded)
        else if (matching.exists(_.state == JobState.Failed)) failed = Math.incrementExact(failed)
        else pending = Math.incrementExact(pending)
      }
    }
    val counted = Vector(complete, superseded, failed, pending).foldLeft(0L)(Math.addExact)
    if (counted != recorded.acceptedTotal) Stored.broken(Reindex)
    ReindexStatusResult(recorded.request, recorded.profile, counted, complete, superseded, failed, pending)
  }
}
