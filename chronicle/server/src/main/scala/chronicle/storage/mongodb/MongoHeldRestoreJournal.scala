package chronicle.storage.mongodb

import chronicle.{Check, HeldRestoreJournal, SearchUnitsViews, SessionProjection, Wire}
import java.util.UUID
import ponygirls.mongodb.{Doc, Stored, WriteUnit}
import ponygirls.retrieval.{Incarnation, StageToken}

private[mongodb] object MongoHeldRestoreJournal {
  val collection = Collection("ch_held_restore_preparation", Vector.empty)

  /** A current row and a separate exact token anchor per life/version. An abandoned or collected stage
    * doesn't remove its replacement anchor; assigning the replacement changes it atomically. */
  final class Rows(unit: WriteUnit, session: UUID, scope: SearchUnitsViews.Scope) extends HeldRestoreJournal.Journal {
    import HeldRestoreJournal.{Phase, Row}
    private val rows = collection.in(unit)
    private val id = Keys.of(Keys.id(session), Keys.text("current"))
    private def key(life: Incarnation, version: String) = Keys.of(Keys.id(session), Keys.text("anchor"),
      Keys.text(s"${life.epoch}:${life.live}:${Wire.hash(version)}"))
    private def read(): Option[Row] = rows.get(id).map(MongoHeldRestoreRows.read)
    private var before = read()
    def current: Option[Row] = read()
    def anchor(life: Incarnation, version: String): Option[StageToken] = rows.get(key(life, version)).map { doc =>
      val r = Stored(collection.name, doc)
      Check(r.text("source") == session.toString && r.long("epoch") == life.epoch && r.flag("live") == life.live &&
        r.text("version") == version, "conflict", "held restore anchor changed")
      StageToken(SessionProjection.piecesNamespace, session.toString, life, version, r.text("token"))
    }
    def save(next: Row): Unit = scope.mutate {
      val target = next.effective.target
      val old = before.filter(_.cursor.attempt == next.cursor.attempt)
      Check(current == before && next.cursor.session == session && old.fold(next.phase == Phase.Description && next.cursor.sequence == 0L) { r =>
        next.seal == r.seal && next.effective == r.effective && r.receipt.isEmpty &&
          ((r.phase != Phase.Sealed && r.phase != Phase.ContentChanged && next.cursor.sequence == Math.incrementExact(r.cursor.sequence)) ||
            (r.phase == Phase.Sealed && next.receipt.nonEmpty && next.copy(receipt = None) == r))
      }, "conflict", "held restore checkpoint changed")
      val stage = next.stage.map(_.stage)
      val previous = old.flatMap(_.stage.map(_.stage)).orElse(target.replaces)
      Check(anchor(target.incarnation, target.version) == previous && old.flatMap(_.stage).forall(next.stage.contains),
        "conflict", "held restore stage changed")
      val assign = stage.filterNot(previous.contains)
      unit.admit(1L + assign.size, (1L + assign.size) * collection.entries)
      assign.foreach { s =>
        val document = Doc("_id" -> Doc.text(key(s.incarnation, s.version)), "source" -> Doc.text(s.source), "epoch" -> Doc.long(s.incarnation.epoch),
          "live" -> Doc.flag(s.incarnation.live), "version" -> Doc.text(s.version), "token" -> Doc.text(s.id))
        if (previous.isEmpty) rows.insert(document) else rows.put(document)
      }
      val document = MongoHeldRestoreRows.document(id, next)
      if (before.isEmpty) rows.insert(document) else rows.put(document)
      before = Some(next)
    }
  }
}
