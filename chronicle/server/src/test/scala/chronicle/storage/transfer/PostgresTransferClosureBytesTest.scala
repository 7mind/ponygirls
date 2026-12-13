package chronicle.storage.transfer

import cats.effect.{IO, Resource}
import cats.effect.unsafe.implicits.global
import chronicle.{Fixtures as PgFixtures, Wire as ProductWire, *}
import chronicle.api.{ClientEnvelope, Operation, RawFile}
import chronicle.storage.files.{DiskByteFixture, ObjectId, Shard}
import io.circe.Json
import java.nio.file.{Files, Path, StandardOpenOption}
import java.util.{Base64, Random, UUID}
import java.util.concurrent.atomic.AtomicInteger
import scala.collection.mutable
import scala.concurrent.duration.*
import scala.jdk.CollectionConverters.*
import scala.util.Using
import Manifest.*
import PostgresFrozenTransferArchiveFiles.RootBytes
import PostgresTransferBlockSeam.*
import PostgresTransferClosureBytes.{Evidence, Source}
import PostgresTransferFenceFixture.*

final class PostgresTransferClosureBytesTest extends munit.FunSuite {
  import UploadFixtures.*
  private val PieceCase = "a blocked publication payload is closed through its piece blocks"
  private val BlockedCase = "blocked fields close in both directions over independently authored bytes, after reopen and under two bounds"
  private val StreamedCase = "a streamed attribute value is an owner of its blocks"
  private val StoreCase = "a store's origin files are closed through blocks and independent windows; an empty file admits no block"
  private val EpochCase = "each historical prefix of a shared epoch is hashed on its own, whatever the last origin length proves"
  private val ShortCase = "a short historical prefix bound to the digest of the whole origin is refused after a correct origin pass"
  private val ExtentsCase = "extents are hashed from the held root independently of the readers; a changed object, a wrong root and lost authority refuse"

  // Q619: the limit of a case of this unit that plants real data and measured above 10 s at a host load of about 60-70
  // is three times its largest completed time, rounded up to the next 15 s. Seconds of the six completed runs (run
  // start load 68.5, 69.1, 69.6, 68.8, 57.2, 40.9; the coordinator's verification ran beside them); the case of the pieces
  // completed in the last two runs only (it failed in the four before for a reason of its fixture, in 2.0 to 7.4 s):
  //   blocked  30.0 30.1 29.3 32.2 29.4 23.7 -> 3 x 32.227 =  96.7 -> 105 s
  //   streamed 27.7* 78.7 74.6 68.3 56.5 50.1 -> 3 x 78.684 = 236.1 -> 240 s  (*: before the case was split; it failed at 32 s)
  //   store    22.7 23.1 20.5 21.4 17.9 18.6 -> 3 x 23.105 =  69.3 ->  75 s
  //   extents  30.7 24.7 28.8 27.1 22.2 19.1 -> 3 x 30.735 =  92.2 -> 105 s
  //   epoch     9.6 11.7 10.7 10.5  7.1  4.7 -> 3 x 11.702 =  35.1 ->  45 s
  //   short     9.2 10.5 10.4 10.7  6.9  4.6 -> 3 x 10.659 =  32.0 ->  45 s
  //   piece                              13.4  9.8 -> 3 x 13.414 =  40.2 ->  45 s
  // The corrupt-snapshot case measured below 10 s (9.4 9.0 9.9 9.1 6.6 4.8) and keeps munit's own limit.
  private val limits: Map[String,FiniteDuration] = Map(
    BlockedCase -> 105.seconds, StreamedCase -> 240.seconds, StoreCase -> 75.seconds, EpochCase -> 45.seconds,
    ShortCase -> 45.seconds, ExtentsCase -> 105.seconds, PieceCase -> 45.seconds)
  private var running = Option.empty[String]
  override def munitTimeout: Duration = running.flatMap(limits.get).getOrElse(super.munitTimeout)
  override def munitTestTransforms: List[TestTransform] = super.munitTestTransforms :+
    new TestTransform("limit of the case by its name",t => t.withBody { () => running = Some(t.name); try t.body() finally running = None })
  private val wide = Bounds.Production
  private val one = Bounds(1,wide.bytes)
  private def run[A](io: IO[A]): A = io.unsafeRunSync()
  private def refuse(code: Refusal)(io: IO[?]): Unit = assertEquals(intercept[TransferFailure](run(io)).code,code)
  private def withBase[A](use: Path => A): A = {
    val path = Files.createTempDirectory("chronicle-closure-bytes")
    try use(path) finally Using.resource(Files.walk(path))(_.iterator().asScala.toVector.reverse.foreach(Files.delete))
  }
  private def freezeRequest(placement: Placement = Placement.Store): FreezeRequest = PostgresTransferFenceFixture.request(placement)
  private def sha(text: String): String = ProductWire.hash(text)
  private def blocks(count: Long): Long = (count + BlockBytes - 1) / BlockBytes

