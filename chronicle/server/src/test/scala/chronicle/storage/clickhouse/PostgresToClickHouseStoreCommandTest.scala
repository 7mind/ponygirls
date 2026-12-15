package chronicle.storage.clickhouse

import cats.syntax.all.*
import chronicle.*
import chronicle.PublicationFixtures.{context, request as ingestion}
import chronicle.storage.clickhouse.StoreCommand.*
import chronicle.storage.transfer.*
import chronicle.storage.transfer.Manifest.{Kind as Logical, Wire as _, *}
import io.circe.Json
import scala.concurrent.duration.*

/** The operator command of the store transfer for an archive in the ordinary placement, rehearsed end to end from a real
  * owned PostgreSQL to a real owned ClickHouse: `TransferCommand.execute` with a test release that registers the actual
  * adapter (`TransferCommand.shipped` stays empty and refuses the same configuration). Every positive claim is read back
  * on fresh connections of both databases after the command ended, and through the product reads of each; the command's
  * own lines only tell which invocation ended how. Success of a case means that the history happened on this fixture, not
  * that ClickHouse is ready to release. */
final class PostgresToClickHouseStoreCommandTest extends munit.FunSuite {
  // Set by the coordinator at the merge (owner's rule Q626: three times the largest completed time, rounded up to
  // 15 s). The slower of the two cases completed in 280.6 s (14 Dec, host load 27 to 26).
  override val munitTimeout: Duration = 855.seconds

  test("an undisturbed run moves a product-written archive to ClickHouse; the shipped release refuses the same configuration") {
    timed("run") { inWorld { w =>
      val h = w.history()
      assert(h.facts.users.exists((_, login, _, credential) => login.nonEmpty || credential.nonEmpty), "no user of the source has a login or a credential")
      // The shipped release, for the very configuration that succeeds below: refused before anything is frozen or opened.
      val before = w.tables()
      same(before, Vector.empty)
      w.refused(w.invoke("run", via = TransferCommand.shipped), Refusal.NotReady)
      same(w.sourceNow(), SourceStanding.Active(w.archive))
      same(w.tables(), before)
      same(w.opened.get(), 0)
      w.targetNow(None) match {
        case TargetStanding.Empty(_) => ()
        case other => fail(s"the target is not pristine: ${show(other)}")
      }
      same(w.tables(), before)

      val done = w.invoke("run")
      same((done.code, done.out.size), (0, 1), done.text)
      val phases = phasesOf(done)
      println(s"  phases: ${phases.mkString(", ")}")
      assert(inOrder(phases, List("Inspect", "Freeze", "Seal", "Preflight", "Reserve", "Copy", "Readback", "Verify", "Retire", "Complete")) && !phases.contains("Handoff"), phases.toString)
      // The importer that observed the target is the one the command used: one opening for the invocation.
      same(w.opened.get(), 1)
      val (r, c) = w.decision()
      assert(done.out.head.contains(r.reservation.root.hex))
      w.sanitized(done)
      println(s"  sealed: ${done.sealedLine.getOrElse("none")}; physical rows/bytes (active parts): ${w.footprint()}; native units:\n    ${w.measure.summary}")

      // The product's own reads of the target, on a fresh store, answer what the source's product answered before the freeze.
      w.importedEqual(h)
      same(w.pgFacts(), h.facts)
      // The source cannot be written to after its retirement.
      w.sourceWriteRefused()
      same(w.sourceNow(), SourceStanding.Retired(r))

      // The same decision is told again by resume (no second step), and a cancel after it and a reused identifier are refused.
      val head = w.head()
      val again = w.invoke("resume")
      same((again.code, again.out.size), (0, 1), again.text)
      assert(again.out.head.contains(r.reservation.root.hex))
      same(w.decision(), (r, c))
      same(w.head(), head)
      w.refused(w.invoke("cancel"), Refusal.WrongRetirement)
      w.refused(w.invoke("run"), Refusal.SourceChanged)
      same(w.decision(), (r, c))
      same(w.head(), head)
      assert(names(w.scratch).subsetOf(Set("lock")))
      w.sanitized(again)
    } }
  }

