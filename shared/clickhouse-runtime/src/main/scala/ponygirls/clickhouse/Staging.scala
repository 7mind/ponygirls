package ponygirls.clickhouse

import io.circe.Json
import java.nio.charset.StandardCharsets
import scala.concurrent.duration.*

/** A value of a staged row, for the column at the same position in its table. */
enum StagedValue {
  case Text(value: String)
  case Texts(value: scala.collection.immutable.Vector[String])
  case Wholes(value: scala.collection.immutable.Vector[Long])
  case Vector(value: scala.collection.immutable.Vector[Float])
}

/** One row of a staged table under a stage: its ordinal (a `UInt32`) and one value per column of the table. */
final case class StagedRow(ordinal: Long, values: List[StagedValue])

/** One staging step (design 5.2 step 2, 5.7): a stage id that nothing else uses, and the `INSERT`s sent under it, each
  * under a token of its own (`<stage>/<n>`).
  *
  * Guarantees. Until a committed row names the stage, no reader that takes its stage ids from the committed rows
  * of its state sees its rows, whenever they land (invariant I5).
  * [[insert]] returns only after the server acknowledged the whole statement. After an `INSERT` that was not
  * acknowledged the stage is abandoned: nothing more is inserted under it and no unit can record it, whatever landed or
  * lands later; stage the rows again under a new stage. A stage is recorded by at most one unit, whatever becomes of
  * that unit; nothing is inserted under it afterwards. A stage recorded inside a scope of a unit that is then dropped
  * ([[WriteView.attempt]]) is abandoned as well. A stage belongs to the engine that opened it, whose database holds its
  * rows: only a unit of that engine records it ([[WriteView.record]]).
  *
  * Its id begins with the stamp it was opened with, in milliseconds as thirteen digits, then `-` and an id of its
  * own. The stamp is a reading of the server's clock that the opener kept, and not the instant of the opening: a
  * unit's opening read for a stage opened inside the unit, a staging call's one reading for a stage of that call
  * ([[Staging]]). Ids order as their stamps do, which need not be the order in which the stages were opened, and a
  * collection pass tells an old stage by its id alone. Where these comments say that a stage was opened before
  * an instant, or is so old, it is of this stamp. A stage is
  * recorded only while it is young and at or above the stage floor of the recording unit's head: a unit first
  * refuses to record one
  * whose stamp is longer before the unit's own opening read than the staging horizon ([[StageTooOld]];
  * [[CollectionLimits.stagingHorizon]], an hour in production), and reads nothing of the store for it; then one
  * whose stamp is below the stage floor that the store records at the unit's head, where an equal stamp passes
  * ([[WriteView.record]]). The rows of the stages below a recorded stage floor that no version in `control` names
  * are a pass's to remove ([[Collector.remove]]), those of a stage that a unit recorded and whose naming row is not
  * yet published included: recording is not publication, and a name in a unit's own writes protects nothing. So no
  * row names a stage whose rows a pass removed, provided no block is
  * published after the server has forgotten the token of the slot it was sent for: at a block's publication
  * that token alone keeps a header's `prev` the newest header below its slot, and its slot from a second header
  * ([[Collector.remove]] says how the
  * server forgets one, and that no fence is built for it).
  *
  * Limits. A staged `INSERT` is not sent again by the engine. Rows under a stage nothing names stay in the table until
  * a collection pass removes them ([[ClickHouseEngine.collect]]), which one may do only in a table that declares
  * what names its stages ([[StagedTable.named]]), and only below a recorded stage floor. An acknowledged `INSERT` is as durable as a commit: staged tables sync
  * every part ([[StagedTable]]).
  */
