package chronicle.storage.mongodb

import cats.effect.IO
import cats.syntax.all.*
import cats.effect.unsafe.implicits.global
import chronicle.storage.files.RootBinding
import chronicle.storage.transfer.*
import chronicle.storage.transfer.Manifest.*
import chronicle.storage.transfer.{Fixtures as TransferFixtures}
import com.mongodb.client.MongoClients
import com.mongodb.client.model.{Filters, Updates}
import java.nio.ByteBuffer
import java.nio.file.{Files, Path}
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import org.bson.{BsonDocument, RawBsonDocument}
import org.bson.codecs.BsonDocumentCodec
import ponygirls.mongodb.{Doc, ServerSuite, TestDatabase}
import scala.jdk.CollectionConverters.*
import scala.util.Using
import MongoTransferProtocolTest.{defaultSeed, deployment, open, prepare, Single}

/** The completion of a transfer whose archive bytes lie in a directory: the exact hand-off is required and kept as one
  * field of the control document the Complete replaces. Nothing here admits such an archive: the ordinary preflight
  * still refuses it, and no directory is opened.
  *
  * FIXTURE-ONLY ASSUMPTION: a Files standing cannot be reached (preflight refuses its placement). `plant` rewrites the
  * stored Store Verified standing of a real run, in one write unit, into a Files Verified one: the reservation carries
  * a Files placement, the anchor carries that reservation's binding, and the verified head is a real later head of the
  * database. The catalogue, declaration, admitted bounds and certificates are the real run's. It is read back through
  * a client of the fixture's own before the product is called. Every Complete below is produced by the product. A
  * field removed or added by hand in `damage` is fault injection; the guarantee is the trusted service UID. */
final class MongoTransferHandoffTest extends ServerSuite {
  import MongoTransfer.Step

  private val root: RootBinding = TransferFixtures.fileRoot
  private val ControlId = "target"

  private def load = Files.readString(Path.of("/proc/loadavg")).takeWhile(_ != ' ')
  private def timed[A](name: String)(body: => A): A = {
    val before = load; val started = System.nanoTime()
    try body finally println(f"handoff MongoDB case '$name' completed in ${(System.nanoTime() - started) / 1e9}%.1f s, load $before -> $load")
  }
  private def expect(io: IO[?], code: Refusal): IO[Unit] = io.attempt.map {
    case Left(error: TransferFailure) => assertEquals(error.code, code)
    case Left(error) => throw error
    case Right(_) => fail(s"expected $code")
  }
  private def losing(at: Step): MongoTransfer.Seam = new MongoTransfer.Seam {
    private val once = new AtomicBoolean(false)
    override def after(step: Step): Unit = if (step == at && once.compareAndSet(false, true)) throw TransferFailure(Refusal.Interrupted)
  }

  private def nextCopy(source: StoreRetirement, r: Reservation, progress: Progress): IO[ImportUnit] = progress.phase match {
    case Phase.Copy(kind, after) => source.exporting(Single)(_.page(kind, after)).map(ImportUnit.prepare(r, progress, _, Single))
    case _ => IO.raiseError(new AssertionError("not copying"))
  }
  private def copyAll(source: StoreRetirement, target: StoreImport, r: Reservation, at: Progress): IO[Progress] = at.phase match {
    case Phase.Copy(_, _) => nextCopy(source, r, at).flatMap(target.commit).flatMap(e => IO.defer(copyAll(source, target, r, e.next)))
    case _ => IO.pure(at)
  }
  private def fillAll(target: StoreImport, r: Reservation, at: Progress): IO[Progress] = at.phase match {
    case Phase.Ready => IO.pure(at)
    case _ => target.fill(r, at, Single).flatMap(e => IO.defer(fillAll(target, r, e.next)))
  }
  /** The product's own run of a Store archive to its Verified standing. */
  private def toVerified(db: TestDatabase): IO[Verified] = TransferFixtures.memory(defaultSeed, TransferFixtures.Options()).use { pair =>
    open(db).use { target => for {
      prepared <- prepare(pair.source, target, defaultSeed)
      (r, manifest) = prepared
      admission <- pair.source.exporting(Single)(target.preflight(r, manifest, _))
      _ <- target.reserve(admission)
      _ <- copyAll(pair.source, target, r, Progress.Initial).flatMap(fillAll(target, r, _))
      witness <- target.exporting(Single)(ReadbackWitness.scan(manifest, _, Single))
      verified <- target.verifyAt(r, witness)
    } yield verified }
  }

