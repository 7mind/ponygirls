package chronicle.storage.mongodb

import chronicle.{Check, HeldRestoreJournal, SearchUnitsViews, SessionProjection, Wire}
import java.util.UUID
import org.bson.BsonDocument
import ponygirls.mongodb.{Doc, ReadUnit, Stored, WriteUnit}
import ponygirls.retrieval.{Incarnation, StageToken}

private[mongodb] object MongoHeldRestoreJournal {
  val collection = Collection("ch_held_restore_preparation", Vector.empty)

  private[mongodb] def currentKey(session: UUID): String = Keys.of(Keys.id(session), Keys.text("current"))
  private def anchorKey(session: UUID, life: Incarnation, version: String) = Keys.of(Keys.id(session), Keys.text("anchor"),
    Keys.text(s"${life.epoch}:${life.live}:${Wire.hash(version)}"))

  /** The one decoding of a row and of an anchor, over a get of the unit. A reader borrows it and cannot write. */
  private def reader(session: UUID, get: String => Option[BsonDocument]): HeldRestoreJournal.Reader = new HeldRestoreJournal.Reader {
    def current: Option[HeldRestoreJournal.Row] = get(currentKey(session)).map(MongoHeldRestoreRows.read)
    def anchor(life: Incarnation, version: String): Option[StageToken] = get(anchorKey(session, life, version)).map { doc =>
      val r = Stored(collection.name, doc)
      Check(r.text("source") == session.toString && r.long("epoch") == life.epoch && r.flag("live") == life.live &&
        r.text("version") == version, "conflict", "held restore anchor changed")
      StageToken(SessionProjection.piecesNamespace, session.toString, life, version, r.text("token"))
    }
  }
  def read(unit: ReadUnit, session: UUID): HeldRestoreJournal.Reader = reader(session, collection.in(unit).get)

  /** A current row and a separate exact token anchor per life/version. An abandoned or collected stage
    * doesn't remove its replacement anchor; assigning the replacement changes it atomically. */
  final class Rows(unit: WriteUnit, session: UUID, scope: SearchUnitsViews.Scope) extends HeldRestoreJournal.Journal {
    import HeldRestoreJournal.{Phase, Row}
    private val rows = collection.in(unit)
    private val view = reader(session, rows.get)
    private var before = view.current
    def current: Option[Row] = view.current
    def anchor(life: Incarnation, version: String): Option[StageToken] = view.anchor(life, version)
    def save(next: Row): Unit = scope.mutate {
      val target = next.effective.target
      val old = before.filter(_.cursor.attempt == next.cursor.attempt)
      Check(current == before && next.cursor.session == session && old.fold(next.phase == Phase.Description && next.cursor.sequence == 0L) { r =>
        def advances = next.cursor.sequence == Math.incrementExact(r.cursor.sequence)
        // Retirement shares the exact abandonment transaction, retaining the stage and its anchor.
        // A terminal row is not a general-purpose journal update.
        next.seal == r.seal && next.effective == r.effective && r.receipt.isEmpty && !r.ended &&
          (if (next.phase == Phase.Retired) advances && next == r.copy(cursor = next.cursor, phase = Phase.Retired)
           else if (r.phase == Phase.Sealed) next.receipt.nonEmpty && next.copy(receipt = None) == r
           else advances && next.receipt.isEmpty)
      }, "conflict", "held restore checkpoint changed")
      val stage = next.stage.map(_.stage)
      val previous = old.flatMap(_.stage.map(_.stage)).orElse(target.replaces)
      Check(anchor(target.incarnation, target.version) == previous && old.flatMap(_.stage).forall(next.stage.contains),
        "conflict", "held restore stage changed")
      val assign = stage.filterNot(previous.contains)
      unit.admit(1L + assign.size, (1L + assign.size) * collection.entries)
      assign.foreach { s =>
        val document = Doc("_id" -> Doc.text(anchorKey(session, s.incarnation, s.version)), "source" -> Doc.text(s.source), "epoch" -> Doc.long(s.incarnation.epoch),
          "live" -> Doc.flag(s.incarnation.live), "version" -> Doc.text(s.version), "token" -> Doc.text(s.id))
        if (previous.isEmpty) rows.insert(document) else rows.put(document)
      }
      val document = MongoHeldRestoreRows.document(currentKey(session), next)
      if (before.isEmpty) rows.insert(document) else rows.put(document)
      before = Some(next)
    }
  }
}
