package chronicle.storage.mongodb

import chronicle.{Check, Claim, DomainError, ProblemRows, PublicationPieces, PublicationRules, SessionProjection, StagedPhase}
import com.mongodb.client.model.{Filters, Sorts}
import java.util.UUID
import ponygirls.mongodb.{Doc, Query, ReadUnit, Stored}
import ponygirls.retrieval.ManifestVectorForm

/** Over the archive snapshot, not over the legacy ranker. Keys name physical origins; slots remain those of
  * the selected generation, including through successive same-slot inheritance. */
private[mongodb] final class MongoPublicationPieces(unit: ReadUnit, standing: Claim => Standing) extends PublicationPieces {
  import PublicationPieces.*
  import MongoPublicationPieces.*

  private def state(target: Target): Snapshot = target match {
    case Target.Candidate(claim) =>
      val held = standing(claim)
      val source = current(held.source.filter(s => held.current.nonEmpty && !s.published.exists(_.revision > claim.revision)))
      val stage = current(StagedDocs.get(unit, claim.jobId, claim.runId).filter(ready))
      val gen = current(Generations.get(unit, stage.generation).filter(g => !g.published && !g.retired && g.current &&
        g.source == source.id && g.revision == claim.revision && g.profile == claim.profile && g.parent == stage.parent &&
        g.lineageId.contains(stage.lineage) && g.publishingRun.contains(claim.runId) && g.publishingJob.contains(claim.jobId)))
      val parent = stage.parent.map { id =>
        current(source.published.filter(_.generation == id))
        current(Generations.get(unit, id).filter(p => p.source == source.id && p.published && !p.retired && p.current &&
          p.lineageId == gen.lineageId && p.version.nonEmpty))
      }
      val revision = current(binding(unit, source.id, gen.revision).filter(_ == claim.revisionBinding.id))
      Snapshot(gen, parent, source.published, revision, Some(stage))
    case Target.Published(source, generation) => published(source, generation)
    case Target.Fill(source, generation) => published(source, generation)
    case Target.Verify(source, generation) => published(source, generation)
  }

  private def published(source: UUID, id: UUID): Snapshot = {
    val pointer = current(Sources.get(unit, source).filterNot(_.tombstone).flatMap(_.published).filter(_.generation == id))
    val gen = current(Generations.get(unit, id).filter(g => g.source == source && g.published && !g.retired && g.current && g.revision == pointer.revision &&
      (pointer match {
        case PublishedGeneration.Lineage(_, _, lineage, version) => g.lineageId.contains(lineage) && g.version.contains(version)
        case _: PublishedGeneration.Flat => g.flat
      })))
    val parent = gen.parent.map(id => current(Generations.get(unit, id).filter(p => p.source == source && p.published &&
      p.lineageId == gen.lineageId && p.version.exists(v => gen.version.contains(v + 1)))))
    Snapshot(gen, parent, Some(pointer), current(binding(unit, source, gen.revision)), None)
  }

  private def checked(plan: Plan): Snapshot = {
    val observed = state(plan.target)
    if (observed != plan.state) stale()
    observed
  }
  def recheck(plan: Plan): Unit = { checked(plan); () }
  def vectorForm(plan: Plan): ManifestVectorForm = { recheck(plan); ManifestVectorForm.Float32 }

  def plan(target: Target): Plan = {
    val held = state(target)
    val gen = held.generation
    val count = gen.pieces
    val seek = target.isInstanceOf[Target.Fill] || target.isInstanceOf[Target.Verify]
    val own = if (seek || held.parent.isEmpty) Iterator.single(0L -> count.toLong) else held.staged match {
      case Some(stage) =>
        val cut = GenerationDocs.restored(current(GenerationDocs.cut(unit, held.parent.get.id)), target.session, stage.run)
        val written = stage.rewritten.toSet
        stagedOwn(cut, PublicationRules.rewriteWindows(cut).filter((lo, _) => written(lo)).toList)
      case None => gen.holds.piece.iterator.filter(_.origin == gen.id).map(r => r.lo._2 -> r.hi._2)
    }
    val ranges = cover(count, own)
    validateRanges(ranges, held.parent.fold(0)(_.pieces))
    if (target.isInstanceOf[Target.Fill]) {
      val tail = gen.holds.piece.lastOption.filter(run => run.hi == Points.Open && run.lo._2 <= count).getOrElse(throw new NotDense)
      val from = PieceDocs.key(tail.origin, count)
      if (PieceDocs.collection.in(unit).first(Query(Filters.and(Keys.under(Keys.id(tail.origin)), Filters.gte("_id", from))).projected(ContentRows.keyAlone)).nonEmpty)
        throw new NotDense
    }
    Plan(target, held.identity, Option.unless(seek)(held.parent.map(identityOf)).flatten, count, ranges,
      Basis(held.pointer.map(_.generation), held.staged.map(stageIdentity)), held)
  }

  override def fillSegments(plan: Plan, after: Option[Long], limit: Int): Option[Vector[FillSegment]] = {
    val gen = checked(plan).generation
    gen.lineageId.filter(_ => gen.version.nonEmpty).map { _ =>
      gen.holds.piece.iterator.filter(run => after.forall(_ < run.hi._2) || run.hi == Points.Open).take(limit).map { run =>
        if (run.lo._1 != 0 || (run.hi._1 != 0 && run.hi != Points.Open)) throw new NotDense
        FillSegment(run.lo._2, Option.unless(run.hi == Points.Open)(run.hi._2))
      }.toVector
    }
  }

  def pieces(plan: Plan, first: Int, limit: Int, selection: Selection): Vector[Piece] = {
    val held = checked(plan)
    val gen = held.generation
    val end = until(first, limit, plan.count)
    val seeking = plan.target.isInstanceOf[Target.Fill] || plan.target.isInstanceOf[Target.Verify]
    val ranges = windows(plan, first, end, selection).toVector
    val addresses = ranges.flatMap { range =>
      val origins = if (held.staged.isEmpty) gen.holds.piece else if (range.kind == RangeKind.Inherited) held.parent.get.holds.piece else Runs.root(gen.id).piece
      Runs.ordinals(origins, range.first, range.end).flatMap(r => (r.lo._2.toInt until r.hi._2.toInt).map(slot => (r.origin, slot)))
    }
    def missing(): Nothing = if (seeking) throw new NotDense else throw DomainError("internal", "publication page does not cover its logical slots")
    if (!addresses.iterator.map(_._2).sameElements(ranges.iterator.flatMap(r => r.first until r.end))) missing()
    addresses.grouped(256).flatMap { batch =>
      val keys = batch.map(PieceDocs.key)
      def rows(collection: Collection, fields: Option[org.bson.conversions.Bson] = None): Map[String, Stored] = {
        val query = Query(Filters.in("_id", keys*))
        collection.in(unit).all(fields.fold(query)(query.projected)).map(doc => { val row = Stored(collection.name, doc); row.id -> row }).toMap
      }
      val bodies = rows(PieceDocs.collection, Some(PieceDocs.pieceFields))
      val words = rows(SearchDocs.words, Some(ContentRows.only(SearchEntry.Id, SearchEntry.Source, SearchEntry.Generation, SearchEntry.Ordinal, SearchDocs.Rank)))
      val vectors = rows(SearchDocs.vectors, Some(ContentRows.only(SearchEntry.Id, SearchEntry.Source, SearchEntry.Generation, SearchEntry.Ordinal, SearchDocs.Embedding, SearchDocs.Rank)))
      batch.iterator.zip(keys).map { case ((origin, slot), key) =>
        val stored = bodies.getOrElse(key, missing())
        val chunk = PieceDocs.chunk(stored)
        val _ = PieceDocs.link(stored, chronicle.storage.transfer.Manifest.PieceId(origin, slot, chunk.id))
        Check(chunk.sessionId == gen.source, "internal", "publication chunk belongs to a different source")
        def attributed(row: Stored): Unit = Check(row.text(SearchEntry.Source) == gen.source.toString &&
          row.text(SearchEntry.Generation) == origin.toString && row.int(SearchEntry.Ordinal) == slot &&
          (!row.document.containsKey(SearchEntry.Id) || row.text(SearchEntry.Id) == chunk.id.toString), "internal", "publication piece attribution differs")
        val ranking = words.get(key).flatMap { row =>
          attributed(row)
          if (row.document.containsKey(SearchDocs.Rank)) row.intOption(SearchDocs.Rank) else Some(slot)
        }
        if (seeking && !ranking.contains(slot) && plan.target.isInstanceOf[Target.Fill]) missing()
        // Decode the stored Float32 representation, not the legacy serving validator. Preparation must
        // distinguish a present non-finite vector (an omission) from a malformed BSON field (a store fault).
        val archived = if (PieceDocs.independent(stored)) {
          Option.unless(stored.document.get(PieceDocs.Archive).isNull)(stored.vector(PieceDocs.Archive))
        } else vectors.get(key).map { row =>
          attributed(row)
          row.vector(SearchDocs.Embedding)
        }
        val bits = archived.fold[VectorBits](VectorBits.Absent)(v => VectorBits.Piece(v.iterator.map(java.lang.Float.floatToRawIntBits).toVector))
        piece(slot, origin, slot, ranking, chunk, bits)
      }
    }.toVector
  }

  def tags(plan: Plan, after: Option[String], limit: Int): TagPage = {
    tagLimit(limit)
    val held = checked(plan)
    val gen = held.generation
    val most = limit.toLong + 1L
    def page(tagged: TagCounts.Counted, of: UUID): Vector[(String, Long)] = {
      val range = Keys.under(Keys.id(of))
      val filter = after.fold(range)(tag => Filters.and(range, Filters.gt("tag", tag)))
      tagged.collection.in(unit).all(Query(filter).sorted(Sorts.ascending("tag")).limited(Math.min(most, Int.MaxValue.toLong).toInt))
        .map(tagged.checked(of, _))
    }
    val keys = held.staged match {
      case Some(stage) =>
        val parent = held.parent.fold(Vector.empty[(String, Long)])(p => page(TagCounts.counts, p.lineage))
        val delta = page(TagCounts.deltas, stage.generation)
        val examined = (parent.map(_._1) ++ delta.map(_._1)).distinct.sorted(using chronicle.TextOrder.codePoints).take(Math.min(most, Int.MaxValue.toLong).toInt)
        val wanted = examined.toSet
        val truncated = held.parent.fold(Map.empty[String, Long]) { p =>
          (gen.pieces.toLong until p.pieces.toLong by 256L).iterator.flatMap(first =>
            Generations.tags(unit, p, first, first + 256L).valuesIterator.flatMap(_.distinct.filter(wanted)))
            .foldLeft(Map.empty[String, Long])((counts, tag) => counts.updated(tag, counts.getOrElse(tag, 0L) + 1L))
        }
        val counts = (parent ++ delta).groupMapReduce(_._1)(_._2)(_ + _)
        examined.map(tag => tag -> (counts(tag) > truncated.getOrElse(tag, 0L)))
      case None if gen.flat =>
        val root = GenerationDocs.collection.in(unit).get(gen.id.toString).flatMap(GenerationDocs.publicationTags)
        val generated = root.orElse(Published.get(unit, gen.source).filter(_.generation == gen.id).map(_.generated)).getOrElse(stale())
        generated.distinct.sorted(using chronicle.TextOrder.codePoints).iterator.filter(tag => after.forall(chronicle.TextOrder.codePoints.lt(_, tag)))
          .take(Math.min(most, Int.MaxValue.toLong).toInt).map(_ -> true).toVector
      case None => page(TagCounts.counts, gen.lineage).map(_._1 -> true)
    }
    tagPage(keys, limit)
  }

  def facts(plan: Plan): Facts = measure(this, plan)
}

