package chronicle.storage.mongodb

import chronicle.{GenerationRows, HeldPiecesProof, HeldPiecesWork, PublicationPieces, Wire}
import chronicle.storage.transfer.{Manifest, TransferFailure}
import com.mongodb.client.model.Filters
import java.util.UUID
import org.bson.BsonDocument
import ponygirls.mongodb.{MongoFailure, Query, ReadUnit, Stored}
import ponygirls.retrieval.{ManifestVectorForm, RestorePiece}
import scala.collection.mutable

/** Physical census on one snapshot. The lexical index orders by owner/word, not by the fields
  * the publication join uses; a foreign owner or a foreign key cannot be pruned. */
private[mongodb] object MongoHeldPiecesInventory {
  import HeldPiecesProof.{Binding, Reason}
  import HeldPiecesWork.{Invalid, requireFact}

  val PostingRows = 256
  val LineageRows = 32
  val EvidenceBytes = 8L * 1024 * 1024

  private final class Budget {
    private var remaining = EvidenceBytes
    def charge(doc: BsonDocument): Unit = {
      remaining -= MongoTransferAuthority.size(doc)
      requireFact(remaining >= 0L, Reason.Count)
    }
  }
  private def checked[A](reason: Reason)(work: => A): A = try work catch {
    case e: MongoFailure if e.kind == MongoFailure.Kind.StoredRow => throw new Invalid(reason)
  }
  private def some[A](value: Option[A], reason: Reason): A = value.getOrElse(throw new Invalid(reason))

  final case class Membership(generation: StoredGeneration, serving: PublishedScope, runs: Vector[PieceRun], stamp: String)

  def membership(unit: ReadUnit, g: StoredGeneration, serving: PublishedScope): Membership = checked(Reason.Lineage) {
    val budget = new Budget
    val chain = g.version match {
      case None =>
        requireFact(g.flat, Reason.Lineage)
        Vector(g)
      case Some(version) =>
        requireFact(version >= 0 && version < LineageRows, Reason.Count)
        val index = GenerationDocs.Lineage.keys
        val q = Query(Filters.and(Filters.eq("lineage", g.lineage.toString), Filters.gte("version", 0)))
          .sorted(index).hinted(index).limited(LineageRows + 1).projected(ContentRows.only("source", "profile", "format", "lineage",
            "run", "job", "revision", "passages", "pieces", "version", "parent", "retired", GenerationDocs.HeldField))
        val chain = Vector.newBuilder[StoredGeneration]
        var prior = Option.empty[UUID]
        var at = 0
        GenerationDocs.collection.in(unit).foreach(q) { doc =>
          budget.charge(doc)
          val node = GenerationDocs.generation(doc)
          requireFact(at <= version && node.version.contains(at) && node.parent == prior && node.source == g.source &&
            node.profile == g.profile && node.lineageId == g.lineageId && node.published && !node.retired &&
            (at > 0 || node.id == g.lineage && node.holds.piece == Runs.root(node.id).piece), Reason.Lineage)
          chain += node
          prior = Some(node.id)
          at += 1
        }
        requireFact(at == version + 1 && prior.contains(g.id), Reason.Lineage)
        chain.result()
    }
    val holds = g.holds.piece
    val origins = chain.iterator.map(o => o.id -> o).toMap
    requireFact(g.pieces >= 0 && g.pieces <= PostingRows, Reason.Count)
    chain.zipWithIndex.foreach { (node, version) =>
      val runs = node.holds.piece
      requireFact(runs.size <= LineageRows, Reason.Count)
      requireFact(runs.nonEmpty && node.pieces >= 0, Reason.Coverage)
      var next = 0L
      runs.zipWithIndex.foreach { (run, i) =>
        requireFact(run.lo == (0, next) && next <= node.pieces, Reason.Coverage)
        val end = if (i == runs.size - 1) {
          requireFact(run.hi == Points.Open && run.origin == node.id, Reason.Coverage)
          node.pieces.toLong
        } else {
          requireFact(run.hi._1 == 0 && run.hi._2 > next && run.hi._2 <= node.pieces, Reason.Coverage)
          run.hi._2
        }
        if (run.origin != node.id) {
          // Physical ownership is not enough: a grandparent's piece may have been replaced at this slot.
          // Prove each inherited range against the preceding, already checked membership, not origin history.
          requireFact(version > 0, Reason.Lineage)
          val parent = chain(version - 1)
          requireFact(end <= parent.pieces && Runs.ordinals(parent.holds.piece, next, end).forall(_.origin == run.origin), Reason.Lineage)
        }
        next = end
      }
      requireFact(next == node.pieces, Reason.Coverage)
    }
    // Not only below its end: a boundary moved past a physical row would otherwise hide that row, and the proof
    // would seal the preceding version's replaced chunk in its place. Every ancestor is read against its own
    // declaration, never the latest selection (its rows that a later version replaced may survive).
    chain.foreach(ownRows(unit, _))
    val exact = some(GenerationDocs.forSwitch(unit, g.id), Reason.Lineage)._2.map(_.of(GenerationRows.Kind.Piece))
    exact.foreach { intervals =>
      requireFact(intervals.map(_.run) == holds, Reason.Lineage)
      intervals.foreach { active =>
        val origin = origins(active.run.origin)
        requireFact(active.since >= origin.version.get && active.since <= g.version.get &&
          active.stagedBy.forall(_ == origin.id), Reason.Lineage)
      }
    }
    val runs = Published.runs(holds, g.pieces)
    requireFact(serving.runs == runs, Reason.Coverage)
    // The parent and all origin identities and runs are part of the checkpoint basis, not just its payload fold.
    Membership(g, serving, runs, Wire.hash(chain.mkString("\n") + "\n" + exact.toString + "\n" + Published.document(serving).toJson))
  }

  /** The physical rows under a version's own key are exactly in its own declared ranges: one bounded key scan. */
  private def ownRows(unit: ReadUnit, node: StoredGeneration): Unit = {
    requireFact(node.pieces <= PostingRows, Reason.Count)
    val declared = Published.runs(node.holds.piece, node.pieces).filter(_.origin == node.id)
      .flatMap(run => (run.lo until run.hi).map(PieceDocs.key(node.id, _))).toSet
    val keys = Query(Keys.under(Keys.id(node.id))).sorted(ContentRows.ascending).hinted(ContentRows.ascending)
      .projected(ContentRows.keyAlone).limited(declared.size + 1)
    PieceDocs.collection.in(unit).foreach(keys)(doc => requireFact(declared.contains(Stored(PieceDocs.collection.name, doc).id), Reason.Coverage))
  }

  private def isExactHalf(x: Float): Boolean =
    java.lang.Float.floatToRawIntBits(java.lang.Float.float16ToFloat(java.lang.Float.floatToFloat16(x))) == java.lang.Float.floatToRawIntBits(x)

  private def attributed(row: Stored, b: Binding, run: PieceRun, slot: Int): Boolean =
    row.text(SearchEntry.Owner) == b.source.owner && row.text(SearchEntry.Source) == b.source.session.toString &&
      row.text(SearchEntry.Generation) == run.origin.toString && row.int(SearchEntry.Ordinal) == slot

  def prove(unit: ReadUnit, b: Binding, m: Membership): Vector[RestorePiece] = {
    // The binding's form is the generation's own mark: this proof never takes another from a receipt.
    requireFact(b.form == m.generation.pieceForm, Reason.Form)
    val budget = new Budget
    val words = mutable.Map.empty[String, Stored]
    val vectors = mutable.Map.empty[String, Stored]
    val byOrigin = m.runs.groupBy(r => r.origin.toString)
    val order = ContentRows.ascending
    checked(Reason.Posting) {
      var examined = 0
      // Take one extra even if none of the rows joins this publication. Querying for its source first would
      // leave an unbounded nonmatching scan. For rows that join, a non-integer ordinal is refused, not coerced:
      // MongoDB's expression can compare other BSON numeric types to the run endpoints.
      val q = Query.all.sorted(order).hinted(order).limited(PostingRows + 1)
      SearchDocs.words.in(unit).foreach(q) { doc =>
        examined += 1
        requireFact(examined <= PostingRows, Reason.Count)
        budget.charge(doc)
        val row = Stored(SearchDocs.words.name, doc)
        // A non-scalar local field (including an array that can join) is not valid attribution.
        if (row.text(SearchEntry.Source) == b.source.session.toString) {
          byOrigin.get(row.text(SearchEntry.Generation)).foreach { runs =>
            val slot = row.int(SearchEntry.Ordinal)
            runs.find(r => r.lo <= slot && slot < r.hi).foreach { run =>
              requireFact(row.id == PieceDocs.key(run.origin, slot) && attributed(row, b, run, slot), Reason.Posting)
              words += row.id -> row
            }
          }
        }
      }
      var examinedVectors = 0
      m.runs.foreach { run =>
        SearchDocs.vectors.in(unit).foreach(range(run).limited(PostingRows - examinedVectors + 1)) { doc =>
          examinedVectors += 1
          requireFact(examinedVectors <= PostingRows, Reason.Count)
          budget.charge(doc)
          val row = Stored(SearchDocs.vectors.name, doc)
          val slot = row.int(SearchEntry.Ordinal)
          // A stray physical key is an extra posting. At the selected key, wrong attribution
          // instead invalidates the vector of that slot, not its independent word posting.
          requireFact(run.lo <= slot && slot < run.hi && row.id == PieceDocs.key(run.origin, slot), Reason.Posting)
          checked(Reason.Vector)(requireFact(attributed(row, b, run, slot), Reason.Vector))
          vectors += row.id -> row
        }
      }
    }
    val ids = mutable.Set.empty[UUID]
    val tags = mutable.Set.empty[String]
    val semanticTies = Vector.newBuilder[(Option[Int], String, String)]
    val result = m.runs.flatMap { run =>
      var slot = run.lo
      val pieces = Vector.newBuilder[RestorePiece]
      PieceDocs.collection.in(unit).foreach(range(run).limited(run.hi - run.lo + 1)) { doc =>
        budget.charge(doc)
        val key = PieceDocs.key(run.origin, slot)
        val body = Stored(PieceDocs.collection.name, doc)
        requireFact(slot < run.hi && body.id == key, Reason.Coverage)
        val chunk = checked(Reason.Piece)(PieceDocs.chunk(body))
        requireFact(ids.add(chunk.id), Reason.Identity)
        tags ++= chunk.tags
        val id = Manifest.PieceId(run.origin, slot, chunk.id)
        checked(Reason.Identity) { val _ = PieceDocs.link(body, id) }
        val word = some(words.get(key), Reason.Posting)
        val vector = some(vectors.get(key), Reason.Vector)
        val chunkId = chunk.id.toString
        val legacyTie = checked(Reason.Posting) {
          if (!vector.document.containsKey(SearchEntry.Id)) key else {
            requireFact(vector.text(SearchEntry.Id) == chunkId, Reason.Posting)
            chunkId
          }
        }
        def bits(values: Array[Float]): Vector[Int] = values.iterator.map(java.lang.Float.floatToRawIntBits).toVector
        val stored = checked(Reason.Vector)(vector.vector(SearchDocs.Embedding))
        val archive = some(checked(Reason.Vector)(PieceDocs.projectionVector(body, Some(stored))), Reason.Vector)
        requireFact(bits(archive) == bits(stored) && stored.length == b.profile.embedding.dimensions &&
          stored.forall(java.lang.Float.isFinite) && stored.exists(_ != 0), Reason.Vector)
        // The half form promises half bits: every word of the native archive, equal to its legacy word above, must be
        // an exact half, sign of zero included. Nothing is rounded to make it one.
        requireFact(b.form != ManifestVectorForm.Float16 || archive.forall(isExactHalf), Reason.Vector)
        val evidence = checked(Reason.Posting) {
          try some(SearchDocs.evidence(b.source.owner, b.source.session, id, b.profile.embedding.dimensions, Some(word), Some(vector)), Reason.Posting)
          catch { case _: TransferFailure => throw new Invalid(Reason.Posting) }
        }
        requireFact(evidence.rank.forall(_ >= 0) && evidence.postings == SearchDocs.posting(b.source.owner, b.source.session, id, SearchEntry.of(chunk)), Reason.Posting)
        semanticTies += ((evidence.rank, legacyTie, chunkId))
        pieces += HeldPiecesWork.piece(b, chunk, chunk.id, evidence.rank, PublicationPieces.VectorBits.Piece(bits(stored)))
        slot += 1
      }
      requireFact(slot == run.hi, Reason.Coverage)
      pieces.result()
    }
    // The old window used vector id or physical key; restore always uses chunk id. For each rank,
    // including explicit NULL, compare the two orders even if the current vectors might score differently.
    val preservesTies = semanticTies.result().groupBy(_._1).valuesIterator.forall { ties =>
      ties.sortBy(_._2).map(_._3) == ties.map(_._3).sorted
    }
    requireFact(preservesTies, Reason.Posting)
    val overrideTags = if (m.generation.flat) GenerationDocs.collection.in(unit).get(m.generation.id.toString)
      .flatMap(GenerationDocs.publicationTags) else None
    requireFact(overrideTags.fold(tags.toSet)(_.toSet) == m.serving.generated.toSet, Reason.Attributes)
    result
  }

  private def range(run: PieceRun): Query = Query(Filters.and(Filters.gte("_id", PieceDocs.key(run.origin, run.lo)),
    Filters.lt("_id", PieceDocs.key(run.origin, run.hi)))).sorted(ContentRows.ascending).hinted(ContentRows.ascending)
}
