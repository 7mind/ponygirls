package chronicle.storage.clickhouse

import chronicle.{Check, HeldRestoreJournal}
import java.util.UUID
import ponygirls.clickhouse.{ReadView, Row as NativeRow}
import ponygirls.retrieval.{Incarnation, StageToken}

private[clickhouse] object ClickHouseHeldRestoreJournal {
  import ChronicleKinds.{HeldRestore, HeldRestoreAnchor}
  import ClickHouseHeldRestoreRows as Rows
  import HeldRestoreJournal.*

  def readEntry(view: ReadView, id: UUID): Option[NativeRow] = view.get(HeldRestore.name, HeldRestore.key(id))
  def read(view: ReadView, id: UUID): Reader = new Reader {
    def current: Option[Row] = readEntry(view, id).map(Rows.current(id, _))
    def anchor(life: Incarnation, version: String): Option[StageToken] =
      view.get(HeldRestoreAnchor.name, Rows.anchorKey(id, life, version)).map(Rows.anchor(id, life, version, _))
  }
  private def check(ok: Boolean): Unit = Check(ok, "conflict", "held restore journal changed")

  def write(view: ClickHouseSearchUnits.ArchiveWrite, id: UUID, checkScope: () => Unit, named: () => Unit): Journal = new Journal {
    private val reader = read(view, id)
    private var opening = Option.empty[Option[NativeRow]]
    private var saved = false
    def current: Option[Row] = {
      checkScope()
      val now = readEntry(view, id)
      if (opening.isEmpty) opening = Some(now)
      now.map(Rows.current(id, _))
    }
    def anchor(life: Incarnation, version: String): Option[StageToken] = { checkScope(); reader.anchor(life, version) }
    def save(row: Row): Unit = view.required {
      checkScope()
      val now = readEntry(view, id)
      check(!saved && row.cursor.session == id && opening.forall(_ == now))
      val next = row.effective.target
      val prior = now.map(Rows.current(id, _))
      val same = prior.filter(_.cursor.attempt == row.cursor.attempt)
      same match {
        case None => check(row.phase == Phase.Description && row.cursor.sequence == 0L && row.receipt.isEmpty)
        case Some(old) if row.receipt.nonEmpty =>
          check(old.phase == Phase.Sealed && old.receipt.isEmpty && row.copy(receipt = None) == old)
        case Some(old) =>
          check(old.cursor.sequence < Long.MaxValue && row.cursor.sequence == old.cursor.sequence + 1L && old.receipt.isEmpty &&
            row.seal == old.seal && row.effective == old.effective && progresses(old, row))
      }
      val expected = same.flatMap(_.stage.map(_.stage)).orElse(next.replaces)
      check(anchor(next.incarnation, next.version) == expected)
      val entry = Rows.entry(id, UUID.randomUUID(), row)
      for (t <- row.stage.map(_.stage) if !expected.contains(t)) view.put(Rows.anchorEntry(id, t))
      view.put(entry)
      saved = true
      named()
    }
  }

  private def progresses(old: Row, row: Row): Boolean = {
    def onlyPhase = row.copy(cursor = old.cursor, phase = old.phase) == old
    (old.phase, row.phase) match {
      case (Phase.Description | Phase.Pairs, Phase.Pairs) =>
        row.pairs.count > old.pairs.count && row.copy(cursor = old.cursor, phase = old.phase, description = old.description,
          pairs = old.pairs, seek = old.seek) == old
      case (Phase.Description | Phase.Pairs, Phase.Begin) =>
        row.copy(cursor = old.cursor, phase = old.phase, description = old.description) == old
      case (Phase.Begin, Phase.Append | Phase.Verify) =>
        row.copy(cursor = old.cursor, phase = old.phase, stage = old.stage) == old
      case (Phase.Append, Phase.Append | Phase.Verify) =>
        row.appended.next > old.appended.next && row.copy(cursor = old.cursor, phase = old.phase, appended = old.appended) == old
      case (Phase.Verify, Phase.Verify | Phase.Sealed) =>
        row.verification.exists(v => old.verification.forall(_.checked < v.checked) || v.sealedVersion) &&
          row.copy(cursor = old.cursor, phase = old.phase, verification = old.verification) == old
      case (Phase.Verify, Phase.ContentChanged) => onlyPhase
      case (_, Phase.Retired) => !old.ended && onlyPhase
      case _ => false
    }
  }
}
