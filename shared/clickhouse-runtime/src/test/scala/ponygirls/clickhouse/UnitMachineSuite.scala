package ponygirls.clickhouse

import io.circe.Json
import ponygirls.storage.{StorageFailure, StorageFailureClass}
import scala.concurrent.duration.*

/** The commit protocol of design 5.2 as a state machine, against scripted answers and a clock the test moves: no server.
  * Each case states the statements the writer must send, in order, and nothing else. */
final class UnitMachineSuite extends munit.FunSuite {
  import Script.*
  import Engines.row

  private val Slot1 = "00000000000000000001"
  private val Slot2 = "00000000000000000002"
  private def bench(): Bench = new Bench(Limits)
  /** The first unit of a writer: it registers `id-1` and opens at `head`; its commit id is `id-2`. */
  private def begin(bench: Bench, head: Long): Script =
    bench.script.step { case Sent.Register("id-1") => done }.step { case Sent.Open => opened(head, Stamp0) }
  private def write(unit: WriteView): String = { unit.put(row("item", "a", "x")); "result" }
  private def field(commit: Sent.Commit, name: String): Json = commit.rows.head.hcursor.downField(name).focus.get
  /** A request without its query id: what two attempts of one block have in common. */
  private def unasked(request: WireRequest): List[(String, String)] = request.query.filterNot(_._1 == "query_id")
  private def ended(bench: Bench): Unit = assert(bench.script.finished, bench.script.problems)

  test("a unit commits by one block under the slot's token and the read-back of the slot") {
    val b = bench()
    begin(b, 0).step { case Sent.Commit(1, _, _) => done }.step { case Sent.Slot(Slot1, _) => holder("id-2") }
    assertEquals(b.unit { unit => unit.relyOnLease(Stamp0 + 9000); unit.relyOnLease(Stamp0 + 5000); write(unit) }, Right("result"))
    ended(b)
    val commit = b.script.commits.head
    assertEquals(commit.rows.map(_.noSpaces), Vector(
      """{"seq":1,"kind":"commit","key":"00000000000000000001","deleted":0,"body":"","s1":"","s2":"","n1":0,"n2":0,"t1":"0000000000.000000","a1":[],"a2":[],"commit_id":"id-2","prev":0,"void":0,"writer":"id-1","issued_at":"1700000000.000","valid_until":"1700000005.000"}""",
      """{"seq":1,"kind":"item","key":"a","deleted":0,"body":"x","s1":"","s2":"","n1":0,"n2":0,"t1":"0000000000.000000","a1":[],"a2":[],"commit_id":"id-2","prev":0,"void":0,"writer":"id-1","issued_at":"1700000000.000","valid_until":"1700000005.000"}"""))
    // Its query id is the writer's third: after the registration and the opening read. One block for the slot's token and
    // one block for the unit, whatever the server's profile.
    assertEquals(commit.request.query, List("query" -> "INSERT INTO control FORMAT JSONEachRow", "query_id" -> "query-3", "database" -> "db", "wait_end_of_query" -> "1",
      "max_execution_time" -> "20", "async_insert" -> "0") ++ ClickHouseClient.OverflowModes.map(_ -> "throw") ++ ClickHouseClient.AsWritten ++
      List("insert_deduplication_token" -> "slot-1", "insert_deduplicate" -> "1", "deduplicate_insert" -> "enable", "max_insert_block_size" -> "1048449",
        "max_insert_block_size_bytes" -> "0", "min_insert_block_size_rows" -> "1048449", "min_insert_block_size_bytes" -> "268402944", "use_strict_insert_block_limits" -> "0",
        "max_threads" -> "1", "max_insert_threads" -> "1", "input_format_json_max_object_size" -> "536870912"))
  }

  test("the next unit of the writer does not register again, opens at the slot it committed and commits in the next") {
    val b = bench()
    begin(b, 0).step { case Sent.Commit(1, _, _) => done }.step { case Sent.Slot(Slot1, _) => holder("id-2") }
      .step { case Sent.Open => opened(1, Stamp0 + 10) }.step { case Sent.Commit(2, _, _) => done }.step { case Sent.Slot(Slot2, _) => holder("id-3") }
    assertEquals((b.unit(write), b.unit(write)), (Right("result"), Right("result")))
    ended(b)
    val second = b.script.commits(1)
    assertEquals((field(second, "prev"), field(second, "writer"), field(second, "commit_id"), field(second, "issued_at")),
      (Json.fromInt(1), Json.fromString("id-1"), Json.fromString("id-3"), Json.fromString("1700000000.010")))
  }

  test("a unit that writes nothing sends no block; a deleted row and a row written twice are one version each") {
    val b = bench()
    begin(b, 0)
    assertEquals(b.unit(_.head), Right(0L))
    b.script.step { case Sent.Open => opened(0, Stamp0) }.step { case Sent.Commit(1, _, _) => done }.step { case Sent.Slot(Slot1, _) => holder("id-2") }
    assertEquals(b.unit { unit => unit.put(row("item", "a", "1")); unit.delete("item", "b"); unit.put(row("item", "a", "2")); unit.get("item", "a").map(_.body) -> unit.get("item", "b") },
      Right(Some("2") -> None))
    ended(b)
    assertEquals(b.script.commits.head.rows.tail.map(line => (line.hcursor.get[String]("key").toOption.get, line.hcursor.get[Int]("deleted").toOption.get, line.hcursor.get[String]("body").toOption.get)),
      Vector(("b", 1, ""), ("a", 0, "2")))
  }

  test("another commit id in the slot: the unit fails conflict-with-writer, and the next unit checks the header that passed it") {
    val b = bench()
    begin(b, 0).step { case Sent.Commit(1, _, _) => done }.step { case Sent.Slot(Slot1, _) => holder("of-another-writer") }
    assertEquals(b.unit(write), Left("conflict-with-writer"))
    b.script.step { case Sent.Open => opened(1, Stamp0) }.step { case Sent.Headers("00000000000000000000", Slot1, "10000") => links(1L -> 0L) }
    assertEquals(b.unit(_.head), Right(1L))
    ended(b)
  }

  test("an empty slot after an acknowledged block: the token is used up, and the unit takes the next slot with the same prev") {
    val b = bench()
    begin(b, 0).step { case Sent.Commit(1, _, _) => done }.step { case Sent.Slot(Slot1, _) => vacant }
      .step { case Sent.Commit(2, _, _) => done }.step { case Sent.Slot(Slot2, _) => holder("id-2") }
      .step { case Sent.Open => opened(2, Stamp0) }
    assertEquals(b.unit(write), Right("result"))
    assertEquals(b.unit(_.head), Right(2L))
    ended(b)
    val List(first, second) = b.script.commits
    assertEquals(List("seq", "key", "prev", "commit_id", "writer").map(field(second, _)),
      List(Json.fromInt(2), Json.fromString(Slot2), Json.fromInt(0), field(first, "commit_id"), field(first, "writer")))
  }

  test("the only attempt refused: lease-ended, unit-too-long, and after a restart store-unavailable with a fresh registration next") {
    def refusedBy(constraint: String): (Either[String, String], Bench) = {
      val b = bench()
      begin(b, 0).step { case Sent.Commit(1, _, _) => refused(constraint) }
      (b.unit(write), b)
    }
    val (lease, afterLease) = refusedBy("lease")
    val (stale, afterStale) = refusedBy("not_stale")
    val (restarted, afterRestart) = refusedBy("registered")
    assertEquals((lease, stale, restarted), (Left("lease-ended"), Left("unit-too-long"), Left("store-unavailable")))
    List(afterLease, afterStale, afterRestart).foreach(ended)
    // After `lease` the session stays; after `registered` the next unit registers an id never used before.
    afterLease.script.step { case Sent.Open => opened(0, Stamp0) }
    afterRestart.script.step { case Sent.Register("id-3") => done }.step { case Sent.Open => opened(0, Stamp0) }
    assertEquals((afterLease.unit(_.head), afterRestart.unit(_.head)), (Right(0L), Right(0L)))
    List(afterLease, afterRestart).foreach(ended)
  }

  test("an attempt of unknown outcome is repeated unchanged, under the same token and session, until the server answers") {
    val b = bench()
    begin(b, 0).step { case Sent.Commit(1, _, _) => lost }.step { case Sent.Commit(1, _, _) => failed(500, 241) }.step { case Sent.Commit(1, _, _) => failed(503, 0) }
      .step { case Sent.Commit(1, _, _) => done }.step { case Sent.Slot(Slot1, _) => holder("id-2") }
    assertEquals(b.unit(write), Right("result"))
    ended(b)
    val attempts = b.script.commits
    assertEquals(attempts.size, 4)
    assert(attempts.forall(attempt => java.util.Arrays.equals(attempt.request.body, attempts.head.request.body) && unasked(attempt.request) == unasked(attempts.head.request)))
    assertEquals(attempts.flatMap(attempt => Engines.asked(attempt.request)).distinct.size, 4, "each attempt travels under a query id of its own")
    assertEquals(b.pace.nanos(), (Limits.repeatPause * 3).toNanos, "one pause before each repeat")
  }

  test("in doubt, then another commit id in the slot: conflict-with-writer") {
    val b = bench()
    begin(b, 0).step { case Sent.Commit(1, _, _) => lost }.step { case Sent.Commit(1, _, _) => done }.step { case Sent.Slot(Slot1, _) => holder("of-another-writer") }
    assertEquals(b.unit(write), Left("conflict-with-writer"))
    ended(b)
  }

  test("the restart exit: a repeat refused `registered` ends in a fresh registration and one read of the slot, with no void header") {
    def exit(inSlot: Reply): (Either[String, String], Bench) = {
      val b = bench()
      begin(b, 0).step { case Sent.Commit(1, _, _) => lost }.step { case Sent.Commit(1, _, _) => refused("registered") }
        .step { case Sent.Register("id-3") => done }.step { case Sent.Slot(Slot1, _) => inSlot }
      (b.unit(write), b)
    }
    val (landed, afterLanded) = exit(holder("id-2"))
    val (absent, afterAbsent) = exit(vacant)
    val (taken, afterTaken) = exit(holder("of-another-writer"))
    assertEquals((landed, absent, taken), (Right("result"), Left("store-unavailable"), Left("store-unavailable")))
    List(afterLanded, afterAbsent, afterTaken).foreach { b =>
      ended(b)
      assertEquals(b.script.commits.size, 2, "the block is not sent again and no void header is written")
    }
    // The next unit carries the fresh id, and after the commit that landed it opens without a chain read.
    afterLanded.script.step { case Sent.Open => opened(1, Stamp0) }.step { case Sent.Commit(2, _, _) => done }.step { case Sent.Slot(Slot2, _) => holder("id-4") }
    assertEquals(afterLanded.unit(write), Right("result"))
    ended(afterLanded)
    assertEquals(field(afterLanded.script.commits.last, "writer"), Json.fromString("id-3"))
  }