  /** The published preparation's streams, with chosen kinds replaced by an edited copy of the real stream (one record a
    * page, an index for a cursor): the bytes under test come from the real readers, the edit is the planted fault. */
  private final class Tampered(real: PostgresTransferPreparation, snapshot: Digest, edits: Map[Kind,Vector[Record] => Vector[Record]]) extends Source {
    val reached = mutable.ArrayBuffer.empty[Kind]
    val windows = new AtomicInteger(0)
    private val edited = mutable.Map.empty[Kind,Vector[Record]]
    private def scan(kind: Kind, after: Option[Cursor], acc: Vector[Record]): IO[Vector[Record]] =
      real.page(kind,after,wide).flatMap(p => if (p.next.isEmpty) IO.pure(acc ++ p.records) else scan(kind,p.next,acc ++ p.records))
    private def rows(kind: Kind, edit: Vector[Record] => Vector[Record]): IO[Vector[Record]] = IO.defer {
      edited.get(kind).fold(scan(kind,None,Vector.empty).map(edit).flatTap(v => IO(edited(kind) = v)))(IO.pure)
    }
    def page(kind: Kind, after: Option[Cursor], bounds: Bounds): IO[Page] = IO(reached += kind) *> (edits.get(kind) match {
      case None => real.page(kind,after,bounds)
      case Some(edit) => rows(kind,edit).map { all =>
        val at = after.fold(0)(_.position match {
          case CursorPosition.Keyset(Key(_,Vector(Part.Num(n)))) => n.toInt + 1
          case other => fail(s"unexpected cursor $other")
        })
        Page(all.slice(at,at + 1),Option.when(at + 1 < all.size)(Cursor(kind,snapshot,CursorPosition.Keyset(Key(kind,Vector(Part.Num(at.toLong)))))))
      }
    })
    def fileWindow(file: FileId, offset: Long, length: Int): IO[Bytes] = IO(windows.incrementAndGet()) *> real.fileWindow(file,offset,length)
    def requireUnchanged: IO[Unit] = real.requireUnchanged
  }

  private def opened(db: Database, config: Config, fence: PostgresTransferFence, f: Frozen, base: Path,
    root: Option[PostgresTransferPreparation.RootBorrow] = None): Resource[IO,PostgresTransferPreparation] =
    PostgresTransferPreparation.open(fence,f,base,db.profiles,config.indexingPolicy.defaultEnabled,root)

  private def report(label: String, e: Evidence): Unit = println(s"CLOSURE BYTES $label $e")

  /** The proof on a fresh handle: the preparation is published once and every proof reopens it. */
  private def proven[A](db: Database, config: Config, fence: PostgresTransferFence, f: Frozen, base: Path,
    root: Option[PostgresTransferPreparation.RootBorrow] = None)(use: PostgresTransferPreparation => IO[A]): A = {
    run(opened(db,config,fence,f,base,root).use(use))
  }
  private def publish(db: Database, config: Config, fence: PostgresTransferFence, f: Frozen, base: Path,
    root: Option[PostgresTransferPreparation.RootBorrow] = None, record: Bounds = one): Unit =
    proven(db,config,fence,f,base,root)(_.prepareForSeal(record,wide))
  private def faulty(p: PostgresTransferPreparation, f: Frozen, edits: (Kind,Vector[Record] => Vector[Record])*): Tampered =
    new Tampered(p,ExportWitness.Source(f).snapshot,edits.toMap)
  private def block(r: Record): Record.ValueBlock = r.asInstanceOf[Record.ValueBlock]

