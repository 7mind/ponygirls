package chronicle.storage.mongodb

import chronicle.{HeldPiecesWork, HeldRestoreJournal, HeldSearchVerify, IndexProfileCatalog, PiecesFill, PiecesPreparationJournal, SearchFill}
import java.util.UUID
import ponygirls.retrieval.{Incarnation, RetrievalReads, StageToken}

/** A factory for the dark, read-only MongoDB lane. Each `Lane.read(step)` opens one joined snapshot,
  * strictly confirms the kept startup occurrence there, and borrows a `Reading` only for the callback.
  * `Reading.borrow` also accepts an absent source; its views are scoped to that borrow. Only
  * materialized data may leave either callback. Neither read nor borrow takes a writer fence.
  */
private[mongodb] trait MongoHeldReading {
  def open(storage: MongoStorage, catalog: IndexProfileCatalog,
      resolution: MongoSearchStartup.Resolved): HeldSearchVerify.Lane
}

private[mongodb] object MongoHeldReading extends MongoHeldReading {
  import HeldSearchVerify.{InconsistentJournal, Lane, Reading, Step}

  override def open(storage: MongoStorage, catalog: IndexProfileCatalog, resolution: MongoSearchStartup.Resolved): Lane = {
    val legacy = new MongoHeldPiecesProof(storage, catalog, resolution)
    val root = MongoFilePlacement.rootOf(storage.files)
    new Lane {
      def read[A](step: Step)(work: Reading => A): A = legacy.search.readForVerify { (unit, native, pieces, _) =>
        val witness = MongoSearchStartup.reopenOn(unit, resolution, catalog, root)
        val ordinaryJournal = MongoPiecesJournal.read(native)
        scoped { page =>
          work(new Reading {
            def index: RetrievalReads = page(pieces)
            def sources(after: Option[UUID]): List[SearchFill.Source] = page(MongoSearchVerify.sources(unit, after))
            def source(id: UUID): Option[SearchFill.Source] = page(MongoSearchVerify.source(unit, id))
            def publicationOf(row: SearchFill.Source): Option[PiecesFill.Publication] = page {
              MongoPublishedPiecesAuthority.read(storage, unit, row.id)
            }
            def ordinary(key: PiecesPreparationJournal.Key): Vector[PiecesPreparationJournal.Attempt] = page(ordinaryJournal.history(key))
            def borrow[B](id: UUID)(use: (HeldPiecesWork.View, HeldRestoreJournal.Reader) => B): B = page {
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
          })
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