  test("the restart exit registers until a registration is acknowledged, each time under an id never used before") {
    val b = bench()
    begin(b, 0).step { case Sent.Commit(1, _, _) => lost }.step { case Sent.Commit(1, _, _) => refused("registered") }
      .step { case Sent.Register("id-3") => lost }.step { case Sent.Register("id-4") => failed(500, 202) }.step { case Sent.Register("id-5") => done }
      .step { case Sent.Slot(Slot1, _) => lost }.step { case Sent.Slot(Slot1, _) => holder("id-2") }
    assertEquals(b.unit(write), Right("result"))
    ended(b)
  }

  test("the close: a repeat refused `lease` or `not_stale` reads the slot and, if it is empty, decides it by a void header") {
    def close(constraint: String, afterVoid: Reply): (Either[String, String], Bench) = {
      val b = bench()
      begin(b, 0).step { case Sent.Commit(1, _, _) => lost }.step { case Sent.Commit(1, _, _) => refused(constraint) }
        .step { case Sent.Slot(Slot1, _) => vacant }.step { case Sent.Stamp => rows(s"""{"stamp":${Stamp0 + 7000}}""") }
        .step { case Sent.Commit(1, _, _) => done }.step { case Sent.Slot(Slot1, _) => afterVoid }
      (b.unit(write), b)
    }
    val (closed, afterClosed) = close("lease", holder("id-2/void"))
    val (stale, afterStale) = close("not_stale", holder("id-2/void"))
    val (landed, afterLanded) = close("lease", holder("id-2"))
    val (taken, afterTaken) = close("lease", holder("of-another-writer"))
    val (usedUp, afterUsedUp) = close("not_stale", vacant)
    assertEquals((closed, stale, landed, taken, usedUp), (Left("lease-ended"), Left("unit-too-long"), Right("result"), Left("lease-ended"), Left("unit-too-long")))
    List(afterClosed, afterStale, afterLanded, afterTaken, afterUsedUp).foreach(ended)
    // The void header: alone in its block, under the slot's token, with the unit's session id, a fresh stamp and no lease.
    val List(attempt, _, void) = afterClosed.script.commits
    assertEquals(void.rows.map(_.noSpaces), Vector(
      """{"seq":1,"kind":"commit","key":"00000000000000000001","deleted":0,"body":"","s1":"","s2":"","n1":0,"n2":0,"t1":"0000000000.000000","a1":[],"a2":[],"commit_id":"id-2/void","prev":0,"void":1,"writer":"id-1","issued_at":"1700000007.000","valid_until":"9999999999.999"}"""))
    assertEquals(unasked(void.request), unasked(attempt.request))
    // The void header is the head now: the next unit opens at it without a chain read. A slot another writer took is checked.
    afterClosed.script.step { case Sent.Open => opened(1, Stamp0) }
    afterTaken.script.step { case Sent.Open => opened(1, Stamp0) }.step { case Sent.Headers(_, Slot1, _) => links(1L -> 0L) }
    assertEquals((afterClosed.unit(_.head), afterTaken.unit(_.head)), (Right(1L), Right(1L)))
    List(afterClosed, afterTaken).foreach(ended)
  }

  test("the close ends without a void header when the slot already holds the unit's commit or another writer's") {
    def close(inSlot: Reply): (Either[String, String], Bench) = {
      val b = bench()
      begin(b, 0).step { case Sent.Commit(1, _, _) => lost }.step { case Sent.Commit(1, _, _) => refused("lease") }.step { case Sent.Slot(Slot1, _) => inSlot }
      (b.unit(write), b)
    }
    val (landed, afterLanded) = close(holder("id-2"))
    val (taken, afterTaken) = close(holder("of-another-writer"))
    assertEquals((landed, taken), (Right("result"), Left("lease-ended")))
    List(afterLanded, afterTaken).foreach(ended)
  }

  test("a void header refused `registered` is the restart exit; one of unknown outcome is decided again from the slot") {
    val restarted = bench()
    begin(restarted, 0).step { case Sent.Commit(1, _, _) => lost }.step { case Sent.Commit(1, _, _) => refused("lease") }
      .step { case Sent.Slot(Slot1, _) => vacant }.step { case Sent.Stamp => rows(s"""{"stamp":$Stamp0}""") }.step { case Sent.Commit(1, _, _) => refused("registered") }
      .step { case Sent.Register("id-3") => done }.step { case Sent.Slot(Slot1, _) => vacant }
    assertEquals(restarted.unit(write), Left("store-unavailable"))
    ended(restarted)

    val unknown = bench()
    begin(unknown, 0).step { case Sent.Commit(1, _, _) => lost }.step { case Sent.Commit(1, _, _) => refused("lease") }
      .step { case Sent.Slot(Slot1, _) => vacant }.step { case Sent.Stamp => lost }
      .step { case Sent.Slot(Slot1, _) => vacant }.step { case Sent.Stamp => rows(s"""{"stamp":$Stamp0}""") }.step { case Sent.Commit(1, _, _) => lost }
      .step { case Sent.Slot(Slot1, _) => holder("id-2/void") }
    assertEquals(unknown.unit(write), Left("lease-ended"))
    ended(unknown)
  }

  // A 200 whose body is cut, lacks its column, holds another type or is not ClickHouse's at all.
  test("a 200 that cannot be read is no answer: the block is repeated and the slot read again, and the unit is committed") {
    val b = bench()
    begin(b, 0).step { case Sent.Commit(1, _, _) => foreign }.step { case Sent.Commit(1, _, _) => done }
      .step { case Sent.Slot(Slot1, _) => rows("""{"holders":["id-""") }.step { case Sent.Slot(Slot1, _) => rows("""{"another":"column"}""") }
      .step { case Sent.Slot(Slot1, _) => rows("""{"holders":"id-2"}""") }.step { case Sent.Slot(Slot1, _) => foreign }
      .step { case Sent.Slot(Slot1, _) => holder("id-2") }.step { case Sent.Open => opened(1, Stamp0) }
    assertEquals(b.unit(write), Right("result"))
    assertEquals(b.unit(_.head), Right(1L), "the writer goes on: nothing was a fault")
    ended(b)
    assertEquals(b.script.commits.size, 2)
  }

  test("a 200 without a row is no answer where an empty result has a meaning: an empty slot and a page of the chain are told by a row") {
    val b = bench()
    begin(b, 0).step { case Sent.Commit(1, _, _) => done }.step { case Sent.Slot(Slot1, _) => empty }.step { case Sent.Slot(Slot1, _) => rows("""{"holders":[]}""", """{"holders":[]}""") }
      .step { case Sent.Slot(Slot1, _) => holder("id-2") }
    assertEquals(b.unit(write), Right("result"))
    ended(b)
    assertEquals(b.script.commits.size, 1, "the block was sent for a second slot")
    // A page of headers without a row is not "no header": the unit fails, the engine is not at fault.
    val chain = bench()
    begin(chain, 3).step { case _: Sent.Headers => empty }.step { case Sent.Open => opened(3, Stamp0) }.step { case _: Sent.Headers => links(1L -> 0L, 2L -> 1L, 3L -> 2L) }
    assertEquals((chain.unit(write), chain.unit(_.head)), (Left("store-unavailable"), Right(3L)))
    ended(chain)
  }

  // What an intermediary before the server answers by itself (an empty 200), or from another statement.
  test("a 200 that does not name the statement's query id is not the server's answer: a block so answered is sent again under its token, and a slot so read is read again") {
    val b = bench()
    begin(b, 0).step { case Sent.Commit(1, _, _) => unsent }.step { case Sent.Commit(1, _, _) => misdirected(done) }.step { case Sent.Commit(1, _, _) => done }
      .step { case Sent.Slot(Slot1, _) => misdirected(vacant) }.step { case Sent.Slot(Slot1, _) => holder("id-2") }
      .step { case Sent.Open => opened(1, Stamp0) }
    assertEquals(b.unit(write), Right("result"))
    assertEquals(b.unit(_.head), Right(1L))
    ended(b)
    assertEquals(b.script.commits.map(_.slot), List(1L, 1L, 1L), "an empty slot was believed and the block sent for the next one")
  }

  test("a refusal that does not name the statement's query id is not the server's: the unit is in doubt, its block is sent again, and what the server says then holds") {
    val landed = bench()
    begin(landed, 0).step { case Sent.Commit(1, _, _) => misdirected(refused("lease")) }.step { case Sent.Commit(1, _, _) => done }.step { case Sent.Slot(Slot1, _) => holder("id-2") }
    assertEquals(landed.unit(write), Right("result"))
    ended(landed)
    // The server's own refusal of the repeat finds the unit in doubt: the close.
    val closed = bench()
    begin(closed, 0).step { case Sent.Commit(1, _, _) => misdirected(refused("registered")) }.step { case Sent.Commit(1, _, _) => refused("lease") }
      .step { case Sent.Slot(Slot1, _) => holder("of-another-writer") }
    assertEquals(closed.unit(write), Left("lease-ended"))
    ended(closed)
  }

  test("a snapshot read answered by an empty 200 that does not name its query id is not 'nothing found': the unit fails and does not commit") {
    val b = bench()
    begin(b, 0).step { case Sent.Point("item", "a") => unsent }
    assertEquals(b.unit { unit => if ((try unit.get("item", "a") catch { case _: ClickHouseFailure => None }).isEmpty) write(unit) else "found" }, Left("store-unavailable"))
    ended(b)
    assertEquals(b.script.commits, Nil)
    // The server's own answer without a row is "nothing found".
    val absent = bench()
    begin(absent, 0).step { case Sent.Point("item", "a") => empty }
    assertEquals(absent.unit(_.get("item", "a")), Right(None))
    ended(absent)
  }