final class Stage private[clickhouse] (client: ClickHouseClient, val table: StagedTable, val namespace: String, val source: String, val id: String,
  private[clickhouse] val opened: Long) {
  private var state = Stage.State.Open
  private var statements = 0
  private var acknowledged = 0L

  /** How many rows the server acknowledged under this stage, over its acknowledged `INSERT`s: a count for the
    * adapter's own use. No collection pass reads it or checks anything against it. */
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

  /** Whether the stage was opened through `other`: an engine has one client, for its one database. */
  private[clickhouse] def through(other: ClickHouseClient): Boolean = client eq other

  /** Whether a unit can still record the stage: it was neither recorded nor abandoned. */
  private[clickhouse] def recordable: Boolean = synchronized(state == Stage.State.Open)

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

  /** The id of a stage opened at `opened` (the server's clock, milliseconds since the epoch) with `unique` for its
    * own: thirteen digits, which hold every instant the engine writes ([[Rows.Forever]]), so that ids order by their
    * bytes as their clocks do. */
  private[clickhouse] def id(opened: Long, unique: String): String = {
    require(opened >= 0 && opened <= Rows.Forever, "a stage is opened at a supported instant")
    "%013d".formatLocal(java.util.Locale.ROOT, opened) + "-" + unique
  }
  /** The text that every id of a stage whose stamp is before `instant`, and no id of one stamped at it or later, is
    * below. */
  private[clickhouse] def before(instant: Long): String = "%013d-".formatLocal(java.util.Locale.ROOT, instant.max(0L).min(Rows.Forever))
  /** Where the first `-` of an id with a clock is: an id an engine made before stages had clocks (a UUID) has it
    * elsewhere, and a pass leaves the rows of such a stage alone. */
  private[clickhouse] val ClockDash = 14

  private def line(stage: Stage, row: StagedRow): String = {
    require(row.ordinal >= 0 && row.ordinal <= MaxOrdinal, "an ordinal is a UInt32")
    require(row.values.size == stage.table.columns.size, "one value per staged column")
    val values = stage.table.columns.zip(row.values).map {
      case (StagedColumn.Text(name), StagedValue.Text(value)) => Rows.requireText(value); name -> Json.fromString(value)
      case (StagedColumn.SearchableText(name), StagedValue.Text(value)) => Rows.requireText(value); name -> Json.fromString(value)
      case (StagedColumn.Texts(name, _), StagedValue.Texts(values)) =>
        values.foreach(Rows.requireText); name -> Json.fromValues(values.map(Json.fromString))
      case (StagedColumn.Wholes(name), StagedValue.Wholes(values)) =>
        require(values.forall(_ >= 0), "negative value of an unsigned column"); name -> Json.fromValues(values.map(Json.fromLong))
      case (StagedColumn.Vector(name, dimension), StagedValue.Vector(value)) =>
        require(value.size == dimension, "a vector has the column's dimension")
        name -> Json.fromValues(value.map(item => Json.fromFloat(item).getOrElse(throw new IllegalArgumentException("a vector holds finite numbers"))))
      case _ => throw new IllegalArgumentException("a staged value has its column's type")
    }
    Json.fromFields(List("namespace" -> Json.fromString(stage.namespace), "source" -> Json.fromString(stage.source), "stage" -> Json.fromString(stage.id),
      "ordinal" -> Json.fromLong(row.ordinal)) ++ values).noSpaces
  }
}

