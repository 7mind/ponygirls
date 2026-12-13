package chronicle.storage.mongodb

import cats.effect.IO
import cats.effect.std.Hotswap
import cats.effect.unsafe.implicits.global
import chronicle.{Config, Fixtures as Product, IndexProfileCatalog, OwnerReindexOutcome, SessionProjection, Wire}
import chronicle.api.OwnerReindexResult
import chronicle.storage.transfer.*
import chronicle.storage.transfer.Manifest.*
import chronicle.storage.transfer.{Fixtures as F, TransferPairSupport as Pair}
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import ponygirls.mongodb.{Doc, ServerSuite, TestDatabase}

final class MongoTransferWorkImportCohortsTest extends ServerSuite {
  import MongoTransfer.Step
  import MongoTransferRegistryImportFixtures.{refused, until}
  import MongoTransferWorkImportFixtures.capture

  private def fixture: (Config, F.Seed, Vector[Record.CohortRequest], Vector[Record.CohortMember]) = {
    val original = Product.config()
    val config = original.copy(users = original.users.take(2).zipWithIndex.map((user, n) => user.copy(enabled = n == 0)))
    val base = MongoTransferRegistryImportFixtures.basic(config)
    val account = config.users.head.id
    val admitted = base.copy(records = base.records ++ Vector(SessionProjection.headsNamespace, SessionProjection.piecesNamespace)
      .map(Record.AdmissionAccount(_, account)))
    val targets = base.records.collect { case r: Record.OwnerTarget => r }.sortBy(_.owner)(using textOrder)
    val id = UUID.randomUUID()
    val requests: Vector[Record.CohortRequest] = targets.zipWithIndex.map { (t, index) =>
      val profile = if (index == 0) "original, independent receipt profile " + "x" * (MongoTransferWorkCohortsCodec.ReceiptBytes - 512) else t.profile
      val result = OwnerReindexResult(id, profile, 3L, 1L, 2L, 5L)
      Record.CohortRequest(t.owner, id, t.profile, F.hash.hex, Value.SemanticJson(Wire.encode(OwnerReindexResult.codecJson, result)), F.now)
    }
    val members: Vector[Record.CohortMember] = requests.zipWithIndex.map { (r, index) =>
      Record.CohortMember(r.owner, id, UUID.randomUUID(), 1, Run(UUID.randomUUID(), UUID.randomUUID()), 7L,
        Some(UUID.randomUUID()), Option.when(index != 0)(UUID.randomUUID()), Option.when(index == 0)(UUID.randomUUID()))
    }
    (config, admitted, requests, members)
  }