  test("in the close and in the restart exit a 200 that cannot be read is no answer either") {
    val closing = bench()
    begin(closing, 0).step { case Sent.Commit(1, _, _) => lost }.step { case Sent.Commit(1, _, _) => refused("lease") }
      .step { case Sent.Slot(Slot1, _) => foreign }
      .step { case Sent.Slot(Slot1, _) => vacant }.step { case Sent.Stamp => rows("""{"stamp":""") }
      .step { case Sent.Slot(Slot1, _) => vacant }.step { case Sent.Stamp => rows("""{"now":1}""") }
      .step { case Sent.Slot(Slot1, _) => vacant }.step { case Sent.Stamp => rows(s"""{"stamp":$Stamp0}""") }
      .step { case Sent.Commit(1, _, _) => foreign }.step { case Sent.Slot(Slot1, _) => holder("id-2/void") }
    assertEquals(closing.unit(write), Left("lease-ended"))
    ended(closing)
    val restarted = bench()
    begin(restarted, 0).step { case Sent.Commit(1, _, _) => lost }.step { case Sent.Commit(1, _, _) => refused("registered") }
      .step { case Sent.Register("id-3") => foreign }.step { case Sent.Register("id-4") => done }
      .step { case Sent.Slot(Slot1, _) => rows("""{"holders":[""") }.step { case Sent.Slot(Slot1, _) => holder("id-2") }
    assertEquals(restarted.unit(write), Right("result"))
    ended(restarted)
  }

  test("a 200 that cannot be read before the block is sent fails the unit store-unavailable, and a read so answered keeps it from committing") {
    val opening = bench()
    opening.script.step { case Sent.Register("id-1") => done }.step { case Sent.Open => foreign }
    assertEquals(opening.unit(write), Left("store-unavailable"))
    val chain = bench()
    begin(chain, 3).step { case _: Sent.Headers => rows("""{"slots":[1,2,3],"prevs":[0,1]}""") }
    assertEquals(chain.unit(write), Left("store-unavailable"))
    val registering = bench()
    registering.script.step { case Sent.Register("id-1") => foreign }.step { case Sent.Register("id-2") => done }.step { case Sent.Open => opened(0, Stamp0) }
    assertEquals((registering.unit(write), registering.unit(_.head)), (Left("store-unavailable"), Right(0L)))
    val reading = bench()
    begin(reading, 0).step { case Sent.Point("item", "a") => rows("""{"seq":1,"key":"a"}""") }
    assertEquals(reading.unit { unit => try unit.get("item", "a") catch { case scala.util.control.NonFatal(_) => None }; write(unit) }, Left("store-unavailable"))
    List(opening, chain, registering, reading).foreach { b => ended(b); assertEquals(b.script.commits, Nil) }
  }

  test("a staged INSERT answered by a 200 that is not the server's is not acknowledged: its stage is abandoned") {
    val b = bench()
    begin(b, 0).step { case Sent.Other(_) => foreign }
    val outcome = b.unit { unit =>
      val stage = unit.staging.open(StagedTable("chunks", List(StagedColumn.Text("body"))), "ns", "source")
      val answered = try { stage.insert(List(StagedRow(0, List(StagedValue.Text("x"))))); "acknowledged" } catch { case failure: ClickHouseFailure => failure.code }
      intercept[IllegalArgumentException](unit.record(stage))
      (answered, stage.rows)
    }
    assertEquals(outcome, Right(("store-unavailable", 0L)))
    ended(b)
  }

  test("whatever is thrown after the block was sent, the caller is told outcome-unknown, and nothing follows the unresolved unit") {
    val b = bench()
    begin(b, 0).step { case Sent.Commit(1, _, _) => done }.step { case Sent.Slot(Slot1, _) => throw new IllegalStateException("not the wire's failure") }
    assertEquals((b.unit(write), b.unit(write)), (Left("outcome-unknown"), Left("store-fault")))
    ended(b)
  }

  test("a commit in doubt at the unit's deadline: the answer is outcome-unknown at the deadline and not before, and the unit is resolved afterwards") {
    val b = bench()
    begin(b, 0)
    val answer = new java.util.concurrent.CompletableFuture[String]
    var attempts = 0
    var answeredAt: Option[Long] = None
    var waits = List.empty[FiniteDuration]
    // The server is silent until a quarter of a second after the deadline; then it takes the block.
    val silentUntil = (Limits.duration + Limits.repeatPause).toNanos
    lazy val attempt: PartialFunction[Sent, Reply] = { case Sent.Commit(1, _, request) =>
      attempts += 1
      waits ::= request.within
      if (answer.isDone && answeredAt.isEmpty) answeredAt = Some(b.pace.nanos())
      if (b.pace.nanos() < silentUntil) { b.script.step(attempt); lost }
      else { b.script.step { case Sent.Slot(Slot1, within) => waits ::= within; holder("id-2") }; done }
    }
    b.script.step(attempt)
    b.writer.run(write, answer)
    ended(b)
    assertEquals(outcome(answer), Left("outcome-unknown"))
    assertEquals(answeredAt, Some(Limits.duration.toNanos), "told at the first attempt after the deadline, not earlier")
    assertEquals(attempts, (Limits.duration / Limits.repeatPause).toInt + 2)
    // While the caller waited no statement was awaited beyond the deadline; afterwards a statement has its own deadline.
    assertEquals(waits.reverse.take(3), List(25.seconds, 25.seconds, 25.seconds))
    assertEquals(waits.take(4), List(25.seconds, 25.seconds, 25.seconds, Limits.repeatPause))
    // The unit committed after all: the writer knows its slot, and the next unit opens there.
    b.script.step { case Sent.Open => opened(1, Stamp0) }
    assertEquals(b.unit(_.head), Right(1L))
    ended(b)
  }

  test("a closing engine stops resolving a commit in doubt: its caller is told outcome-unknown") {
    val b = bench()
    begin(b, 0).step { case Sent.Commit(1, _, _) => lost }.step { case Sent.Commit(1, _, _) => b.stopping = true; lost }
    assertEquals(b.unit(write), Left("outcome-unknown"))
    ended(b)
  }

  test("a store that acknowledges every block and shows every slot empty: each next slot is taken after a pause, the caller is told outcome-unknown at the unit's deadline, and a closing engine ends the unit") {
    val b = bench()
    begin(b, 0)
    val answer = new java.util.concurrent.CompletableFuture[String]
    var taken = Vector.empty[(Long, Long)]
    var unpaced: Option[Long] = None
    var answeredAt: Option[Long] = None
    // The store answers so until the engine closes, a second after the unit's deadline.
    val closingAt = (Limits.duration + 1.second).toNanos
    lazy val attempt: PartialFunction[Sent, Reply] = { case Sent.Commit(slot, _, _) =>
      if (taken.lastOption.exists(_._2 == b.pace.nanos())) { unpaced = Some(slot); throw new AssertionError(s"slot $slot was taken without a pause") }
      taken :+= (slot, b.pace.nanos())
      if (answer.isDone && answeredAt.isEmpty) answeredAt = Some(b.pace.nanos())
      if (b.pace.nanos() >= closingAt) b.stopping = true
      b.script.step { case Sent.Slot(_, _) => if (!b.stopping) b.script.step(attempt); vacant }
      done
    }
    b.script.step(attempt)
    b.writer.run(write, answer)
    assertEquals(unpaced, None, "a next slot was taken without a pause")
    ended(b)
    assertEquals(outcome(answer), Left("outcome-unknown"))
    assertEquals(answeredAt, Some(Limits.duration.toNanos), "told at the first block after the deadline, not earlier")
    val slots = ((Limits.duration + 1.second) / Limits.repeatPause).toInt + 1
    assertEquals(taken, (0 until slots).map(index => (index + 1L, (Limits.repeatPause * index.toLong).toNanos)).toVector, "one slot after another, one pause between two")
    assertEquals(b.script.commits.map(commit => (field(commit, "prev"), field(commit, "commit_id"))).distinct, List((Json.fromInt(0), Json.fromString("id-2"))), "the same unit from the same head in every slot")
  }

  test("a unit above its rows or its bytes, or beyond its duration, is refused before any block is sent") {
    val rows = new Bench(Limits.copy(rows = 3))
    begin(rows, 0)
    assertEquals(rows.unit { unit => (1 to 3).foreach(index => unit.put(row("item", index.toString, ""))) }, Left("unit-too-large"))
    val bytes = new Bench(Limits.copy(bytes = Rows.RowOverheadBytes * 2 + 4 + 1 + 9))
    begin(bytes, 0)
    assertEquals(bytes.unit(_.put(row("item", "a", "0123456789"))), Left("unit-too-large"))
    val late = bench()
    begin(late, 0)
    assertEquals(late.unit { unit => late.pace.advance(Limits.duration); write(unit) }, Left("unit-too-long"))
    List(rows, bytes, late).foreach { b => ended(b); assertEquals(b.script.commits, Nil) }
    // At the bounds a unit is sent.
    val atRows = new Bench(Limits.copy(rows = 3))
    begin(atRows, 0).step { case Sent.Commit(1, _, _) => done }.step { case Sent.Slot(Slot1, _) => holder("id-2") }
    assertEquals(atRows.unit { unit => (1 to 2).foreach(index => unit.put(row("item", index.toString, ""))) }, Right(()))
    val atBytes = new Bench(Limits.copy(bytes = Rows.RowOverheadBytes * 2 + 4 + 1 + 10))
    begin(atBytes, 0).step { case Sent.Commit(1, _, _) => done }.step { case Sent.Slot(Slot1, _) => holder("id-2") }
    assertEquals(atBytes.unit(_.put(row("item", "a", "0123456789"))), Right(()))
    List(atRows, atBytes).foreach(ended)
  }

  test("a registration that is not acknowledged fails the unit before it reads the head, and its id is abandoned") {
    val b = bench()
    b.script.step { case Sent.Register("id-1") => lost }
    assertEquals(b.unit(write), Left("store-unavailable"))
    b.script.step { case Sent.Register("id-2") => failed(500, 241) }
    assertEquals(b.unit(write), Left("store-unavailable"))
    b.script.step { case Sent.Register("id-3") => done }.step { case Sent.Open => opened(0, Stamp0) }
    assertEquals(b.unit(_.head), Right(0L))
    ended(b)
  }

