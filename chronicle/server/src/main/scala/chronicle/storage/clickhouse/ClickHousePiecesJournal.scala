package chronicle.storage.clickhouse

import chronicle.{Check, SessionProjection, StorageFailure, StorageFailureClass}
import chronicle.PiecesPreparationJournal.*
import ponygirls.clickhouse.{ReadLimits, ReadView, Row}
import ponygirls.retrieval.{DescriptionToken, Incarnation, ManifestPin, StageToken}

private[clickhouse] object ClickHousePiecesJournal {
  import ClickHousePiecesJournalRows as Rows

  private def tooLarge(): Nothing = throw StorageFailure(StorageFailureClass.UnitTooLarge, Some("pieces-preparation"),
    new IllegalArgumentException("pieces preparation exceeds its unit or answer bound"))

  /** A snapshot witness; its borrowed view checks confinement even when used on another thread. */
  class Reading private[ClickHousePiecesJournal] (view: ReadView) {
    private def candidate(k: Key)(after: Option[String], limit: Int) = Rows.kind.page(k.session, k.candidate)(after, limit)
    private def pointers(k: Key, lookup: String, limit: Int, reverse: Boolean): Vector[Row] =
      view.range(Rows.seek.page(k.session, k.candidate, lookup)(None, limit).copy(reverse = reverse))
    private def latestRow(k: Key): Option[Row] = view.range(candidate(k)(None, 1).copy(reverse = true)).headOption
    final def latest(k: Key): Option[Attempt] = latestRow(k).map(Rows.value)
    final def history(k: Key): Vector[Attempt] = {
      val result = Vector.newBuilder[Attempt]
      var remaining = ReadLimits.of(view.maxAnswerBytes).answerBytes
      var after = Option.empty[String]
      var more = true
      val last = latestRow(k).map(_.key)
      while (more) {
        val page = view.range(candidate(k)(after, AttemptsPerCandidate))
        page.foreach { row =>
          val a = Rows.value(row)
          if (a.state != State.Abandoned || last.contains(row.key)) {
            remaining -= Measure.of(row)
            if (remaining < 0L) tooLarge()
            result += a
          }
        }
        after = page.lastOption.map(_.key)
        more = page.size == AttemptsPerCandidate
      }
      result.result()
    }
    protected final def countOpen(k: Key): Int = {
      val size = pointers(k, Rows.Open, AttemptsPerCandidate + 1, reverse = false).size
      if (size > AttemptsPerCandidate) tooLarge()
      size
    }
    protected final def findReplacement(k: Key, fill: Boolean, version: String, life: Incarnation): Option[Attempt] =
      pointers(k, Rows.replacement(fill, version, life), 1, reverse = true).headOption.map { row =>
        val a = view.get(Rows.kind.name, row.body).map(Rows.value).getOrElse(Stored.broken(Rows.seek))
        if (a.key != k || !Rows.lookup(a)(row.key)) Stored.broken(Rows.seek)
        a
      }
  }
  def read(view: ReadView): Reading = new Reading(view)

  def write(view: ClickHouseSearchUnits.ArchiveWrite): Journal = new Reading(view) with Journal {
    def openCount(k: Key): Int = countOpen(k)
    def replacement(k: Key, fill: Boolean, version: String, life: Incarnation): Option[Attempt] = findReplacement(k, fill, version, life)

    private def validate(a: Attempt): Unit = {
      val ns = SessionProjection.piecesNamespace
      val source = a.key.session.toString
      val indexed = a.binding.indexed
      Check(a.open && a.number > 0 && a.pairs >= 0 && a.appended.next >= 0 && a.checked >= 0 &&
        a.description.forall(d => indexed.exists(i => d == DescriptionToken(ns, source, i.incarnation, a.request))) &&
        a.stage.forall(s => indexed.exists(i => a.version.exists(v => s == StageToken(ns, source, i.incarnation, v, s.id)))),
        "internal", "invalid pieces preparation checkpoint")
    }
    private def update(a: Attempt, before: Option[Attempt], removes: Vector[Attempt]): Unit = {
      val row = Rows.row(a)
      if (Measure.of(row) > ReadLimits.of(view.maxAnswerBytes).answerBytes) tooLarge()
      val next = Rows.lookup(a)
      val previous = before.iterator.flatMap(Rows.lookup).toSet
      view.put(row)
      (previous -- next).foreach(view.delete(Rows.seek.name, _))
      (next -- previous).toVector.sorted.foreach(k => view.put(Rows.pointer(k, a)))
      removes.foreach { old =>
        view.delete(Rows.kind.name, Rows.key(old.key, old.number))
        Rows.lookup(old).toVector.sorted.foreach(view.delete(Rows.seek.name, _))
      }
    }
    def record(a: Attempt, replaced: Option[Attempt]): Unit = view.required {
      validate(a)
      val previous = latest(a.key)
      val before = previous.filter(_.number == a.number)
      before match {
        case Some(old) =>
          Check(old.open && old.binding == a.binding && old.state == State.Preparing &&
            old.description.forall(a.description.contains) && old.stage.forall(a.stage.contains) && old.pairs <= a.pairs &&
            (old.appended.next < a.appended.next || old.appended == a.appended) && old.checked <= a.checked,
            "internal", "changed or settled pieces preparation checkpoint")
        case None =>
          Check(previous.fold(1L)(_.number.toLong + 1L) == a.number, "internal", "pieces preparation ordinal is not next")
      }
      replaced.foreach { old =>
        val reusable = a.stage.flatMap(t => replacement(a.key, a.binding.origin == Origin.PublishedFill, t.version, t.incarnation))
        Check(old.number < a.number && reusable.contains(old) && old.stage != a.stage, "internal", "pieces replacement anchor changed")
      }
      if (before.isEmpty && openCount(a.key) - replaced.count(_.open) >= AttemptsPerCandidate) tooLarge()
      val obsolete = previous.filter(old => old.number < a.number && old.state == State.Abandoned && old.stage.isEmpty && old.description.isEmpty)
      update(a, before, (replaced.toVector ++ obsolete).distinct)
    }
    def switched(a: Attempt, receipt: Receipt): Unit = view.required {
      val matches = receipt match {
        case Receipt.Installed(pin) => a.state == State.Sealed && a.stage.exists(t => pin == ManifestPin(t.version, t.id))
        case Receipt.NotIndexed(detached, remaining) =>
          a.state == State.NotIndexable && remaining.epoch >= 0L && detached.forall { old =>
            old.incarnation.live && old.incarnation.epoch >= 0L && !remaining.live && old.incarnation.epoch == remaining.epoch - 1L
          }
      }
      Check(matches && a.open && latest(a.key).contains(a), "internal", "pieces switch receipt does not match the current checkpoint")
      update(a.copy(receipt = Some(receipt)), Some(a), Vector.empty)
    }
  }

  /** Adopt a terminal receipt in the same writer that established its life and Archive pointer.
    * This is not a preparation: it does not allocate an attempt, native stage or replacement anchor. */
  def adopt(view: ponygirls.clickhouse.WriteView, index: ponygirls.retrieval.clickhouse.ClickHouseRetrieval, a: Attempt): Unit = {
    val source = a.key.session
    val sid = source.toString
    val b = a.binding
    val archive = view.get(SrcRow.kind.name, SrcRow.kind.key(source)).map(SrcRow.value)
    val rev = view.get(RevRow.kind.name, RevRow.key(source, b.revision)).map(RevRow.value)
    val lookup = Rows.lookup(a)
    val reads = index.reads(view)
    val life = reads.incarnation(sid)
    val head = reads.manifestHead(sid)
    val settled = a.receipt.exists {
      case Receipt.NotIndexed(detached, remaining) =>
        a.state == State.NotIndexable && a.reason.nonEmpty && a.stage.isEmpty && a.description.isEmpty &&
          head.isEmpty && life == remaining && detached.forall(d => d.incarnation.live && !life.live && d.incarnation.epoch == life.epoch - 1L)
      case Receipt.Installed(pin) =>
        a.state == State.Sealed && a.reason.isEmpty && life.live && head.exists(_.pin == pin) &&
          a.binding.indexed.exists(_.incarnation == life) && a.stage.exists { token =>
            token == StageToken(index.namespace, sid, life, pin.version, pin.id) &&
              reads.stageStatus(token).installed.contains(pin)
          } && a.description.contains(DescriptionToken(index.namespace, sid, life, a.request))
    }
    Check(index.namespace == SessionProjection.piecesNamespace && a.number > 0 && lookup.isEmpty && settled && read(view).latest(a.key).isEmpty &&
      archive.exists(s => !s.tombstone && s.owner == b.owner && s.published.exists(p => p.generation == a.key.candidate && p.revision == b.revision)) &&
      rev.exists(_.binding == b.revisionBinding), "internal", "imported pieces receipt does not match product state")
    val row = Rows.row(a)
    if (Measure.of(row) > ReadLimits.of(view.maxAnswerBytes).answerBytes) tooLarge()
    view.put(row)
  }

}
