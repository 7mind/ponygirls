package ponygirls.clickhouse

import io.circe.Json
import java.nio.charset.StandardCharsets
import java.util.concurrent.CompletableFuture
import ponygirls.storage.StorageFailureClass
import scala.concurrent.duration.*
import scala.util.control.NonFatal

/** A bounded read of one kind in the order of the keys' UTF-8 bytes: the keys that start with `prefix` and lie strictly
  * beyond `beyond` in the direction of the read (after it, or before it when `reverse`), at most `limit` of them. */
final case class KeyRange(kind: String, prefix: String, beyond: Option[String], limit: Int, reverse: Boolean) {
  private[clickhouse] def validate(): Unit = {
    Rows.requireName(kind)
    (prefix :: beyond.toList).foreach(Rows.requireText)
    require(limit >= 1, "a range read is bounded")
  }
  /** Whether a key of `ofKind` is one the range reads, whatever the limit: decided on this side of the wire as the
    * server decides it in [[ReadView.range]], by the UTF-8 bytes of the keys. */
  private[clickhouse] def holds(ofKind: String, key: String): Boolean =
    ofKind == kind && key.startsWith(prefix) && beyond.forall(bound => if (reverse) Rows.keyOrder.lt(key, bound) else Rows.keyOrder.gt(key, bound))
  /** The rows of the range among `rows` of its kind, each of which [[holds]]: in the range's order, at most its limit. */
  private[clickhouse] def first(rows: Iterable[Row]): Vector[Row] = {
    val ordered = rows.toVector.sortBy(_.key)(using Rows.keyOrder)
    (if (reverse) ordered.reverse else ordered).take(limit)
  }
}

/** What [[ReadView.getAll]] read: `rows` holds, at the place of each key asked, its row or None; `ranges`, at the place
  * of each range asked, its rows in the range's order. */
final case class Found(rows: Vector[Option[Row]], ranges: Vector[Vector[Row]])

/** One [[ReadView.getAll]] found rows that measure more than one call may be answered ([[ReadLimits.answerBytes]]).
  *
  * Of the bounds of a call it is the one a caller cannot keep by itself: it depends on what the store holds, not on
  * what was asked. So it has this type of its own, which an adapter matches to read the same keys and ranges by
  * [[ReadView.get]] and [[ReadView.range]], or in smaller calls; nothing is wrong with the unit, whose snapshot the
  * call did not leave. What a caller got wrong (too many keys or ranges, a key that travels in more than the server
  * takes, malformed text) is refused with an `IllegalArgumentException` that is not of this type. This type is
  * itself an `IllegalArgumentException`, as the refusal was before it had a type: match it first.
  *
  * @param measured what the rows found measure, by the engine's measure of a block (512 bytes a row and its text)
  * @param most the most that the rows of one call may measure
  */
final class AnswerTooLarge private[clickhouse] (val measured: Long, val most: Long)
  extends IllegalArgumentException(s"getAll: the rows found measure $measured bytes, more than $most")

/** What one [[ReadView.getAll]] may ask and be answered. Beyond one of the two bounds of what is asked the call is
  * refused with an `IllegalArgumentException` that names the bound, before anything is sent: the caller asked too
  * much. So is a call whose statement the server would not take, as every statement is ([[RequestLimits]]). Beyond the
  * third bound, which depends on the rows the store holds, it is refused with [[AnswerTooLarge]]. Either way nothing
  * is wrong with the unit, which may read otherwise.
  *
  * @param keys the keys of one call
  * @param ranges the ranges of one call
  * @param answerBytes the engine's measure of the rows found (that of a block: 512 bytes a row and its text in UTF-8)
  */
final case class ReadLimits(keys: Int, ranges: Int, answerBytes: Long)
object ReadLimits {
  /** What one call may ask: 256 keys and 64 ranges, which a group of 32 units that each compare eight rows and read
    * two ranges asks (the Chronicle design's 4.1 and 4.5); a larger group reads in several calls, or needs keys that
    * travel otherwise than as a parameter each.
    *
    * The server's limit is on the fields of a request ([[RequestLimits.fields]], 1 000), which every statement keeps;
    * the two numbers are what a caller can count beforehand, and they are held against that limit by the count itself
    * ([[LargestCallFields]]). A call's request has the fields of every such statement of the engine (its settings and
    * its query id), three for the snapshot and the bound, and its parameters: one for each kind among the keys, one
    * for each key, and three for each range, or four when it has a bound.
    *
    * The first form of these bounds, 1 024 keys and 128 ranges, had not been sent to a server. Sent, that call is
    * refused: it has 1 449 fields. */
  val MaxKeys = 256
  val MaxRanges = 64
  /** The fields of the request of a call at the two bounds in its largest form, every key of a kind of its own and
    * every range beyond a key: 808 today. Counted on the statement the engine builds for that call, as the client
    * counts the fields of every request it sends, so that it follows whatever the engine comes to send with every
    * statement; were it more than the server takes, the two bounds would promise a call that is then refused, and
    * no engine starts. */
  private[clickhouse] val LargestCallFields: Int = ClickHouseClient.fields(Statements.all(Snapshot(0, 0, 0, 0),
    Vector.tabulate(MaxKeys)(index => s"kind$index" -> "key"), Vector.fill(MaxRanges)(KeyRange("kind", "", Some("key"), 1, reverse = false) -> 1L), 0))
  require(LargestCallFields <= RequestLimits.server.fields, s"a call of $MaxKeys keys and $MaxRanges ranges is a request of $LargestCallFields fields: the server takes ${RequestLimits.server.fields}")
  /** JSON may write one byte of text as six (`\u0000`), and 512 bytes a row cover what else a row costs there: rows
    * that measure a sixth of the client's answer bound arrive within it. */
  val AnswerShare = 6
  /** The bounds of an engine whose client accepts answers of `maxAnswerBytes` ([[EngineConfig.maxAnswerBytes]]). */
  def of(maxAnswerBytes: Long): ReadLimits = ReadLimits(MaxKeys, MaxRanges, ((maxAnswerBytes - Rows.RowOverheadBytes) / AnswerShare).max(0L))
}

/** A table of a snapshot statement: under `name`, the rows of `kind` in the unit's state whose keys start with `prefix`
  * (`""`: all of the kind), or with one of `also` ([[SnapshotTable.under]]). Its columns are `key String`,
  * `body String`, `s1 String`, `s2 String`, `n1 Int64`, `n2 Int64`, `t1 Int64` (microseconds since the epoch),
  * `a1 Array(String)`, `a2 Array(String)`: one row per key, its newest version at the snapshot; a deleted key has no
  * row. A table of several prefixes is read in one pass over `control`, a term on the primary key for each prefix,
  * where a table for each prefix is a read each (the Chronicle design's M9); a key under two of its prefixes is one
  * row. */
final case class SnapshotTable(name: String, kind: String, prefix: String, also: List[String] = Nil) {
  private[clickhouse] def prefixes: List[String] = prefix :: also
  private[clickhouse] def validate(): Unit = {
    require(name.matches(Endpoint.Identifier) && !name.startsWith(SnapshotQuery.Reserved) && !SnapshotQuery.Tables.contains(name), "invalid snapshot table name")
    Rows.requireName(kind)
    prefixes.foreach(Rows.requireText)
    require(prefixes.size <= SnapshotTable.MaxPrefixes, s"more than ${SnapshotTable.MaxPrefixes} prefixes")
  }
}
object SnapshotTable {
  /** The prefixes of one table. Each is a parameter of the statement and so a field of its request, of which the
    * server takes 1 000 with everything else the request carries ([[RequestLimits.fields]]): a statement whose
    * tables' prefixes and own parameters are more than that is refused where the unit runs it
    * ([[ReadView.select]]). */
  val MaxPrefixes = 128
  /** The table of the rows of `kind` whose keys start with one of `prefixes`, of which there is at least one. */
  def under(name: String, kind: String, prefixes: List[String]): SnapshotTable = {
    require(prefixes.nonEmpty, "a snapshot table has a prefix")
    SnapshotTable(name, kind, prefixes.head, prefixes.tail)
  }
}