  test("an interrupted run loses the reply of a copy unit; a wrong policy and a wrong target are refused, and the exact resume continues the saved progress to Complete") {
    timed("interrupted run and resume") { inWorld { w =>
      val h = w.history()
      w.hooks.afterCommit = (unit, _) => if (unit.expected.sequence.value == 2L) throw TransferFailure(Refusal.Interrupted)
      val first = w.invoke("run")
      // The lost reply is an unknown outcome of the unit in progress, and is said so: neither a refusal nor a success.
      same((first.code, first.out.isEmpty, first.unknown, first.refusal), (1, true, true, None), first.text)
      w.hooks.afterCommit = (_, _) => ()
      w.sanitized(first)

      // After the interruption: the source is Frozen under this request, the target Reserved with the three committed units.
      val SourceStanding.Frozen(frozen) = w.sourceNow(): @unchecked
      same(frozen.request.id, w.id)
      val TargetStanding.Reserved(reservation, progress) = w.targetNow(Some(frozen)): @unchecked
      same(reservation.frozen, frozen)
      same(progress.sequence.value, 3L)
      w.report("after the lost reply", Some(frozen))
      w.sourceWriteRefused()
      def entries(): Vector[Option[JournalEntry]] = w.native(Some(frozen))(n => (0L to 3L).toVector.traverse(i => n.committed(reservation, Sequence(i))))
      val journal = entries()
      // The lost unit's own receipt is there, and nothing after it: the lost reply was not answered by a second step.
      assert(journal.take(3).forall(_.nonEmpty) && journal(3).isEmpty, journal.toString)
      val head = w.head()
      val receipts = w.ledger()
      val opens = w.opened.get()

      // Another policy, then another target: each refused, nothing reserved, retired or advanced.
      val policy = w.invoke("resume", TransferCommandTestInputs.put(w.json, "indexing", Json.obj("defaultEnabled" -> Json.fromBoolean(!w.cfg.indexingPolicy.defaultEnabled))))
      w.refused(policy, Refusal.Deployment)
      same(w.opened.get(), opens)
      ClickHouseFixture { other =>
        val untouched = w.tables(other)
        val elsewhere = w.invoke("resume", w.jsonFor(other.db.endpoint))
        w.refused(elsewhere, Refusal.TargetChanged)
        // The other database was only looked at: no genesis was installed in it.
        same(w.tables(other), untouched)
        w.sanitized(elsewhere)
      }
      same(w.head(), head)
      same(w.ledger(), receipts)
      same(w.sourceNow(), SourceStanding.Frozen(frozen))
      same(w.targetNow(Some(frozen)), TargetStanding.Reserved(reservation, progress))

      // The exact resume carries the copy, the link and the fill, reads back and verifies; the reply of the verification is lost.
      w.hooks.afterVerify = _ => throw TransferFailure(Refusal.Interrupted)
      val verifying = w.invoke("resume")
      same((verifying.code, verifying.out.isEmpty, verifying.unknown, verifying.refusal), (1, true, true, None), verifying.text)
      w.hooks.afterVerify = _ => ()
      // A resume does not freeze again and does not reserve again.
      val cut = phasesOf(verifying)
      println(s"  phases of the first resume: ${cut.mkString(", ")}")
      assert(inOrder(cut, List("Inspect", "Seal", "Copy", "Link", "Fill", "Readback", "Verify")) && !cut.exists(Set("Freeze", "Preflight", "Reserve", "Retire", "Complete")), cut.toString)
      // The target now stands Verified at heads of its own, the source still Frozen and fenced; the lost reply was not answered twice.
      val TargetStanding.Verified(verified) = w.targetNow(Some(frozen)): @unchecked
      same(verified.reservation, reservation)
      assert(verified.readHead.generation < verified.verifiedHead.generation)
      same(w.sourceNow(), SourceStanding.Frozen(frozen))
      w.report("after the lost reply of the verification", Some(frozen))
      same((w.ledger().contains("ch.transfer.verified"), w.ledger().contains("ch.transfer.complete")), (true, false))
      w.sourceWriteRefused()
      val verifiedHead = w.head()
      assert(verifiedHead == verified.verifiedHead.generation, s"$verifiedHead ${verified.verifiedHead.generation}")

      val done = w.invoke("resume")
      same((done.code, done.out.size), (0, 1), done.text)
      val phases = phasesOf(done)
      println(s"  phases of the second resume: ${phases.mkString(", ")}")
      // The verification that was made is the one the decision rests on: it is retired and completed, not read back again.
      assert(inOrder(phases, List("Inspect", "Retire", "Complete")) && !phases.exists(Set("Seal", "Copy", "Link", "Fill", "Readback", "Verify")), phases.toString)
      val (r, c) = w.decision()
      same(r.reservation, reservation)
      same(r.verified, verified)
      same(c.retirement.reservation, reservation)
      assert(done.out.head.contains(reservation.root.hex))
      // The units that the interruption left are the ones the decision rests on.
      same(entries().take(3), journal.take(3))
      println(s"  native units after the resumes:\n    ${w.measure.summary}")
      w.importedEqual(h)
      w.sourceWriteRefused()
      assert(names(w.scratch).subsetOf(Set("lock")))
      w.sanitized(policy, verifying, done)
    } }
  }
}

