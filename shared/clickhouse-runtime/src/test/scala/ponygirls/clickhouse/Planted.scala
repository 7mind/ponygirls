package ponygirls.clickhouse

import java.util.UUID
import scala.concurrent.duration.*

/** A log as a store holds it whose units opened a while ago: what the suites of collection begin from, where a pass
  * of an engine with production's horizon finds a floor at once. The test's `control` is made here, before any
  * engine's `createTables` (which leaves it as it is): the table that an engine with production's units makes, whose
  * `not_stale` bound is 60 s, and which an engine verifies where it starts ([[TableCheck]]). Each unit is one block,
  * sent as an engine sends it, whose header says it opened `age` ago: no block that table takes. So a planted block is
  * sent while the table is without `not_stale`, and the constraint is back when the call returns, in its place
  * between the other two (`lease` is taken out and put back with it, since the server appends a constraint that is
  * added): the table's definition is then again, byte for byte, the one the engine's statement makes. Its slots are
  * 1, 2, …; nothing else may write the log before it is whole.
  *
  * Why not a short horizon: a pass removes what is older than its horizon by the server's clock, which no test moves.
  * The suites that must see a floor move in real time run engines with short intervals (`Engines.collecting`).
  *
  * `stale`: the `not_stale` bound of the table in seconds, production's unless a case runs engines of shorter units
  * on a table of their own ([[late]]).
  */
final class Planted(val db: TestDatabase, age: FiniteDuration = 20.minutes, stale: Int = ControlTable.StaleSeconds) {
  import Planted.*
  db.command(ControlTable.incarnation)
  db.command(ControlTable.control(db.name, stale))
  val writer: String = "planted-" + UUID.randomUUID()
  ServerSuite.done(db.direct.execute(Statements.register(writer)))
  /** The opening read of the unit in slot `n` was at `base + n`, the server's clock in milliseconds. */
  val base: Long = now(db) - age.toMillis
  private var last = 0L
  private var written = Vector.empty[(Long, Change)]

  def head: Long = last
  /** Every row version of the log with its slot, in the order written. */
  def versions: Vector[(Long, Change)] = written

  /** `insert`, sent while `control` is without the constraint that refuses a block of an old unit. */
  private def old[A](insert: => A): A = {
    lift()
    try insert finally restore()
  }
  /** Takes the two constraints off `control`: from here to [[restore]] the table takes a block of an old unit, and is
    * not the table an engine verifies (an engine that has verified it goes on). */
  def lift(): Unit = db.command(s"ALTER TABLE control DROP CONSTRAINT ${ControlTable.NotStale}, DROP CONSTRAINT ${ControlTable.Lease}")
  /** Puts them back, in their place: the table's definition is the engine's own again. */
  def restore(): Unit = db.command(s"ALTER TABLE control ADD CONSTRAINT ${ControlTable.NotStale} CHECK issued_at >= now64(3) - INTERVAL $stale SECOND, " +
    s"ADD CONSTRAINT ${ControlTable.Lease} CHECK valid_until >= now64(3)")

  private def send(slot: Long, void: Boolean, changes: Vector[Change]): Long = {
    old(ServerSuite.done(db.direct.execute(Statements.commit(slot, Rows.block(Header(slot, last, s"planted-$slot", void, writer, base + slot, Rows.Forever), changes)))))
    last = slot
    written ++= changes.map(slot -> _)
    slot
  }
  /** One unit in the next slot. */
  def unit(changes: Change*): Long = send(last + 1, void = false, changes.toVector)
  /** A block that is published now, in `slot` after the header in `prev`, of a unit that opened at `openedAt` (the
    * server's clock, milliseconds): what a server leaves that judged the block within the table's bound and took
    * until now to write, sync and add its part. For a log that engines write beside this one: the slot is the
    * caller's, and the units of [[unit]] no longer follow. */
  def late(slot: Long, prev: Long, openedAt: Long, changes: Change*): Unit = old(published(slot, prev, openedAt, changes*))
  /** The same block by itself, for a caller that has taken the constraints off already ([[lift]]): one statement,
    * where a case has no time for the two that take them off and put them back. */
  def published(slot: Long, prev: Long, openedAt: Long, changes: Change*): Unit = {
    ServerSuite.done(db.direct.execute(Statements.commit(slot, Rows.block(Header(slot, prev, s"late-$slot", void = false, writer, openedAt, Rows.Forever), changes.toVector))))
    ()
  }
  /** A void header in the next slot. */
  def void(): Long = send(last + 1, void = true, Vector.empty)