/** An adapter's own `SELECT` at a unit's snapshot (design 5.5): a filter, an order, an aggregate or a join over the
  * typed columns, a search over staged rows. `text` is one `SELECT` without a `FORMAT` clause; it reads the state
  * through `tables`, by their names, and takes its values through `parameters` (`{name:Type}` in the text; names that
  * start with `snapshot_` are the engine's). See [[ReadView.select]] for what it may assume and must not do.
  *
  * `within` is a bound of its own for this statement, in whole milliseconds: the server ends the statement once it has
  * run that long, and the read then fails `unit-too-long`, as a read after the snapshot's deadline does (it ends the
  * unit). Without it the statement has the bound of every statement of the engine, after which it fails
  * `store-unavailable`.
  *
  * It is at most the engine's bound for every statement (`StatementLimits.serverSeconds`, 20 s in production): a bound
  * of its own ends a statement earlier, it never lets one run longer. A larger one is refused with an
  * `IllegalArgumentException` where the unit runs the statement ([[ReadView.select]]), before anything is sent, and the
  * unit goes on. The reason is the client's wait, which is every statement's (`StatementLimits.deadline`, 25 s in
  * production, five more than the engine's bound): the server's end of the statement has to arrive while the client
  * still waits, or the client gives the statement up first, as `store-unavailable` and not as the `unit-too-long`
  * promised here, and the statement runs on at the server. For the same reason the bound is at most the client's wait
  * less a second ([[StatementLimits.AnswerMargin]]), which is the smaller of the two only in an engine whose client
  * waits less than a second longer than its server lets a statement run: there a bound equal to the wait would have
  * the server and the client give up together. */
final case class SnapshotQuery(text: String, tables: List[SnapshotTable], parameters: List[(String, Parameter)], within: Option[FiniteDuration] = None) {
  private[clickhouse] def validate(): Unit = {
    within.foreach(bound => require(bound >= 1.milli && bound <= 1.hour && bound.toMicros % 1000 == 0, "invalid statement bound"))
    Rows.requireText(text)
    require(text.trim.matches("(?is)select\\s.*"), "a snapshot statement is one SELECT")
    require(tables.nonEmpty, "a snapshot statement reads the state through its tables")
    tables.foreach(_.validate())
    require(tables.map(_.name).distinct.size == tables.size, "duplicate snapshot table")
    tables.foreach(table => require(("\\b" + table.name + "\\b").r.findFirstIn(text).nonEmpty, "the statement does not read a table it declares"))
    parameters.foreach((name, _) => require(name.matches(Endpoint.Identifier) && !name.startsWith(SnapshotQuery.Reserved), "invalid parameter name"))
    require(parameters.map(_._1).distinct.size == parameters.size, "duplicate parameter")
  }
}
object SnapshotQuery {
  private[clickhouse] val Reserved = "snapshot_"
  private[clickhouse] val Tables = Set("control", "incarnation")
}

/** What a unit of work reads: one state of the store, the state at the head the unit opened at (invariant I4: per kind
  * and key the version with the greatest slot not above the head, unless it is deleted).
  *
  * Guarantees. Every read of the unit sees that state, whatever commits meanwhile, in this process or another, and
  * sees no part of any other unit. Reads are exact.
  *
  * Limits. A snapshot is usable until the unit's deadline (the engine's unit duration from the opening read, by the
  * server's clock): a later read fails `unit-too-long`. A read that the server or the network fails ends the unit
  * `store-unavailable`; a unit whose read failed never commits, whatever its `work` returns.
  */
trait ReadView {
  /** The slot of the newest header when the unit opened, 0 for an empty log. */
  def head: Long
  /** The server's clock at the opening read, in milliseconds since the epoch: the one clock for leases. */
  def stamp: Long
  /** The row of `kind` with `key` in the unit's state. The kind and the key are fields of the statement's request,
    * of which the server takes 131 072 bytes each as they travel ([[RequestLimits]]): a longer one is refused with an
    * `IllegalArgumentException` before anything is sent, and the unit goes on. No row is under such a kind or key:
    * [[WriteView.put]] refuses it by the same measure. */
  def get(kind: String, key: String): Option[Row]
  /** The rows of a range in the unit's state, in key order. Its kind, its prefix and its bound travel as the kind and
    * the key of [[get]] do, within the same limit. */
  def range(range: KeyRange): Vector[Row]
  /** Several reads in one statement: every key of `keys` (a kind and a key each) as [[get]] reads it and every range of
    * `ranges` as [[range]] reads it, in the unit's state. A writing unit's own puts and deletes are applied as `get`
    * and `range` apply them: a key the unit wrote is answered by that write, and a range holds the unit's puts and
    * lacks its deletes, within its limit. So `getAll(keys, ranges)` is `Found(keys.map(get), ranges.map(range))`.
    *
    * Cost. One statement and one pass over `control` by a condition on its primary key, whatever the numbers of keys
    * and ranges, where `get` and `range` cost a statement each (the Chronicle design's 4.4). No statement at all when
    * the unit's own writes answer every key and no range is asked. As a declared table, a range costs a read of every
    * version under its prefix (and beyond its bound), whatever its limit.
    *
    * Framing. The answer is one row, whatever was found: a key that is absent is told by that row not holding it, and
    * never by a row that is missing. No row, more than one, a body cut short, a row that holds a key that was not
    * asked for, the same key with two values, or rows that do not measure what the server says they measure, is no
    * answer: the read fails `store-unavailable` and the unit with it, as for every read answered otherwise than by the
    * server's answer to its statement.
    *
    * Bounds ([[ReadLimits]]). A call asks at most 256 keys and 64 ranges; its statement is one request, which the
    * server takes within its limits ([[RequestLimits]]: each kind, key, prefix and bound travels in at most 131 072
    * bytes, and the whole line of the request in 1 048 576); and the rows its statement returns measure at most a
    * sixth of the engine's answer bound (512 bytes a row and its text): the rows of the keys the unit did not write
    * itself and, of each range, its first rows, as many as its limit and the unit's own writes inside it. A call
    * beyond one of the first two, or one whose request the server would not take, is refused with an
    * `IllegalArgumentException` that names the bound, before anything is sent: the caller asked too much. A call whose
    * rows measure too much is refused with [[AnswerTooLarge]], a type of its own, because it depends on what the store
    * holds and a caller cannot know it beforehand: an adapter matches that type and reads the same keys and ranges by
    * [[get]] and [[range]]. Neither refusal is a failed read: the unit goes on.
    *
    * Failures. Those of [[get]] and [[range]]: `unit-too-long` after the snapshot's deadline, `store-unavailable`
    * otherwise; each ends the unit. */
  def getAll(keys: Seq[(String, String)], ranges: Seq[KeyRange]): Found
  /** The rows of one stage of a staged table from ordinal `from` on, in ordinal order, at most `limit`. A staged row is
    * part of the unit's state only through a row of that state that names its stage (invariant I5): the caller passes
    * stage ids it read from such rows and no others. The namespace, the source and the stage travel as the kind and
    * the key of [[get]] do, within the same limit. */
  def staged(table: StagedTable, namespace: String, source: String, stage: String, from: Long, limit: Int): Vector[StagedRow]
  /** Runs the adapter's own `SELECT` at the unit's snapshot and reads each row of its answer by `decode`.
    *
    * What the statement may assume. Each table it declares is the unit's state of one kind: per key the newest version
    * at or before the unit's head, without the keys whose newest version is a delete; in a writing unit, with the
    * unit's own puts and deletes so far, which win. All tables of one statement, and all statements and reads of one
    * unit, are of that one state, whatever commits meanwhile. Filters, orders, aggregates and joins over the declared
    * tables are exact and are evaluated on those rows only: an older version never matches. Text compares and orders
    * by its UTF-8 bytes.
    *
    * What it must not do. It must not read `control` or `incarnation` by their own names: without the snapshot's
    * predicate it would see versions of other snapshots, deleted rows and headers. It may read a staged table by its
    * name, but only the rows of stages that rows of its declared tables name, in the same statement (for example
    * `WHERE (source, stage) IN (SELECT key, body FROM heads)`): rows under any other stage are not part of any state
    * (invariant I5). It must not rely on the server's clock (`now()`): the unit's clock is [[stamp]], passed as a
    * parameter. It cannot write: the statement runs read-only.
    *
    * Limits. The snapshot's deadline is enforced through the declared tables, so every declared table must be read
    * (the engine checks only that its name occurs in the text). A declared table costs a read of every version of its
    * kind under its prefix, whatever the statement then filters (design 5.5); only the prefix narrows it. The answer is
    * bounded by the engine's answer bound: the statement carries its own `LIMIT`. A [[Record]] is read inside `decode`
    * and not afterwards. The statement is one request, which the server takes within its limits ([[RequestLimits]]):
    * its parameters and its tables' kinds and prefixes are a field each, beside those the engine sends with every
    * statement, 1 000 at the most and each of at most 131 072 bytes as it travels; its text, with the tables the
    * engine writes before it, is at most 262 144 bytes, and in a writing unit with rows of its own under a declared
    * table at most 131 072 as the request's line holds it (the statement is a field of the line then). One beyond a
    * limit is refused here with an `IllegalArgumentException` that names the limit, before anything is sent, and the
    * unit goes on: the caller asked too much.
    *
    * Failures. `unit-too-long` after the snapshot's deadline, and when the statement ran for the bound it was given
    * ([[SnapshotQuery.within]]; a bound above the engine's bound for every statement, or less than a second below
    * the client's wait, is refused here with an `IllegalArgumentException`, before anything is sent).
    * `store-unavailable` when the server or the network
    * failed, when a row could not be read by `decode` ([[UnreadableAnswer]]), and when the server refused the statement
    * (then with the server's exception code, for example 62 for a syntax error: that is the adapter's fault, reported
    * the same way). Each of these ends the unit: it will not commit. What `decode` throws of its own is passed on. */
  def select[A](query: SnapshotQuery)(decode: Record => A): Vector[A]
}

