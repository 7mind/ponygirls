package chronicle.storage.mongodb

import cats.effect.IO
import cats.effect.unsafe.implicits.global
import chronicle.storage.transfer.*
import chronicle.storage.transfer.Manifest.*
import chronicle.storage.transfer.{Fixtures as F}
import chronicle.storage.transfer.TransferPairSupport.{Single, Wide}
import org.bson.BsonObjectId
import ponygirls.mongodb.{Doc, ServerSuite, Stored}

final class MongoTransferAuthorityReadbackTest extends ServerSuite {
  private val group = F.id(5)
  private val limit = MongoTransferAuthorityReadback.groupLimit.rows
  private def user(n: Int): String = s"member-$n"

  database.test("the whole member group fits, and the physical sweep sees malformed rows outside group seeks") { db =>
    val store = db.store()
    Vector(Sharing.groups, Sharing.members, Users.collection).foreach(c => store.direct.ensure(c.name, c.indexes))
    store.write { unit =>
      Sharing.create(unit, group, user(0), "group")
      (0 until limit).foreach { i =>
        val id = user(i)
        Users.insert(unit, StoredUser(id, id, true, false, "not-a-credential"))
        Sharing.add(unit, group, id)
      }
    }
    val bson = db.rows(Sharing.members.name)
    val bytes = bson.map(MongoTransferAuthority.size).sum
    val order = (0 until limit).map(user).sorted(using textOrder)
    val wire = order.map(id => encode(Record.Member(group, id)).size.toLong).sum
    val orderBytes = order.map(id => utf8(id).size.toLong).sum
    val start = System.nanoTime()
    val first = store.read(MongoTransferAuthorityReadback.next(_, None, Single))
    val ms = (System.nanoTime() - start) / 1000000L
    assert(first.contains(Record.Member(group, order.head)))
    println(s"authority member census: $limit rows, $bytes BSON bytes, $orderBytes order bytes, $wire frame bytes, ${ms}ms")

    val lastPhysical = Stored(Sharing.members.name, bson.last).id
    // An ObjectId sorts after all string keys and has no group field. A type-bracketed resume would miss it.
    store.write(_.in(Sharing.members.name).insert(Doc("_id" -> new BsonObjectId())))
    val refusal = intercept[TransferFailure](store.read(MongoTransferAuthorityReadback.checkNext(_, Some(lastPhysical))))
    assertEquals(refusal.code, Refusal.InvalidRecord)
    assertEquals(refusal.kind, Some(Kind.Member))
  }

  database.test("preflight refuses an over-limit member census without reserving or promoting anything") { db =>
    val users = (0 to limit).toVector.map(user)
    val rows = Vector[Record](Record.Epochs(0, 0), Record.Group(group, users.head, "group")) ++
      users.map(u => Record.User(u, u, false, "not-a-credential")) ++ users.map(Record.Member(group, _))
    val ordered = rows.groupBy(_.kind).view.mapValues(_.sortBy(key)(using keyOrder)).toMap
    val seed = F.Seed(F.header(Placement.Store), rows, Map.empty)
    MongoTransferProtocolTest.open(db, seed, bounds = Wide).use { target => for {
      pristine <- TransferPairSupport.pristine(target)
      frozen = Frozen(FreezeRequest(FreezeId(seed.header.freeze), pristine.head.target, Placement.Store), seed.header)
      source = F.frozenSlice(frozen, ordered, (kind, after, bounds) => IO {
        val pending = ordered(kind).dropWhile(r => after.exists {
          _.position match {
            case CursorPosition.Keyset(last) => keyOrder.lteq(key(r), last)
            case _ => fail("expected keyset cursor")
          }
        })
        val page = pending.take(bounds.records)
        val next = Option.when(page.size < pending.size)(Cursor(kind, ExportWitness.Source(frozen).snapshot, CursorPosition.Keyset(key(page.last))))
        Page(page, next)
      }, IO.unit)
      seal <- source.exporting(Wide)(ExportView.scan(_, Wide))
      reservation = Reservation(frozen, seal.root)
      refusal <- source.exporting(Wide)(target.preflight(reservation, seal, _)).attempt
      after <- target.standing()
      _ <- IO {
        val last = ordered(Kind.Member).last
        assertEquals(refusal, Left(TransferFailure(Refusal.Limit, Some(Kind.Member), Some(rangeOf(key(last))))))
        assertEquals(after, TargetStanding.Empty(pristine))
        Vector(Sharing.members, Sharing.groups, Users.collection, MongoTransferStage.collection).foreach { c =>
          assert(db.rows(c.name).isEmpty, s"refusal left rows in ${c.name}")
        }
      }
    } yield () }.unsafeRunSync()
  }
}