  test(BlockedCase) {
    owned { fixture =>
      fixture.db.initialize()
      val noise = new Array[Byte](BlockBytes*3/4+65536)
      new Random(47L).nextBytes(noise)
      val config = fixture.config.copy(annotation=fixture.config.annotation.copy(model=Base64.getEncoder.withoutPadding().encodeToString(noise)))
      Using.resource(new Database(config,IndexProfileCatalog.current(config))) { db =>
        db.initialize()
        val configured = db.profiles.preferred
        // The test's own canonical bytes: a registry descriptor, and a checkpoint payload kept as stored text whose
        // multibyte scalar straddles the first grid cut.
        val semantic = canonicalJson(configured.descriptor)
        assert(semantic.size > BlockBytes)
        val archive = new PostgresArchive(fixture.db,fixture.config)
        val ingest = archive.ingest("a",PgFixtures.snapshot())
        val claim = archive.claim(archive.knownProfiles,ClaimScope.Owner("a"),300).get
        assertEquals(claim.jobId,ingest.jobId)
        def decision(summary: String): Json = {
          import ProblemPassages.{Decision, Part, Point}
          CheckpointJson.decision(Decision(Vector(Part(Point(0,0),Point(1,0),false,summary,Nil))))
        }
        val scalar = "😀"
        val prefix = utf8(decision(scalar).noSpaces).indexOfSlice(utf8(scalar))
        val accepted = decision("x" * (BlockBytes-prefix-1) + scalar)
        val opaque = utf8(accepted.noSpaces)
        assertEquals(opaque.indexOfSlice(utf8(scalar)),BlockBytes-1)
        val work = IndexCheckpoints.annotation(claim,0,Json.arr(Json.fromString("fixture window"),Json.Null))
        archive.checkpoint(claim,work,accepted)
        archive.fail(claim,"model-timeout",IndexingStage.Annotation)
        val fence = current(db)
        val frozen = run(fence.freeze(freezeRequest()))
        withBase { base =>
          publish(db,config,fence,frozen,base)
          val authored = blocks(semantic.size) + blocks(opaque.size)
          def good(bounds: Bounds): Evidence = proven(db,config,fence,frozen,base) { p =>
            PostgresTransferClosureBytes.check(fence,frozen,p,None,bounds)
          }
          val first = good(wide)
          val narrow = good(one)
          report("blocked wide",first); report("blocked one-record",narrow)
          assertEquals((first.blockedFields,first.blocks,first.blockBytes),(2L,authored,(semantic.size + opaque.size).toLong))
          assertEquals((narrow.blockedFields,narrow.blocks,narrow.blockBytes),(first.blockedFields,first.blocks,first.blockBytes))
          assertEquals((first.files,first.extents),(1L,0L))
          assert(first.peakWindowBytes == BlockBytes && narrow.peakPageRecords == 1 && narrow.peakPageFrameBytes <= wide.bytes)
          val other = frozen.copy(header=frozen.header.copy(frozenAt=frozen.header.frozenAt.plusSeconds(1)))
          refuse(Refusal.SourceChanged)(opened(db,config,fence,frozen,base).use(p => PostgresTransferClosureBytes.check(fence,other,p,None,wide)))
          refuse(Refusal.Limit)(opened(db,config,fence,frozen,base).use(p => PostgresTransferClosureBytes.check(fence,frozen,p,None,Bounds(1,1L))))

          def withBlocks(edit: Vector[Record] => Vector[Record]): IO[Evidence] =
            opened(db,config,fence,frozen,base).use { p =>
              PostgresTransferClosureBytes.checkWith(fence,frozen,faulty(p,frozen,Kind.ValueBlock -> edit),None,wide)
            }
          val all = run(opened(db,config,fence,frozen,base).use { p =>
            def scan(after: Option[Cursor], acc: Vector[Record]): IO[Vector[Record]] =
              p.page(Kind.ValueBlock,after,wide).flatMap(pg => if (pg.next.isEmpty) IO.pure(acc ++ pg.records) else scan(pg.next,acc ++ pg.records))
            scan(None,Vector.empty)
          })
          assertEquals(all.size.toLong,authored)
          val lastParent = block(all.last).parent
          val firstParent = block(all.head).parent
          assertNotEquals(lastParent,firstParent)
          // the stored block bytes are the authored ones
          assertEquals(all.map(block).filter(_.parent == lastParent).flatMap(_.bytes),opaque)

          // 1. The last block of one field is gone and one is added under another valid parent: the count is the same.
          val substituted = all.dropRight(1) :+ Record.ValueBlock(firstParent,block(all.head).field,0L,block(all.head).bytes)
          assertEquals(substituted.size,all.size)
          refuse(Refusal.ManifestMismatch)(withBlocks(_ => substituted))
          // a missing late block, and a missing interior one
          refuse(Refusal.ManifestMismatch)(withBlocks(_.dropRight(1)))
          refuse(Refusal.ManifestMismatch)(withBlocks(_.patch(1,Nil,1)))
          // an extra block at EOF under the last parent, a duplicate, a reordered pair and a wrong field
          refuse(Refusal.ManifestMismatch)(withBlocks(v => v :+ block(v.last).copy(offset=block(v.last).offset + BlockBytes)))
          refuse(Refusal.ManifestMismatch)(withBlocks(v => v.patch(1,Vector(v(0),v(1)),1)))
          refuse(Refusal.ManifestMismatch)(withBlocks(v => v.updated(0,v(1)).updated(1,v(0))))
          refuse(Refusal.ManifestMismatch)(withBlocks(v => v.updated(0,block(v(0)).copy(field=ValueField.Message))))
          // 2. One byte of the scalar that straddles the cut changes; the stored length does not.
          def flipped(v: Vector[Record], at: Int, byte: Int): Vector[Record] = {
            val b = block(v(at))
            v.updated(at,b.copy(bytes=b.bytes.updated(byte,(b.bytes(byte) ^ 1).toByte)))
          }
          val straddling = all.indexWhere(b => block(b).parent == lastParent && block(b).offset == 0L)
          refuse(Refusal.InvalidBytes)(withBlocks(flipped(_,straddling,BlockBytes - 1)))
          refuse(Refusal.InvalidBytes)(withBlocks(flipped(_,all.size - 1,0)))
          // the same proof still passes on a clean reopen
          assertEquals(good(wide).blocks,authored)
        }
      }
    }
  }

