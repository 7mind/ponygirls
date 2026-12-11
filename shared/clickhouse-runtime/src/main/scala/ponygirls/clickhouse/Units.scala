package ponygirls.clickhouse

import io.circe.Json
import java.nio.charset.StandardCharsets
import java.util.concurrent.CompletableFuture
import ponygirls.runtime.RuntimeFailure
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
    * its query id), three for the snapshot and the bound, two for the messages of the engine's checks of the
    * snapshot ([[Statements.Refusals]]), and its parameters: one for each kind among the keys, one for each key,
    * and three for each range, or four when it has a bound.
    *
    * The first form of these bounds, 1 024 keys and 128 ranges, had not been sent to a server. Sent, that call is
    * refused: it has 1 449 fields. */
  val MaxKeys = 256
  val MaxRanges = 64
  /** The fields of the request of a call at the two bounds in its largest form, every key of a kind of its own and
    * every range beyond a key: 812 today. Counted on the statement the engine builds for that call, as the client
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
  * start with `snapshot_` are the engine's). The text takes neither `{snapshot_expired:…}` nor
  * `{snapshot_collected:…}`: those are the parameters under which the engine's own checks of the snapshot take
  * their messages, and a statement whose text has a substitution of one, however it is spelled, is refused before
  * it is sent ([[Statements.Refusals]], [[Substitutions]]). The names themselves are no parameter: a literal, an
  * alias or a comment that holds one, or the whole spelling of a substitution, is the statement's own text and
  * is sent. See [[ReadView.select]] for what it may assume and must not do.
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
    // The message of each check of the engine's own travels as a parameter of the request, under a name of the
    // engine's. A text that takes such a parameter, by a substitution in whatever spelling the server reads one,
    // is refused, so that no `throwIf` of an adapter's has that parameter for its message. The name in a literal,
    // as an alias or in a comment takes nothing, and is the adapter's to write.
    require(!Substitutions.takes(text, Statements.Refusals.map(_._1).toSet), "a snapshot statement takes no message of the engine's own checks for a parameter")
  }
}
object SnapshotQuery {
  private[clickhouse] val Reserved = "snapshot_"
  private[clickhouse] val Tables = Set("control", "incarnation")
}

/** What a unit of work reads: one state of the store, the state at the head the unit opened at (invariant I4: per kind
  * and key the version with the greatest slot not above the head, unless it is deleted).
  *
  * Guarantees. Every read of the unit that is answered sees that state, whatever commits meanwhile, in this
  * process or another, and sees no part of any other unit. Reads are exact. Time is no fence for it: a read gives
  * a unit rows of the store only where a check of the recorded floor found no floor above the unit's head (below),
  * and what
  * a unit at or above the floor is answered is that state provided no block is published after the server has
  * forgotten the token of the slot it was sent for (the README's "What remains believed": no fence is built for
  * it in this engine).
  *
  * Limits. A read of the snapshot is admitted until the unit's deadline (the engine's unit duration from the opening
  * read, by the server's clock): a statement that the server evaluates later fails `unit-too-long`, and one that it
  * admitted before can be answered after. A read that sends no statement, because the unit's own writes
  * answer it ([[get]] of a key the unit wrote, [[getAll]] of such keys alone), is held to the same duration by the
  * engine's own clock, read before the opening statement was sent, as the beginning of the unit's commit is: a unit
  * that outlived its duration is admitted no further read, whichever side would answer. The duration bounds no more
  * than that: `work` can run on past it, and a unit that only reads, or wrote nothing, returns what `work` returns
  * whenever it does, where none of its reads failed. A read that the server or the network fails ends the
  * unit `store-unavailable`; a unit whose read failed never commits, whatever its `work` returns.
  *
  * The floor of collection. A read gives a unit rows of the store only where a check of the recorded floor found no
  * floor above the unit's head, whatever the clock says ([[get]], [[range]], [[hasAnyKind]] and [[getAll]] in their own statement;
  * [[staged]] and [[select]] by a statement of the engine that follows them), and a read that this check refuses
  * fails `unit-too-long`, which ends the unit as a read after the deadline does. A read that the unit's own writes
  * answer is not checked: it tells nothing of the store's history, and sends
  * nothing. The check is no fence against a block that lands late below the floor (the README's "Every read checks
  * the floor").
  */
trait ReadView {
  /** The engine's answer-body budget for data, in bytes. An adapter may admit a smaller reply. */
  def maxAnswerBytes: Long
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
  /** Whether any requested kind has a row in the unit's state, as a one-row [[range]] of that kind would find.
    * The engine sends one statement for a nonempty set, subject to [[RequestLimits]], without returning row data.
    * An empty set answers false without a statement. */
  def hasAnyKind(kinds: Set[String]): Boolean = kinds.exists(kind => range(KeyRange(kind, "", None, 1, reverse = false)).nonEmpty)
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
    * Failures. Those of [[get]] and [[range]], as [[ReadView]] says; each ends the unit. */
  def getAll(keys: Seq[(String, String)], ranges: Seq[KeyRange]): Found
  /** The rows of one stage of a staged table from ordinal `from` on, in ordinal order, at most `limit`. A staged row is
    * part of the unit's state only through a row of that state that names its stage (invariant I5): the caller passes
    * stage ids it read from such rows and no others. A stage that only a write of this unit's own names, recorded
    * here and not yet committed, is not kept from a collection pass by that name: a read of it that succeeds can
    * lack some or all of its rows ([[WriteView.record]]). The namespace, the source and the stage travel as
    * the kind and the key of [[get]] do, within the same limit. */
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
    * (invariant I5), and the rows of a stage that only a put of this unit's own names can be gone, as for [[staged]].
    * It must not rely on the server's clock (`now()`): the unit's clock is [[stamp]], passed as a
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
    * Failures. `unit-too-long` where the check of the snapshot's deadline or of the recorded floor refuses the read
    * (the floor's is the engine's statement that follows this one: `decode` is given no row then), and where the
    * server ends the statement at the bound it was given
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
  * Guarantees. All writes of the unit become visible together, in one block of `control`, or not at all (I1). The
  * unit's block names the head it read as its `prev` and is sent first for the slot after that head, and for the next
  * slot, with the same `prev`, only after it was acknowledged and its slot read back empty ([[Writer]]). Under the
  * protocol's assumptions (the README's "The commit protocol" and "What remains believed") nothing committed between
  * the unit's reads and its writes: they are one serial step (I6). A unit that writes nothing commits nothing and
  * takes no slot.
  *
  * Limits. One block: the unit's row versions and their bytes are bounded, and so is the JSON form of each
  * ([[UnitLimits.rowJson]]: `unit-too-large`), and the unit's duration from the opening read (`unit-too-long`).
  */