/** What a unit of work that may write does. Its writes are the unit's own until the commit: its later reads see them
  * (design 5.5), nobody else does.
  *
  * Guarantees. All writes of the unit become visible together, in one block of `control`, or not at all (I1). The unit
  * commits only in the slot after the head it read, so nothing committed between its reads and its writes: they are one
  * serial step (I6). A unit that writes nothing commits nothing and takes no slot.
  *
  * Limits. One block: the unit's row versions and their bytes are bounded, and so is the JSON form of each
  * ([[UnitLimits.rowJson]]: `unit-too-large`), and the unit's duration from the opening read (`unit-too-long`).
  */
trait WriteView extends ReadView {
  /** A new version of the row. A unit writes one version per kind and key: the last write wins.
    *
    * The kind and the key are ones that a read can name: as the value of a field of a read's request each travels in
    * at most 131 072 bytes ([[RequestLimits.valueBytes]], the measure and the limit of [[ReadView.get]]). A longer
    * one is refused here with an `IllegalArgumentException` that names the limit, like a malformed row: a row under
    * it could be written, since a block's rows are the body of its request, but no `get`, no `getAll` and no range
    * beyond it could ask for it, and a caller that pages a range by its last key could not step past it. A kind or a
    * key of 14 563 characters always passes (a character travels in nine bytes at the most). */
  def put(row: Row): Unit
  /** The row is absent from now on. Its kind and its key are bounded as those of [[put]]. */
  def delete(kind: String, key: String): Unit
  /** The unit relies on a lease that ends at `until` (milliseconds since the epoch, the server's clock): the server
    * refuses the unit's block once the earliest such instant has passed (`lease-ended`). */
  def relyOnLease(until: Long): Unit
  /** Records a stage: returns its id for the row that will name it. The stage takes no more rows, and no other unit can
    * record it, whatever becomes of this one. */
  def record(stage: Stage): String
  /** Stages opened here are used as any other; staging inside a unit holds the queue while it lasts. */
  def staging: Staging
  /** A scope inside the unit: runs `work` once, here and now, and gives its result. What `work` writes is the unit's
    * like any other write when `work` returns, and is dropped when `work` does not return (whatever it throws, which is
    * passed on): the operation that tries a mutation and answers a refusal without failing its unit catches what it
    * threw and goes on.
    *
    * Guarantees. Inside the scope every read sees the unit's writes so far and the scope's own. After a dropped scope
    * the unit is as it was when the scope began: its puts and deletes, with the versions and the order they had, and
    * the earliest lease it relies on; so it reads, and commits in its one block, exactly what it would have without
    * the scope. The scope's puts and deletes do not count for the unit's bounds, and a lease only the scope relied on
    * ([[relyOnLease]]) is not the unit's. Scopes nest: a scope dropped inside a scope that is kept leaves the outer
    * one's writes, and a scope kept inside one that is dropped is dropped with it.
    *
    * What a dropped scope leaves. Nothing in `control`. In the staged tables, every row that was inserted inside it:
    * a staged `INSERT` is sent when it is made and is not taken back. A stage that the scope recorded ([[record]])
    * is abandoned with it: it takes no more rows and no unit can record it again, this one included, and the id that
    * `record` returned must not be written. The put that would have named the stage is dropped, so no committed row
    * names it and no reader that keeps invariant I5 (stage ids are taken from rows of the state) ever reads its rows;
    * [[ReadView.staged]] and an adapter's statement would read them for a caller that passed the id all the same. They
    * stay in the table until collection removes the rows of stages that nothing names (design 5.8: not built). A
    * stage that was opened inside the scope and not recorded is open as before.
    *
    * Limits. A scope does not undo what `work` did elsewhere, and it is no unit: nothing is committed when it ends, and
    * a failure of the store inside it is the unit's. A read that failed inside a scope ends the unit as any failed
    * read does, kept or dropped. What the engine checks of a write (a malformed row) is thrown at the write, inside
    * the scope, like anything else `work` throws. */
  def attempt[A](work: => A): A
}

/** The bounds of a unit of work.
  *
  * @param duration how long a unit may last from its opening read; equal to the `not_stale` bound of the `control`
  *   table, which is what the server enforces
  * @param rows the row versions of one block, header included
  * @param bytes the engine's measure of one block (an upper bound of what ClickHouse counts for it)
  * @param repeatPause the pause between two attempts while a commit is in doubt
  * @param chainPage headers read by one statement of the chain check; a writer further behind than this checks the
  *   chain before its unit opens
  * @param rowJson the JSON form of one row version as it travels: its line in the unit's block, and in the unit's
  *   own rows beside a read, in bytes, the digits of its slot apart. `bytes` measures a row's text; JSON writes a
  *   quote or a backslash in two bytes and a control character in six, and the server takes a JSON object of
  *   536 870 912 bytes and no longer one (`input_format_json_max_object_size`; observed on 26.10.4.207: HTTP 400
  *   with exception code 117, for a block, a staged `INSERT` and rows beside a read alike). A unit with a row
  *   beyond this bound fails `unit-too-large` where the row's line is built, before anything of it is sent: at its
  *   commit, or at a read beside which its own rows would travel. Sent, a block with such a row is refused at every
  *   attempt, which the protocol cannot tell from an attempt of unknown outcome (design 5.2 step 6). The engine sends
  *   the server's limit with every statement that carries a unit's rows, at this bound and
  *   [[UnitLimits.RowJsonRoom]], so that no profile of the server lowers it under the bound
  */
final case class UnitLimits(duration: FiniteDuration, rows: Int, bytes: Long, repeatPause: FiniteDuration, chainPage: Int, rowJson: Int = UnitLimits.MaxRowJson) {
  /** The server's limit for one JSON object, as the engine sends it with a unit's rows. */
  private[clickhouse] def jsonObject: (String, String) = "input_format_json_max_object_size" -> (rowJson.toLong + UnitLimits.RowJsonRoom).toString
  def validate(): Unit = {
    require(rowJson >= 1024 && rowJson <= UnitLimits.MaxRowJson, "invalid row bound")
    require(duration >= 1.second && duration <= 1.hour && duration.toMillis % 1000 == 0, "invalid unit duration")
    require(rows >= 2 && rows <= UnitLimits.MaxRows, "invalid row bound")
    require(bytes >= 1 && bytes <= UnitLimits.MaxBytes, "invalid byte bound")
    require(repeatPause >= 1.millis && repeatPause <= 1.minute, "invalid repeat pause")
    require(chainPage >= 1 && chainPage <= 1000000, "invalid chain page")
  }
}
object UnitLimits {
  /** One HTTP `INSERT` is one block and one part below 1 048 449 rows and below 256 MiB (design 2.1, `[O E14 B]`). */
  val MaxRows = 1048448
  val MaxBytes = 268402943L
  /** What the server's limit for a JSON object is above the engine's bound for a row's line: the digits of a slot,
    * which the bound leaves out (twenty at the most), and what the server was seen to measure beyond a row's own
    * bytes (two, for a row of two megabytes in a block; 26.10.4.207). */
  val RowJsonRoom = 64
  /** The server's default limit for a JSON object, 536 870 912 bytes, less [[RowJsonRoom]]: the engine sends the
    * server its own default. */
  val MaxRowJson = 536870912 - RowJsonRoom
  val production: UnitLimits = UnitLimits(ControlTable.StaleSeconds.seconds, MaxRows, MaxBytes, 250.millis, 10000)
}