  test("a writer more than a page of headers behind checks the chain from the first header that is there, page by page, before its unit opens") {
    val b = new Bench(Limits.copy(chainPage = 2))
    // The log was shortened below slot 7 (design 5.8) and slot 9 has no header (a used-up token).
    b.script.step { case Sent.Register("id-1") => done }.step { case Sent.Open => opened(12, Stamp0) }
      .step { case Sent.Headers("", "00000000000000000012", "2") => links(7L -> 6L, 8L -> 7L) }
      .step { case Sent.Headers("00000000000000000008", "00000000000000000012", "2") => links(10L -> 8L, 11L -> 10L) }
      .step { case Sent.Headers("00000000000000000011", "00000000000000000012", "2") => links(12L -> 11L) }
      .step { case Sent.Open => opened(12, Stamp0 + 5) }
    assertEquals(b.unit(unit => (unit.head, unit.stamp)), Right((12L, Stamp0 + 5)), "the unit is the second opening read's")
    ended(b)
  }

  test("the scan of a long log is not charged to a unit: however long its pages take, the unit that follows has its whole duration") {
    val b = new Bench(Limits.copy(chainPage = 2))
    val slow = Limits.duration * 2 / 3
    b.script.step { case Sent.Register("id-1") => done }.step { case Sent.Open => opened(5, Stamp0) }
      .step { case Sent.Headers("", _, _) => b.pace.advance(slow); links(1L -> 0L, 2L -> 1L) }
      .step { case Sent.Headers("00000000000000000002", _, _) => b.pace.advance(slow); links(3L -> 2L, 4L -> 3L) }
      .step { case Sent.Headers("00000000000000000004", _, _) => b.pace.advance(slow); links(5L -> 4L) }
      // Another writer committed slot 6 meanwhile: the unit checks that one header itself.
      .step { case Sent.Open => opened(6, Stamp0 + 120000) }.step { case Sent.Headers("00000000000000000005", "00000000000000000006", "2") => links(6L -> 5L) }
      .step { case Sent.Commit(7, _, _) => done }.step { case Sent.Slot("00000000000000000007", _) => holder("id-2") }
    assertEquals(b.unit(write), Right("result"))
    ended(b)
    assertEquals(field(b.script.commits.head, "issued_at"), Json.fromString("1700000120.000"))
  }

  test("what the scan has checked stays checked: after a page that failed, the next unit goes on from the last header it reached") {
    val b = new Bench(Limits.copy(chainPage = 2))
    b.script.step { case Sent.Register("id-1") => done }.step { case Sent.Open => opened(5, Stamp0) }
      .step { case Sent.Headers("", _, _) => links(1L -> 0L, 2L -> 1L) }.step { case Sent.Headers("00000000000000000002", _, _) => lost }
    assertEquals(b.unit(write), Left("store-unavailable"))
    b.script.step { case Sent.Open => opened(5, Stamp0) }
      .step { case Sent.Headers("00000000000000000002", _, _) => links(3L -> 2L, 4L -> 3L) }.step { case Sent.Headers("00000000000000000004", _, _) => foreign }
    assertEquals(b.unit(write), Left("store-unavailable"))
    // One header is left: within a page of the head the unit checks it itself.
    b.script.step { case Sent.Open => opened(5, Stamp0) }.step { case Sent.Headers("00000000000000000004", _, _) => links(5L -> 4L) }
    assertEquals(b.unit(_.head), Right(5L))
    ended(b)
    assertEquals(b.script.commits, Nil)
  }

  test("a break found by the scan is the engine's fault as any other") {
    val b = new Bench(Limits.copy(chainPage = 2))
    b.script.step { case Sent.Register("id-1") => done }.step { case Sent.Open => opened(5, Stamp0) }
      .step { case Sent.Headers("", _, _) => links(1L -> 0L, 2L -> 1L) }.step { case Sent.Headers("00000000000000000002", _, _) => links(3L -> 2L, 4L -> 2L) }
    assertEquals((b.unit(write), b.unit(write)), (Left("store-fault"), Left("store-fault")))
    ended(b)
  }

  test("a broken chain is the engine's fault: the unit fails store-fault and so does every later unit, without a statement") {
    def broken(head: Long, headers: Reply): Bench = {
      val b = bench()
      b.script.step { case Sent.Register("id-1") => done }.step { case Sent.Open => opened(head, Stamp0) }.step { case _: Sent.Headers => headers }
      assertEquals(b.unit(write), Left("store-fault"))
      assertEquals(b.unit(write), Left("store-fault"))
      intercept[ClickHouseFailure](b.reader.run(_.head))
      ended(b)
      b
    }
    broken(3, links(1L -> 0L, 2L -> 1L, 3L -> 1L)) // two headers name the same prev
    broken(3, links(1L -> 0L, 3L -> 2L)) // a header was removed from the middle
    broken(3, links(1L -> 0L, 2L -> 1L)) // the chain ends before the head
    broken(3, links()) // the head has no header
  }

  test("a head behind the last known head, and two headers in one slot, are the engine's fault") {
    val behind = bench()
    begin(behind, 0).step { case Sent.Commit(1, _, _) => done }.step { case Sent.Slot(Slot1, _) => holder("id-2") }.step { case Sent.Open => opened(0, Stamp0) }
    assertEquals((behind.unit(write), behind.unit(write), behind.unit(write)), (Right("result"), Left("store-fault"), Left("store-fault")))
    ended(behind)
    val doubled = bench()
    begin(doubled, 0).step { case Sent.Commit(1, _, _) => done }.step { case Sent.Slot(Slot1, _) => holders("id-2", "x") }
    // The block was sent: what became of the unit is not known, and nothing follows it.
    assertEquals((doubled.unit(write), doubled.unit(write)), (Left("outcome-unknown"), Left("store-fault")))
    ended(doubled)
  }

  test("a unit whose read failed does not commit, whatever its work made of the failure") {
    val b = bench()
    begin(b, 0).step { case Sent.Point("item", "a") => lost }
    assertEquals(b.unit { unit => try unit.get("item", "a") catch { case _: ClickHouseFailure => None }; write(unit) }, Left("store-unavailable"))
    ended(b)
    assertEquals(b.script.commits, Nil)
  }

  test("a snapshot read carries the unit's head and deadline; one refused by the deadline fails the unit unit-too-long") {
    val b = bench()
    begin(b, 5).step { case Sent.Headers("", _, _) => links(5L -> 4L) }.step { case Sent.Point("item", "a") => failed(500, 395) }
    assertEquals(b.unit(_.get("item", "a")), Left("unit-too-long"))
    ended(b)
    val read = b.script.requests.last.query.toMap
    assertEquals((read.get("param_head"), read.get("param_deadline"), read.get("max_threads")),
      (Some("5"), Some((Stamp0 + Limits.duration.toMillis).toString), Some("1")))
  }

  // What the callers of a storage port decide on (`StorageFailure.classOf`): the shared worker makes a unit again at once
  // after `conflict-with-writer` and after nothing else.
  test("the failures of the four classes every storage port names are StorageFailures of those classes, however they arise; the engine's own failures have no class") {
    def thrown(b: Bench)(work: WriteView => Any): Throwable = intercept[java.util.concurrent.ExecutionException](b.started(work).get()).getCause
    val closing = bench()
    begin(closing, 0).step { case Sent.Commit(1, _, _) => closing.stopping = true; lost }
    val broken = bench()
    begin(broken, 0).step { case Sent.Commit(1, _, _) => done }.step { case Sent.Slot(Slot1, _) => throw new IllegalStateException("after the block was sent") }
    val taken = bench()
    begin(taken, 0).step { case Sent.Commit(1, _, _) => done }.step { case Sent.Slot(Slot1, _) => holder("of-another-writer") }
    val late = bench()
    begin(late, 0)
    val stale = bench()
    begin(stale, 0).step { case Sent.Commit(1, _, _) => refused("not_stale") }
    val expired = bench()
    begin(expired, 0).step { case Sent.Point("item", "a") => failed(500, 395) }
    val large = new Bench(Limits.copy(rows = 2))
    begin(large, 0)
    val classed = List(thrown(closing)(write), thrown(broken)(write), thrown(taken)(write), thrown(late) { unit => late.pace.advance(Limits.duration); write(unit) }, thrown(stale)(write),
      thrown(expired)(_.get("item", "a")), thrown(large) { unit => unit.put(row("item", "a", "")); unit.put(row("item", "b", "")) })
    assertEquals(classed, List(StorageFailureClass.OutcomeUnknown, StorageFailureClass.OutcomeUnknown, StorageFailureClass.ConflictWithWriter, StorageFailureClass.UnitTooLong,
      StorageFailureClass.UnitTooLong, StorageFailureClass.UnitTooLong, StorageFailureClass.UnitTooLarge).map(StorageFailure(_, None)))
    assertEquals(classed.map(StorageFailure.code).distinct, List(Some("outcome-unknown"), Some("conflict-with-writer"), Some("unit-too-long"), Some("unit-too-large")))

    val lease = bench()
    begin(lease, 0).step { case Sent.Commit(1, _, _) => refused("lease") }
    val restarted = bench()
    begin(restarted, 0).step { case Sent.Commit(1, _, _) => refused("registered") }
    val unreachable = bench()
    unreachable.script.step { case Sent.Register("id-1") => lost }
    val faulted = bench()
    faulted.script.step { case Sent.Register("id-1") => done }.step { case Sent.Open => opened(2, Stamp0) }.step { case _: Sent.Headers => links(1L -> 0L) }
    val own = List(thrown(lease)(write), thrown(restarted)(write), thrown(unreachable)(write), thrown(faulted)(write))
    assertEquals(own, List(ClickHouseFailure.Kind.LeaseEnded, ClickHouseFailure.Kind.Unavailable, ClickHouseFailure.Kind.Unavailable, ClickHouseFailure.Kind.Fault).map(ClickHouseFailure(_)))
    assertEquals((own.map(StorageFailure.classOf).distinct, own.map(_.getMessage)), (List(None), List("lease-ended", "store-unavailable", "store-unavailable", "store-fault")))
    List(closing, broken, taken, late, stale, expired, large, lease, restarted, unreachable, faulted).foreach(ended)
  }

  test("the production bounds: 60 s, one block below 1 048 449 rows and 256 MiB, a quarter of a second between repeats") {
    assertEquals(UnitLimits.production, UnitLimits(60.seconds, 1048448, 268402943L, 250.millis, 10000))
    assertEquals(ControlTable.StaleSeconds.seconds, UnitLimits.production.duration)
    val config = EngineConfig.production(Endpoint(java.net.URI.create("http://127.0.0.1:8123"), "service", "default", None))
    assertEquals((config.statements, config.writers, config.readers, config.connectTimeout, config.maxAnswerBytes), (StatementLimits(20, 25.seconds),
      ponygirls.runtime.AdmissionConfig(1, 64, 30.seconds), ponygirls.runtime.AdmissionConfig(8, 64, 30.seconds), 5.seconds, 64L * 1024 * 1024))
    config.validate()
    intercept[IllegalArgumentException](config.copy(writers = config.writers.copy(maxActive = 2)).validate())
    intercept[IllegalArgumentException](config.copy(units = config.units.copy(rows = UnitLimits.MaxRows + 1)).validate())
    intercept[IllegalArgumentException](config.copy(units = config.units.copy(bytes = UnitLimits.MaxBytes + 1)).validate())
    intercept[IllegalArgumentException](config.copy(units = config.units.copy(duration = 1500.millis)).validate())
  }

