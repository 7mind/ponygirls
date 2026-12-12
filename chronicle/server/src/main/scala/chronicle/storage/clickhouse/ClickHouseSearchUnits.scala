package chronicle.storage.clickhouse

import chronicle.{AccountReading, AccountUnit, Check, IndexProfile, SearchPolicy, SearchUnits, SearchUnitsViews, SessionProjection}
import ponygirls.auth.IndexingService
import ponygirls.auth.clickhouse.IndexingPreferenceLayout
import ponygirls.clickhouse.{Found, KeyRange, ReadView, Record, Row, SnapshotQuery, Stage, StagedRow, StagedTable, Staging, UnitLimits, WriteView}
import ponygirls.retrieval.{RetrievalLayout, RetrievalReads, RetrievalUnit}
import ponygirls.retrieval.clickhouse.{ClickHouseRetrieval, PreferenceRows}

/** Dark binding: construction neither prepares the store nor selects a search door. */
private[clickhouse] final class ClickHouseSearchUnits(storage: ClickHouseStorage, deployed: IndexProfile, beforeFence: () => Unit) extends SearchUnits {
  def this(storage: ClickHouseStorage, deployed: IndexProfile) = this(storage, deployed, () => ())

  private val preferences = Some(PreferenceRows(IndexingPreferenceLayout.Kind, IndexingPreferenceLayout.prefix(IndexingService.Chronicle),
    IndexingPreferenceLayout.key, IndexingPreferenceLayout.Enabled, IndexingPreferenceLayout.Epoch, storage.indexingPolicy.defaultEnabled))
  val publicationProfile = SearchUnits.profile(deployed)
  private val pieces = new ClickHouseRetrieval(SessionProjection.piecesNamespace, Some(publicationProfile), SearchPolicy.candidatesPerLeg, preferences, RetrievalLayout.Manifest)
  private val heads = new ClickHouseRetrieval(SessionProjection.headsNamespace, None, SearchPolicy.candidatesPerLeg, preferences, RetrievalLayout.Manifest)

  def tables: List[StagedTable] = (pieces.tables ++ heads.tables).distinct

  /** Bind or validate both lexical markers in an already opened writer. Manifest has no Direct queue to migrate. */
  def initialize(view: WriteView): Unit = List(pieces, heads).foreach { index =>
    Check(index.migrate(view, None).isEmpty, "config", "Manifest binding unexpectedly needs another page")
  }

  def read[A](work: (AccountReading, RetrievalReads, RetrievalReads) => A): A =
    readJoined((_, account, pieces, heads) => work(account, pieces, heads))

  def readJoined[A](work: (ReadView, AccountReading, RetrievalReads, RetrievalReads) => A): A = {
    val (answer, observed) = readSnapshot { (view, account, pieces, heads) =>
      val observed = Epochs.indexing(view)
      (work(view, account, pieces, heads), observed)
    }
    beforeFence()
    storage.requireIndexing(observed)
    answer
  }

  /** For materialized maintenance observations, not reader-authorized delivery or write authority. */
  def readSnapshot[A](work: (ReadView, AccountReading, RetrievalReads, RetrievalReads) => A): A = storage.reading { raw =>
    SearchUnitsViews.scoped { scope =>
      borrowed { check =>
        val view = new BorrowedRead({ check(); raw })
        storage.accountUnits.joinReading(view) { account =>
          work(view, scope.readAccount(account), scope.reads(pieces.reads(view)), scope.reads(heads.reads(view)))
        }
      }
    }
  }

  def write[A](work: (AccountUnit, RetrievalUnit, RetrievalUnit) => A): A =
    writeJoined((_, account, pieces, heads) => work(account, pieces, heads))

  /** The caller makes its final authority check before returning. No refusal is caught on the way out to commit. */
  def writeJoined[A](work: (AccountWrites, AccountUnit, RetrievalUnit, RetrievalUnit) => A): A = storage.writing { raw =>
    ClickHouseRetrieval.joint(raw) { joint =>
      SearchUnitsViews.scoped { scope =>
        borrowed { check =>
          val view = new BorrowedWrite({ check(); raw })
          storage.accountUnits.joining(view) { (archive, account) =>
            work(archive, scope.writeAccount(account), scope.writes(joint.view(pieces), _ => ()), scope.writes(joint.view(heads), _ => ()))
          }
        }
      }
    }
  }

  // SearchUnitsViews protects the neutral views; the native callback views need the same lifetime and thread guard.
  private def borrowed[A](work: (() => Unit) => A): A = {
    val thread = Thread.currentThread()
    var open = true
    try work(() => {
      if (Thread.currentThread() != thread || !open) throw new IllegalStateException("ClickHouse search view used outside its callback")
    }) finally open = false
  }

  private class BorrowedRead(view: => ReadView) extends ReadView {
    def head: Long = view.head
    def stamp: Long = view.stamp
    def maxAnswerBytes: Long = view.maxAnswerBytes
    def get(kind: String, key: String): Option[Row] = view.get(kind, key)
    def range(range: KeyRange): Vector[Row] = view.range(range)
    override def hasAnyKind(kinds: Set[String]): Boolean = view.hasAnyKind(kinds)
    def getAll(keys: Seq[(String, String)], ranges: Seq[KeyRange]): Found = view.getAll(keys, ranges)
    def staged(table: StagedTable, namespace: String, source: String, stage: String, from: Long, limit: Int): Vector[StagedRow] =
      view.staged(table, namespace, source, stage, from, limit)
    def select[A](query: SnapshotQuery)(decode: Record => A): Vector[A] = view.select(query)(decode)
  }
  private final class BorrowedWrite(view: => WriteView) extends BorrowedRead(view) with WriteView {
    def unitLimits: UnitLimits = view.unitLimits
    def put(row: Row): Unit = view.put(row)
    def delete(kind: String, key: String): Unit = view.delete(kind, key)
    def relyOnLease(until: Long): Unit = view.relyOnLease(until)
    def record(stage: Stage): String = view.record(stage)
    def staging: Staging = view.staging
    def attempt[A](work: => A): A = view.attempt(work)
  }
}
