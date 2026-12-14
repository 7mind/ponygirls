package chronicle.storage.mongodb

import chronicle.*
import chronicle.api.ContentView
import java.util.UUID
import ponygirls.mongodb.ReadUnit
import ponygirls.retrieval.{Incarnation, RetrievalReads, ValueCorpus}
import ManifestArchiveInterfaces.*

private[mongodb] final class ManifestArchiveMongoHydration(unit: ReadUnit, statements: ManifestArchiveMongoStatements,
    authority: ManifestArchiveMongoAuthority, heads: RetrievalReads,
    budget: ReadBudget, fetched: UUID => Unit) extends Hydration {
  import ManifestArchiveMongoStatements.mismatch
  import MongoRestoredPublicationRead.{Installation, Locator, Witness, stored}

  private final case class Selected(bound: Bound, location: String, publication: ManifestArchiveMongoAuthority.Publication)
  private val boundHeads = scala.collection.mutable.Map.empty[Address, Bound]
  private val boundPieces = scala.collection.mutable.Map.empty[Address, Selected]
  private val origins = scala.collection.mutable.Map.empty[UUID, StoredGeneration]
  private val headLives = scala.collection.mutable.Map.empty[UUID, Incarnation]
  private def headLife(session: UUID): Incarnation = headLives.getOrElseUpdate(session, heads.incarnation(session.toString))
  def address(corpus: ValueCorpus, session: UUID, version: String, publication: Option[String], slot: Int, id: String): Address = {
    statements.check()
    val life = if (corpus == ValueCorpus.Heads) headLife(session) else authority.publication(session).life
    statements.check()
    Address(corpus, session, version, publication, life, slot, id)
  }
  private def head(address: Address): Bound = boundHeads.getOrElseUpdate(address, {
    val (source, _) = authority.source(address.session)
    val name = address.session.toString
    val life = headLife(source.id)
    val current = heads.manifestHead(name).map(_.pin)
    if (address.slot < 0 || address.slot >= statements.headSlots(source.id, source.head)) mismatch()
    val observed = Address(ValueCorpus.Heads, source.id, source.head.toString, None, life, address.slot, address.slot.toString)
    ManifestArchiveRules.bind(address, Authority(observed, ContentView(source.head, None), current, None, None, true))
  })
  private final case class Location(address: Address, physical: Locator, publication: ManifestArchiveMongoAuthority.Publication) {
    def key: String = physical.key
  }
  private def location(address: Address): Location = {
    val a = authority.publication(address.session)
    val g = a.generation
    val pin = a.head.pin
    if (address.slot < 0 || address.slot >= g.pieces || address.incarnation != a.life || address.version != pin.version ||
      !address.publication.contains(pin.id)) mismatch()
    def origin(id: UUID): StoredGeneration = origins.getOrElseUpdate(id,
      GenerationDocs.get(unit, id, statements.within).getOrElse(mismatch()))
    val at = a.installation match {
      case Installation.Restored => MongoRestoredPublicationRead.locate(g, address.slot, origin)
      case Installation.Ordinary =>
        val run = Runs.ordinals(g.holds.piece, address.slot.toLong, address.slot.toLong + 1L) match {
          case Vector(one) => one
          case _ => mismatch()
        }
        val ordinal = Math.toIntExact(run.lo._2)
        val writer = if (run.origin == g.id) g else origin(run.origin)
        if (!writer.published || writer.source != g.source || writer.lineageId != g.lineageId ||
          !writer.version.exists(n => g.version.exists(_ >= n)) || !PieceDocs.physicalOwns(writer, ordinal)) mismatch()
        Locator(writer.id, ordinal)
    }
    Location(address, at, a)
  }
  private def preparePieces(addresses: Vector[Address]): Unit = {
    val fresh = addresses.distinct.filterNot(boundPieces.contains)
    fresh.grouped(ManifestArchiveMongoStatements.Batch).foreach { batch => stored {
      val locations = batch.map(location)
      val ids = SearchStatements.memberIds(locations.map(_.key).distinct).in(unit, statements.within)
      def witness(at: Location): Witness = Witness(at.publication.source.owner, at.address.session, at.physical, ids.getOrElse(at.key, mismatch()))
      val restored = locations.filter(_.publication.installation == Installation.Restored).map(witness)
      val ties = MongoRestoredPublicationRead.postings(unit, restored, () => statements.within)
      val proven = locations.map { at =>
        val a = at.publication
        val g = a.generation
        val pin = a.head.pin
        val chunk = ids.getOrElse(at.key, mismatch())
        val ordinal = at.physical.slot
        val observed = Address(ValueCorpus.Publications, a.source.id, pin.version, Some(pin.id), a.life, ordinal, chunk.toString)
        val view = ContentView(g.revision, Some(g.id))
        val tie = a.installation match {
          case Installation.Restored => ties(witness(at))
          case Installation.Ordinary => Some(ordinal)
        }
        val bound = ManifestArchiveRules.bind(at.address, Authority(observed, view, Some(pin), Some(pin), tie, true))
        at.address -> Selected(bound, at.key, a)
      }
      boundPieces ++= proven
    }}
  }
  def bindAll(addresses: Vector[Address]): Map[Address, Bound] = {
    statements.check()
    preparePieces(addresses.filter(_.corpus == ValueCorpus.Publications))
    addresses.distinct.map { address =>
      address -> (if (address.corpus == ValueCorpus.Heads) head(address) else boundPieces(address).bound)
    }.toMap
  }
  def bind(address: Address): Bound = bindAll(Vector(address))(address)
  def piece(ref: Bound): PieceRead = {
    statements.check()
    if (ref.address.corpus != ValueCorpus.Publications) mismatch()
    preparePieces(Vector(ref.address))
    val selected = boundPieces(ref.address)
    if (ref != selected.bound) mismatch()
    val a = selected.publication
    budget.admit(Reads.viewCharge(a.source, a.policy))
    if (a.generation.retired) PieceRead.Retired(ref)
    else {
      val exact = Vector(selected.location)
      val cost = SearchStatements.costs(unit, exact, statements.within).getOrElse(selected.location, mismatch())
      budget.admit(cost)
      val within = statements.within
      fetched(UUID.fromString(ref.address.id))
      val chunk = SearchStatements.chunks(unit, exact, within).getOrElse(selected.location, mismatch())
      if (chunk.id.toString != ref.address.id || chunk.sessionId != ref.address.session) mismatch()
      PieceRead.Available(chunk)
    }
  }
}