/** A unit was asked to record a stage that a collection pass may take, while nothing names it, for one that nothing
  * ever will name. The stage is spent, as after an `INSERT` that was not acknowledged: it takes no more rows and no
  * unit records it. Nothing is wrong with the unit, which can go on, and to which `record` returned no id: nothing of
  * the unit names the stage. The refusal is one of two, and its text says which. `record` makes the two checks in
  * this order, and passing one says nothing of the other, for the stage of a retry either.
  *
  * By the engine's own staging horizon (`stageFloor` is None): the stage's stamp is longer before the unit's opening
  * read than the staging horizon allows ([[CollectionLimits.stagingHorizon]]; `age` is more than `most`). Nothing was
  * read of the store, so the refusal says nothing of the stage floor.
  *
  * By the store's stage floor (`stageFloor` is that instant), only where the age passed (`age` is at most `most`):
  * the stage's opening stamp is below the stage floor that the store records at the unit's head ([[Floor.stages]];
  * an equal stamp passes). The rows of the unnamed stages below that instant are a pass's to remove, and one may
  * have removed this one's.
  *
  * After either, a new stage under which the rows are staged again is judged by the same two checks of the unit
  * that records it, and is refused by neither where its stamp is no longer before that unit's opening read than the
  * staging horizon and at or above the stage floor of that unit's head. Who kept the stamp, a unit or the one reading
  * of a staging call, plays no part in either. A pass's candidate for the stage floor is the stamp of its unit's
  * opening read less the pass's offset ([[Collector.unnamedBefore]]), and what the pass records is the greater of
  * that and the stage floor recorded before. On a clock that keeps time, and over a store that records no higher
  * stage floor, a refusal by the stage floor is then of a stage whose writer was slower than the pass's choice
  * allows. Where the stage floor is ahead of the server's clock, whatever put it there (a pass
  * on a clock that had stepped forward, or a clock set back behind the floor of a pass on true time), every stage
  * whose opening stamp is read from the clock while it is behind that instant is below it, and no pass lowers it:
  * a stamp read once the clock has reached the instant is not below it. A stamp that a unit or a staging call
  * kept from a clock that was ahead can be at or above that instant and is not guaranteed to be (the README's "The
  * stage floor").
  *
  * `ahead` is of a refusal by the stage floor alone, which is of a stage whose age passed: the stage floor less the
  * stamp of the unit's opening read, and nothing where that stamp is not below the floor. A refusal by the age gives
  * nothing, whatever the stage floor is. It is of the unit's opening read, and not of the clock when `record` runs.
  * So where a refusal by the floor gives more than nothing, a stage that carries this unit's opening stamp, as one
  * opened inside the unit does, is below that stage floor as well; where it gives nothing, the unit's opening stamp
  * is not below the stage floor; and neither says whether a stage whose stamp is read from the clock later passes.
  *
  * @param age the stamp of the unit's opening read less the stage's stamp, both of the server's clock: below
  *   nothing where the stage's stamp is the later one
  * @param most the staging horizon of the engine that refused
  * @param stageFloor the stage floor that refused the stage, the server's clock in milliseconds since the epoch; None
  *   where the engine's own staging horizon refused it
  * @param ahead how far the stage floor is ahead of the unit's opening read: the stage floor less that read's stamp,
  *   nothing where the stamp is not below it, and nothing where the staging horizon refused
  */
final class StageTooOld private[clickhouse] (val age: FiniteDuration, val most: FiniteDuration, val stageFloor: Option[Long], val ahead: FiniteDuration)
  extends IllegalStateException(stageFloor match {
    case None => s"the stage was opened ${age.toMillis} ms before the unit, more than the staging horizon of ${most.toMillis} ms: " +
      "rows staged again are recorded where the new stage was opened no longer than the staging horizon before the opening read of the unit that records it, " +
      "and not before the floor that the store records for stages at that unit's head"
    case Some(floor) if ahead > Duration.Zero =>
      s"the stage was opened before the store's stage floor $floor (the server's clock, milliseconds), which is ${ahead.toMillis} ms ahead of the clock as this unit read it: " +
        "a collection pass may have removed the stage's rows, and a stage opened by the clock as this unit read it is below that instant as well; " +
        "rows staged again are recorded where the new stage's opening stamp is at or above the stage floor at the head of the unit that records it, " +
        "and no longer than the staging horizon before that unit's opening read"
    case Some(floor) =>
      s"the stage was opened before the store's stage floor $floor (the server's clock, milliseconds), ${age.toMillis} ms before the unit and within the staging horizon: " +
        "a collection pass may have removed its rows; " +
        "rows staged again are recorded where the new stage's opening stamp is at or above the stage floor at the head of the unit that records it, " +
        "and no longer than the staging horizon before that unit's opening read; this refusal does not say whether a stage opened by the server's clock as it is now passes"
  })

