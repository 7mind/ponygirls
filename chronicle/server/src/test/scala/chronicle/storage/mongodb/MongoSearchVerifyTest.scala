package chronicle.storage.mongodb

import cats.effect.IO
import cats.effect.unsafe.implicits.global
import chronicle.*
import java.util.UUID
import ponygirls.auth.mongodb.MongoAccountTransferData
import ponygirls.mongodb.Query
import ponygirls.retrieval.{AdmissionEdge, RetrievalError, UnavailableReason}
import ponygirls.retrieval.mongodb.MongoRetrieval
import scala.collection.mutable.ListBuffer

final class MongoSearchVerifyTest extends SearchVerifyContract(MongoPiecesFixture) {
  import PiecesCarryFixture.{OrdinaryVector, config}
  import PiecesPreparationContract.{Owner, claim, request, rows}
  import SearchVerify.{AdmissionRows, Namespace}

  private def runNative(lane: SearchVerify.Lane, pieces: Boolean = false): (Boolean, List[String]) = {
    val lines = ListBuffer.empty[String]
    val verifier = new SearchVerify(lane, IO.unit)
    val result = SearchVerify.reporting(line => { lines += line; () })(verifier.run(pieces, _)).unsafeRunSync()
    result -> lines.toList
  }

  private def image(storage: MongoStorage) = storage.searchUnits.get.readForVerify { (unit, _, pieces, heads) =>
    val names = (Catalogue.all.map(_.name) ++ MongoAccountTransferData.catalogue.keysIterator.toVector.sorted ++
      MongoRetrieval.Collections.map(_._1) :+ MongoPiecesJournalDocs.collection.name).distinct
    (unit.head, pieces.collectionCheckpoint, heads.collectionCheckpoint,
      names.map(name => unit.in(name).all(Query.all.sorted(ContentRows.ascending))))
  }

  private def plantFacts(storage: MongoStorage, users: Seq[StoredUser], groups: Seq[(UUID, String)], edges: Seq[(UUID, String)]): Unit =
    storage.searchUnits.get.writeJoined(MongoSearchUnits.Switches.Facts) { (native, _, pieces, heads) =>
      native.admit(users.size.toLong + groups.size + edges.size,
        users.size.toLong * Users.collection.entries + groups.size.toLong * Sharing.groups.entries + edges.size.toLong * Sharing.members.entries)
      users.foreach { user =>
        native.in(Users.collection.name).insert(Users.document(user))
        if (user.enabled) {
          pieces.setAdmissionEnabled(user.id, true)
          heads.setAdmissionEnabled(user.id, true)
        }
      }
      groups.foreach((id, owner) => native.in(Sharing.groups.name).insert(Sharing.groupDocument(id, owner, "verification fixture")))
      edges.foreach { (id, user) =>
        native.in(Sharing.members.name).insert(Sharing.memberDocument(id, user))
        pieces.setAdmissionMembership(user, id.toString, true)
        heads.setAdmissionMembership(user, id.toString, true)
      }
    }

  test("preflight refuses an unprepared archive or missing retrieval layout without preparing either") { MongoFixture { db =>
    val settings = config
    val catalog = IndexProfileCatalog.current(settings)
    val store = db.store()
    store.direct.prepare()
    val dark = MongoStorage.withSearchUnits(store, settings, catalog, Limits.production, UnitSeam.none,
      MongoSearchUnits.Hooks.none, MongoFilePlacement.Native)
    val lane = new MongoSearchVerify(dark, catalog)
    def refused(): Unit = {
      val before = (db.collections, dark.reading(_.head))
      assertEquals(intercept[DomainError](runNative(lane)).code, "migration-required")
      assertEquals((db.collections, dark.reading(_.head)), before)
    }
    refused()
    db.storage(store, settings, Limits.production, UnitSeam.none).start(ArchiveDeclaration.of(settings, catalog), _ => ())
    refused()
  }}

  test("the archive, journal and both indexes keep the same pre-purge snapshot until the next borrow") { MongoFixture { db =>
    val settings = config
    val catalog = IndexProfileCatalog.current(settings)
    val f = new MongoPiecesFixture.Case(db, settings, catalog)
    val id = f.archive.ingest(Owner, request(3, None, 0)).sessionId
    val c = claim(f, settings)
    assert(f.archive.publishProblems(c, rows(c, 2, OrdinaryVector)))
    val lane = new MongoSearchVerify(f.archive, catalog)
    val before = image(f.archive)
    assert(runNative(lane, pieces = true)._1)
    assertEquals(image(f.archive), before)
    lane.read { at =>
      val row = at.source(id).get
      def installed = Namespace.values.toList.map(ns => at.index(ns).manifestHead(id.toString))
      val pins = installed
      assert(pins.forall(_.nonEmpty))
      val authority = at.expected(row)
      assert(authority.installed.nonEmpty)
      // A separate store really commits the purge, while this callback keeps reading the original snapshot.
      f.purgeFilled(id)
      assertEquals(at.source(id), Some(row))
      assertEquals(installed, pins)
      assertEquals(at.expected(row).installed, authority.installed)
    }
    lane.read { at =>
      assert(at.source(id).exists(_.tombstone))
      Namespace.values.foreach(ns => assertEquals(at.index(ns).manifestHead(id.toString), None))
    }
    val after = image(f.archive)
    assert(runNative(lane, pieces = true)._1)
    assertEquals(image(f.archive), after)
  }}

