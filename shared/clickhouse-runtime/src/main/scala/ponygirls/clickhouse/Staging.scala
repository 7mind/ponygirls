package ponygirls.clickhouse

import io.circe.Json
import java.nio.charset.StandardCharsets

/** A value of a staged row, for the column at the same position in its table. */
enum StagedValue {
  case Text(value: String)
  case Vector(value: scala.collection.immutable.Vector[Float])
}

/** One row of a staged table under a stage: its ordinal (a `UInt32`) and one value per column of the table. */
final case class StagedRow(ordinal: Long, values: List[StagedValue])

/** One staging step (design 5.2 step 2, 5.7): a stage id that nothing else uses, and the `INSERT`s sent under it, each
  * under a token of its own (`<stage>/<n>`).
  *
  * Guarantees. Until a committed unit records the stage, no reader sees its rows, whenever they land (invariant I5).
  * [[insert]] returns only after the server acknowledged the whole statement. After an `INSERT` that was not
  * acknowledged the stage is abandoned: nothing more is inserted under it and no unit can record it, whatever landed or
  * lands later; stage the rows again under a new stage. A stage is recorded by at most one unit, whatever becomes of
  * that unit; nothing is inserted under it afterwards. A stage recorded inside a scope of a unit that is then dropped
  * ([[WriteView.attempt]]) is abandoned as well.
  *
  * Limits. A staged `INSERT` is not sent again by the engine. Rows under a stage nothing names stay in the table until
  * they are collected (design 5.8: not built). An acknowledged `INSERT` is as durable as a commit: staged tables sync
  * every part ([[StagedTable]]).
  */
final class Stage private[clickhouse] (client: ClickHouseClient, val table: StagedTable, val namespace: String, val source: String, val id: String) {
  private var state = Stage.State.Open
  private var statements = 0
  private var acknowledged = 0L

  /** The rows the server acknowledged under this stage: what a recording row carries as a check for the collector. */
  def rows: Long = synchronized(acknowledged)

  /** One `INSERT` of `batch` under this stage.
    * @throws ClickHouseFailure `store-unavailable` when the server did not acknowledge it; the stage is then abandoned */
  def insert(batch: Seq[StagedRow]): Unit = synchronized {
    require(state == Stage.State.Open, "the stage takes no more rows")
    require(batch.nonEmpty, "an INSERT has rows")
    val lines = batch.map(Stage.line(this, _) + "\n").mkString.getBytes(StandardCharsets.UTF_8)
    val token = s"$id/${statements + 1}"
    statements += 1
    client.command(Statements.stage(table, token, lines)) match {
      case Answer.Done(_) => acknowledged += batch.size
      case other =>
        state = Stage.State.Abandoned
        throw Statements.unavailable(other)
    }
  }

  /** Called by the one unit that records the stage. */
  private[clickhouse] def record(): String = synchronized {
    require(state == Stage.State.Open, "the stage is abandoned or already recorded")
    state = Stage.State.Recorded
    id
  }

  /** Called when the scope of a unit that recorded the stage is dropped ([[WriteView.attempt]]): the row that would
    * have named the stage is gone, and the stage is spent as after an `INSERT` that was not acknowledged. */
  private[clickhouse] def abandon(): Unit = synchronized { state = Stage.State.Abandoned }
}
object Stage {
  private enum State { case Open, Abandoned, Recorded }
  private val MaxOrdinal = 4294967295L

  private def line(stage: Stage, row: StagedRow): String = {
    require(row.ordinal >= 0 && row.ordinal <= MaxOrdinal, "an ordinal is a UInt32")
    require(row.values.size == stage.table.columns.size, "one value per staged column")
    val values = stage.table.columns.zip(row.values).map {
      case (StagedColumn.Text(name), StagedValue.Text(value)) => Rows.requireText(value); name -> Json.fromString(value)
      case (StagedColumn.SearchableText(name), StagedValue.Text(value)) => Rows.requireText(value); name -> Json.fromString(value)
      case (StagedColumn.Vector(name, dimension), StagedValue.Vector(value)) =>
        require(value.size == dimension, "a vector has the column's dimension")
        name -> Json.fromValues(value.map(item => Json.fromFloat(item).getOrElse(throw new IllegalArgumentException("a vector holds finite numbers"))))
      case _ => throw new IllegalArgumentException("a staged value has its column's type")
    }
    Json.fromFields(List("namespace" -> Json.fromString(stage.namespace), "source" -> Json.fromString(stage.source), "stage" -> Json.fromString(stage.id),
      "ordinal" -> Json.fromLong(row.ordinal)) ++ values).noSpaces
  }
}

/** Opens stages. Usable inside a unit of work and outside one (design 5.7: a batch can take minutes and must not hold
  * the queue). */
final class Staging private[clickhouse] (client: ClickHouseClient, ids: () => String) {
  /** A stage under a fresh id for rows of `source` in `namespace`. Nothing is sent until its first [[Stage.insert]].
    * The namespace and the source are ones that [[ReadView.staged]] can name, as a kind and a key are
    * ([[WriteView.put]]): a longer one is refused here with an `IllegalArgumentException` that names the limit. The
    * stage's id is the engine's. */
  def open(table: StagedTable, namespace: String, source: String): Stage = {
    Rows.requireText(namespace)
    Rows.requireText(source)
    client.requests.nameable("namespace", namespace)
    client.requests.nameable("source", source)
    new Stage(client, table, namespace, source, ids())
  }
}