private[mongodb] object MongoPublicationPieces {
  import PublicationPieces.*
  private final case class Snapshot(generation: StoredGeneration, parent: Option[StoredGeneration], pointer: Option[PublishedGeneration],
      revision: UUID, staged: Option[StoredStaging]) extends State {
    def identity: Identity = staged.fold(identityOf(generation))(stage => Identity(stage.generation, generation.revision,
      Some(SessionProjection.LineagePin(stage.lineage, parent.fold(0)(p => p.version.get + 1)))))
  }
  private def identityOf(gen: StoredGeneration): Identity = Identity(gen.id, gen.revision,
    gen.version.map(v => SessionProjection.LineagePin(gen.lineage, v)))
  def stageIdentity(stage: StoredStaging): String = s"${stage.generation}/${stage.rev}"
  def ready(stage: StoredStaging): Boolean = !stage.abandoned && !stage.invalid && stage.phase == StagedPhase.Pieces && stage.counts.exists(_.steps == stage.step)
  def binding(unit: ReadUnit, source: UUID, revision: Int): Option[UUID] = Revisions.collection.in(unit)
    .first(Query.id(Revisions.key(source, revision)).projected(ContentRows.only("binding")))
    .map(row => ContentRows.uuid(Revisions.collection, "binding", Stored(Revisions.collection.name, row).text("binding")))
}