  test(StreamedCase) {
    owned { f =>
      import chronicle.ProblemPassages.{Decision,Part,Point}
      import ponygirls.retrieval.ProjectionAttribute
      f.db.initialize()
      val archive = new PostgresArchive(f.db,f.config)
      val count = 192
      val input = PiecesPreparationContract.request(count,None,0)
      val session = archive.ingest("a",input).sessionId
      val claim = archive.claim(Set(f.config.profile),ClaimScope.Owner("a"),300).get
      def tags(position: Int): List[String] = List.tabulate(16)(j => f"$position%03d-$j%02d" + "\u0001"*56 + "😀")
      val rows = ProblemPublicationFixtures.build(claim,(window,_) => Decision(window.fragments.zipWithIndex.map { (part,i) =>
        Part(Point(i,0),Point(i+1,0),false,"recorded observation",tags(part.messagePosition))
      }))
      assert(archive.publishProblems(claim,ProblemsPublication.rows(rows)))
      val generation = archive.session("a",session).view.generationId.get
      val expected = SessionProjection.publishedAttributes(SessionProjection.Publication(generation,1,None,input.metadata,
        List.tabulate(count)(tags).flatten)).sorted(using ProjectionAttribute.ordering)
      val oracle = canonicalJson(Json.fromValues(expected.map(p => Json.arr(Json.fromString(p.key.value),Json.fromString(p.value.value)))))
      assert(oracle.size > BlockBytes)
      val fence = current(f.db)
      val frozen = run(fence.freeze(freezeRequest()))
      withBase { base =>
        publish(f.db,f.config,fence,frozen,base)
        val got = proven(f.db,f.config,fence,frozen,base)(p => PostgresTransferClosureBytes.check(fence,frozen,p,None,wide))
        report("streamed attributes",got)
        assert(got.blockedFields >= 1 && got.blocks >= blocks(oracle.size),got.toString)
        // the closure walked the attribute owner: dropping every block of one attribute value refuses
        refuse(Refusal.ManifestMismatch)(opened(f.db,f.config,fence,frozen,base).use { p =>
          PostgresTransferClosureBytes.checkWith(fence,frozen,faulty(p,frozen,Kind.ValueBlock -> {
            v => v.filterNot(b => block(b).parent.kind == Kind.IndexExpectation)
          }),None,wide)
        })
      }
    }
  }

  test(PieceCase) {
    owned { f =>
      f.db.initialize()
      val control = PostgresTransferPublicationMeasurement.control(f.db,f.config,"a")
      // the control's chunk has a legacy search row, whose evidence the publication reader refuses above its text bound:
      // the planted second chunk (no such row) is the one that grows
      PostgresTransferPublicationMeasurement.plant(f.db,control,2,1,0,0)
      val canonical = f.db.transaction { c =>
        assertEquals(Sql.exec(c,"UPDATE ch_chunks SET value=value || jsonb_build_object('extra',?::text) WHERE generation=? AND ordinal=1",
          "x" * (BlockBytes + 91),control.origin),1)
        canonicalJson(Sql.one(c,"SELECT value::text FROM ch_chunks WHERE generation=? AND ordinal=1",control.origin)(r => ProductWire.parse(r.getString(1))).get)
      }
      assert(canonical.size > BlockBytes)
      val fence = current(f.db)
      val frozen = run(fence.freeze(freezeRequest()))
      withBase { base =>
        publish(f.db,f.config,fence,frozen,base)
        val got = proven(f.db,f.config,fence,frozen,base)(p => PostgresTransferClosureBytes.check(fence,frozen,p,None,wide))
        report("piece payload",got)
        assertEquals((got.blockedFields,got.blocks,got.blockBytes),(1L,blocks(canonical.size),canonical.size.toLong))
        refuse(Refusal.ManifestMismatch)(opened(f.db,f.config,fence,frozen,base).use { p =>
          PostgresTransferClosureBytes.checkWith(fence,frozen,faulty(p,frozen,Kind.ValueBlock -> (_.dropRight(1))),None,wide)
        })
      }
    }
  }

  private def legacyFiles(big: String, tail: String): Vector[RawFile] =
    Vector(RawFile("empty.txt",sha(""),""),RawFile("big.txt",sha(big),big),RawFile("tail.txt",sha(tail),tail))