  /** One unit that the server makes: `count` rows of `kind` with the keys `key(0)`, `key(1)`, … of [[numbered]], each a
    * put of `body` or a delete. For a part too large to send as rows. */
  def generated(kind: String, count: Int, deleted: Boolean, body: String): Long = {
    val slot = last + 1
    val columns = "seq, kind, key, deleted, body, s1, s2, n1, n2, t1, a1, a2, commit_id, prev, void, writer, issued_at, valid_until"
    val tail = s"'' AS s1, '' AS s2, toInt64(0) AS n1, toInt64(0) AS n2, toDateTime64(0, 6) AS t1, emptyArrayString() AS a1, emptyArrayString() AS a2, 'planted-$slot' AS commit_id, " +
      s"toUInt64($last) AS prev, toUInt8(0) AS void, '$writer' AS writer, fromUnixTimestamp64Milli(toInt64(${base + slot})) AS issued_at, toDateTime64(9999999999.999, 3) AS valid_until"
    val text = s"INSERT INTO control ($columns) SELECT $columns FROM (SELECT toUInt64($slot) AS seq, 'commit' AS kind, '${Rows.slotKey(slot)}' AS key, toUInt8(0) AS deleted, '' AS body, $tail UNION ALL " +
      s"SELECT toUInt64($slot) AS seq, '$kind' AS kind, concat('k', leftPad(toString(number), 8, '0')) AS key, toUInt8(${if (deleted) 1 else 0}) AS deleted, '$body' AS body, $tail FROM numbers($count))"
    val settings = Statements.commit(slot, Array.emptyByteArray).settings :+ ("max_block_size" -> "1048449")
    old(ServerSuite.done(db.direct.execute(Statement(text, Nil, settings, Payload.Alone))))
    last = slot
    slot
  }
}
object Planted {
  /** `insert`, sent while `control` is without the server's check of the head and without its two bounds against the
    * clock: for a block that a case puts where the server takes none any more. That is a header beside the chain,
    * which is damage; or a block as the server would publish it that had judged it while its `prev` was the head,
    * and by its stamp, and took until now, where a case does not hold one inside the server. The three constraints
    * are put back in their order (the server appends a constraint that is added), and the table's definition is
    * then again, byte for byte, the one the engine's statement makes. `stale`: the table's bound in seconds. */
  def unfenced[A](db: TestDatabase, stale: Int = ControlTable.StaleSeconds)(insert: => A): A = {
    db.command(s"ALTER TABLE control DROP CONSTRAINT ${ControlTable.FollowsHead}, DROP CONSTRAINT ${ControlTable.NotStale}, DROP CONSTRAINT ${ControlTable.Lease}")
    try insert finally db.command(s"ALTER TABLE control ADD CONSTRAINT ${ControlTable.FollowsHead} CHECK ${ControlTable.followsHead(db.name)}, " +
      s"ADD CONSTRAINT ${ControlTable.NotStale} CHECK issued_at >= now64(3) - INTERVAL $stale SECOND, ADD CONSTRAINT ${ControlTable.Lease} CHECK valid_until >= now64(3)")
  }
  /** `insert`, sent while `control` is without the server's check of the head alone: what the table's other
    * constraints and the token of a slot make of a block that the check refuses. The constraints are back in their
    * order afterwards, and the table's definition is the engine's own again. `stale`: the table's bound in seconds. */
  def unchecked[A](db: TestDatabase, stale: Int = ControlTable.StaleSeconds)(insert: => A): A = {
    db.command(s"ALTER TABLE control DROP CONSTRAINT ${ControlTable.FollowsHead}")
    try insert finally db.command(s"ALTER TABLE control DROP CONSTRAINT ${ControlTable.NotStale}, DROP CONSTRAINT ${ControlTable.Lease}, " +
      s"ADD CONSTRAINT ${ControlTable.FollowsHead} CHECK ${ControlTable.followsHead(db.name)}, " +
      s"ADD CONSTRAINT ${ControlTable.NotStale} CHECK issued_at >= now64(3) - INTERVAL $stale SECOND, ADD CONSTRAINT ${ControlTable.Lease} CHECK valid_until >= now64(3)")
  }
  def put(kind: String, key: String, body: String): Change = Change.Put(Row(kind, key, body, Columns.empty))
  def gone(kind: String, key: String): Change = Change.Delete(kind, key)
  /** The key of row `number` of a generated unit. */
  def numbered(number: Int): String = f"k$number%08d"
  def now(db: TestDatabase): Long = db.rows("SELECT toUnixTimestamp64Milli(now64(3)) AS now").head.whole("now")

