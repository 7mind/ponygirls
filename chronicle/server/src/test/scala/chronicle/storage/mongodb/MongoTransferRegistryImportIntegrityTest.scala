package chronicle.storage.mongodb

import cats.effect.IO
import cats.effect.unsafe.implicits.global
import cats.syntax.all.*
import chronicle.storage.transfer.*
import chronicle.storage.transfer.Manifest.*
import chronicle.storage.transfer.{Fixtures as F}
import com.mongodb.client.MongoClients
import com.mongodb.client.model.{Filters, Updates}
import org.bson.BsonDocument
import ponygirls.mongodb.{Doc, ServerSuite, TestDatabase}
import scala.util.Using

final class MongoTransferRegistryImportIntegrityTest extends ServerSuite {
  import MongoTransferRegistryImportFixtures.*
  import MongoTransferProtocolTest.open

  private def admitted(db: TestDatabase, seed: F.Seed, b: Bounds)(work: (StoreRetirement, MongoTransfer, Reservation, SealedManifest) => IO[Unit]): IO[Unit] =
    F.memory(seed, F.Options()).use { pair => open(db, seed, bounds = b).use { t =>
      preflight(pair.source, t, seed, b).flatMap { (a, m) => t.reserve(a) *> work(pair.source, t, a.reservation, m) }
    }}
  private def noProducts(db: TestDatabase): Unit = {
    assertEquals(db.rows(Users.collection.name), Vector.empty)
    assertEquals(db.rows(Registry.profiles.name), Vector.empty)
    assertEquals(db.rows(Registry.spaces.name), Vector.empty)
    assertEquals(db.rows(Targets.collection.name), Vector.empty)
  }
  private def simple: F.Seed = history(config, 32)
  private def native[A](db: TestDatabase)(action: com.mongodb.client.MongoDatabase => A): IO[A] = IO.blocking {
    Using.resource(MongoClients.create(db.server.uri))(client => action(client.getDatabase(db.name)))
  }

  for (missing <- Vector(1, 2)) database.test(s"missing registry target at ordered position $missing cannot pass reverse coverage") { db =>
    timed(s"coverage gap $missing") {
      val old = config
      val users = chronicle.Fixtures.config().users.map(_.copy(enabled = false)).sortBy(_.id)(using textOrder)
      val seed = basic(old.copy(users = users))
      val absent = seed.copy(records = seed.records.filterNot {
        case r: Record.OwnerTarget => r.owner == users(missing).id
        case _ => false
      })
      admitted(db, absent, One) { (source, t, r, _) => for {
        p <- until(t, source, r, One, Progress.Initial)(_.phase.isInstanceOf[Phase.Link])
        e <- refused(until(t, source, r, One, p)(_ => false), Refusal.InvalidDensity)
        state <- t.journal(r)
        _ <- IO {
          assertEquals((e.kind, e.range), (Some(Kind.OwnerTarget), Some(rangeOf(Key(Kind.OwnerTarget, Vector(Part.Text(users(missing).id)))))))
          state.phase match {
            case Phase.Link(raw) => assert(MongoTransferControl.position(raw).coverage.contains(ImportClosure.FamilyOrder.Registry))
            case _ => fail("advanced past validation")
          }
          noProducts(db)
        }
      } yield () }.unsafeRunSync()
    }
  }

  private final case class Bad(label: String, kind: Kind, code: Refusal, change: Page => Page)
  private val badCopies = Vector(
    Bad("omit unused profile", Kind.Profile, Refusal.ManifestMismatch,
      p => p.copy(records = p.records.drop(1))),
    Bad("substitute profile payload", Kind.Profile, Refusal.ManifestMismatch,
      p => p.copy(records = p.records.map { case r: Record.Profile => r.copy(policy = r.policy + " historical"); case r => r })),
    Bad("profile missing linked space", Kind.Profile, Refusal.MissingLink,
      p => p.copy(records = p.records.map { case r: Record.Profile => r.copy(space = F.hash.hex); case r => r })),
    Bad("target missing linked profile", Kind.OwnerTarget, Refusal.MissingLink,
      p => p.copy(records = p.records.map { case r: Record.OwnerTarget => r.copy(profile = F.hash.hex); case r => r })),
    Bad("extra target missing linked user", Kind.OwnerTarget, Refusal.MissingLink,
      p => p.copy(records = p.records ++ p.records.collect { case r: Record.OwnerTarget => r.copy(owner = r.owner + "-extra") }))
  )
  for (bad <- badCopies) database.test(s"delivered registry records fail validation: ${bad.label}") { db =>
    timed(bad.label) {
      val seed = simple
      admitted(db, seed, Wide) { (source, t, r, _) => for {
        p <- until(t, source, r, Wide, Progress.Initial)(_.phase == Phase.Copy(bad.kind, None))
        good <- next(source, r, p, Wide)
        partial = if (bad.label == "omit unused profile") good.page.copy(records = good.page.records.filter {
          case row: Record.Profile => seed.records.exists { case a: Record.OwnerTarget => a.profile == row.id; case _ => false }
          case _ => true
        }) else bad.change(good.page)
        altered = ImportUnit.prepare(r, p, partial, Wide)
        done <- t.commit(altered)
        _ <- refused(t.commit(good), Refusal.JournalDivergence)
        link <- until(t, source, r, Wide, done.next)(_.phase.isInstanceOf[Phase.Link])
        e <- refused(until(t, source, r, Wide, link)(_ => false), bad.code)
        _ <- IO { assertEquals(e.kind, Some(bad.kind)); noProducts(db) }
      } yield () }.unsafeRunSync()
    }
  }