  private def legacyRequest(files: Vector[RawFile]) =
    PgFixtures.snapshot().copy(messages=Nil,files=files.toList,digest=sha(files.map(_.content).mkString))
  private def line(data: String): String = s"""{"type":"custom","data":"$data"}"""
  /** The product's immutability guard is a fixture obstacle only: a restore or an operator can change these rows. */
  private def unguarded(db: Database)(change: java.sql.Connection => Int): Int = db.transaction { c =>
    Sql.exec(c,"ALTER TABLE ch_revisions DISABLE TRIGGER ch_immutable_revision")
    val changed = change(c)
    Sql.exec(c,"ALTER TABLE ch_revisions ENABLE TRIGGER ch_immutable_revision")
    changed
  }

  test(StoreCase) {
    owned { f =>
      f.db.initialize()
      // a three-byte scalar straddles the first grid cut, then two-byte pairs pass the second
      val head = utf8(line("")).size - 2
      val big = line("x" * (BlockBytes - 1 - head) + "€" + "é" * (BlockBytes / 2 + 5) + "z")
      val tail = line("tail-€")
      val archive = new PostgresArchive(f.db,f.config)
      val receipt = archive.ingest("a",legacyRequest(legacyFiles(big,tail)))
      val revision = RevisionId(receipt.sessionId,receipt.revision)
      val fence = current(f.db)
      val frozen = run(fence.freeze(freezeRequest()))
      withBase { base =>
        publish(f.db,f.config,fence,frozen,base)
        val got = proven(f.db,f.config,fence,frozen,base)(p => PostgresTransferClosureBytes.check(fence,frozen,p,None,wide))
        report("store files",got)
        val authored = utf8(big).size.toLong + utf8(tail).size
        val grid = blocks(utf8(big).size) + blocks(utf8(tail).size)
        assertEquals((got.files,got.fileBytes,got.fileBlocks),(3L,authored,grid))
        assertEquals((got.prefixes,got.prefixBytes,got.extents),(3L,authored,0L))
        assert(got.peakWindowBytes == BlockBytes)
        def faulted(edits: (Kind,Vector[Record] => Vector[Record])*): IO[Evidence] =
          opened(f.db,f.config,fence,frozen,base).use(p => PostgresTransferClosureBytes.checkWith(fence,frozen,faulty(p,frozen,edits*),None,wide))
        val empty = FileId(ArchiveOrigin.Legacy(revision),0)
        val last = FileId(ArchiveOrigin.Legacy(revision),2)
        def fileBlocks(v: Vector[Record]): Vector[Record.FileBlock] = v.map(_.asInstanceOf[Record.FileBlock])
        // the empty file has no block, and one planted for it is a stray
        refuse(Refusal.ManifestMismatch)(faulted(Kind.FileBlock -> (v => Record.FileBlock(empty,0L,Vector(1.toByte)) +: v)))
        // a late extra block beyond the last retained cut, and one beyond the grid of an interior file
        refuse(Refusal.ManifestMismatch)(faulted(Kind.FileBlock -> (v => v :+ Record.FileBlock(last,BlockBytes.toLong,Vector(1.toByte)))))
        refuse(Refusal.ManifestMismatch)(faulted(Kind.FileBlock -> (v => v.patch(v.size - 1,Nil,1))))
        // an extent of the other placement is a substitution
        refuse(Refusal.ManifestMismatch)(faulted(Kind.FileExtent -> (_ => Vector(Record.FileExtent(last,0L,ObjectId(1L,2L),0L,1L,Digest.hash(Vector(1.toByte)),Fixtures.fileRoot)))))
        // a block of the right length and a wrong byte at the straddling scalar
        val straddle = (v: Vector[Record]) => {
          val i = fileBlocks(v).indexWhere(b => b.file.file == 1 && b.offset == 0L)
          val b = fileBlocks(v)(i)
          v.updated(i,b.copy(bytes=b.bytes.updated(BlockBytes - 1,(b.bytes(BlockBytes - 1) ^ 1).toByte)))
        }
        refuse(Refusal.InvalidBytes)(faulted(Kind.FileBlock -> straddle))
      }
    }
  }

  test("a same-length change of a stored file at its late cut is refused by the carried digest, not by the reader") {
    owned { f =>
      f.db.initialize()
      val big = line("x" * (2 * BlockBytes) + "late-end")
      val archive = new PostgresArchive(f.db,f.config)
      val receipt = archive.ingest("a",legacyRequest(legacyFiles(big,line("tail"))))
      val corrupt = big.replace("late-end","late-enD")
      assertEquals(utf8(corrupt).size,utf8(big).size)
      assertEquals(unguarded(f.db)(c => Sql.exec(c,"UPDATE ch_revisions SET snapshot=jsonb_set(snapshot,'{files,1,content}',to_jsonb(?::text)) WHERE session_id=? AND revision=?",
        corrupt,receipt.sessionId,receipt.revision)),1)
      val fence = current(f.db)
      val frozen = run(fence.freeze(freezeRequest()))
      withBase { base =>
        // the preparation, which compares only what the readers state of themselves, accepts the changed snapshot
        publish(f.db,f.config,fence,frozen,base)
        refuse(Refusal.InvalidBytes)(opened(f.db,f.config,fence,frozen,base).use(p => PostgresTransferClosureBytes.check(fence,frozen,p,None,wide)))
      }
    }
  }

