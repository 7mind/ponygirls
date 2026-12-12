package chronicle.storage.clickhouse

import chronicle.EmbeddingSpaceChange.Record
import io.circe.Json
import java.time.Instant
import java.time.format.DateTimeParseException
import java.util.UUID
import ponygirls.clickhouse.{Columns, ReadView, Row}

private[clickhouse] final case class ContinuedRun(source: UUID, run: (UUID, UUID), donor: (UUID, UUID))

private[clickhouse] object ContinuedRunRow extends RowCodec[ContinuedRun] {
  import Stored.*
  type Run = (UUID, UUID)
  val kind: Kind = ChronicleKinds.Continue
  private def key(source: UUID, run: Run): String = kind.key(source, run._1, run._2)
  def row(value: ContinuedRun): Row = Row(kind.name, key(value.source, value.run), Json.obj(
    "job" -> OwnerOperationRows.uuid(value.donor._1), "run" -> OwnerOperationRows.uuid(value.donor._2)).noSpaces, Columns.empty)
  def value(row: Row): ContinuedRun = {
    val key = parts(kind, row.key)
    val body = fields(kind, row.body)
    ContinuedRun(id(kind, key(0)), id(kind, key(1)) -> id(kind, key(2)), body.id(kind, "job") -> body.id(kind, "run"))
  }
  /** The caller already holds claim authority over this live source in the same snapshot. */
  def previous(view: ReadView, source: UUID, run: Run): Option[Run] = view.get(kind.name, key(source, run)).map { held =>
    val edge = value(held)
    if (edge.source != source || edge.run != run) broken(kind)
    edge.donor
  }
}

private[clickhouse] object SpaceChangeRow extends RowCodec[(Long, Record)] {
  import Stored.*
  val kind: Kind = ChronicleKinds.SpaceChange
  val latest = kind.page()(None, 1).copy(reverse = true)
  def row(value: (Long, Record)): Row = {
    val (order, change) = value
    Row(kind.name, kind.key(order), Json.obj(
      "at" -> Json.fromString(change.at.toString), "profile" -> Json.fromString(change.profile), "space" -> Json.fromString(change.space),
      "earlierProfiles" -> Json.fromInt(change.earlierProfiles), "owners" -> Json.fromInt(change.owners), "jobsEnded" -> Json.fromInt(change.jobsEnded),
      "jobsQueued" -> Json.fromInt(change.jobsQueued), "failuresCarried" -> Json.fromInt(change.failuresCarried), "runsContinued" -> Json.fromInt(change.runsContinued),
      "chainsDropped" -> Json.fromInt(change.chainsDropped)).noSpaces, Columns.empty)
  }
  def value(row: Row): (Long, Record) = {
    val order = row.key.toLongOption.filter(n => n > 0L && kind.key(n) == row.key).getOrElse(broken(kind))
    val body = fields(kind, row.body)
    val at = try Instant.parse(body.text(kind, "at")) catch { case _: DateTimeParseException => broken(kind) }
    def count(name: String): Int = {
      val held = body.number(kind, name)
      if (held < 0) broken(kind) else held
    }
    order -> Record(at, body.text(kind, "profile"), body.text(kind, "space"), count("earlierProfiles"), count("owners"), count("jobsEnded"),
      count("jobsQueued"), count("failuresCarried"), count("runsContinued"), count("chainsDropped"))
  }
}