/** Time as the protocol uses it: a monotonic reading and a pause. */
private[clickhouse] trait Pace {
  def nanos(): Long
  def pause(duration: FiniteDuration): Unit
}
private[clickhouse] object Pace {
  val system: Pace = new Pace {
    def nanos(): Long = System.nanoTime()
    def pause(duration: FiniteDuration): Unit = Thread.sleep(duration.toMillis)
  }
}

/** The fault of an engine (design 5.2 step 1: "a fault that stops the service"): once raised, every unit fails. */
private[clickhouse] final class FaultLatch {
  @volatile private var raised = false
  private val told = new CompletableFuture[Unit]()
  def raise(): ClickHouseFailure = {
    raised = true
    told.complete(())
    ClickHouseFailure(ClickHouseFailure.Kind.Fault)
  }
  def check(): Unit = if (raised) throw ClickHouseFailure(ClickHouseFailure.Kind.Fault)
  /** Completed when the fault is raised, and never otherwise. */
  def whenRaised: CompletableFuture[Unit] = told
}

/** The opening read of a unit: the head, the server's stamp, the local reading before it was sent and the snapshot's
  * deadline on the server's clock. */
private[clickhouse] final case class Snapshot(head: Long, stamp: Long, openedAt: Long, deadline: Long)
private[clickhouse] object Snapshot {
  /** The opening read (5.2 step 1): one statement returns the head and the server's clock. */
  def open(client: ClickHouseClient, limits: UnitLimits, pace: Pace): Snapshot = {
    val openedAt = pace.nanos()
    client.rows(Statements.headAndStamp)(row => (row.whole("head"), row.whole("stamp"))) match {
      case Answer.Done(Vector((head, stamp))) => Snapshot(head, stamp, openedAt, stamp + limits.duration.toMillis)
      case other => throw Statements.unavailable(other)
    }
  }
}

