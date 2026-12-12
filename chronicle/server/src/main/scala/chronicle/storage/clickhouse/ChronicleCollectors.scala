package chronicle.storage.clickhouse

import chronicle.{Check, CollectorProgress, CollectorProgressStore, Wire}
import chronicle.api.{CollectorProgressAck, CollectorProgressUpdate}
import io.circe.Json
import java.time.Instant
import ponygirls.clickhouse.{Columns, ReadView, Row, SnapshotQuery, SnapshotTable}

/** A collector's last report as an owner's store keeps it ([[ChronicleKinds.Collector]]): the report as it came, and
  * when it was received; the sequence in `n1`. */
private[clickhouse] final case class StoredReport(owner: String, report: CollectorProgressUpdate, received: Instant)
private[clickhouse] object CollectorRow extends RowCodec[StoredReport] {
  import Stored.*
  val kind: Kind = ChronicleKinds.Collector
  def row(value: StoredReport): Row = Row(kind.name, kind.key(value.owner, value.report.collectorId),
    Json.obj("report" -> Wire.encode(CollectorProgressUpdate.codecJson, value.report), "received" -> Json.fromString(value.received.toString)).noSpaces, Columns.empty.copy(n1 = value.report.sequence))
  private val strict = new io.circe.jawn.JawnParser(None, allowDuplicateKeys = false)
  def value(row: Row): StoredReport = checked(row, _ => ())._1
  def checked[A](row: Row, admit: Json => A): (StoredReport, A) = {
    val body = strict.parse(row.body).toOption.flatMap(_.asObject).getOrElse(broken(kind))
    val raw = body.json(kind, "report")
    val proof = admit(raw)
    val report = try Wire.decode(CollectorProgressUpdate.codecJson, raw) catch { case _: chronicle.DomainError => broken(kind) }
    val received = try Instant.parse(body.text(kind, "received")) catch { case _: java.time.format.DateTimeParseException => broken(kind) }
    val components = parts(kind, row.key)
    val owner = text(kind, components.head)
    if (report.sequence != row.columns.n1 || row.key != kind.key(owner, report.collectorId)) broken(kind)
    StoredReport(owner, report, received) -> proof
  }
}

/** The collectors' progress of an owner, for the statements of a unit. */
private[clickhouse] object Collectors {
  import ChronicleKinds.Collector
  /** An owner has at most `CollectorProgress.maxCollectors` collectors, each a row of at most
    * `CollectorProgress.maxBodyBytes` of report: a page is fetched in ranges of this many rows. */
  val PageRows = 25
  /** How many collectors the owner has in the unit's state: one statement, which answers a number. */
  def count(view: ReadView, owner: String): Long =
    view.select(SnapshotQuery("SELECT count() AS collectors FROM c", List(SnapshotTable("c", Collector.name, Collector.prefix(owner))), Nil, None))(_.whole("collectors")).head
  /** The owner's collectors with their last reports, in the order of their ids' UTF-8 bytes ([[Claims.textOrder]]), as
    * PostgreSQL answers them by `ORDER BY collector_id` under the C collation. They are read in ranges of [[PageRows]]
    * rows in the order of the keys, which is the ids' order only for ids that a key holds as they are: a key writes an
    * id's `/` as `%2F`, its `%` as `%25` and an empty id as `%` ([[Keys.text]]), so `a/b` comes before `a-b` there.
    * The port's caller admits none of these in an id (`CollectorProgress.validate`); the store keeps whatever a key
    * holds, so the rows, a hundred at the most, are put in the ids' order here. */
  def of(view: ReadView, owner: String): List[StoredReport] = {
    val rows = List.newBuilder[Row]
    var last = view.range(Collector.page(owner)(None, PageRows))
    rows ++= last
    while (last.size == PageRows) { last = view.range(Collector.page(owner)(Some(last.last.key), PageRows)); rows ++= last }
    rows.result().map(CollectorRow.value).sortBy(_.report.collectorId)(using Claims.textOrder)
  }
}

/** `CollectorProgressStore` on the ClickHouse storage (slice A4a of the design): `ch.collector`, a row for each of an
  * owner's collectors, written by the unit of a report that is newer than the one the row holds.
  *
  * A report is one unit that may write. It reads the owner's user row and the collector's row in one statement, and
  * decides at its own head: `unauthorized` unless the owner is an enabled user; a report whose sequence is not above
  * the kept one is acknowledged with the kept sequence and writes nothing, so the unit sends no block; a collector the
  * owner does not have yet is counted in (one statement more, which answers a number) and refused `invalid` beyond
  * `CollectorProgress.maxCollectors`. The count and the row are of one head: of two reports that would each make an
  * owner's hundredth collector, in one process the second finds a hundred, and between processes the second is
  * refused `conflict-with-writer` and, made again, finds a hundred. What Activity shows of a collector is this row,
  * read in the unit of Activity's read: no other unit writes it.
  *
  * A collector's id is a part of its row's key, and a caller's text in a key is at most `Keys.MaxText`, 14,000
  * characters: a report whose collector id is longer is refused `invalid` on this store, where PostgreSQL keeps an id
  * of any length. The port's caller bounds an id at 128 characters (`CollectorProgress.validate`), far below it. */
final class ClickHouseCollectorProgress private[clickhouse] (storage: ClickHouseStorage) extends CollectorProgressStore {
  import ChronicleKinds.{Collector, User}
  def update(owner: String, report: CollectorProgressUpdate, receivedAt: Instant): CollectorProgressAck = {
    Check(Keys.fits(owner), "unauthorized", "owner disabled")
    // The port's caller bounds a collector's id at 128 characters (`CollectorProgress.validate`); one that no key holds is none.
    Check(Keys.fits(report.collectorId), "invalid", "invalid collector identifier or error code")
    storage.unit(Units.CollectorReport) { view =>
      val found = view.getAll(Vector(User.name -> User.key(owner), Collector.name -> Collector.key(owner, report.collectorId)), Nil).rows
      Check(found(0).map(UserRow.value).exists(_.enabled), "unauthorized", "owner disabled")
      val kept = found(1).map(CollectorRow.value)
      if (kept.exists(_.report.sequence >= report.sequence)) CollectorProgressAck(kept.get.report.sequence, false)
      else {
        if (kept.isEmpty) Check(Collectors.count(view, owner) < CollectorProgress.maxCollectors, "invalid", "collector identity limit")
        view.put(CollectorRow.row(StoredReport(owner, report, receivedAt)))
        CollectorProgressAck(report.sequence, true)
      }
    }
  }
  def status(owner: String): List[(CollectorProgressUpdate, Instant)] =
    if (!Keys.fits(owner)) Nil else storage.reading(view => Collectors.of(view, owner).map(kept => kept.report -> kept.received))
}