  database.test("profile records are strict within a page and across committed cuts") { db =>
    timed("duplicate and reordered delivery") {
      val seed = simple; val rcut = Bounds(2, Wide.bytes)
      admitted(db, seed, rcut) { (source, t, r, _) => for {
        p <- until(t, source, r, rcut, Progress.Initial)(_.phase == Phase.Copy(Kind.Profile, None))
        u <- next(source, r, p, rcut)
        _ <- IO {
          assertEquals(intercept[TransferFailure](ImportUnit.prepare(r, p, u.page.copy(records = Vector(u.page.records.head, u.page.records.head)), rcut)).code, Refusal.Duplicate)
          assertEquals(intercept[TransferFailure](ImportUnit.prepare(r, p, u.page.copy(records = u.page.records.reverse), rcut)).code, Refusal.Duplicate)
        }
        committed <- t.commit(u)
        _ <- IO {
          val across = intercept[TransferFailure](ImportUnit.prepare(r, committed.next, Page(Vector(u.page.records.head), None), rcut))
          assertEquals(across.code, Refusal.Duplicate)
        }
        at <- t.journal(r)
        _ <- IO { assertEquals(at, committed.next); noProducts(db) }
      } yield () }.unsafeRunSync()
    }
  }

  database.test("a substituted tail and a redirected or extra descriptor window never materialize") { db =>
    timed("damaged descriptor windows") {
      val seed = history(config, BlockBytes)
      admitted(db, seed, Wide) { (source, t, r, seal) => for {
        p <- until(t, source, r, Wide, Progress.Initial)(_.phase == Phase.Copy(Kind.ValueBlock, None))
        full <- next(source, r, p, Wide)
        blocks = full.page.records.collect { case b: Record.ValueBlock => b }
        _ <- IO(assertEquals(blocks.size, 2))
        parent = blocks.head.parent
        other = seed.records.collectFirst { case a: Record.Profile if key(a) != parent => key(a) }.get
        redirected = blocks.last.copy(parent = other, offset = 0L)
        _ <- refused(t.commit(ImportUnit.prepare(r, p, Page(Vector(blocks.head, redirected).sortBy(key)(using keyOrder), None), Wide)), Refusal.InvalidBytes)
        cut = ImportUnit.prepare(r, p, Page(Vector(blocks.head), Some(Cursor(Kind.ValueBlock, ExportWitness.Source(r.frozen).snapshot,
          CursorPosition.Keyset(key(blocks.head))))), Wide)
        first <- t.commit(cut)
        reader <- IO.blocking(db.store())
        head <- IO.blocking(reader.read(_.head))
        before <- IO(db.rows(MongoTransferStage.collection.name))
        obligations <- IO(db.rows(MongoTransferJournal.control.name))
        tail = blocks.last
        _ <- refused(t.commit(ImportUnit.prepare(r, first.next, Page(Vector(tail.copy(bytes = tail.bytes.updated(0, 0.toByte))), None), Wide)), Refusal.InvalidBytes)
        surplus = tail.copy(bytes = tail.bytes :+ 0.toByte)
        over <- refused(t.commit(ImportUnit.prepare(r, first.next, Page(Vector(surplus), None), Wide)), Refusal.InvalidBytes)
        _ <- IO(assertEquals(over.kind, Some(Kind.ValueBlock)))
        durable <- open(db, seed, bounds = Wide).use(t => (t.journal(r), t.committed(r, first.next.sequence)).tupled)
        _ <- IO.blocking {
          assertEquals(durable, (first.next, None))
          assertEquals(reader.read(_.head), head)
          assertEquals(db.rows(MongoTransferStage.collection.name), before)
          assertEquals(db.rows(MongoTransferJournal.control.name), obligations)
          noProducts(db)
        }
        resumed <- next(source, r, durable._1, Wide).flatMap(t.commit)
        _ <- until(t, source, r, Wide, resumed.next)(_ => false)
        _ <- t.exporting(Wide)(ReadbackWitness.scan(seal, _, Wide))
      } yield () }.unsafeRunSync()
    }
  }

