package chronicle.storage.clickhouse

import cats.effect.unsafe.implicits.global
import chronicle.*
import java.nio.file.{Files, Path}
import java.util.UUID
import ponygirls.clickhouse.{Columns, Row}
import ponygirls.retrieval.AdoptedManifest
import scala.concurrent.duration.*

private[clickhouse] object ClickHouseSearchFillFixture {
  import ChronicleKinds.*
  import ClickHousePiecesFillFixtures.{Limit, Owner, World}

  val Pace = 1.milli
  def walk(w: World, countLimit: Int = Limit, on: Option[ClickHouseStorage] = None, saved: Option[AdoptedManifest] = None): ClickHouseSearchFillWalk =
    new ClickHouseSearchFillWalk(on.getOrElse(w.storage), w.catalog, saved, countLimit, SearchFill.Retries, SearchFill.RetryPause)

  def load: String = Files.readString(Path.of("/proc/loadavg")).takeWhile(_ != ' ')
  def slots(f: ClickHouseFixture): Long = f.db.rows("SELECT count() AS n FROM control WHERE kind = 'commit'").head.whole("n")
  def jobs(f: ClickHouseFixture): Long = f.db.rows(s"SELECT count() AS n FROM control WHERE kind = '${Job.name}'").head.whole("n")

  def readIndex(w: World, id: UUID): (PiecesSwitch.IndexPoint, PiecesSwitch.IndexPoint) = w.independent.readSnapshot { (_, _, pieces, heads) =>
    PiecesSwitch.point(pieces, id.toString) -> PiecesSwitch.point(heads, id.toString)
  }
  def markPurged(w: World, source: UUID): Unit = w.storage.writing { view =>
    require(PurgedSources.mark(new AccountWrites(view), Owner, source))
    // The permanent row is sufficient even after physical erasure has finished.
    view.delete(PurgeQ.name, PurgeQ.key(source))
  }

  def ended(w: World, ids: Seq[UUID]): Unit = w.storage.writing { view =>
    ids.foreach(id => view.put(Row(Tombstone.name, Tombstone.key(id), Owner, Columns.empty)))
  }
  def padding: Vector[UUID] = Vector.tabulate(SearchFillWalk.PageSize - 1)(i => new UUID(0L, i.toLong))

  def run(lane: ClickHouseSearchFillWalk, lines: scala.collection.mutable.Buffer[String]): Boolean =
    lane.run(Pace, line => { lines += line; () }).unsafeRunSync()
}