  test("a hidden orphan is still reported from each installed namespace") { MongoFixture { db =>
    val settings = config
    val catalog = IndexProfileCatalog.current(settings)
    val f = new MongoPiecesFixture.Case(db, settings, catalog)
    val id = UUID.randomUUID()
    f.verifyWrite { (pieces, heads) =>
      val offered = request(1, None, 0)
      f.verifyPlantHead(pieces, Owner, id, 1, offered)
      f.verifyPlantHead(heads, Owner, id, 1, offered)
    }
    val disabled = settings.copy(users = settings.users.map(user => if (user.id == Owner) user.copy(enabled = false) else user))
    val (archive, _) = f.startTransitionProfile(disabled)
    val lane = f.verifyLane(archive, disabled)
    val (clean, output) = runNative(lane)
    assert(!clean)
    val orphans = output.filter(_.startsWith(s"search-verify orphan session=$id "))
    assertEquals(orphans.size, 2)
    Namespace.values.foreach(ns => assert(orphans.exists(_.endsWith(s"namespace=${ns.label}"))))
  }}

  test("encoded membership pages cross an account prefix and retain a disabled account's edges") { MongoFixture { db =>
    val settings = config
    val catalog = IndexProfileCatalog.current(settings)
    val f = new MongoPiecesFixture.Case(db, settings, catalog)
    val lane = new MongoSearchVerify(f.archive, catalog)
    val short = "xy"
    val long = "xy>"
    val first = Vector.tabulate(AdmissionRows)(i => new UUID(0L, i.toLong) -> long)
    val rest = new UUID(0L, AdmissionRows.toLong) -> short
    // Base64url eHk- sorts before eHk/ as a whole suffix, unlike a tuple comparison of the account.
    val users = Seq(StoredUser(short, short, true, false, ""), StoredUser(long, long, false, false, ""))
    plantFacts(f.archive, users, first :+ rest, first :+ rest)
    val lastDisabled = lane.read { at =>
      val expected = at.memberships(None, AdmissionRows)
      assertEquals(expected.toSet, first.map((id, who) => AdmissionEdge(who, id.toString)).toSet)
      val last = expected.last
      val tail = Vector(AdmissionEdge(short, rest._1.toString))
      assertEquals(at.memberships(Some(last), AdmissionRows), tail)
      Namespace.values.foreach { ns =>
        assertEquals(at.index(ns).admissionMemberships(None, AdmissionRows).rows, expected)
        assertEquals(at.index(ns).admissionMemberships(Some(last), AdmissionRows).rows, tail)
      }
      last
    }
    assert(runNative(lane)._1)
    f.verifyWrite((_, heads) => heads.setAdmissionMembership(lastDisabled.account, lastDisabled.group, false))
    val before = image(f.archive)
    val (clean, output) = runNative(lane)
    assert(!clean)
    assertEquals(output.filter(_.startsWith("search-verify admission-missing ")).size, 1)
    assert(output.exists(_.contains(lastDisabled.group)))
    assertEquals(image(f.archive), before)
  }}

  test("a full directory census finishes at capacity and refuses one more native row") { MongoFixture { db =>
    val settings = config
    val catalog = IndexProfileCatalog.current(settings)
    val f = new MongoPiecesFixture.Case(db, settings, catalog)
    val lane = new MongoSearchVerify(f.archive, catalog)
    val capacity = MongoSearchVerify.AdmissionCensusRows
    val base = f.archive.reading(Users.all).size
    val users = Vector.tabulate(capacity - base) { i =>
      val id = if (i == 0) "😀" else f"verify-$i%04d"
      StoredUser(id, id, i <= AdmissionRows, false, "")
    }
    val group = UUID.randomUUID()
    val edges = (f.archive.reading(Users.all).map(_.id) ++ users.map(_.id)).map(group -> _)
    users.grouped(256).foreach(part => plantFacts(f.archive, part, Nil, Nil))
    plantFacts(f.archive, Nil, Seq(group -> Owner), Nil)
    edges.grouped(256).foreach(part => plantFacts(f.archive, Nil, Nil, part))
    val before = image(f.archive)
    assert(runNative(lane)._1)
    assertEquals(image(f.archive), before)
    // One further disabled row is over the native census even though it adds no enabled fact.
    plantFacts(f.archive, Seq(StoredUser("overflow", "overflow", false, false, "")), Nil, Nil)
    val full = image(f.archive)
    assertEquals(intercept[RetrievalError](runNative(lane)).reason, Some(UnavailableReason.CapacityExceeded))
    assertEquals(image(f.archive), full)
  }}
}