  database.test("a sealed descriptor with the final window omitted cannot finish validation") { db =>
    timed("missing descriptor tail") {
      val seed = history(config, BlockBytes)
      admitted(db, seed, Wide) { (source, t, r, _) => for {
        p <- until(t, source, r, Wide, Progress.Initial)(_.phase == Phase.Copy(Kind.ValueBlock, None))
        u <- next(source, r, p, Wide)
        short <- t.commit(ImportUnit.prepare(r, p, u.page.copy(records = u.page.records.dropRight(1)), Wide))
        _ <- refused(until(t, source, r, Wide, short.next)(_ => false), Refusal.InvalidBytes)
        _ <- IO(noProducts(db))
      } yield () }.unsafeRunSync()
    }
  }

  for (mutation <- Vector("delete", "insert", "alter")) database.test(s"native $mutation is visible to an independent registry readback with no head change") { db =>
    timed(s"native $mutation") {
      val seed = history(config, if (mutation == "alter") BlockBytes else 32)
      admitted(db, seed, Wide) { (source, t, r, seal) => for {
        _ <- until(t, source, r, Wide, Progress.Initial)(_ => false)
        before <- t.journal(r)
        read <- IO.blocking(db.store())
        head <- IO(read.read(_.head))
        profiles = Registry.profiles.name
        known = seed.records.collect { case r: Record.OwnerTarget => r.profile }.toSet
        spare = seed.records.collectFirst { case p: Record.Profile if !known(p.id) && (mutation != "alter" || p.descriptor.isInstanceOf[Value.Blocked]) => p }.get
        _ <- native(db) { product =>
          val found = product.getCollection(profiles, classOf[BsonDocument])
          mutation match {
            case "delete" => assertEquals(found.deleteOne(Filters.eq("_id", spare.id)).getDeletedCount, 1L)
            case "insert" =>
              val unrelated = profile(config.copy(annotation = config.annotation.copy(model = "another valid retained model")))
              found.insertOne(Registry.profileDocument(StoredProfile(unrelated.profile, unrelated.embedding.id, unrelated.policy.toString, unrelated.descriptor)))
            case _ =>
              val persisted = found.find(Filters.eq("_id", spare.id)).first()
              val raw = persisted.getString(Registry.Descriptor).getValue
              val offset = raw.indexOf("xxxx")
              assert(offset >= 0)
              val changed = raw.updated(offset, 'y')
              assertEquals(found.updateOne(Filters.eq("_id", spare.id), Updates.set(Registry.Descriptor, changed)).getModifiedCount, 1L)
          }
        }
        _ <- open(db, seed, bounds = Wide).use(t => refused(t.exporting(Wide)(ReadbackWitness.scan(seal, _, Wide)), Refusal.ManifestMismatch).map { e =>
          assertEquals(e.kind, Some(Kind.Profile))
        })
        progress <- t.journal(r)
        standing <- t.standing()
        _ <- IO { assertEquals(progress, before); assertEquals(standing, TargetStanding.Reserved(r, before)); assertEquals(read.read(_.head), head) }
      } yield () }.unsafeRunSync()
    }
  }

  database.test("a moved head breaks a good readback and a different frozen archive cannot overwrite this reservation") { db =>
    timed("moved witness and different reservation") {
      val seed = basic(config)
      admitted(db, seed, One) { (source, t, r, seal) => for {
        _ <- until(t, source, r, One, Progress.Initial)(_ => false)
        read <- t.exporting(One)(ReadbackWitness.scan(seal, _, One))
        other = seed.copy(header = seed.header.copy(archive = java.util.UUID.randomUUID(), freeze = java.util.UUID.randomUUID()))
        _ <- F.memory(other, F.Options()).use { pair => refused(run(pair.source, t, other, One, _ => IO.unit), Refusal.WrongReservation) }
        _ <- IO.blocking {
          val store = db.store()
          store.write { unit =>
            val doc = Registry.spaces.in(unit).first(ponygirls.mongodb.Query.all).get
            Registry.spaces.in(unit).put(doc.clone().append("independent-test-write", Doc.flag(true)))
            Registry.spaces.in(unit).put(doc)
          }
          assertNotEquals(store.read(_.head), read.readHead.generation)
        }
        _ <- open(db, seed, bounds = One).use(t => refused(t.verifyAt(r, read), Refusal.TargetChanged))
      } yield () }.unsafeRunSync()
    }
  }
}