private[clickhouse] object Statements {
  private val Point = List("max_threads" -> "1")
  private val Commit = "'" + Rows.HeaderKind + "'"
  /** `throwIf` raises this exception code; only the snapshot's deadline does so in the engine's statements. */
  val Expired = 395
  /** The server ended a statement at its `max_execution_time` (observed on 26.10.4.207: HTTP 408 with this code). */
  val TimedOut = 159
  /** A scalar subquery is evaluated whatever the rest of the statement selects (observed: a plain condition is not
    * when no row reaches it). */
  private def alive(deadline: String): String = s"(SELECT throwIf(now64(3) > fromUnixTimestamp64Milli({$deadline:Int64}), 'snapshot-expired')) = 0"
  private val Alive = alive("deadline")
  private val Own = "seq, key, deleted, body, s1, s2, n1, n2, t1, a1, a2"
  private val Version = "seq, key, deleted, body, s1, s2, n1, n2, toUnixTimestamp64Micro(t1) AS t1, a1, a2"

  /** The head (the newest header, void or not) and the server's clock, in one statement (design 5.2 step 1). */
  val headAndStamp: Statement = Statement(
    s"SELECT ifNull((SELECT seq FROM control WHERE kind = $Commit ORDER BY key DESC LIMIT 1), 0) AS head, toUnixTimestamp64Milli(now64(3)) AS stamp FORMAT JSONEachRow",
    Nil, Point, Payload.Alone)
  val stamp: Statement = Statement("SELECT toUnixTimestamp64Milli(now64(3)) AS stamp FORMAT JSONEachRow", Nil, Point, Payload.Alone)

  def register(session: String): Statement = Statement("INSERT INTO incarnation FORMAT JSONEachRow", Nil, Nil,
    Payload.Rows((Json.obj("session" -> Json.fromString(session), "ok" -> Json.fromInt(1)).noSpaces + "\n").getBytes(StandardCharsets.UTF_8)))

  /** One block for each token, whatever the profile or the session. On 26.10 `deduplicate_insert` decides before
    * `insert_deduplicate` is asked: with `disable` there a second block landed under a slot's token (observed, the
    * design's experiment 21). */
  private val Deduplicated = List("insert_deduplicate" -> "1", "deduplicate_insert" -> "enable")
  /** One body is one block, whatever the profile or the session: the thresholds at which the server cuts the rows of an
    * `INSERT` into blocks, at the values a unit's own bounds are taken from (design 2.1). With smaller ones a unit of
    * 40 row versions came in 40 blocks (observed, the same experiment). */
  private val OneBlock = List("max_insert_block_size" -> (UnitLimits.MaxRows + 1).toString, "max_insert_block_size_bytes" -> "0",
    "min_insert_block_size_rows" -> (UnitLimits.MaxRows + 1).toString, "min_insert_block_size_bytes" -> (UnitLimits.MaxBytes + 1).toString,
    "use_strict_insert_block_limits" -> "0")
  private val OneThread = List("max_threads" -> "1", "max_insert_threads" -> "1")

  /** One block into `control` under the slot's token (design 5.2 step 3). */
  def commit(slot: Long, block: Array[Byte], limits: UnitLimits = UnitLimits.production): Statement = Statement("INSERT INTO control FORMAT JSONEachRow", Nil,
    ("insert_deduplication_token" -> Rows.token(slot)) :: Deduplicated ++ OneBlock ++ OneThread ++ List(limits.jsonObject), Payload.Rows(block))

  /** The read-back (step 4): the commit ids of the headers in a slot. An aggregate, so that the answer is one row
    * whatever the slot holds: an empty slot is a row with no id, and a 200 without a row is no answer at all (what an
    * intermediary, or a statement broken off at a limit, can return). */
  def slot(slot: Long): Statement = Statement(s"SELECT groupArray(commit_id) AS holders FROM control WHERE kind = $Commit AND key = {key:String} FORMAT JSONEachRow",
    List("key" -> Parameter.Text(Rows.slotKey(slot))), Point, Payload.Alone)

  /** The headers after `after` (all of them: `None`) up to `head`, in slot order, at most `limit`: one row of two
    * arrays, for the same reason as [[slot]]: "no header" is a row with empty arrays. */
  def headers(after: Option[Long], head: Long, limit: Int): Statement = Statement(
    "SELECT arrayMap(link -> link.1, links) AS slots, arrayMap(link -> link.2, links) AS prevs FROM (SELECT arraySort(groupArray((seq, prev))) AS links FROM (" +
      s"SELECT seq, prev FROM control WHERE kind = $Commit AND key > {after:String} AND key <= {head:String} ORDER BY key ASC LIMIT {limit:UInt64})) FORMAT JSONEachRow",
    List("after" -> Parameter.Text(after.fold("")(Rows.slotKey)), "head" -> Parameter.Text(Rows.slotKey(head)), "limit" -> Parameter.Whole(limit.toLong)), Point, Payload.Alone)

  private def snapshot(at: Snapshot): List[(String, Parameter)] = List("head" -> Parameter.Whole(at.head), "deadline" -> Parameter.Whole(at.deadline))

  /** The newest version of one key at the snapshot (design 5.5). */
  def point(at: Snapshot, kind: String, key: String): Statement = Statement(
    s"SELECT $Version FROM control WHERE kind = {kind:String} AND key = {key:String} AND seq <= {head:UInt64} AND $Alive ORDER BY seq DESC LIMIT 1 FORMAT JSONEachRow",
    List("kind" -> Parameter.Text(kind), "key" -> Parameter.Text(key)) ++ snapshot(at), Point, Payload.Alone)

  /** The newest version per key of a range at the snapshot, over the committed versions and the unit's own of that
    * kind, which travel beside the statement as the table `overlay` (design 5.5). */
  def range(at: Snapshot, range: KeyRange, own: Vector[Change], limits: UnitLimits = UnitLimits.production): Statement = {
    val direction = if (range.reverse) "DESC" else "ASC"
    val keys = "startsWith(key, {prefix:String})" + range.beyond.fold("")(_ => if (range.reverse) " AND key < {beyond:String}" else " AND key > {beyond:String}")
    val committed = s"SELECT $Version FROM control WHERE kind = {kind:String} AND $keys AND seq <= {head:UInt64} AND $Alive"
    val versions = if (own.isEmpty) committed else s"$committed UNION ALL SELECT $Own FROM overlay WHERE $keys"
    Statement(
      s"SELECT key, body, s1, s2, n1, n2, t1, a1, a2 FROM (SELECT * FROM ($versions) ORDER BY key $direction, seq DESC LIMIT 1 BY key) WHERE deleted = 0 ORDER BY key $direction LIMIT {limit:UInt64} FORMAT JSONEachRow",
      List("kind" -> Parameter.Text(range.kind), "prefix" -> Parameter.Text(range.prefix), "limit" -> Parameter.Whole(range.limit.toLong)) ++
        range.beyond.map(key => "beyond" -> Parameter.Text(key)) ++ snapshot(at),
      if (own.isEmpty) Nil else List(limits.jsonObject),
      if (own.isEmpty) Payload.Alone else Payload.Tables(List(ExternalTable("overlay", Rows.OverlayStructure, Rows.overlay(at.head + 1, own, limits.rowJson)))))
  }

  /** The columns of an answer of [[all]], in the order of the tuple a row travels in inside the statement. */
  val Columns = List("kinds", "keys", "bodies", "s1s", "s2s", "n1s", "n2s", "t1s", "a1s", "a2s")

  /** Several reads in one pass over `control` (the Chronicle design's 4.4): the newest version at the snapshot of each
    * of `keys` and, for each of `ranges`, of the first keys of the range in its order, as many as the number beside
    * it; without the deleted ones. The keys are one set of `(kind, key)` tuples and each range a term of its own, all
    * on the primary key.
    *
    * The answer is one row whatever is found (an aggregate without a key): `weight`, the engine's measure of the rows
    * found ([[Rows.measure]]), and the rows as ten arrays of equal length, a key once for each read that found it.
    * When the rows measure more than `most` the arrays are empty and the weight says so. No tuple leaves the
    * statement, so no setting of how one is written shapes the answer. */
  def all(at: Snapshot, keys: Vector[(String, String)], ranges: Vector[(KeyRange, Long)], most: Long): Statement = {
    val kinds = keys.map(_._1).distinct.zipWithIndex.toMap
    val asked = keys.zipWithIndex.map { case ((kind, _), index) => s"({k${kinds(kind)}:String}, {v$index:String})" }.mkString(", ")
    val points = Option.when(keys.nonEmpty)(s"(kind, key) IN ($asked)")
    val spans = ranges.zipWithIndex.map { case ((range, _), index) =>
      s"kind = {rk$index:String} AND startsWith(key, {rp$index:String})" + range.beyond.fold("")(_ => s" AND key ${if (range.reverse) "<" else ">"} {rb$index:String}")
    }
    val picks = points.map(is => s"groupArrayIf(row, $is)").toList ++ spans.zip(ranges).zipWithIndex.map { case ((span, (range, _)), index) =>
      s"arraySlice(${if (range.reverse) "arrayReverseSort" else "arraySort"}(r -> r.2, groupArrayIf(row, $span)), 1, {rl$index:UInt64})"
    }
    val wanted = (points.toList ++ spans.map(span => s"($span)")).mkString(" OR ")
    val weight = s"arraySum(arrayMap(r -> ${Rows.RowOverheadBytes} + length(r.1) + length(r.2) + length(r.3) + length(r.4) + length(r.5) + " +
      s"arraySum(arrayMap(item -> ${Rows.ArrayItemBytes} + length(item), r.9)) + arraySum(arrayMap(item -> ${Rows.ArrayItemBytes} + length(item), r.10)), found))"
    val text = s"SELECT weight, ${Columns.zipWithIndex.map((name, index) => s"arrayMap(r -> r.${index + 1}, kept) AS $name").mkString(", ")} " +
      s"FROM (SELECT weight, arrayFilter(r -> weight <= {most:UInt64}, found) AS kept FROM (SELECT found, $weight AS weight FROM (" +
      s"SELECT arrayConcat(${picks.mkString(", ")}) AS found FROM (" +
      "SELECT kind, key, (toString(kind), key, newest.2, newest.3, newest.4, newest.5, newest.6, newest.7, newest.8, newest.9) AS row FROM (" +
      "SELECT kind, key, argMax((deleted, body, s1, s2, n1, n2, toUnixTimestamp64Micro(t1), a1, a2), seq) AS newest FROM control " +
      s"WHERE ($wanted) AND seq <= {head:UInt64} AND $Alive GROUP BY kind, key) WHERE newest.1 = 0)))) FORMAT JSONEachRow"
    val parameters = kinds.toList.sortBy(_._2).map((kind, index) => s"k$index" -> Parameter.Text(kind)) ++
      keys.zipWithIndex.map { case ((_, key), index) => s"v$index" -> Parameter.Text(key) } ++
      ranges.zipWithIndex.flatMap { case ((range, reach), index) =>
        List(s"rk$index" -> Parameter.Text(range.kind), s"rp$index" -> Parameter.Text(range.prefix)) ++ range.beyond.map(bound => s"rb$index" -> Parameter.Text(bound)) ++
          List(s"rl$index" -> Parameter.Whole(reach))
      } ++ List("most" -> Parameter.Whole(most)) ++ snapshot(at)
    Statement(text, parameters, Point, Payload.Alone)
  }

  /** An adapter's statement at the snapshot: each declared table is a common table expression, the newest version per
    * key over the committed versions of its kind and the unit's own (which travel as `snapshot_own_<n>`), without the
    * deleted keys. The aggregation by key keeps a filter of the statement above it: it is evaluated on newest versions
    * only. The statement runs read-only (`readonly = 2` still takes settings and external data). */
  def select(at: Snapshot, query: SnapshotQuery, own: String => Vector[Change], limits: UnitLimits = UnitLimits.production): Statement = {
    val tables = query.tables.zipWithIndex.map { (table, index) =>
      val mine = own(table.kind)
      // One term for each prefix of the table; the first has the name a table of one prefix always had.
      val prefixes = table.prefixes.zipWithIndex.map((prefix, more) => (if (more == 0) s"snapshot_prefix_$index" else s"snapshot_prefix_${index}_$more") -> prefix)
      val starts = prefixes.map((name, _) => s"startsWith(key, {$name:String})")
      val keys = if (starts.size == 1) starts.head else starts.mkString("(", " OR ", ")")
      val committed = s"SELECT $Version FROM control WHERE kind = {snapshot_kind_$index:String} AND $keys AND seq <= {snapshot_head:UInt64} AND ${alive("snapshot_deadline")}"
      val versions = if (mine.isEmpty) committed else s"$committed UNION ALL SELECT $Own FROM snapshot_own_$index WHERE $keys"
      val state = "SELECT key, newest.1 AS body, newest.2 AS s1, newest.3 AS s2, newest.4 AS n1, newest.5 AS n2, newest.6 AS t1, newest.7 AS a1, newest.8 AS a2 " +
        s"FROM (SELECT key, argMax((body, s1, s2, n1, n2, t1, a1, a2, deleted), seq) AS newest FROM ($versions) GROUP BY key) WHERE newest.9 = 0"
      val parameters = (s"snapshot_kind_$index" -> Parameter.Text(table.kind)) :: prefixes.map((name, prefix) => name -> Parameter.Text(prefix))
      (s"${table.name} AS ($state)", parameters, Option.when(mine.nonEmpty)(ExternalTable(s"snapshot_own_$index", Rows.OverlayStructure, Rows.overlay(at.head + 1, mine, limits.rowJson))))
    }
    val external = tables.flatMap(_._3)
    Statement(s"WITH ${tables.map(_._1).mkString(", ")} ${query.text.trim} FORMAT JSONEachRow",
      query.parameters ++ tables.flatMap(_._2) ++ List("snapshot_head" -> Parameter.Whole(at.head), "snapshot_deadline" -> Parameter.Whole(at.deadline)),
      ("readonly" -> "2") :: query.within.map(bound => "max_execution_time" -> BigDecimal(bound.toMillis, 3).bigDecimal.toPlainString).toList ++
        (if (external.isEmpty) Nil else List(limits.jsonObject)),
      if (external.isEmpty) Payload.Alone else Payload.Tables(external))
  }

  /** One staged `INSERT` under a token of its own, with one thread as the commit (design 2.7: threads derived from the
    * cores cost a small statement milliseconds; 8 to 14 ms per staged `INSERT` on 128 cores in experiment 19). */
  def stage(table: StagedTable, token: String, lines: Array[Byte]): Statement = Statement(s"INSERT INTO ${table.name} FORMAT JSONEachRow", Nil,
    ("insert_deduplication_token" -> token) :: Deduplicated ++ OneThread, Payload.Rows(lines))

  def staged(at: Snapshot, table: StagedTable, namespace: String, source: String, stage: String, from: Long, limit: Int): Statement = Statement(
    s"SELECT ordinal, ${table.columns.map(_.name).mkString(", ")} FROM ${table.name} WHERE namespace = {namespace:String} AND source = {source:String} AND stage = {stage:String} " +
      s"AND ordinal >= {from:UInt32} AND $Alive ORDER BY ordinal ASC LIMIT {limit:UInt64} FORMAT JSONEachRow",
    List("namespace" -> Parameter.Text(namespace), "source" -> Parameter.Text(source), "stage" -> Parameter.Text(stage), "from" -> Parameter.Whole(from),
      "limit" -> Parameter.Whole(limit.toLong), "deadline" -> Parameter.Whole(at.deadline)), Nil, Payload.Alone)

  /** A statement outside a commit did not run to its end: nothing is in doubt, the caller may try again. */
  def unavailable(answer: Answer[Any]): ClickHouseFailure = answer match {
    case Answer.Failed(_, exception) => ClickHouseFailure(ClickHouseFailure.Kind.Unavailable, exception)
    case Answer.Refused(_) => ClickHouseFailure(ClickHouseFailure.Kind.Unavailable, Some(Answer.ViolatedConstraint.toInt))
    case _ => ClickHouseFailure(ClickHouseFailure.Kind.Unavailable)
  }
}