  test(EpochCase) {
    owned { f =>
      f.db.initialize()
      val src = source()
      val first = header(1)
      val last = first ++ Content(List("\"append-€\"","\"second append\""),Nil)
      val archive = new PostgresArchive(f.db,f.config)
      val one1 = archive.ingest("a",request(src,0,first))
      val two = archive.ingest("a",request(src,1,last))
      f.db.transaction { c =>
        assertEquals(epochOf(c,one1.sessionId,1),epochOf(c,two.sessionId,2))
        assert(epochOf(c,one1.sessionId,1).nonEmpty)
      }
      val fence = current(f.db)
      val frozen = run(fence.freeze(freezeRequest()))
      withBase { base =>
        publish(f.db,f.config,fence,frozen,base)
        val got = proven(f.db,f.config,fence,frozen,base)(p => PostgresTransferClosureBytes.check(fence,frozen,p,None,wide))
        report("shared epoch",got)
        assertEquals((got.files,got.fileBytes,got.prefixes,got.prefixBytes),
          (1L,utf8(last.raw).size.toLong,2L,(utf8(first.raw).size + utf8(last.raw).size).toLong))
      }
    }
  }

  test(ShortCase) {
    owned { f =>
      f.db.initialize()
      val src = source()
      val first = header(1)
      val last = first ++ Content(List("\"append-€\""),Nil)
      val archive = new PostgresArchive(f.db,f.config)
      val one1 = archive.ingest("a",request(src,0,first))
      archive.ingest("a",request(src,1,last))
      // the whole origin's own digest, stated for the shorter cut of revision 1
      assertEquals(unguarded(f.db)(c => Sql.exec(c,"UPDATE ch_revisions SET envelope=jsonb_set(envelope,'{digest}',to_jsonb(?::text)) WHERE session_id=? AND revision=1",
        sha(last.raw),one1.sessionId)),1)
      val fence = current(f.db)
      val frozen = run(fence.freeze(freezeRequest()))
      withBase { base =>
        publish(f.db,f.config,fence,frozen,base)
        val seen = run(opened(f.db,f.config,fence,frozen,base).use { p =>
          val t = faulty(p,frozen)
          IO.pure(t).flatTap(_ => IO.unit).flatMap(t => PostgresTransferClosureBytes.checkWith(fence,frozen,t,None,wide).attempt.map(t -> _))
        })
        assertEquals(seen._2.left.toOption.collect { case e: TransferFailure => e.code },Some(Refusal.InvalidBytes))
        assert(seen._1.reached.contains(Kind.RevisionFile) && seen._1.windows.get > 0,"the origin pass did not finish before the prefix failed")
      }
    }
  }

  private def withExtentCensus(plant: (Database,UUID,Long) => Unit)
    (use: (PostgresTransferFence,Frozen,PostgresTransferPreparation,PostgresTransferPreparation.RootBorrow) => IO[Unit]): Unit =
    owned { f =>
      f.db.initialize()
      val archiveId = run(current(f.db).standing) match { case SourceStanding.Active(archive) => archive; case _ => fail("source not active") }
      DiskByteFixture.unbound { disk =>
        val root = disk.reserve().copy(archive=archiveId)
        disk.adopt(root)
        val src = source()
        val first = header(1)
        val last = first ++ Content(List("\"append-€\""),Nil)
        val session = Using.resource(disk.open(root)) { bytes =>
          Using.resource(new Database(f.config,f.db.profiles)) { sessions =>
            val gate = new PostgresFilePlacement.Gate(sessions)
            val ext = new PostgresFileWrites.External(root,bytes)
            val product = ext.archive(f.db,f.config,RevisionLayoutPolicy.production,RawStream.Policy.production,logstage.IzLogger(),gate)
            val uploads = ext.uploads(f.db,f.config,UploadPolicy.production,gate)
            val committed = product.ingest("a",request(src,0,first))
            val opened = uploads.open("a",declaration(src,1,last,Some(first)))
            send(uploads,"a",opened.uploadId,part(0,Content(last.lines.drop(first.lines.size),Nil)))
            uploads.commit("a",opened.uploadId)
            committed.sessionId
          }
        }
        plant(f.db,session,utf8(last.raw).size.toLong)
        val placement = Placement.Files(root)
        val fence = current(f.db,stored.copy(placement=placement))
        val frozen = run(fence.freeze(freezeRequest(placement)))
        Using.resource(disk.openExclusive(root)) { bytes =>
          val borrow = PostgresTransferPreparation.RootBorrow(RootBytes(root,bytes),IO.blocking { bytes.candidates(Shard(0),None,1); () })
          withBase { base =>
            publish(f.db,f.config,fence,frozen,base,Some(borrow))
            proven(f.db,f.config,fence,frozen,base,Some(borrow))(p => use(fence,frozen,p,borrow))
          }
        }
      }
    }

