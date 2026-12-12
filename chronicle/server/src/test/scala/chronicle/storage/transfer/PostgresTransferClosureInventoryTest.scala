package chronicle.storage.transfer

import cats.effect.unsafe.implicits.global
import chronicle.*
import java.sql.SQLException
import scala.util.Using

final class PostgresTransferClosureInventoryTest extends munit.FunSuite {
  import PostgresTransferFenceFixture.*
  import PostgresTransferClosureInventory.*

  private def check(fence: PostgresTransferFence, frozen: Frozen): Unit =
    checkCatalog(fence,frozen,None).unsafeRunSync()

  private def refusal(f: PostgresTransferFenceFixture.Fixture): Unit = {
    val fence = current(f.db)
    val frozen = fence.freeze(request()).unsafeRunSync()
    assertEquals(intercept[TransferFailure](check(fence,frozen)).code,Refusal.SourceLayout)
  }

  private def register(f: PostgresTransferFenceFixture.Fixture, model: String, width: Int, form: String): StoredVector.Text = {
    val space = f.db.profiles.preferred.embedding.copy(model=model,dimensions=width)
    val profile = IndexProfileCatalog.contextAware(space,f.db.profiles.preferred.descriptor)
    val storage = StoredVector.Text(space.id,width)
    f.db.transaction { c =>
      IndexProfiles.register(c,profile)
      if (form == StoredVector.Text.form) storage.establish(c,true)
      else Sql.exec(c,"UPDATE ch_embedding_spaces SET vector_form=? WHERE id=?",form,space.id)
    }
    storage
  }

  test("catalog closure includes another registered text space and a historical piece space, even with no vectors") {
    owned { f =>
      f.db.initialize()
      val second = register(f,"synthetic other text space",8,StoredVector.Text.form)
      register(f,"synthetic historical piece space",6,StoredVector.Piece.form)
      val fence = current(f.db)
      val frozen = fence.freeze(request()).unsafeRunSync()
      check(fence,frozen)
      fence.readFrozen(frozen) { s =>
        Sql.exec(s.connection,"SET LOCAL enable_seqscan=off")
        Sql.exec(s.connection,"SET LOCAL enable_bitmapscan=off")
        Sql.exec(s.connection,"SET LOCAL enable_sort=off")
        val tail = Sql.rows(s.connection,"SELECT r.oid::bigint FROM pg_catalog.pg_class r ORDER BY r.oid DESC LIMIT 3")(_.getLong(1))
        val (high,late) = (tail.head,tail.last)
        def plan(q: PostgresFrozenTransferRead.Query): Int = {
          val json = Sql.one(s.connection,s"EXPLAIN (ANALYZE,FORMAT JSON) ${q.sql}",q.args*)(r =>
            io.circe.parser.parse(r.getString(1)).toOption.get).get
          val limit = json.asArray.get.head.hcursor.downField("Plan")
          val scan = limit.downField("Plans").downArray
          assert(Set("Index Scan","Index Only Scan")(scan.get[String]("Node Type").toOption.get))
          assert(scan.get[String]("Index Cond").isRight)
          assertEquals(scan.get[Int]("Rows Removed by Filter").getOrElse(0),0)
          assertEquals(scan.get[Int]("Actual Loops").toOption,Some(1))
          scan.get[Int]("Actual Rows").toOption.get
        }
        val earlyRows = plan(catalogueRange(s.schema,0L,high))
        val lateRows = plan(catalogueRange(s.schema,late,high))
        val endRows = plan(catalogueRange(s.schema,high,high))
        assert(earlyRows > lateRows)
        assertEquals(lateRows,tail.size-1)
        assertEquals(endRows,0)
        val spaces = s.table("ch_embedding_spaces")
        val prefix = second.space.takeRight(second.space.length/2) // Deliberately not the native prefix.
        val known = plan(spaceRange(spaces,None,Some(second.vectors.stripPrefix("ch_text_vectors_"))))
        val wrong = plan(spaceRange(spaces,None,Some(prefix)))
        assertEquals((known,wrong),(1,0))
        println(s"inventory index scans: catalog rows $earlyRows/$lateRows/$endRows (early/late/end); space prefix $known/$wrong (registered/absent)")
      }.unsafeRunSync()
    }
  }

  test("an unknown ordinary heap is guarded by freeze but not part of the supported archive") {
    owned { f =>
      f.db.initialize()
      f.db.transaction(c => Sql.exec(c,"CREATE TABLE unsupported_archive_rows(id bigint PRIMARY KEY)"))
      val fence = current(f.db)
      val frozen = fence.freeze(request()).unsafeRunSync()
      Using.resource(f.connection()) { c =>
        val error = intercept[SQLException](Sql.exec(c,"INSERT INTO unsupported_archive_rows VALUES (1)"))
        assertEquals(error.getSQLState,PostgresTransferFence.GuardState)
      }
      assertEquals(intercept[TransferFailure](check(fence,frozen)).code,Refusal.SourceLayout)
    }
  }

  test("a missing per-space partner is not supplied by an identically named table outside the archive") {
    owned { f =>
      f.db.initialize()
      val second = register(f,"synthetic space with another schema",8,StoredVector.Text.form)
      f.db.transaction { c =>
        Sql.exec(c,s"DROP TABLE ${second.pieces}")
        Sql.exec(c,s"CREATE TABLE ${quote(f.outside)}.${second.pieces}(chunk uuid PRIMARY KEY,owner text,text_key bytea)")
      }
      refusal(f)
    }
  }

  test("empty vectors of a registered space must have that space's physical width") {
    owned { f =>
      f.db.initialize()
      val second = register(f,"synthetic space with a bad physical width",8,StoredVector.Text.form)
      f.db.transaction { c =>
        Sql.exec(c,s"ALTER TABLE ${second.vectors} ALTER COLUMN embedding TYPE halfvec(${second.dimensions+1})")
      }
      refusal(f)
    }
  }

  test("two derived retrieval heaps with no inheritance edge are not the compatibility projection") {
    owned { f =>
      f.db.initialize()
      f.db.transaction(c => Sql.exec(c,"ALTER TABLE pony_retrieval_extra_attributes NO INHERIT pony_retrieval_attributes"))
      refusal(f)
    }
  }

  test("even an empty extra heap named like a text-vector heap must come from a registered space") {
    owned { f =>
      f.db.initialize()
      val second = register(f,"synthetic space with extra heap",8,StoredVector.Piece.form)
      f.db.transaction(c => Sql.exec(c,s"CREATE TABLE ${second.vectors}(owner text,text_key bytea,embedding ${second.parameter})"))
      refusal(f)
    }
  }
}