/** The reads of a unit at its snapshot. The first failure is kept: a unit whose read failed must not commit. */
private[clickhouse] final class Reads(client: ClickHouseClient, at: Snapshot, limits: ReadLimits, units: UnitLimits = UnitLimits.production) {
  private var first: Option[RuntimeException] = None
  def failure: Option[RuntimeException] = first
  /** A statement beside which the unit's own rows travel. A row of them beyond the bound of a row is the unit's
    * failure, `unit-too-large`, here where its line is built: nothing is sent, and the unit does not commit. */
  /** A kind or a key that the unit writes is one a read can name ([[RequestLimits.nameable]]). */
  def nameable(what: String, text: String): Unit = client.requests.nameable(what, text)
  private def beside(statement: => Statement): Statement =
    try statement catch { case large: ponygirls.storage.StorageFailure => if (first.isEmpty) first = Some(large); throw large }

  private def rows[A](statement: Statement, bounded: Boolean = false)(decode: Record => A): Vector[A] = client.rows(statement)(decode) match {
    case Answer.Done(rows) => rows
    case other => failed(other, bounded)
  }
  /** The read has no answer: it fails, and the unit with it. `bounded`: the statement had a time bound of its own,
    * and the server's end of it at that bound is told as the snapshot's deadline is. */
  private def failed(answer: Answer[Any], bounded: Boolean = false): Nothing = {
    val failure = answer match {
      case Answer.Failed(_, Some(Statements.Expired)) => ClickHouseFailure.common(StorageFailureClass.UnitTooLong)
      case Answer.Failed(_, Some(Statements.TimedOut)) if bounded => ClickHouseFailure.common(StorageFailureClass.UnitTooLong)
      case _ => Statements.unavailable(answer)
    }
    if (first.isEmpty) first = Some(failure)
    throw failure
  }

  /** The rows of [[Statements.all]] for `keys` and `ranges`, by kind and key: a key that is not among them has no row
    * in the unit's snapshot, and each range's first rows, as many as the number beside it, are among them. `keys` and
    * `ranges` are not both empty.
    *
    * The answer is one row that holds, in arrays of one length, rows that were asked for (one of `keys`, or a key of
    * one of `ranges`), a key with one value however often it is held, and that measure what the row says they
    * measure. Anything else is no answer ([[Answer.Unreadable]]), in particular no row at all: absence is told by the
    * one row, never by its lack.
    * @throws IllegalArgumentException when the server would not take the statement ([[RequestLimits]]), and as
    *   [[AnswerTooLarge]] when the rows found are beyond the bound of one call; the read has not failed then */
  def all(keys: Vector[(String, String)], ranges: Vector[(KeyRange, Long)]): Map[(String, String), Row] = {
    val statement = Statements.all(at, keys, ranges, limits.answerBytes)
    val asked = keys.toSet
    def unreadable(what: String): Nothing = throw new UnreadableAnswer(what)
    val answers = rows(statement) { record =>
      val weight = record.whole("weight")
      val (kinds, names, bodies, s1s, s2s) = (record.texts("kinds"), record.texts("keys"), record.texts("bodies"), record.texts("s1s"), record.texts("s2s"))
      val (n1s, n2s, t1s, a1s, a2s) = (record.wholes("n1s"), record.wholes("n2s"), record.wholes("t1s"), record.textArrays("a1s"), record.textArrays("a2s"))
      if (List(names, bodies, s1s, s2s, n1s, n2s, t1s, a1s, a2s).exists(_.size != kinds.size)) unreadable("arrays of several lengths")
      val found = kinds.indices.map(index => Row(kinds(index), names(index), bodies(index), Columns(s1s(index), s2s(index), n1s(index), n2s(index), t1s(index), a1s(index), a2s(index)))).toVector
      if (weight > limits.answerBytes) { if (found.nonEmpty) unreadable("rows beyond the bound") }
      else if (found.iterator.map(row => Rows.measure(Change.Put(row))).sum != weight) unreadable("the rows do not measure what the answer says")
      found.foreach(row => if (!asked((row.kind, row.key)) && !ranges.exists((range, _) => range.holds(row.kind, row.key))) unreadable("a row that was not asked for"))
      val byKey = found.groupMapReduce(row => (row.kind, row.key))(identity)((one, other) => if (one == other) one else unreadable("a key with two values"))
      weight -> byKey
    }
    answers match {
      case Vector((weight, _)) if weight > limits.answerBytes => throw new AnswerTooLarge(weight, limits.answerBytes)
      case Vector((_, found)) => found
      // One row is the answer, also when nothing was found: none, or several, is no answer.
      case _ => failed(Answer.Unreadable)
    }
  }
  private def row(kind: String, record: Record): Row = Row(kind, record.text("key"), record.text("body"), Columns(record.text("s1"), record.text("s2"),
    record.whole("n1"), record.whole("n2"), record.whole("t1"), record.texts("a1"), record.texts("a2")))

  def select[A](query: SnapshotQuery, own: String => Vector[Change])(decode: Record => A): Vector[A] = {
    // A bound of its own ends a statement earlier than the engine ends every statement, never later; and the client,
    // which waits for this statement as for any other, must still wait when the server's end of it arrives.
    query.within.foreach { bound =>
      val most = client.bound
      require(bound <= most, s"a statement's own bound is at most the engine's bound for a statement, ${if (most.toMillis % 1000 == 0) s"${most.toSeconds} s" else s"${most.toMillis} ms"}")
    }
    rows(beside(Statements.select(at, query, own, units)), bounded = query.within.nonEmpty)(record => try decode(record) finally record.close())
  }
  def point(kind: String, key: String): Option[Row] =
    rows(Statements.point(at, kind, key))(record => (record.whole("deleted"), row(kind, record))).headOption.collect { case (0, found) => found }
  def range(range: KeyRange, own: Vector[Change]): Vector[Row] = rows(beside(Statements.range(at, range, own, units)))(row(range.kind, _))
  def staged(table: StagedTable, namespace: String, source: String, stage: String, from: Long, limit: Int): Vector[StagedRow] = {
    require(limit >= 1, "a staged read is bounded")
    rows(Statements.staged(at, table, namespace, source, stage, from, limit)) { record =>
      StagedRow(record.whole("ordinal"), table.columns.map {
        case StagedColumn.Vector(name, _) => StagedValue.Vector(record.decimals(name))
        case column => StagedValue.Text(record.text(column.name))
      })
    }
  }
}

/** A unit's view: its snapshot and, when it may write, its own writes. Used by the one thread that runs `work`.
  *
  * The unit's own writes are an immutable map, one entry per kind and key with the number of the write that made it: the
  * order of a unit's rows, in its block and beside a set read, is the order of each key's last write. A scope
  * ([[attempt]]) keeps the map it began with and puts it back when it is dropped, which restores versions and order at
  * once and at no cost to a unit without scopes. */
