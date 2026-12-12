package chronicle.storage.mongodb

import chronicle.{CheckpointKey, Claim, IndexCheckpoints, IndexingStage, PublishedDecisions, UnmatchedDecision, WindowDecision}
import io.circe.Json
import java.util.UUID
import ponygirls.mongodb.ReadUnit

/** The registry, publication, and accepted decisions as seen by one authorized checkpoint read or writer. */
private[mongodb] final class DecisionLookup(unit: ReadUnit, claim: Claim) {
  import UnmatchedDecision.{Held, Matched}

  private lazy val registered = Registry.all(unit).map(profile => profile.profile -> profile).toMap
  private lazy val identity = registered.get(claim.profile).fold(Map.empty[String, StoredProfile])(own =>
    registered.filter { case (_, other) => Registry.identifies(own, other) })
  lazy val secondSpace: Boolean = identity.get(claim.profile).exists(own => identity.valuesIterator.exists(_.space != own.space))

  def accepted(key: CheckpointKey): Option[Json] =
    Work.accepted(unit, key, Work.get(unit, Coordinates.of(claim, key)))(secondSpace, verifies(_, key.input))

  private def job(id: UUID): Option[StoredJob] = JobDocs.get(unit, id).filter(of => of.source == claim.sessionId && identity.contains(of.profile))
  private def describes(job: StoredJob, work: StoredWork): Boolean =
    job.source == work.source && job.profile == work.profile && job.revision == work.revision
  private def stamp(job: StoredJob): Option[(UUID, String)] = Content.revision(unit, job.source, job.revision).flatMap { revision =>
    val envelope = io.circe.parser.parse(revision.envelope).getOrElse(StoredKeys.broken(Revisions.collection, "envelope"))
    envelope.hcursor.get[String]("digest").toOption.filter(_.nonEmpty).map(revision.binding -> _)
  }
  private def matches(work: StoredWork, job: StoredJob, binding: UUID, digest: String, input: Json): Boolean =
    describes(job, work) && work.input == PublishedDecisions.inputHash(work.at.run, job.profile, binding, digest, work.at.window, input)
  private def verifies(named: StoredCheckpoint, input: Json): Boolean =
    PublishedDecisions.decision(named.at.job, named.at.run, named.at.stage.toString, named.at.window, named.at.part, named.input).exists { decision =>
      job(decision.job).exists(of => stamp(of).exists((binding, digest) => matches(named, of, binding, digest, input)))
    }

  private case class Version(generation: StoredGeneration, job: StoredJob, binding: UUID, digest: String, first: Int)
  private def validVersion(generation: StoredGeneration, published: StoredGeneration, first: => Option[Int]): Option[Version] =
    if (generation.source != claim.sessionId || generation.profile != published.profile || generation.lineage != published.lineage || generation.held.isEmpty) None
    else for {
      of <- job(generation.job) if of.revision == generation.revision && of.profile == generation.profile
      (binding, digest) <- stamp(of)
      start <- first
    } yield Version(generation, of, binding, digest, start)

  /** A pointed no-lineage generation is a singleton. For versioned publications, check every version, not just
    * the backwards links of the version we would take. A missing version or cut makes the whole chain unusable. */
  private def governing(point: PublishedGeneration, published: StoredGeneration, window: Int): Option[Version] = {
    if (point.revision != published.revision || point.lineage != published.lineage) return None
    if (published.version.isEmpty) {
      Option.when(point.version == 0 && published.lineage == published.id && published.parent.isEmpty && window >= 0)(published)
        .flatMap(validVersion(_, published, Some(0)))
    } else {
      if (!published.version.contains(point.version)) return None
      val versions = Generations.versions(unit, point.lineage, point.version)
      if (!versions.lastOption.exists(v => v.version == point.version && v.generation == point.generation)) return None
      var parent = Option.empty[Version]
      var selected = Option.empty[Version]
      val ordered = versions.iterator.zipWithIndex
      while (ordered.hasNext) {
        val (version, index) = ordered.next()
        if (version.version != index || (index == 0 && version.generation != point.lineage)) return None
        val generation = if (version.generation == published.id) Some(published) else Generations.get(unit, version.generation)
        val next = generation.filter(_.parent == parent.map(_.generation.id)).flatMap { current =>
          validVersion(current, published, parent.fold(Option(0))(prior => GenerationDocs.cut(unit, prior.generation.id)
            .map(GenerationDocs.restored(_, current.source, current.run).window).filter(_ >= prior.first)))
        }
        if (next.isEmpty) return None
        parent = next
        if (next.exists(_.first <= window)) selected = next
      }
      selected
    }
  }

  private type Miss = (Held, Matched, Boolean)

  private def held(of: StoredJob, run: UUID, binding: UUID, digest: String, key: CheckpointKey): Either[Miss, StoredCheckpoint] = {
    def missed(held: Held, matched: Matched, keyed: Boolean) = Left((held, matched, keyed))
    val at = Coordinates(of.id, run, IndexingStage.Annotation, key.window, 0)
    def input(work: StoredWork): Boolean = matches(work, of, binding, digest, key.input)
    Work.get(unit, at) match {
      case None => missed(Held.Nothing, Matched.Nothing, false)
      case Some(own: StoredCheckpoint) =>
        if (input(own)) Right(own) else missed(Held.Own, Matched.Nothing, own.content.nonEmpty)
      case Some(reference: StoredReference) =>
        val named = Work.get(unit, reference.named).collect { case own: StoredCheckpoint => own }
        val keyed = named.exists(_.content.nonEmpty)
        if (!input(reference)) missed(Held.Reference, Matched.Nothing, keyed)
        else named.filter(verifies(_, key.input)) match {
          case None => missed(Held.Reference, Matched.Input, keyed)
          case Some(own) if own.output != reference.output => missed(Held.Reference, Matched.Named, keyed)
          case Some(own) => Right(own)
        }
    }
  }

  private def positional(point: PublishedGeneration, generation: StoredGeneration, key: CheckpointKey): Either[UnmatchedDecision, StoredCheckpoint] =
    governing(point, generation, key.window) match {
      case None => Left(UnmatchedDecision(generation.id, None, Held.Nothing, Matched.Nothing, false))
      case Some(version) => held(version.job, version.generation.run, version.binding, version.digest, key).left.map { (found, matched, keyed) =>
        UnmatchedDecision(generation.id, Some(version.generation.version.getOrElse(0)), found, matched, keyed)
      }
    }

  private def continued(key: CheckpointKey): Option[StoredCheckpoint] = {
    val start = claim.jobId -> claim.runId
    val seen = scala.collection.mutable.HashSet(start)
    var next = ContinuedRuns.get(unit, claim.sessionId, start)
    while (next.nonEmpty) {
      val (id, run) = next.get
      if (!seen.add(id -> run)) return None
      val decision = for {
        of <- job(id)
        (binding, digest) <- stamp(of)
        decision <- held(of, run, binding, digest, key).toOption
      } yield decision
      if (decision.nonEmpty) return decision
      next = ContinuedRuns.get(unit, claim.sessionId, id -> run)
    }
    None
  }

  /** Keyset-page each compatible profile's content index range. Only the best metadata survives a page;
    * the caller materializes just that winner. Root references are ranking evidence, not candidate work. */
  private def byContent(point: Option[PublishedGeneration], generation: => Option[StoredGeneration], key: CheckpointKey, pageSize: Int): Option[StoredCheckpoint] =
    key.contentHash.filter(_.nonEmpty).flatMap { content =>
      val noPriority = (Set.empty[(UUID, UUID)], Option.empty[(UUID, UUID)])
      lazy val (lineageRuns, root) = point.fold(noPriority) { published =>
        generation.filter(g => g.source == claim.sessionId && g.lineage == published.lineage && g.revision == published.revision).fold(noPriority) { current =>
          if (current.version.isEmpty && published.version == 0 && current.lineage == current.id && current.parent.isEmpty) {
            val at = current.job -> current.run
            (Set(at), Some(at))
          } else if (current.version.contains(published.version)) {
            val versions = Generations.versions(unit, published.lineage, published.version)
            versions.headOption.filter(v => v.version == 0 && v.generation == published.lineage).fold(noPriority)(root =>
              (versions.map(v => v.job -> v.run).toSet, Some(root.job -> root.run)))
          } else noPriority
        }
      }
      type Rank = (Boolean, Int, String, String, Int, Int)
      val order = summon[Ordering[Rank]]
      var best = Option.empty[(Rank, StoredCheckpoint)]
      identity.keysIterator.foreach { profile =>
        val hash = if (profile == claim.profile) content else IndexCheckpoints.content(profile, key.input)
        def page(after: Option[String]): Vector[StoredCheckpoint] = Work.decisionPage(unit, claim, profile, hash, after, pageSize)
        var batch = page(None)
        while (batch.nonEmpty) {
          val eligible = batch.filter { candidate =>
            candidate.at.part == 0 && job(candidate.at.job).exists { of =>
              describes(of, candidate) && (of.profile == claim.profile || stamp(of).exists((binding, digest) => matches(candidate, of, binding, digest, key.input)))
            }
          }
          if (eligible.nonEmpty) {
            val named = root.fold(Set.empty[Coordinates])((job, run) => Work.naming(unit, job, run, IndexingStage.Annotation, eligible.map(_.at)).map(_.named).toSet)
            eligible.foreach { candidate =>
              val at = candidate.at
              val published = lineageRuns(at.job -> at.run) || named(at)
              val rank = (!published, -candidate.revision, at.job.toString, at.run.toString, at.window, at.part)
              if (best.forall((held, _) => order.lt(rank, held))) best = Some(rank -> candidate)
            }
          }
          batch = if (batch.size == pageSize) page(Some(batch.last.at.key)) else Vector.empty
        }
      }
      best.map(_._2)
    }

  /** After the own run and exact cohort have been checked, select the current publication before considering content. */
  def elsewhere(point: Option[PublishedGeneration], key: CheckpointKey, published: Boolean, pageSize: Int): Either[WindowDecision, StoredCheckpoint] = {
    lazy val generation = point.flatMap(p => Generations.get(unit, p.generation))
    val compared = for {
      p <- point
      held <- generation
      other <- identity.get(held.profile)
      own <- identity.get(claim.profile)
      if other.space != own.space
    } yield positional(p, held, key)
    compared match {
      case Some(Right(found)) => Right(found)
      case Some(Left(missed)) if published => Left(WindowDecision.Unmatched(missed))
      case _ => Option.when(!published)(continued(key)).flatten.orElse(byContent(point, generation, key, pageSize)).toRight(WindowDecision.Undecided)
    }
  }
}
