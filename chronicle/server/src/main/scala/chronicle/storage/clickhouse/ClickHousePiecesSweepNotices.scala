package chronicle.storage.clickhouse

import chronicle.{PiecesSweep, StorageFailure, StorageFailureClass}
import chronicle.PiecesPreparationJournal.{Attempt, Key, Origin}
import io.circe.{Json, JsonObject}
import java.util.UUID
import logstage.IzLogger
import ponygirls.clickhouse.{Columns, KeyRange, Parameter, ReadView, Row, WriteView}
import ponygirls.retrieval.Incarnation
import scala.collection.mutable.Queue
import scala.util.control.NonFatal

private[clickhouse] object ClickHousePiecesSweepNotices {
  import ClickHousePiecesJournalRows as Rows
  import ChronicleKinds.{Gen, SGen, Src, Tombstone}
  import ClickHousePiecesSweepJournal.{Next, Writing, readKeys}

  val ReceiptUnit = "prunePiecesJournal"
  val AnchorUnit = "prunePiecesAnchor"
  private val CandidateMarker = "notice-candidate"
  private val SourceMarker = "notice-source"
  private val NoticeOrdinal = 0

  // The key stays (session, candidate, text marker, ordinal). Text escaping is injective; neither
  // new marker is "open" or starts with "replace/". The tags distinguish both notices even when
  // the actual candidate equals its source. No attempt row or pointer format changes.
  enum Subject {
    case Candidate(binding: Key)
    case Source(id: UUID)

    def session: UUID = this match {
      case Candidate(k) => k.session
      case Source(id) => id
    }
    def candidate: Option[UUID] = this match {
      case Candidate(k) => Some(k.candidate)
      case Source(_) => None
    }
    def key: String = Rows.seek.key(session, candidate.getOrElse(session),
      if (candidate.isDefined) CandidateMarker else SourceMarker, NoticeOrdinal)
  }

  private def subject(key: String): Subject = {
    val parts = Stored.parts(Rows.seek, key)
    val session = Stored.id(Rows.seek, parts(0))
    val result = Stored.text(Rows.seek, parts(2)) match {
      case CandidateMarker => Subject.Candidate(Key(session, Stored.id(Rows.seek, parts(1))))
      case SourceMarker => Subject.Source(session)
      case _ => Stored.broken(Rows.seek)
    }
    if (result.key != key) Stored.broken(Rows.seek)
    result
  }

  private final case class Walk(after: Option[String], deferred: Boolean, done: Boolean) {
    def advance[A](item: Next[A], blocked: Boolean): Walk =
      if (item.more) Walk(Some(item.key), deferred || blocked, done = false)
      else finish(blocked)
    def finish(blocked: Boolean): Walk = if (deferred || blocked) Start else Done
  }
  private val Start = Walk(None, deferred = false, done = false)
  private val Done = Start.copy(done = true)
  private final case class Anchors(epoch: Option[Long], walk: Walk)
  private final case class Notice(subject: Subject, receipts: Walk, anchors: Anchors) {
    def row: Row = {
      def optional(value: Option[String]): Json = value.fold(Json.Null)(Json.fromString)
      def walk(w: Walk): Json = Json.obj("after" -> optional(w.after), "deferred" -> Json.fromBoolean(w.deferred), "done" -> Json.fromBoolean(w.done))
      Row(Rows.seek.name, subject.key, Json.obj("receipts" -> walk(receipts), "anchors" -> walk(anchors.walk),
        "epoch" -> anchors.epoch.fold(Json.Null)(Json.fromLong)).noSpaces, Columns.empty)
    }
  }
  private def notice(row: Row): Notice = {
    import Stored.*
    val r = fields(Rows.seek, row.body)
    def walk(name: String): Walk = {
      val value = r(name).flatMap(_.asObject).getOrElse(broken(Rows.seek))
      Walk(value.maybeText(Rows.seek, "after"), value.flag(Rows.seek, "deferred"), value.flag(Rows.seek, "done"))
    }
    val of = subject(row.key)
    val receiptWalk = walk("receipts")
    val anchorWalk = walk("anchors")
    val historyPrefix = of.candidate.fold(Rows.kind.prefix(of.session))(id => Rows.kind.prefix(of.session, id))
    if (!receiptWalk.after.forall(_.startsWith(historyPrefix)) || !anchorWalk.after.forall(_.startsWith(Rows.seek.prefix(of.session)))) broken(Rows.seek)
    val epoch = r("epoch").getOrElse(broken(Rows.seek))
    Notice(of, receiptWalk, Anchors(Option.unless(epoch.isNull)(epoch.asNumber.flatMap(_.toLong)
      .filter(_ >= 0L).getOrElse(broken(Rows.seek))), anchorWalk))
  }

  // The switch folds this session-prefix probe into its existing standing batch: a limit of one
  // bounds the answer, not the physical remainder of the prefix. Purge uses the same prefix.
  def historyProbe(session: UUID): KeyRange = Rows.kind.page(session)(None, 1)

  def replaced(view: WriteView, key: Key): Unit = view.put(fresh(Subject.Candidate(key)).row)

  def purged(view: WriteView, session: UUID): Unit = if (view.range(historyProbe(session)).nonEmpty) {
    if (view.get(Tombstone.name, Tombstone.key(session)).isEmpty) Stored.broken(Tombstone)
    view.put(fresh(Subject.Source(session)).row)
  }

  private def fresh(of: Subject): Notice = Notice(of, Start, Anchors(None, Start))
  private def get(view: ReadView, of: Subject): Option[Notice] = view.get(Rows.seek.name, of.key).map(notice)

  /** A late fill itself witnesses former publication. A claim's unequal pointer or missing stage does not.
    * Retirement can renew the receipt walk, but must not reset an unrelated anchor frontier. */
  def retired(view: ClickHouseSearchUnits.ArchiveWrite, a: Attempt, current: Option[StoredSource]): Unit = {
    def reopen(of: Subject, witness: Boolean): Unit = get(view, of) match {
      case Some(n) if n.receipts != Start => view.put(n.copy(receipts = Start).row)
      case None if witness => view.put(fresh(of).row)
      case _ => ()
    }
    val k = a.key
    current match {
      case Some(source) if !source.tombstone && source.id == k.session && source.owner == a.binding.owner &&
          !source.published.exists(_.generation == k.candidate) =>
        reopen(Subject.Candidate(k), a.binding.origin == Origin.PublishedFill)
      case None if view.get(Tombstone.name, Tombstone.key(k.session)).exists(_.body == a.binding.owner) =>
        reopen(Subject.Source(k.session), witness = true)
      case _ => ()
    }
  }

  private final case class Authority(owner: String, published: Option[UUID], gone: Boolean)

  // All authority checks are exact native keys. A candidate notice is only a hint to seek the old history;
  // the pointer must have moved and any generation still named must corroborate its former publication.
  private def former(view: ReadView, k: Key): Option[Boolean] =
    view.get(Gen.name, Gen.key(k.session, k.candidate)).map(GenRow.value).map(g => g.source == k.session && g.id == k.candidate && g.published)

  private def authority(view: ReadView, of: Subject): Option[Authority] = {
    val id = of.session
    view.get(Tombstone.name, Tombstone.key(id)) match {
      case Some(row) => Some(Authority(row.body, None, gone = true))
      case None => of.candidate.flatMap { candidate =>
        view.get(Src.name, Src.key(id)).map(SrcRow.value).filter(s => s.id == id && !s.tombstone &&
          !s.published.exists(_.generation == candidate) && former(view, Key(id, candidate)).forall(identity)).map { s =>
          Authority(s.owner, s.published.map(_.generation), gone = false)
        }
      }
    }
  }

  private def staged(view: ReadView, a: Attempt, auth: Authority): Boolean = !auth.gone && (a.binding.origin match {
    case Origin.Claimed(job, run, _, _) => view.get(SGen.name, SGenRow.key(job, run)).map(SGenRow.value).exists(s =>
      s.source == a.key.session && s.generation == a.key.candidate && !s.abandoned)
    case Origin.PublishedFill => false
  })

  private enum Phase(val unit: String) {
    case Receipts extends Phase(ReceiptUnit)
    case Anchors extends Phase(AnchorUnit)
  }
  private final case class Step(examined: Int, pruned: Int, deferred: Int, ack: Boolean, more: Boolean, epoch: Option[Long])
  private val Idle = Step(0, 0, 0, ack = false, more = false, epoch = None)
  private final case class Turn(notice: Notice, examined: Int, pruned: Boolean, deferred: Boolean, more: Boolean)

  private def receipts(view: ReadView, journal: Writing, n: Notice, auth: Authority): Turn = {
    val walk = n.receipts
    def step(next: Walk, examined: Int, pruned: Boolean, deferred: Boolean, more: Boolean): Turn =
      Turn(n.copy(receipts = next), examined, pruned, deferred, more)
    if (walk.done) step(walk, 0, false, false, false)
    else journal.history(n.subject.session, n.subject.candidate, walk.after) match {
      case None => step(walk.finish(blocked = false), 0, false, false, false)
      case Some(item) =>
        val a = item.value
        if (a.binding.owner != auth.owner) Stored.broken(Rows.kind)
        val latest = journal.latest(a.key)
        val blocked = a.open || staged(view, a, auth)
        val remove = !blocked && (a.receipt.nonEmpty || (a.stage.isEmpty && a.description.isEmpty))
        // Both the receipt and an inert latest ordinal are obsolete only in this guarded history.
        if (remove && a.number <= latest.number) journal.prune(a, keepOrdinal = false)
        else if (remove) Stored.broken(Rows.kind)
        step(walk.advance(item, blocked), 1, remove, blocked, item.more)
    }
  }

  private def anchors(view: ReadView, journal: Writing, n: Notice, auth: Authority, life: Incarnation): Turn = {
    val seen = n.anchors.epoch.contains(life.epoch)
    val walk = if (seen) n.anchors.walk else Start
    def step(next: Walk, examined: Int, pruned: Boolean, deferred: Boolean, more: Boolean): Turn =
      Turn(n.copy(anchors = Anchors(Some(life.epoch), next)), examined, pruned, deferred, more)
    if (walk.done) step(walk, 0, false, false, false)
    else journal.anchors(n.subject.session, walk.after) match {
      case None => step(walk.finish(blocked = false), 0, false, false, false)
      case Some(item) =>
        val a = item.value
        if (a.binding.owner != auth.owner) Stored.broken(Rows.kind)
        val blocked = a.open && a.stage.exists(_.incarnation.epoch < life.epoch)
        val remove = PiecesSweep.detached(a, life)
        if (remove) {
          val k = a.key
          val latest = journal.latest(k)
          val obsolete = auth.gone || (!auth.published.contains(k.candidate) &&
            (n.subject.candidate.contains(k.candidate) || former(view, k).getOrElse(a.binding.origin == Origin.PublishedFill)))
          val stillStaged = staged(view, a, auth)
          val keepOrdinal = latest.number == a.number && (!obsolete || stillStaged)
          journal.prune(a, keepOrdinal)
        }
        // The end of the anchor walk is found by a step of its own, as in the neutral sweep: the notice is not acknowledged in the
        // step that visits its last anchor, so a life that moves before the next step still finds it.
        val walked = item.copy(more = true)
        step(walk.advance(walked, blocked), 1, remove, blocked, walked.more)
    }
  }

  // Empty prefix for work selection, exact notice key for revalidation, exact pieces life for epoch routing.
  private def seek(view: ReadView, after: Option[String], through: Option[String], excluded: Option[String], limit: Int): Vector[String] = {
    val lower = after.fold("")(_ => " AND key > {after:String}")
    val upper = through.fold("")(_ => " AND key <= {through:String}")
    val other = excluded.fold("")(_ => " AND key != {excluded:String}")
    val params = List("candidate" -> Parameter.Text(Keys.text(CandidateMarker)), "source" -> Parameter.Text(Keys.text(SourceMarker)),
      "page" -> Parameter.Whole(limit.toLong)) ++ after.map(k => "after" -> Parameter.Text(k)) ++
      through.map(k => "through" -> Parameter.Text(k)) ++ excluded.map(k => "excluded" -> Parameter.Text(k))
    readKeys(view, Rows.seek, "", s"WHERE splitByChar('/', key)[3] IN ({candidate:String}, {source:String})$lower$upper$other ORDER BY key LIMIT {page:UInt64}", params)
  }

  private final case class Route(subject: Subject, epoch: Option[Long])

  final class Lane(storage: ClickHouseStorage, units: ClickHouseSearchUnits, budget: Int, logger: IzLogger) {
    private var receiptRoute = Option.empty[String]
    private var anchorRoute = Option.empty[Route]
    private var failedReceipt = Option.empty[String]

    def receiptPass(): Unit = {
      failedReceipt = None
      walk(Phase.Receipts, receiptRoute, None, (of, _) => receiptRoute = Some(of.key))
    }

    def anchorPass(): Unit = {
      val start = anchorRoute.map { route =>
        val moved = route.epoch.exists(epoch => units.readSnapshot((_, _, pieces, _) => pieces.incarnation(route.subject.session.toString).epoch != epoch))
        // After an epoch reset, give later sessions a turn before this session's newly queued notices.
        // '0' immediately follows the separator '/' in byte order; it is above this entire UUID prefix.
        if (moved) s"${route.subject.session}0" else route.subject.key
      }
      walk(Phase.Anchors, start, failedReceipt, (of, epoch) => anchorRoute = Some(Route(of, epoch)))
    }

    private def walk(phase: Phase, start: Option[String], excluded: Option[String], advance: (Subject, Option[Long]) => Unit): Unit = {
      var remaining = budget
      var examined, pruned, deferred, acknowledged, busy, refused = 0
      val pending = Queue.empty[String]
      def visit(key: String, first: Boolean): Unit = {
        remaining -= 1
        val of = subject(key)
        if (first) advance(of, None)
        val result = try step(phase, of) catch {
          case error if StorageFailure.classOf(error).contains(StorageFailureClass.ConflictWithWriter) =>
            busy += 1
            Idle
          case error if StorageFailure.classOf(error).contains(StorageFailureClass.OutcomeUnknown) =>
            if (phase == Phase.Receipts) failedReceipt = Some(key)
            val unknown = StorageFailureClass.OutcomeUnknown
            logger.info(s"pieces sweep: ${phase.unit} unresolved session=${of.session} class=$unknown")
            throw error
          case NonFatal(error) =>
            if (phase == Phase.Receipts) failedReceipt = Some(key)
            refused += 1
            val failure = StorageFailure.classOf(error).fold(error.getClass.getSimpleName)(_.toString)
            logger.info(s"pieces sweep: ${phase.unit} refused session=${of.session} class=$failure")
            throw error
        }
        if (first && result.epoch.nonEmpty) advance(of, result.epoch)
        examined += result.examined
        pruned += result.pruned
        deferred += result.deferred
        if (result.ack) acknowledged += 1
        if (result.more) pending.enqueue(key)
      }
      def scan(after: Option[String], through: Option[String]): Unit = if (remaining > 0) {
        storage.reading(seek(_, after, through, excluded, remaining)).foreach(key => visit(key, first = true))
      }
      try {
        scan(start, None)
        if (start.nonEmpty) scan(None, start)
        while (remaining > 0 && pending.nonEmpty) visit(pending.dequeue(), first = false)
      } finally if (pruned > 0 || deferred > 0 || acknowledged > 0 || busy > 0 || refused > 0) {
        logger.info(s"pieces sweep: ${phase.unit} examined=$examined pruned=$pruned deferred=$deferred acknowledged=$acknowledged busy=$busy refused=$refused")
      }
    }

    private def step(phase: Phase, of: Subject): Step = storage.unit(phase.unit) { raw =>
      units.writeJoinedOn(raw) { (view, pieces) => view.required {
        get(view, of).fold(Idle) { n =>
          authority(view, of).fold(Idle.copy(deferred = 1)) { auth =>
            val journal = new Writing(view)
            val life = pieces.incarnation(of.session.toString)
            val turn = phase match {
              case Phase.Receipts => receipts(view, journal, n, auth)
              case Phase.Anchors => anchors(view, journal, n, auth, life)
            }
            val next = turn.notice
            val finished = next.receipts.done && next.anchors.walk.done && next.anchors.epoch.contains(life.epoch)
            val blocked = finished && journal.hasOpen(of.session, of.candidate)
            val ack = finished && !blocked
            val saved = if (blocked) next.copy(receipts = Start) else next
            if (ack) view.delete(Rows.seek.name, of.key)
            else if (saved != n) view.put(saved.row)
            // Return counts only after the actual unit answers. Unknown has no negative-read replay or inferred receipt.
            Step(turn.examined, if (turn.pruned) 1 else 0, if (turn.deferred || blocked) 1 else 0, ack,
              turn.more, Option.when(phase == Phase.Anchors)(life.epoch))
          }
        }
      } }
    }
  }
}
