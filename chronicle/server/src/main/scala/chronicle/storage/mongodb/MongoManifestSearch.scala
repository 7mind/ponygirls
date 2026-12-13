package chronicle.storage.mongodb

import chronicle.*
import chronicle.api.{ContentView, SearchHit}
import io.circe.Json
import java.time.Clock
import java.util.UUID
import ponygirls.mongodb.{Query, ReadUnit, Stored}
import ponygirls.retrieval.{ManifestHead, RetrievalReads}
import scala.concurrent.duration.FiniteDuration

/** Dark pieces-only door. The authoritative archive joins the index at the snapshot that ranked the hits. */
private[mongodb] final class MongoManifestSearch(storage: MongoStorage, prepare: MongoPiecesPreparation, profile: IndexProfile,
    within: FiniteDuration, clock: Clock, beforeFence: () => Unit, fetched: String => Unit) extends ManifestSearch(within, clock) {
  import ManifestSearch.*
  import PiecesPreparationJournal.{Key, Receipt, State}

  protected def joined[A](budget: ReadBudget)(work: Snapshot => A): A = {
    val bound = Reads.bound(storage, budget)
    val (answer, epoch) = prepare.read { (unit, native, pieces) =>
      val epoch = Epochs.indexing(unit, bound)
      (work(new Reading(unit, native, pieces, budget, bound)), epoch)
    }
    beforeFence()
    Check(storage.reading(Epochs.indexing(_, bound)) == epoch, "unavailable", AccessEpochs.indexingChanged)
    answer
  }

  private final class Reading(unit: ReadUnit, native: SearchNative.Reading, val pieces: RetrievalReads,
      budget: ReadBudget, bound: Option[FiniteDuration]) extends Snapshot {
    private val standing = storage.embeddingStanding.on(native)
    private val journal = MongoPiecesJournal.read(native)
    private final case class Selected(source: StoredSource, indexing: Indexing, address: String)
    private val selected = scala.collection.mutable.Map.empty[Ref, Selected]

    override def values[A](read: RetrievalReads => List[A]): List[A] = {
      val result = read(pieces)
      fetched("values")
      result
    }

    def resolve(reader: String, asked: SessionScope): Set[UUID] = storage.resolveSearchScope(unit, reader, asked, bound)
    def progress(reader: String): EmbeddingProgress = standing.visible(reader).sessions
    def requireCurrent(reader: String): Unit = storage.requireCurrentSearchPublications(unit, reader, bound)
    def semantic(reader: String): (StoredVector, Int) = {
      Check(Users.get(unit, reader, bound).exists(_.enabled), "unauthorized", "owner disabled")
      // Standing counts the corpus. The reader's own unknown target is also a refusal when their corpus is empty,
      // unless their indexing is off and they are only asking about eligible shared publications.
      if (storage.ownerIndexing(unit, reader, bound).allowed) {
        val known = Targets.get(unit, reader, bound).flatMap(t => Registry.get(unit, t.profile, bound)).exists { registered =>
          IndexPolicy.values.exists(_.toString == registered.policy)
        }
        Check(known, "unavailable", "index profile has no verified descriptor")
      }
      val visible = standing.visible(reader)
      Check(!visible.unknown, "unavailable", "visible publications or owner targets have an unknown or incompatible embedding profile")
      Check(visible.sessions.pending == 0, "embedding-change", Application.embeddingChange(visible.sessions.embedded, visible.sessions.pending))
      (StoredVector.Piece, profile.embedding.dimensions)
    }

    def bind(reader: String, session: UUID, chunk: UUID, slot: Int, head: ManifestHead, score: Double): Ref = {
      val pin = head.pin
      val source = Sources.readable(unit, reader, session, bound).getOrElse(mismatch())
      val indexing = storage.ownerIndexing(unit, source.owner, bound)
      // This store binds what is published now; the caller refuses a hit whose ranked version names another generation.
      val pointer = Reads.published(source, indexing).getOrElse(mismatch())
      val generation = pointer.generation
      val view = ContentView(pointer.revision, Some(generation))
      val gen = try Generations.forView(unit, session, generation, view.revision, bound) catch {
        case error: DomainError if error.code == "not-found" => mismatch()
      }
      val revision = MongoPublicationPieces.binding(unit, session, gen.revision).getOrElse(mismatch())
      val life = pieces.incarnation(session.toString)
      val receipt = journal.latest(Key(session, generation)).filter(a => a.state == State.Sealed && a.binding.owner == source.owner &&
        a.binding.revision == gen.revision && a.binding.revisionBinding == revision && a.binding.profile == gen.profile &&
        a.binding.count == gen.pieces && a.binding.indexed.exists(_.incarnation == life) && life.live && a.receipt.contains(Receipt.Installed(pin)))
      if (receipt.isEmpty || slot < 0 || slot >= gen.pieces) mismatch()
      val members = Runs.ordinals(gen.holds.piece, slot, slot.toLong + 1L)
      val address = members match {
        case Vector(member) => PieceDocs.key(member.origin, slot)
        case _ => mismatch()
      }
      val ref = Ref(session, view, chunk, slot, score)
      selected(ref) = Selected(source, indexing, address)
      ref
    }

    def checkView(reader: String, ref: Ref): Unit = {
      val held = selected(ref)
      budget.admit(Reads.viewCharge(held.source, held.indexing))
      if (!SearchStatements.memberIds(Vector(held.address)).in(unit, bound).get(held.address).contains(ref.chunk)) mismatch()
    }

    def payloadBytes(reader: String, refs: List[Ref]): Long = if (bound.isEmpty) 0L else {
      val costs = SearchStatements.costs(unit, refs.map(selected(_).address).toVector, bound)
      ReadSources.sum(refs.map { ref =>
        val at = selected(ref)
        val collection = Revisions.collection
        val query = Query.id(Revisions.key(ref.session, ref.view.revision)).projected(ContentRows.only("described"))
        val described = collection.in(unit).first(ContentRows.bounded(query, bound)).map(Stored(collection.name, _).long("described")).getOrElse(mismatch())
        val id = ReadBudget.bytes(Json.obj("id" -> Json.fromString(ref.chunk.toString), "value" -> Json.Null)) - ReadBudget.bytes(Json.obj("value" -> Json.Null))
        Math.addExact(Revisions.description(described, at.source.owner, at.source.head, Some(ref.view.revision)),
          Math.addExact(id, costs.getOrElse(at.address, mismatch())))
      })
    }

    def fetch(reader: String, refs: List[Ref]): List[SearchHit] = if (refs.isEmpty) Nil else {
      fetched("description")
      val descriptions = Content.descriptions(unit, refs.map(r => r.session -> r.view.revision), bound)
      fetched("chunk")
      val chunks = SearchStatements.chunks(unit, refs.map(selected(_).address).toVector, bound)
      refs.map { ref =>
        val at = selected(ref)
        val description = descriptions.getOrElse(ref.session -> ref.view.revision, mismatch()).request
        val chunk = chunks.getOrElse(at.address, mismatch())
        if (chunk.id != ref.chunk || chunk.sessionId != ref.session) mismatch()
        SearchHit(Reads.info(at.source, ref.view, description, at.indexing), List(chunk.copy(score = ref.score)), ref.score)
      }
    }
  }
}
