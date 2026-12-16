package chronicle.storage.transfer

import cats.effect.unsafe.implicits.global
import chronicle.*
import java.lang.reflect.{InvocationTargetException, Proxy}
import java.sql.{Connection, DriverManager, SQLException}
import java.util.Properties
import java.util.concurrent.atomic.AtomicBoolean
import ponygirls.runtime.JdbcConnectionFactory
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

  test("an empty text reference heap still needs its typed text key") {
    owned { f =>
      f.db.initialize()
      val second = register(f,"synthetic malformed reference heap",8,StoredVector.Text.form)
      f.db.transaction(c => Sql.exec(c,s"ALTER TABLE ${second.pieces} RENAME COLUMN text_key TO foreign_key"))
      refusal(f)
    }
  }

  test("a same-signature compatibility view cannot filter out every admission") {
    owned { f =>
      f.db.initialize()
      f.db.transaction(c => Sql.exec(c,"""CREATE OR REPLACE VIEW pony_retrieval_mf_read_source_admission AS
        SELECT namespace,source_id,admission_owner AS account FROM pony_retrieval_mf_heads WHERE false"""))
      refusal(f)
    }
  }

  test("session identifier quoting does not change compatibility view admission") {
    owned { f =>
      f.db.initialize()
      Using.resource(f.connection())(c => Sql.exec(c,"ALTER ROLE CURRENT_USER SET quote_all_identifiers TO on"))
      Using.resource(new Database(f.config,f.db.profiles)) { db =>
        def quoting: Boolean = db.transaction(c => Sql.one(c,"SELECT current_setting('quote_all_identifiers')::boolean")(_.getBoolean(1)).get)
        assert(quoting)
        val fence = current(db)
        val good = fence.freeze(request()).unsafeRunSync()
        check(fence,good)
        assert(quoting)
        val cancel = fence.beginCancel(good.request.id).unsafeRunSync()
        fence.thaw(cancel,negative(cancel),None).unsafeRunSync()
        db.transaction(c => Sql.exec(c,"""CREATE OR REPLACE VIEW pony_retrieval_mf_read_source_admission AS
          SELECT namespace,source_id,admission_owner AS account FROM pony_retrieval_mf_heads WHERE false"""))
        val bad = fence.freeze(request()).unsafeRunSync()
        assertEquals(intercept[TransferFailure](check(fence,bad)).code,Refusal.SourceLayout)
        assert(quoting)
      }
    }
  }

  test("an oversized compatibility rule is refused before a deparse is submitted") {
    owned { f =>
      f.db.initialize()
      // Same shape and type as the marker view. Repetition deliberately makes the stored rule compressible.
      val oversized = "x" * (4 * 1024 * 1024)
      f.db.transaction(c => Sql.exec(c,s"CREATE OR REPLACE VIEW ch_sessions AS SELECT '$oversized'::text || 'notice'::text AS moved"))
      val frozen = current(f.db).freeze(request()).unsafeRunSync()
      val deparse = new AtomicBoolean(false)
      val observer = new JdbcConnectionFactory {
        def open(url: String, props: Properties): Connection = {
          val c = DriverManager.getConnection(url,props)
          Proxy.newProxyInstance(classOf[Connection].getClassLoader,Array(classOf[Connection]),(_,m,args) => {
            if (m.getName == "prepareStatement" && args(0).asInstanceOf[String].contains("pg_get_viewdef")) deparse.set(true)
            try m.invoke(c,Option(args).getOrElse(Array.empty[Object])*) catch { case e: InvocationTargetException => throw e.getCause }
          }).asInstanceOf[Connection]
        }
      }
      Using.resource(Database.withFactory(f.config,f.db.profiles,observer)) { db =>
        val result = checkCatalog(current(db),frozen,None).attempt.unsafeRunSync()
        assertEquals((result.left.toOption.collect { case e: TransferFailure => e.code },deparse.get()),(Some(Refusal.SourceLayout),false))
      }
    }
  }

  test("an archive owned by a quoted numeric login has the same supported layout") {
    owned { f =>
      f.db.initialize()
      val config = chronicle.Fixtures.config()
      val original = quote(f.config.databaseUser)
      val numeric = "12345"
      Using.resource(DriverManager.getConnection(f.config.jdbcUrl,config.databaseUser,chronicle.Fixtures.databasePassword)) { c =>
        Sql.exec(c,s"ALTER ROLE $original RENAME TO ${quote(numeric)}")
        try Using.resource(new Database(f.config.copy(databaseUser=numeric),f.db.profiles)) { db =>
          val fence = current(db)
          check(fence,fence.freeze(request()).unsafeRunSync())
        } finally Sql.exec(c,s"ALTER ROLE ${quote(numeric)} RENAME TO $original")
      }
    }
  }

  test("identity sequence inventory does not scan the owning column's unrelated dependents") {
    owned { f =>
      f.db.initialize()
      val unrelated = 24
      f.db.transaction { c =>
        (0 until unrelated).foreach(i => Sql.exec(c,s"CREATE INDEX inventory_extra_$i ON ch_text_erasures(id)"))
      }
      val fence = current(f.db)
      val frozen = fence.freeze(request()).unsafeRunSync()
      fence.readFrozen(frozen) { s =>
        Sql.exec(s.connection,"SET LOCAL enable_seqscan=off")
        Sql.exec(s.connection,"SET LOCAL enable_bitmapscan=off")
        Sql.exec(s.connection,"SET LOCAL enable_sort=off")
        val table = s.table("ch_text_erasures")
        val oid = Sql.one(s.connection,"SELECT pg_catalog.pg_get_serial_sequence(?,'id')::pg_catalog.regclass::bigint",table)(_.getLong(1)).get
        val q = sequenceDependencies(oid)
        val json = Sql.one(s.connection,s"EXPLAIN (ANALYZE,FORMAT JSON) ${q.sql}",q.args*)(r =>
          io.circe.parser.parse(r.getString(1)).toOption.get).get
        val scan = json.asArray.get.head.hcursor.downField("Plan").downField("Plans").downArray
        assert(Set("Index Scan","Index Only Scan")(scan.get[String]("Node Type").toOption.get))
        assert(scan.get[String]("Index Cond").isRight)
        assertEquals(scan.get[Int]("Actual Loops").toOption,Some(1))
        assertEquals(scan.get[Int]("Rows Removed by Filter").getOrElse(0),0)
        val visited = scan.get[Int]("Actual Rows").toOption.get
        assert(visited > 0 && visited < unrelated)
        println(s"identity sequence dependency scan visited $visited rows with $unrelated unrelated column dependents")
      }.unsafeRunSync()
      check(fence,frozen)
    }
  }

  test("checked catalogue exhaustion still owes every identity sequence") {
    owned { f =>
      f.db.initialize()
      f.db.transaction(c => Sql.exec(c,"ALTER TABLE ch_text_erasures ALTER COLUMN id DROP IDENTITY"))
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

  // The common retrieval ledger creates this serializer heap in every store; it carries no row of the archive.
  private val DirectFence = "pony_retrieval_direct_ann_fence"

  test("an initialized archive closes with the Direct link serializer heap the common ledger created") {
    owned { f =>
      f.db.initialize()
      val fence = current(f.db)
      val frozen = fence.freeze(request()).unsafeRunSync()
      check(fence,frozen)
    }
  }

  test("a missing Direct link serializer heap is not supplied by a namesake outside the archive") {
    owned { f =>
      f.db.initialize()
      f.db.transaction { c =>
        Sql.exec(c,s"DROP TABLE $DirectFence")
        Sql.exec(c,s"CREATE TABLE ${quote(f.outside)}.$DirectFence(namespace text PRIMARY KEY)")
      }
      refusal(f)
    }
  }

  test("a view is not the Direct link serializer heap") {
    owned { f =>
      f.db.initialize()
      f.db.transaction { c =>
        Sql.exec(c,s"DROP TABLE $DirectFence")
        Sql.exec(c,s"CREATE VIEW $DirectFence AS SELECT ''::text AS namespace")
      }
      refusal(f)
    }
  }

  test("an extra heap named beside the Direct link serializer heap is still unknown") {
    owned { f =>
      f.db.initialize()
      f.db.transaction(c => Sql.exec(c,s"CREATE TABLE ${DirectFence}_extra(namespace text PRIMARY KEY)"))
      refusal(f)
    }
  }
}