private[clickhouse] final class UnitView(reads: Reads, at: Snapshot, val staging: Staging, writing: Boolean, limits: ReadLimits) extends WriteView {
  private var own = Map.empty[(String, String), UnitView.Written]
  private var writes = 0L
  private var validUntil = Rows.Forever
  /** The stages this unit recorded, the last one first. */
  private var recorded = List.empty[Stage]
  private var open = true

  def changes: Vector[Change] = UnitView.ordered(own.valuesIterator)
  def lease: Long = validUntil
  def close(): Unit = open = false
  private def live(): Unit = if (!open) throw new IllegalStateException("the unit of work has ended")
  private def mine(): Unit = {
    live()
    if (!writing) throw new IllegalStateException("the unit only reads")
  }
  private def ownOf(kind: String): Vector[Change] = UnitView.ordered(own.valuesIterator.filter(_.change.kind == kind))
  private def write(change: Change): Unit = {
    writes += 1
    own = own.updated((change.kind, change.key), UnitView.Written(change, writes))
  }

  def head: Long = at.head
  def stamp: Long = at.stamp
  def get(kind: String, key: String): Option[Row] = {
    live()
    Rows.requireName(kind)
    own.get((kind, key)).map(_.change) match {
      case Some(Change.Put(row)) => Some(row)
      case Some(Change.Delete(_, _)) => None
      case None => reads.point(kind, key)
    }
  }
  def range(range: KeyRange): Vector[Row] = {
    live()
    range.validate()
    reads.range(range, ownOf(range.kind))
  }
  def getAll(keys: Seq[(String, String)], ranges: Seq[KeyRange]): Found = {
    live()
    val (points, spans) = (keys.toVector, ranges.toVector)
    require(points.size <= limits.keys, s"getAll: more than ${limits.keys} keys")
    require(spans.size <= limits.ranges, s"getAll: more than ${limits.ranges} ranges")
    points.foreach { (kind, key) => Rows.requireName(kind); Rows.requireText(key) }
    spans.foreach(_.validate())
    // The unit's own writes that the ranges reach, by kind: they are applied here, to what the statement returns.
    val mine = spans.map(_.kind).distinct.map(kind => kind -> own.valuesIterator.map(_.change).filter(_.kind == kind).toVector).toMap
    val reached = spans.map(range => mine(range.kind).filter(change => range.holds(change.kind, change.key)))
    // What is asked of the server: the keys the unit did not write, and of each range as many rows as its limit and
    // the unit's own writes inside it, each of which can take one of the committed rows out of the range.
    val asked = points.filterNot(own.contains).distinct
    val state = if (asked.isEmpty && spans.isEmpty) Map.empty[(String, String), Row] else reads.all(asked, spans.zip(reached).map((range, changes) => range -> (range.limit.toLong + changes.size)))
    val committed = state.valuesIterator.toVector.groupBy(_.kind).withDefaultValue(Vector.empty)
    Found(
      points.map(point => own.get(point).map(_.change) match {
        case Some(Change.Put(row)) => Some(row)
        case Some(Change.Delete(_, _)) => None
        case None => state.get(point)
      }),
      spans.zip(reached).map { (range, changes) =>
        val written = changes.map(_.key).toSet
        range.first(committed(range.kind).filter(row => range.holds(row.kind, row.key) && !written(row.key)) ++ changes.collect { case Change.Put(row) => row })
      })
  }
  def staged(table: StagedTable, namespace: String, source: String, stage: String, from: Long, limit: Int): Vector[StagedRow] = {
    live()
    reads.staged(table, namespace, source, stage, from, limit)
  }
  def select[A](query: SnapshotQuery)(decode: Record => A): Vector[A] = {
    live()
    query.validate()
    reads.select(query, ownOf)(decode)
  }
  def put(row: Row): Unit = {
    mine()
    row.validate()
    reads.nameable("kind", row.kind)
    reads.nameable("key", row.key)
    write(Change.Put(row))
  }
  def delete(kind: String, key: String): Unit = {
    mine()
    Rows.requireName(kind)
    Rows.requireText(key)
    reads.nameable("kind", kind)
    reads.nameable("key", key)
    write(Change.Delete(kind, key))
  }
  def relyOnLease(until: Long): Unit = {
    mine()
    require(until >= 0 && until <= Rows.Forever, "a lease ends at a supported instant")
    validUntil = validUntil.min(until)
  }
  def record(stage: Stage): String = {
    mine()
    val id = stage.record()
    recorded = stage :: recorded
    id
  }
  def attempt[A](work: => A): A = {
    mine()
    val (writesBefore, leaseBefore, recordedBefore) = (own, validUntil, recorded)
    var kept = false
    try {
      val result = work
      kept = true
      result
    } finally if (!kept) {
      // Dropped, whatever ended `work`: the unit is as it was when the scope began. A stage recorded since is spent.
      recorded.take(recorded.size - recordedBefore.size).foreach(_.abandon())
      own = writesBefore
      validUntil = leaseBefore
      recorded = recordedBefore
    }
  }
}
private[clickhouse] object UnitView {
  /** A write of a unit and its number among the unit's writes. */
  final case class Written(change: Change, number: Long)
  /** In the order in which they were made. */
  def ordered(written: Iterator[Written]): Vector[Change] = written.toVector.sortBy(_.number).map(_.change)
}

/** Where the answer of a unit goes: completed once, by its result or by its failure. */
private[clickhouse] final class Delivery[A](answer: CompletableFuture[A]) {
  private var settled = false
  def done: Boolean = settled
  def succeed(value: A): Unit = if (!settled) { settled = true; answer.complete(value) }
  def fail(error: Throwable): Unit = if (!settled) { settled = true; answer.completeExceptionally(error) }
}

/** Units that only read: the opening read and `work`, at a snapshot, without the queue and without registration. */
private[clickhouse] final class Reader(client: ClickHouseClient, limits: UnitLimits, pace: Pace, staging: Staging, fault: FaultLatch,
  readLimits: ReadLimits = ReadLimits.of(EngineConfig.ProductionAnswerBytes)) {
  def run[A](work: ReadView => A): A = {
    fault.check()
    val at = Snapshot.open(client, limits, pace)
    val reads = new Reads(client, at, readLimits, limits)
    val view = new UnitView(reads, at, staging, writing = false, readLimits)
    val result = try work(view) finally view.close()
    reads.failure.foreach(throw _)
    result
  }
}

/** The writer of one process: the commit protocol of design 5.2, one unit at a time. Not thread-safe: the engine's queue
  * runs it on one thread.
  *
  * Registration. A session id is fresh, sent in one `INSERT INTO incarnation`, used in blocks only after that statement
  * was acknowledged and never registered again; an id whose registration was not acknowledged is abandoned. It is
  * registered only at the start of a unit, before the unit reads the head, so a block always carries an id that was
  * registered before its snapshot was read.
  */