  /** A row version as `control` holds it: its slot, kind and key, and whether it is a delete. */
  type Version = (Long, String, String, Boolean)
  /** The model of a pass at `floor` over `versions`: the versions it leaves, and what it removes by kind, the
    * superseded versions and the deletes left alone. */
  def collected(versions: Vector[(Long, Change)], floor: Long): (Vector[Version], Map[String, Long], Map[String, Long]) = {
    def version(slot: Long, change: Change): Version = (slot, change.kind, change.key, change match { case _: Change.Delete => true; case _ => false })
    val byKey = versions.groupBy((_, change) => (change.kind, change.key)).view.mapValues(_.sortBy(_._1)).toVector
    val judged = byKey.map { case ((kind, _), all) =>
      val (below, above) = all.partition(_._1 <= floor)
      val newest = below.lastOption.map(version(_, _))
      val alone = newest.filter(_._4)
      (kind, above.map(version(_, _)) ++ newest.filterNot(_._4), below.size - below.lastOption.size, alone.size)
    }
    def byKind(count: ((String, Vector[Version], Int, Int)) => Int): Map[String, Long] =
      judged.groupMapReduce(_._1)(found => count(found).toLong)(_ + _).filter(_._2 > 0)
    (judged.flatMap(_._2).sortBy(found => (found._2, found._3, found._1)), byKind(_._3), byKind(_._4))
  }

  /** The row versions `control` holds that are no header and not the engine's own, by kind, key and slot. */
  def held(db: TestDatabase): Vector[Version] =
    db.rows(s"SELECT seq, toString(kind) AS kind, key, deleted FROM control WHERE kind NOT IN ('commit', '${Rows.FloorKind}') ORDER BY kind, key, seq")
      .map(found => (found.whole("seq"), found.text("kind"), found.text("key"), found.whole("deleted") == 1))
  /** The state at `head`, without the engine's own row: kind, key and body of every row that is there. */
  def state(db: TestDatabase, head: Long): Vector[(String, String, String)] =
    db.rows(s"SELECT toString(kind) AS kind, key, argMax(body, seq) AS body, argMax(deleted, seq) AS gone FROM control WHERE kind NOT IN ('commit', '${Rows.FloorKind}') AND seq <= $head " +
      "GROUP BY kind, key HAVING gone = 0 ORDER BY kind, key").map(found => (found.text("kind"), found.text("key"), found.text("body")))
  def headers(db: TestDatabase): Vector[(Long, Long, Long)] =
    db.rows("SELECT seq, prev, void FROM control WHERE kind = 'commit' ORDER BY seq").map(found => (found.whole("seq"), found.whole("prev"), found.whole("void")))
  /** The recorded floor: slot, horizon and staging horizon in milliseconds, layout. */
  def floor(db: TestDatabase): Option[(Long, Long, String, String)] =
    db.rows(s"SELECT n1, n2, s1, body FROM control WHERE kind = '${Rows.FloorKind}' ORDER BY seq DESC LIMIT 1").headOption
      .map(found => (found.whole("n1"), found.whole("n2"), found.text("s1"), found.text("body")))
}
