package chronicle.storage.clickhouse

import chronicle.storage.transfer.*
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.{Files, Path}
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import ponygirls.clickhouse.{Engines, WireLost}

final class ClickHouseTransferTerminalTest extends ClickHouseTransferFixture {
  private def load = Files.readString(Path.of("/proc/loadavg")).takeWhile(_ != ' ')
  private def timed[A](name: String)(body: => A): A = {
    val before = load; val started = System.nanoTime()
    try body finally println(f"terminal ClickHouse case '$name' completed in ${(System.nanoTime() - started) / 1e9}%.1f s, load $before -> $load")
  }
  /** The first statement that writes a control row of this kind has its reply lost after the server applied it. */
  private def losingReply(kind: String, attempted: AtomicBoolean): ponygirls.clickhouse.Wire => ponygirls.clickhouse.Wire = inner => request => {
    val selected = ClickHouseFixture.text(request).startsWith("INSERT INTO control ") &&
      new String(request.body, UTF_8).contains(s"\"kind\":\"$kind\"")
    val answer = inner.send(request)
    if (selected && attempted.compareAndSet(false, true)) throw WireLost(WireLost.Reason.Connection)
    answer
  }

  test("ClickHouse reopens the committed winner after losing Disable; a stale copy cannot commit") {
    timed("lost Disable") { ClickHouseFixture { f =>
      val attempted = new AtomicBoolean(false)
      val engine = f.over(losingReply(ClickHouseTransferRows.Negative, attempted))
      val first = new Target(f, engine, Engines.Units)
      val source = new FrozenMemory(first.id, authority)
      assertEquals(run(first.importer.negativeDecision(source.freeze)), None)
      run(first.importer.reserve(source.admit(first.importer)))
      val stale = source.incoming(Progress.Initial)
      val c = source.cancel
      // The write may itself recover its reply. The fresh importer below has neither that reply nor that engine.
      val reply = run(first.importer.disable(c).attempt)
      assert(attempted.get())
      reply.left.foreach {
        case failure: TransferFailure => assertEquals(failure.code, Refusal.Interrupted)
        case other => throw other
      }
      val reopened = target(f).importer
      val disabled = run(reopened.standing(Some(source.freeze))) match {
        case TargetStanding.Disabled(d) => d
        case _ => fail("the negative did not commit")
      }
      assertEquals(run(reopened.negativeDecision(source.freeze)), Some(NegativeDecision(c, disabled)))
      val committedHead = head(f)
      // After the decision a stale runner's next committing step is refused by type and changes nothing.
      refused(Refusal.Disabled)(run(reopened.commit(stale)))
      refused(Refusal.WrongReservation)(run(reopened.disable(c.copy(transition = UUID.randomUUID()))))
      assertEquals(head(f), committedHead)
      assertEquals(run(reopened.negativeDecision(source.freeze)), Some(NegativeDecision(c, disabled)))
      assertEquals(run(reopened.negativeDecision(FreezeId(UUID.randomUUID()))), None)
    }}
  }

  test("ClickHouse recovers the exact Complete after losing its reply; a serving write and a stale disable change nothing") {
    timed("lost Complete") { ClickHouseFixture { f =>
      val attempted = new AtomicBoolean(false)
      val first = new Target(f, f.over(losingReply(ClickHouseTransferRows.CompleteEvent, attempted)), Engines.Units)
      val source = new FrozenMemory(first.id, authority)
      run(first.importer.reserve(source.admit(first.importer)))
      val imported = verify(first.importer, source)
      val retired = retire(imported)
      val reply = run(first.importer.complete(imported, retired, None).attempt)
      assert(attempted.get())
      reply.left.foreach {
        case failure: TransferFailure => assertEquals(failure.code, Refusal.Interrupted)
        case other => throw other
      }
      val reopened = target(f).importer
      val complete = run(reopened.standing(Some(source.freeze))) match {
        case TargetStanding.Complete(c) => c
        case _ => fail("the completion did not commit")
      }
      assertEquals(complete.retirement, retired)
      assertEquals(complete.verified, imported)
      // A serving write moves the head; the decision stays the original event.
      f.storage().writing(_.put(EpochRow.row(ChronicleKinds.SecurityKey, 71L)))
      assertEquals(run(target(f).importer.complete(imported, retired, None)), complete)
      assertEquals(run(target(f).importer.standing(Some(source.freeze))), TargetStanding.Complete(complete): TargetStanding)
      // After the terminal decision a stale runner's next committing step is refused by type.
      refused(Refusal.WrongRetirement)(run(reopened.disable(source.cancel)))
      assertEquals(run(reopened.negativeDecision(source.freeze)), None)
    }}
  }
}