trait WriteView extends ReadView {
  /** The configured budget of the engine unit, not its remaining allowance. */
  def unitLimits: UnitLimits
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
    * record it, whatever becomes of this one.
    *
    * The stage is one that this unit's engine opened ([[staging]], [[ClickHouseEngine.staging]]): its rows are in that
    * engine's database, where a reader of the row that names it will look for them. A stage opened through another
    * engine (another database, on this server or elsewhere, though the staged table has the same name there) is
    * refused with an `IllegalArgumentException`, like a malformed row: nothing is sent, the unit can go on, and the
    * stage is as it was, for a unit of its own engine to record.
    *
    * The stage is young, and not below the stage floor of this unit's head: two checks, in this order. One whose stamp is
    * longer before this unit's opening read than the staging horizon ([[CollectionLimits.stagingHorizon]], an hour
    * in production; both by the server's clock) is refused with [[StageTooOld]], at no cost: nothing is read of the
    * store for it. Only then is the stage's opening stamp held against the stage floor which the store records at
    * this unit's head ([[Floor.stages]]): one below it is refused with [[StageTooOld]] as well, and an equal one
    * passes; the rows of the stages below it that no version in `control` names are a collection pass's to remove,
    * and one may have removed this one's. The unit reads that instant once, by one read of the engine's row at its snapshot, the first time
    * it records a stage whose age passes, and keeps it: a stage floor that a pass records while the unit is open is
    * not read. Recording is not publication: the id returned here is named by a put of this unit, which is the
    * unit's own until its block lands, and a pass's delete reads the names in `control` alone: until then the name
    * keeps none of the stage's rows from a pass, and a read of the stage by it that succeeds can lack some or all of
    * them ([[ReadView.staged]]). That read of the stage floor is
    * what keeps a published row
    * from naming a stage without rows, whatever the staging horizons of the engines over the store are, under
    * one proviso: no row names a stage whose rows a pass removed, provided no block is published after the
    * server has forgotten the token of the slot it was sent for. Under it every published header names as its
    * `prev` the newest header below its slot, and no slot holds more than one, so a unit whose block is published
    * above the slot of a pass's unit had that slot or a later one for its head, and where it recorded a stage whose
    * age passed it read that pass's stage floor, or a later one. (A block is sent for the slot after the head its
    * unit read, and
    * past a slot only after it was acknowledged and that slot read back empty: while the caller waits, only
    * where the slot is read empty once more beside no recorded floor above it, a token used up without a block;
    * after the caller was told `outcome-unknown` at its deadline, by the empty read-back alone, where the
    * server's check of the head keeps it from being published past a slot that a pass emptied, and the engine
    * does not.) The proviso fails by one thing, a block that the
    * server holds from its constraints until that token is forgotten, which happens when the window has passed
    * it, whatever was collected, and when a pass has deleted the slot's part. No fence is built for it in this
    * engine ([[Collector.remove]]; the README's "What remains believed"). A stage so refused
    * is spent, as
    * after an `INSERT` that was not acknowledged: it takes no more rows and no unit records it, its rows are
    * staged again under a new stage, and the unit can go on. The new stage is judged by the same two checks of
    * the unit that records it: passing one says nothing of the other, and who kept a stage's stamp, a unit or
    * the one reading of a staging call, plays no part in either. [[StageTooOld]] says which of the two refused,
    * and for the stage floor the instant and how far it is ahead of this unit's opening read
    * ([[StageTooOld.ahead]]: of that read and not of the clock when `record` runs, so that no refusal says whether
    * a stage opened by the clock as it is then passes). A stamp that this unit or a staging call kept from a clock
    * that had stepped forward can be at or above the stage floor and is not guaranteed to be (the README's "The
    * stage floor"). A floor row
    * of a layout that is not this engine's, read for a stage whose age passed, makes `record` throw `store-layout`,
    * and the unit sends no block, also where its `work` catches that; its caller is told what escapes `work`, else
    * the first failure that a read of the unit kept. The rules hold together and in this order: a stage of another
    * engine is
    * refused as that, whatever its age, and is not spent. */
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
    * stay in the table until a collection pass removes the rows of stages that nothing names
    * ([[ClickHouseEngine.collect]]), which one may do only in a table that declares what names its stages
    * ([[StagedTable.named]]), and only below a recorded stage floor. A stage that was opened inside the scope and
    * not recorded is open as before.
    *
    * Limits. A scope does not undo what `work` did elsewhere, and it is no unit: nothing is committed when it ends, and
    * a failure of the store inside it is the unit's. A read that failed inside a scope ends the unit as any failed
    * read does, kept or dropped. What the engine checks of a write (a malformed row) is thrown at the write, inside
    * the scope, like anything else `work` throws. */
  def attempt[A](work: => A): A
}

/** The bounds of a unit of work.
  *
  * @param duration how long from its opening read a unit's reads are admitted and its commit may begin; the engine's
  *   own statement makes `control` with it as the `not_stale` bound of the
  *   table, which is what the server enforces. At most [[ControlTable.MaxStaleSeconds]] (159 s): a slot's token must
  *   outlive every block for that slot that can still land, and the window covers no longer bound
  *   ([[ControlTable.covers]]). (An hour was admitted, beside the same window.)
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
    // Whole seconds, by the duration itself: its milliseconds leave out what is below one.
    require(duration >= 1.second && duration.toNanos % 1000000000L == 0, "invalid unit duration")
    // The unit's duration is the `not_stale` bound of the table the engine makes: no longer than the window covers.
    require(duration.toSeconds <= ControlTable.MaxStaleSeconds && ControlTable.covers(duration.toSeconds, ControlTable.DeduplicationWindow),
      s"a unit's duration is at most ${ControlTable.MaxStaleSeconds} s: the deduplication window covers no longer bound")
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
    * which the bound leaves out (twenty at the most), with spare. The server measured a block's row at exactly its
    * bytes (26.10.4.207). */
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

/** The server's clock as one engine reads it, and the engine's fault when it goes back (owner decision Q317: "the
  * engine also raises its fault when it sees the server's clock go back").
  *
  * Every reading of the server's clock by an engine passes here: the opening read of every unit, which reads the
  * head and the clock in one statement, the same read in each round of a close and in a pass that goes on at the
  * recorded floor, and the reading for the stages of a staging call outside a unit.
  *
  * What compares. A stamp with the greatest stamp that this engine had accepted when the stamp's reading began,
  * whichever of its threads read either: the writer's, a reader's, a pass's. That baseline is sampled once, before
  * the reading's statement is executed ([[reading]]), and not at the moment the request leaves. A statement that is
  * sent after the sample is read by the server after the statements of the stamps in it, so on a clock that does
  * not go back its stamp is not the earlier one. Stamps of readings that were under way together are not compared,
  * also where one was answered between the other's sample and its sending: several connections are answered in any
  * order, and the later answer may hold the earlier stamp. So no order of answers raises the fault, and the
  * tolerance has nothing of that kind to cover; and a stamp is not held against one that was accepted after its own
  * reading's sample, however far below that one it is.
  *
  * The tolerance ([[ServerClock.Tolerance]], 100 ms): a stamp earlier by more than it is a clock that was stepped
  * back. A clock that is slewed never goes back at all, however fast it is corrected. What sets a clock back is a
  * step: ntpd steps where it is off by more than 128 ms, systemd-timesyncd by more than 400 ms, chrony where its
  * configuration lets it (`makestep`: more than a second in its first three corrections, as distributed), and a
  * leap second that is not smeared is a second; each is beyond the tolerance. Below it is what is no step of an
  * administrator or a time service: a virtual machine moved to a host whose own clock is some milliseconds behind
  * continues from that clock, and is slewed from there. (A machine that was suspended resumes behind the time and
  * is set forward.) What a step within the tolerance does is lengthen what the clock bounds, a snapshot's deadline,
  * a block's life and a lease, by less than a tenth of the shortest unit an engine may have, a second.
  *
  * The fault is the engine's and not the store's ([[ClickHouseEngine.faulted]]): the units this engine has open
  * carry stamps of a clock that is no longer the server's. Every later unit fails `store-fault` and the service
  * stops; an engine opened anew reads the clock as it is and serves. A unit whose block was sent when its close
  * reads the earlier stamp is told `outcome-unknown`, as for everything that goes wrong after a block was sent.
  *
  * What the fault does to a unit that is open: it fences its sending. The latch is asked where a unit starts
  * ([[Writer.run]], [[Reader.run]]) and where a writer hands the request of a block to the wire, when the block
  * is encoded, the wait for its answer computed and the request built: the first block of a unit, a repeat, a
  * block for the next slot and a void header. A unit that was open when another reading raised it goes on with its
  * `work` and its reads, and no block of it passes that look from then on: where it comes to hand over its first
  * it fails `store-fault`, and where a block of it was sent before, its caller is told `outcome-unknown`, never
  * that the unit is absent. A fault raised after that look stops nothing of that block: its request is the wire's,
  * and the block the server's to judge, by its check of the head and by `not_stale`.
  *
  * What it does not see: a step while the engine reads nothing (between two units, or under units that send no
  * opening read meanwhile: a step back that the clock has made up for at the next reading shows no earlier stamp);
  * a step forward, which no reading tells from time that passed; and a step back under an engine that has read
  * nothing yet. A request that an intermediary kept is not reached by a fault of the engine that sent it. */
private[clickhouse] final class ServerClock(client: ClickHouseClient, fault: FaultLatch, tolerance: FiniteDuration = ServerClock.Tolerance) {
  private val latest = new java.util.concurrent.atomic.AtomicLong(Long.MinValue)

  /** The head and the server's clock in one statement ([[Statements.headAndStamp]]), awaited as every statement or,
    * with `within`, for that long.
    * @throws ClickHouseFailure `store-fault`, raised here, when the stamp is earlier, by more than the tolerance,
    *   than the greatest stamp the engine had accepted when this reading began */
  def headAndStamp(within: Option[FiniteDuration] = None): Answer[(Long, Long)] = reading[(Long, Long)](_._2) {
    def read(row: Record): (Long, Long) = (row.whole("head"), row.whole("stamp"))
    within.fold(client.bounded(Statements.headAndStamp, Statements.OneRowAnswer)(read))(wait => client.bounded(Statements.headAndStamp, Statements.OneRowAnswer, wait)(read))
  }
  /** The server's clock alone ([[Statements.stamp]]). */
  def stamp(): Answer[Long] = reading[Long](identity)(client.bounded(Statements.stamp, Statements.OneRowAnswer)(_.whole("stamp")))

  private def reading[A](stamp: A => Long)(statement: => Answer[A]): Answer[A] = {
    val before = latest.get
    val answer = statement
    answer match {
      case Answer.Done(Vector(read)) =>
        val now = stamp(read)
        if (before != Long.MinValue && now < before - tolerance.toMillis) throw fault.raise()
        latest.accumulateAndGet(now, (one, other) => one.max(other))
      case _ => ()
    }
    answer
  }
}
private[clickhouse] object ServerClock {
  /** How much earlier than a stamp read before a stamp may be without the clock having been stepped back. */
  val Tolerance: FiniteDuration = 100.millis
}

/** The opening read of a unit: the head, the server's stamp, the local reading before it was sent, the snapshot's
  * deadline on the server's clock, and the clock the local reading is of. */
private[clickhouse] final case class Snapshot(head: Long, stamp: Long, openedAt: Long, deadline: Long, pace: Pace = Pace.system) {
  /** Whether the unit has outlived its duration by the engine's own clock, counted from before the opening statement
    * was sent: so not later than the server ends the snapshot, where the two clocks run alike. What a read that
    * sends no statement is held to ([[Reads.own]]); the commit is refused by the same count before its block is
    * sent ([[Writer.run]]). It ends no `work` and no unit: a unit that only reads, or wrote nothing, returns its
    * result whenever its `work` returns. */
  def outlived: Boolean = pace.nanos() - openedAt >= (deadline - stamp) * 1000000L
}
private[clickhouse] object Snapshot {
  /** The opening read (5.2 step 1): one statement returns the head and the server's clock. */
  def open(clock: ServerClock, limits: UnitLimits, pace: Pace): Snapshot = {
    val openedAt = pace.nanos()
    clock.headAndStamp() match {
      case Answer.Done(Vector((head, stamp))) => Snapshot(head, stamp, openedAt, stamp + limits.duration.toMillis, pace)
      case other => throw Statements.unavailable(other)
    }
  }
}

private[clickhouse] object Statements {
  private val Point = List("max_threads" -> "1")
  private val Commit = "'" + Rows.HeaderKind + "'"
  /** `throwIf` raises this exception code, whoever wrote the `throwIf`: the engine's two checks of a snapshot, its
    * deadline and the recorded floor ([[Kept]]), and any `throwIf` of an adapter's own statement. So the code alone
    * does not say that a snapshot was refused, and neither do words in the error's text, which an adapter's message
    * can hold as well: the engine's checks are told by messages that are made for one sending of one statement
    * ([[refusals]], [[Answer.Expired]]). */
  val Expired = 395
  /** The word of the engine's check of a snapshot's deadline, and of its check of the recorded floor: what an
    * operator reads in the server's log. Neither says by itself that the engine refused anything. */
  val Deadline = "snapshot-expired"
  val Floored = "snapshot-collected"
  /** The engine's two checks, each by the parameter under which a statement takes its message, with its word. A
    * check is written `throwIf(<condition>, {<name>:String})`: the message is no text of the statement but a value
    * that the client gives at each sending ([[refusals]]). `throwIf` takes it, as it takes any constant; a message
    * read from a row it refuses (observed on 26.10.4.207, probe `p01` of X9-2). The parameters are the engine's:
    * an adapter's statement whose text takes either by a substitution is refused before it is sent
    * ([[SnapshotQuery]]). */
  private[clickhouse] val Refusals: List[(String, String)] = List("snapshot_expired" -> Deadline, "snapshot_collected" -> Floored)
  /** The checks that `statement` carries, by the parameters of [[Refusals]] that its text takes by a substitution
    * ([[Substitutions]]: the name in a literal or a comment of an adapter's text is no check), each with its
    * message for one sending: the check's word and `mark`, which is drawn once for the sending and only if the
    * statement carries a check. What the client sends as the parameters, and what alone it takes for the engine's
    * refusal of that sending: an error that begins with one of these messages. So the refusal is tied to the check
    * that was sent: a statement without the floor's check is never told a collected snapshot by its own answer,
    * and an error that holds the words, the mark of another sending, or anything else is the statement's own. */
  private[clickhouse] def refusals(statement: Statement, mark: () => String): List[(String, String)] = {
    val carried = Refusals.filter((name, _) => Substitutions.takes(statement.text, Set(name)))
    if (carried.isEmpty) Nil else { val drawn = mark(); carried.map((name, word) => name -> s"$word $drawn") }
  }
  /** The server ended a statement at its `max_execution_time` (observed on 26.10.4.207: HTTP 408 with this code). */
  val TimedOut = 159
  /** A scalar subquery is evaluated whatever the rest of the statement selects (observed: a plain condition is not
    * when no row reaches it). */
  private def alive(deadline: String): String = s"(SELECT throwIf(now64(3) > fromUnixTimestamp64Milli({$deadline:Int64}), {${Refusals(0)._1}:String})) = 0"
  private val Alive = alive("deadline")

  /** The recorded floor against a snapshot's head (owner decision Q317: every read checks the floor): true while no
    * collection pass has recorded a floor above the head named by the parameter `head`; where one has, the statement
    * fails as it does after the snapshot's deadline ([[Expired]]: `unit-too-long`). A scalar subquery, as the deadline
    * is and for the same reason: it is evaluated whatever rows the statement finds, so that an empty result is always
    * the result of a snapshot that was not refused. `max(n1)` over the versions of the engine's row is the newest
    * floor: floors only rise ([[Collector.move]]), and no pass removes the newest version of a key that is no delete,
    * as the engine's row never is. A store that no
    * pass has collected has no such row: the aggregate over nothing is one row with 0, and nothing is refused.
    *
    * Why reading the floor in the same statement is enough for rows of `control`.
    *  1. A pass records its floor before it removes anything: the floor's unit is committed and read back before the
    *     first delete is sent ([[ClickHouseEngine.collect]]), and a delete removes a row by writing a part anew, later
    *     still. So a set of parts of `control` that lacks a row which a delete at floor F removed was made after
    *     the block with F's row was added: it holds that row, or a later floor's. (A row is gone for a read only
    *     with its part: [[OneState]] sends `apply_mutations_on_fly = 0`. With that setting on in a profile the
    *     server applies a delete it has taken and not yet written, where its condition is a plain one, to what a
    *     statement reads: a header below the floor was gone before its part was replaced; and it fails every read
    *     of a table for which a delete with a subquery waits, with code 36. Observed, probe `p02`.)
    *  2. The statement reads its rows and the floor from one set of parts. The server gives every read of a table
    *     inside one statement the same snapshot of the table (`enable_shared_storage_snapshot_in_query`, its
    *     default; [[OneState]] sends it with the statement, so that no profile decides it).
    *  3. So when the floor the statement reads is at most its head, every delete whose work its rows can show was
    *     sent at a floor at most its head, and such a delete removes nothing of the state at that head: a version
    *     that a newer one at or below the floor supersedes is not the newest at or below a head from the floor on,
    *     and a delete that is alone there is told by its key not being there.
    * Observed on 26.10.4.207, with a statement held at each snapshot it takes while a second connection moves the
    * floor and waits for the delete (`.local/storage-ports/evidence/engine-floor-check/probes/p01`): with the shared
    * snapshot the statement answers the rows and the floor of one instant, both before the pass or both after; with
    * it off the server takes the snapshot of a statement's table before that of the subquery in its condition, so
    * the floor is read after the rows, which is sound as well (a floor at most the head afterwards was at most the
    * head before). In no arrangement were rows of after the pass answered beside a floor of before it.
    *
    * It is not enough for rows of another table, which the server reads at an instant of its own: a staged read and
    * an adapter's statement are followed by a statement that reads the floor again ([[stillKept]]). */
  private def kept(head: String): String =
    s"(SELECT throwIf(max(n1) > {$head:UInt64}, {${Refusals(1)._1}:String}) FROM control WHERE kind = '${Rows.FloorKind}' AND key = '${Rows.FloorKey}') = 0"
  private val Kept = kept("head")
  /** Travels with every statement that reads a table of the engine's, `control` or a staged table: a row is gone
    * for the statement only when a delete has replaced its part, whatever a profile of the server says. With
    * `apply_mutations_on_fly` on in a profile the server applies a delete that it has taken and not yet written to
    * what a statement reads, where the delete's condition is a plain one, and fails every read of a table for
    * which a delete with a subquery waits, with code 36: a pass's deletes are of both kinds. The reads that carry
    * the floor's check sent it from the first ([[OneState]]); the engine's other reads took the profile's value, and
    * under such a profile a unit failed `store-unavailable` at a head that nothing was wrong with while a delete
    * waited: at its opening read, before any checked read was reached, at an adapter's statement, at a staged read
    * beside a delete of its staged table, at the read-back of its block, and a start at its read of the recorded
    * floor (the second review of slice X8, its third round; `ProfileSuite` holds each beside deletes that the
    * server holds back). It is sent by every read of the engine's now: these, the slot read with the floor, and a
    * pass's counts; and by the commit, since the server's check of the head reads `control` where it judges a
    * block ([[ControlTable.FollowsHead]]): under such a profile a block whose `prev` was the head was answered code
    * 36 while a delete with a subquery waited, which the protocol takes for an attempt in doubt (`ProfileSuite`,
    * the same case). Not by the clock alone, which reads no table, nor by the server's list of unfinished deletes,
    * which is the server's own. */
  private[clickhouse] val ByParts = List("apply_mutations_on_fly" -> "0")
  /** Travels with every statement that carries [[Kept]]: its rows and the floor are read from one set of parts
    * (the shared snapshot), and a row is gone from that set only when a delete has replaced its part
    * ([[ByParts]]'s setting, in the place it had before every read sent it). */
  private val OneState = List("enable_shared_storage_snapshot_in_query" -> "1", "apply_mutations_on_fly" -> "0")
  private val Own = "seq, key, deleted, body, s1, s2, n1, n2, t1, a1, a2"
  private val Version = "seq, key, deleted, body, s1, s2, n1, n2, toUnixTimestamp64Micro(t1) AS t1, a1, a2"

  /** What the answers of the protocol's own reads may be, each by its form: they travel with a bound of their own
    * ([[ClickHouseClient.bounded]]) and not under the engine's bound for an answer's rows
    * ([[EngineConfig.maxAnswerBytes]]), which is for data: an engine that reads its data in small answers still has
    * to open its units, check its chain and resolve its commits (the second review of slice X8: with answers bounded
    * at 40 bytes the read-back of a slot, 53 bytes with one header, was a lost answer at every attempt).
    *
    * One row of numbers: the head and the clock ([[headAndStamp]]: two numbers of twenty digits at the most, in
    * quotes under a profile that writes them so, 61 bytes), the clock alone ([[stamp]]), the floor's statement
    * ([[stillKept]], 11 bytes) and the newest header older than the horizon ([[olderThan]], 35 bytes). */
  val OneRowAnswer = 128L
  /** A slot's read-back ([[slot]]): the commit ids of its headers. A slot holds one header, whose id is 41 bytes at
    * the most; the allowance takes some ninety, so that a slot with several is read, and told as the fault it is. */
  val SlotAnswer = 4096L
  /** A page of the chain ([[headers]]) of `limit` headers: a slot and a `prev` each, of twenty digits at the most, in
    * quotes and with a comma, 46 bytes a header, and the row around them: 460 128 bytes in production. */
  def pageAnswer(limit: Int): Long = OneRowAnswer + 46L * limit

  /** The head (the newest header, void or not) and the server's clock, in one statement (design 5.2 step 1): the
    * opening read of a unit, and the read of each round of the close, whose void header carries its stamp and is sent
    * only while its head is the one the unit read. */
  val headAndStamp: Statement = Statement(
    s"SELECT ifNull((SELECT seq FROM control WHERE kind = $Commit ORDER BY key DESC LIMIT 1), 0) AS head, toUnixTimestamp64Milli(now64(3)) AS stamp FORMAT JSONEachRow",
    Nil, ByParts ++ Point, Payload.Alone)
  /** The server's clock alone: what the stages of a staging call outside a unit take their ids from, read once for
    * the call ([[Staging]]). A unit, and the close of one, read the clock with the head ([[headAndStamp]]). */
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

  /** One block into `control` under the slot's token (design 5.2 step 3). [[ByParts]] travels with it for the read
    * that the table's check of the head makes where the server judges the block. */
  def commit(slot: Long, block: Array[Byte], limits: UnitLimits = UnitLimits.production): Statement = Statement("INSERT INTO control FORMAT JSONEachRow", Nil,
    ("insert_deduplication_token" -> Rows.token(slot)) :: Deduplicated ++ OneBlock ++ OneThread ++ List(limits.jsonObject) ++ ByParts, Payload.Rows(block))

  /** The read-back (step 4): the commit ids of the headers in a slot. An aggregate, so that the answer is one row
    * whatever the slot holds: an empty slot is a row with no id, and a 200 without a row is no answer at all (what an
    * intermediary, or a statement broken off at a limit, can return). */
  def slot(slot: Long): Statement = Statement(s"SELECT groupArray(commit_id) AS holders FROM control WHERE kind = $Commit AND key = {key:String} FORMAT JSONEachRow",
    List("key" -> Parameter.Text(Rows.slotKey(slot))), ByParts ++ Point, Payload.Alone)

  /** The headers after `after` (all of them: `None`) up to `head`, in slot order, at most `limit`: one row of two
    * arrays, for the same reason as [[slot]]: "no header" is a row with empty arrays. */
  def headers(after: Option[Long], head: Long, limit: Int): Statement = Statement(
    "SELECT arrayMap(link -> link.1, links) AS slots, arrayMap(link -> link.2, links) AS prevs FROM (SELECT arraySort(groupArray((seq, prev))) AS links FROM (" +
      s"SELECT seq, prev FROM control WHERE kind = $Commit AND key > {after:String} AND key <= {head:String} AND ${kept("slot")} ORDER BY key ASC LIMIT {limit:UInt64})) FORMAT JSONEachRow",
    List("after" -> Parameter.Text(after.fold("")(Rows.slotKey)), "head" -> Parameter.Text(Rows.slotKey(head)), "limit" -> Parameter.Whole(limit.toLong), "slot" -> Parameter.Whole(head)),
    OneState ++ Point, Payload.Alone)

  private def snapshot(at: Snapshot): List[(String, Parameter)] = List("head" -> Parameter.Whole(at.head), "deadline" -> Parameter.Whole(at.deadline))

  /** The newest version of one key at the snapshot (design 5.5). */
  def point(at: Snapshot, kind: String, key: String): Statement = Statement(
    s"SELECT $Version FROM control WHERE kind = {kind:String} AND key = {key:String} AND seq <= {head:UInt64} AND $Alive AND $Kept ORDER BY seq DESC LIMIT 1 FORMAT JSONEachRow",
    List("kind" -> Parameter.Text(kind), "key" -> Parameter.Text(key)) ++ snapshot(at), OneState ++ Point, Payload.Alone)

  /** The newest version per key of a range at the snapshot, over the committed versions and the unit's own of that
    * kind, which travel beside the statement as the table `overlay` (design 5.5). */
  def range(at: Snapshot, range: KeyRange, own: Vector[Change], limits: UnitLimits = UnitLimits.production): Statement = {
    val direction = if (range.reverse) "DESC" else "ASC"
    val keys = "startsWith(key, {prefix:String})" + range.beyond.fold("")(_ => if (range.reverse) " AND key < {beyond:String}" else " AND key > {beyond:String}")
    val committed = s"SELECT $Version FROM control WHERE kind = {kind:String} AND $keys AND seq <= {head:UInt64} AND $Alive AND $Kept"
    val versions = if (own.isEmpty) committed else s"$committed UNION ALL SELECT $Own FROM overlay WHERE $keys"
    Statement(
      s"SELECT key, body, s1, s2, n1, n2, t1, a1, a2 FROM (SELECT * FROM ($versions) ORDER BY key $direction, seq DESC LIMIT 1 BY key) WHERE deleted = 0 ORDER BY key $direction LIMIT {limit:UInt64} FORMAT JSONEachRow",
      List("kind" -> Parameter.Text(range.kind), "prefix" -> Parameter.Text(range.prefix), "limit" -> Parameter.Whole(range.limit.toLong)) ++
        range.beyond.map(key => "beyond" -> Parameter.Text(key)) ++ snapshot(at),
      if (own.isEmpty) OneState else OneState :+ limits.jsonObject,
      if (own.isEmpty) Payload.Alone else Payload.Tables(List(ExternalTable("overlay", Rows.OverlayStructure, Rows.overlay(at.head + 1, own, limits.rowJson)))))
  }

  /** One scalar answer, even when no requested kind has a live key. The names travel as data so the number of
    * request fields is fixed. The unit's own versions need only carry their kind, key and deletion flag; their
    * slot is above every committed version the snapshot sees. */
  def hasAnyKind(at: Snapshot, kinds: Vector[String], own: Vector[Change], limits: UnitLimits): Statement = {
    val lines = kinds.map(kind => (Json.obj("kind" -> Json.fromString(kind)).noSpaces + "\n").getBytes(StandardCharsets.UTF_8))
    val wanted = ExternalTable("wanted_kinds", "kind String", Array.concat(lines*))
    val committed = s"SELECT kind, key, seq, deleted FROM control WHERE kind IN (SELECT kind FROM wanted_kinds) AND seq <= {head:UInt64} AND $Alive AND $Kept"
    val versions = if (own.isEmpty) committed else s"$committed UNION ALL SELECT kind, key, {own_slot:UInt64} AS seq, deleted FROM overlay"
    val parameters = snapshot(at) ++ Option.when(own.nonEmpty)("own_slot" -> Parameter.Whole(at.head + 1))
    // Use the engine's object limit for external rows; the unit's write bound does not limit the names a read asks for.
    val jsonObject = limits.copy(rowJson = limits.rowJson.max(lines.iterator.map(_.length).max)).jsonObject
    val payload = Payload.Tables(wanted :: Option.when(own.nonEmpty)(Rows.presenceOverlay(own)).toList)
    Statement(s"SELECT count() AS present FROM (SELECT 1 FROM ($versions) GROUP BY kind, key HAVING argMax(deleted, seq) = 0 LIMIT 1) FORMAT JSONEachRow",
      parameters, OneState :+ jsonObject, payload)
  }

  /** The newest header at the snapshot whose stamp (`issued_at`) is before `before` (the server's clock,
    * milliseconds): what a collection pass takes for the candidate of its floor. A unit's header carries its opening
    * read, a void header the reading of the close's round that sent it. One row with the slot, or with none. */
  def olderThan(at: Snapshot, before: Long): Statement = Statement(
    s"SELECT groupArray(seq) AS slots FROM (SELECT seq FROM control WHERE kind = $Commit AND key <= {head:String} AND issued_at < fromUnixTimestamp64Milli({before:Int64}) " +
      s"AND $Alive AND ${kept("slot")} ORDER BY key DESC LIMIT 1) FORMAT JSONEachRow",
    List("head" -> Parameter.Text(Rows.slotKey(at.head)), "before" -> Parameter.Whole(before.max(0L)), "deadline" -> Parameter.Whole(at.deadline), "slot" -> Parameter.Whole(at.head)),
    OneState ++ Point, Payload.Alone)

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
      s"WHERE ($wanted) AND seq <= {head:UInt64} AND $Alive AND $Kept GROUP BY kind, key) WHERE newest.1 = 0)))) FORMAT JSONEachRow"
    val parameters = kinds.toList.sortBy(_._2).map((kind, index) => s"k$index" -> Parameter.Text(kind)) ++
      keys.zipWithIndex.map { case ((_, key), index) => s"v$index" -> Parameter.Text(key) } ++
      ranges.zipWithIndex.flatMap { case ((range, reach), index) =>
        List(s"rk$index" -> Parameter.Text(range.kind), s"rp$index" -> Parameter.Text(range.prefix)) ++ range.beyond.map(bound => s"rb$index" -> Parameter.Text(bound)) ++
          List(s"rl$index" -> Parameter.Whole(reach))
      } ++ List("most" -> Parameter.Whole(most)) ++ snapshot(at)
    Statement(text, parameters, OneState ++ Point, Payload.Alone)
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
      ("readonly" -> "2") :: query.within.map(bound => "max_execution_time" -> BigDecimal(bound.toMillis, 3).bigDecimal.toPlainString).toList ++ ByParts ++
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
      "limit" -> Parameter.Whole(limit.toLong), "deadline" -> Parameter.Whole(at.deadline)), ByParts, Payload.Alone)

  /** The recorded floor against the snapshot's head, by itself ([[Kept]]): one row, or the refusal. What follows a
    * read of rows that are not `control`'s, a staged read and an adapter's statement.
    *
    * Why a statement of its own. A staged table is another table: a statement that reads it and the floor reads two
    * tables, each at the instant the server takes its snapshot, which the statement does not choose. The check is
    * sound when the floor is read after the rows: a floor that is at most the head afterwards was at most the head
    * when the rows were read, since floors only rise; so every delete of staged rows that the rows could show was
    * judged against a `control` in which every version the snapshot reads was still there, and the stages those
    * versions name are not unnamed. (A stage that only a write of the unit's own names, not yet published, is unnamed
    * to a pass, and this check does not cover it: [[WriteView.record]].) Read before the rows, a floor says nothing
    * of them: a pass may record a floor
    * and remove rows in between. One statement cannot hold the server to the order. For the engine's own staged
    * read the server was seen to take the staged table's snapshot first (the same probe); a statement of an
    * adapter's shape, with the check written into its declared table and its staged table in a subquery of a
    * condition, had the floor read first and answered without the staged rows that a pass removed in between (the
    * probe's `ABSENT`). A second statement, sent when the first was answered, is after it whatever the server does.
    * The engine cannot tell what an adapter's text reads beside its declared tables, so every such statement that
    * is answered with its rows is followed by this one ([[Reads]] has the other answers that it follows), and
    * carries no check of the floor of its own. */
  def stillKept(at: Snapshot): Statement = Statement(s"SELECT $Kept AS kept FORMAT JSONEachRow", List("head" -> Parameter.Whole(at.head)), OneState ++ Point, Payload.Alone)

  /** A statement outside a commit did not run to its end: nothing is in doubt, the caller may try again. */
  def unavailable(answer: Answer[Any]): ClickHouseFailure = answer match {
    case Answer.Failed(_, exception) => ClickHouseFailure(ClickHouseFailure.Kind.Unavailable, exception)
    case Answer.Expired => ClickHouseFailure(ClickHouseFailure.Kind.Unavailable, Some(Expired))
    case Answer.Refused(_) => ClickHouseFailure(ClickHouseFailure.Kind.Unavailable, Some(Answer.ViolatedConstraint.toInt))
    case _ => ClickHouseFailure(ClickHouseFailure.Kind.Unavailable)
  }
}