  test("a named object beyond the last published tail refuses even though the preparation emits no extent for it") {
    withExtentCensus { (db,session,length) => db.transaction { c =>
      assertEquals(Sql.exec(c,"""INSERT INTO ch_file_objects(object_id,tail,generation,start_offset,length,sha256,proof,seal)
        SELECT set_byte(uuid_send(gen_random_uuid()),0,get_byte(o.object_id,0)),o.tail,o.generation,?,o.length,o.sha256,o.proof,o.seal
        FROM ch_file_segments s JOIN ch_file_objects o USING(tail) WHERE s.source=? AND s.end_offset=?
        ORDER BY o.start_offset DESC LIMIT 1""",length,session,length),1)
    }} { (fence,frozen,prepared,borrow) =>
      PostgresTransferClosureBytes.check(fence,frozen,prepared,Some(borrow),wide).attempt.map { result =>
        assertEquals(result.left.toOption.collect { case e: TransferFailure => (e.code,e.kind) },
          Some((Refusal.ManifestMismatch,Some(Kind.FileExtent))))
      }
    }
  }

  test(ExtentsCase) {
    owned { f =>
      f.db.initialize()
      val archiveId = run(current(f.db).standing) match { case SourceStanding.Active(archive) => archive; case _ => fail("source not active") }
      DiskByteFixture.unbound { disk =>
        val root = disk.reserve().copy(archive = archiveId)
        disk.adopt(root)
        val src = source()
        val first = header(1)
        val last = first ++ Content(List("\"append-€\""),Nil)
        val session = Using.resource(disk.open(root)) { bytes =>
          Using.resource(new Database(f.config,f.db.profiles)) { sessions =>
            val gate = new PostgresFilePlacement.Gate(sessions)
            val ext = new PostgresFileWrites.External(root,bytes)
            val product = ext.archive(f.db,f.config,RevisionLayoutPolicy.production,RawStream.Policy.production,logstage.IzLogger(),gate)
            val uploads = ext.uploads(f.db,f.config,UploadPolicy.production,gate)
            val committed = product.ingest("a",request(src,0,first))
            val opened = uploads.open("a",declaration(src,1,last,Some(first)))
            send(uploads,"a",opened.uploadId,part(0,Content(last.lines.drop(first.lines.size),Nil)))
            uploads.commit("a",opened.uploadId)
            committed.sessionId
          }
        }
        val placement = Placement.Files(root)
        val fence = current(f.db,stored.copy(placement=placement))
        val frozen = run(fence.freeze(freezeRequest(placement)))
        val objects = f.db.transaction(c => Sql.rows(c,"""SELECT o.object_id,o.start_offset,o.length FROM ch_file_segments s
          JOIN ch_file_objects o ON o.tail=s.tail WHERE s.source=? ORDER BY o.start_offset""",session)(r =>
          (ObjectId.fromBytes(r.getBytes(1)),r.getLong(2),r.getLong(3))).toVector)
        assert(objects.size >= 2 && objects.map(_._3).sum == utf8(last.raw).size,"the fixture must hold more than one extent")
        Using.resource(disk.openExclusive(root)) { bytes =>
          def borrow(authority: IO[Unit] = IO.unit, held: chronicle.storage.files.RootBinding = root) =
            PostgresTransferPreparation.RootBorrow(RootBytes(held,bytes),authority)
          val good = borrow(IO.blocking { bytes.candidates(Shard(0),None,1); () })
          withBase { base =>
            publish(f.db,f.config,fence,frozen,base,Some(good))
            def checked(held: PostgresTransferPreparation.RootBorrow, edits: (Kind,Vector[Record] => Vector[Record])*): (Tampered,Either[Throwable,Evidence]) =
              run(opened(f.db,f.config,fence,frozen,base,Some(good)).use { p =>
                val t = faulty(p,frozen,edits*)
                PostgresTransferClosureBytes.checkWith(fence,frozen,t,Some(held),wide).attempt.map(t -> _)
              })
            def code(r: Either[Throwable,Evidence]): Option[Refusal] = r.left.toOption.collect { case e: TransferFailure => e.code }
            val (_,ok) = checked(good)
            val got = ok.fold(e => throw e,identity)
            report("files extents",got)
            assertEquals((got.extents,got.extentBytes,got.files,got.fileBytes,got.fileBlocks),
              (objects.size.toLong,utf8(last.raw).size.toLong,1L,utf8(last.raw).size.toLong,0L))
            assertEquals((got.prefixes,got.prefixBytes),(2L,(utf8(first.raw).size + utf8(last.raw).size).toLong))
            // no block may be substituted for an extent, no extent dropped, added or moved
            val extents = (v: Vector[Record]) => v.map(_.asInstanceOf[Record.FileExtent])
            assertEquals(code(checked(good,Kind.FileExtent -> (_.dropRight(1)))._2),Some(Refusal.ManifestMismatch))
            assertEquals(code(checked(good,Kind.FileExtent -> (v => v :+ extents(v).last.copy(offset=extents(v).last.offset + extents(v).last.length)))._2),Some(Refusal.ManifestMismatch))
            assertEquals(code(checked(good,Kind.FileExtent -> (v => v.updated(1,extents(v)(1).copy(offset=extents(v)(1).offset + 1))))._2),Some(Refusal.ManifestMismatch))
            assertEquals(code(checked(good,Kind.FileBlock -> (_ => Vector(Record.FileBlock(extents(Vector.empty).headOption.fold(FileId(ArchiveOrigin.Epoch(uuid()),0))(_.file),0L,Vector(1.toByte)))))._2),Some(Refusal.ManifestMismatch))
            // a different root, and authority lost between two units of the walk
            assertEquals(code(checked(borrow(held=root.copy(nonce=uuid())))._2),Some(Refusal.RootAuthority))
            val calls = new AtomicInteger(0)
            checked(borrow(IO(calls.incrementAndGet()).void *> IO.blocking { bytes.candidates(Shard(0),None,1); () }))
            val total = calls.get
            assert(total > 8)
            val after = new AtomicInteger(0)
            val lost = borrow(IO { if (after.incrementAndGet() > total / 2) throw TransferFailure(Refusal.RootAuthority) })
            val (watched,refused) = checked(lost)
            assertEquals(code(refused),Some(Refusal.RootAuthority))
            assert(after.get == total / 2 + 1 && watched.windows.get == 0,s"lost authority was noticed late: ${after.get} of $total")
            // the second extent, at a nonzero file position, changes on disk; every row stays as it was
            val second = objects(1)
            val path = DiskByteFixture.finalPath(disk.path,second._1)
            val original = Files.readAllBytes(path)
            val altered = original.clone(); altered(altered.length / 2) = (altered(altered.length / 2) ^ 1).toByte
            Files.write(path,altered,StandardOpenOption.TRUNCATE_EXISTING)
            try {
              val (t,refusedBytes) = checked(good)
              assertEquals(code(refusedBytes),Some(Refusal.InvalidBytes))
              assertEquals(t.windows.get,0,"the extent proof did not decide before the reader's windows")
              Files.write(path,Array.emptyByteArray,StandardOpenOption.TRUNCATE_EXISTING)
              assertEquals(code(checked(good)._2),Some(Refusal.InvalidBytes))
            } finally Files.write(path,original,StandardOpenOption.TRUNCATE_EXISTING)
            assertEquals(code(checked(good)._2),None)
            // the plans of the derivation, early, late and at EOF, on this fixture's own tables
            val epoch = f.db.transaction(c => Sql.one(c,"SELECT epoch FROM ch_revisions WHERE session_id=? AND revision=1",session)(r => r.getObject(1,classOf[UUID])).get)
            val length = utf8(last.raw).size.toLong
            run(fence.readFrozen(frozen) { s =>
              val c = new PostgresFrozenTransferArchive.UnitRead(s,Kind.FileExtent,placement)
              PostgresFrozenTransferRead.requireOrders(s,Vector(PostgresFrozenTransferArchiveFiles.Segments,PostgresFrozenTransferArchiveFiles.Tails,PostgresFrozenTransferArchiveFiles.Objects))
              def plan(label: String, q: PostgresFrozenTransferRead.Query): Unit = {
                val lines = Sql.rows(s.connection,"EXPLAIN (ANALYZE, BUFFERS, COSTS OFF) " + q.sql,q.args*)(_.getString(1))
                assert(!lines.exists(_.contains("Seq Scan")),s"$label scanned: ${lines.mkString("; ")}")
                println(s"CLOSURE BYTES PLAN $label: " + lines.filter(l => l.contains("Scan") || l.contains("rows=")).map(_.trim).mkString(" | "))
              }
              val tail = objects.head
              Vector("early" -> 0L,"late" -> objects.last._2,"eof" -> length).foreach { (label,at) =>
                plan(s"segment $label",PostgresTransferClosureBytes.segmentQuery(c,session,epoch,0,at))
              }
              val tails = Sql.rows(s.connection,s"SELECT tail FROM ONLY ${c.table(PostgresFrozenTransferArchiveFiles.Segments)} WHERE source=? ORDER BY start_offset",session)(r => r.getObject(1,classOf[UUID])).toVector
              plan("tail",PostgresTransferClosureBytes.tailQuery(c,tails.head))
              plan("object early",PostgresTransferClosureBytes.objectQuery(c,tails.head,tail._2))
              plan("object late",PostgresTransferClosureBytes.objectQuery(c,tails.last,objects.last._2))
            })
          }
        }
      }
    }
  }
}
