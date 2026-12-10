package manure.storage.postgres

import cats.effect.IO
import cats.effect.unsafe.implicits.global
import java.security.MessageDigest
import java.util.concurrent.{CountDownLatch,TimeUnit}
import manure.*
import manure.plugins.RuntimeServices
import org.http4s.{Header,Method,Request,Status,Uri}
import org.typelevel.ci.CIString
import ponygirls.runtime.JdbcDatabase
import scala.concurrent.duration.*

final class PostgresPayloadRuntimeSuite extends munit.FunSuite:
  private val leaf = "file.bin"
  private val origin = ApiOrigin.parse(PayloadHttpContract.origin)
  private val maxFile = 8 * 1024 * 1024

  private def run(body: (Config,RuntimeServices,Identity) => IO[Unit]): Unit =
    PostgresPayloadLeg.settings.use { settings =>
      IO.blocking(Config.load(settings.path)).flatMap { parsed =>
        val config = parsed.copy(apiOrigin=origin,port=origin.port,limits=parsed.limits.copy(maxFileBytes=maxFile))
        Main.resources(config).use(services => body(config,services,new Auth(config.users).authenticate(settings.ownerToken).get))
      }
    }.unsafeRunSync()

  private def upload(services: RuntimeServices,identity: Identity,size: Int,chunk: Int): IO[Artifact] =
    val bytes = new Array[Byte](chunk)
    new java.util.Random(12493L).nextBytes(bytes)
    val digest = MessageDigest.getInstance("SHA-256")
    val parts = size / chunk
    (0 until parts).foreach(_ => digest.update(bytes))
    val file = ManifestEntry(leaf,false,size,SecretCodec.hex(digest.digest()))
    val request = InitUpload("payload runtime",ArtifactKind.File,Visibility.Public,Vector(file),None,Vector.empty,None,None)
    services.artifacts.init(identity,request).flatMap { made =>
      (0 until parts).foldLeft(IO.unit)((work,i) => work *> services.artifacts.putChunk(identity,made.artifact.id,leaf,
        i.toLong * chunk,bytes,SecretCodec.sha256(bytes)).void).as(made.artifact)
    }

  test("a stalled PostgreSQL payload hash does not hold a metadata transaction open") { run { (config,services,identity) =>
    JdbcDatabase.resource(config.database).use { locker => JdbcDatabase.resource(config.database).use { observer =>
      val locked = new CountDownLatch(1)
      val release = new CountDownLatch(1)
      def hashBlocked: IO[Unit] = observer.transaction { c =>
        Jdbc.rows(c,"""SELECT EXISTS(SELECT 1 FROM pg_stat_activity
          WHERE datname=current_database() AND wait_event_type='Lock' AND query LIKE 'SELECT piece,bytes FROM manure.payload_pieces%')""")(_.getBoolean(1)).head
      }.flatMap(blocked => if blocked then IO.unit else IO.sleep(10.millis) *> IO.defer(hashBlocked))
      for
        a <- upload(services,identity,config.limits.chunkBytes,config.limits.chunkBytes)
        holding <- locker.transaction { c =>
          Jdbc.exec(c,"LOCK TABLE manure.payload_pieces IN ACCESS EXCLUSIVE MODE")
          locked.countDown()
          if !release.await(10,TimeUnit.SECONDS) then fail("fixture never released the piece table")
        }.start
        _ <- IO.blocking(assert(locked.await(5,TimeUnit.SECONDS),"fixture did not lock the piece table"))
        finishing <- services.artifacts.finish(identity,a.id).start
        available <- (hashBlocked.timeout(5.seconds) *> observer.transaction { c =>
          Jdbc.rows(c,"SELECT pg_try_advisory_xact_lock(714159263)")(_.getBoolean(1)).head
        }).guarantee(IO(release.countDown()))
        _ <- holding.joinWithNever
        result <- finishing.joinWithNever
        _ <- IO {
          assert(available,"metadata writer was held during the payload hash")
          assertEquals(result.state,UploadState.Ready)
        }
      yield ()
    }}
  }}

  test("restart repairs valid receipts even when their first byte read outlasts the metadata idle bound") {
    PostgresPayloadLeg.settings.use { settings => IO.blocking(Config.load(settings.path)).flatMap { base =>
      val identity = new Auth(base.users).authenticate(settings.ownerToken).get
      val chunk = base.limits.chunkBytes
      val idle = 1.second
      val config = base.copy(database=base.database.copy(limits=base.database.limits.copy(idleTransactionTimeout=idle)))
      val locked = new CountDownLatch(1)
      val release = new CountDownLatch(1)
      assertEquals(base.database.limits.idleTransactionTimeout,30.seconds)
      Main.resources(base).use(services => upload(services,identity,2 * chunk,chunk)).flatMap { a =>
        JdbcDatabase.resource(base.database).use { locker => JdbcDatabase.resource(base.database).use { observer =>
          def scanning: IO[Unit] = observer.transaction { c =>
            Jdbc.rows(c,"""SELECT EXISTS(SELECT 1 FROM pg_stat_activity WHERE datname=current_database()
              AND wait_event_type='Lock' AND query LIKE 'SELECT piece,bytes FROM manure.payload_pieces%')""")(_.getBoolean(1)).head
          }.flatMap(blocked => if blocked then IO.unit else IO.sleep(10.millis) *> IO.defer(scanning))
          for
            holding <- locker.transaction { c =>
              Jdbc.exec(c,"LOCK TABLE manure.payload_pieces IN ACCESS EXCLUSIVE MODE")
              locked.countDown()
              if !release.await(10,TimeUnit.SECONDS) then fail("fixture never released the piece table")
            }.start
            _ <- IO.blocking { val entered = locked.await(5,TimeUnit.SECONDS); assert(entered) }
            restarted <- Main.resources(config).use(services => services.artifacts.status(identity,a.id)).start
            _ <- (scanning.timeout(5.seconds) *> IO.sleep(idle + 250.millis)).guarantee(IO(release.countDown()))
            _ <- holding.joinWithNever
            progress <- restarted.joinWithNever
            _ <- IO(assertEquals(progress.files.map(_.receivedBytes),Vector(2L * chunk)))
          yield ()
        }}
      }
    }}.unsafeRunSync()
  }

  test("termination of the dedicated PostgreSQL writer session signals a permanent store fault") { run { (config,services,_) =>
    JdbcDatabase.resource(config.database).use { db =>
      for
        killed <- db.transaction(c => Jdbc.rows(c,"""SELECT pg_terminate_backend(pid) FROM pg_locks
          WHERE locktype='advisory' AND objsubid=2 AND granted
            AND database=(SELECT oid FROM pg_database WHERE datname=current_database())""")(_.getBoolean(1)))
        _ <- IO(assertEquals(killed,Vector(true)))
        loss <- services.storeFault.signal.attempt.timeout(10.seconds)
        _ <- IO(assertEquals(loss.left.toOption.collect { case e: DomainError => e.code },Some("payload-store-lost")))
      yield ()
    }
  }}

  test("a full HTTP response reads one bounded database block per MiB and returns every byte") { run { (config,services,identity) =>
    JdbcDatabase.resource(config.database).use { db =>
      for
        staged <- upload(services,identity,maxFile,config.limits.chunkBytes)
        a <- services.artifacts.finish(identity,staged.id)
        // Observe actual payload SELECT units in PostgreSQL, without imposing artificial network delays.
        _ <- db.transaction { c =>
          Jdbc.exec(c,"ALTER TABLE manure.payload_pieces RENAME TO recorded_payload_pieces")
          Jdbc.exec(c,"CREATE TABLE manure.test_payload_reads (unit bigint PRIMARY KEY)")
          Jdbc.exec(c,"""CREATE FUNCTION manure.record_payload_read(value bytea) RETURNS bytea LANGUAGE plpgsql AS $$
            BEGIN INSERT INTO manure.test_payload_reads VALUES (txid_current()) ON CONFLICT DO NOTHING; RETURN value; END $$""")
          Jdbc.exec(c,"""CREATE VIEW manure.payload_pieces AS
            SELECT entry,piece,manure.record_payload_read(bytes) AS bytes FROM manure.recorded_payload_pieces""")
        }
        response <- services.http.app.run(Request[IO](Method.GET,Uri.unsafeFromString(s"/api/current/artifacts/${a.id}/files/$leaf/content"))
          .putHeaders(Header.Raw(CIString("Host"),PayloadHttpContract.authority)))
        digest = MessageDigest.getInstance("SHA-256")
        size <- response.body.chunks.evalMap(c => IO { digest.update(c.toArray); c.size.toLong }).compile.fold(0L)(_ + _)
        units <- db.transaction(c => Jdbc.rows(c,"SELECT count(*) FROM manure.test_payload_reads")(_.getLong(1)).head)
        _ <- IO {
          assertEquals(response.status,Status.Ok)
          assertEquals(response.headers.get(CIString("Content-Length")).map(_.head.value),Some(maxFile.toString))
          assertEquals(size,maxFile.toLong)
          assertEquals(SecretCodec.hex(digest.digest()),a.manifest.head.sha256)
          assertEquals(units,8L)
        }
      yield ()
    }
  }}

  test("startup continues bounded orphan cleanup past retained artifact IDs") {
    PostgresPayloadLeg.settings.use { settings => IO.blocking(Config.load(settings.path)).flatMap { parsed =>
      val config = parsed.copy(limits=parsed.limits.copy(cleanupEntries=3))
      val identity = new Auth(config.users).authenticate(settings.ownerToken).get
      val empty = ManifestEntry(leaf,false,0L,SecretCodec.sha256(Array.emptyByteArray))
      val request = InitUpload("payload runtime",ArtifactKind.File,Visibility.Public,Vector(empty),None,Vector.empty,None,None)
      def addUpload(services: RuntimeServices): IO[Artifact] =
        services.artifacts.init(identity,request).flatMap(made => services.artifacts.finish(identity,made.artifact.id))
      Main.resources(config).use { services => for
        first <- addUpload(services)
        second <- addUpload(services)
        third <- addUpload(services)
        orphan = third.copy(id=SecretCodec.artifactId(),state=UploadState.Uploading)
        _ <- IO.blocking(services.payloads.stage(orphan))
      yield (Vector(first,second,third),orphan) }.flatMap { (known,orphan) =>
        Main.resources(config).use { services => IO.blocking {
          assert(!services.payloads.structureComplete(orphan,false))
          assert(known.forall(services.payloads.structureComplete(_,true)))
        }}
      }
    }}.unsafeRunSync()
  }