/** The reads of a unit at its snapshot. The first failure is kept: a unit whose read failed must not commit. */
private[clickhouse] final class Reads(client: ClickHouseClient, at: Snapshot, limits: ReadLimits, units: UnitLimits = UnitLimits.production) {
  def maxAnswerBytes: Long = client.answers
  private var first: Option[RuntimeException] = None
  def failure: Option[RuntimeException] = first
  /** A statement beside which the unit's own rows travel. A row of them beyond the bound of a row is the unit's
    * failure, `unit-too-large`, here where its line is built: nothing is sent, and the unit does not commit. */
  /** A kind or a key that the unit writes is one a read can name ([[RequestLimits.nameable]]). */
  def nameable(what: String, text: String): Unit = client.requests.nameable(what, text)
  private def beside(statement: => Statement): Statement =
    try statement catch { case large: ponygirls.storage.StorageFailure => if (first.isEmpty) first = Some(large); throw large }

  /** Before a read that the unit's own writes answer, without a statement. The server holds every statement of a unit
    * to the snapshot's deadline; no statement, no check (the independent review's finding 9). The engine holds such a
    * read to the unit's duration on its own clock ([[Snapshot.outlived]]): it fails `unit-too-long`, and the unit with
    * it, as a read of the store at that time does.
    *
    * It is not held against the recorded floor ([[Statements.Kept]]), and is given no statement for it (the
    * governor's ruling on the second review of slice X8). The check is one more piece of a statement that reads
    * the store; this read has none. What it answers is the unit's own write, which no floor makes wrong: a floor
    * removes versions of the store's history, and none of those is told here. A floor above the unit's head is a
    * header above its head, and a block sent for the slot after its head is
    * refused by the server's check of the head (`CollectionSuite`); what its caller is told depends on what
    * resolved the call (the README's
    * "What it guarantees"). A
    * block that lands in a collected slot all the same is the commit path's matter, as for a
    * unit that reads nothing (the README's "What remains believed"). */
  def own(): Unit = if (at.outlived) {
    val failure = ClickHouseFailure.common(StorageFailureClass.UnitTooLong)
    if (first.isEmpty) first = Some(failure)
    throw failure
  }

  private def rows[A](statement: Statement, bounded: Boolean = false)(decode: Record => A): Vector[A] = client.rows(statement)(decode) match {
    case Answer.Done(rows) => rows
    case other => failed(other, bounded)
  }
  /** One row of the protocol's own, under the bound of its form and not under the bound for an answer's rows. */
  private def one[A](statement: Statement)(decode: Record => A): Vector[A] = client.bounded(statement, Statements.OneRowAnswer)(decode) match {
    case Answer.Done(rows) => rows
    case other => failed(other)
  }
  /** The rows of a read that the floor's statement follows ([[stillKept]]): a staged read, an adapter's statement.
    * It follows an answer with rows, an answer longer than the engine takes, and an error of the server that is not
    * the unit's end already. It follows no other: not the engine's own refusal by
    * the snapshot's deadline, nor, for a statement with a time bound of its own, its end at that bound, which end
    * the unit `unit-too-long` as they are ([[ends]]); and not a statement without an answer, which fails the read
    * `store-unavailable`.
    *
    * Where the server answered with more than the engine takes of an answer, the floor is asked all the same,
    * before the read fails: the rows of such an answer are not read, so nothing of them is accepted, but the server
    * did answer at the snapshot, and where the floor's statement refuses the snapshot the read fails `unit-too-long`;
    * where it passes or has no answer, `store-unavailable`. (The floor
    * was not asked then: below a floor, a statement whose answer grew beyond the bound because a pass had removed
    * the row it reads failed as a store that may answer later: the second review of slice X8.) The statement
    * travels with the engine's bound for an answer as a bound of its own, so that the wire tells a longer answer
    * with its status and not as a lost one; a refusal's code is told either way. */
  private def followed[A](statement: Statement, bounded: Boolean = false)(decode: Record => A): Vector[A] = client.bounded(statement, client.answers)(decode) match {
    case Answer.Done(rows) => rows
    case Answer.Beyond =>
      stillKept()
      failed(Answer.Beyond)
    // The server answered with an error that is not the unit's end already: the floor is asked before the read
    // fails. A statement can fail because of what a pass removed: one that divides by the number of rows it reads
    // reads none below the floor, and so does one that throws of its own where it finds no row (`throwIf`, by the
    // code of the engine's own refusal, whatever its message: the engine's is told by the mark of this sending,
    // [[Answer.Expired]]). Such a unit is one that a floor has passed, `unit-too-long`, and was told
    // `store-unavailable`, of a store that answers and whose floor says why (the second review of slice X8, its
    // third round). Only the floor's own refusal says so: where the floor is at most the head, and where its
    // statement has no answer, the read fails as it did, with the server's code for the statement's own error.
    case error @ Answer.Failed(_, _) if !ends(error, bounded) =>
      if (collected()) refuse(ClickHouseFailure.common(StorageFailureClass.UnitTooLong))
      failed(error, bounded)
    case other => failed(other, bounded)
  }
  /** Whether an answer is the end of the unit as the server tells it: the engine's own refusal of the snapshot, by
    * its deadline or by the recorded floor ([[Answer.Expired]]: the server's answer to the statement, whose text
    * begins with the message that this sending gave a check of the engine's), and, for a statement with a time bound of its own (`bounded`), its end at that
    * bound, which is told as the snapshot's deadline is ([[Answer.of]] tells that code of no other answer). The
    * code of `throwIf` by itself is not: an adapter's statement that throws of its own is that statement's error
    * ([[followed]]). */
  private def ends(answer: Answer[Any], bounded: Boolean): Boolean = answer match {
    case Answer.Expired => true
    case Answer.Failed(_, Some(Statements.TimedOut)) => bounded
    case _ => false
  }
  /** The read has no answer: it fails, and the unit with it. `bounded`: the statement had a time bound of its own,
    * and the server's end of it at that bound is told as the snapshot's deadline is. */
  private def failed(answer: Answer[Any], bounded: Boolean = false): Nothing =
    refuse(if (ends(answer, bounded)) ClickHouseFailure.common(StorageFailureClass.UnitTooLong) else Statements.unavailable(answer))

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
    // The rows are read once the floor was: `decode` sees no row of a snapshot that is refused.
    val answer = followed(beside(Statements.select(at, query, own, units)), bounded = query.within.nonEmpty)(identity)
    stillKept()
    try answer.map(record => try decode(record) finally record.close())
    catch { case _: UnreadableAnswer => failed(Answer.Unreadable) }
  }
  /** After a read of rows that are not `control`'s alone (a staged read, an adapter's statement): the recorded floor
    * is read again, and where the floor's statement refuses the snapshot the read fails ([[Statements.stillKept]]:
    * `unit-too-long`, which ends the
    * unit as a read after the deadline does). One row says that the snapshot is whole; anything else is no answer. */
  private def stillKept(): Unit = one(Statements.stillKept(at))(_.whole("kept")) match {
    case Vector(1L) => ()
    case _ => failed(Answer.Unreadable)
  }
  /** Whether a collection pass has recorded a floor above the unit's head, asked where a read's first statement was
    * failed by the server ([[followed]]): the floor's statement, and true only for its refusal. Any other answer,
    * and none, says nothing of the floor, and is no failure of its own: the failure of the read is the first
    * statement's. */
  private def collected(): Boolean = client.bounded(Statements.stillKept(at), Statements.OneRowAnswer)(_.whole("kept")) match {
    case Answer.Expired => true
    case _ => false
  }
  def point(kind: String, key: String): Option[Row] =
    rows(Statements.point(at, kind, key))(record => (record.whole("deleted"), row(kind, record))).headOption.collect { case (0, found) => found }
  /** The engine's own row in the unit's state: the recorded floor and the stage floor as the unit's head has them.
    * What a collection pass reads in its floor's unit and a unit reads the first time it records a stage whose age
    * passes.
    *
    * A read of the protocol. Its statement is the read of a key at the unit's snapshot, with the unit's head, its
    * deadline and the floor's check as every read of the unit has them, and nothing of a floor read otherwise: the
    * row is the one the unit's state holds. Its answer travels under the bound of the row's form
    * ([[Floor.RowBytes]]) and not under the engine's bound for an answer of data: an engine that reads its data in
    * small answers still runs its passes and records its stages. (Read as a key is read, the row, some 130 bytes
    * of an answer, was a lost answer to an engine bounded at 40: it recorded its first floor, since there is no row
    * to read then, and every pass after it failed `store-unavailable`; so did every unit of it that recorded a
    * stage. The second review of slice X8, its third round.) A row longer than this layout writes one is a later
    * engine's: `store-layout` is thrown here ([[refuse]]). */
  def floor(): Option[Floor] = client.bounded(Statements.point(at, Rows.FloorKind, Rows.FloorKey), Floor.RowBytes)(record => (record.whole("deleted"), row(Rows.FloorKind, record))) match {
    case Answer.Done(rows) => rows.headOption.collect { case (0, found) => Floor.of(found) }
    case Answer.Beyond => refuse(ClickHouseFailure(ClickHouseFailure.Kind.Layout))
    case other => failed(other)
  }
  /** What a read of the unit found of the store ends the unit, as a read which had no answer does. The failure is
    * thrown into `work`, and kept unless a read of the unit kept one before. The unit sends no block, also where its
    * `work` catches what is thrown here; its caller is told what escapes `work`, else the first failure that a read
    * of the unit kept. */
  def refuse(failure: RuntimeException): Nothing = {
    if (first.isEmpty) first = Some(failure)
    throw failure
  }
  /** The slot of the newest header of the snapshot whose stamp is before `before`, 0 when there is none. */
  def olderThan(before: Long): Long = one(Statements.olderThan(at, before))(_.wholes("slots")) match {
    case Vector(Vector()) => 0L
    case Vector(Vector(slot)) => slot
    case _ => failed(Answer.Unreadable)
  }
  def range(range: KeyRange, own: Vector[Change]): Vector[Row] = rows(beside(Statements.range(at, range, own, units)))(row(range.kind, _))
  def hasAnyKind(kinds: Vector[String], own: Vector[Change]): Boolean = one(Statements.hasAnyKind(at, kinds, own, units))(_.whole("present")) match {
    case Vector(0L) => false
    case Vector(1L) => true
    case _ => failed(Answer.Unreadable)
  }
  def staged(table: StagedTable, namespace: String, source: String, stage: String, from: Long, limit: Int): Vector[StagedRow] = {
    require(limit >= 1, "a staged read is bounded")
    val found = followed(Statements.staged(at, table, namespace, source, stage, from, limit)) { record =>
      StagedRow(record.whole("ordinal"), table.columns.map {
        case StagedColumn.Texts(name, _) => StagedValue.Texts(record.texts(name))
        case StagedColumn.Wholes(name) => StagedValue.Wholes(record.wholes(name))
        case StagedColumn.Vector(name, _) => StagedValue.Vector(record.decimals(name))
        case column => StagedValue.Text(record.text(column.name))
      })
    }
    stillKept()
    found
  }
}

