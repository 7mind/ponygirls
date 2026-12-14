package chronicle.storage.clickhouse

import chronicle.*
import java.util.UUID
import ponygirls.clickhouse.{AnswerTooLarge, ClickHouseFailure, Columns, KeyRange, Parameter, ReadView, Record, Row, SnapshotQuery, SnapshotTable}
import ponygirls.retrieval.*
import ponygirls.retrieval.clickhouse.{ClickHouseManifestHistory, ClickHouseManifestRangeEvidence, ClickHouseManifestLedger, ClickHouseManifestReverse, ClickHouseRetrieval, ManifestCollectionTables}

/** A verifier page is one repeatable, caller-scoped snapshot; it acquires no serving or writer fence. */
private[clickhouse] object ClickHouseHeldReading {
  import ChronicleKinds.{Layout, LayoutKey, LayoutVersion, Profile, Space}
  import HeldSearchVerify.{InconsistentJournal, Lane, Reading, Step}

  final class Witness private[ClickHouseHeldReading] (private[ClickHouseHeldReading] val deployed: IndexProfile,
      private[ClickHouseHeldReading] val change: Option[Row], private[ClickHouseHeldReading] val ledger: Option[ClickHouseManifestHistory.Entry])

  val OccurrenceChanged = "clickhouse-held-deployment-changed"

  enum Damage {
    case Legacy(reason: HeldPiecesProof.Reason)
    case HeadToken, RangeSurplus
  }
  final case class DamagedPoint(step: Step, id: UUID, damage: Damage, source: Option[SearchFill.Source],
      point: PiecesSwitch.IndexPoint, ordinary: Option[PiecesPreparationJournal.Attempt], restore: Option[HeldRestoreJournal.Row],
      anchor: Option[StageToken], checkpoint: Option[HeldPiecesWork.Row], legacyBindings: Vector[Option[String]])
  final class NeedsSecondLook(val at: DamagedPoint) extends RuntimeException(null, null, false, false)

  /** The caller keeps this occurrence; it is not re-adopted or silently replaced at the next page. */
  def observe(storage: ClickHouseStorage, catalog: IndexProfileCatalog): Witness = {
    val assembly = new Assembly(storage, catalog.preferred)
    assembly.units.readSnapshot((view, _, _, _) => assembly.occurrence(new Bounded(view)))
  }

  /** The occurrence as the supplied view (a caller's own snapshot or writer) holds it: bounded reads, no table inventory. */
  def witnessOn(storage: ClickHouseStorage, view: ReadView, deployed: IndexProfile): Witness =
    new Assembly(storage, deployed).observed(new Bounded(view))

  /** The comparison of the caller's ORIGINAL witness with the view's occurrence. It never refreshes the witness. */
  def confirm(storage: ClickHouseStorage, view: ReadView, expected: Witness): Unit = {
    val current = witnessOn(storage, view, expected.deployed)
    Check(current.change == expected.change && current.ledger == expected.ledger, OccurrenceChanged,
      "the held verification deployment occurrence changed")
  }

  def open(storage: ClickHouseStorage, catalog: IndexProfileCatalog, expected: Witness): Lane = {
    require(expected.deployed == catalog.preferred)
    val assembly = new Assembly(storage, expected.deployed)
    new Lane {
      def read[A](step: Step)(work: Reading => A): A = try assembly.units.readSnapshot { (native, accounts, pieces, _) =>
        val view = new Bounded(native)
        val current = assembly.occurrence(view)
        Check(current.change == expected.change && current.ledger == expected.ledger, OccurrenceChanged,
          "the held verification deployment occurrence changed")
        val journal = ClickHousePiecesJournal.read(view)
        val manifest = assembly.bindings.head.reads(new Bounded(native, boundManifestReads = true))
        scoped { page =>
          val indexView = new RetrievalReads {
            export pieces.{accepted, requireCurrent, search, rank, members, visible, outstanding, values, facets}
            override def layout: RetrievalLayout = pieces.layout
            override def admissionAccounts(after: Option[String], limit: Int): AdmissionPage[String] = pieces.admissionAccounts(after, limit)
            override def admissionMemberships(after: Option[AdmissionEdge], limit: Int): AdmissionPage[AdmissionEdge] = pieces.admissionMemberships(after, limit)
            override def incarnation(id: String): Incarnation = pieces.incarnation(id)
            override def manifestHead(id: String): Option[ManifestHead] = pieces.manifestHead(id)
            override def stageStatus(token: StageToken): StageStatus = pieces.stageStatus(token)
            override def collectionCheckpoint: Long = pieces.collectionCheckpoint
            override def collectionBacklog: CollectionBacklog = pieces.collectionBacklog
            override def manifestPieces(id: String, pin: ManifestPin, first: Int, count: Int): Vector[ManifestPiece] =
              page(manifest.manifestPieces(id, pin, first, count))
            override def publishedVectors(id: String, pin: ManifestPin, first: Int, count: Int, deadline: ReadDeadline)(proof: HeldProof): PublishedVectors =
              page(manifest.publishedVectors(id, pin, first, count, deadline)(proof))
            override def manifestRecords(after: Option[String], limit: Int): List[ManifestRecord] =
              page(manifest.manifestRecords(after, limit))
          }
          work(new Reading {
            private val histories = scala.collection.mutable.Map.empty[PiecesPreparationJournal.Key, Vector[PiecesPreparationJournal.Attempt]]
            // The installed stage of the publication being borrowed, read in this snapshot; absent outside its borrow.
            private var installed = Option.empty[() => (StageToken, ManifestHead, Int)]
            def index: RetrievalReads = page(indexView)
            def sources(after: Option[UUID]): List[SearchFill.Source] = page(ClickHouseSearchVerifyRows.sources(view, after))
            def source(id: UUID): Option[SearchFill.Source] = page(ClickHouseSearchVerifyRows.source(view, id))
            def ordinary(key: PiecesPreparationJournal.Key): Vector[PiecesPreparationJournal.Attempt] = page {
              histories.getOrElseUpdate(key, {
                val found = journal.history(key)
                if (found.exists(_.key != key)) throw new InconsistentJournal
                found
              })
            }
            def publicationOf(row: SearchFill.Source): Option[PiecesFill.Publication] = page {
              if (!source(row.id).contains(row)) PublicationPieces.stale()
              ClickHouseHeldInstallRead.publication(view, storage, row.id).filter { held =>
                row.published.contains(held.source.generation) && held.source.owner == row.owner &&
                  ordinary(PiecesPreparationJournal.Key(row.id, held.source.generation)).reverseIterator
                    .find(_.receipt.nonEmpty).forall(attempt => held.binds(attempt))
              }.map { held =>
                val owner = held.source.owner
                val target = Option.when(accounts.enabled(owner)) {
                  val kind = ChronicleKinds.Target
                  view.get(kind.name, kind.key(owner)).map(TargetRow.checked).filter(_._1 == owner)
                    .getOrElse(Stored.broken(kind))._2
                }
                val pref = OwnerAccess.indexing(view, owner, storage.indexingPolicy)
                PiecesFill.Publication(owner, held.source.generation, held.source.revision, Some(held.source.revisionBinding),
                  held.profile.profile, true, target, ChronicleIndexing.Eligibility(pref.allowed, pref.epoch))
              }
            }
            /** One page of the installed stage's stored ranges, as the shared reader lists them. The caller's declared count
              * is bound to the page's head here: the reader proves its head row's count is its stage's sealed progress
              * (`checked`), which this snapshot's `stageStatus` reads from the same row. Only a successful empty page is
              * an end; every refusal is typed and none becomes an empty page. */
            override def ranges(pin: String, after: Option[HeldSearchVerify.StoredRange], limit: Int): Option[Vector[HeldSearchVerify.StoredRange]] = page {
              val (token, head, _) = installed.getOrElse(throw new IllegalStateException("held ranges outside the borrow of their publication"))()
              if (pin != token.id) throw RetrievalError("conflict", "manifest pin is not the installed pin of the borrowed publication")
              val from = after.map(_.seek match {
                case p: ClickHouseManifestRangeEvidence.RangePosition => p
                case _ => throw RetrievalError.unavailable(UnavailableReason.Incomplete)
              })
              val found = ClickHouseManifestRangeEvidence.ranges(view, assembly.bindings.head, token, from,
                ClickHouseManifestRangeEvidence.PageRequest(limit.min(ClickHouseManifestRangeEvidence.MaxPageRows), ClickHouseManifestRangeEvidence.MaxPageBytes))
              if (found.head != head) PublicationPieces.stale()
              Some(found.ranges.map(r => HeldSearchVerify.StoredRange(r.first, r.count, r.position)))
            }
            def borrow[B](id: UUID)(use: (HeldPiecesWork.View, HeldRestoreJournal.Reader) => B): B = page {
              val restore = ClickHouseHeldRestoreJournal.read(view, id)
              scoped { borrow =>
                val reader = new HeldRestoreJournal.Reader {
                  private lazy val held = restore.current
                  def current: Option[HeldRestoreJournal.Row] = borrow(held)
                  def anchor(life: Incarnation, version: String): Option[StageToken] = borrow(restore.anchor(life, version))
                }
                import PiecesPreparationJournal.{Key, Receipt, State}
                lazy val walked = source(id)
                lazy val point = PiecesSwitch.point(pieces, id.toString)
                lazy val attempt = walked.flatMap(_.published).flatMap(g => ordinary(Key(id, g)).reverseIterator.find(_.receipt.nonEmpty))
                def damage(found: Damage): Nothing = {
                  // Content and description pages already rebind the point; a newly damaged point there moved.
                  if (step != Step.Header && step != Step.ManifestSeek) PublicationPieces.stale()
                  val held = reader.current
                  val anchor = held.flatMap(_.stage).flatMap(t => reader.anchor(t.stage.incarnation, t.stage.version))
                  val kind = ChronicleKinds.HeldPieces
                  val checkpoint = view.get(kind.name, kind.key(id)).flatMap(ClickHouseHeldPiecesRows.checkpoint(id, _))
                  throw new NeedsSecondLook(DamagedPoint(step, id, found, walked, point, attempt, held, anchor, checkpoint,
                    legacyBindings(view, id)))
                }
                // The neutral stage-status check starts at the receipt's token. An independently stored head can
                // point at a different token while keeping that pin. The reverse reader binds the
                // actual token even for an empty publication. Its tail probe is not a partition proof.
                for {
                  a <- attempt if a.state == State.Sealed && a.binding.indexed.exists(_.incarnation == point.life) && point.life.live
                  head <- point.head if a.receipt.contains(Receipt.Installed(head.pin))
                  token <- a.stage if token == StageToken(SessionProjection.piecesNamespace, id.toString, point.life, head.pin.version, head.pin.id)
                } {
                  val tail = try ClickHouseManifestReverse.probeRangeEnd(view, assembly.bindings.head, id.toString, token.incarnation,
                    ManifestPin(token.version, token.id))
                  catch { case e: RetrievalError if e.reason.contains(UnavailableReason.Incomplete) => damage(Damage.HeadToken) }
                  if (tail.nonEmpty) damage(Damage.RangeSurplus)
                }
                def legacyDamage(generation: UUID, reason: HeldPiecesProof.Reason): Unit = {
                  if ((step == Step.Header || step == Step.ManifestSeek) && point.head.exists { head =>
                    reader.current.exists(r => r.seal.binding.source.generation == generation && r.receipt.exists(_.head == head)) ||
                      attempt.exists(a => a.key.candidate == generation && a.receipt.contains(Receipt.Installed(head.pin)))
                  }) damage(Damage.Legacy(reason))
                }
                // The count, the whole head and the exact token of the installation this borrow names, each time ranges are read.
                def installation(legacy: HeldPiecesWork.View): (StageToken, ManifestHead, Int) = {
                  val head = point.head.getOrElse(PublicationPieces.stale())
                  val receipt = reader.current.filter(r => walked.flatMap(_.published).contains(r.seal.binding.source.generation) && r.receipt.nonEmpty)
                  val (token, declared) = receipt match {
                    case Some(r) =>
                      val t = r.receipt.get.token
                      if (!r.stage.contains(t) || !r.receipt.exists(_.head == head) || !reader.anchor(t.stage.incarnation, t.stage.version).contains(t.stage)) PublicationPieces.stale()
                      (t.stage, r.appended.next)
                    case None =>
                      val a = attempt.filter(a => a.state == State.Sealed && a.receipt.contains(Receipt.Installed(head.pin))).getOrElse(PublicationPieces.stale())
                      (a.stage.getOrElse(PublicationPieces.stale()), a.appended.next)
                  }
                  if (token != StageToken(SessionProjection.piecesNamespace, id.toString, point.life, head.pin.version, head.pin.id) || !point.life.live) PublicationPieces.stale()
                  val count = legacy.subject() match {
                    case HeldPiecesWork.Subject.Ready(binding, _, _) => binding.count
                    case _ => PublicationPieces.stale()
                  }
                  val status = pieces.stageStatus(token)
                  if (count != declared || status.appended.next != count || !status.verification.contains(SealProgress(count, true)) || !status.installed.contains(head.pin))
                    throw RetrievalError.unavailable(UnavailableReason.Incomplete)
                  (token, head, count)
                }
                ClickHouseHeldPiecesProof.verifyOn(view, pieces, id, storage, expected.deployed, legacyDamage) { legacy =>
                  installed = Some(() => installation(legacy))
                  try use(legacy, reader) finally installed = None
                }
              }
            }
          })
        }
      } catch {
        case _: AnswerTooLarge => ClickHouseHeldPiecesRows.overBudget()
        case failure: ClickHouseFailure => throw DomainError(failure.code, "ClickHouse held read failed")
      }
    }
  }

  // Even a broken publication can have observed revision identities. Keep commitments to the
  // exact keys, not raw archive payloads, and never reconstruct them from the receipt being checked.
  private def legacyBindings(view: ReadView, id: UUID): Vector[Option[String]] = {
    import ChronicleKinds.{Gen, Rev, Src}
    val source = view.get(Src.name, Src.key(id))
    val keys = Vector(Rev.name -> Rev.key(id, 1)) ++ source.flatMap(SrcRow.value(_).published).toVector.flatMap { p =>
      Vector(Gen.name -> Gen.key(id, p.generation), Rev.name -> Rev.key(id, p.revision))
    }
    (source +: view.getAll(keys, Nil).rows).map(_.map { row =>
      val c = row.columns
      ClickHouseHeldPiecesRows.commitment(Iterator(row.key, row.body, c.s1, c.s2, c.n1.toString, c.n2.toString, c.t1.toString,
        ClickHouseHeldPiecesRows.commitment(c.a1), ClickHouseHeldPiecesRows.commitment(c.a2)))
    })
  }

  private final class Assembly(storage: ClickHouseStorage, deployed: IndexProfile) {
    lazy val units = new ClickHouseSearchUnits(storage, deployed)
    lazy val bindings = List(
      new ClickHouseRetrieval(SessionProjection.piecesNamespace, Some(units.publicationProfile), SearchPolicy.candidatesPerLeg, None, RetrievalLayout.Manifest),
      new ClickHouseRetrieval(SessionProjection.headsNamespace, None, SearchPolicy.candidatesPerLeg, None, RetrievalLayout.Manifest))

    def occurrence(view: ReadView): Witness = {
      val found = observed(view)
      ManifestCollectionTables.in(view, bindings)
      found
    }

    def observed(view: ReadView): Witness = {
      val points = Vector(Layout.name -> LayoutKey, Profile.name -> Profile.key(deployed.profile), Space.name -> Space.key(deployed.embedding.id))
      val found = view.getAll(points, Nil).rows
      Check(found(0).contains(LayoutRow.row(LayoutVersion)), "migration-required", Epochs.unprepared)
      Check(found(1).contains(ProfileRow.row(deployed)) && found(2).contains(SpaceRow.row(deployed)),
        "config", "the held verification profile is not bound")
      import ClickHouseTransferRows.{State, Archive, Serving}
      view.get(State, Archive).foreach(row => ClickHouseTransferRows.check(row.columns.s1 == Serving, chronicle.storage.transfer.Refusal.NotReady))
      val ledger = try latestLedger(view) catch {
        case _: ClickHouseManifestHistory.Limit => ClickHouseHeldPiecesRows.overBudget()
        case _: ClickHouseManifestHistory.InvalidRow => throw DomainError("clickhouse-held-ledger-invalid", "invalid ledger occurrence")
      }
      val change = view.range(SpaceChangeRow.latest).headOption
      Check(ledger.forall(_.adoption.manifest.space == deployed.embedding) && change.forall { row =>
        val entry = SpaceChangeRow.value(row)
        SpaceChangeRow.row(entry) == row && entry._2.profile == deployed.profile && entry._2.space == deployed.embedding.id
      }, OccurrenceChanged, "the held verification deployment is not current")
      new Witness(deployed, change, ledger)
    }
  }

  private def latestLedger(view: ReadView): Option[ClickHouseManifestHistory.Entry] = {
    val namespace = EmbeddingLedger.namespace
    val prefix = ClickHouseManifestHistory.nativeKey(namespace, 1L).dropRight(ClickHouseManifestLedger.PlaceDigits)
    view.range(KeyRange(ClickHouseManifestLedger.Kind, prefix, None, 1, reverse = true)).headOption.map { row =>
      val place = row.key.stripPrefix(prefix).toLongOption.filter(n => n > 0L && ClickHouseManifestHistory.nativeKey(namespace, n) == row.key)
        .getOrElse(throw new ClickHouseManifestHistory.InvalidRow)
      ClickHouseManifestHistory.get(view, namespace, place, view.maxAnswerBytes).getOrElse(throw new ClickHouseManifestHistory.InvalidRow)
    }
  }

  private val ScanBytes = 32L * 1024 * 1024
  private val ScanMemory = 64L * 1024 * 1024
  private val ScanRefusals = Set(158, 241, 307)
  private val ScanSettings = s" SETTINGS max_threads=1, max_rows_to_read=${ClickHousePublicationPiecesRows.ScanRows}, " +
    s"max_bytes_to_read=$ScanBytes, max_memory_usage=$ScanMemory, read_overflow_mode='throw'"

  // Bound the *physical* seek even when it returns no rows. The CTE still reads the remaining
  // prefix (and granules), not one row. Other evidence uses the proof's own native statement guards.
  private final class Bounded(inner: ReadView, boundManifestReads: Boolean = false) extends ReadView {
    export inner.{get, getAll, head, maxAnswerBytes, staged, stamp}
    def range(range: KeyRange): Vector[Row] = {
      val direction = if (range.reverse) "DESC" else "ASC"
      val operator = if (range.reverse) "<" else ">"
      val where = range.beyond.fold("")(_ => s" WHERE key $operator {after:String}")
      val parameters = List("limit" -> Parameter.Whole(range.limit.toLong)) ++ range.beyond.toList.map("after" -> Parameter.Text(_))
      val query = SnapshotQuery(s"SELECT key,body,s1,s2,n1,n2,t1,a1,a2 FROM held_seek$where ORDER BY key $direction LIMIT {limit:UInt64}",
        List(SnapshotTable("held_seek", range.kind, range.prefix)), parameters)
      bounded(query) { row =>
        Row(range.kind, row.text("key"), row.text("body"), Columns(row.text("s1"), row.text("s2"), row.whole("n1"),
          row.whole("n2"), row.whole("t1"), row.texts("a1"), row.texts("a2")))
      }
    }
    // Keep an explicit export deadline on the query. The ledger and native proof already
    // supply their own settings; only the additional Manifest statements use this guard.
    def select[A](query: SnapshotQuery)(decode: Record => A): Vector[A] =
      if (boundManifestReads) bounded(query)(decode) else inner.select(query)(decode)
    private def bounded[A](query: SnapshotQuery)(decode: Record => A): Vector[A] =
      try inner.select(query.copy(text = query.text + ScanSettings))(decode)
      catch { case e: ClickHouseFailure if e.exception.exists(ScanRefusals) => ClickHouseHeldPiecesRows.overBudget() }
  }

  private final class Scope {
    private val thread = Thread.currentThread()
    private var live = true
    def apply[A](read: => A): A = {
      if (Thread.currentThread() != thread || !live) throw new IllegalStateException("expired ClickHouse held reading")
      read
    }
    def close(): Unit = live = false
  }
  private def scoped[A](work: Scope => A): A = {
    val scope = new Scope
    try work(scope) finally scope.close()
  }
}