/** The decisions that do not complete: a changed target value that must prevent verification, a cancel before retirement, and
  * the archive just over the importer's bound. Each history is a small one of its own. */
final class PostgresToClickHouseStoreCommandCancelTest extends munit.FunSuite {
  // Set by the coordinator at the merge (owner's rule Q626: three times the largest completed time, rounded up to
  // 15 s). The slowest of the three cases completed in 337.7 s (14 Dec, host load 19 to 39).
  override val munitTimeout: Duration = 1020.seconds

  test("a target value changed at Ready is refused by the readback: nothing is verified or retired, and the restored values pass the readback but not the verification") {
    timed("changed value at Ready") { inWorld { w =>
      val h = w.history()
      w.hooks.afterFill = entry => if (entry.next.phase == Phase.Ready) throw TransferFailure(Refusal.Interrupted)
      val first = w.invoke("run")
      same((first.code, first.unknown, first.refusal), (1, true, None), first.text)
      w.hooks.afterFill = _ => ()
      val SourceStanding.Frozen(frozen) = w.sourceNow(): @unchecked
      val TargetStanding.Reserved(reservation, progress) = w.targetNow(Some(frozen)): @unchecked
      same(progress.phase, Phase.Ready)
      w.report("at Ready", Some(frozen))
      val original = w.storedUser().getOrElse(throw new AssertionError("the target holds no row of the user"))
      // The value the source knows is the value the target holds before the change.
      same(original.enabled, w.sourceEnabled())

      // What a refused comparison leaves: the source Frozen, the target at the same Ready, nothing verified, retired or
      // completed, and nothing written by the product.
      def refusedAndUnmoved(code: Refusal, kind: Logical): Ran = {
        val planted = w.head()
        val receipts = w.ledger()
        val ran = w.invoke("resume")
        w.refused(ran, code)
        same(ran.kind, Some(kind.toString))
        // it is the readback that refuses, and it names the record
        same(ran.phaseAtRefusal, Some("Readback"))
        assert(ran.range.nonEmpty, ran)
        println(s"  the readback refused the changed value: code ${ran.refusal.get}, kind ${ran.kind.get}, range ${ran.range}")
        same(w.sourceNow(), SourceStanding.Frozen(frozen))
        same(w.targetNow(Some(frozen)), TargetStanding.Reserved(reservation, progress))
        same(w.head(), planted)
        same(w.ledger(), receipts)
        assert(!w.ledger().contains("ch.transfer.verified") && !w.ledger().contains("ch.transfer.complete"))
        w.sourceWriteRefused()
        w.sanitized(ran)
        ran
      }

      // 1. A changed stored credential, in the store's own stored form, planted by an independent engine and read back before the
      //    product is called: the comparison of the whole manifest refuses it, at its kind.
      val changed = original.credential + "-changed"
      w.plantCredential(changed)
      same(w.storedUser().map(_.credential), Some(changed))
      refusedAndUnmoved(Refusal.ManifestMismatch, Logical.User)
      w.plantCredential(original.credential)
      same(w.storedUser(), Some(original))

      // 2. A changed enabled flag of the same user, whose source value is known: refused at the readback as well, here by the family
      //    of search admission that the flag derives (the stored link of the account), which the readback checks beside the manifest.
      w.plantEnabled(!original.enabled)
      same(w.storedUser().map(_.enabled), Some(!original.enabled))
      refusedAndUnmoved(Refusal.MissingLink, Logical.AdmissionAccount)
      w.plantEnabled(original.enabled)
      same(w.storedUser(), Some(original))

      // 3. The exact values again: the readback now passes (the refusals were of the values), and the verification is refused all the same, as
      //    typed occupancy, because the target holds control rows that its own importer did not write. Nothing is verified or retired.
      val planted = w.head()
      val receipts = w.ledger()
      val exact = w.invoke("resume")
      w.refused(exact, Refusal.TargetOccupied)
      same(exact.phaseAtRefusal, Some("Verify"))
      assert(inOrder(phasesOf(exact), List("Inspect", "Seal", "Readback", "Verify")), phasesOf(exact).toString)
      same(w.sourceNow(), SourceStanding.Frozen(frozen))
      same(w.targetNow(Some(frozen)), TargetStanding.Reserved(reservation, progress))
      same(w.head(), planted)
      same(w.ledger(), receipts)
      w.sourceWriteRefused()
      w.report("after the exact values were restored", Some(frozen))
      w.sanitized(first, exact)
      assert(h.imported.nonEmpty)
    } }
  }