  // A scope inside a unit (WriteView.attempt), against scripted answers: what the unit sends is stated statement by
  // statement, and compared with what the same unit sends without the scope.

  private final class Refusal extends RuntimeException("refused by the operation")
  private def sentBy(bench: Bench): List[(List[(String, String)], String)] = bench.script.requests.map(request => (request.query, new String(request.body, java.nio.charset.StandardCharsets.UTF_8)))
  private def written(commit: Sent.Commit): Vector[(String, Int, String)] =
    commit.rows.tail.map(line => (line.hcursor.get[String]("key").toOption.get, line.hcursor.get[Int]("deleted").toOption.get, line.hcursor.get[String]("body").toOption.get))

  test("a unit with a dropped scope sends, statement by statement and byte for byte, what the same unit sends without the scope") {
    def unit(scoped: Boolean): (Bench, Either[String, (Option[String], Option[String], Option[Row], Option[Row], Vector[String])]) = {
      val b = bench()
      begin(b, 0).step { case Sent.Point("item", "d") => empty }.step { case Sent.Other(_) => rows() }.step { case Sent.Commit(1, _, _) => done }.step { case Sent.Slot(Slot1, _) => holder("id-2") }
      b -> b.unit { unit =>
        unit.relyOnLease(Stamp0 + 9000)
        unit.put(row("item", "a", "1"))
        unit.put(row("item", "b", "1"))
        unit.delete("item", "c")
        if (scoped) {
          val thrown = intercept[Refusal](unit.attempt {
            // Every key the unit wrote is written again, in another order, and a new one beside them.
            unit.put(row("item", "c", "dropped"))
            unit.delete("item", "b")
            unit.put(row("item", "a", "dropped"))
            unit.put(row("item", "d", "dropped"))
            unit.relyOnLease(Stamp0 + 1000)
            assertEquals((unit.get("item", "a").map(_.body), unit.get("item", "b"), unit.get("item", "c").map(_.body), unit.get("item", "d").map(_.body)),
              (Some("dropped"), None, Some("dropped"), Some("dropped")), "inside the scope the unit reads the scope's writes")
            throw new Refusal
          })
          assertEquals(thrown.getMessage, "refused by the operation")
        }
        unit.put(row("item", "e", "1"))
        (unit.get("item", "a").map(_.body), unit.get("item", "b").map(_.body), unit.get("item", "c"), unit.get("item", "d"), unit.range(KeyRange("item", "", None, 10, reverse = false)).map(_.key))
      }
    }
    val (plain, without) = unit(scoped = false)
    val (scoped, withScope) = unit(scoped = true)
    assertEquals(without, Right((Some("1"), Some("1"), None, None, Vector.empty)))
    assertEquals(withScope, without)
    List(plain, scoped).foreach(ended)
    assertEquals(sentBy(scoped), sentBy(plain))
    assertEquals(written(scoped.script.commits.head), Vector(("a", 0, "1"), ("b", 0, "1"), ("c", 1, ""), ("e", 0, "1")))
    assertEquals(field(scoped.script.commits.head, "valid_until"), Json.fromString("1700000009.000"), "a lease only the dropped scope relied on is not the unit's")
  }

  test("a scope that returns is kept: its writes are the unit's, in the order of each key's last write, with the lease it relied on") {
    val b = bench()
    begin(b, 0).step { case Sent.Commit(1, _, _) => done }.step { case Sent.Slot(Slot1, _) => holder("id-2") }
    assertEquals(b.unit { unit =>
      unit.put(row("item", "a", "1"))
      unit.put(row("item", "b", "1"))
      val result = unit.attempt {
        unit.put(row("item", "a", "kept"))
        unit.delete("item", "c")
        unit.relyOnLease(Stamp0 + 1000)
        "of the scope"
      }
      unit.put(row("item", "d", "1"))
      (result, unit.get("item", "a").map(_.body), unit.get("item", "c"))
    }, Right(("of the scope", Some("kept"), None)))
    ended(b)
    assertEquals(written(b.script.commits.head), Vector(("b", 0, "1"), ("a", 0, "kept"), ("c", 1, ""), ("d", 0, "1")))
    assertEquals(field(b.script.commits.head, "valid_until"), Json.fromString("1700000001.000"))
  }

  test("scopes nest: one dropped inside one that is kept leaves the outer writes, and one kept inside one that is dropped goes with it") {
    val b = bench()
    begin(b, 0).step { case Sent.Commit(1, _, _) => done }.step { case Sent.Slot(Slot1, _) => holder("id-2") }
    assertEquals(b.unit { unit =>
      unit.put(row("item", "a", "unit"))
      unit.attempt {
        unit.put(row("item", "b", "outer, kept"))
        intercept[Refusal](unit.attempt { unit.put(row("item", "a", "inner, dropped")); unit.put(row("item", "c", "inner, dropped")); unit.delete("item", "b"); throw new Refusal })
        assertEquals((unit.get("item", "a").map(_.body), unit.get("item", "b").map(_.body)), (Some("unit"), Some("outer, kept")))
        unit.put(row("item", "d", "outer, kept"))
      }
      intercept[Refusal](unit.attempt {
        unit.attempt { unit.put(row("item", "e", "inner, kept inside a dropped one")); unit.delete("item", "a") }
        assertEquals((unit.get("item", "e").map(_.body), unit.get("item", "a")), (Some("inner, kept inside a dropped one"), None))
        throw new Refusal
      })
      unit.get("item", "a").map(_.body)
    }, Right(Some("unit")))
    ended(b)
    assertEquals(written(b.script.commits.head), Vector(("a", 0, "unit"), ("b", 0, "outer, kept"), ("d", 0, "outer, kept")))
  }

  test("a unit whose every write was in a dropped scope commits nothing and takes no slot; what the scope threw is passed on as it is") {
    val b = bench()
    begin(b, 0)
    val failure = new Refusal
    assertEquals(b.unit { unit =>
      val thrown = intercept[Refusal](unit.attempt { unit.put(row("item", "a", "dropped")); unit.delete("item", "b"); throw failure })
      thrown eq failure
    }, Right(true))
    ended(b)
    assertEquals(b.script.commits, Nil)
    // A scope that is left otherwise than by an exception of the operation, here by a jump out of it, did not return:
    // it is dropped as well.
    b.script.step { case Sent.Open => opened(0, Stamp0) }.step { case Sent.Commit(1, _, _) => done }.step { case Sent.Slot(Slot1, _) => holder("id-2") }
    assertEquals(b.unit { unit =>
      unit.put(row("item", "a", "of the unit"))
      val left = scala.util.boundary[String] { unit.attempt { unit.put(row("item", "a", "dropped")); scala.util.boundary.break("jumped out") }; "returned" }
      left -> unit.get("item", "a").map(_.body)
    }, Right("jumped out" -> Some("of the unit")))
    ended(b)
    assertEquals(written(b.script.commits.head), Vector(("a", 0, "of the unit")))
  }

  test("a stage recorded inside a dropped scope is abandoned with it: it takes no rows and no unit records it again; one recorded inside a kept scope is recorded") {
    val chunks = StagedTable("head_chunks", List(StagedColumn.Text("body")))
    def chunk(ordinal: Int): StagedRow = StagedRow(ordinal, List(StagedValue.Text("b")))
    val b = bench()
    begin(b, 0).step { case Sent.Other(_) => done }.step { case Sent.Other(_) => done }.step { case Sent.Commit(1, _, _) => done }.step { case Sent.Slot(Slot1, _) => holder("id-4") }
    var dropped = Option.empty[Stage]
    assertEquals(b.unit { unit =>
      val (first, second) = (unit.staging.open(chunks, "ns", "source"), unit.staging.open(chunks, "ns", "source"))
      first.insert(List(chunk(0)))
      second.insert(List(chunk(0)))
      dropped = Some(first)
      intercept[Refusal](unit.attempt { unit.put(row("head", "source", unit.record(first))); throw new Refusal })
      intercept[IllegalArgumentException](unit.record(first))
      intercept[IllegalArgumentException](first.insert(List(chunk(1))))
      unit.attempt(unit.put(row("head", "source", unit.record(second))))
      intercept[IllegalArgumentException](unit.record(second))
      (first.rows, unit.get("head", "source").map(_.body) == Some(second.id))
    }, Right((1L, true)))
    ended(b)
    assertEquals(written(b.script.commits.head).map(_._1), Vector("source"))
    // No later unit records the abandoned stage either.
    b.script.step { case Sent.Open => opened(1, Stamp0) }
    assertEquals(b.unit { unit => intercept[IllegalArgumentException](unit.record(dropped.get)); unit.head }, Right(1L))
    ended(b)
  }

  // Several reads in one statement (ReadView.getAll), against scripted answers.

  /** The one row of an answer: the rows found, each a kind, a key and a body, with what they measure unless `weight` says otherwise. */
  private def frame(found: Seq[(String, String, String)], weight: Option[Long] = None): String = {
    def texts(values: Seq[String]): String = values.map(value => Json.fromString(value).noSpaces).mkString("[", ",", "]")
    def each(value: String): String = found.map(_ => value).mkString("[", ",", "]")
    val measured = found.map((kind, key, body) => Rows.measure(Change.Put(row(kind, key, body)))).sum
    s"""{"weight":"${weight.getOrElse(measured)}","kinds":${texts(found.map(_._1))},"keys":${texts(found.map(_._2))},"bodies":${texts(found.map(_._3))},"s1s":${each("\"\"")},"s2s":${each("\"\"")},""" +
      s""""n1s":${each("\"0\"")},"n2s":${each("0")},"t1s":${each("\"0\"")},"a1s":${each("[]")},"a2s":${each("[]")}}"""
  }
  private val Most = ReadLimits.of(EngineConfig.ProductionAnswerBytes).answerBytes
  private def all(kind: String, prefix: String): KeyRange = KeyRange(kind, prefix, None, 10, reverse = false)

