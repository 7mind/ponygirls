package chronicle.storage.clickhouse

import chronicle.{Check, CheckpointKey, Claim, DomainError, IndexCheckpoints, IndexingStage, ProblemRows, PublishedDecisions, UnmatchedDecision, WindowDecision}
import io.circe.Json
import java.util.UUID
import ponygirls.clickhouse.ReadView
import UnmatchedDecision.{Held, Matched}

/** Selection on the caller's authorized snapshot. Only the selected checkpoint's staged payload is read. */
private[clickhouse] final class ChronicleDecisionReads(view: ReadView, claim: Claim, registry: Registry) {
  import ChronicleKinds.*
  private val annotation = IndexingStage.Annotation
  private val profiles = registry.profiles.map(profile => profile.profile -> profile).toMap
  private def compatible(profile: String): Option[StoredProfile] =
    profiles.get(profile).filter(held => profiles.get(claim.profile).exists(_.identifies(held)))

  private def job(id: UUID): Option[StoredJob] = view.get(Job.name, Job.key(id)).map(row => JobRows.value(Job, row.body))
    .filter(held => held.id == id && held.source == claim.sessionId && held.owner == claim.owner)
  private def revision(number: Int): Option[(UUID, String)] = view.get(Rev.name, RevRow.key(claim.sessionId, number)).map(RevRow.value).flatMap { row =>
    row.envelope.hcursor.get[String]("digest").toOption.filter(OwnerOperationRows.isDigest).map(row.binding -> _)
  }
  private def matches(expected: (UUID, String), profile: String, run: UUID, window: Int, stored: String, input: Json): Boolean =
    stored == PublishedDecisions.inputHash(run, profile, expected._1, expected._2, window, input)

  def verifies(named: StoredCheckpoint, input: Json): Boolean =
    named.stage == annotation && named.part == 0 && job(named.job).exists { of =>
      compatible(of.profile).nonEmpty && revision(of.revision).exists(matches(_, of.profile, named.run, named.window, named.input, input))
    }

  private def own(job: UUID, run: UUID, window: Int): Option[StoredCheckpoint] =
    view.get(Ckpt.name, CkptRow.key(job, run, annotation, window, 0)).map(CkptRow.value)
  private def gen(id: UUID): Option[StoredGeneration] = view.get(Gen.name, GenRow.key(claim.sessionId, id)).map(GenRow.value)
  private def published(generation: StoredGeneration): Boolean = generation.published && !generation.retired

  private final case class Governing(version: Int, start: Int, generation: StoredGeneration, job: UUID, run: UUID, binding: (UUID, String))

  private final class Current(pointer: PublishedGeneration, val end: StoredGeneration) {
    // The pointer and compatible profile identify an expected window even when the generation cannot supply work.
    private def work(g: StoredGeneration): Option[(UUID,UUID)] = GenRow.publishingWork(view,claim.owner,g)
    private val validEnd = published(end) && !CohortRetirement.retired(view,end) && end.revision == pointer.revision && (pointer match {
      case p: PublishedGeneration.Lineage => end.lineage == p.lineage && end.version.contains(p.version)
      case _: PublishedGeneration.Flat => end.flat
    })
    private def versionRows = OwnerOperationRows.rows(view, LVer, LVer.prefix(pointer.lineage)).map(LVerRow.value).takeWhile(_.version <= pointer.version)
    private lazy val versions = if (!validEnd || end.version.isEmpty) Vector.empty else versionRows.toVector
    private def generation(id: UUID): Option[StoredGeneration] = if (id == end.id) Some(end) else gen(id)
    private def versioned(generation: StoredGeneration, version: Int): Boolean =
      published(generation) && generation.lineage == pointer.lineage && generation.profile == end.profile && generation.version.contains(version)
    private def versionOf(row: StoredVersion): Option[StoredGeneration] = generation(row.generation).filter(versioned(_, row.version))

    // LVer locates generations, not job/run priority. Above zero its rows go only after retirement or during
    // lineage purge; a missing row for a live published generation above the root is corruption.
    private lazy val runs: Set[(UUID, UUID)] = if (!validEnd) Set.empty else
      (versions.iterator.flatMap(versionOf) ++ Iterator(end)).flatMap(work).toSet
    private lazy val root = if (!validEnd) None else if (end.version.isEmpty) Some(end)
      else generation(pointer.lineage).filter(generation => versioned(generation, 0) && generation.parent.isEmpty)
    private lazy val rootCoordinates = root.flatMap(work)
    private lazy val referred: Set[String] = root.iterator.flatMap { generation =>
      work(generation).iterator.flatMap { (job, run) => OwnerOperationRows.rows(view, CkRef, CkRef.prefix(job, run, annotation.toString)).map(CkRefRow.value)
        .filter(row => row.sourceStage == annotation && row.sourcePart == 0).map(_.named) }
    }.toSet

    // Use the root already read for reference priority even if its own LVer entry is missing.
    def preferred(row: StoredContent): Boolean = runs(row.job -> row.run) ||
      referred(CkptRow.key(row.job, row.run, annotation, row.window, 0)) || rootCoordinates.contains(row.job -> row.run)

    private def bound(generation: StoredGeneration, version: Int, start: Int): Option[Governing] = for {
      (id,run) <- work(generation)
      binding <- revision(generation.revision)
    } yield Governing(version,start,generation,id,run,binding)

    private def cut(prior: Governing): Option[Int] = prior.generation.cut.flatMap { json =>
      try Some(ProblemRows.Cut.decode(json, claim.sessionId, prior.generation.run).window).filter(_ >= prior.start)
      catch { case _: DomainError | _: IllegalArgumentException => None }
    }

    def governs(window: Int): Option[Governing] = {
      if (!validEnd) return None
      def at(generation: StoredGeneration, version: Int, start: Int): Option[Governing] =
        bound(generation,version,start)
      end.version match {
        case None =>
          if (view.range(LVer.page(end.id)(None, 1)).nonEmpty) None else at(end, 0, 0)
        case Some(last) =>
          if (versions.lastOption.forall(_.generation != end.id) || versions.size.toLong != last.toLong + 1L) None
          else {
            var parent = Option.empty[Governing]
            var chosen = Option.empty[Governing]
            val steps = versions.iterator.zipWithIndex
            while (steps.hasNext) {
              val (row, index) = steps.next()
              val step = for {
                generation <- versionOf(row) if row.version == index && generation.publishingRun == row.publishingRun && generation.publishingJob == row.publishingJob &&
                  generation.parent == parent.map(_.generation.id)
                start <- parent match {
                  case None => Some(0)
                  case Some(prior) => cut(prior)
                }
                verified <- at(generation, index, start)
              } yield verified
              if (step.isEmpty) return None
              parent = step
              if (step.exists(_.start <= window)) chosen = step
            }
            chosen
          }
      }
    }
  }

  private def held(current: Current, key: CheckpointKey): Either[UnmatchedDecision, StoredCheckpoint] = {
    val governing = current.governs(key.window)
    def miss(stored: Held, matched: Matched, content: Boolean) =
      Left(UnmatchedDecision(current.end.id, governing.map(_.version), stored, matched, content))
    governing match {
      case None => miss(Held.Nothing, Matched.Nothing, false)
      case Some(of) =>
        def input(stored: String): Boolean = matches(of.binding, of.generation.profile, of.run, key.window, stored, key.input)
        own(of.job, of.run, key.window) match {
          case Some(checkpoint) if input(checkpoint.input) => Right(checkpoint)
          case Some(checkpoint) => miss(Held.Own, Matched.Nothing, checkpoint.content.nonEmpty)
          case None => view.get(CkRef.name, CkRefRow.key(of.job, of.run, annotation, key.window, 0)).map(CkRefRow.value) match {
            case None => miss(Held.Nothing, Matched.Nothing, false)
            case Some(reference) =>
              val named = view.get(Ckpt.name, reference.named).map(CkptRow.value)
              val recorded = input(reference.input)
              val verified = recorded && named.exists(verifies(_, key.input))
              if (verified && named.exists(_.output == reference.output)) Right(named.get)
              else miss(Held.Reference, if (!recorded) Matched.Nothing else if (!verified) Matched.Input else Matched.Named, named.exists(_.content.nonEmpty))
          }
        }
    }
  }

  private def fallback(current: Option[Current], key: CheckpointKey): Option[StoredCheckpoint] = key.contentHash.flatMap { supplied =>
    def postings(profile: StoredProfile): Iterator[StoredContent] = {
      val hash = if (profile.profile == claim.profile) supplied else IndexCheckpoints.content(profile.profile, key.input)
      OwnerOperationRows.rows(view, CkHash, CkHash.prefix(claim.sessionId, profile.profile, hash, annotation.toString)).map(CkHashRow.value)
    }
    type Rank = (Boolean, Int, String, String, Int, Int)
    def rank(row: StoredContent): Rank = {
      val prior = current.exists(_.preferred(row))
      (!prior, -row.revision, row.job.toString, row.run.toString, row.window, row.part)
    }
    val order = summon[Ordering[Rank]]
    registry.profiles.iterator.filter(profile => compatible(profile.profile).nonEmpty).flatMap(postings)
      .filter(row => row.part == 0 && (row.job, row.run) != (claim.jobId, claim.runId)).foldLeft(Option.empty[(Rank, StoredCheckpoint)]) { (best, row) =>
        val ranked = rank(row)
        if (best.exists((prior, _) => order.lteq(prior, ranked))) best
        else {
          val of = job(row.job).filter(of => of.profile == row.profile && of.revision == row.revision)
          if (of.isEmpty && row.profile != claim.profile) best
          else {
            Check(of.nonEmpty, "internal", "a hash posting names another job")
            val candidate = Checkpoints.posted(view, row)
            val verified = row.profile == claim.profile || revision(row.revision).exists(matches(_, row.profile, row.run, row.window, candidate.input, key.input))
            if (verified) Some(ranked -> candidate) else best
          }
        }
      }.map(_._2)
  }

  /** Follow only this source's edges. A donor must prove its input (including carry) under its own stored
    * revision, run and profile; a reference must prove that both its holder and the checkpoint it names did so. */
  private def predecessor(key: CheckpointKey): Option[StoredCheckpoint] = {
    val start = claim.jobId -> claim.runId
    val seen = scala.collection.mutable.HashSet(start)
    def previous(run: ContinuedRunRow.Run): Option[ContinuedRunRow.Run] = ContinuedRunRow.previous(view, claim.sessionId, run)
    var next = previous(start)
    while (next.nonEmpty) {
      val pair = next.get
      if (!seen.add(pair)) return None
      val (id, run) = pair
      val found = for {
        holder <- job(id) if compatible(holder.profile).nonEmpty
        bound <- revision(holder.revision)
        verified <- {
          def names(hash: String): Boolean = matches(bound, holder.profile, run, key.window, hash, key.input)
          own(id, run, key.window) match {
            case Some(checkpoint) => Option.when(names(checkpoint.input))(checkpoint)
            case None =>
              view.get(CkRef.name, CkRefRow.key(id, run, annotation, key.window, 0)).map(CkRefRow.value)
                .filter(ref => ref.sourceStage == annotation && ref.sourcePart == 0 && ref.sourceWindow >= 0 && names(ref.input))
                .flatMap { ref => view.get(Ckpt.name, ref.named).map(CkptRow.value)
                  .filter(named => named.output == ref.output && verifies(named, key.input)) }
          }
        }
      } yield verified
      if (found.nonEmpty) return found
      next = previous(pair)
    }
    None
  }

  def choose(source: StoredSource, key: CheckpointKey, published: Boolean): Either[WindowDecision, StoredCheckpoint] = {
    val current = for {
      pointer <- source.published
      generation <- gen(pointer.generation)
    } yield new Current(pointer, generation)
    val positional = current.filter(of => compatible(of.end.profile).exists(held => held.space != profiles(claim.profile).space)).map(held(_, key))
    positional match {
      case Some(Right(found)) => Right(found)
      case Some(Left(missed)) if published => Left(WindowDecision.Unmatched(missed))
      case _ => (if (published) None else predecessor(key)).orElse(fallback(current, key)).toRight(WindowDecision.Undecided)
    }
  }
}