  database.test("the default entrance imports immutable requests and their historical members, including after a lost member reply") { db =>
    val (config, base, requests, members) = fixture
    val seed = base.copy(records = base.records ++ requests ++ members)
    val first = members.head
    val stage = MongoTransferStage.collection.name
    val native = db.store()
    val armed = new AtomicBoolean(false)
    val cut = new MongoTransfer.Seam {
      override def after(step: Step): Unit =
        if (step == Step.Link && armed.compareAndSet(true, false)) throw TransferFailure(Refusal.Interrupted)
    }
    F.memory(seed, F.Options()).use { pair =>
      Hotswap.create[IO, MongoTransfer].use { handles =>
        val reopen = handles.swap(MongoTransferProtocolTest.open(db, seed, seam = cut))
        for {
          importer <- reopen
          slice <- capture(pair.source, importer, seed)
          staged <- Pair.copy(importer, slice, Pair.Single)
          stageBytes <- IO.blocking {
            val ids = Vector(requests.head, first).map(r => MongoTransferStage.id(key(r))).toSet
            db.rows(stage).filter(d => ids(d.getString("_id").getValue)).map(ContentRows.size).sum
          }
          before <- until(importer, pair.source, slice.reservation, Pair.Single, staged)(_.phase match {
            case Phase.Link(raw) =>
              val at = MongoTransferControl.position(raw)
              at.promoting && at.last == MongoTransferStage.id(key(requests.last))
            case _ => false
          })
          head <- IO.blocking(native.read(_.head))
          _ <- IO(armed.set(true))
          _ <- MongoTransferRegistryImportFixtures.measured(db, "cohort member unit including reads and lost reply", 1) {
            refused(importer.fill(slice.reservation, before, Pair.Single), Refusal.Interrupted)
          }
          fresh <- reopen
          receipt <- fresh.committed(slice.reservation, before.sequence).map(_.getOrElse(fail("member receipt missing")))
          progress <- fresh.journal(slice.reservation)
          replay <- fresh.fill(slice.reservation, before, Pair.Single)
          _ <- IO.blocking {
            assertEquals(progress, receipt.next)
            assertEquals(progress.sequence, before.sequence.next)
            assertEquals(replay, receipt)
            assertEquals(native.read(_.head), head + 1)
            assertEquals(db.rows(Rebuilds.members.name).map(Rebuilds.readMember).map(m => (m.owner, m.request, m.source)),
              Vector((first.owner, first.request, first.session)))
            val parent = db.rows(Rebuilds.requests.name).find(_.getString("_id").getValue == Rebuilds.requestKey(first.owner, first.request)).get
            val member = db.rows(Rebuilds.members.name).head
            val CommitEvidence.Mongo(_, NativeCost.Mongo(documents, entries, bytes)) = receipt.evidence: @unchecked
            println(s"cohort integrated cost: stage focus+parent $stageBytes BSON B; native parent ${ContentRows.size(parent)} BSON B; " +
              s"member ${ContentRows.size(member)} BSON B; committed $documents documents, $entries index entries, $bytes BSON B")
          }
          _ <- Pair.fill(fresh, slice.reservation, Pair.Single, progress)
          verifier <- reopen
          _ <- verifier.exporting(Pair.Wide)(ReadbackWitness.scan(slice.manifest, _, Pair.Wide))
          verified <- Pair.verify(verifier, slice, Pair.Single)
          retirement <- pair.source.retire(slice.reservation, verified)
          _ <- verifier.complete(verified, retirement, None)
          _ <- IO.blocking {
            val ordinary = new MongoStorage(native, config, IndexProfileCatalog.current(config), Limits.production, UnitSeam.none)
            val stored = requests.head
            val Value.SemanticJson(json) = stored.result: @unchecked
            val receipt = Wire.decode(OwnerReindexResult.codecJson, json)
            assertEquals(ordinary.reindex(stored.owner, stored.request, receipt.targetProfile, stored.selectionHash, true),
              OwnerReindexOutcome(receipt.requestId, receipt.targetProfile, receipt.heads, receipt.queued, receipt.alreadyCurrent, receipt.invalidatedClaims))
            val status = ordinary.reindex.status(stored.owner, stored.request)
            assertEquals((status.targetProfile, status.total, status.complete, status.superseded), (stored.targetProfile, 1L, 0L, 1L))
            assertEquals(db.rows(stage), Vector.empty)
            val parents = db.rows(Rebuilds.requests.name).map(Rebuilds.readRequest).map(r => r.owner -> r).toMap
            assertEquals(parents.keySet, requests.map(_.owner).toSet)
            val id = Rebuilds.memberKey(Rebuilds.requestKey(first.owner, first.request), first.session)
            native.write { unit =>
              val row = Rebuilds.members.in(unit).get(id).get
              row.put("requestKey", Doc.text(parents(requests.last.owner).id))
              Rebuilds.members.in(unit).put(row)
            }
          }
          corrupt <- reopen
          error <- refused(corrupt.exporting(Pair.Single)(ReadbackWitness.scan(slice.manifest, _, Pair.Single)), Refusal.InvalidRecord)
          _ <- IO(assertEquals((error.kind, error.range), (Some(first.kind), Some(rangeOf(key(first))))))
        } yield ()
      }
    }.unsafeRunSync()
  }

  private def rejects(db: TestDatabase, seed: F.Seed, focus: Record, code: Refusal): Unit =
    F.memory(seed, F.Options()).use { pair => MongoTransferProtocolTest.open(db, seed).use { importer => for {
      before <- Pair.pristine(importer)
      slice <- capture(pair.source, importer, seed)
      error <- refused(pair.source.exporting(Pair.Single)(importer.preflight(slice.reservation, slice.manifest, _)), code)
      after <- Pair.pristine(importer)
      _ <- IO {
        assertEquals((error.kind, error.range), (Some(focus.kind), Some(rangeOf(key(focus)))))
        assertEquals(after, before)
      }
    } yield () } }.unsafeRunSync()

  database.test("a native run alias across owners and pages refuses the whole transfer before reserve") { db =>
    val (_, base, requests, members) = fixture
    val id = UUID.randomUUID()
    val other = requests.last.copy(request = id, result = Value.SemanticJson(Wire.encode(OwnerReindexResult.codecJson,
      OwnerReindexResult(id, requests.last.targetProfile, 1L, 1L, 0L, 0L))))
    val later = members.last.copy(request = id, run = members.head.run)
    rejects(db, base.copy(records = base.records ++ Vector(requests.head, other, members.head, later)), later, Refusal.Duplicate)
  }

  database.test("an oversized semantic receipt is refused before reserve") { db =>
    val (_, base, requests, _) = fixture
    val first = requests.head
    val result = OwnerReindexResult(first.request, "x" * MongoTransferWorkCohortsCodec.ReceiptBytes, 1L, 1L, 0L, 0L)
    val row = first.copy(result = Value.SemanticJson(Wire.encode(OwnerReindexResult.codecJson, result)))
    rejects(db, base.copy(records = base.records :+ row), row, Refusal.Limit)
  }
}