  private def control(db: TestDatabase): BsonDocument = db.rows(MongoTransferJournal.control.name).find(_.getString("_id").getValue == ControlId).get
  private def size(doc: BsonDocument): Int = new RawBsonDocument(doc, new BsonDocumentCodec()).getByteBuffer.remaining()
  private def damage(db: TestDatabase)(change: org.bson.conversions.Bson): Unit = Using.resource(MongoClients.create(db.server.uri)) { client =>
    client.getDatabase(db.name).getCollection(MongoTransferJournal.control.name).updateOne(Filters.eq("_id", ControlId), change)
  }

  /** Everything a refused completion must leave as it was. */
  private final case class Seen(control: BsonDocument, collections: Map[String, Vector[BsonDocument]], head: Long)
  private def seen(db: TestDatabase): Seen = Seen(control(db), Vector(MongoTransferJournal.control, MongoTransferJournal.anchor,
    MongoTransferJournal.journal, Layout.collection).map(c => c.name -> db.rows(c.name)).toMap, db.store().read(_.head))

  /** The Files Verified standing: see the fixture-only assumption above. */
  private def plant(db: TestDatabase, store: Verified): Verified = {
    val old = store.reservation
    val files = Placement.Files(root)
    val reservation = Reservation(Frozen(FreezeRequest(old.id, old.target, files), old.frozen.header.copy(placement = files)), old.root)
    val nonce = UUID.randomUUID()
    val verified = db.store().write { unit =>
      val held = MongoTransferJournal.current(unit).get
      val head = NativeHead(old.target, Math.incrementExact(unit.head),
        ByteBuffer.allocate(16).putLong(nonce.getMostSignificantBits).putLong(nonce.getLeastSignificantBits).array().toVector)
      unit.admit(3, 3)
      val next = held.copy(reservation = reservation, verifiedAt = Some(head), head = head)
      MongoTransferJournal.put(unit, next)
      MongoTransferJournal.anchor.in(unit).put(Doc("_id" -> Doc.text(ControlId), "binding" -> Doc.bytes(reservation.binding.bytes.toArray)))
      next.verified
    }
    assertEquals(verified.readHead, store.readHead)
    // Read back by the fixture's own client, not by the journal that wrote it.
    val doc = control(db)
    assertEquals(doc.getString("mode").getValue, "Verified")
    val placement = doc.getDocument("source").getDocument("placement")
    assertEquals((placement.getInt32("version").getValue, placement.getString("archive").getValue, placement.getString("nonce").getValue,
      placement.getInt64("device").getValue, placement.getInt64("inode").getValue), (root.version, root.archive.toString, root.nonce.toString, root.device, root.inode))
    assertEquals(doc.getDocument("head").getInt64("generation").getValue, db.store().read(_.head))
    assertEquals(doc.getDocument("head").getBinary("nonce").getData.toVector, verified.verifiedHead.token)
    assertEquals(doc.getDocument("verified").getBinary("nonce").getData.toVector, verified.verifiedHead.token)
    assertEquals(doc.getDocument("inspected").getInt64("generation").getValue, store.readHead.generation)
    assertEquals(db.rows(MongoTransferJournal.anchor.name).map(_.getBinary("binding").getData.toVector), Vector(verified.reservation.binding.bytes))
    assert(!doc.containsKey("handoff"))
    verified
  }
  private def retirementOf(v: Verified): Retirement = Retirement(v.reservation, v, UUID.randomUUID())

  database.test("a Files Verified completes only with its exact hand-off, which becomes one field of the control document") { db =>
    timed("exact hand-off") {
      val v = plant(db, toVerified(db).unsafeRunSync())
      val ret = retirementOf(v)
      val exact = RootAuthority.handoff(root, ret)
      val before = seen(db)
      assert(before.collections(Layout.collection.name).isEmpty)
      open(db).use { t => for {
        _ <- expect(t.complete(v, ret, Some(exact.copy(transition = UUID.randomUUID()))), Refusal.RootAuthority)
        _ <- expect(t.complete(v, ret, None), Refusal.RootAuthority)
        _ <- expect(t.complete(v, ret.copy(transition = UUID.randomUUID()), Some(exact)), Refusal.RootAuthority)
        _ <- expect(t.complete(v, ret.copy(reservation = v.reservation.copy(root = Digest.hash(Vector.empty))), Some(exact)), Refusal.WrongRetirement)
        _ <- IO(assertEquals(seen(db), before))
        started = System.nanoTime()
        done <- t.complete(v, ret, Some(exact))
        elapsed = (System.nanoTime() - started) / 1e6
        _ <- IO {
          val after = seen(db)
          assertEquals(done.handoff, Some(exact))
          assertEquals((done.verified, done.retirement), (v, ret))
          assertEquals(done.head.generation, v.verifiedHead.generation + 1L)
          assertEquals(after.head, done.head.generation)
          assertEquals(after.control.getString("mode").getValue, "Complete")
          assertEquals(after.control.getString("handoff").getValue, exact.transition.toString)
          assertEquals(after.control.getDocument("head").getBinary("nonce").getData.toVector, done.head.token)
          assertEquals(after.control.keySet.asScala.toSet, before.control.keySet.asScala.toSet + "handoff")
          // No other document, key or collection: the field joins the replacement of the existing control document.
          Vector(MongoTransferJournal.control, MongoTransferJournal.anchor, MongoTransferJournal.journal).foreach { c =>
            assertEquals(after.collections(c.name).map(_.get("_id")), before.collections(c.name).map(_.get("_id")))
          }
          assertEquals(after.collections(MongoTransferJournal.anchor.name), before.collections(MongoTransferJournal.anchor.name))
          assertEquals(after.collections(Layout.collection.name).size, 1)
          println(f"handoff MongoDB Files complete: control bson ${size(before.control)} -> ${size(after.control)} bytes (admitted 3 documents, 3 keys; document bound ${ponygirls.mongodb.MongoStore.DocumentBytes}), decision $elapsed%.1f ms")
        }
      } yield () }.unsafeRunSync()
    }
  }

