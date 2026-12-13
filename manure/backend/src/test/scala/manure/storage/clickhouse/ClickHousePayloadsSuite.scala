package manure.storage.clickhouse

import cats.effect.{IO,Resource}
import cats.effect.unsafe.implicits.global
import java.util.Locale
import manure.*
import ponygirls.clickhouse.{ClickHouseEngine,Engines,KeyRange,OwnedServer,TestDatabase,Wire,WireAnswer,WireRequest}
import ponygirls.storage.{StorageFailure,StorageFailureClass}
import scala.util.Using

private object ClickHousePayloadLeg extends PayloadsContract.Persistent:
  def database: Resource[IO,TestDatabase] =
    Resource.make(IO.blocking(new TestDatabase(OwnedServer.required)))(db => IO.blocking(db.close()))
  def session(db: TestDatabase): Resource[IO,ClickHousePayloadSession] =
    ClickHouseLeg.engine(db).flatMap(ClickHousePayloadSession.resource)
  def owned: Resource[IO,Resource[IO,Payloads]] = database.map { db =>
    session(db).map(new ClickHousePayloads(_,PayloadsContract.limits))
  }

final class ClickHousePayloadsSuite extends PayloadsContract(ClickHousePayloadLeg):
  private val MiB = 1024 * 1024
  private val path = "specimen.bin"
  private val limits = PayloadsContract.limits.copy(chunkBytes = 4 * MiB)
  private def specimen(files: Vector[ManifestEntry]): Artifact =
    val bytes = Manifest.validate(files,ArtifactKind.Directory,limits)
    val now = 1700000000.0
    Artifact(SecretCodec.artifactId(),"payloads",ArtifactKind.Directory,Visibility.Public,"owner","token",
      Exact.displayTime(now),now,None,None,UploadState.Uploading,bytes,files.size,bytes,None,now,Manifest.encode(files),Vector.empty,None,None)
  private def run(body: (TestDatabase,ClickHousePayloadSession,Payloads) => Unit): Unit =
    ClickHousePayloadLeg.database.use(db => ClickHousePayloadLeg.session(db).use { session => IO.blocking {
      val p = new ClickHousePayloads(session,limits)
      p.initialize()
      body(db,session,p)
    }}).unsafeRunSync()
  private def head(session: ClickHousePayloadSession): Long = session.run(session.engine.read(_.head))

  test("the piece boundary, the maximum write in one unit, and a read across an answer boundary") { run { (db,session,p) =>
    val data = Array.tabulate(8 * MiB + 1)(i => ((i >>> 19) + i).toByte)
    val a = specimen(Vector(ManifestEntry(path,false,data.length,SecretCodec.sha256(data))))
    def counts: (Long,Long) =
      val row = db.rows("SELECT count() AS n, sum(length(payload)) AS size FROM manure_payload_bytes").head
      (row.whole("n"),row.whole("size"))
    p.stage(a)
    p.write(a,path,0,data.take(MiB))
    assertEquals(counts,(1L,1398104L))
    p.write(a,path,0,data.take(MiB + 1))
    assertEquals(counts,(3L,2796212L))
    val before = head(session)
    p.write(a,path,MiB + 1,data.slice(MiB + 1,5 * MiB + 1))
    assertEquals(head(session),before + 1)
    assertEquals(counts,(8L,8388632L)) // five touched pieces: four full and one byte
    intercept[IllegalArgumentException](p.write(a,path,0,new Array[Byte](4 * MiB + 1)))
    assertEquals(head(session),before + 1)
    p.write(a,path,5 * MiB + 1,data.drop(5 * MiB + 1))
    assert(p.complete(a,false))
    p.publish(a,NoFaults.apply)
    Using.resource(p.open(a,path)) { opened =>
      assert(java.util.Arrays.equals(opened.read(0,8 * MiB),data.take(8 * MiB)))
      assert(java.util.Arrays.equals(opened.read(0,8 * MiB + 1),data))
    }
  }}

  test("truncation followed by growth cannot resurrect masked full pieces or the boundary suffix") { run { (_,_,p) =>
    val bytes = Array.fill(4 * MiB)(17.toByte)
    val retained = MiB + 1
    val prefix = bytes.take(retained)
    val last = Array(99.toByte)
    val expected = prefix ++ new Array[Byte](bytes.length - retained - 1) ++ last
    val a = specimen(Vector(ManifestEntry(path,false,bytes.length,SecretCodec.sha256(expected))))
    p.stage(a)
    p.write(a,path,0,bytes)
    p.truncateTo(a,path,retained)
    p.write(a,path,2 * MiB,Array(88.toByte))
    p.truncateTo(a,path,2 * MiB)
    p.write(a,path,bytes.length - 1,last)
    assert(p.complete(a,false))
    p.publish(a,NoFaults.apply)
    Using.resource(p.open(a,path)) { opened =>
      assert(java.util.Arrays.equals(opened.read(0,bytes.length),expected))
    }
  }}

  test("reopening a published file under a different JVM format locale reads the exact bytes") {
    val bytes = Exact.utf8("nonzero data")
    val a = specimen(Vector(ManifestEntry(path,false,bytes.length,SecretCodec.sha256(bytes))))
    def locale(value: Locale): Resource[IO,Unit] = Resource.make(IO.blocking {
      val old = Locale.getDefault(Locale.Category.FORMAT)
      Locale.setDefault(Locale.Category.FORMAT,value)
      old
    })(old => IO.blocking(Locale.setDefault(Locale.Category.FORMAT,old))).map(_ => ())
    locale(Locale.US).use { _ => ClickHousePayloadLeg.database.use { db =>
      ClickHousePayloadLeg.session(db).use { session => IO.blocking {
        val p = new ClickHousePayloads(session,limits)
        p.initialize(); p.stage(a); p.write(a,path,0L,bytes); p.publish(a,NoFaults.apply)
      }} *> ClickHousePayloadLeg.session(db).use { session =>
        locale(Locale.forLanguageTag("ar-EG")).use { _ => IO.blocking {
          assertEquals(String.format("%d",Int.box(1)),"١")
          val p = new ClickHousePayloads(session,limits)
          p.initialize()
          Using.resource(p.open(a,path))(opened => assertEquals(opened.read(0,bytes.length).toVector,bytes.toVector))
        }}
      }
    }}.unsafeRunSync()
  }

  test("an orphan after a full 64-root page is removed without touching the retained roots") { run { (_,session,p) =>
    val known = Vector.tabulate(64)(i => specimen(Vector(ManifestEntry("dir",true))).copy(id="0" * 30 + f"$i%02x"))
    val orphan = specimen(Vector(ManifestEntry("dir",true))).copy(id="f" * 32)
    session.run(session.writing { _ =>
      known.foreach(p.stage)
      p.stage(orphan)
    })
    p.cleanupOrphans(known.map(_.id).toSet)
    assert(!p.structureComplete(orphan,false))
    known.foreach(a => assert(p.structureComplete(a,false),clue(a.id)))
  }}

  test("a retirement at 64 index rows and at 65 keeps its marker through every nonempty page") { run { (_,session,p) =>
    def remove(entries: Int,units: Long): Unit =
      val a = specimen(Vector.tabulate(entries)(n => ManifestEntry(("🍃" * 1021) + s"/$n",true)))
      p.stage(a)
      val start = head(session)
      p.cleanup(a)
      assertEquals(head(session) - start,units)
      assert(!p.structureComplete(a,false))
    remove(63,3L) // 63 explicit entries and a manifest marker; detach, 1 page, remove marker.
    remove(64,4L)
  }}

  test("bytes from a dropped unit are unreadable and the same range can be committed later") { run { (db,session,p) =>
    val bytes = Exact.utf8("range")
    val a = specimen(Vector(ManifestEntry(path,false,bytes.length,SecretCodec.sha256(bytes))))
    val receipt = Receipt(a.id,path,0L,bytes.length,SecretCodec.sha256(bytes))
    val refused = new IllegalStateException("stop before commit")
    p.stage(a)
    val before = head(session)
    val result = session.run(session.writing { _ =>
      p.write(a,path,0,bytes)
      assert(!p.receiptValid(a,receipt))
      throw refused
    }.attempt)
    assert(result.left.toOption.contains(refused))
    assertEquals(head(session),before)
    assertEquals(db.rows("SELECT count() AS n FROM manure_payload_bytes").head.whole("n"),1L)
    assert(!p.receiptValid(a,receipt))
    assert(!p.complete(a,false))
    p.write(a,path,0,bytes)
    assert(p.receiptValid(a,receipt))
  }}

  test("reopening after interruption of the second probe resumes the committed retirement cursor") {
    val a = specimen(Vector.tabulate(64)(n => ManifestEntry(s"empty/$n",true)))
    val interrupted = new IllegalStateException("before the second inventory probe")
    ClickHousePayloadLeg.database.use { db =>
      val real = db.wire()
      val wire = new Wire:
        def send(request: WireRequest): WireAnswer =
          val parameters = request.query.toMap
          if parameters.get("param_kind").contains("manure.payload.inventory") &&
            parameters.get("param_key").exists(key => key.startsWith("data/") && key.endsWith("/1")) then throw interrupted
          real.send(request)
      def at(s: ClickHousePayloadSession): Payloads = new ClickHousePayloads(s,limits)
      def marker(s: ClickHousePayloadSession): IO[Vector[(Long,Long)]] = s.engine.read { view =>
        view.range(KeyRange("manure.payload.retired",a.id+"/",None,1,false)).map(r => (r.columns.n1,r.columns.n2))
      }
      ClickHousePayloadLeg.session(db).use(s => IO.blocking { val p = at(s); p.initialize(); p.stage(a) }) *>
        Engines.over(db,Engines.Units,wire).flatMap(ClickHousePayloadSession.resource).use { s => for
          result <- IO.blocking(at(s).cleanup(a)).attempt
          pending <- marker(s)
          _ <- IO {
            assert(result.left.toOption.contains(interrupted))
            assertEquals(pending,Vector((64L,65L)))
          }
        yield () } *> ClickHousePayloadLeg.session(db).use { s => for
          before <- s.engine.read(_.head)
          _ <- IO.blocking(at(s).cleanup(a))
          after <- s.engine.read(_.head)
          pending <- marker(s)
          _ <- IO { assertEquals(after - before,2L); assert(pending.isEmpty) }
        yield () }
    }.unsafeRunSync()
  }

  test("a refused prune keeps the retirement marker and a new process resumes it") {
    val a = specimen(Vector.tabulate(16)(n => ManifestEntry(s"empty/$n",true)))
    ClickHousePayloadLeg.database.use { db =>
      val one = ClickHouseLeg.config(db)
      val tight = ClickHouseEngine.resource(one.copy(units=one.units.copy(rows=10))).flatMap(ClickHousePayloadSession.resource)
      def at(s: ClickHousePayloadSession): Payloads = new ClickHousePayloads(s,limits)
      def marker(s: ClickHousePayloadSession): IO[Boolean] = s.engine.read { view =>
        view.range(KeyRange("manure.payload.retired",a.id+"/",None,1,false)).nonEmpty
      }
      ClickHousePayloadLeg.session(db).use(s => IO.blocking { val p = at(s); p.initialize(); p.stage(a) }) *>
        tight.use { s => for
          result <- IO.blocking(at(s).cleanup(a)).attempt
          pending <- marker(s)
          live <- IO.blocking(at(s).structureComplete(a,false))
          _ <- IO {
            assert(result.left.toOption.exists(error => StorageFailure.classOf(error).contains(StorageFailureClass.UnitTooLarge)))
            assert(pending)
            assert(!live)
          }
        yield () } *> ClickHousePayloadLeg.session(db).use { s => for
          _ <- IO.blocking(at(s).cleanupOrphans(Set.empty))
          pending <- marker(s)
          data <- s.engine.read(_.range(KeyRange("manure.payload.data","",None,1,false)))
          _ <- IO { assert(!pending); assert(data.isEmpty) }
        yield () }
    }.unsafeRunSync()
  }

  test("an orphan pass commits its checkpoint and revisits a root moved before that checkpoint") { run { (_,session,p) =>
    val bounded = new ClickHousePayloads(session,limits,orphanPassUnits=1)
    val known = Vector.fill(64)(specimen(Vector(ManifestEntry("dir",true))))
    val orphan = specimen(Vector(ManifestEntry("dir",true)))
    session.run(session.writing { _ =>
      known.foreach(p.stage)
      p.stage(orphan)
    })
    val before = head(session)
    def pass(keep: Vector[Artifact]): Unit = session.run(session.writing(_ => bounded.cleanupOrphans(keep.map(_.id).toSet)))
    intercept[PayloadExecution.CleanupIncomplete](pass(known))
    assertEquals(head(session),before + 1)
    assert(p.structureComplete(orphan,false))
    p.cleanup(known.head) // Swaps the last root into the first slot, before the saved scan position.
    val retained = known.tail
    intercept[PayloadExecution.CleanupIncomplete](pass(retained))
    assert(!p.structureComplete(orphan,false))
    val retainedIds = retained.map(_.id).toSet
    intercept[PayloadExecution.CleanupIncomplete](bounded.cleanupOrphans(retainedIds))
    p.cleanupOrphans(retainedIds)
    retained.foreach(a => assert(p.structureComplete(a,false),clue(a.id)))
  }}

  test("the production ClickHouse payload limit is 64 MiB per file") {
    assertEquals(ClickHousePayloads.SupportedFileBytes,67108864L)
  }

  test("stage accepts the configured file limit and refuses one byte more without installing a root") { run { (_,session,_) =>
    val bound = MiB.toLong + 1
    val p = new ClickHousePayloads(session,limits.copy(maxFileBytes=bound))
    val fits = specimen(Vector(ManifestEntry(path,false,bound,"0" * 64)))
    val over = specimen(Vector(ManifestEntry(path,false,bound + 1,"0" * 64)))
    p.stage(fits)
    val before = head(session)
    assertEquals(intercept[DomainError](p.stage(over)).code,"invalid-manifest")
    assertEquals(head(session),before)
    val present = session.run(session.engine.read { view =>
      view.getAll(Vector(ClickHousePayloads.Root -> fits.id,ClickHousePayloads.Root -> over.id),Nil).rows
    })
    assertEquals(present.map(_.isDefined),Vector(true,false))
  }}

  test("a retirement skipped for a pin is reaped when the last handle closes between passes") { run { (_,session,_) =>
    val p = new ClickHousePayloads(session,limits,orphanPassUnits=1)
    val bytes = Exact.utf8("pinned until close")
    val a = specimen(Vector(ManifestEntry(path,false,bytes.length,SecretCodec.sha256(bytes))))
    def pass(): Unit = p.cleanupOrphans(Set.empty)
    def pending: Boolean = session.run(session.engine.read { view =>
      view.range(KeyRange(ClickHousePayloads.Retired,a.id + "/",None,1,false)).nonEmpty
    })
    p.stage(a)
    p.write(a,path,0L,bytes)
    p.publish(a,NoFaults.apply)
    Using.resource(p.open(a,path)) { opened =>
      p.cleanup(a)
      intercept[PayloadExecution.CleanupIncomplete](pass()) // Move from roots to retirements.
      intercept[PayloadExecution.CleanupIncomplete](pass()) // Skip the pinned retirement.
      assert(pending)
      assertEquals(opened.read(0,bytes.length).toVector,bytes.toVector)
    }
    intercept[PayloadExecution.CleanupIncomplete](pass()) // Revisit and prune the now-unpinned version.
    intercept[PayloadExecution.CleanupIncomplete](pass()) // Remove the marker.
    pass()
    assert(!pending)
  }}

  test("the ClickHouse stage ceiling applies even when the general limit is higher") { run { (_,session,p) =>
    val bound = 67108864L
    assert(limits.maxFileBytes > bound)
    val fits = specimen(Vector(ManifestEntry(path,false,bound,"0" * 64)))
    val over = specimen(Vector(ManifestEntry(path,false,bound + 1,"0" * 64)))
    p.stage(fits)
    assertEquals(intercept[DomainError](p.stage(over)).code,"invalid-manifest")
    val rows = session.run(session.engine.read { view =>
      view.getAll(Vector(ClickHousePayloads.Root -> fits.id,ClickHousePayloads.Root -> over.id),Nil).rows
    })
    assertEquals(rows.map(_.isDefined),Vector(true,false))
  }}
