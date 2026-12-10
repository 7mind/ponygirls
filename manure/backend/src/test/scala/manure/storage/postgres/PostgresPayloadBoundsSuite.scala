package manure.storage.postgres

import cats.effect.IO
import cats.effect.unsafe.implicits.global
import java.io.IOException
import manure.*
import ponygirls.runtime.{JdbcDatabase,JdbcFailure}
import scala.util.Using

final class PostgresPayloadBoundsSuite extends munit.FunSuite:
  private val piece = 65536
  private val chunk = 4194304
  private val limits = PayloadsContract.limits.copy(chunkBytes=chunk)
  private val leaf = "file"
  private val now = 1700000000.125

  private def artifact(path: String,bytes: Array[Byte]): Artifact =
    val manifest = Vector(ManifestEntry(path,false,bytes.length,SecretCodec.sha256(bytes)))
    Artifact(SecretCodec.artifactId(),"postgres-payloads",ArtifactKind.Directory,Visibility.Public,"owner","token-id",
      Exact.displayTime(now),now,None,None,UploadState.Uploading,bytes.length,1,bytes.length,None,now,
      Manifest.encode(manifest),Vector.empty,None,None)

  private def exercise(bounds: Limits)(body: (Payloads,JdbcDatabase) => IO[Unit]): Unit =
    PostgresPayloadLeg.migrated.use { config =>
      PostgresPayloadLeg.at(config,bounds).use { payloads => JdbcDatabase.resource(config.database).use(db => body(payloads,db)) }
    }.unsafeRunSync()

  private def pieceLengths(db: JdbcDatabase): IO[Vector[(Long,Int)]] = db.transaction { c =>
    Jdbc.rows(c,"SELECT piece,octet_length(bytes) FROM manure.payload_pieces ORDER BY piece")(r => (r.getLong(1),r.getInt(2)))
  }

  test("a 4 MiB unaligned write fits in 65 pieces, and a byte past the write bound changes nothing") {
    exercise(limits) { (p,db) =>
      val data = Array.tabulate(chunk)(i => (i % 251).toByte)
      val expected = Array[Byte](0) ++ data
      // Maximum code point and UTF-8 length: it cannot be the btree key itself.
      val path = "🧱" * 1024
      val a = artifact(path,expected)
      for
        _ <- IO.blocking {
          p.stage(a); p.write(a,path,1L,data)
          intercept[IllegalArgumentException](p.write(a,path,1L,data :+ 5.toByte))
          assert(p.complete(a,false))
          p.publish(a,NoFaults.apply)
          Using.resource(p.open(a,path)) { opened =>
            assertEquals(opened.read(piece-1,4).toVector,expected.slice(piece-1,piece+3).toVector)
          }
        }
        physical <- pieceLengths(db)
        _ <- IO(assertEquals(physical,Vector.tabulate(64)(i => (i.toLong,65536)) :+ (64L,1)))
        refused <- db.transaction(c => Jdbc.exec(c,"UPDATE manure.payload_pieces SET bytes=? WHERE piece=64",new Array[Byte](65537))).attempt
        _ <- IO(assertEquals(refused.swap.toOption.collect { case error: JdbcFailure => error.sqlState }.flatten,Some("23514")))
      yield ()
    }
  }

  test("a write refused after its first piece rolls back the byte and address changes together") {
    exercise(limits) { (p,db) =>
      val old = Array.fill(piece)(7.toByte)
      val newBytes = Array.fill(2 * piece)(2.toByte)
      val a = artifact(leaf,newBytes)
      val kept = Receipt(a.id,leaf,0L,old.length,SecretCodec.sha256(old))
      for
        _ <- IO.blocking { p.stage(a); p.write(a,leaf,0L,old) }
        _ <- db.transaction(c => Jdbc.exec(c,"ALTER TABLE manure.payload_pieces ADD CHECK (piece = 0)"))
        _ <- IO.blocking {
          intercept[JdbcFailure](p.write(a,leaf,0L,newBytes))
          assert(p.receiptValid(a,kept))
          assert(!p.structureComplete(a,false))
          assert(!p.structureComplete(a,true))
        }
        left <- pieceLengths(db)
        _ <- IO(assertEquals(left,Vector((0L,65536))))
      yield ()
    }
  }

  test("truncate and regrow do not expose removed suffixes, even across a deletion batch boundary") {
    exercise(limits) { (p,db) =>
      val data = Array.fill(19 * piece)(7.toByte)
      val keep = piece + 3
      val newTail = Array[Byte](9)
      val expected = data.take(keep) ++ new Array[Byte](data.length-keep) ++ newTail
      val a = artifact(leaf,expected)
      for
        _ <- IO.blocking { p.stage(a); p.write(a,leaf,0L,data); p.truncateTo(a,leaf,keep) }
        shortened <- pieceLengths(db)
        _ <- IO(assertEquals(shortened,Vector((0L,65536),(1L,3))))
        _ <- IO.blocking {
          p.write(a,leaf,data.length,newTail)
          assert(p.complete(a,false))
        }
      yield ()
    }
  }

  test("cleanup commits a 16-piece step and retains the retired version on a refusal in the next step") {
    exercise(limits) { (p,db) =>
      val data = Array.fill(17 * piece)(4.toByte)
      val a = artifact(leaf,data)
      for
        _ <- IO.blocking { p.stage(a); p.write(a,leaf,0L,data); p.publish(a,NoFaults.apply) }
        _ <- db.transaction { c =>
          Jdbc.exec(c,"""CREATE FUNCTION manure.refuse_last_piece() RETURNS trigger LANGUAGE plpgsql AS $$
            BEGIN IF OLD.piece = 16 THEN RAISE EXCEPTION 'fixture refused delete'; END IF; RETURN OLD; END $$""")
          Jdbc.exec(c,"CREATE TRIGGER refuse_last_piece BEFORE DELETE ON manure.payload_pieces FOR EACH ROW EXECUTE FUNCTION manure.refuse_last_piece()")
        }
        _ <- IO.blocking {
          intercept[JdbcFailure](p.cleanup(a))
          assert(!p.structureComplete(a,true))
        }
        left <- pieceLengths(db)
        retired <- db.transaction(c => Jdbc.rows(c,"SELECT state FROM manure.payload_versions")(_.getInt(1)))
        _ <- IO(assertEquals((left,retired),(Vector((16L,65536)),Vector(2))))
        _ <- db.transaction(c => Jdbc.exec(c,"DROP TRIGGER refuse_last_piece ON manure.payload_pieces"))
        _ <- IO.blocking(p.cleanupOrphans(Set(a.id))) // Retired even though the id is known.
        remaining <- db.transaction(c => Jdbc.rows(c,"SELECT version FROM manure.payload_versions")(_.getLong(1)))
        _ <- IO(assertEquals(remaining,Vector.empty[Long]))
      yield ()
    }
  }

  test("a staged topology fits the exact configured entry bound or refuses before creating a tree") {
    exercise(limits.copy(cleanupEntries=3)) { (p,_) => IO.blocking {
      val fits = artifact("parent/empty",Array.emptyByteArray)
      val over = artifact("parent/nested/empty",Array.emptyByteArray)
      p.stage(fits)
      assert(p.complete(fits,false))
      assertEquals(intercept[DomainError](p.stage(over)).code,"invalid-manifest")
      assert(!p.structureComplete(over,false))
    }}
  }

  test("orphan scan crosses a page boundary and resumes beyond a full pass of retained versions after reopening") {
    val bounded = limits.copy(cleanupEntries=65)
    val keep = Vector.fill(65)(artifact(leaf,Array.emptyByteArray))
    val known = keep.map(_.id).toSet
    val orphan = artifact(leaf,Array.emptyByteArray)
    PostgresPayloadLeg.migrated.use { config =>
      val open = PostgresPayloadLeg.at(config,bounded)
      open.use(p => IO.blocking {
        keep.foreach(p.stage)
        p.cleanupOrphans(known) // Exactly at the bound.
        p.stage(orphan)
        intercept[IOException](p.cleanupOrphans(known))
        assert(p.structureComplete(orphan,false))
      }) *> open.use(p => IO.blocking {
        p.cleanupOrphans(known)
        assert(!p.structureComplete(orphan,false))
        assert(keep.forall(p.structureComplete(_,false)))
      })
    }.unsafeRunSync()
  }

  test("one large orphan leaves a retired marker at the work limit and resumes after close") {
    val blocks = 257
    val data = Array.fill(blocks * piece)(3.toByte)
    val a = artifact(leaf,data)
    PostgresPayloadLeg.migrated.use { config =>
      val open = PostgresPayloadLeg.at(config,limits)
      JdbcDatabase.resource(config.database).use { db =>
        open.use { p => for
          _ <- IO.blocking {
            p.stage(a)
            data.grouped(chunk).zipWithIndex.foreach((bytes,i) => p.write(a,leaf,i.toLong * chunk,bytes))
            p.publish(a,NoFaults.apply)
            intercept[PayloadExecution.CleanupIncomplete](p.cleanupOrphans(Set.empty))
            assert(!p.structureComplete(a,true))
          }
          left <- pieceLengths(db)
          versions <- db.transaction(c => Jdbc.rows(c,"SELECT state FROM manure.payload_versions")(_.getInt(1)))
          _ <- IO { assertEquals(left.size,33); assertEquals(versions,Vector(2)) }
        yield () } *> open.use { p => for
          _ <- IO.blocking(p.cleanupOrphans(Set.empty))
          left <- pieceLengths(db)
          metadata <- db.transaction(c => Jdbc.rows(c,"""SELECT (SELECT count(*) FROM manure.payload_entries),
            (SELECT count(*) FROM manure.payload_versions),(SELECT count(*) FROM manure.payload_orphan_scan)""")
            (r => (r.getLong(1),r.getLong(2),r.getLong(3))))
          _ <- IO(assertEquals((left,metadata),(Vector.empty,Vector((0L,0L,0L)))))
        yield () }
      }
    }.unsafeRunSync()
  }

  test("a replacement publishes atomically, and its retired predecessor remains pinned until the last close") {
    exercise(limits) { (p,db) =>
      val a = artifact(leaf,Array[Byte](1,2))
      val replacement = artifact(leaf,Array[Byte](3,4)).copy(id=a.id)
      def failAt(at: String)(window: String): Unit = if at == window then throw new IOException("publication stopped")
      for
        _ <- IO.blocking {
          p.stage(a); p.write(a,leaf,0L,Array[Byte](1,2)); p.publish(a,NoFaults.apply)
          Using.resource(p.open(a,leaf)) { first =>
            Using.resource(p.open(a,leaf)) { second =>
              p.stage(replacement); p.write(replacement,leaf,0L,Array[Byte](3,4))
              intercept[IOException](p.publish(replacement,failAt("after_tree_fsync")))
              assert(p.complete(a,true)); assert(p.complete(replacement,false))
              intercept[IOException](p.publish(replacement,failAt("after_rename")))
              assert(p.complete(replacement,true)); assert(!p.complete(replacement,false))
              p.cleanupStage(replacement)
              assertEquals(second.read(0,2).toVector,Vector[Byte](1,2))
            }
            assertEquals(first.read(0,2).toVector,Vector[Byte](1,2))
          }
        }
        current <- pieceLengths(db)
        _ <- IO(assertEquals(current,Vector((0L,2))))
      yield ()
    }
  }