  database.test("a Files Verified is not completed past a changed deployment or a moved head") { db =>
    timed("deployment and head") {
      val v = plant(db, toVerified(db).unsafeRunSync())
      val ret = retirementOf(v)
      val exact = RootAuthority.handoff(root, ret)
      val before = seen(db)
      val dep = deployment(defaultSeed)
      val other = Digest.hash(utf8("another"))
      val changed = Vector(
        "layout" -> (dep.copy(sourceLayouts = Set(99)), Single, Refusal.SourceLayout),
        "accounts" -> (dep.copy(accounts = other), Single, Refusal.AccountKey),
        "declaration" -> (dep.copy(declaration = other), Single, Refusal.Deployment),
        "adoption" -> (dep.copy(adoption = other), Single, Refusal.Deployment),
        "policy" -> (dep.copy(policy = other), Single, Refusal.Deployment),
        "indexing" -> (dep.copy(indexingDefault = !dep.indexingDefault), Single, Refusal.Deployment),
        "account key" -> (dep.copy(accountKeyId = Some("another")), Single, Refusal.AccountKey),
        "bounds" -> (dep, Bounds(2, Single.bytes), Refusal.Deployment))
      (for {
        _ <- changed.traverse_ { case (_, (config, bounds, code)) =>
          MongoTransfer.open(db.endpoint, ServerSuite.Limits, config, bounds).use(t => expect(t.complete(v, ret, Some(exact)), code))
        }
        _ <- IO(assertEquals(seen(db), before))
        // The catalogue is intact here: the head alone moves past the Verified standing.
        _ <- IO.blocking(db.store().write(_.in("after_verified").insert(Doc("_id" -> Doc.text("moved")))))
        _ <- open(db).use(t => expect(t.complete(v, ret, Some(exact)), Refusal.TargetChanged))
        _ <- IO {
          val after = seen(db)
          assertEquals(after.control, before.control)
          assertEquals(after.collections, before.collections)
          assertEquals(after.head, before.head + 1L)
        }
      } yield ()).unsafeRunSync()
    }
  }

  database.test("a Files Verified is not completed after its catalogue was damaged") { db =>
    timed("catalogue") {
      val v = plant(db, toVerified(db).unsafeRunSync())
      val ret = retirementOf(v)
      val exact = RootAuthority.handoff(root, ret)
      val before = seen(db)
      (for {
        _ <- IO.blocking(Using.resource(MongoClients.create(db.server.uri))(_.getDatabase(db.name).getCollection(Users.collection.name).drop()))
        _ <- open(db).use(t => expect(t.complete(v, ret, Some(exact)), Refusal.TargetChanged))
        _ <- IO {
          val after = seen(db)
          assertEquals(after.control, before.control)
          assertEquals(after.collections, before.collections)
          assertEquals(after.head, before.head)
        }
      } yield ()).unsafeRunSync()
    }
  }

