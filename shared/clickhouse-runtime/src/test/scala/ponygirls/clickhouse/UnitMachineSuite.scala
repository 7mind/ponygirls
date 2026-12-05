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
  /** The read that decides a slot which was read empty, while the caller waits: the slot again with the recorded
    * floor, in one statement; here of a store that no pass has collected. */
  private def unfloored(script: Script): Script = script.step { case Sent.Vacancy(_) => untouched }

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
    // one block for the unit, whatever the server's profile; and the read that the server's check of the head makes of
    // `control`, where it judges the block, is of the table's parts whatever a profile says of deletes that wait.
    assertEquals(commit.request.query, List("query" -> "INSERT INTO control FORMAT JSONEachRow", "query_id" -> "query-3", "database" -> "db", "wait_end_of_query" -> "1",
      "max_execution_time" -> "20", "async_insert" -> "0") ++ ClickHouseClient.OverflowModes.map(_ -> "throw") ++ ClickHouseClient.AsWritten ++
      List("insert_deduplication_token" -> "slot-1", "insert_deduplicate" -> "1", "deduplicate_insert" -> "enable", "max_insert_block_size" -> "1048449",
        "max_insert_block_size_bytes" -> "0", "min_insert_block_size_rows" -> "1048449", "min_insert_block_size_bytes" -> "268402944", "use_strict_insert_block_limits" -> "0",
        "max_threads" -> "1", "max_insert_threads" -> "1", "input_format_json_max_object_size" -> "536870912", "apply_mutations_on_fly" -> "0"))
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
    begin(b, 0).step { case Sent.Commit(1, _, _) => done }.step { case Sent.Slot(Slot1, _) => vacant }.step { case Sent.Vacancy(Slot1) => untouched }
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

  // The server's check of the head (owner decision Q317): a block whose `prev` is not the head when the server judges
  // it is refused `follows_head`, whatever its stamp and whether or not the server still holds the token of its slot.
  test("the only attempt refused by the server's check of the head: another header follows the head the unit read, the unit fails conflict-with-writer, and no slot is read for it") {
    val b = bench()
    begin(b, 0).step { case Sent.Commit(1, _, _) => refused("follows_head") }
    assertEquals(b.unit(write), Left("conflict-with-writer"))
    // The session stays, and the next unit checks the header that passed this one.
    b.script.step { case Sent.Open => opened(1, Stamp0) }.step { case Sent.Headers("00000000000000000000", Slot1, "10000") => links(1L -> 0L) }
    assertEquals(b.unit(_.head), Right(1L))
    ended(b)
    // The same after a used-up token: the block for the next slot is the unit's only one that could land.
    val skipped = bench()
    begin(skipped, 0).step { case Sent.Commit(1, _, _) => done }.step { case Sent.Slot(Slot1, _) => vacant }.step { case Sent.Vacancy(Slot1) => untouched }
      .step { case Sent.Commit(2, _, _) => refused("follows_head") }
    assertEquals(skipped.unit(write), Left("conflict-with-writer"))
    ended(skipped)
  }

  test("a repeat refused by the server's check of the head is decided by one read of the slot with the recorded floor: the unit's own header is the unit committed, once; another's, and an empty slot that the head has passed, are conflict-with-writer; an empty slot below a recorded floor is outcome-unknown") {
    def repeat(inSlot: Reply): (Either[String, String], Bench) = {
      val b = bench()
      begin(b, 0).step { case Sent.Commit(1, _, _) => lost }.step { case Sent.Commit(1, _, _) => refused("follows_head") }.step { case Sent.Vacancy(Slot1) => inSlot }
      (b.unit(write), b)
    }
    // The attempt in doubt had landed, and is what moved the head; another writer holds the slot; other writers passed the slot over its
    // used-up token; a pass may have removed the unit's own header from it.
    val (landed, afterLanded) = repeat(vacancy(List("id-2"), None))
    val (taken, afterTaken) = repeat(vacancy(List("of-another-writer"), None))
    val (passed, afterPassed) = repeat(untouched)
    val (collected, afterCollected) = repeat(vacancy(Nil, Some(5L -> Floor.Layout.toString)))
    assertEquals((landed, taken, passed, collected), (Right("result"), Left("conflict-with-writer"), Left("conflict-with-writer"), Left("outcome-unknown")))
    List(afterLanded, afterTaken, afterPassed, afterCollected).foreach { b =>
      ended(b)
      assertEquals(b.script.commits.size, 2, "the block and its repeat, and no void header")
    }
    // The unit that committed is the head: the next unit opens at it without a chain read.
    afterLanded.script.step { case Sent.Open => opened(1, Stamp0) }
    assertEquals(afterLanded.unit(_.head), Right(1L))
    ended(afterLanded)
    // A caller that was told at its deadline is told nothing more, and the floor is not read for it: the slot is read by itself.
    val late = bench()
    begin(late, 0).step { case Sent.Commit(1, _, _) => request => { late.pace.advance(Limits.duration); lost(request) } }
      .step { case Sent.Commit(1, _, _) => refused("follows_head") }.step { case Sent.Slot(Slot1, _) => holder("id-2") }
      .step { case Sent.Open => opened(1, Stamp0) }
    assertEquals((late.unit(write), late.unit(_.head)), (Left("outcome-unknown"), Right(1L)))
    ended(late)
  }

  test("the restart exit: a repeat refused `registered` ends in a fresh registration and one read of the slot, with no void header") {
    // The one read is the slot with the recorded floor, in one statement: what the slot holds, and whether a pass can have emptied it.
    def exit(inSlot: Reply): (Either[String, String], Bench) = {
      val b = bench()
      begin(b, 0).step { case Sent.Commit(1, _, _) => lost }.step { case Sent.Commit(1, _, _) => refused("registered") }
        .step { case Sent.Register("id-3") => done }.step { case Sent.Vacancy(Slot1) => inSlot }
      (b.unit(write), b)
    }
    val (landed, afterLanded) = exit(vacancy(List("id-2"), None))
    val (absent, afterAbsent) = exit(untouched)
    val (taken, afterTaken) = exit(vacancy(List("of-another-writer"), None))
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
      .step { case Sent.Vacancy(Slot1) => lost }.step { case Sent.Vacancy(Slot1) => vacancy(List("id-2"), None) }
    assertEquals(b.unit(write), Right("result"))
    ended(b)
  }

  test("the close: a repeat refused `lease` or `not_stale` reads the slot and, if it is empty, decides it by a void header") {
    // The read after the void header was acknowledged is the slot with the recorded floor, in one statement.
    def close(constraint: String, afterVoid: Reply): (Either[String, String], Bench) = {
      val b = bench()
      begin(b, 0).step { case Sent.Commit(1, _, _) => lost }.step { case Sent.Commit(1, _, _) => refused(constraint) }
        .step { case Sent.Slot(Slot1, _) => vacant }.step { case Sent.Open => opened(0, Stamp0 + 7000) }
        .step { case Sent.Commit(1, _, _) => done }.step { case Sent.Vacancy(Slot1) => afterVoid }
      (b.unit(write), b)
    }
    val (closed, afterClosed) = close("lease", vacancy(List("id-2/void"), None))
    val (stale, afterStale) = close("not_stale", vacancy(List("id-2/void"), None))
    val (landed, afterLanded) = close("lease", vacancy(List("id-2"), None))
    val (taken, afterTaken) = close("lease", vacancy(List("of-another-writer"), None))
    val (usedUp, afterUsedUp) = close("not_stale", untouched)
    assertEquals((closed, stale, landed, taken, usedUp), (Left("lease-ended"), Left("unit-too-long"), Right("result"), Left("lease-ended"), Left("unit-too-long")))
    List(afterClosed, afterStale, afterLanded, afterTaken, afterUsedUp).foreach(ended)
    // The void header: alone in its block, under the slot's token, with the unit's session id, a fresh stamp and no lease.
    val List(attempt, _, void) = afterClosed.script.commits
    assertEquals(void.rows.map(_.noSpaces), Vector(
      """{"seq":1,"kind":"commit","key":"00000000000000000001","deleted":0,"body":"","s1":"","s2":"","n1":0,"n2":0,"t1":"0000000000.000000","a1":[],"a2":[],"commit_id":"id-2/void","prev":0,"void":1,"writer":"id-1","issued_at":"1700000007.000","valid_until":"9999999999.999"}"""))
    assertEquals(unasked(void.request), unasked(attempt.request))
    // The void header is the head now: the next unit opens at it without a chain read. A slot another writer took is checked.
    afterClosed.script.step { case Sent.Open => opened(1, Stamp0 + 7000) }
    afterTaken.script.step { case Sent.Open => opened(1, Stamp0 + 7000) }.step { case Sent.Headers(_, Slot1, _) => links(1L -> 0L) }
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
      .step { case Sent.Slot(Slot1, _) => vacant }.step { case Sent.Open => opened(0, Stamp0) }.step { case Sent.Commit(1, _, _) => refused("registered") }
      .step { case Sent.Register("id-3") => done }.step { case Sent.Vacancy(Slot1) => untouched }
    assertEquals(restarted.unit(write), Left("store-unavailable"))
    ended(restarted)

    val unknown = bench()
    begin(unknown, 0).step { case Sent.Commit(1, _, _) => lost }.step { case Sent.Commit(1, _, _) => refused("lease") }
      .step { case Sent.Slot(Slot1, _) => vacant }.step { case Sent.Open => lost }
      .step { case Sent.Slot(Slot1, _) => vacant }.step { case Sent.Open => opened(0, Stamp0) }.step { case Sent.Commit(1, _, _) => lost }
      .step { case Sent.Slot(Slot1, _) => holder("id-2/void") }
    assertEquals(unknown.unit(write), Left("lease-ended"))
    ended(unknown)
  }

  test("a void header refused by the server's check of the head: the head moved after the round's read of it, no void header lands, and the slot, read once with the recorded floor, says what became of the unit") {
    def close(inSlot: Reply): (Either[String, String], Bench) = {
      val b = bench()
      begin(b, 0).step { case Sent.Commit(1, _, _) => lost }.step { case Sent.Commit(1, _, _) => refused("lease") }
        .step { case Sent.Slot(Slot1, _) => vacant }.step { case Sent.Open => opened(0, Stamp0 + 7000) }
        .step { case Sent.Commit(1, _, _) => refused("follows_head") }.step { case Sent.Vacancy(Slot1) => inSlot }
      (b.unit(write), b)
    }
    val (passed, afterPassed) = close(untouched)
    val (landed, afterLanded) = close(vacancy(List("id-2"), None))
    val (taken, afterTaken) = close(vacancy(List("of-another-writer"), None))
    val (collected, afterCollected) = close(vacancy(Nil, Some(5L -> Floor.Layout.toString)))
    assertEquals((passed, landed, taken, collected), (Left("lease-ended"), Right("result"), Left("lease-ended"), Left("outcome-unknown")))
    List(afterPassed, afterLanded, afterTaken, afterCollected).foreach { b =>
      ended(b)
      assertEquals(b.script.commits.size, 3, "the block, its repeat and the one void header")
    }
  }

  // The independent review's finding 1: a void header carries a fresh stamp, so only its slot still being the one
  // after the head keeps it out of a slot that other writers have passed.
  test("the close reads the head with the stamp of a void header and sends none once the head has moved: the slot is read once more and says what became of the unit") {
    // The read after the head moved is the one that decides the unit: the slot with the recorded floor, in one statement.
    def close(constraint: String, head: Long, inSlot: Reply): (Either[String, String], Bench) = {
      val b = bench()
      begin(b, 0).step { case Sent.Commit(1, _, _) => lost }.step { case Sent.Commit(1, _, _) => refused(constraint) }
        .step { case Sent.Slot(Slot1, _) => vacant }.step { case Sent.Open => opened(head, Stamp0 + 7000) }.step { case Sent.Vacancy(Slot1) => inSlot }
      (b.unit(write), b)
    }
    // Other writers passed the slot over its used-up token; the unit's own block landed in it between the two reads;
    // another writer's did; and the head is the slot itself.
    val (passed, afterPassed) = close("not_stale", 3, untouched)
    val (leased, afterLeased) = close("lease", 3, untouched)
    val (landed, afterLanded) = close("not_stale", 2, vacancy(List("id-2"), None))
    val (taken, afterTaken) = close("lease", 1, vacancy(List("of-another-writer"), None))
    assertEquals((passed, leased, landed, taken), (Left("unit-too-long"), Left("lease-ended"), Right("result"), Left("lease-ended")))
    List(afterPassed, afterLeased, afterLanded, afterTaken).foreach { b =>
      ended(b)
      assertEquals(b.script.commits.size, 2, "the block and its repeat, and no void header")
    }
    // The writer has not moved its last known head past a slot it wrote nothing in: its next unit checks the headers that passed it.
    afterPassed.script.step { case Sent.Open => opened(3, Stamp0 + 7000) }.step { case Sent.Headers(_, _, _) => links(3L -> 0L) }
    assertEquals(afterPassed.unit(_.head), Right(3L))
    ended(afterPassed)
  }

  // Collection beside the close (the Chronicle design's 3.3, edge 3). A unit that stayed in doubt for longer than a
  // floor is behind the clock finds its slot empty where a pass removed the slot's header, and the slot's token comes
  // free once the server has dropped the emptied part: a void header sent then would land below the floor. The close
  // sends none: a void header is sent only on a read that shows its slot to follow the head, and here the head is
  // beyond the floor. The unit's own block may have been what the pass removed: the caller, who is still waiting by
  // the process's clock, is told `outcome-unknown` on the recorded floor, and not that the unit is absent.
  test("the close of a unit whose slot a collection pass has since collected sends no void header into it: the slot is empty, the head is beyond the floor, the caller is told outcome-unknown, and the writer's next unit checks its chain from the recorded floor") {
    val b = bench()
    begin(b, 0).step { case Sent.Commit(1, _, _) => lost }.step { case Sent.Commit(1, _, _) => refused("not_stale") }
      .step { case Sent.Slot(Slot1, _) => vacant }.step { case Sent.Open => opened(9, Stamp0 + 700000) }
      .step { case Sent.Vacancy(Slot1) => vacancy(Nil, Some(5L -> "2")) }
    assertEquals(b.unit(write), Left("outcome-unknown"))
    ended(b)
    assertEquals(b.script.commits.size, 2, "the block and its repeat, and no void header into the collected slot")
    // The log begins at the floor now, slot 5: the headers after the writer's last known head do not follow it.
    b.script.step { case Sent.Open => opened(9, Stamp0 + 700000) }.step { case Sent.Headers(_, _, _) => links(5L -> 4L, 6L -> 5L, 7L -> 6L, 8L -> 7L, 9L -> 8L) }
      .step { case Sent.Floor => floor(5) }.step { case Sent.Headers(_, _, _) => links(5L -> 4L, 6L -> 5L, 7L -> 6L, 8L -> 7L, 9L -> 8L) }
      .step { case Sent.Headers(_, _, _) => links(6L -> 5L, 7L -> 6L, 8L -> 7L, 9L -> 8L) }
    assertEquals(b.unit(_.head), Right(9L))
    ended(b)
  }

  // The first review's schedule of the combined slice (its advisory A2). A unit's block lands and its answer is lost;
  // the process is suspended for longer than the horizon less the unit's duration, by a pause its own clock does not
  // count, so that its caller is still waiting and was told nothing; another process commits and runs a pass whose
  // floor passes the slot. Back, the writer reads the slot empty. An empty slot says that nothing of the unit is
  // there only while no pass can have removed its header. So an empty slot is decided by a reading of it with the
  // recorded floor, in one statement and one reading of `control`: empty beside a floor above it, the outcome is not
  // known; empty beside none, or one at or below it, it was empty. (A floor read by a statement of its own, later,
  // said nothing of the moment at which the slot was read: the second review of that correction.) Where the empty
  // slot would be reported as the unit's absence that reading is the first and only read of the slot; before the
  // next slot it follows the read-back that found the slot empty.
  test("an empty slot is decided with the recorded floor of the same reading of `control`: in the close after the head moved, in the restart exit and after an acknowledged void header by the one read of the slot, before the next slot by a second: beside a floor above it or one of another layout the caller is told outcome-unknown, beside none or one at or below it the slot was empty, and what the slot holds decides") {
    type Ending = (Script, Reply, Boolean) => Script
    // The close: the repeat is refused, the slot is empty and the head has moved.
    def closed(constraint: String): Ending = (script, decided, _) => script.step { case Sent.Commit(1, _, _) => lost }.step { case Sent.Commit(1, _, _) => refused(constraint) }
      .step { case Sent.Slot(Slot1, _) => vacant }.step { case Sent.Open => opened(9, Stamp0 + 700000) }.step { case Sent.Vacancy(Slot1) => decided }
    // The restart exit: the server does not know the writer any more, and the slot is empty.
    val restarted: Ending = (script, decided, _) => script.step { case Sent.Commit(1, _, _) => lost }.step { case Sent.Commit(1, _, _) => refused("registered") }
      .step { case Sent.Register("id-3") => done }.step { case Sent.Vacancy(Slot1) => decided }
    // A void header that was acknowledged and is not in the slot.
    val voided: Ending = (script, decided, _) => script.step { case Sent.Commit(1, _, _) => lost }.step { case Sent.Commit(1, _, _) => refused("lease") }
      .step { case Sent.Slot(Slot1, _) => vacant }.step { case Sent.Open => opened(0, Stamp0 + 7000) }.step { case Sent.Commit(1, _, _) => done }
      .step { case Sent.Vacancy(Slot1) => decided }
    // The next slot: the block was acknowledged and its slot read empty. Only a slot that was empty is left for the
    // next one, where the block is refused here.
    val next: Ending = (script, decided, empty) => {
      val left = script.step { case Sent.Commit(1, _, _) => done }.step { case Sent.Slot(Slot1, _) => vacant }.step { case Sent.Vacancy(Slot1) => decided }
      if (empty) left.step { case Sent.Commit(2, _, _) => refused("not_stale") } else left
    }
    val endings = List[(String, Ending, String)](("the close", closed("not_stale"), "unit-too-long"), ("the close after a lease", closed("lease"), "lease-ended"),
      ("the restart exit", restarted, "store-unavailable"), ("a void header that is not there", voided, "lease-ended"), ("the next slot", next, "unit-too-long"))
    /** What each ending told its caller where the slot's reading with the floor is answered so, with every statement of its script sent. */
    def told(decided: Reply, empty: Boolean = false): List[(String, Either[String, String])] = endings.map { (name, ending, _) =>
      val b = bench()
      ending(begin(b, 0), decided, empty)
      val answer = b.unit(write)
      name -> (if (b.script.finished) answer else Left(s"$answer; ${b.script.problems}"))
    }
    def all(answer: Either[String, String]): List[(String, Either[String, String])] = endings.map((name, _, _) => name -> answer)
    val absent = endings.map((name, _, absent) => name -> Left(absent))
    // Empty beside a floor above the slot: a pass has removed the headers below slot 5, and slot 1 may have held the unit's.
    assertEquals(told(vacancy(Nil, Some(5L -> "2"))), all(Left("outcome-unknown")))
    // Empty beside no floor, or beside one that is the slot itself, whose header no pass removes: the slot was empty.
    // Whatever a pass records afterwards is not asked for: the scripts end here.
    assertEquals(told(untouched, empty = true), absent)
    assertEquals(told(vacancy(Nil, Some(1L -> "2")), empty = true), absent)
    // A floor row of another layout says nothing this engine can read of where the log begins, wherever it puts the
    // floor and however short it is; and one that is longer than this layout writes is not read at all.
    assertEquals(told(vacancy(Nil, Some(1L -> "3"))), all(Left("outcome-unknown")))
    assertEquals(told(vacancy(Nil, Some(0L -> ""))), all(Left("outcome-unknown")))
    assertEquals(told(beyond), all(Left("outcome-unknown")))
    // The slot holds a header at that reading: the unit's own is the unit committed, another's is the unit absent.
    assertEquals(told(vacancy(List("id-2"), Some(5L -> "2"))), all(Right("result")))
    assertEquals(told(vacancy(List("of-another-writer"), Some(5L -> "2"))), absent.map((name, answer) => name -> (if (name == "the next slot") Left("conflict-with-writer") else answer)))
    // The reading is a statement of the commit: one that is not answered is made again, after a pause.
    val retried = bench()
    begin(retried, 0).step { case Sent.Commit(1, _, _) => lost }.step { case Sent.Commit(1, _, _) => refused("not_stale") }
      .step { case Sent.Slot(Slot1, _) => vacant }.step { case Sent.Open => opened(9, Stamp0 + 700000) }
      .step { case Sent.Vacancy(Slot1) => lost }.step { case Sent.Vacancy(Slot1) => failed(503, 0) }.step { case Sent.Vacancy(Slot1) => vacancy(Nil, Some(5L -> "2")) }
    assertEquals(retried.unit(write), Left("outcome-unknown"))
    ended(retried)
    // After a floor row of another layout the writer refuses the store: its next unit sends nothing.
    val refusing = bench()
    closed("not_stale")(begin(refusing, 0), vacancy(Nil, Some(1L -> "3")), false)
    assertEquals((refusing.unit(write), refusing.unit(write), refusing.unit(_.head)), (Left("outcome-unknown"), Left("store-layout"), Left("store-layout")))
    ended(refusing)
  }

  // The second review of the stage floor's branch (`restart-vacancy-still-loses-definitive-absence`; the first
  // review's A1). Where an empty slot leads to the report that nothing of the unit exists, the slot was read by a
  // statement of its own and then once more with the floor: a floor that passed the slot between the two made a unit
  // unknown that was absent when the first of them ran. The reviewer's schedule: a restart has fenced the writer;
  // its read of the slot is answered empty while no floor is above the slot; the process is held up before its
  // next statement, by a pause its clock does not count; another writer takes the slot, the log goes on, a pass
  // records a floor above the slot and removes that header. So the read that decides is the one with the floor.
  test("where an empty slot leads to the report that nothing of the unit exists, the first read of the slot is the one with the recorded floor, and nothing is read after it: in the restart exit, in the close after the head moved and after an acknowledged void header, a floor that passes the slot right after that read, over a header another writer put there and a pass removed, leaves the unit absent as it was") {
    /** The store as the deciding read finds it, the slot empty and no floor above it, and as every read after that
      * one finds it: the slot empty beside a floor at slot 5. A second step stands for a read that must not come. */
    def decided(script: Script): Script = {
      var passed = false
      def read: PartialFunction[Sent, Reply] = {
        case Sent.Slot(Slot1, _) => passed = true; vacant
        case Sent.Vacancy(Slot1) => val reply = if (passed) vacancy(Nil, Some(5L -> "2")) else untouched; passed = true; reply
      }
      script.step(read).step(read)
    }
    val endings = List[(String, Script => Script, String)](
      ("the restart exit", _.step { case Sent.Commit(1, _, _) => lost }.step { case Sent.Commit(1, _, _) => refused("registered") }.step { case Sent.Register("id-3") => done }, "store-unavailable"),
      ("the close after the head moved", _.step { case Sent.Commit(1, _, _) => lost }.step { case Sent.Commit(1, _, _) => refused("not_stale") }
        .step { case Sent.Slot(Slot1, _) => vacant }.step { case Sent.Open => opened(9, Stamp0 + 700000) }, "unit-too-long"),
      ("a void header that was acknowledged", _.step { case Sent.Commit(1, _, _) => lost }.step { case Sent.Commit(1, _, _) => refused("lease") }
        .step { case Sent.Slot(Slot1, _) => vacant }.step { case Sent.Open => opened(0, Stamp0 + 7000) }.step { case Sent.Commit(1, _, _) => done }, "lease-ended"))
    val told = endings.map { (name, ending, _) =>
      val b = bench()
      val before = decided(ending(begin(b, 0)))
      val answer = b.unit(write)
      // What was read of the slot from the statement on that the ending decides by.
      (name, answer, b.script.sent.reverse.takeWhile(read => read.isInstanceOf[Sent.Slot] || read.isInstanceOf[Sent.Vacancy]).reverse)
    }
    assertEquals(told, endings.map((name, _, absent) => (name, Left(absent), List(Sent.Vacancy(Slot1)))))
  }

  // No caller, no floor: the floor can change nothing for a caller that was told at its deadline, and the writer is
  // not held for it. Where the read with the floor would be the first read of the slot, the slot is read by itself,
  // as before a floor existed; where it would be a second reading, nothing is read.
  test("a caller that was told at its deadline is told nothing more, and the floor is not read for it: the close reads the slot by itself where the deadline passed while its read of the head was answered, the slot that a read-back found empty is not read again where the deadline passes between that reading and the wait for the next statement, and so for a caller that was told long before") {
    def close(crossing: Bench => Unit): Bench = {
      val b = bench()
      b.script.step { case Sent.Register("id-1") => done }.step { case Sent.Open => opened(0, Stamp0) }.step { case Sent.Commit(1, _, _) => lost }
        .step { case Sent.Commit(1, _, _) => refused("not_stale") }.step { case Sent.Slot(Slot1, _) => vacant }.step { case Sent.Open => crossing(b); opened(9, Stamp0 + 700000) }
        .step { case Sent.Slot(Slot1, _) => vacant }
      assertEquals(b.unit(write), Left("outcome-unknown"))
      ended(b)
      b
    }
    // The deadline passes while the close's read of the head is answered: the caller is told where the wait for the
    // next statement is computed, and that statement is the slot's read by itself, without the floor.
    close(_.pace.advance(Limits.duration))
    // Before the next slot: the unit goes on to it as a unit without a caller did before, with no reading between.
    val next = bench()
    next.script.step { case Sent.Register("id-1") => done }.step { case Sent.Open => opened(0, Stamp0) }.step { case Sent.Commit(1, _, _) => done }
      .step { case Sent.Slot(Slot1, _) => next.pace.advance(Limits.duration); vacant }.step { case Sent.Commit(2, _, _) => refused("not_stale") }
    assertEquals(next.unit(write), Left("outcome-unknown"))
    ended(next)
    // And a caller that was told long before.
    val late = bench()
    late.script.step { case Sent.Register("id-1") => done }.step { case Sent.Open => opened(0, Stamp0) }.step { case Sent.Commit(1, _, _) => late.pace.advance(Limits.duration); lost }
      .step { case Sent.Commit(1, _, _) => refused("not_stale") }.step { case Sent.Slot(Slot1, _) => vacant }.step { case Sent.Open => opened(9, Stamp0 + 700000) }
      .step { case Sent.Slot(Slot1, _) => vacant }
    assertEquals(late.unit(write), Left("outcome-unknown"))
    ended(late)
  }

  // The second review of the combined tree (`combined-close-read-can-start-after-caller-deadline`). The wait of a
  // commit's statement was taken from two readings of the clock: one that found the caller's deadline not passed,
  // and one for what is left until it. A thread held up between the two, across the deadline, left the caller
  // untold and the remainder negative, which became a wait of a millisecond: the read with the floor was sent
  // after the deadline by the engine's own reading, and a quick answer to it told the caller something else than
  // the deadline's `outcome-unknown`. One reading decides both now.
  test("the caller's deadline and the wait of a commit's statement are of one reading of the clock: a thread that is held up across the deadline right after that reading sends the read with the floor with the wait the reading left, never with the millisecond of a remainder that had run out, before the next slot and in the close") {
    /** The wait the read with the floor was sent with, where the reading before it was 10 ms short of the deadline and the thread was then held up for 20 ms. */
    def waited(script: Bench => Script): (Either[String, String], FiniteDuration) = {
      val b = bench()
      script(b)
      val told = b.unit(write)
      ended(b)
      told -> b.script.requests.zip(b.script.sent).collectFirst { case (request, Sent.Vacancy(_)) => request.within }.getOrElse(fail("no read with the floor was sent"))
    }
    def held(b: Bench): Unit = { b.pace.advance(Limits.duration - 10.millis - b.pace.nanos().nanos); b.pace.stallAfterNextReading(20.millis) }
    // The read-back of an acknowledged block finds the slot empty; the next reading of the clock is the one for the read with the floor.
    val next = waited(b => begin(b, 0).step { case Sent.Commit(1, _, _) => done }.step { case Sent.Slot(Slot1, _) => held(b); vacant }
      .step { case Sent.Vacancy(Slot1) => untouched }.step { case Sent.Commit(2, _, _) => refused("not_stale") })
    // The close finds the head moved; the next reading of the clock is the one for the read that decides the slot.
    val closed = waited(b => begin(b, 0).step { case Sent.Commit(1, _, _) => lost }.step { case Sent.Commit(1, _, _) => refused("not_stale") }
      .step { case Sent.Slot(Slot1, _) => vacant }.step { case Sent.Open => held(b); opened(9, Stamp0 + 700000) }.step { case Sent.Vacancy(Slot1) => untouched })
    // By the reading the deadline had not passed: the read is the caller's, awaited for the ten milliseconds that were
    // left, and what it shows is told (the slot empty beside no floor: the next slot, at whose pause the caller is told
    // its deadline; and the close's unit absent).
    assertEquals((next, closed), ((Left("outcome-unknown"), 10.millis), (Left("unit-too-long"), 10.millis)))
  }

  test("every round of the close reads the head anew: a void header is sent while the slot follows the head, and none in a later round after the head has moved") {
    val b = bench()
    begin(b, 0).step { case Sent.Commit(1, _, _) => lost }.step { case Sent.Commit(1, _, _) => refused("lease") }
      .step { case Sent.Slot(Slot1, _) => vacant }.step { case Sent.Open => opened(0, Stamp0 + 7000) }.step { case Sent.Commit(1, _, _) => lost }
      .step { case Sent.Slot(Slot1, _) => vacant }.step { case Sent.Open => opened(2, Stamp0 + 9000) }
      .step { case Sent.Vacancy(Slot1) => untouched }
    assertEquals(b.unit(write), Left("lease-ended"))
    ended(b)
    val List(_, _, void) = b.script.commits
    assertEquals((b.script.commits.size, field(void, "void"), field(void, "issued_at")), (3, Json.fromInt(1), Json.fromString("1700000007.000")),
      "one void header, with the stamp of the round that read the head the unit had read")
  }

  test("a head below the one the unit read, met in the close, is the engine's fault: the caller is told outcome-unknown and nothing follows") {
    val b = bench()
    begin(b, 2).step { case Sent.Headers(_, _, _) => links(1L -> 0L, 2L -> 1L) }
      .step { case Sent.Commit(3, _, _) => lost }.step { case Sent.Commit(3, _, _) => refused("not_stale") }
      .step { case Sent.Slot(_, _) => vacant }.step { case Sent.Open => opened(1, Stamp0 + 70000) }
    assertEquals((b.unit(write), b.unit(write)), (Left("outcome-unknown"), Left("store-fault")))
    ended(b)
    assertEquals(b.script.commits.size, 2, "no void header")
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
      .step { case Sent.Slot(Slot1, _) => vacant }.step { case Sent.Open => rows("""{"head":0,"stamp":""") }
      .step { case Sent.Slot(Slot1, _) => vacant }.step { case Sent.Open => rows(s"""{"stamp":$Stamp0}""") }
      .step { case Sent.Slot(Slot1, _) => vacant }.step { case Sent.Open => opened(0, Stamp0) }
      .step { case Sent.Commit(1, _, _) => foreign }.step { case Sent.Slot(Slot1, _) => holder("id-2/void") }
    assertEquals(closing.unit(write), Left("lease-ended"))
    ended(closing)
    val restarted = bench()
    begin(restarted, 0).step { case Sent.Commit(1, _, _) => lost }.step { case Sent.Commit(1, _, _) => refused("registered") }
      .step { case Sent.Register("id-3") => foreign }.step { case Sent.Register("id-4") => done }
      .step { case Sent.Vacancy(Slot1) => rows("""{"holders":[""") }.step { case Sent.Vacancy(Slot1) => vacancy(List("id-2"), None) }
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

  // The independent review's finding 8: beside writers that move the head by more than a page between two readings of
  // it, the opening of a unit did not end, and closing the engine waited for it without a bound.
  test("a closing engine ends the opening of a unit between two statements of its scan: no further page and no further reading of the head, and the unit, whose work has not run, is answered runtime-closed") {
    def closed(answer: java.util.concurrent.CompletableFuture[String]): String =
      intercept[java.util.concurrent.ExecutionException](answer.get()).getCause match { case failure: ponygirls.runtime.RuntimeFailure => failure.code; case other => throw other }
    var ran = false
    // Between two pages of the chain check.
    val paging = new Bench(Limits.copy(chainPage = 2))
    paging.script.step { case Sent.Register("id-1") => done }.step { case Sent.Open => opened(5, Stamp0) }
      .step { case Sent.Headers("", _, _) => paging.stopping = true; links(1L -> 0L, 2L -> 1L) }
    assertEquals((closed(paging.started { unit => ran = true; write(unit) }), ran), ("runtime-closed", false))
    ended(paging)
    // Between the check of a head that was more than a page ahead and the next reading of the head.
    val following = new Bench(Limits.copy(chainPage = 2))
    following.script.step { case Sent.Register("id-1") => done }.step { case Sent.Open => opened(3, Stamp0) }
      .step { case Sent.Headers("", _, _) => links(1L -> 0L, 2L -> 1L) }.step { case Sent.Headers("00000000000000000002", _, _) => following.stopping = true; links(3L -> 2L) }
    assertEquals((closed(following.started { unit => ran = true; write(unit) }), ran), ("runtime-closed", false))
    ended(following)
    // A unit whose opening is its reading of the head and one page is not ended by a close: it runs to its end.
    val plain = new Bench(Limits.copy(chainPage = 2))
    plain.script.step { case Sent.Register("id-1") => plain.stopping = true; done }.step { case Sent.Open => opened(1, Stamp0) }
      .step { case Sent.Headers("", _, _) => links(1L -> 0L) }.step { case Sent.Commit(2, _, _) => done }.step { case Sent.Slot(_, _) => holder("id-2") }
    assertEquals(plain.unit(write), Right("result"))
    ended(plain)
  }

  test("the restart exit keeps the caller's deadline: its registration is awaited no longer than the unit's deadline, the caller is told outcome-unknown then and not before, and the registration is made again") {
    val b = bench()
    var told = Option.empty[Boolean]
    val answer = new java.util.concurrent.CompletableFuture[String]
    begin(b, 0).step { case Sent.Commit(1, _, _) => b.pace.advance(50.seconds); lost }.step { case Sent.Commit(1, _, _) => refused("registered") }
      // The registration is not answered: the wire gives it up after the wait it was sent with.
      .step { case Sent.Register("id-3") => b.pace.advance(b.script.requests.last.within); told = Some(answer.isDone); lost }
      .step { case Sent.Register("id-4") => done }.step { case Sent.Slot(Slot1, _) => holder("id-2") }
    b.writer.run(write, answer)
    ended(b)
    val waits = b.script.requests.filter(request => Sent.of(request).isInstanceOf[Sent.Register]).map(_.within)
    // 50 s and one pause into a unit of 60 s: the exit's first registration has what is left of them, the next a statement's own wait.
    assertEquals(waits, List(25.seconds, Limits.duration - 50.seconds - Limits.repeatPause, 25.seconds))
    assertEquals((told, outcome(answer)), (Some(false), Left("outcome-unknown")))
  }

  // Round 2 of the review of finding 8: the wait for a statement kept the deadline, the pause after it did not.
  test("a pause does not carry the caller past the unit's deadline: after a registration of the restart exit that failed just before it, and between two attempts, the caller is told at the deadline, neither earlier nor with the next statement, and the pause is whole") {
    val slow = Limits.copy(repeatPause = 20.seconds)
    def told(b: Bench, answer: java.util.concurrent.CompletableFuture[String]): () => Option[FiniteDuration] = {
      var at = Option.empty[FiniteDuration]
      answer.whenComplete((_, _) => at = Some(b.pace.nanos().nanos))
      () => at
    }
    // The restart exit: a repeat is refused `registered` at 30 s; the fresh registration is answered with an error at 55 s.
    val exit = new Bench(slow)
    val first = new java.util.concurrent.CompletableFuture[String]
    val firstTold = told(exit, first)
    var registered = List.empty[FiniteDuration]
    begin(exit, 0).step { case Sent.Commit(1, _, _) => exit.pace.advance(10.seconds); lost }.step { case Sent.Commit(1, _, _) => refused("registered") }
      .step { case Sent.Register("id-3") => registered ::= exit.pace.nanos().nanos; exit.pace.advance(25.seconds); failed(500, 202) }
      .step { case Sent.Register("id-4") => registered ::= exit.pace.nanos().nanos; done }.step { case Sent.Slot(Slot1, _) => holder("id-2") }
    exit.writer.run(write, first)
    ended(exit)
    assertEquals((firstTold(), outcome(first)), (Some(slow.duration), Left("outcome-unknown")), "not at 55 s, where the registration failed, and not at 75 s, with the next one")
    assertEquals(registered.reverse, List(30.seconds, 75.seconds), "the two registrations are a whole pause apart")
    // Two attempts: the second is lost at 50 s.
    val attempts = new Bench(slow)
    val second = new java.util.concurrent.CompletableFuture[String]
    val secondTold = told(attempts, second)
    var third = Option.empty[FiniteDuration]
    begin(attempts, 0).step { case Sent.Commit(1, _, _) => attempts.pace.advance(25.seconds); lost }.step { case Sent.Commit(1, _, _) => attempts.pace.advance(5.seconds); lost }
      .step { case Sent.Commit(1, _, _) => third = Some(attempts.pace.nanos().nanos); done }.step { case Sent.Slot(Slot1, _) => holder("id-2") }
    attempts.writer.run(write, second)
    ended(attempts)
    assertEquals((secondTold(), third, outcome(second)), (Some(slow.duration), Some(70.seconds), Left("outcome-unknown")))
  }

  // A close that begins while the writer sleeps between two attempts (the second reviewer's finding on X6: the
  // flag was asked before the pause and not after it, so the close was held for the rest of the pause, a minute at
  // the longest, and one more attempt was sent after the close had begun).
  test("a close that begins inside the pause between two attempts ends the pause within a slice of it and no attempt follows: the caller is told outcome-unknown") {
    val slow = Limits.copy(repeatPause = 60.seconds)
    val b = new Bench(slow)
    var began = Option.empty[FiniteDuration]
    begin(b, 0).step { case Sent.Commit(1, _, _) => b.pace.duringNextPause(() => { b.stopping = true; began = Some(b.pace.nanos().nanos) }); lost }
    assertEquals(b.unit(write), Left("outcome-unknown"))
    assertEquals(b.script.commits.size, 1, "an attempt was sent after the close began")
    ended(b)
    assert(began.exists(at => b.pace.nanos().nanos - at <= 100.millis), s"the close began at $began and the writer slept until ${b.pace.nanos().nanos}")
  }

  // The pause is cut at the unit's deadline by two readings of the clock: whether the deadline has passed, and how
  // long until it. A writer thread that is held up between the two, across the deadline, got a negative time to sleep:
  // the system's sleep throws, which after a block was sent is the engine's fault, with nothing wrong in the store.
  test("a writer held up across the unit's deadline between the two readings that cut a pause sleeps no negative time: the caller is told outcome-unknown, no fault is raised, and the repeat follows a whole pause later") {
    val slow = Limits.copy(repeatPause = 20.seconds)
    val b = new Bench(slow)
    val answer = new java.util.concurrent.CompletableFuture[String]
    var told = Option.empty[FiniteDuration]
    answer.whenComplete((_, _) => told = Some(b.pace.nanos().nanos))
    var repeated = Option.empty[FiniteDuration]
    // The attempt is lost 5 ms before the deadline; the thread is then held up for 10 ms right after its next reading of the clock.
    begin(b, 0).step { case Sent.Commit(1, _, _) => b.pace.advance(slow.duration - 5.millis); b.pace.stallAfterNextReading(10.millis); lost }
      .step { case Sent.Commit(1, _, _) => repeated = Some(b.pace.nanos().nanos); done }.step { case Sent.Slot(Slot1, _) => holder("id-2") }
    b.writer.run(write, answer)
    assertEquals((outcome(answer), told, repeated), (Left("outcome-unknown"), Some(slow.duration + 5.millis), Some(slow.duration + 5.millis + slow.repeatPause)))
    ended(b)
    // No fault: the writer's next unit runs.
    b.script.step { case Sent.Open => opened(1, Stamp0) }
    assertEquals(b.unit(_.head), Right(1L))
    ended(b)
  }

  test("a store that acknowledges every block and shows every slot empty: each next slot is taken after a pause, the caller is told outcome-unknown at the unit's deadline, and a closing engine ends the unit") {
    val b = bench()
    begin(b, 0)
    val answer = new java.util.concurrent.CompletableFuture[String]
    var taken = Vector.empty[(Long, Long)]
    var unpaced: Option[Long] = None
    var answeredAt: Option[Long] = None
    var (again, untold) = (0, true)
    // The store answers so until the engine closes, a second after the unit's deadline.
    val closingAt = (Limits.duration + 1.second).toNanos
    lazy val attempt: PartialFunction[Sent, Reply] = { case Sent.Commit(slot, _, _) =>
      if (taken.lastOption.exists(_._2 == b.pace.nanos())) { unpaced = Some(slot); throw new AssertionError(s"slot $slot was taken without a pause") }
      taken :+= (slot, b.pace.nanos())
      if (answer.isDone && answeredAt.isEmpty) answeredAt = Some(b.pace.nanos())
      if (b.pace.nanos() >= closingAt) b.stopping = true
      b.script.step { case Sent.Slot(_, _) => if (!b.stopping) b.script.step(next); vacant }
      done
    }
    // While the caller waits, a slot that was read empty is read again with the floor before the next one is taken.
    lazy val next: PartialFunction[Sent, Reply] = attempt.orElse { case Sent.Vacancy(_) =>
      if (answer.isDone) untold = false
      again += 1
      b.script.step(attempt)
      untouched
    }
    b.script.step(attempt)
    b.writer.run(write, answer)
    assertEquals(unpaced, None, "a next slot was taken without a pause")
    ended(b)
    assertEquals(outcome(answer), Left("outcome-unknown"))
    assertEquals(answeredAt, Some(Limits.duration.toNanos), "told at the first block after the deadline, not earlier")
    assertEquals((again, untold), ((Limits.duration / Limits.repeatPause).toInt, true), "a slot is read again while the caller waits, and never afterwards")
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
      .step { case Sent.Floor => noFloor }
    assertEquals((b.unit(write), b.unit(write)), (Left("store-fault"), Left("store-fault")))
    ended(b)
  }

  test("a broken chain is the engine's fault: the unit fails store-fault and so does every later unit, without a statement") {
    // A header that does not follow the one before it, and a chain that ends before the head, are the fault only once
    // the store is seen to have no floor that explains them: the writer reads the recorded floor first.
    def broken(head: Long, headers: Reply, asked: Boolean = true): Bench = {
      val b = bench()
      b.script.step { case Sent.Register("id-1") => done }.step { case Sent.Open => opened(head, Stamp0) }.step { case _: Sent.Headers => headers }
      if (asked) b.script.step { case Sent.Floor => noFloor }
      assertEquals(b.unit(write), Left("store-fault"))
      assertEquals(b.unit(write), Left("store-fault"))
      intercept[ClickHouseFailure](b.reader.run(_.head))
      ended(b)
      b
    }
    broken(3, links(1L -> 0L, 2L -> 1L, 3L -> 1L), asked = true) // two headers name the same prev
    broken(3, links(1L -> 0L, 3L -> 2L), asked = true) // a header was removed from the middle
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
  // The independent review's finding 9: a read that the unit's own writes answer sends no statement, so the server's
  // check of the snapshot's deadline did not reach it.
  test("a unit that outlived its duration reads nothing more, whichever side would answer: a key it wrote itself and several keys it wrote fail unit-too-long as a read of the store does, and the unit with them") {
    def late(read: WriteView => Any): (Either[String, String], Either[String, String], Bench) = {
      val b = bench()
      var seen: Either[String, String] = Right("not read")
      begin(b, 0)
      val ended = b.unit { unit =>
        unit.put(row("item", "own", "the unit's own row"))
        unit.delete("item", "gone")
        b.pace.advance(Limits.duration)
        seen = scala.util.Try(read(unit)).toEither.map(_.toString).left.map(error => Engines.storeCode(error).getOrElse(throw error))
        "the work went on"
      }
      (seen, ended, b)
    }
    val (key, afterKey, first) = late(_.get("item", "own"))
    val (deleted, afterDeleted, second) = late(_.get("item", "gone"))
    val (several, afterSeveral, third) = late(_.getAll(List("item" -> "own", "item" -> "gone"), Nil))
    val (none, afterNone, fourth) = late(_.getAll(Nil, Nil))
    assertEquals((key, deleted, several, none), (Left("unit-too-long"), Left("unit-too-long"), Left("unit-too-long"), Left("unit-too-long")),
      "a read answered by the unit's own writes was answered after the unit's deadline")
    assertEquals((afterKey, afterDeleted, afterSeveral, afterNone), (Left("unit-too-long"), Left("unit-too-long"), Left("unit-too-long"), Left("unit-too-long")))
    List(first, second, third, fourth).foreach { b => ended(b); assertEquals(b.script.sent.size, 2, "the registration and the opening read, and no statement for the read") }
    // Just before the deadline the unit's own writes answer, and the unit commits.
    val b = bench()
    begin(b, 0).step { case Sent.Commit(1, _, _) => done }.step { case Sent.Slot(Slot1, _) => holder("id-2") }
    assertEquals(b.unit { unit =>
      unit.put(row("item", "own", "the unit's own row"))
      b.pace.advance(Limits.duration - 1.nano)
      (unit.get("item", "own").map(_.body), unit.getAll(List("item" -> "own"), Nil).rows.map(_.map(_.body)))
    }, Right((Some("the unit's own row"), Vector(Some("the unit's own row")))))
    ended(b)
    // A unit that only reads: a call that asks nothing is held to the deadline as every read is.
    val r = bench()
    r.script.step { case Sent.Open => opened(0, Stamp0) }
    assertEquals(scala.util.Try(r.reader.run { unit => r.pace.advance(Limits.duration); unit.getAll(Nil, Nil) }).toEither.left.map(Engines.storeCode), Left(Some("unit-too-long")))
    ended(r)
  }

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
      .step { case Sent.Floor => noFloor }
    val own = List(thrown(lease)(write), thrown(restarted)(write), thrown(unreachable)(write), thrown(faulted)(write))
    assertEquals(own, List(ClickHouseFailure.Kind.LeaseEnded, ClickHouseFailure.Kind.Unavailable, ClickHouseFailure.Kind.Unavailable, ClickHouseFailure.Kind.Fault).map(ClickHouseFailure(_)))
    assertEquals((own.map(StorageFailure.classOf).distinct, own.map(_.getMessage)), (List(None), List("lease-ended", "store-unavailable", "store-unavailable", "store-fault")))
    List(closing, broken, taken, late, stale, expired, large, lease, restarted, unreachable, faulted).foreach(ended)
  }

  // The duration was held to whole seconds through its milliseconds, which leave out what is below one: a unit of
  // 1 000 500 microseconds was taken, and its table was made and verified with a bound of 1 s (entry 1 of the code
  // list of slice X9-7's follow-up).
  test("a unit's duration is a whole number of seconds: one with a part below a millisecond is refused as one with half a second is") {
    List(1000500.micros, 1000000001.nanos, 60.seconds + 1.nano, 1500.millis, 999999999.nanos).foreach { duration =>
      intercept[IllegalArgumentException](UnitLimits.production.copy(duration = duration).validate())
    }
    List(1.second, 1000000.micros, 60.seconds, 159.seconds).foreach(duration => UnitLimits.production.copy(duration = duration).validate())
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
    begin(b, 0).step { case Sent.Other(_) => done }.step { case Sent.Other(_) => done }.step { case Sent.Point("engine.floor", "floor") => empty }
      .step { case Sent.Commit(1, _, _) => done }.step { case Sent.Slot(Slot1, _) => holder("id-4") }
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
        "(SELECT throwIf(now64(3) > fromUnixTimestamp64Milli({deadline:Int64}), {snapshot_expired:String})) = 0 AND " +
        "(SELECT throwIf(max(n1) > {head:UInt64}, {snapshot_collected:String}) FROM control WHERE kind = 'engine.floor' AND key = 'floor') = 0 GROUP BY kind, key) WHERE newest.1 = 0)))) FORMAT JSONEachRow")
    // The statement's own settings and parameters, after those of every statement: its rows and the floor from one set of parts, and one
    // thread, as a point read; a key asked twice travels once.
    assertEquals(request.query.drop(5 + ClickHouseClient.OverflowModes.size + ClickHouseClient.AsWritten.size), List("enable_shared_storage_snapshot_in_query" -> "1", "apply_mutations_on_fly" -> "0", "max_threads" -> "1",
      "param_k0" -> "item", "param_k1" -> "other", "param_v0" -> "p/b", "param_v1" -> "x", "param_v2" -> "none",
      "param_rk0" -> "item", "param_rp0" -> "p/", "param_rl0" -> "2", "param_rk1" -> "other", "param_rp1" -> "", "param_rb1" -> "y\\t", "param_rl1" -> "5",
      "param_most" -> Most.toString, "param_head" -> "7", "param_deadline" -> (Stamp0 + 60000).toString,
      // The messages of the engine's two checks, as this sending has them: the bench's first with a check.
      "param_snapshot_expired" -> "snapshot-expired mark-1", "param_snapshot_collected" -> "snapshot-collected mark-1"))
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

  test("the two bounds of a call of several reads are held against the fields the server takes of one request: the largest call, every key of a kind of its own and every range beyond a key, is a request of 810 fields, counted on the request itself") {
    val b = bench()
    b.script.step { case Sent.Open => opened(7, Stamp0) }.step { case Sent.Other(_) => rows(frame(Nil)) }
    b.reader.run(_.getAll((1 to 256).map(index => s"kind$index" -> "key"), (1 to 64).map(index => KeyRange("item", s"p$index/", Some(s"p$index/a"), 1, reverse = index % 2 == 0))))
    ended(b)
    assertEquals((b.script.requests.last.query.size, ReadLimits.LargestCallFields, RequestLimits.server.fields), (812, 812, 1000))
  }

  test("a statement's own time bound travels as its max_execution_time, once, and only its end at that bound is the unit's unit-too-long; a table of several prefixes is one term for each") {
    val counted = SnapshotQuery("SELECT count() AS n FROM items", List(SnapshotTable.under("items", "item", List("p/", "q/")), SnapshotTable("heads", "head", "h/")), Nil)
    def read(query: SnapshotQuery, reply: Reply, floor: Boolean = true): (Bench, Either[String, Vector[Long]]) = {
      val b = bench()
      b.script.step { case Sent.Open => opened(3, Stamp0) }.step { case Sent.Other(_) => reply }
      // The floor's statement follows the statement that the server answered, by rows or by an error of the
      // statement's own; none follows the unit's end, a statement that the server ended at the bound it was given.
      if (floor) b.script.step { case Sent.Kept("3") => kept }
      b -> (try Right(b.reader.run(_.select(query.copy(text = query.text + " WHERE key NOT IN (SELECT key FROM heads)"))(_.whole("n")))) catch { case scala.util.control.NonFatal(error) => Left(Engines.storeCode(error).get) })
    }
    lazy val answer = rows("""{"n":"2"}""")
    val (plain, answered) = read(counted, answer)
    val (bounded, timedOut) = read(counted.copy(within = Some(1500.millis)), failed(408, Statements.TimedOut), floor = false)
    assertEquals((answered, timedOut), (Right(Vector(2L)), Left("unit-too-long")))
    // Without a bound of its own the statement has the engine's, and its end there is the store's failure, as before; so is any other failure of a bounded one.
    assertEquals((read(counted, failed(408, Statements.TimedOut))._2, read(counted.copy(within = Some(1.second)), failed(500, 241))._2), (Left("store-unavailable"), Left("store-unavailable")))
    def settings(bench: Bench): List[(String, String)] = bench.script.requests(1).query.filter((name, _) => name == "max_execution_time" || name == "readonly" || name.startsWith("param_"))
    assertEquals(settings(plain), List("max_execution_time" -> "20", "readonly" -> "2", "param_snapshot_kind_0" -> "item", "param_snapshot_prefix_0" -> "p/", "param_snapshot_prefix_0_1" -> "q/",
      "param_snapshot_kind_1" -> "head", "param_snapshot_prefix_1" -> "h/", "param_snapshot_head" -> "3", "param_snapshot_deadline" -> (Stamp0 + 60000).toString,
      // The message of the deadline's check in the declared tables, the one check of the engine's that this statement carries.
      "param_snapshot_expired" -> "snapshot-expired mark-1"))
    assertEquals(settings(bounded).take(2), List("readonly" -> "2", "max_execution_time" -> "1.500"))
    val text = new String(plain.script.requests(1).body, java.nio.charset.StandardCharsets.UTF_8)
    assert(text.contains("WHERE kind = {snapshot_kind_0:String} AND (startsWith(key, {snapshot_prefix_0:String}) OR startsWith(key, {snapshot_prefix_0_1:String})) AND seq <= {snapshot_head:UInt64}"), text)
    assert(text.contains("WHERE kind = {snapshot_kind_1:String} AND startsWith(key, {snapshot_prefix_1:String}) AND seq <= {snapshot_head:UInt64}"), text)
  }

  // The second review of slice X8, its third round (`query-error-from-collected-view-skips-floor-check`): a statement
  // can fail because of what a pass removed below the floor, and the unit is then one that a floor has passed.
  test("a staged read and an adapter's statement that the server answers with an error are followed by the floor's statement: below the floor the unit is unit-too-long; at or above it, and where the floor's statement has no answer, the read fails as it did, with the server's code; a statement refused by the deadline or the floor, or ended at its own bound, is followed by none") {
    val counted = SnapshotQuery("SELECT intDiv(1, count()) AS n FROM items", List(SnapshotTable("items", "item", "")), Nil)
    val chunks = StagedTable("chunks", List(StagedColumn.Text("body")))
    val divided = failed(500, 153)
    val dropped: Reply = _ => throw WireLost(WireLost.Reason.Connection)
    /** What a unit at head 3 is told whose read is answered `first`, and the floor's statement after it `floor`, where one is expected. */
    def read(first: Reply, floor: Option[Reply], work: ReadView => Any = _.select(counted)(_.whole("n")), bound: Option[FiniteDuration] = None): (Either[Throwable, Any], Bench) = {
      val b = bench()
      b.script.step { case Sent.Open => opened(3, Stamp0) }.step { case Sent.Other(_) => first }
      floor.foreach(reply => b.script.step { case Sent.Kept("3") => reply })
      val told = try Right(b.reader.run(bound.fold(work)(within => _.select(counted.copy(within = Some(within)))(_.whole("n"))))) catch { case scala.util.control.NonFatal(error) => Left(error) }
      ended(b)
      told -> b
    }
    def code(told: Either[Throwable, Any]): Either[String, Any] = told.left.map(error => Engines.storeCode(error).getOrElse(throw error))
    // The floor has passed the unit's head: the unit is too old to go on, whatever its statement failed with.
    assertEquals(code(read(divided, Some(failed(500, Statements.Expired)))._1), Left("unit-too-long"))
    assertEquals(code(read(divided, Some(failed(500, Statements.Expired)), _.staged(chunks, "ns", "source", "stage", 0L, 10))._1), Left("unit-too-long"))
    // The head is kept: the statement's own error, with the server's code.
    val unavailable = Left(ClickHouseFailure(ClickHouseFailure.Kind.Unavailable, Some(153)))
    assertEquals(read(divided, Some(kept))._1, unavailable)
    // The floor's statement has no answer, or one that is not the server's: nothing is known of the floor, and the read fails as it did.
    assertEquals(List[Reply](dropped, failed(503, 0), empty, unsent).map(floor => read(divided, Some(floor))._1), List.fill(4)(unavailable))
    // An error without a code, and the engine's bound on a statement without one of its own: the floor is asked as well.
    assertEquals((code(read(failed(503, 0), Some(failed(500, Statements.Expired)))._1), read(failed(408, Statements.TimedOut), Some(kept))._1),
      (Left("unit-too-long"), Left(ClickHouseFailure(ClickHouseFailure.Kind.Unavailable, Some(Statements.TimedOut)))))
    // Already the unit's end: the snapshot's deadline or the floor in the statement itself, and a statement ended at the bound it was given. Nothing follows.
    assertEquals((code(read(failed(500, Statements.Expired), None)._1), code(read(failed(408, Statements.TimedOut), None, bound = Some(1.second))._1)), (Left("unit-too-long"), Left("unit-too-long")))
    // No answer at all says nothing of the server: nothing follows, as before.
    assertEquals(code(read(dropped, None)._1), Left("store-unavailable"))
  }

  // The second review of the combined tree (`adapter-throwif-is-not-a-snapshot-refusal`).
  test("an adapter's statement that throws of its own, by the code of the engine's refusal, is not the snapshot's refusal: the floor's statement follows it as it follows any error of the statement's own, and the read fails store-unavailable with the server's code, or unit-too-long where the floor has passed the unit's head") {
    val counted = SnapshotQuery("SELECT throwIf(count() = 0, 'missing document') AS n FROM items", List(SnapshotTable("items", "item", "")), Nil)
    def read(first: Reply, floor: Option[Reply]): Either[Throwable, Any] = {
      val b = bench()
      b.script.step { case Sent.Open => opened(3, Stamp0) }.step { case Sent.Other(_) => first }
      floor.foreach(reply => b.script.step { case Sent.Kept("3") => reply })
      val told = try Right(b.reader.run(_.select(counted)(_.whole("n")))) catch { case scala.util.control.NonFatal(error) => Left(error) }
      ended(b)
      told
    }
    def code(told: Either[Throwable, Any]): Either[String, Any] = told.left.map(error => Engines.storeCode(error).getOrElse(throw error))
    assertEquals(read(thrown("missing document"), Some(kept)), Left(ClickHouseFailure(ClickHouseFailure.Kind.Unavailable, Some(395))))
    assertEquals(code(read(thrown("missing document"), Some(failed(500, Statements.Expired)))), Left("unit-too-long"))
    // The engine's own refusal of the same statement, by the deadline in its declared table: the unit's end, and nothing follows.
    assertEquals(code(read(failed(500, Statements.Expired), None)), Left("unit-too-long"))
  }

  // The reviews of the combined tree's second candidate (`adapter-error-can-still-masquerade-as-snapshot-refusal`).
  // The engine's refusal was told by the words of its check in the text of the error, and an adapter's own message
  // can be those words, begin with them or hold them: such a statement ended its unit `unit-too-long` at a live
  // head, and the floor was not asked.
  test("an adapter's own error whose message is, begins with or holds the words of the engine's refusal, or the mark of another sending or of a check the statement does not carry, is that statement's error: the floor's statement follows it, and the read fails store-unavailable with the server's code at a live head and unit-too-long below a floor") {
    val counted = SnapshotQuery("SELECT throwIf(count() = 0, 'snapshot-collected') AS n FROM items", List(SnapshotTable("items", "item", "")), Nil)
    /** A reading unit at head 3: its statement is answered `first`, and the floor's statement after it `floor`. What the unit is told, and what of the script was left. */
    def read(first: Reply, floor: Reply): (Either[Throwable, Any], String) = {
      val b = bench()
      b.script.step { case Sent.Open => opened(3, Stamp0) }.step { case Sent.Other(_) => first }.step { case Sent.Kept("3") => floor }
      val told = try Right(b.reader.run(_.select(counted)(_.whole("n")))) catch { case scala.util.control.NonFatal(error) => Left(error) }
      (told, b.script.problems)
    }
    def code(told: (Either[Throwable, Any], String)): (Either[String, Any], String) = (told._1.left.map(error => Engines.storeCode(error).getOrElse(throw error)), told._2)
    // The opening read carries no check and has no mark. The adapter's statement is the bench's first sending with
    // one, the deadline's in its declared table: its message is `snapshot-expired mark-1`, and the floor's
    // statement after it has `snapshot-collected mark-2`. An adapter's message is none of these: the words alone,
    // the words first, the words further in, the mark of another sending, this sending's mark under the word of the
    // check that the statement does not carry, and a longer message that begins with this sending's.
    val messages = List("snapshot-collected", "snapshot-expired", "snapshot-collected: missing document", "no document: DB::Exception: snapshot-collected",
      "snapshot-expired mark-2", "snapshot-collected mark-1", "snapshot-expired mark-10", "missing: DB::Exception: snapshot-expired mark-1",
      // This sending's message and more: after a colon, after a space (the second review of X9-2's first candidate).
      "snapshot-expired mark-1: missing document", "snapshot-expired mark-1 missing document")
    messages.foreach { message =>
      assertEquals(read(thrown(message), kept), (Left(ClickHouseFailure(ClickHouseFailure.Kind.Unavailable, Some(395))), ""), message)
      assertEquals(code(read(thrown(message), failed(500, Statements.Expired))), (Left("unit-too-long"), ""), message)
    }
    // And the engine's own check in that statement, with the message of its sending: the unit's end, and the floor is not asked.
    val b = bench()
    b.script.step { case Sent.Open => opened(3, Stamp0) }.step { case Sent.Other(_) => thrown("snapshot-expired mark-1") }
    assertEquals(coded(b.reader.run(_.select(counted)(_.whole("n")))), Left("unit-too-long"))
    ended(b)
    assertEquals(b.script.requests(1).query.filter(_._1.startsWith("param_snapshot_e")), List("param_snapshot_expired" -> "snapshot-expired mark-1"))
  }

  // The second review of slice X8, its third round (`unmatched-query-id-can-refuse-live-snapshot`): the answer of an
  // earlier, expired read that an intermediary returns to a read at a live head must not end that read's unit.
  test("a refusal of a snapshot that does not name the statement's query id ends no unit: a read of a key, a page of the chain, an adapter's statement and the floor's statement after it, answered code 395 under another statement's id or under none, fail store-unavailable; under the statement's own id each is unit-too-long") {
    val counted = SnapshotQuery("SELECT count() AS n FROM items", List(SnapshotTable("items", "item", "")), Nil)
    val expired = failed(500, Statements.Expired)
    def coded[A](read: => A): Either[String, A] = try Right(read) catch { case scala.util.control.NonFatal(error) => Left(Engines.storeCode(error).getOrElse(throw error)) }
    /** A reading unit at head 3 whose statements are answered by `steps`. */
    def reading[A](steps: Script => Script)(work: ReadView => A): Either[String, A] = {
      val b = bench()
      steps(b.script.step { case Sent.Open => opened(3, Stamp0) })
      val told = coded(b.reader.run(work))
      ended(b)
      told
    }
    /** What a unit is told for each of: the statement's own answer, another statement's, one without an id. */
    def each(told: Reply => Either[String, Any]): List[Either[String, Any]] = List(expired, misdirected(expired), unnamed(expired)).map(told)
    val verdicts = List(Left("unit-too-long"), Left("store-unavailable"), Left("store-unavailable"))
    // A read of a key.
    assertEquals(each(reply => reading(_.step { case Sent.Point("item", "b") => reply })(_.get("item", "b"))), verdicts)
    // An adapter's statement: one that is not the server's answer says nothing, and the floor is asked as after any error.
    assertEquals(each(reply => reading { script =>
      val first = script.step { case Sent.Other(_) => reply }
      if (reply eq expired) first else first.step { case Sent.Kept("3") => kept }
    }(_.select(counted)(_.whole("n")))), verdicts)
    // The floor's statement after an adapter's statement that was answered.
    assertEquals(each(reply => reading(_.step { case Sent.Other(_) => rows("""{"n":"2"}""") }.step { case Sent.Kept("3") => reply })(_.select(counted)(_.whole("n")))), verdicts)
    // The floor's statement after an adapter's statement that the server failed: only its own refusal says that the floor has passed the head.
    assertEquals(each(reply => reading(_.step { case Sent.Other(_) => failed(500, 153) }.step { case Sent.Kept("3") => reply })(_.select(counted)(_.whole("n")))), verdicts)
    // A statement with a time bound of its own, ended at a bound: only its own end is the unit's.
    val ended159 = failed(408, Statements.TimedOut)
    assertEquals(List(ended159, misdirected(ended159), unnamed(ended159)).map(reply => reading { script =>
      val first = script.step { case Sent.Other(_) => reply }
      if (reply eq ended159) first else first.step { case Sent.Kept("3") => kept }
    }(_.select(counted.copy(within = Some(1.second)))(_.whole("n")))), verdicts)
    // A page of a writer's chain check: the unit fails before its work, and no fault is raised.
    assertEquals(each { reply =>
      val b = bench()
      begin(b, 3).step { case Sent.Headers(_, _, _) => reply }
      val told = b.unit(write)
      ended(b)
      assert(!b.faulted, "an answer that is not the server's is no fault of the log")
      told
    }, verdicts)
  }

  test("a statement's own time bound above the engine's bound for a statement is refused where the unit runs it: nothing is sent and the unit goes on; at the engine's bound it travels") {
    val counted = SnapshotQuery("SELECT count() AS n FROM items", List(SnapshotTable("items", "item", "")), Nil)
    // The bench's engine lets a statement run 20 s and its client waits 25 s, as production's.
    val b = bench()
    begin(b, 0).step { case Sent.Other(_) => rows("""{"n":"2"}""") }.step { case Sent.Kept("0") => kept }.step { case Sent.Commit(1, _, _) => done }.step { case Sent.Slot(Slot1, _) => holder("id-2") }
    assertEquals(b.unit { unit =>
      val refused = List(20001.millis, 25.seconds, 26.seconds, 1.hour).map(bound => intercept[IllegalArgumentException](unit.select(counted.copy(within = Some(bound)))(_.whole("n"))).getMessage)
      val atTheBound = unit.select(counted.copy(within = Some(20.seconds)))(_.whole("n"))
      unit.put(row("item", "a", "written after the refusals"))
      (refused.distinct, atTheBound)
    }, Right((List("requirement failed: a statement's own bound is at most the engine's bound for a statement, 20 s"), Vector(2L))))
    ended(b)
    assertEquals(b.script.requests.size, 6, "a registration, the opening read, the one statement at the bound and the floor's after it, the block and its read-back")
    assertEquals(b.script.requests(2).query.filter(_._1 == "max_execution_time"), List("max_execution_time" -> "20.000"))
    // The bound is the configured one: an engine whose statements may run 3 s refuses 4 s and takes 3 s; and one whose
    // client waits 5 s for an answer, less than its server lets a statement run, refuses 5 s and takes 4 s, a second
    // less than its client waits.
    List(StatementLimits(3, 25.seconds) -> 3, StatementLimits(20, 5.seconds) -> 4).foreach { (limits, most) =>
      val script = new Script
      script.step { case Sent.Open => opened(0, Stamp0) }.step { case Sent.Other(_) => rows("""{"n":"0"}""") }.step { case Sent.Kept("0") => kept }
      var asked = 0
      val client = new ClickHouseClient(script, "db", limits, () => { asked += 1; s"query-$asked" })
      val reader = new Reader(client, Limits, new ManualPace, new Staging(client, () => "stage"), new FaultLatch)
      assertEquals(reader.run { unit =>
        val refused = intercept[IllegalArgumentException](unit.select(counted.copy(within = Some((most + 1).seconds)))(_.whole("n"))).getMessage
        refused -> unit.select(counted.copy(within = Some(most.seconds)))(_.whole("n"))
      }, s"requirement failed: a statement's own bound is at most the engine's bound for a statement, $most s" -> Vector(0L))
      assert(script.finished, script.problems)
      assertEquals(script.requests(1).query.filter(_._1 == "max_execution_time"), List("max_execution_time" -> s"$most.000"))
    }
  }
  // Collection (the Chronicle design's 3.3): the log's beginning moves, and a writer learns it where its chain breaks.
  test("a break at or below the recorded floor is the log's beginning moving: the writer checks on from the floor's header and commits; above the floor, or without the floor's header, it is the fault") {
    val Slot6 = "00000000000000000006"
    val Slot7 = "00000000000000000007"
    // A writer that begins at the first header: a void header that landed below the floor, then the floor at 7.
    def moved(recorded: Reply, fromFloor: Option[Reply]): Bench = {
      val b = bench()
      b.script.step { case Sent.Register("id-1") => done }.step { case Sent.Open => opened(9, Stamp0) }.step { case Sent.Headers("", _, _) => links(2L -> 1L, 7L -> 6L, 8L -> 7L, 9L -> 8L) }
        .step { case Sent.Floor => recorded }
      fromFloor.foreach(page => b.script.step { case Sent.Headers(Slot6, _, _) => page })
      b
    }
    val right = moved(floor(7), Some(links(7L -> 6L, 8L -> 7L, 9L -> 8L)))
    right.script.step { case Sent.Headers(Slot7, _, _) => links(8L -> 7L, 9L -> 8L) }.step { case Sent.Commit(10, _, _) => done }.step { case Sent.Slot(_, _) => holder("id-2") }
      // The next unit checks from where this one ended: no floor is read again.
      .step { case Sent.Open => opened(10, Stamp0) }.step { case Sent.Commit(11, _, _) => done }.step { case Sent.Slot(_, _) => holder("id-3") }
    assertEquals((right.unit(write), right.unit(write)), (Right("result"), Right("result")))
    ended(right)
    val above = moved(floor(5), None)
    assertEquals((above.unit(write), above.unit(write)), (Left("store-fault"), Left("store-fault")))
    ended(above)
    val gone = moved(floor(7), Some(links(8L -> 7L, 9L -> 8L)))
    gone.script.step { case Sent.Floor => floor(7) }
    assertEquals(gone.unit(write), Left("store-fault"))
    ended(gone)
    // A floor that a later engine wrote, and one whose horizon a unit of this engine may outlast: refused, no fault.
    List(floor(7, layout = (Floor.Layout + 1).toString), floor(7, horizon = 119999L)).foreach { other =>
      val refused = moved(other, None)
      refused.script.step { case Sent.Open => opened(9, Stamp0) }.step { case Sent.Headers("", _, _) => links(2L -> 1L, 7L -> 6L) }.step { case Sent.Floor => other }
      assertEquals((refused.unit(write), refused.unit(write)), (Left("store-layout"), Left("store-layout")))
      ended(refused)
    }
  }

  test("a writer held up between its opening read and its chain check, past a floor that another process recorded meanwhile, fails its unit unit-too-long and is not at fault: the next unit checks from the floor") {
    def stalled(page: Reply): Bench = {
      val b = bench()
      b.script.step { case Sent.Register("id-1") => done }.step { case Sent.Open => opened(5, Stamp0) }.step { case Sent.Headers("", _, _) => page }.step { case Sent.Floor => floor(9) }
      b
    }
    // The headers up to the head it read are gone: its page is empty, and the head is not reached.
    val gone = stalled(links())
    gone.script.step { case Sent.Open => opened(10, Stamp0) }.step { case Sent.Headers("", _, _) => links(9L -> 8L, 10L -> 9L) }
      .step { case Sent.Commit(11, _, _) => done }.step { case Sent.Slot(_, _) => holder("id-2") }
    assertEquals((gone.unit(write), gone.unit(write)), (Left("unit-too-long"), Right("result")))
    ended(gone)
    // Some of them are left: the chain breaks below a floor that is above the head.
    val partly = stalled(links(2L -> 1L, 5L -> 4L))
    assertEquals(partly.unit(write), Left("unit-too-long"))
    ended(partly)
  }

  test("a stage's id begins with the server's clock at the opening read of the unit that opens it; a unit records a stage opened a staging horizon before it, and refuses one opened a millisecond earlier") {
    val chunks = StagedTable("chunks", List(StagedColumn.Text("body")))
    val horizon = CollectionLimits.production.stagingHorizon.toMillis
    val b = bench()
    b.script.step { case Sent.Register("id-1") => done }.step { case Sent.Open => opened(0, Stamp0) }
      .step { case Sent.Open => opened(0, Stamp0 + horizon) }.step { case Sent.Point("engine.floor", "floor") => empty }.step { case Sent.Open => opened(0, Stamp0 + horizon + 1) }
    val Right((first, second)) = b.unit(unit => (unit.staging.open(chunks, "ns", "source"), unit.staging.open(chunks, "ns", "source"))): @unchecked
    assertEquals((first.id, second.id), (s"$Stamp0-id-2", s"$Stamp0-id-3"))
    assertEquals(Stage.before(Stamp0 + 1) > first.id && Stage.before(Stamp0) < first.id, true, "ids order as their clocks do")
    assertEquals(b.unit(_.record(first)), Right(first.id))
    val Right(refused) = b.unit(unit => intercept[StageTooOld](unit.record(second))): @unchecked
    assertEquals((refused.age, refused.most), ((horizon + 1).millis, 1.hour))
    intercept[IllegalArgumentException](second.insert(List(StagedRow(0, List(StagedValue.Text("x"))))))
    ended(b)
  }
  // The stage floor (the second review of X1a-E-3): a pass records, in a unit of its own, the instant before which
  // it takes the rows of stages that nothing names, and a unit that names a stage reads that instant as its own head
  // has it. A unit's block lands only after the head it read, so no block names a stage behind the pass's back.
  test("a unit that records a stage reads the stage floor of its own head, once, by one read of the engine's row at its snapshot: a stage opened before it is refused and spent, one opened at it or later is recorded; a floor row of another layout fails the unit store-layout; the engine's own staging horizon refuses first, without a read") {
    val chunks = StagedTable("chunks", List(StagedColumn.Text("body")))
    def floored(stages: String, layout: String = "2"): Reply =
      rows(s"""{"seq":3,"key":"floor","deleted":0,"body":"$layout","s1":"3600000","s2":"$stages","n1":0,"n2":600000,"t1":0,"a1":[],"a2":[]}""")
    def open(unit: WriteView): Stage = unit.staging.open(chunks, "ns", "source")
    val b = bench()
    b.script.step { case Sent.Register("id-1") => done }.step { case Sent.Open => opened(0, Stamp0) }.step { case Sent.Open => opened(0, Stamp0 + 1000) }
    val Right(early) = b.unit(open): @unchecked
    val Right((at, another)) = b.unit(unit => (open(unit), open(unit))): @unchecked
    // The stage floor is the instant at which the second unit opened: the first unit's stage is below it.
    b.script.step { case Sent.Open => opened(0, Stamp0 + 2000) }.step { case Sent.Point("engine.floor", "floor") => floored((Stamp0 + 1000).toString) }
    val Right((recorded, refused, again)) = b.unit(unit => (unit.record(at), intercept[StageTooOld](unit.record(early)), unit.record(another))): @unchecked
    assertEquals((recorded, again, refused.age, refused.most), (at.id, another.id, 2000.millis, 1.hour))
    intercept[IllegalArgumentException](early.insert(List(StagedRow(0, List(StagedValue.Text("x"))))))
    // The read is the engine's row at the unit's snapshot: under the unit's head and deadline, as every read of the unit.
    val read = b.script.requests.last
    assertEquals(read.query.filter(_._1.startsWith("param_")).toMap, Map("param_kind" -> "engine.floor", "param_key" -> "floor", "param_head" -> "0", "param_deadline" -> (Stamp0 + 2000 + Limits.duration.toMillis).toString,
      "param_snapshot_expired" -> "snapshot-expired mark-1", "param_snapshot_collected" -> "snapshot-collected mark-1"))
    // A store without a floor row, and one whose row has no stage floor: every young stage is recorded.
    b.script.step { case Sent.Open => opened(0, Stamp0 + 3000) }.step { case Sent.Point("engine.floor", "floor") => empty }
      .step { case Sent.Open => opened(0, Stamp0 + 3000) }.step { case Sent.Point("engine.floor", "floor") => floored("") }
    assertEquals((b.unit(unit => unit.record(open(unit))).isRight, b.unit(unit => unit.record(open(unit))).isRight), (true, true))
    // A floor row of a layout this engine does not know says nothing it can read: the unit fails, and its stage stays open.
    b.script.step { case Sent.Open => opened(0, Stamp0 + 3000) }.step { case Sent.Point("engine.floor", "floor") => floored((Stamp0 + 1000).toString, layout = "3") }
    assertEquals(b.unit(unit => unit.record(open(unit))), Left("store-layout"))
    // The engine's own staging horizon refuses a stage before the store is asked.
    val horizon = CollectionLimits.production.stagingHorizon.toMillis
    b.script.step { case Sent.Open => opened(0, Stamp0 + 3000) }.step { case Sent.Open => opened(0, Stamp0 + 3001 + horizon) }
    val Right(late) = b.unit(open): @unchecked
    val Right(old) = b.unit(unit => intercept[StageTooOld](unit.record(late))): @unchecked
    assertEquals((old.age, old.most), ((horizon + 1).millis, 1.hour))
    ended(b)
  }

  // The two reviews of the stage floor's branch (A2; `report-stage-floor-refusal`). A stage that the store's stage
  // floor refuses was told as one that is too old for the engine's staging horizon: "opened 2000 ms before the unit,
  // more than 3600000 ms". Whether staging again helps depends on which of the two refused, and on where the stage
  // floor is against the clock.
  test("a stage refused where it is recorded says by what: the engine's own staging horizon, or the stage floor that the store records, with that instant; and where the stage floor is ahead of the unit's opening read, that a stage opened now is refused as well") {
    val chunks = StagedTable("chunks", List(StagedColumn.Text("body")))
    val horizon = CollectionLimits.production.stagingHorizon.toMillis
    def floored(stages: Long): Reply = rows(s"""{"seq":3,"key":"floor","deleted":0,"body":"2","s1":"3600000","s2":"$stages","n1":0,"n2":600000,"t1":0,"a1":[],"a2":[]}""")
    /** The refusal of a stage opened at `Stamp0` by a unit that opens `later` after it, beside the stage floor `floor`, where one is read. */
    def refusal(later: Long, floor: Option[Long]): StageTooOld = {
      val b = bench()
      b.script.step { case Sent.Register("id-1") => done }.step { case Sent.Open => opened(0, Stamp0) }.step { case Sent.Open => opened(0, Stamp0 + later) }
      floor.foreach(stages => b.script.step { case Sent.Point("engine.floor", "floor") => floored(stages) })
      val Right(stage) = b.unit(_.staging.open(chunks, "ns", "source")): @unchecked
      val Right(refused) = b.unit(unit => intercept[StageTooOld](unit.record(stage))): @unchecked
      ended(b)
      refused
    }
    // By the engine's staging horizon: nothing is read of the store, and the text gives the age and the horizon.
    val old = refusal(horizon + 1, None)
    assertEquals((old.age, old.most, old.stageFloor, old.ahead), ((horizon + 1).millis, 1.hour, None, Duration.Zero))
    assert(old.getMessage.contains(s"${horizon + 1} ms before the unit") && old.getMessage.contains("staging horizon") && !old.getMessage.contains("stage floor"), old.getMessage)
    // By the store's stage floor, which is behind the unit's opening read: the stage is two seconds old, within the
    // horizon; the text gives the recorded instant and does not say that the stage is older than the horizon.
    val below = refusal(2000, Some(Stamp0 + 1000))
    assertEquals((below.age, below.most, below.stageFloor, below.ahead), (2000.millis, 1.hour, Some(Stamp0 + 1000), Duration.Zero))
    assert(below.getMessage.contains(s"stage floor ${Stamp0 + 1000}") && !below.getMessage.contains("more than"), below.getMessage)
    // By a stage floor that is ahead of the server's clock as the unit read it (a pass read a clock that had stepped
    // forward): a stage opened by the clock as the unit read it is below it as well, which the text says with how far ahead it is.
    val ahead = refusal(2000, Some(Stamp0 + 2000 + 3600000))
    assertEquals((ahead.age, ahead.stageFloor, ahead.ahead), (2000.millis, Some(Stamp0 + 2000 + 3600000), 1.hour))
    assert(ahead.getMessage.contains(s"stage floor ${Stamp0 + 2000 + 3600000}") && ahead.getMessage.contains("3600000 ms ahead"), ahead.getMessage)
  }

  // The second review of the stage floor's branch (`record-layout-failure-can-be-caught-and-committed`). `record` met
  // a floor row of another layout and threw `store-layout` without keeping it as the unit's failure: a `work` that
  // caught it, around an attempted stage write, returned with another put, and the unit committed that put to a
  // store collected under rules this engine does not know.
  test("a floor row of another layout met where a unit records a stage is the unit's failure, whatever its work does with what record threw: a work that catches it, puts another row and returns ends store-layout, and no block is sent; so for a row longer than this layout writes one; a stage refused for its age is no failure of the unit, and is not named by it") {
    val chunks = StagedTable("chunks", List(StagedColumn.Text("body")))
    def floored(stages: String, layout: String): Reply =
      rows(s"""{"seq":3,"key":"floor","deleted":0,"body":"$layout","s1":"3600000","s2":"$stages","n1":0,"n2":600000,"t1":0,"a1":[],"a2":[]}""")
    /** A unit whose work tries to name a stage, catches whatever `record` throws, and puts another row all the same.
      * `commits`: the script takes the unit's block (the stage took `id-2`, the commit is `id-3`). */
    def caught(row: Reply, commits: Boolean = false): (Either[String, Option[Throwable]], Bench, Stage) = {
      val b = bench()
      val script = begin(b, 0).step { case Sent.Point("engine.floor", "floor") => row }
      if (commits) script.step { case Sent.Commit(1, _, _) => done }.step { case Sent.Slot(Slot1, _) => holder("id-3") }
      var stage = Option.empty[Stage]
      val told = b.unit { unit =>
        stage = Some(unit.staging.open(chunks, "ns", "source"))
        val thrown = try { unit.put(Engines.row("head", "a", unit.record(stage.get))); None } catch { case scala.util.control.NonFatal(error) => Some(error) }
        unit.put(Engines.row("item", "a", "written after the refusal"))
        thrown
      }
      (told, b, stage.get)
    }
    // Another layout, in a row of this layout's length; and a row beyond what this layout writes, which is not read.
    List(floored("", layout = "3"), beyond).foreach { row =>
      val (told, b, stage) = caught(row)
      assertEquals(told, Left("store-layout"))
      ended(b)
      assertEquals((b.script.commits.size, stage.recordable), (0, true), "nothing was sent for the unit, and its stage is as it was")
    }
    // A stage below the stage floor is refused, and that is the stage's end and not the unit's: `record` returned no
    // id, so the row that would have named the stage was never put; the unit commits its other put, and the stage
    // takes no more rows and is recorded by no unit.
    val (told, b, stage) = caught(floored((Stamp0 + 1).toString, layout = "2"), commits = true)
    assert(told.exists(_.exists(_.isInstanceOf[StageTooOld])), told.toString)
    ended(b)
    val List(block) = b.script.commits
    assertEquals(block.rows.map(row => row.hcursor.get[String]("kind").toOption.get), Vector("commit", "item"))
    assert(!block.rows.exists(_.noSpaces.contains(stage.id)), "no row of the block names the refused stage")
    assertEquals(stage.recordable, false)
  }

  test("a statement's own time bound leaves a second of the client's wait for the server's end of the statement to arrive: a bound equal to the wait, at which the two would give up together, is refused, and so is one less than a second below it; production keeps five seconds between the two") {
    val counted = SnapshotQuery("SELECT count() AS n FROM items", List(SnapshotTable("items", "item", "")), Nil)
    assertEquals(StatementLimits.AnswerMargin, 1.second)
    /** For an engine of these limits: the refusals of the bounds given, and the `max_execution_time` under which `taken` travels. */
    def bounds(limits: StatementLimits, refused: List[FiniteDuration], taken: Option[FiniteDuration]): (List[String], List[(String, String)]) = {
      val script = new Script
      script.step { case Sent.Open => opened(0, Stamp0) }
      taken.foreach(_ => script.step { case Sent.Other(_) => rows("""{"n":"0"}""") }.step { case Sent.Kept("0") => kept })
      var asked = 0
      val client = new ClickHouseClient(script, "db", limits, () => { asked += 1; s"query-$asked" })
      val reader = new Reader(client, Limits, new ManualPace, new Staging(client, () => "stage"), new FaultLatch)
      val messages = reader.run { unit =>
        val messages = refused.map(bound => intercept[IllegalArgumentException](unit.select(counted.copy(within = Some(bound)))(_.whole("n"))).getMessage.stripPrefix("requirement failed: a statement's own bound is at most the engine's bound for a statement, "))
        taken.foreach(bound => unit.select(counted.copy(within = Some(bound)))(_.whole("n")))
        messages
      }
      assert(script.finished, script.problems)
      messages.distinct -> taken.toList.flatMap(_ => script.requests(1).query.filter(_._1 == "max_execution_time"))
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
    begin(b, 0).step { case Sent.Point("item", "a") => rows() }.step { case Sent.Other(_) => rows() }.step { case Sent.Other(_) => rows("""{"n":"0"}""") }.step { case Sent.Kept("0") => kept }
      .step { case Sent.Other(_) => rows() }.step { case Sent.Other(_) => rows("""{"n":"1"}""") }.step { case Sent.Kept("0") => kept }.step { case Sent.Commit(1, _, _) => done }.step { case Sent.Slot(Slot1, _) => holder("id-2") }
    assertEquals(b.unit { unit =>
      unit.get("item", "a")
      unit.range(all("item", ""))
      unit.select(counted)(_.whole("n"))
      unit.put(row("item", "a", "own"))
      unit.range(all("item", ""))
      unit.select(counted)(_.whole("n"))
    }, Right(Vector(1L)))
    ended(b)
    // The registration, the opening read, the three reads without rows of the unit's own and the floor's statement after each adapter's
    // statement do not carry it; the two reads with them and the block do.
    assertEquals(b.script.requests.map(_.query.collect { case ("input_format_json_max_object_size", value) => value }), List(Nil, Nil, Nil, Nil, Nil, Nil, List("4160"), List("4160"), Nil, List("4160"), Nil))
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

  // Owner decision Q317: every read checks the recorded floor, and the engine raises its fault when it sees the
  // server's clock go back.
  private val Checked = "(SELECT throwIf(max(n1) > {head:UInt64}, {snapshot_collected:String}) FROM control WHERE kind = 'engine.floor' AND key = 'floor') = 0"
  private def sentText(request: WireRequest): String = new String(request.body, java.nio.charset.StandardCharsets.UTF_8)
  private def coded[A](run: => A): Either[String, A] = try Right(run) catch { case scala.util.control.NonFatal(error) => Left(Engines.storeCode(error).getOrElse(throw error)) }

  test("every read of a unit is held against the recorded floor: a read of control's rows in its own statement, with the server's shared snapshot; a staged read and an adapter's statement by the floor's statement after them") {
    val chunks = StagedTable("chunks", List(StagedColumn.Text("body")))
    val counted = SnapshotQuery("SELECT count() AS n FROM items", List(SnapshotTable("items", "item", "")), Nil)
    val b = bench()
    begin(b, 5).step { case Sent.Headers("", _, _) => links(5L -> 4L) }.step { case Sent.Point("item", "a") => rows() }.step { case Sent.Other(_) => rows() }
      .step { case Sent.Other(_) => rows(frame(Nil)) }.step { case Sent.Other(_) => rows("""{"n":"0"}""") }.step { case Sent.Kept("5") => kept }
      .step { case Sent.Other(_) => rows("""{"ordinal":0,"body":"x"}""") }.step { case Sent.Kept("5") => kept }.step { case Sent.Other(_) => rows("""{"slots":[4]}""") }
    assertEquals(b.unit { unit =>
      unit.get("item", "a")
      unit.range(KeyRange("item", "", None, 3, reverse = false))
      unit.getAll(Seq("item" -> "a"), Nil)
      // And the read of a pass's own unit: the newest header older than the horizon.
      (unit.select(counted)(_.whole("n")), unit.staged(chunks, "ns", "source", "stage", 0, 1).size, unit.asInstanceOf[UnitView].olderThan(Stamp0 - 600000))
    }, Right((Vector(0L), 1, 4L)))
    ended(b)
    val List(page, point, range, all, select, afterSelect, staged, afterStaged, older) = b.script.requests.drop(2): @unchecked
    assert(sentText(older).contains("{snapshot_expired:String})) = 0 AND " + Checked.replace("{head:UInt64}", "{slot:UInt64}")) && older.query.contains("param_slot" -> "5"), sentText(older))
    // The reads of control's rows: the floor beside the deadline, against the head the statement reads at.
    List(point, range, all).foreach { read =>
      assert(sentText(read).contains("AND (SELECT throwIf(now64(3) > fromUnixTimestamp64Milli({deadline:Int64}), {snapshot_expired:String})) = 0 AND " + Checked), sentText(read))
      assert(read.query.contains("param_head" -> "5"), read.query)
    }
    // A page of the chain names the head as a slot's key: the floor is held against the same head under a name of its own.
    assert(sentText(page).contains("AND key <= {head:String} AND " + Checked.replace("{head:UInt64}", "{slot:UInt64}")), sentText(page))
    assertEquals(page.query.filter(_._1.startsWith("param_")), List("param_after" -> "", "param_head" -> "00000000000000000005", "param_limit" -> "10000", "param_slot" -> "5",
      "param_snapshot_collected" -> "snapshot-collected mark-1"))
    // The rows and the floor of one statement are read from one set of parts, from which a row goes only with its part, whatever a profile says.
    List(page, point, range, all, afterSelect, afterStaged, older).foreach(read =>
      assertEquals(read.query.filter((name, _) => name == "enable_shared_storage_snapshot_in_query" || name == "apply_mutations_on_fly"),
        List("enable_shared_storage_snapshot_in_query" -> "1", "apply_mutations_on_fly" -> "0")))
    // A staged read and an adapter's statement carry no check: the server reads another table at an instant of its own. The floor's statement follows.
    List(select, staged).foreach(read => assert(!sentText(read).contains("snapshot_collected") && !read.query.exists((name, _) => name == "param_snapshot_collected" || name == "enable_shared_storage_snapshot_in_query"), sentText(read)))
    // The floor's statement is the unit's sixth and eighth sending with a check of the engine's own.
    List(afterSelect -> "mark-6", afterStaged -> "mark-8").foreach { (after, mark) =>
      assertEquals(sentText(after), s"SELECT $Checked AS kept FORMAT JSONEachRow")
      assertEquals(after.query.filter((name, _) => name.startsWith("param_") || name == "max_threads"), List("max_threads" -> "1", "param_head" -> "5", "param_snapshot_collected" -> s"snapshot-collected $mark"))
    }
    // And the messages are of the checks each statement carries: both for a read of control's rows, the deadline's for a staged read and an adapter's statement.
    assertEquals(List(point, range, all, select, staged, older).map(_.query.filter(_._1.startsWith("param_snapshot_")).filterNot(_._1.matches("param_snapshot_(kind|prefix|head|deadline).*"))), List(
      List("param_snapshot_expired" -> "snapshot-expired mark-2", "param_snapshot_collected" -> "snapshot-collected mark-2"),
      List("param_snapshot_expired" -> "snapshot-expired mark-3", "param_snapshot_collected" -> "snapshot-collected mark-3"),
      List("param_snapshot_expired" -> "snapshot-expired mark-4", "param_snapshot_collected" -> "snapshot-collected mark-4"),
      List("param_snapshot_expired" -> "snapshot-expired mark-5"), List("param_snapshot_expired" -> "snapshot-expired mark-7"),
      List("param_snapshot_expired" -> "snapshot-expired mark-9", "param_snapshot_collected" -> "snapshot-collected mark-9")))
  }

  test("a snapshot below the recorded floor is refused, whichever read meets it: the unit fails unit-too-long, no fault is raised, and an adapter's rows are not read; the floor's statement answered otherwise than by its one row is no answer") {
    val chunks = StagedTable("chunks", List(StagedColumn.Text("body")))
    val counted = SnapshotQuery("SELECT count() AS n FROM items", List(SnapshotTable("items", "item", "")), Nil)
    val below = failed(500, Statements.Expired)
    var decoded = 0
    val reads = List[(String, Script => Script, WriteView => Any)](
      ("get", _.step { case Sent.Point("item", "a") => below }, _.get("item", "a")),
      ("range", _.step { case Sent.Other(_) => below }, _.range(KeyRange("item", "", None, 3, reverse = false))),
      ("getAll", _.step { case Sent.Other(_) => below }, _.getAll(Seq("item" -> "a"), Nil)),
      ("select", _.step { case Sent.Other(_) => rows("""{"n":"7"}""") }.step { case Sent.Kept("0") => below }, _.select(counted) { record => decoded += 1; record.whole("n") }),
      ("staged", _.step { case Sent.Other(_) => rows("""{"ordinal":0,"body":"x"}""") }.step { case Sent.Kept("0") => below }, _.staged(chunks, "ns", "source", "stage", 0, 1)))
    reads.foreach { (name, script, read) =>
      val b = bench()
      script(begin(b, 0))
      // The unit's own write is not sent: a unit whose read failed commits nothing, whatever its work does with the failure.
      assertEquals(b.unit { unit => unit.put(row("item", "w", "x")); coded(read(unit)).left.toOption }, Left("unit-too-long"), name)
      ended(b)
      assert(!b.faulted, name)
    }
    assertEquals(decoded, 0, "a row of a refused snapshot was read")
    // A page of the chain: the head the writer read is below the floor. The unit fails before its work runs, and the next one opens.
    val b = bench()
    begin(b, 5).step { case Sent.Headers("", _, _) => below }
    var ran = false
    assertEquals(b.unit { _ => ran = true }, Left("unit-too-long"))
    b.script.step { case Sent.Open => opened(9, Stamp0) }.step { case Sent.Headers("", _, _) => links(9L -> 8L) }
    assertEquals((b.unit(_.head), ran, b.faulted), (Right(9L), false, false))
    ended(b)
    // The floor's statement is one row that says the snapshot is whole: no row, another value and another's answer are none.
    List(empty, rows("""{"kept":0}"""), rows("""{"kept":1}""", """{"kept":1}"""), foreign, misdirected(kept)).foreach { reply =>
      val b = bench()
      begin(b, 0).step { case Sent.Other(_) => rows("""{"n":"7"}""") }.step { case Sent.Kept("0") => reply }
      assertEquals(b.unit(_.select(counted)(_.whole("n"))), Left("store-unavailable"))
      ended(b)
    }
  }

  test("the engine raises its fault when the server's clock goes back: a stamp earlier by more than a tenth of a second than the latest it had read, whichever of its readings the two are; not one within that, and not a later one") {
    assertEquals(ServerClock.Tolerance, 100.millis)
    val chunks = StagedTable("chunks", List(StagedColumn.Text("body")))
    /** A writer's unit at `Stamp0`, and then one reading of the server's clock by `next`, answered `stamp`. */
    def after(stamp: Long, next: Bench => Either[String, Any] = b => b.unit(_.stamp), read: Long => Reply = opened(0, _)): (Either[String, Any], Bench) = {
      val b = bench()
      begin(b, 0)
      assertEquals(b.unit(_.stamp), Right(Stamp0))
      b.script.step { case Sent.Open | Sent.Other(_) => read(stamp) }
      (next(b), b)
    }
    // The opening read of the writer's next unit: 101 ms earlier is a clock that was stepped back.
    val (back, faulted) = after(Stamp0 - 101)
    assertEquals((back, faulted.faulted), (Left("store-fault"), true))
    // From then on every unit fails so, and nothing is sent.
    assertEquals((faulted.unit(_.head), coded(faulted.reader.run(_.head))), (Left("store-fault"), Left("store-fault")))
    ended(faulted)
    // A stamp within the tolerance is no step, and neither is the same stamp; a clock that is an hour ahead is not told from an hour that passed.
    List(Stamp0 - 100, Stamp0 - 1, Stamp0, Stamp0 + 3600000).foreach { stamp =>
      val (unit, b) = after(stamp)
      assertEquals((unit, b.faulted), (Right(stamp), false), s"${stamp - Stamp0} ms")
      ended(b)
    }
    // What a stamp is held against is the latest the engine read, not the last: a clock that creeps back within the tolerance each time is caught.
    val (within, creeping) = after(Stamp0 - 100)
    creeping.script.step { case Sent.Open => opened(0, Stamp0 - 150) }
    assertEquals((within, creeping.unit(_.stamp), creeping.faulted), (Right(Stamp0 - 100), Left("store-fault"), true))
    // Whichever reading: a reading unit's opening read, the clock of a stage opened outside a unit, and the read of a close's round.
    val (reader, afterReader) = after(Stamp0 - 5000, b => coded(b.reader.run(_.stamp)))
    val (stage, afterStage) = after(Stamp0 - 5000, b => coded(b.staging.open(chunks, "ns", "source").id), stamp => rows(s"""{"stamp":$stamp}"""))
    assertEquals((reader, afterReader.faulted, stage, afterStage.faulted), (Left("store-fault"), true, Left("store-fault"), true))
    List(afterReader, afterStage).foreach(ended)
    // In a close the unit's block was sent: its caller is told outcome-unknown, as for everything that goes wrong then, and no void header follows.
    val closing = bench()
    begin(closing, 0).step { case Sent.Commit(1, _, _) => lost }.step { case Sent.Commit(1, _, _) => refused("not_stale") }
      .step { case Sent.Slot(Slot1, _) => vacant }.step { case Sent.Open => opened(0, Stamp0 - 5000) }
    assertEquals((closing.unit(write), closing.faulted, closing.script.commits.size), (Left("outcome-unknown"), true, 2))
    ended(closing)
  }

  test("a stamp is held against what the engine had been answered when its statement was sent: an answer that arrives after a later stamp, of a statement that was on its way meanwhile, raises no fault") {
    val b = bench()
    begin(b, 0)
    assertEquals(b.unit(_.stamp), Right(Stamp0))
    // A reader's opening read is sent when that stamp is the latest, and is on its way while the writer's next unit reads the clock ten
    // seconds later; the reader's answer arrives afterwards with a clock in between: later than what the engine had read when the
    // statement was sent, and nearly ten seconds earlier than what it has read by now.
    b.script.step { case Sent.Open => request =>
      b.script.step { case Sent.Open => opened(0, Stamp0 + 10000) }
      assertEquals(b.unit(_.stamp), Right(Stamp0 + 10000))
      opened(0, Stamp0 + 50)(request)
    }
    assertEquals((coded(b.reader.run(_.stamp)), b.faulted), (Right(Stamp0 + 50), false))
    // A statement sent after both is held against the latest of them.
    b.script.step { case Sent.Open => opened(0, Stamp0 + 9000) }
    assertEquals((coded(b.reader.run(_.stamp)), b.faulted), (Left("store-fault"), true))
    ended(b)
  }

  // What the fault does to a unit that is open when it is raised: it fences its sending. The unit's work goes on and
  // its reads are answered; no block of it passes the look at the handoff
  // from then on. (Until the commit path asked the latch, the unit
  // that was open ran to its end and its block was sent and committed: the second review of slice X8, whose ruling
  // left the fence to the slice that rewrites the resending.)
  test("the clock's fault, raised by another reading while a writer's unit is open, fences that unit's sending: before its first block the unit fails store-fault and sends none; between two attempts of a block in doubt no further attempt is sent and the caller is told outcome-unknown, never that the unit is absent") {
    val b = bench()
    begin(b, 0)
    var detected = Option.empty[(Either[String, Long], Boolean)]
    assertEquals(b.unit { unit =>
      // The unit is open at Stamp0. A reading unit of the same engine opens meanwhile and is answered a clock five seconds earlier.
      b.script.step { case Sent.Open => opened(0, Stamp0 - 5000) }
      detected = Some((coded(b.reader.run(_.stamp)), b.faulted))
      // The open unit's reads go on.
      b.script.step { case Sent.Point("item", "b") => rows() }
      unit.get("item", "b")
      write(unit)
    }, Left("store-fault"))
    assertEquals((detected, b.script.commits.size), (Some((Left("store-fault"), true)), 0), "nothing of the unit was sent")
    assertEquals((b.unit(_.head), coded(b.reader.run(_.head))), (Left("store-fault"), Left("store-fault")))
    ended(b)

    // A block in doubt: its first attempt had no answer, and the fault is raised by a reader inside the pause before the repeat.
    val doubt = bench()
    begin(doubt, 0).step { case Sent.Commit(1, _, _) => request => {
      doubt.pace.duringNextPause { () =>
        doubt.script.step { case Sent.Open => opened(0, Stamp0 - 5000) }
        assertEquals(coded(doubt.reader.run(_.stamp)), Left("store-fault"))
      }
      lost(request)
    } }
    assertEquals((doubt.unit(write), doubt.faulted, doubt.script.commits.size), (Left("outcome-unknown"), true, 1), "the attempt in doubt, and no repeat")
    assertEquals(doubt.unit(_.head), Left("store-fault"))
    ended(doubt)

    // In a close, between the round's read of the head and its void header: the latch is asked before the void header as before any block.
    val closing = bench()
    begin(closing, 0).step { case Sent.Commit(1, _, _) => lost }.step { case Sent.Commit(1, _, _) => refused("not_stale") }
      .step { case Sent.Slot(Slot1, _) => vacant }
      .step { case Sent.Open => request => {
        // While the round's read is on its way a reader, whose statement was sent after it, is answered a clock five seconds earlier.
        val answer = opened(0, Stamp0 + 10)(request)
        closing.script.step { case Sent.Open => opened(0, Stamp0 - 5000) }
        assertEquals(coded(closing.reader.run(_.stamp)), Left("store-fault"))
        answer
      } }
    assertEquals((closing.unit(write), closing.faulted, closing.script.commits.size), (Left("outcome-unknown"), true, 2), "the block and its repeat, and no void header")
    ended(closing)
  }

  // The same fault, raised later still: while the request of a block is built, after the block was encoded and the
  // wait for its answer computed, and before the request is handed to the wire. (The latch was asked before the block
  // was encoded: a fault that a reader raised during that preparation went unseen, and the block was sent. The first
  // review of the server's check of the head.) Each case raises the fault where the client draws the request's query
  // id, and states everything that reached the wire: the reader's opening read, which raised the fault, is the last.
  /** While the client builds its next request, a reading unit of the same engine opens and is answered a clock five
    * seconds earlier. */
  private def stepBackWhileNextRequestIsBuilt(b: Bench): Unit = b.whileNextRequestIsBuilt { () =>
    b.script.step { case Sent.Open => opened(0, Stamp0 - 5000) }
    assertEquals(coded(b.reader.run(_.stamp)), Left("store-fault"))
  }
  /** What reached the wire, in order. */
  private def reached(b: Bench): List[String] = b.script.sent.map {
    case Sent.Register(_) => "registration"
    case Sent.Open => "head"
    case commit: Sent.Commit => (if (field(commit, "void") == Json.fromInt(1)) "void header for slot " else "block for slot ") + commit.slot
    case Sent.Slot(_, _) => "slot"
    case Sent.Vacancy(_) => "slot with the floor"
    case other => other.toString
  }

  test("the clock's fault, raised while the request of a unit's first block is built, keeps that request from the wire: nothing of the unit is sent, and it fails store-fault") {
    val b = bench()
    begin(b, 0)
    val told = b.unit { unit => stepBackWhileNextRequestIsBuilt(b); write(unit) }
    assertEquals(reached(b), List("registration", "head", "head"), "the unit's opening read and the reader's, and no block after it")
    assertEquals((told, b.faulted), (Left("store-fault"), true))
    ended(b)
  }

  test("the clock's fault, raised while the request of a repeat is built, keeps that request from the wire: the block in doubt is not sent again, and the caller is told outcome-unknown") {
    val b = bench()
    begin(b, 0).step { case Sent.Commit(1, _, _) => stepBackWhileNextRequestIsBuilt(b); lost }
    val told = b.unit(write)
    assertEquals(reached(b), List("registration", "head", "block for slot 1", "head"), "the attempt in doubt, the reader's opening read, and no repeat after it")
    assertEquals((told, b.faulted), (Left("outcome-unknown"), true))
    ended(b)
  }

  test("the clock's fault, raised while the request of a block for the next slot is built, keeps that request from the wire: after a slot whose token was used up no block is sent for the next, and the caller is told outcome-unknown") {
    val b = bench()
    begin(b, 0).step { case Sent.Commit(1, _, _) => done }.step { case Sent.Slot(Slot1, _) => vacant }
      .step { case Sent.Vacancy(Slot1) => stepBackWhileNextRequestIsBuilt(b); untouched }
    val told = b.unit(write)
    assertEquals(reached(b), List("registration", "head", "block for slot 1", "slot", "slot with the floor", "head"), "the reader's opening read, and no block for slot 2 after it")
    assertEquals((told, b.faulted), (Left("outcome-unknown"), true))
    ended(b)
  }

  test("the clock's fault, raised while the request of a void header is built, keeps that request from the wire: after the round's read that admitted it no void header is sent, and the caller is told outcome-unknown") {
    val b = bench()
    begin(b, 0).step { case Sent.Commit(1, _, _) => lost }.step { case Sent.Commit(1, _, _) => refused("not_stale") }
      .step { case Sent.Slot(Slot1, _) => vacant }.step { case Sent.Open => stepBackWhileNextRequestIsBuilt(b); opened(0, Stamp0 + 10) }
    val told = b.unit(write)
    assertEquals(reached(b), List("registration", "head", "block for slot 1", "block for slot 1", "slot", "head", "head"), "the round's read of the head, the reader's opening read, and no void header after it")
    assertEquals((told, b.faulted), (Left("outcome-unknown"), true))
    ended(b)
  }

  // The two cases of the close above ("the close: a repeat refused …", "the close reads the head with the stamp of a
  // void header …") ended, until the server's clock was watched, with a unit that opened at `Stamp0` after the
  // close's own round had read `Stamp0 + 7000`: a server whose clock went back seven seconds. Their assertions of the
  // close and of the unit after it stand there with a clock that keeps time; the schedules they had are these.
  test("the unit after a close whose round read the clock seven seconds later than that unit's opening read: the server's clock went back, and the engine raises its fault where the unit used to open") {
    def close(head: Long, last: Script => Script): Bench = {
      val b = bench()
      last(begin(b, 0).step { case Sent.Commit(1, _, _) => lost }.step { case Sent.Commit(1, _, _) => refused("not_stale") }
        .step { case Sent.Slot(Slot1, _) => vacant }.step { case Sent.Open => opened(head, Stamp0 + 7000) })
      assertEquals(b.unit(write), Left("unit-too-long"))
      ended(b)
      b
    }
    // After a close that decided its slot by a void header, which is the head then; and after one that found the head moved past its slot.
    // (Each of the two ends by the read of the slot with the recorded floor: after the void header was acknowledged, and after the head moved.)
    val voided = close(0, _.step { case Sent.Commit(1, _, _) => done }.step { case Sent.Vacancy(Slot1) => vacancy(List("id-2/void"), None) })
    val passed = close(3, unfloored)
    List(voided -> 1L, passed -> 3L).foreach { (b, head) =>
      b.script.step { case Sent.Open => opened(head, Stamp0) }
      var ran = false
      assertEquals((b.unit { _ => ran = true }, ran, b.faulted), (Left("store-fault"), false, true), s"the unit that opened at head $head")
      // No page of the chain follows the opening read, and no unit after it sends anything.
      assertEquals(b.unit(_.head), Left("store-fault"))
      ended(b)
    }
  }
}