private[clickhouse] final class Writer(client: ClickHouseClient, statements: StatementLimits, limits: UnitLimits, pace: Pace, ids: () => String,
  staging: Staging, fault: FaultLatch, stopping: () => Boolean, readLimits: ReadLimits = ReadLimits.of(EngineConfig.ProductionAnswerBytes)) {
  private var session: Option[String] = None
  /** The last header up to which the chain was checked. */
  private var known: Option[Long] = None

  /** Runs one unit to its end and completes `answer` once: with the result of `work` after the unit committed (or wrote
    * nothing), else with the failure. It returns only when the unit is resolved, which can be after the answer: a
    * commit in doubt is told `outcome-unknown` at the unit's deadline and resolved afterwards (5.2 step 6). */
  def run[A](work: WriteView => A, answer: CompletableFuture[A]): Unit = {
    val delivery = new Delivery(answer)
    try {
      fault.check()
      if (session.isEmpty) register()
      val at = open()
      val reads = new Reads(client, at, readLimits, limits)
      val view = new UnitView(reads, at, staging, writing = true, readLimits)
      val result = try work(view) finally view.close()
      reads.failure.foreach(throw _)
      val changes = view.changes
      if (changes.isEmpty) delivery.succeed(result)
      else if (changes.size + 1 > limits.rows || changes.iterator.map(Rows.measure).sum + Rows.RowOverheadBytes > limits.bytes)
        delivery.fail(ClickHouseFailure.common(StorageFailureClass.UnitTooLarge))
      else if (pace.nanos() - at.openedAt >= limits.duration.toNanos) delivery.fail(ClickHouseFailure.common(StorageFailureClass.UnitTooLong))
      else new Commit(at, changes, view.lease, result, delivery).run()
    } catch { case NonFatal(error) => delivery.fail(error) }
  }

  private def register(): Unit = {
    val id = ids()
    client.command(Statements.register(id)) match {
      case Answer.Done(_) => session = Some(id)
      case other => throw Statements.unavailable(other)
    }
  }

  /** The opening read of a unit (5.2 step 1), with the chain checked up to its head.
    *
    * A writer that is more than a page of headers behind the head (its first unit: it has checked nothing yet; or after
    * a long pause beside another writer) first checks the chain up to the head it read, outside any unit, and then
    * reads the head anew. So the scan of a long log is never charged to a unit's duration: the unit that follows checks
    * at most the page of headers that landed meanwhile. The scan is bounded by its own statements' deadlines; when a
    * page fails, the unit fails `store-unavailable` before its `work` ran, and what was checked stays checked. */
  private def open(): Snapshot = {
    var at = Snapshot.open(client, limits, pace)
    while (at.head - known.getOrElse(0L) > limits.chainPage) {
      verifyChain(at.head)
      at = Snapshot.open(client, limits, pace)
    }
    verifyChain(at.head)
    at
  }

  /** The headers since the last known head form a chain that ends at `head`; a break is the engine's fault. A writer
    * that has checked nothing yet starts at the first header that is there. Every page that was checked moves the last
    * known head. */
  private def verifyChain(head: Long): Unit = if (!known.contains(head)) {
    if (known.exists(_ > head)) throw fault.raise()
    var more = head > 0
    while (more) {
      val page = client.rows(Statements.headers(known, head, limits.chainPage)) { row =>
        val (slots, prevs) = (row.wholes("slots"), row.wholes("prevs"))
        if (slots.size != prevs.size) throw new UnreadableAnswer("a page of headers with uneven columns")
        slots.zip(prevs).map(Chain.Link(_, _))
      }
      // One row is the page, also an empty one; any other number of rows is no answer.
      val links = page match {
        case Answer.Done(Vector(links)) => links
        case other => throw Statements.unavailable(other)
      }
      Chain.check(known, links) match {
        case Left(_) => throw fault.raise()
        case Right(last) => known = last
      }
      more = links.size == limits.chainPage
    }
    if (head > 0 && !known.contains(head)) throw fault.raise()
    known = Some(head)
  }

  private object Abandoned extends RuntimeException("the engine is closing", null, false, false)

  /** The commit of one unit: steps 3 to 6. */
  private final class Commit[A](at: Snapshot, changes: Vector[Change], validUntil: Long, result: A, delivery: Delivery[A]) {
    private val writer = session.getOrElse(throw new IllegalStateException("a unit commits under a registered session"))
    private val commitId = ids()
    private val deadline = at.openedAt + limits.duration.toNanos
    private var slot = at.head + 1
    private var doubt = false
    private var sent = false

    def run(): Unit =
      try attempts()
      catch {
        case Abandoned => delivery.fail(ClickHouseFailure.common(StorageFailureClass.OutcomeUnknown))
        case error: Throwable =>
          // Once the block was sent the unit is not resolved and cannot be: its caller is told so, whatever was thrown,
          // and nothing may follow it.
          if (sent) {
            fault.raise()
            delivery.fail(ClickHouseFailure.common(StorageFailureClass.OutcomeUnknown))
          } else delivery.fail(error)
          if (!NonFatal(error)) throw error
      }

    /** The block was sent and the unit is not resolved: its caller is told `outcome-unknown` once the deadline has
      * passed. */
    private def unresolved(): Unit =
      if (sent && pace.nanos() - deadline >= 0) delivery.fail(ClickHouseFailure.common(StorageFailureClass.OutcomeUnknown))
    /** Before a statement is sent again. A closing engine stops here: what is left is what a writer that crashed after
      * its `INSERT` leaves (design 5.3). */
    private def again(): Unit = {
      unresolved()
      if (stopping()) throw Abandoned
      pace.pause(limits.repeatPause)
    }
    /** While the caller waits, a statement is not awaited beyond the unit's deadline. */
    private def within(): FiniteDuration = {
      unresolved()
      if (delivery.done) statements.deadline else statements.deadline.min((deadline - pace.nanos()).nanos.max(1.milli))
    }

    private def committed(): Unit = {
      known = Some(slot)
      delivery.succeed(result)
    }
    /** Nothing of the unit exists: its caller is told why. */
    private def absent(why: RuntimeException): Unit = delivery.fail(why)
    private def unavailable: RuntimeException = ClickHouseFailure(ClickHouseFailure.Kind.Unavailable)
    /** What a block refused by `lease` or by `not_stale` is told as. */
    private def refusal(constraint: String): RuntimeException =
      if (constraint == ControlTable.Lease) ClickHouseFailure(ClickHouseFailure.Kind.LeaseEnded) else ClickHouseFailure.common(StorageFailureClass.UnitTooLong)

    /** The header in the slot, read until the server answers. Its answer is one row with the slot's commit ids: only
      * such a row says that the slot is empty; a 200 without a row is no answer. Two headers in one slot break I2. */
    private def holder(): Option[String] = {
      var found: Option[Option[String]] = None
      while (found.isEmpty) client.rows(Statements.slot(slot), within())(_.texts("holders")) match {
        case Answer.Done(Vector(holders)) if holders.size <= 1 => found = Some(holders.headOption)
        case Answer.Done(Vector(_)) => throw fault.raise()
        case _ => again()
      }
      found.flatten
    }

    private def header(id: String, void: Boolean, issuedAt: Long, until: Long): Header = Header(slot, at.head, id, void, writer, issuedAt, until)

    /** Steps 3 to 6: the same block under the same token and session id until the server answers. */
    private def attempts(): Unit = {
      var resolved = false
      while (!resolved) {
        val block = Rows.block(header(commitId, void = false, at.stamp, validUntil), changes, limits.rowJson)
        val wait = within()
        sent = true
        client.command(Statements.commit(slot, block, limits), wait) match {
          case Answer.Done(_) =>
            // Step 4. At most one of the attempts landed; the slot says whose block holds it.
            holder() match {
              case Some(id) if id == commitId => committed(); resolved = true
              case Some(_) => absent(ClickHouseFailure.common(StorageFailureClass.ConflictWithWriter)); resolved = true
              case None =>
                // The token is used up without a block: the next slot, the same prev. Taken as a repeat is sent: after
                // a pause, with the caller told at the unit's deadline, and not at all by a closing engine. A store
                // that shows every slot empty is thereby met as one that loses every answer.
                slot += 1
                again()
            }
          case Answer.Refused(ControlTable.Registered) if !doubt =>
            // Step 5. The server restarted since the writer registered: the next unit registers a fresh id.
            session = None
            absent(unavailable)
            resolved = true
          case Answer.Refused(constraint @ (ControlTable.Lease | ControlTable.NotStale)) if !doubt =>
            absent(refusal(constraint))
            resolved = true
          case Answer.Refused(ControlTable.Registered) =>
            restartExit()
            resolved = true
          case Answer.Refused(constraint @ (ControlTable.Lease | ControlTable.NotStale)) =>
            close(constraint)
            resolved = true
          case _ =>
            // Step 6. Timeout, reset, any other error: the outcome of this attempt is not known.
            doubt = true
            again()
        }
      }
    }

    /** The restart exit: the server that answered does not know the id the unit's blocks carry and never will, so no
      * attempt of the unit can land any more. A fresh id, then one read of the slot. No void header. */
    private def restartExit(): Unit = {
      session = None
      while (session.isEmpty) {
        try register()
        catch { case _: ClickHouseFailure => again() }
      }
      if (holder().contains(commitId)) committed() else absent(unavailable)
    }

    /** The close: the server that refused may be the one that knows the id, so an earlier attempt may still land there.
      * The slot is decided for good, by a void header under the same token and session id if it is empty, before the
      * unit is reported as not committed, by what the constraint that refused it means. */
    private def close(constraint: String): Unit = {
      def why: RuntimeException = refusal(constraint)
      var resolved = false
      while (!resolved) holder() match {
        case Some(id) if id == commitId => committed(); resolved = true
        case Some(_) => absent(why); resolved = true
        case None =>
          client.rows(Statements.stamp, within())(_.whole("stamp")) match {
            case Answer.Done(Vector(fresh)) =>
              val void = Rows.block(header(Rows.voidId(commitId), void = true, fresh, Rows.Forever), Nil)
              client.command(Statements.commit(slot, void, limits), within()) match {
                case Answer.Done(_) =>
                  holder() match {
                    case Some(id) if id == commitId => committed()
                    case Some(id) if id == Rows.voidId(commitId) =>
                      known = Some(slot)
                      absent(why)
                    case _ => absent(why) // another writer's commit, or the token is used up without a block
                  }
                  resolved = true
                case Answer.Refused(ControlTable.Registered) =>
                  restartExit()
                  resolved = true
                case _ => again()
              }
            case _ => again()
          }
      }
    }
  }
}
