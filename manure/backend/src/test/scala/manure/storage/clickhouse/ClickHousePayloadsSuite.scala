package manure.storage.clickhouse

import cats.effect.{IO,Resource}
import cats.effect.unsafe.implicits.global
import manure.*
import ponygirls.clickhouse.{ClickHouseEngine,KeyRange,OwnedServer,TestDatabase}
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

  test("a refused prune keeps the retirement marker and a new process resumes it") {
    val a = specimen(Vector.tabulate(3)(n => ManifestEntry(s"empty/$n",true)))
    ClickHousePayloadLeg.database.use { db =>
      val one = ClickHouseLeg.config(db)
      val tight = ClickHouseEngine.resource(one.copy(units=one.units.copy(rows=3))).flatMap(ClickHousePayloadSession.resource)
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