  test("several reads are one statement: the keys as one set of tuples and each range as a term on the primary key, under the snapshot's head and deadline") {
    val b = bench()
    b.script.step { case Sent.Open => opened(7, Stamp0) }.step { case Sent.Other(_) => rows(frame(List(("item", "p/b", "1"), ("other", "x", "2"), ("item", "p/b", "1"), ("item", "p/a", "3")))) }
    val read = b.reader.run(_.getAll(List("item" -> "p/b", "other" -> "x", "item" -> "none", "item" -> "p/b"),
      List(KeyRange("item", "p/", None, 2, reverse = false), KeyRange("other", "", Some("y\t"), 5, reverse = true))))
    ended(b)
    assertEquals(read, Found(Vector(Some(row("item", "p/b", "1")), Some(row("other", "x", "2")), None, Some(row("item", "p/b", "1"))),
      Vector(Vector(row("item", "p/a", "3"), row("item", "p/b", "1")), Vector(row("other", "x", "2")))))
    val request = b.script.requests.last
    assertEquals(new String(request.body, java.nio.charset.StandardCharsets.UTF_8),
      "SELECT weight, arrayMap(r -> r.1, kept) AS kinds, arrayMap(r -> r.2, kept) AS keys, arrayMap(r -> r.3, kept) AS bodies, arrayMap(r -> r.4, kept) AS s1s, " +
        "arrayMap(r -> r.5, kept) AS s2s, arrayMap(r -> r.6, kept) AS n1s, arrayMap(r -> r.7, kept) AS n2s, arrayMap(r -> r.8, kept) AS t1s, arrayMap(r -> r.9, kept) AS a1s, " +
        "arrayMap(r -> r.10, kept) AS a2s FROM (SELECT weight, arrayFilter(r -> weight <= {most:UInt64}, found) AS kept FROM (SELECT found, " +
        "arraySum(arrayMap(r -> 512 + length(r.1) + length(r.2) + length(r.3) + length(r.4) + length(r.5) + arraySum(arrayMap(item -> 16 + length(item), r.9)) + " +
        "arraySum(arrayMap(item -> 16 + length(item), r.10)), found)) AS weight FROM (SELECT arrayConcat(" +
        "groupArrayIf(row, (kind, key) IN (({k0:String}, {v0:String}), ({k1:String}, {v1:String}), ({k0:String}, {v2:String}))), " +
        "arraySlice(arraySort(r -> r.2, groupArrayIf(row, kind = {rk0:String} AND startsWith(key, {rp0:String}))), 1, {rl0:UInt64}), " +
        "arraySlice(arrayReverseSort(r -> r.2, groupArrayIf(row, kind = {rk1:String} AND startsWith(key, {rp1:String}) AND key < {rb1:String})), 1, {rl1:UInt64})) AS found FROM (" +
        "SELECT kind, key, (toString(kind), key, newest.2, newest.3, newest.4, newest.5, newest.6, newest.7, newest.8, newest.9) AS row FROM (" +
        "SELECT kind, key, argMax((deleted, body, s1, s2, n1, n2, toUnixTimestamp64Micro(t1), a1, a2), seq) AS newest FROM control WHERE (" +
        "(kind, key) IN (({k0:String}, {v0:String}), ({k1:String}, {v1:String}), ({k0:String}, {v2:String})) OR (kind = {rk0:String} AND startsWith(key, {rp0:String})) OR " +
        "(kind = {rk1:String} AND startsWith(key, {rp1:String}) AND key < {rb1:String})) AND seq <= {head:UInt64} AND " +
        "(SELECT throwIf(now64(3) > fromUnixTimestamp64Milli({deadline:Int64}), 'snapshot-expired')) = 0 GROUP BY kind, key) WHERE newest.1 = 0)))) FORMAT JSONEachRow")
    // The statement's own settings and parameters, after those of every statement: one thread, as a point read; a key asked twice travels once.
    assertEquals(request.query.drop(5 + ClickHouseClient.OverflowModes.size + ClickHouseClient.AsWritten.size), List("max_threads" -> "1",
      "param_k0" -> "item", "param_k1" -> "other", "param_v0" -> "p/b", "param_v1" -> "x", "param_v2" -> "none",
      "param_rk0" -> "item", "param_rp0" -> "p/", "param_rl0" -> "2", "param_rk1" -> "other", "param_rp1" -> "", "param_rb1" -> "y\\t", "param_rl1" -> "5",
      "param_most" -> Most.toString, "param_head" -> "7", "param_deadline" -> (Stamp0 + 60000).toString))
    assertEquals((request.contentType, Most), (None, (64L * 1024 * 1024 - 512) / 6))
  }

  test("a unit's own writes answer its keys without a statement and are applied to its ranges: of a range the server is asked as many rows more as the unit wrote inside it") {
    val b = bench()
    begin(b, 0).step { case Sent.Other(_) => rows(frame(List(("item", "p/b", "committed"), ("item", "p/c", "committed"), ("item", "p/d", "committed"), ("item", "q", "committed")))) }
      .step { case Sent.Commit(1, _, _) => done }.step { case Sent.Slot(Slot1, _) => holder("id-2") }
    assertEquals(b.unit { unit =>
      unit.put(row("item", "p/a", "own"))
      unit.delete("item", "p/b")
      unit.put(row("item", "z", "own, outside the range"))
      unit.put(row("other", "p/x", "own, of another kind"))
      // Every key is the unit's own and no range is asked: nothing is sent.
      val own = unit.getAll(List("item" -> "p/a", "item" -> "p/b", "other" -> "p/x"), Nil)
      val both = unit.getAll(List("item" -> "p/a", "item" -> "q", "item" -> "p/b", "item" -> "none"), List(KeyRange("item", "p/", None, 2, reverse = false), KeyRange("item", "p/", None, 2, reverse = true)))
      (own.rows.map(_.map(_.body)), own.ranges, both.rows.map(_.map(_.body)), both.ranges.map(_.map(found => found.key -> found.body)))
    }, Right((Vector(Some("own"), None, Some("own, of another kind")), Vector.empty, Vector(Some("own"), Some("committed"), None, None),
      Vector(Vector("p/a" -> "own", "p/c" -> "committed"), Vector("p/d" -> "committed", "p/c" -> "committed")))))
    ended(b)
    // The keys the unit wrote are not asked; each range is asked for its limit and the two writes of the unit inside it.
    assertEquals(b.script.requests(2).query.filter((name, _) => name.startsWith("param_v") || name.startsWith("param_rl")),
      List("param_v0" -> "q", "param_v1" -> "none", "param_rl0" -> "4", "param_rl1" -> "4"))
  }

  test("one row is the answer of several reads, whatever was found: no row, two rows, and a row that is not this statement's fail the read and the unit") {
    val asked = List("item" -> "a", "item" -> "b")
    val ranges = List(all("item", "p/"))
    def read(reply: Reply, committing: Boolean = false): (Bench, Either[String, Found]) = {
      val b = bench()
      begin(b, 0).step { case Sent.Other(_) => reply }
      if (committing) b.script.step { case Sent.Commit(1, _, _) => done }.step { case Sent.Slot(Slot1, _) => holder("id-2") }
      // Whatever the work makes of a read that failed, the unit does not commit.
      b -> b.unit { unit =>
        val found = try unit.getAll(asked, ranges) catch { case scala.util.control.NonFatal(_) => Found(Vector(None, None), Vector(Vector.empty)) }
        unit.put(row("item", "a", "written over a row that was not seen"))
        found
      }
    }
    val a = ("item", "a", "1")
    val refused: List[(String, Reply)] = List(
      "no row" -> empty,
      "two rows" -> rows(frame(List(a)), frame(Nil)),
      "an empty 200 that is not the server's" -> unsent,
      "a foreign 200" -> foreign,
      "the answer to another statement" -> misdirected(rows(frame(List(a)))),
      "a row cut short" -> rows(frame(List(a)).dropRight(20)),
      "a row of a point read" -> rows("""{"seq":1,"key":"a","deleted":0,"body":"1","s1":"","s2":"","n1":0,"n2":0,"t1":0,"a1":[],"a2":[]}"""),
      "a row of a range read" -> rows("""{"key":"a","body":"1","s1":"","s2":"","n1":0,"n2":0,"t1":0,"a1":[],"a2":[]}"""),
      "a key that was not asked for" -> rows(frame(List(a, ("item", "c", "1")))),
      "a key of another kind" -> rows(frame(List(("other", "a", "1")))),
      "a key before the range's prefix" -> rows(frame(List(("item", "p", "1")))),
      "one key with two values" -> rows(frame(List(a, ("item", "a", "2")))),
      "rows that measure otherwise" -> rows(frame(List(a), weight = Some(Rows.measure(Change.Put(row("item", "a", "1"))) + 1))),
      "arrays of several lengths" -> rows(frame(List(a)).replace("\"keys\":[\"a\"]", "\"keys\":[\"a\",\"b\"]")),
      "an array that is none" -> rows(frame(List(a)).replace("\"a1s\":[[]]", "\"a1s\":[\"\"]")),
      "rows beyond the bound" -> rows(frame(List(a), weight = Some(Most + 1))),
      "a server's failure" -> failed(500, 241))
    refused.foreach { (what, reply) =>
      val (b, answer) = read(reply)
      assertEquals(answer, Left("store-unavailable"), what)
      assertEquals((b.script.commits, b.script.finished), (Nil, true), what)
    }
    // After the snapshot's deadline the failure is the unit's own.
    assertEquals(read(failed(500, Statements.Expired))._2, Left("unit-too-long"))
    // A key that a key read and a range both found is held twice with one value: one row, and the unit commits.
    val (twice, held) = read(rows(frame(List(("item", "p/x", "1"), a, ("item", "p/x", "1")))), committing = true)
    assertEquals(held, Right(Found(Vector(Some(row("item", "a", "1")), None), Vector(Vector(row("item", "p/x", "1"))))))
    assertEquals((twice.script.commits.size, twice.script.finished), (1, true))
  }