  database.test("a lost Files Complete replays exactly after the head moved; a changed argument or a missing field is refused") { db =>
    timed("lost reply") {
      val v = plant(db, toVerified(db).unsafeRunSync())
      val ret = retirementOf(v)
      val exact = RootAuthority.handoff(root, ret)
      val other = ret.copy(transition = UUID.randomUUID())
      (for {
        _ <- open(db, seam = losing(Step.Complete)).use(t => expect(t.complete(v, ret, Some(exact)), Refusal.Interrupted))
        stored <- open(db).use(_.standing(Some(v.reservation.id)))
        c = stored match { case TargetStanding.Complete(c) => c; case unexpected => fail(s"expected the committed Complete, got $unexpected") }
        _ <- IO {
          assertEquals(c.handoff, Some(exact))
          assertEquals((c.verified, c.retirement), (v, ret))
          assertEquals(control(db).getString("handoff").getValue, exact.transition.toString)
        }
        _ <- IO.blocking(db.store().write(_.in("after_completion").insert(Doc("_id" -> Doc.text("serving")))))
        _ <- open(db).use { t => for {
          before <- IO(seen(db))
          again <- t.complete(v, ret, Some(exact))
          _ <- IO {
            assertEquals(again, c)
            assertEquals(again.head, c.head)
            assertEquals(seen(db), before)
          }
          _ <- expect(t.complete(v, other, Some(RootAuthority.handoff(root, other))), Refusal.WrongRetirement)
          _ <- expect(t.complete(v, ret, Some(exact.copy(transition = UUID.randomUUID()))), Refusal.RootAuthority)
          _ <- expect(t.complete(v, ret, None), Refusal.RootAuthority)
          _ <- IO(assertEquals(seen(db), before))
        } yield () }
        // Fault injection (the guarantee is the trusted service UID): no field is not read as a hand-off.
        _ <- IO.blocking(damage(db)(Updates.unset("handoff")))
        _ <- IO(assert(!control(db).containsKey("handoff")))
        _ <- open(db).use { t =>
          expect(t.standing(Some(v.reservation.id)), Refusal.RootAuthority) *> expect(t.complete(v, ret, Some(exact)), Refusal.RootAuthority)
        }
      } yield ()).unsafeRunSync()
    }
  }

  database.test("a Store archive refuses any hand-off, completes without a field and replays; a carried field is not delivered") { db =>
    timed("Store") {
      val v = toVerified(db).unsafeRunSync()
      val ret = retirementOf(v)
      val carried = RootHandoff(root, ret, UUID.randomUUID())
      val before = seen(db)
      open(db).use { t => for {
        _ <- expect(t.complete(v, ret, Some(carried)), Refusal.RootAuthority)
        _ <- IO(assertEquals(seen(db), before))
        started = System.nanoTime()
        done <- t.complete(v, ret, None)
        elapsed = (System.nanoTime() - started) / 1e6
        _ <- IO {
          val after = seen(db)
          assertEquals(done.handoff, None)
          assertEquals(after.control.getString("mode").getValue, "Complete")
          assert(!after.control.containsKey("handoff"))
          println(f"handoff MongoDB Store complete: control bson ${size(before.control)} -> ${size(after.control)} bytes (admitted 3 documents, 3 keys), decision $elapsed%.1f ms")
        }
        settled <- IO(seen(db))
        again <- t.complete(v, ret, None)
        _ <- IO { assertEquals(again, done); assertEquals(seen(db), settled) }
        _ <- expect(t.complete(v, ret, Some(carried)), Refusal.RootAuthority)
        _ <- IO(assertEquals(seen(db), settled))
        // Fault injection: a Store Complete that carries a hand-off is not delivered.
        _ <- IO.blocking(damage(db)(Updates.set("handoff", Doc.text(carried.transition.toString))))
        _ <- expect(t.standing(Some(v.reservation.id)), Refusal.RootAuthority)
        _ <- expect(t.complete(v, ret, None), Refusal.RootAuthority)
      } yield () }.unsafeRunSync()
    }
  }

  database.test("the ordinary preflight still refuses a Files placement, empty or not, before any reservation") { db =>
    timed("dark") {
      Vector(defaultSeed, defaultSeed.copy(records = Vector.empty)).foreach { base =>
        val seed = base.copy(header = base.header.copy(placement = Placement.Files(root)))
        TransferFixtures.memory(seed, TransferFixtures.Options()).use { pair => open(db, seed).use { t => for {
          state <- t.standing()
          id <- t.targetId
          request = FreezeRequest(FreezeId(seed.header.freeze), id, seed.header.placement)
          failed <- pair.roots.exclusively(request)(_ => MongoTransferRegistryImportFixtures.preflight(pair.source, t, seed, Single)).attempt
          after <- t.standing()
          _ <- IO {
            failed match {
              case Left(error: TransferFailure) => assertEquals(error.code, Refusal.Placement)
              case other => fail(s"expected a refusal, got $other")
            }
            assertEquals(after, state)
            assertEquals(db.rows(MongoTransferJournal.control.name), Vector.empty)
          }
        } yield () }}.unsafeRunSync()
      }
    }
  }
}
