package chronicle.storage.mongodb

import chronicle.*
import chronicle.HeldOmissionReconcile.{Publication, ReceiptProblem, Reader}
import chronicle.PiecesPreparationJournal.Key
import java.util.UUID
import ponygirls.mongodb.{MongoFailure, ReadUnit, Stored}
import ponygirls.retrieval.{Incarnation, ManifestVectorForm, StageToken}

/** Dark settlement of an ordinary omission, one snapshot and no write. The ordinary switch borrows the reader
  * inside its own unit; the lane answers a caller outside any writer. */
private[mongodb] final class MongoHeldOmissionReconcile(storage: MongoStorage) extends HeldOmissionReconcile.Lane {
  private val search = storage.searchUnits.getOrElse(throw new NotBuilt("held omission reconcile", None))
  def settle(key: Key): HeldOmissionReconcile.Outcome = search.readForVerify { (unit, native, pieces, _) =>
    HeldOmissionReconcile.settled(key, MongoHeldOmissionReconcile.publication(unit, key.session),
      MongoPiecesJournal.read(native).latest(key), PiecesSwitch.point(pieces, key.session.toString))
  }
}

private[mongodb] object MongoHeldOmissionReconcile {
  /** Every unit commits through the runtime's one fence, so a proof checkpoint written by another handle cannot
    * commit beside this unit: there is no row lock to take. */
  def reader(unit: ReadUnit, id: UUID): Reader = new Reader(journal(unit, id), () => publication(unit, id), () => ())

  // A row that cannot be read back, or an anchor of another life, is contradictory evidence, not a failed read.
  private def journal(unit: ReadUnit, id: UUID): HeldRestoreJournal.Reader = {
    val stored = MongoHeldRestoreJournal.read(unit, id)
    def decoded[A](read: => A): A = try read catch {
      case e: MongoFailure if e.kind == MongoFailure.Kind.StoredRow => HeldOmissionReconcile.refuse(ReceiptProblem.Conflicting)
      case _: NoSuchElementException | _: IllegalArgumentException | _: ArithmeticException | _: HeldPiecesWork.Invalid =>
        HeldOmissionReconcile.refuse(ReceiptProblem.Conflicting)
      case e: DomainError if e.code == "conflict" => HeldOmissionReconcile.refuse(ReceiptProblem.Conflicting)
    }
    new HeldRestoreJournal.Reader {
      def current: Option[HeldRestoreJournal.Row] = decoded(stored.current)
      def anchor(life: Incarnation, version: String): Option[StageToken] = decoded(stored.anchor(life, version))
    }
  }

  private def lineage(pointer: PublishedGeneration, g: StoredGeneration): Option[Option[SessionProjection.LineagePin]] = pointer match {
    case _: PublishedGeneration.Flat => Option.when(g.flat)(None)
    case PublishedGeneration.Lineage(_, _, line, version) =>
      Option.when(g.lineageId.contains(line) && g.version.contains(version) && version >= 0 && (version != 0 || line == g.id))(
        Some(SessionProjection.LineagePin(line, version)))
  }

  private def declared(registered: StoredProfile, space: org.bson.BsonDocument): Option[IndexProfile] =
    try Some(HeldPiecesWork.profile(registered.profile, registered.space, Wire.parse(Stored(Registry.spaces.name, space).text(Registry.Descriptor)),
      registered.policy, registered.descriptor))
    catch { case _: HeldPiecesWork.Invalid => None }

  /** Only what the source's pointer selects: its header, the revision bindings and the registered profile. No
    * journal is consulted, and no piece. */
  def publication(unit: ReadUnit, id: UUID): Option[Publication] = for {
    source <- Sources.get(unit, id).filterNot(_.tombstone)
    pointer <- source.published
    g <- Generations.get(unit, pointer.generation)
    if g.source == id && g.revision == pointer.revision && g.published && !g.retired && g.current && g.pieces >= 0
    pin <- lineage(pointer, g)
    birth <- MongoPublicationPieces.binding(unit, id, 1)
    revision <- MongoPublicationPieces.binding(unit, id, pointer.revision)
    registered <- Registry.get(unit, g.profile)
    space <- Registry.spaces.in(unit).get(registered.space)
    profile <- declared(registered, space)
  } yield Publication(HeldPiecesProof.Source(id, birth, source.owner, g.id, g.revision, revision, pin), profile, ManifestVectorForm.Float32, g.pieces)
}