  test("what one call of several reads may ask and be answered: 256 keys, 64 ranges, a request that the server takes, rows that measure a sixth of the answer bound; beyond each it is refused and the unit goes on") {
    assertEquals(ReadLimits.of(EngineConfig.ProductionAnswerBytes), ReadLimits(256, 64, (64L * 1024 * 1024 - 512) / 6))
    val b = bench()
    begin(b, 0)
      // The bounds of what is asked are refused before a statement is sent: the first statement is the one at the bounds.
      .step { case Sent.Other(_) => rows(frame(Nil)) }
      .step { case Sent.Other(_) => rows(frame(Nil)) }
      .step { case Sent.Other(_) => rows(frame(Nil, weight = Some(Most + 1))) }
      .step { case Sent.Other(_) => rows(frame(List(("item", "a", "1")))) }
      .step { case Sent.Commit(1, _, _) => done }.step { case Sent.Slot(Slot1, _) => holder("id-2") }
    val keys = (1 to 257).map(index => "item" -> s"k$index")
    val ranges = (1 to 65).map(index => all("item", s"p$index/"))
    // A character of four bytes in UTF-8 travels in twelve. Eleven keys of 2 000 such characters travel in 264 000 bytes: the
    // call is sent (the engine had a bound of 262 144 bytes on a statement with its parameters, which was not the server's).
    // The server's limits are on one field, which a key of 10 923 such characters is beyond (131 076 bytes), and on the
    // request's line, which nine keys of 10 921 are beyond.
    val long = (1 to 11).map(index => "item" -> ("😀" * 2000 + index))
    assertEquals(b.unit { unit =>
      val refusals = List(() => unit.getAll(keys, Nil), () => unit.getAll(Nil, ranges), () => unit.getAll(List("item" -> "a", "item" -> "😀" * 10923), Nil),
        () => unit.getAll((1 to 9).map(index => "item" -> ("😀" * 10921 + index)), Nil)).map(call => intercept[IllegalArgumentException](call()).getMessage)
      unit.getAll(keys.take(256), ranges.take(64))
      unit.getAll(long, Nil)
      val large = intercept[IllegalArgumentException](unit.getAll(List("item" -> "a"), Nil)).getMessage
      // The unit goes on: it reads again and commits.
      val again = unit.getAll(List("item" -> "a"), Nil).rows.map(_.map(_.body))
      unit.put(row("item", "b", "written after the refusals"))
      (refusals.take(3), refusals(3).replaceFirst("of 11[0-9]{5} bytes", "of more than a megabyte"), large, again)
    }, Right((List("requirement failed: getAll: more than 256 keys", "requirement failed: getAll: more than 64 ranges",
      "requirement failed: the field param_v1 of a request travels in 131076 bytes: the server takes 131072 (http_max_field_value_size)"),
      "requirement failed: a request line of more than a megabyte: the server takes 1048576 (http_max_uri_size)",
      s"getAll: the rows found measure ${Most + 1} bytes, more than $Most", Vector(Some("1")))))
    ended(b)
    assertEquals(b.script.requests(3).query.count(_._1.startsWith("param_v")), 11, "the call of eleven long keys went out")
    // Malformed text and an unbounded range are refused as for a key and a range read; nothing is sent.
    b.script.step { case Sent.Open => opened(1, Stamp0) }
    assertEquals(b.unit { unit =>
      List(() => unit.getAll(List("commit" -> "a"), Nil), () => unit.getAll(List("" -> "a"), Nil), () => unit.getAll(List("item" -> "\ud83d"), Nil),
        () => unit.getAll(Nil, List(all("item", "").copy(limit = 0))), () => unit.getAll(Nil, List(all("item", "lone \udc00")))).map(call => intercept[IllegalArgumentException](call())).size
    }, Right(5))
    ended(b)
  }

  test("every read of a unit is one request, refused before it is sent when the server would not take it: a kind, a key, a prefix, a bound, a parameter or a staged read's names that travel in more than 131 072 bytes, a statement of more than 262 144; the read has not failed, and the unit reads again and commits") {
    val beyond = "k" * 131073
    val chunks = StagedTable("chunks", List(StagedColumn.Text("body")))
    val counted = SnapshotQuery("SELECT count() AS n FROM items", List(SnapshotTable("items", "item", "")), Nil)
    def range(kind: String, prefix: String, bound: Option[String]): KeyRange = KeyRange(kind, prefix, bound, 1, reverse = false)
    val b = bench()
    begin(b, 0).step { case Sent.Point("item", "a") => rows() }.step { case Sent.Commit(1, _, _) => done }.step { case Sent.Slot(Slot1, _) => holder("id-2") }
    assertEquals(b.unit { unit =>
      // Each read with the field of its request that is one byte too long.
      val reads = List[(String, () => Any)](
        "param_kind" -> (() => unit.get(beyond, "a")), "param_key" -> (() => unit.get("item", beyond)),
        "param_kind" -> (() => unit.range(range(beyond, "", None))), "param_prefix" -> (() => unit.range(range("item", beyond, None))), "param_beyond" -> (() => unit.range(range("item", "", Some(beyond)))),
        "param_k1" -> (() => unit.getAll(List("item" -> "a", beyond -> "a"), Nil)), "param_v1" -> (() => unit.getAll(List("item" -> "a", "item" -> beyond), Nil)),
        "param_rk0" -> (() => unit.getAll(Nil, List(range(beyond, "", None)))), "param_rp0" -> (() => unit.getAll(Nil, List(range("item", beyond, None)))),
        "param_rb1" -> (() => unit.getAll(Nil, List(range("item", "", None), range("item", "", Some(beyond))))),
        "param_wanted" -> (() => unit.select(counted.copy(parameters = List("wanted" -> Parameter.Text(beyond))))(_.whole("n"))),
        "param_snapshot_kind_0" -> (() => unit.select(counted.copy(tables = List(SnapshotTable("items", beyond, ""))))(_.whole("n"))),
        "param_snapshot_prefix_0_1" -> (() => unit.select(counted.copy(tables = List(SnapshotTable.under("items", "item", List("p/", beyond)))))(_.whole("n"))),
        "param_namespace" -> (() => unit.staged(chunks, beyond, "source", "stage", 0, 1)), "param_source" -> (() => unit.staged(chunks, "ns", beyond, "stage", 0, 1)),
        "param_stage" -> (() => unit.staged(chunks, "ns", "source", beyond, 0, 1)))
      val refused = reads.map((field, read) => field -> intercept[IllegalArgumentException](read()).getMessage)
      // A statement's text: alone it is the body of the request; beside the unit's own rows it is a field of the line.
      val text = intercept[IllegalArgumentException](unit.select(counted.copy(text = s"SELECT count() AS n, '${"x" * 262144}' AS padding FROM items"))(_.whole("n"))).getMessage
      unit.put(row("item", "own", "the unit's own"))
      val beside = intercept[IllegalArgumentException](unit.select(counted.copy(text = s"SELECT count() AS n, '${"x" * 131072}' AS padding FROM items"))(_.whole("n"))).getMessage
      (refused.filterNot((field, message) => message == s"requirement failed: the field $field of a request travels in 131073 bytes: the server takes 131072 (http_max_field_value_size)"),
        text.replaceFirst("of 26[0-9]{4} bytes", "of more"), beside.replaceFirst("in 13[0-9]{4} bytes", "in more"), unit.get("item", "a"))
    }, Right((Nil, "requirement failed: a statement of more: the server takes 262144 (max_query_size)",
      "requirement failed: the field query of a request travels in more: the server takes 131072 (http_max_field_value_size)", None)))
    ended(b)
    assertEquals(b.script.requests.size, 5, "a registration, the opening read, the one key read after the refusals, the block and its read-back")
  }

  test("the two bounds of a call of several reads are held against the fields the server takes of one request: the largest call, every key of a kind of its own and every range beyond a key, is a request of 808 fields, counted on the request itself") {
    val b = bench()
    b.script.step { case Sent.Open => opened(7, Stamp0) }.step { case Sent.Other(_) => rows(frame(Nil)) }
    b.reader.run(_.getAll((1 to 256).map(index => s"kind$index" -> "key"), (1 to 64).map(index => KeyRange("item", s"p$index/", Some(s"p$index/a"), 1, reverse = index % 2 == 0))))
    ended(b)
    assertEquals((b.script.requests.last.query.size, ReadLimits.LargestCallFields, RequestLimits.server.fields), (808, 808, 1000))
  }

  test("a statement's own time bound travels as its max_execution_time, once, and only its end at that bound is the unit's unit-too-long; a table of several prefixes is one term for each") {
    val counted = SnapshotQuery("SELECT count() AS n FROM items", List(SnapshotTable.under("items", "item", List("p/", "q/")), SnapshotTable("heads", "head", "h/")), Nil)
    def read(query: SnapshotQuery, reply: Reply): (Bench, Either[String, Vector[Long]]) = {
      val b = bench()
      b.script.step { case Sent.Open => opened(3, Stamp0) }.step { case Sent.Other(_) => reply }
      b -> (try Right(b.reader.run(_.select(query.copy(text = query.text + " WHERE key NOT IN (SELECT key FROM heads)"))(_.whole("n")))) catch { case scala.util.control.NonFatal(error) => Left(Engines.storeCode(error).get) })
    }
    val (plain, answered) = read(counted, rows("""{"n":"2"}"""))
    val (bounded, timedOut) = read(counted.copy(within = Some(1500.millis)), failed(408, Statements.TimedOut))
    assertEquals((answered, timedOut), (Right(Vector(2L)), Left("unit-too-long")))
    // Without a bound of its own the statement has the engine's, and its end there is the store's failure, as before; so is any other failure of a bounded one.
    assertEquals((read(counted, failed(408, Statements.TimedOut))._2, read(counted.copy(within = Some(1.second)), failed(500, 241))._2), (Left("store-unavailable"), Left("store-unavailable")))
    def settings(bench: Bench): List[(String, String)] = bench.script.requests.last.query.filter((name, _) => name == "max_execution_time" || name == "readonly" || name.startsWith("param_"))
    assertEquals(settings(plain), List("max_execution_time" -> "20", "readonly" -> "2", "param_snapshot_kind_0" -> "item", "param_snapshot_prefix_0" -> "p/", "param_snapshot_prefix_0_1" -> "q/",
      "param_snapshot_kind_1" -> "head", "param_snapshot_prefix_1" -> "h/", "param_snapshot_head" -> "3", "param_snapshot_deadline" -> (Stamp0 + 60000).toString))
    assertEquals(settings(bounded).take(2), List("readonly" -> "2", "max_execution_time" -> "1.500"))
    val text = new String(plain.script.requests.last.body, java.nio.charset.StandardCharsets.UTF_8)
    assert(text.contains("WHERE kind = {snapshot_kind_0:String} AND (startsWith(key, {snapshot_prefix_0:String}) OR startsWith(key, {snapshot_prefix_0_1:String})) AND seq <= {snapshot_head:UInt64}"), text)
    assert(text.contains("WHERE kind = {snapshot_kind_1:String} AND startsWith(key, {snapshot_prefix_1:String}) AND seq <= {snapshot_head:UInt64}"), text)
  }

