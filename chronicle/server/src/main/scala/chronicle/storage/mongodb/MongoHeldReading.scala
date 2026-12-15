package chronicle.storage.mongodb

import chronicle.{DomainError, HeldPiecesWork, HeldRestoreJournal, HeldSearchVerify, IndexProfileCatalog, PiecesFill, PiecesPreparationJournal, PublicationPieces, SearchFill}
import java.util.UUID
import ponygirls.retrieval.{Incarnation, ManifestRecord, RetrievalReads, StageToken}

/** A factory for the dark, read-only MongoDB lane. Each `Lane.read(step)` opens one joined snapshot,
  * strictly confirms the kept startup occurrence there, and borrows a `Reading` only for the callback.
  * `Reading.borrow` also accepts an absent source; its views are scoped to that borrow. Only
  * materialized data may leave either callback. Neither read nor borrow takes a writer fence.
  */
private[mongodb] trait MongoHeldReading {
  def open(storage: MongoStorage, catalog: IndexProfileCatalog,
      resolution: MongoSearchStartup.Resolved): HeldSearchVerify.Lane

  /** The lane of a command's acquisition: every snapshot it borrows is judged by `check` ([[MongoStrictCheck]]). A reader that reads
    * nothing of the database (a case's double) has no snapshot to judge and answers its own lane; the reader that reads
    * ([[MongoHeldReading]]) overrides this. */
  def open(storage: MongoStorage, catalog: IndexProfileCatalog, check: MongoStrictCheck): HeldSearchVerify.Lane =
    open(storage, catalog, check.resolution)
}

private[mongodb] object MongoHeldReading extends MongoHeldReading {
  import HeldSearchVerify.{InconsistentJournal, Lane, Reading, Step, StoredRange}

  override def open(storage: MongoStorage, catalog: IndexProfileCatalog, resolution: MongoSearchStartup.Resolved): Lane =
    new JoinedLane(storage, catalog, MongoStrictCheck.direct(storage, catalog, resolution))

  override def open(storage: MongoStorage, catalog: IndexProfileCatalog, check: MongoStrictCheck): Lane =
    new JoinedLane(storage, catalog, check)

  def forRun(lane: Lane): Lane = lane match {
    case joined: JoinedLane => joined.fresh()
    case _ => lane
  }

  private final class JoinedLane(storage: MongoStorage, catalog: IndexProfileCatalog, check: MongoStrictCheck) extends Lane {
    private val legacy = new MongoHeldPiecesProof(storage, catalog, check)
    private val seek = new MongoHeldPhysicalEvidence.Seek

    def fresh(): Lane = new JoinedLane(storage, catalog, check)

    def read[A](step: Step)(work: Reading => A): A = legacy.search.readForHeldVerify { (unit, native, pieces, physical) =>
      val witness = check(unit)
      val ordinaryJournal = MongoPiecesJournal.read(native)
      scoped { page =>
        var touched = Option.empty[UUID]
        try work(new Reading {
          private var rangeSubject = Option.empty[UUID]
          private lazy val inverseIndex = new RetrievalReads {
            export pieces.{accepted, requireCurrent, search, rank, members, visible, outstanding, values, facets}
            override def incarnation(id: String) = pieces.incarnation(id)
            override def manifestHead(id: String) = pieces.manifestHead(id)
            override def stageStatus(token: StageToken) = pieces.stageStatus(token)
            override def manifestRecords(after: Option[String], limit: Int): List[ManifestRecord] =
              page(seek.records(pieces, physical, after, limit))
          }

          def index: RetrievalReads = page(if (step == Step.ManifestSeek) inverseIndex else pieces)
          def sources(after: Option[UUID]): List[SearchFill.Source] = page {
            // The held walk also runs the neutral verifier directly on its reusable lane.
            if (step == Step.SourceSeek && after.isEmpty) seek.reset()
            MongoSearchVerify.sources(unit, after)
          }
          def source(id: UUID): Option[SearchFill.Source] = page { touched = Some(id); MongoSearchVerify.source(unit, id) }
          def publicationOf(row: SearchFill.Source): Option[PiecesFill.Publication] = page {
            MongoPublishedPiecesAuthority.read(storage, unit, row.id)
          }
          def ordinary(key: PiecesPreparationJournal.Key): Vector[PiecesPreparationJournal.Attempt] = page(ordinaryJournal.history(key))

          override def ranges(pin: String, after: Option[StoredRange], limit: Int): Option[Vector[StoredRange]] = page {
            // The neutral walk reopens and compares its entire point (source/publication, journals,
            // incarnation and head) before asking for ranges. Name that exact installation to the reader.
            val source = rangeSubject.getOrElse(MongoHeldPhysicalEvidence.incomplete()).toString
            val head = pieces.manifestHead(source).filter(_.pin.id == pin).getOrElse(PublicationPieces.stale())
            val token = MongoHeldPhysicalEvidence.installed(source, pieces.incarnation(source), head)
            Some(physical.ranges(token, after, limit))
          }

          def borrow[B](id: UUID)(use: (HeldPiecesWork.View, HeldRestoreJournal.Reader) => B): B = page {
            if (step == Step.Ranges) rangeSubject = Some(id)
            touched = Some(id)
            legacy.joinedVerifyView(unit, id, pieces, witness) { view =>
              val restore = MongoHeldRestoreJournal.read(unit, id)
              scoped { borrow =>
                use(view, new HeldRestoreJournal.Reader {
                  def current: Option[HeldRestoreJournal.Row] = borrow {
                    restore.current.map { row =>
                      // The stored current row reconstructs its cursor from its binding, not its physical key.
                      if (row.cursor.session != id || row.seal.binding.source.session != id) throw new InconsistentJournal
                      row
                    }
                  }
                  def anchor(life: Incarnation, version: String): Option[StageToken] =
                    borrow(restore.anchor(life, version))
                })
              }
            }
          }
        }) catch {
          case e: DomainError if e.code == "stale-publication" && step != Step.Header && step != Step.SourceSeek =>
            touched.foreach(id => seek.raise(id.toString))
            throw e
        }
      }
    }
  }

  private final class Scope {
    private val thread = Thread.currentThread()
    private var live = true
    def apply[A](read: => A): A = {
      if (Thread.currentThread() != thread || !live) throw new IllegalStateException("expired Mongo held reading")
      read
    }
    def close(): Unit = live = false
  }
  private def scoped[A](work: Scope => A): A = {
    val scope = new Scope
    try work(scope) finally scope.close()
  }
}