/** A unit's view: its snapshot and, when it may write, its own writes. Used by the one thread that runs `work`.
  *
  * The unit's own writes are an immutable map, one entry per kind and key with the number of the write that made it: the
  * order of a unit's rows, in its block and beside a set read, is the order of each key's last write. A scope
  * ([[attempt]]) keeps the map it began with and puts it back when it is dropped, which restores versions and order at
  * once and at no cost to a unit without scopes. */
private[clickhouse] final class UnitView(reads: Reads, at: Snapshot, val staging: Staging, writing: Boolean, limits: ReadLimits, val unitLimits: UnitLimits,
  stagingHorizon: FiniteDuration = CollectionLimits.production.stagingHorizon) extends WriteView {
  private var own = Map.empty[(String, String), UnitView.Written]
  private var writes = 0L
  private var validUntil = Rows.Forever
  /** The stages this unit recorded, the last one first. */
  private var recorded = List.empty[Stage]
  /** The stage floor of the unit's head, once the unit has read it: the first time it records a stage whose age passes. */
  private var stageFloor: Option[Long] = None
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
  def maxAnswerBytes: Long = reads.maxAnswerBytes
  def get(kind: String, key: String): Option[Row] = {
    live()
    Rows.requireName(kind)
    own.get((kind, key)).map(_.change) match {
      case Some(Change.Put(row)) => reads.own(); Some(row)
      case Some(Change.Delete(_, _)) => reads.own(); None
      case None => reads.point(kind, key)
    }
  }
  def range(range: KeyRange): Vector[Row] = {
    live()
    range.validate()
    reads.range(range, ownOf(range.kind))
  }
  override def hasAnyKind(kinds: Set[String]): Boolean = {
    live()
    // A caller's set can use an ordering whose equivalence is not string equality.
    val asked = kinds.iterator.toSet
    asked.foreach { kind => Rows.requireName(kind); reads.nameable("kind", kind) }
    asked.nonEmpty && reads.hasAnyKind(asked.toVector.sorted, own.valuesIterator.map(_.change).filter(change => asked(change.kind)).toVector)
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
    val state = if (asked.isEmpty && spans.isEmpty) { reads.own(); Map.empty[(String, String), Row] } else reads.all(asked, spans.zip(reached).map((range, changes) => range -> (range.limit.toLong + changes.size)))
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
    // The rows of a stage are in the database of the engine that opened it, and nowhere else.
    require(staging.opened(stage), "a stage is recorded by a unit of the engine that opened it")
    // Nothing is asked of the store for a stage that no unit can record.
    require(stage.recordable, "the stage is abandoned or already recorded")
    // A stage that old may be taken by a collection pass for one that nothing will ever name: refused by the
    // engine's own staging horizon first, which costs nothing, and then by the stage floor that the store records
    // at this unit's head, below which a pass may have removed the stage's rows already.
    val age = (at.stamp - stage.opened).millis
    // By which of the two the stage is refused: the store's stage floor where the engine's own horizon admits it.
    val below = if (age > stagingHorizon) None else Some(stagesFrom()).filter(stage.opened < _)
    if (age > stagingHorizon || below.nonEmpty) {
      stage.abandon()
      throw new StageTooOld(age, stagingHorizon, below, below.fold(Duration.Zero)(floor => (floor - at.stamp).max(0L).millis))
    }
    val id = stage.record()
    recorded = stage :: recorded
    id
  }
  /** The stage floor as the store records it at the unit's head: read once, by one read of the engine's row at the
    * unit's snapshot, the first time the unit records a stage whose age passes. A floor row of a layout that is not this engine's
    * says nothing this engine can read: `store-layout` is thrown here ([[Reads.refuse]]), and the unit sends no
    * block, also where its `work` catches that; its caller is told what escapes `work`, else the first failure that
    * a read of the unit kept. (It was thrown and
    * not kept: a `work` that caught it and put another row committed that row to a store collected under rules this
    * engine does not know. The second review of the stage floor's branch.) */
  private def stagesFrom(): Long = stageFloor.getOrElse {
    val row = floor
    if (row.exists(_.layout != Floor.Layout.toString)) reads.refuse(ClickHouseFailure(ClickHouseFailure.Kind.Layout))
    val from = row.fold(0L)(_.stages)
    stageFloor = Some(from)
    from
  }
  /** The engine's own row in the unit's state, which no adapter reads: the recorded floor. */
  private[clickhouse] def floor: Option[Floor] = {
    live()
    own.get((Rows.FloorKind, Rows.FloorKey)).map(_.change) match {
      case Some(Change.Put(row)) => Some(Floor.of(row))
      case Some(Change.Delete(_, _)) => None
      case None => reads.floor()
    }
  }
  /** The newest header of the unit's snapshot whose stamp is before `before`, 0 when there is none. */
  private[clickhouse] def olderThan(before: Long): Long = {
    live()
    reads.olderThan(before)
  }
  /** The engine's own row, written by the unit of a collection pass that moves the floor. */
  private[clickhouse] def moveFloor(floor: Floor): Unit = {
    mine()
    write(Change.Put(floor.row))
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
private[clickhouse] final class Reader(client: ClickHouseClient, limits: UnitLimits, pace: Pace, staging: Staging, fault: FaultLatch, clock: ServerClock,
  readLimits: ReadLimits = ReadLimits.of(EngineConfig.ProductionAnswerBytes), collection: CollectionLimits = CollectionLimits.production) {
  /** A reader by itself, which holds the server's clock against its own readings alone. */
  def this(client: ClickHouseClient, limits: UnitLimits, pace: Pace, staging: Staging, fault: FaultLatch) = this(client, limits, pace, staging, fault, new ServerClock(client, fault))
  def run[A](work: ReadView => A): A = {
    fault.check()
    val at = Snapshot.open(clock, limits, pace)
    val reads = new Reads(client, at, readLimits, limits)
    val view = new UnitView(reads, at, staging.within(at.stamp), writing = false, readLimits, limits, collection.stagingHorizon)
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
  staging: Staging, fault: FaultLatch, clock: ServerClock, stopping: () => Boolean, readLimits: ReadLimits = ReadLimits.of(EngineConfig.ProductionAnswerBytes),
  collection: CollectionLimits = CollectionLimits.production) {
  private var session: Option[String] = None
  /** The last header up to which the chain was checked. */
  private var known: Option[Long] = None
  /** The recorded floor the chain was last checked from: 0 while no check had to begin at one. */
  private var anchor = 0L
  /** The writer met a floor row of a layout that is not this engine's where it decided a slot by the floor: the
    * store is collected under rules this engine does not know, and every later unit of the writer is refused
    * `store-layout` before anything of it is sent, as a start on that store is. */
  private var foreign = false

  /** Runs one unit to its end and completes `answer` once: with the result of `work` after the unit committed (or wrote
    * nothing), else with the failure. It returns only when the unit is resolved, which can be after the answer: a
    * commit in doubt is told `outcome-unknown` at the unit's deadline and resolved afterwards (5.2 step 6). */
  def run[A](work: UnitView => A, answer: CompletableFuture[A]): Unit = {
    val delivery = new Delivery(answer)
    try {
      fault.check()
      if (foreign) throw ClickHouseFailure(ClickHouseFailure.Kind.Layout)
      if (session.isEmpty) register()
      val at = open()
      val reads = new Reads(client, at, readLimits, limits)
      val view = new UnitView(reads, at, staging.within(at.stamp), writing = true, readLimits, limits, collection.stagingHorizon)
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

  /** `wait`: how long the registration is awaited; a statement's own wait, unless a caller is waiting for less. */
  private def register(wait: FiniteDuration = statements.deadline): Unit = {
    val id = ids()
    client.command(Statements.register(id), wait) match {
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
    * page fails, the unit fails `store-unavailable` before its `work` ran, and what was checked stays checked.
    *
    * The scan has no end of its own beside writers that move the head by more than a page between two readings of it
    * (the independent review's finding 8). A closing engine ends it between two of its statements, before a further
    * page and before a further reading of the head: the unit, whose `work` has not run, is answered `runtime-closed`,
    * as the units that still wait are. So closing waits for no more of an opening than the statement in flight. A unit
    * whose opening is its reading of the head and one page is not ended: it runs, as before. */
  private def open(): Snapshot = {
    var at = Snapshot.open(clock, limits, pace)
    while (at.head - known.getOrElse(0L) > limits.chainPage) {
      verifyChain(at.head)
      closing()
      at = Snapshot.open(clock, limits, pace)
    }
    verifyChain(at.head)
    at
  }

  /** Between two statements of an opening's scan: a closing engine reads no further. */
  private def closing(): Unit = if (stopping()) throw RuntimeFailure(WriteQueue.Closed)

  /** One page of headers after `after` (from the first that is there: `None`) up to `head`, in slot order. */
  private def page(after: Option[Long], head: Long): Vector[Chain.Link] = {
    val page = client.bounded(Statements.headers(after, head, limits.chainPage), Statements.pageAnswer(limits.chainPage)) { row =>
      val (slots, prevs) = (row.wholes("slots"), row.wholes("prevs"))
      if (slots.size != prevs.size) throw new UnreadableAnswer("a page of headers with uneven columns")
      slots.zip(prevs).map(Chain.Link(_, _))
    }
    // One row is the page, also an empty one; any other number of rows is no answer.
    page match {
      case Answer.Done(Vector(links)) => links
      // The recorded floor is above the head the page ends at ([[Statements.Kept]]): as where the check does not
      // reach that head ([[passed]]), the unit is too old to go on, and nothing is wrong with the log.
      case Answer.Expired => throw ClickHouseFailure.common(StorageFailureClass.UnitTooLong)
      case other => throw Statements.unavailable(other)
    }
  }

  /** The headers since the last known head form a chain that ends at `head`; a break is the engine's fault. A writer
    * that has checked nothing yet starts at the first header that is there. Every page that was checked moves the last
    * known head.
    *
    * The log's beginning moves when a collection pass records a floor and removes the headers below it (the Chronicle
    * design's 3.3): a writer that was last here before that finds no header after its last known one, or headers with
    * some of them gone, and a writer that begins at the first header may begin below the floor, among headers a
    * delete has only partly reached or beside a void header that landed there late. So before a break is the engine's
    * fault, the writer reads the recorded floor as the store holds it now: a break at or below it is the beginning
    * moving, and the check goes on from the floor's own header, which no pass removes. Only a break above the
    * recorded floor is the fault, and so is a floor whose header is not there. A pass records its floor before it
    * removes a header, so a break that collection made is at or below the floor read after it. Headers below the
    * floor that are still there and still a chain pass the check like any others: the floor is where the check
    * begins anew after a break, and nothing is promised of what is below it.
    *
    * When the read is sent: where a break was found, and where the pages end before the head the unit read
    * ([[passed]]), on any store, collected or not. A store that no pass has collected has no floor row, and both are
    * then the fault: a writer over such a store sends this read once, on its way to the fault, and never in a unit
    * that goes on. */
  private def verifyChain(head: Long): Unit = if (!known.contains(head)) {
    if (known.exists(_ > head)) throw fault.raise()
    var more = head > 0
    var pages = 0
    while (more) {
      if (pages > 0) closing()
      pages += 1
      val links = page(known, head)
      Chain.check(known, links) match {
        case Left(break) =>
          fromFloor(break, head)
          more = !known.contains(head)
        case Right(last) =>
          known = last
          more = links.size == limits.chainPage
      }
    }
    if (head > 0 && !known.contains(head)) throw passed(head)
    known = Some(head)
  }

  /** The check did not reach the head the unit read, or met a floor above it. A recorded floor above that head is
    * one that a pass recorded after the unit's opening read: as where the unit was held up between its opening read
    * and this check for longer than a floor is behind the clock (a suspended process), while a pass of another
    * process recorded the floor and removed the headers. A pause by itself, without such a floor, changes nothing.
    * The unit is too old to go on, `unit-too-long`, and nothing is wrong with the log, so no fault is raised, and a
    * later unit whose check breaks at or below the floor goes on from it. Without such a floor a head that the chain
    * does not reach is the engine's fault. */
  private def passed(head: Long): RuntimeException = {
    val recorded = Floor.read(client)
    Floor.check(recorded, limits)
    if (recorded.exists(_.slot > head)) ClickHouseFailure.common(StorageFailureClass.UnitTooLong) else fault.raise()
  }

  /** The chain broke at `break`: the check begins anew at the recorded floor when the break is at or below it, and is
    * the engine's fault otherwise. Afterwards the floor's header is the last known one. */
  private def fromFloor(break: Chain.Break, head: Long): Unit = {
    val recorded = Floor.read(client)
    Floor.check(recorded, limits)
    val floor = recorded.fold(0L)(_.slot)
    // The floor only rises: a break above it, or at a floor the check began from already, is no beginning that moved.
    if (floor > head) throw ClickHouseFailure.common(StorageFailureClass.UnitTooLong)
    if (floor <= anchor || break.slot > floor) throw fault.raise()
    page(Some(floor - 1), head).headOption match {
      case Some(first) if first.slot == floor && first.prev < floor =>
        anchor = floor
        known = Some(floor)
      // The floor's own header is gone, or is not one: unless a later pass moved the floor meanwhile, which the next
      // break finds, the log has no beginning.
      case _ => if (Floor.read(client).exists(_.slot > floor)) known = None else throw fault.raise()
    }
  }

  private object Abandoned extends RuntimeException("the engine is closing", null, false, false)
  private object Commit {
    /** The most a writer sleeps between two looks at whether the engine closes, inside the pause between two attempts. */
    val PauseSlice: FiniteDuration = 100.millis
    /** What a slot holds, as its reading with the recorded floor tells it: a header, by its commit id; nothing, and
      * no pass had removed a header from it; or nothing where a pass may have removed one, or beside a floor row
      * that this engine cannot read. */
    enum Held {
      case Header(id: String)
      case Empty
      case Unknown
    }
  }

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
      * its `INSERT` leaves (design 5.3).
      *
      * The pause does not carry a waiting caller past the unit's deadline: where the deadline falls inside it, the
      * pause is cut there, the caller is told `outcome-unknown`, and the rest of the pause follows, so that two
      * statements are a whole pause apart as before. (The pause used to be slept whole first: after a statement
      * that failed just before the deadline the caller was told one pause late, a minute at the longest pause
      * [[UnitLimits]] admits.)
      *
      * The time until the deadline is a second reading of the clock, after the one that found the deadline not
      * passed: a thread that is held up between the two, across the deadline, reads a time that is past, and there
      * is nothing to sleep before the caller is told. (The difference used to be slept as it was: a negative time,
      * which the system's sleep refuses with an exception, and an exception after a block was sent is the engine's
      * fault. `UnitMachineSuite` holds the thread up between the two readings.)
      *
      * A closing engine is not held for the pause, and nothing is sent after it: the pause is slept in slices of
      * [[Commit.PauseSlice]] at the most, the closing is asked for before each and once more when the pause has
      * passed. (It used to be asked for once, before the pause: a close that began inside a pause waited for the
      * rest of it, a minute at the longest pause [[UnitLimits]] admits, and the attempt after it was sent to a
      * store the engine had been told to leave.) */
    private def again(): Unit = {
      unresolved()
      var left = limits.repeatPause
      if (sent && !delivery.done) {
        val until = (deadline - pace.nanos()).nanos.max(Duration.Zero)
        if (until < left) {
          // Up to a whole millisecond, which is what the engine's pause sleeps: it must not end before the deadline.
          val first = ((until.toNanos + 999999L) / 1000000L).millis
          pausing(first)
          unresolved()
          left -= first
        }
      }
      pausing(left)
    }
    /** Sleeps `time` unless the engine closes meanwhile, which ends it within a slice. */
    private def pausing(time: FiniteDuration): Unit = {
      var left = time
      while (left > Duration.Zero) {
        if (stopping()) throw Abandoned
        val slice = left.min(Commit.PauseSlice)
        pace.pause(slice)
        left -= slice
      }
      if (stopping()) throw Abandoned
    }
    /** While the caller waits, a statement is not awaited beyond the unit's deadline.
      *
      * One reading of the clock says both whether the caller's deadline has passed and how long is left until it:
      * at or past the deadline the caller is told `outcome-unknown` here, and a statement that is sent for it from
      * then on is awaited as any statement; before it, the wait is what that same reading leaves. (They were two
      * readings: a thread held up between them, across the deadline, left the caller untold with a remainder that
      * had run out, which became a wait of a millisecond, and the read of a slot with the floor was sent after the
      * deadline by the engine's own account, where the guard says that nothing is read for a caller whose deadline
      * has passed. The second review of the combined tree.) A thread that is held up after the reading sends its
      * statement late with the wait the reading left: no reading of a clock says when a statement leaves. */
    private def within(): FiniteDuration = {
      val now = pace.nanos()
      if (sent && now - deadline >= 0) delivery.fail(ClickHouseFailure.common(StorageFailureClass.OutcomeUnknown))
      if (delivery.done) statements.deadline else statements.deadline.min((deadline - now).nanos.max(1.milli))
    }

    private def committed(): Unit = {
      known = Some(slot)
      delivery.succeed(result)
    }
    /** Nothing of the unit exists: its caller is told why. */
    private def absent(why: RuntimeException): Unit = delivery.fail(why)
    /** What became of the unit cannot be known any more. */
    private def unknown(): Unit = delivery.fail(ClickHouseFailure.common(StorageFailureClass.OutcomeUnknown))

    /** One reading of the unit's slot together with the recorded floor, by one statement and so in one reading of
      * `control` ([[Floor.held]]): what an empty slot is decided by. None where the statement had no answer.
      *
      * An empty slot says that no block of the unit is in it only while no collection pass has removed its header,
      * and a pass removes the headers below its floor: a unit whose block landed, and whose process was then held up
      * for longer than a floor is behind the clock by a pause its own clock does not count (a suspended host), finds
      * the slot empty where its header was, with its caller still waiting. (It was told that nothing of the unit
      * exists, of a unit that had committed and been read: the first review's advisory A2 of the combined slice.)
      * Read with the floor: empty beside no floor, or beside one at or below the slot, the slot was empty at that
      * reading, since a floor is recorded before a header goes; empty beside a floor above it, the header may have
      * been there, and nothing is known. A header that is in the slot decides the unit as it always does, whatever
      * the floor. A floor row of another layout, or one longer than this layout writes, is evidence of nothing: the
      * outcome is not known, and the writer refuses the store from then on ([[foreign]]).
      *
      * The floor is of the same reading as the slot, and of no other statement: a floor that passes the slot after
      * the slot was read says nothing of that read. So wherever an empty slot leads to the report that nothing of
      * the unit exists, this is the first read of the slot and the only one ([[decisive]]): the restart exit, the
      * close after the head moved, after an acknowledged void header, and a repeat that the server's check of the
      * head refused. (Each of the first three read the slot by a statement of its
      * own first and then so: a floor that passed the slot between the two made a unit unknown that was absent when
      * the first ran. The second review of the stage floor's branch; the first review's A1.) The read-back of an
      * acknowledged block stays a statement of its own, which nearly always finds the unit's header, and reads so
      * only a slot it found empty ([[emptied]]), with that residual: a pause between the two that is longer than a
      * floor is behind the clock, with the slot taken and collected meanwhile, ends in `outcome-unknown` for a unit
      * that had not landed; never in a report that an existing unit is absent. */
    private def floored(wait: FiniteDuration): Option[Commit.Held] = Floor.held(client, slot, wait) match {
      case Answer.Done(Vector((holders, _))) if holders.size > 1 => throw fault.raise()
      case Answer.Done(Vector((Vector(id), _))) => Some(Commit.Held.Header(id))
      case Answer.Done(Vector((_, None))) => Some(Commit.Held.Empty)
      case Answer.Done(Vector((_, Some((floor, layout))))) if layout == Floor.Layout.toString => Some(if (floor > slot) Commit.Held.Unknown else Commit.Held.Empty)
      case Answer.Done(Vector(_)) | Answer.Beyond =>
        foreign = true
        Some(Commit.Held.Unknown)
      case _ => None
    }
    /** The read of the slot where an empty slot leads to the report that nothing of the unit exists: with the
      * recorded floor, in one statement ([[floored]]), while the caller waits; awaited no longer than the unit's
      * deadline, and made again after a pause when it was not answered, as every statement of the commit.
      *
      * No caller, no floor. A caller that was told at its deadline is told nothing more, so the floor is not read
      * for it, also where the deadline passes just here, while the wait for the statement is computed: the slot is
      * then read by itself, as before a floor existed ([[holder]]), for what the writer needs of it. */
    private def decisive(): Commit.Held = {
      var found: Option[Commit.Held] = None
      while (found.isEmpty) {
        val wait = within()
        if (delivery.done) found = Some(holder().fold(Commit.Held.Empty)(Commit.Held.Header(_)))
        else {
          found = floored(wait)
          if (found.isEmpty) again()
        }
      }
      found.get
    }
    /** What a slot is that the read-back of an acknowledged block has just found empty, before the unit goes on to
      * the next slot: read once more, with the floor ([[floored]]).
      *
      * No caller, no reading. A caller that was told at its deadline is told nothing more, so nothing is read for
      * it, also where the deadline passes just here, while the wait for the statement is computed: the slot is then
      * taken as it was read, as it was before a floor existed, and the writer is not held for a statement that
      * changes nothing. So after its caller was told, a unit's block goes on to the next slot also past a slot
      * that a pass emptied. What keeps that block from being published there is the server and not this writer:
      * a pass empties a slot only below a floor, which is a header above the unit's `prev`, so the server's check
      * of the head refuses the block when it judges it (the README's "The stage floor", what it rests on). */
    private def emptied(): Commit.Held = {
      var found: Option[Commit.Held] = None
      while (found.isEmpty) {
        val wait = within()
        if (delivery.done) found = Some(Commit.Held.Empty)
        else {
          found = floored(wait)
          if (found.isEmpty) again()
        }
      }
      found.get
    }
    /** The end of a unit none of whose attempts can land any more, by the read that decides its slot
      * ([[decisive]]): the unit's own header is the unit committed; an empty slot where a pass may have removed a
      * header is a unit whose outcome is not known; anything else is the unit absent, for the reason `why`. */
    private def ended(why: RuntimeException): Unit = decisive() match {
      case Commit.Held.Header(id) if id == commitId => committed()
      case Commit.Held.Unknown => unknown()
      case _ => absent(why)
    }
    private def unavailable: RuntimeException = ClickHouseFailure(ClickHouseFailure.Kind.Unavailable)
    private def conflict: RuntimeException = ClickHouseFailure.common(StorageFailureClass.ConflictWithWriter)
    /** The engine's fault fences its sending: the request of a block is handed to the wire only where the latch is
      * not raised ([[FaultLatch]]) when this asks, for a unit's first block as for a repeat, a block for the next
      * slot and a void header. It is asked at the handoff: when the block is encoded, the wait for its answer
      * computed and the request built ([[ClickHouseClient.prepared]]), with nothing after it but the handoff itself
      * ([[handed]]). (It was asked before the block was encoded: a fault that another reading raised during that
      * preparation went unseen, and the block was sent. The first review of the server's check of the head.)
      * Where the latch is raised and nothing of the unit was sent, the unit fails `store-fault`, as every unit after
      * the fault does. Where a block was sent the unit is not resolved, and this engine resolves it no further: its
      * caller is told `outcome-unknown`, and never that the unit is absent. A fault raised after this look does not
      * stop the block: its request is the wire's, and is not called back ([[ServerClock]]). */
    private def fenced(): Boolean =
      try { fault.check(); false }
      catch { case _: ClickHouseFailure if sent => unknown(); true }
    /** The handoff of a block's request to the wire, which prepares nothing ([[ClickHouseClient.Prepared.send]]):
      * from here on a block of the unit was sent. */
    private def handed(request: ClickHouseClient.Prepared[Nothing]): Answer[Nothing] = {
      sent = true
      request.send()
    }
    /** What a block refused by `lease` or by `not_stale` is told as. */
    private def refusal(constraint: String): RuntimeException =
      if (constraint == ControlTable.Lease) ClickHouseFailure(ClickHouseFailure.Kind.LeaseEnded) else ClickHouseFailure.common(StorageFailureClass.UnitTooLong)

    /** The header in the slot, read until the server answers. Its answer is one row with the slot's commit ids: only
      * such a row says that the slot is empty; a 200 without a row is no answer. Two headers in one slot break I2. */
    private def holder(): Option[String] = {
      var found: Option[Option[String]] = None
      while (found.isEmpty) client.bounded(Statements.slot(slot), Statements.SlotAnswer, within())(_.texts("holders")) match {
        case Answer.Done(Vector(holders)) if holders.size <= 1 => found = Some(holders.headOption)
        case Answer.Done(Vector(_)) => throw fault.raise()
        case _ => again()
      }
      found.flatten
    }

    private def header(id: String, void: Boolean, issuedAt: Long, until: Long): Header = Header(slot, at.head, id, void, writer, issuedAt, until)

    /** Steps 3 to 6: the same block under the same token and session id until the server answers.
      *
      * What the server answers to a block, and what follows (the README's "The server's check of the head" has the
      * same as a table, with a void header's answers):
      *  - 200, the block published: the read-back finds the unit's header, and the unit is committed.
      *  - 200, the block dropped under its slot's token, the server having judged it while its `prev` was the head:
      *    the read-back finds another unit's header (`conflict-with-writer`); or the unit's own, where an earlier
      *    attempt landed; or nothing, a token used up without a block ([[emptied]], then the next slot).
      *  - 469 `registered`: the only attempt, `store-unavailable` and a fresh registration next; else
      *    [[restartExit]].
      *  - 469 [[ControlTable.FollowsHead]]: the head was not the unit's `prev` when the server judged the block,
      *    and every later attempt is refused the same way. The only attempt: `conflict-with-writer`, and nothing
      *    is read. After an attempt in doubt, that attempt may have been published, and is then what moved the
      *    head: the slot is read ([[ended]]), and the unit's own header there is the unit committed.
      *  - 469 `not_stale`, `lease`: the only attempt, `unit-too-long`, `lease-ended`; else [[close]].
      *  - Anything else leaves the attempt in doubt, and the block is sent again: no answer; a 200 or a refusal
      *    that does not name the statement's query id; and every other error, those that the server answers at
      *    every attempt among them (the user's `INSERT` revoked, 403 with code 497; a memory limit below the block,
      *    500 with code 241; a constraint that is none of the engine's, 469 under another name; `control` renamed
      *    away, 404 with code 60; a profile under which the read of the head check fails): the README's "Open
      *    points". */
    private def attempts(): Unit = {
      var resolved = false
      while (!resolved) {
        val block = Rows.block(header(commitId, void = false, at.stamp, validUntil), changes, limits.rowJson)
        val request = client.prepared(Statements.commit(slot, block, limits), within())
        if (fenced()) resolved = true else handed(request) match {
          case Answer.Done(_) =>
            // Step 4. At most one of the attempts landed; the slot says whose block holds it.
            holder() match {
              case Some(id) if id == commitId => committed(); resolved = true
              case Some(_) => absent(conflict); resolved = true
              case None => emptied() match {
                case Commit.Held.Header(id) if id == commitId => committed(); resolved = true
                case Commit.Held.Header(_) => absent(conflict); resolved = true
                // A pass may have removed the unit's header from the slot: the unit is not sent for another one.
                case Commit.Held.Unknown => unknown(); resolved = true
                case Commit.Held.Empty =>
                  // Empty. While the caller waited, the slot was read so beside no floor above it: the token is
                  // used up without a block. After the caller was told, the read-back alone says so, of a slot
                  // that a pass may have emptied as well ([[emptied]]). The next slot, the same prev. Taken as a repeat is sent:
                  // after a pause, with the caller told at the unit's deadline, and not at all by a closing engine. A
                  // store that shows every slot empty is thereby met as one that loses every answer.
                  slot += 1
                  again()
              }
            }
          case Answer.Refused(ControlTable.Registered) if !doubt =>
            // Step 5. The server restarted since the writer registered: the next unit registers a fresh id.
            session = None
            absent(unavailable)
            resolved = true
          case Answer.Refused(constraint @ (ControlTable.Lease | ControlTable.NotStale)) if !doubt =>
            absent(refusal(constraint))
            resolved = true
          case Answer.Refused(ControlTable.FollowsHead) if !doubt =>
            // Another header follows the head the unit read, and none of the unit's attempts can have landed.
            absent(conflict)
            resolved = true
          case Answer.Refused(ControlTable.FollowsHead) =>
            ended(conflict)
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
      * attempt of the unit can land any more. A fresh id, then one read of the slot, which is the read with the
      * recorded floor while the caller waits ([[decisive]]). No void header.
      *
      * While the caller waits, the registration is awaited no longer than the unit's deadline, as every statement of
      * the commit is ([[within]]): one that is not answered by then is given up, its id abandoned, the caller told
      * `outcome-unknown`, and the registration made again under a fresh id. (It used to be awaited for a statement's
      * whole wait, and a caller whose unit met a restart just before its deadline was told nothing for that long:
      * the independent review's finding 8.) */
    private def restartExit(): Unit = {
      session = None
      while (session.isEmpty) {
        try register(within())
        catch { case _: ClickHouseFailure => again() }
      }
      ended(unavailable)
    }

    /** The close: the server that refused may be the one that knows the id, so an earlier attempt may still land there.
      * The slot is decided before the unit is reported as not committed, by what the constraint that refused it
      * means: by the header it holds; or, while it is empty and still the slot after the head the unit read, by a
      * void header under the same token and session id; or by the head having moved past it.
      *
      * A void header is sent only on a read that shows its slot to be the one after the head. Each round reads the
      * head and the server's clock in one statement, the unit's opening read again; the void header carries that
      * stamp and is sent only if that head is the one the unit read, its `prev`. So every block the engine sends
      * carries the stamp of the statement that saw its `prev` as the head, the unit's block that of the opening read
      * and a void header that of its own round, and `not_stale` ends the life of both alike, the table's bound after
      * that reading.
      *
      * What the read achieves and what it does not (the independent review's finding 1). A void header used to be
      * sent with a fresh stamp in any round, however long after the head had left its slot behind: a writer cut off
      * for long enough, whose slot other writers had passed over a used-up token, wrote it into that slot once the
      * token had left the window, with a `prev` that the header after it does not name. The read keeps the engine
      * from sending such a void header; what it proves is the head at that read, and nothing of the moment at
      * which the void header is judged. That moment is the server's: its check of the head
      * ([[ControlTable.FollowsHead]]) refuses a void header whose slot the head has passed when the server judges
      * it, and the head is then read as moved (`FaultSuite`: a void header that waits in a proxy while a second
      * writer passes its slot, within the window of the slot's token and beyond it).
      *
      * When the head has moved, no void header is sent, since its `prev` would not be the head, and the slot is read
      * once more, since a block may have landed in it between the two reads: the unit's own commit id is the unit
      * committed, anything else is the unit absent, an empty slot too, unless a collection pass has recorded a floor
      * above the slot and may have removed the unit's header from it. That read, and the read after an acknowledged
      * void header, is the one with the recorded floor ([[decisive]]).
      *
      * What the void header is for. An attempt of the unit that the server judged before the refusal that began the
      * close passed its constraints then, and may be published later. While the slot is empty and still the one
      * after the head, nothing has decided it: the void header takes the slot, under the slot's token, and with it
      * the head moves, so that the server refuses every attempt of the unit that it judges afterwards, whatever its
      * clock says, and drops, under the token, those it judged before.
      *
      * Why nothing of the unit lands after the close reported it absent. Where the head has moved past the unit's
      * `prev` (another header in the slot or beyond it, or the unit's own void header), the server refuses every
      * attempt and every void header of the unit that it judges afterwards. What can still be published there is an
      * attempt, or a void header of an earlier round, that the server judged before the head moved and has not
      * published yet: each is dropped under the token of the unit's slot, for as long as the server retains it,
      * which the relation of [[ControlTable.covers]] is for; and where the head moved over the unit's empty slot,
      * that token was used up without a block. Where the head has not moved, the close reports the unit absent in
      * one place: its void header was acknowledged, and the slot read empty beside no recorded floor above it. The
      * slot's token is then used up without a block: an attempt that the server judged before meets it, and one
      * that it judges later is refused as the repeat was, by `not_stale` or `lease`, or, were the clock set back,
      * meets the same token, which the server retains until later entries have passed it, the first block among
      * which moves the head. What this rests on, by name: ''the relation'', for the server's delay between judging
      * a block and publishing it; ''an acknowledged duplicate shows the block'' (an `INSERT` answered under a token
      * implies that the block holding the token is visible: 5.2, I6; read in the server's source and not proven,
      * the design's section 10), so that another writer's empty read-back means that no block holds the token;
      * ''every sender into `control` keeps 5.2''. On a collected store a slot behind the head is also empty where a
      * pass removed its header, the unit's own perhaps: such a slot is below a recorded floor, and the unit is then
      * not reported absent to a caller that still waits. How long a token lasts is told once, in the README's
      * "Collection" ("The life of a slot's token").
      *
      * A head below the one the unit read contradicts the log, whose end is never removed: the engine's fault. */
    private def close(constraint: String): Unit = {
      def why: RuntimeException = refusal(constraint)
      var resolved = false
      var moved = false
      while (!resolved) {
        // The head has moved: no attempt of the unit lands in the slot any more, and what the slot holds, read after
        // it, is the unit's end. Whether a header had landed there and gone with a pass, the floor of that reading says.
        if (moved) { ended(why); resolved = true }
        else holder() match {
          case Some(id) if id == commitId => committed(); resolved = true
          case Some(_) => absent(why); resolved = true
          case None =>
            clock.headAndStamp(Some(within())) match {
              case Answer.Done(Vector((head, fresh))) if head == at.head =>
                val void = Rows.block(header(Rows.voidId(commitId), void = true, fresh, Rows.Forever), Nil)
                val request = client.prepared(Statements.commit(slot, void, limits), within())
                if (fenced()) resolved = true else handed(request) match {
                  case Answer.Done(_) =>
                    decisive() match {
                      case Commit.Held.Header(id) if id == commitId => committed()
                      case Commit.Held.Header(id) if id == Rows.voidId(commitId) =>
                        known = Some(slot)
                        absent(why)
                      case Commit.Held.Header(_) => absent(why) // another writer's commit
                      // The token is used up without a block, and the slot is empty.
                      case Commit.Held.Empty => absent(why)
                      // Empty where a pass may have removed the unit's own header.
                      case Commit.Held.Unknown => unknown()
                    }
                    resolved = true
                  case Answer.Refused(ControlTable.Registered) =>
                    restartExit()
                    resolved = true
                  // The head moved between this round's read and the server's judgement of the void header.
                  case Answer.Refused(ControlTable.FollowsHead) => moved = true
                  case _ => again()
                }
              case Answer.Done(Vector((head, _))) if head > at.head => moved = true
              case Answer.Done(Vector(_)) => throw fault.raise()
              case _ => again()
            }
        }
      }
    }
  }
}