  test("a statement's own time bound above the engine's bound for a statement is refused where the unit runs it: nothing is sent and the unit goes on; at the engine's bound it travels") {
    val counted = SnapshotQuery("SELECT count() AS n FROM items", List(SnapshotTable("items", "item", "")), Nil)
    // The bench's engine lets a statement run 20 s and its client waits 25 s, as production's.
    val b = bench()
    begin(b, 0).step { case Sent.Other(_) => rows("""{"n":"2"}""") }.step { case Sent.Commit(1, _, _) => done }.step { case Sent.Slot(Slot1, _) => holder("id-2") }
    assertEquals(b.unit { unit =>
      val refused = List(20001.millis, 25.seconds, 26.seconds, 1.hour).map(bound => intercept[IllegalArgumentException](unit.select(counted.copy(within = Some(bound)))(_.whole("n"))).getMessage)
      val atTheBound = unit.select(counted.copy(within = Some(20.seconds)))(_.whole("n"))
      unit.put(row("item", "a", "written after the refusals"))
      (refused.distinct, atTheBound)
    }, Right((List("requirement failed: a statement's own bound is at most the engine's bound for a statement, 20 s"), Vector(2L))))
    ended(b)
    assertEquals(b.script.requests.size, 5, "a registration, the opening read, the one statement at the bound, the block and its read-back")
    assertEquals(b.script.requests(2).query.filter(_._1 == "max_execution_time"), List("max_execution_time" -> "20.000"))
    // The bound is the configured one: an engine whose statements may run 3 s refuses 4 s and takes 3 s; and one whose
    // client waits 5 s for an answer, less than its server lets a statement run, refuses 5 s and takes 4 s, a second
    // less than its client waits.
    List(StatementLimits(3, 25.seconds) -> 3, StatementLimits(20, 5.seconds) -> 4).foreach { (limits, most) =>
      val script = new Script
      script.step { case Sent.Open => opened(0, Stamp0) }.step { case Sent.Other(_) => rows("""{"n":"0"}""") }
      var asked = 0
      val client = new ClickHouseClient(script, "db", limits, () => { asked += 1; s"query-$asked" })
      val reader = new Reader(client, Limits, new ManualPace, new Staging(client, () => "stage"), new FaultLatch)
      assertEquals(reader.run { unit =>
        val refused = intercept[IllegalArgumentException](unit.select(counted.copy(within = Some((most + 1).seconds)))(_.whole("n"))).getMessage
        refused -> unit.select(counted.copy(within = Some(most.seconds)))(_.whole("n"))
      }, s"requirement failed: a statement's own bound is at most the engine's bound for a statement, $most s" -> Vector(0L))
      assert(script.finished, script.problems)
      assertEquals(script.requests.last.query.filter(_._1 == "max_execution_time"), List("max_execution_time" -> s"$most.000"))
    }
  }

  test("a statement's own time bound leaves a second of the client's wait for the server's end of the statement to arrive: a bound equal to the wait, at which the two would give up together, is refused, and so is one less than a second below it; production keeps five seconds between the two") {
    val counted = SnapshotQuery("SELECT count() AS n FROM items", List(SnapshotTable("items", "item", "")), Nil)
    assertEquals(StatementLimits.AnswerMargin, 1.second)
    /** For an engine of these limits: the refusals of the bounds given, and the `max_execution_time` under which `taken` travels. */
    def bounds(limits: StatementLimits, refused: List[FiniteDuration], taken: Option[FiniteDuration]): (List[String], List[(String, String)]) = {
      val script = new Script
      script.step { case Sent.Open => opened(0, Stamp0) }
      taken.foreach(_ => script.step { case Sent.Other(_) => rows("""{"n":"0"}""") })
      var asked = 0
      val client = new ClickHouseClient(script, "db", limits, () => { asked += 1; s"query-$asked" })
      val reader = new Reader(client, Limits, new ManualPace, new Staging(client, () => "stage"), new FaultLatch)
      val messages = reader.run { unit =>
        val messages = refused.map(bound => intercept[IllegalArgumentException](unit.select(counted.copy(within = Some(bound)))(_.whole("n"))).getMessage.stripPrefix("requirement failed: a statement's own bound is at most the engine's bound for a statement, "))
        taken.foreach(bound => unit.select(counted.copy(within = Some(bound)))(_.whole("n")))
        messages
      }
      assert(script.finished, script.problems)
      messages.distinct -> taken.toList.flatMap(_ => script.requests.last.query.filter(_._1 == "max_execution_time"))
    }
    // The client waits as long as the server lets a statement run, or less: the bound is the wait less the second.
    assertEquals(bounds(StatementLimits(20, 20.seconds), List(20.seconds, 19001.millis), Some(19.seconds)), List("19 s") -> List("max_execution_time" -> "19.000"))
    assertEquals(bounds(StatementLimits(20, 3.seconds), List(3.seconds, 2001.millis, 20.seconds), Some(2.seconds)), List("2 s") -> List("max_execution_time" -> "2.000"))
    assertEquals(bounds(StatementLimits(20, 2500.millis), List(2500.millis, 1501.millis), Some(1500.millis)), List("1500 ms") -> List("max_execution_time" -> "1.500"))
    // A client that waits a second or less has no room for a bound of a statement's own.
    assertEquals(bounds(StatementLimits(20, 1.second), List(1.milli, 1.second), None), List("0 s") -> Nil)
    assertEquals(bounds(StatementLimits(20, 300.millis), List(1.milli), None), List("0 s") -> Nil)
    // Where the client waits more than a second longer than the server lets a statement run, as in production, the bound is the server's.
    assertEquals(bounds(StatementLimits(20, 21.seconds), List(20001.millis), Some(20.seconds)), List("20 s") -> List("max_execution_time" -> "20.000"))
    assertEquals(bounds(EngineConfig.production(Endpoint(java.net.URI.create("http://127.0.0.1:8123"), "service", "default", None)).statements, List(20001.millis, 24.seconds, 25.seconds), Some(20.seconds)),
      List("20 s") -> List("max_execution_time" -> "20.000"))
  }

  test("the bound of a row's JSON form is the server's limit for a JSON object less the room for a slot's digits, and the server's limit travels with every statement that carries a unit's rows: the block, a void header, and a range and a statement beside which the unit's own rows travel") {
    assertEquals((UnitLimits.production.rowJson, UnitLimits.RowJsonRoom, UnitLimits.production.rowJson + UnitLimits.RowJsonRoom), (536870848, 64, 536870912))
    List(1023, UnitLimits.MaxRowJson + 1).foreach(bound => intercept[IllegalArgumentException](Limits.copy(rowJson = bound).validate()))
    Limits.copy(rowJson = 1024).validate()
    val b = new Bench(Limits.copy(rowJson = 4096))
    val counted = SnapshotQuery("SELECT count() AS n FROM items", List(SnapshotTable("items", "item", "")), Nil)
    begin(b, 0).step { case Sent.Point("item", "a") => rows() }.step { case Sent.Other(_) => rows() }.step { case Sent.Other(_) => rows("""{"n":"0"}""") }
      .step { case Sent.Other(_) => rows() }.step { case Sent.Other(_) => rows("""{"n":"1"}""") }.step { case Sent.Commit(1, _, _) => done }.step { case Sent.Slot(Slot1, _) => holder("id-2") }
    assertEquals(b.unit { unit =>
      unit.get("item", "a")
      unit.range(all("item", ""))
      unit.select(counted)(_.whole("n"))
      unit.put(row("item", "a", "own"))
      unit.range(all("item", ""))
      unit.select(counted)(_.whole("n"))
    }, Right(Vector(1L)))
    ended(b)
    // The registration, the opening read and the three reads without rows of the unit's own do not carry it; the two reads with them and the block do.
    assertEquals(b.script.requests.map(_.query.collect { case ("input_format_json_max_object_size", value) => value }), List(Nil, Nil, Nil, Nil, Nil, List("4160"), List("4160"), List("4160"), Nil))
  }

  test("a kind or a key that no read could name is not written: put and delete refuse one that travels in more than 131 072 bytes, by the measure of a read's field, and the staging a namespace or a source; one of 14 563 characters always passes; nothing is sent, and the unit commits what it wrote") {
    val chunks = StagedTable("chunks", List(StagedColumn.Text("body")))
    // A euro sign travels in nine bytes, the most a character does: 14 563 of them are 131 067 bytes, one more is beyond.
    val (longest, beyond) = ("\u20ac" * 14563, "\u20ac" * 14564)
    def refused(what: String): String = s"requirement failed: a $what that travels in 131076 bytes, which no read could name: the server takes 131072 of a field (http_max_field_value_size)"
    val b = bench()
    // The stage that the unit opens at its end takes the writer's second id, so the unit's commit id is the third.
    begin(b, 0).step { case Sent.Commit(1, _, _) => done }.step { case Sent.Slot(Slot1, _) => holder("id-3") }
    assertEquals(b.unit { unit =>
      val refusals = List[(String, () => Any)]("key" -> (() => unit.put(row("item", beyond, "x"))), "kind" -> (() => unit.put(row(beyond, "a", "x"))),
        "key" -> (() => unit.delete("item", beyond)), "kind" -> (() => unit.delete(beyond, "a")), "key" -> (() => unit.attempt(unit.put(row("item", beyond, "x")))),
        "namespace" -> (() => unit.staging.open(chunks, beyond, "source")), "source" -> (() => unit.staging.open(chunks, "ns", beyond)))
        .map((what, write) => what -> intercept[IllegalArgumentException](write()).getMessage)
      unit.put(row(longest, longest, "x"))
      unit.delete(longest, longest + "a".take(0))
      unit.put(row("item", longest, "written after the refusals"))
      unit.staging.open(chunks, longest, longest)
      (refusals.filterNot((what, message) => message == refused(what)), unit.get("item", longest).map(_.body), unit.get(longest, longest))
    }, Right((Nil, Some("written after the refusals"), None)))
    ended(b)
    assertEquals((b.script.requests.size, b.script.commits.head.rows.size, RequestLimits.server.valueBytes / 9), (4, 3, 14563))
  }
}