  test("a cancel after a reservation disables the target and thaws the source; its replay, the old request and a stale import change nothing") {
    timed("cancel after reservation") { inWorld { w =>
      val h = w.history()
      var stale: Option[ImportUnit] = None
      w.hooks.afterCommit = (unit, _) => { stale = Some(unit); if (unit.expected.sequence.value == 1L) throw TransferFailure(Refusal.Interrupted) }
      val first = w.invoke("run")
      same((first.code, first.unknown, first.refusal), (1, true, None), first.text)
      w.hooks.afterCommit = (_, _) => ()
      val SourceStanding.Frozen(frozen) = w.sourceNow(): @unchecked
      val TargetStanding.Reserved(reservation, progress) = w.targetNow(Some(frozen)): @unchecked
      same(progress.sequence.value, 2L)
      w.report("before the cancel", Some(frozen))
      val unit = stale.getOrElse(throw new AssertionError("no unit was committed"))

      val cancelled = w.invoke("cancel")
      same((cancelled.code, cancelled.out.size), (0, 1), cancelled.text)
      w.sanitized(first, cancelled)
      // The source: Active again, with the closed cancellation that names this frozen request.
      same(w.sourceNow(), SourceStanding.Active(w.archive))
      val evidence = w.evidenceNow()
      same(evidence.standing, SourceStanding.Active(w.archive))
      val closed = evidence.cancellation.getOrElse(throw new AssertionError("no closed cancellation"))
      same(closed.negative.cancelling.frozen, frozen)
      same(evidence.handoff, None)
      // The target: the negative, which is the same decision, and no verification or completion.
      val (standing, negative) = w.native(Some(frozen))(n => cats.effect.IO.both(n.standing(Some(w.id)), n.negativeDecision(w.id)))
      same(negative, Some(closed.negative))
      same(standing, TargetStanding.Disabled(closed.negative.disabled))
      val receipts = w.ledger()
      same((receipts.contains("ch.transfer.negative"), receipts.contains("ch.transfer.verified"), receipts.contains("ch.transfer.complete")), (true, false, false), receipts)
      val head = w.head()
      w.report("after the cancel", Some(frozen))

      // Replay after every resource closed: the same terminal decision, no new write anywhere.
      val replay = w.invoke("cancel")
      same((replay.code, replay.out.size), (0, 1), replay.text)
      same(w.evidenceNow(), evidence)
      same(w.head(), head)
      // The old request and its freeze identifier win nothing, and the stale unit of the reservation is refused as Disabled.
      w.refused(w.invoke("run"), Refusal.SourceChanged)
      w.refused(w.invoke("resume"), Refusal.SourceChanged)
      val late = w.native(Some(frozen))(n => n.commit(unit).attempt)
      assert(late.swap.exists { case e: TransferFailure => e.code == Refusal.Disabled; case _ => false }, s"the stale unit was not refused as Disabled: $late")
      same(w.head(), head)
      same(w.evidenceNow(), evidence)
      same(w.targetNow(Some(frozen)), standing)
      // The source admits a new ordinary write again, and nothing of the target moved.
      val written = new PostgresArchive(w.db, w.cfg).ingest(w.owner, ingestion(List(context(0))))
      same(new PostgresArchive(w.db, w.cfg).session(w.owner, written.sessionId).id, written.sessionId)
      same(w.sourceNow(), SourceStanding.Active(w.archive))
      same(w.head(), head)
      assert(names(w.scratch).subsetOf(Set("lock")))
      same(reservation.frozen, frozen)
      assert(h.imported.nonEmpty)
      w.sanitized(replay)
    } }
  }