/** Opens stages. Usable inside a unit of work and outside one (design 5.7: a batch can take minutes and must not hold
  * the queue).
  *
  * `at`: the server's clock for the ids of the stages it opens. Inside a unit it is the unit's opening read
  * ([[ReadView.stamp]]), so opening a stage there sends nothing, and the stage carries that stamp whenever in the
  * unit it is opened. Outside a unit there is no such reading: one staging call
  * ([[ClickHouseEngine.staging]]) reads the clock once, where it first opens a stage (a reading that had no answer
  * is made again where the call next opens one), and every stage of the call carries that reading, whenever in the
  * call it is opened. (Each stage of a call read the clock by a statement of its own: the five
  * stages of a revision cost Chronicle's ingest five statements, where one reading says as much for what the clock
  * of a stage is for. Slice X9.) What a stage's stamp is for: where the stage is recorded, the recording unit's
  * opening stamp less it is the stage's age, and it is compared with the stage floor of that unit's head
  * ([[WriteView.record]]); and a pass compares it with its stage floor. The reading is taken before the stage that
  * carries it is opened, or as it is. Nothing orders it against the opening read of the unit that records the
  * stage: a unit can open before the call's first stage reads the clock, and the age is below nothing only where
  * the stage's stamp is the greater of the two, which passes. The age is those two stamps and nothing else: what
  * the call lasts is no part of it, and neither is the time at which `record` runs. A stage is refused for its age
  * ([[StageTooOld]]) where the recording unit's opening stamp is more than the staging horizon above the stage's
  * stamp, and by no unit whose opening stamp is not, however long the call or that unit has gone on. */
final class Staging private[clickhouse] (client: ClickHouseClient, ids: () => String, at: Option[() => Long], server: ServerClock) {
  /** A staging that reads the server's clock for each stage, as its engine reads it ([[ServerClock]]). */
  private[clickhouse] def this(client: ClickHouseClient, ids: () => String, server: ServerClock) = this(client, ids, None, server)
  /** The same by itself, which holds the server's clock against its own readings alone. */
  private[clickhouse] def this(client: ClickHouseClient, ids: () => String) = this(client, ids, None, new ServerClock(client, new FaultLatch))
  /** The same for a unit whose opening read was at `stamp`. */
  private[clickhouse] def within(stamp: Long): Staging = new Staging(client, ids, Some(() => stamp), server)
  /** The same for one staging call outside a unit ([[ClickHouseEngine.staging]]): the server's clock is read once,
    * by the first stage the call opens (again by the next, where that reading had no answer), and every stage of
    * the call carries that reading. A call that opens no stage reads nothing. */
  private[clickhouse] def call(): Staging = {
    lazy val read = reading()
    new Staging(client, ids, Some(() => read), server)
  }

  private def reading(): Long = server.stamp() match {
    case Answer.Done(Vector(stamp)) => stamp
    case other => throw Statements.unavailable(other)
  }
  private def clock(): Long = at.fold(reading())(_())

  /** Whether `stage` was opened through this engine, which is where its rows are. */
  private[clickhouse] def opened(stage: Stage): Boolean = stage.through(client)
  /** A stage under a fresh id for rows of `source` in `namespace`. Inside a unit nothing is sent until its first
  * [[Stage.insert]]; outside one, the first stage of a staging call sends the statement that reads the server's
  * clock, for the ids of all the call's stages.
  * The namespace and the source are ones that [[ReadView.staged]] can name, as a kind and a key are
  * ([[WriteView.put]]): a longer one is refused here with an `IllegalArgumentException` that names the limit,
  * before anything is sent. The stage's id is the engine's.
  * @throws ClickHouseFailure `store-unavailable` when the clock's statement had no answer; `store-fault`, raised
  *   here, when the clock it read is earlier than the engine had read it before by more than the tolerance
  *   ([[ServerClock]]); no stage is opened */
  def open(table: StagedTable, namespace: String, source: String): Stage = {
    Rows.requireText(namespace)
    Rows.requireText(source)
    client.requests.nameable("namespace", namespace)
    client.requests.nameable("source", source)
    val opened = clock()
    new Stage(client, table, namespace, source, Stage.id(opened, ids()), opened)
  }
}