  test("an archive one keyed record over the importer's bound is refused whole at the preflight, with the source frozen and cancellable and the target pristine") {
    timed("just over the bound") { inWorld { w =>
      val pg = new PostgresArchive(w.db, w.cfg, RevisionLayoutPolicy.Epochs)
      pg.ingest(w.owner, ingestion(List.tabulate(5)(context)))
      pg.ingest(w.owner, ingestion(List.tabulate(4)(context)))
      val before = w.tables()
      val over = w.invoke("run")
      w.refused(over, Refusal.Limit)
      same(over.kind, Some(Logical.RecordKey.toString))
      assert(over.range.exists(_.toIntOption.nonEmpty), over.text)
      println(s"  just over the bound (nine keyed records): code ${over.refusal.get}, kind ${over.kind.get}, range ${over.range.get}; sealed ${over.sealedLine}")
      val SourceStanding.Frozen(frozen) = w.sourceNow(): @unchecked
      // Whole: the target holds nothing of the archive, no reservation and no genesis.
      w.targetNow(None) match {
        case TargetStanding.Empty(_) => ()
        case other => fail(s"the target is not pristine: ${show(other)}")
      }
      same(w.tables(), before)
      same(w.head(), 0L)
      same(w.ledger(), Map.empty[String, Long])
      w.sourceWriteRefused()
      w.sanitized(over)

      // The refusal left the source cancellable.
      val cancelled = w.invoke("cancel")
      same((cancelled.code, cancelled.out.size), (0, 1), cancelled.text)
      same(w.sourceNow(), SourceStanding.Active(w.archive))
      val closed = w.evidenceNow().cancellation.getOrElse(throw new AssertionError("no closed cancellation"))
      same(closed.negative.cancelling.frozen, frozen)
      same(w.targetNow(Some(frozen)), TargetStanding.Disabled(closed.negative.disabled))
      w.report("after the cancel", Some(frozen))
      w.sanitized(cancelled)
    } }
  }
}

/** A lost Complete reply, and the recovery of the decision. */
final class PostgresToClickHouseStoreCommandRecoveryTest extends munit.FunSuite {
  // Set by the coordinator at the merge (owner's rule Q626: three times the largest completed time, rounded up to
  // 15 s). The one case completed in 298.9 s (14 Dec, host load 47 to 31).
  override val munitTimeout: Duration = 900.seconds

  test("a lost Complete reply is an unknown outcome; after a serving write the resume tells the original decision, and cancel cannot thaw the retired source") {
    timed("lost Complete") { inWorld { w =>
      val h = w.history()
      w.hooks.afterComplete = () => throw TransferFailure(Refusal.Interrupted)
      val lost = w.invoke("run")
      same((lost.code, lost.out.isEmpty, lost.unknown, lost.refusal), (1, true, true, None), lost.text)
      w.hooks.afterComplete = () => ()
      w.sanitized(lost)

      // Independently: the source is Retired and the target Complete, though the command reported neither.
      val (r, c) = w.decision()
      w.importedEqual(h)
      w.sourceWriteRefused()
      val completed = w.head()
      // Serving on the target: an ordinary write of the ClickHouse product advances the head.
      val ordinary = w.serving()
      val written = ordinary.ingest(w.owner, ingestion(List(context(0), context(1))))
      val serving = w.head()
      assert(serving > completed, "the serving write did not advance the head")
      val info = w.serving().session(w.owner, written.sessionId)
      same(info.id, written.sessionId)

      val again = w.invoke("resume")
      same((again.code, again.out.size), (0, 1), again.text)
      assert(again.out.head.contains(r.reservation.root.hex))
      // The decision is the original event: the same Complete, whatever the rows say today; and the serving write is intact.
      same(w.decision(), (r, c))
      same(w.head(), serving)
      same(w.serving().session(w.owner, written.sessionId), info)
      w.refused(w.invoke("cancel"), Refusal.WrongRetirement)
      w.refused(w.invoke("run"), Refusal.SourceChanged)
      same(w.sourceNow(), SourceStanding.Retired(r))
      same(w.head(), serving)
      same(w.decision(), (r, c))
      w.importedEqual(h)
      assert(names(w.scratch).subsetOf(Set("lock")))
      w.sanitized(again)
    } }
  }
}
