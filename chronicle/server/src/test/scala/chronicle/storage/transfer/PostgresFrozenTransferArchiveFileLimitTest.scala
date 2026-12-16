package chronicle.storage.transfer

import cats.effect.IO
import cats.effect.unsafe.implicits.global
import chronicle.{Fixtures as PgFixtures, Wire as ProductWire, *}
import chronicle.api.RawFile
import chronicle.storage.files.DiskByteFixture
import chronicle.storage.transfer.Manifest.*
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.{Files, Path, StandardOpenOption}
import java.security.MessageDigest
import scala.jdk.CollectionConverters.*
import scala.util.Using

final class PostgresFrozenTransferArchiveFileLimitTest extends munit.FunSuite {
  // The slowest case (the measured UTF-8 boundary and its smaller neighbor) completed in 14.9 s, 16.1 s and 17.7 s on
  // 15 December 2026 under the default 30 s. Three times the largest, rounded up to 15 s (Q619). Set by the coordinator
  // on 16 December.
  override val munitTimeout = scala.concurrent.duration.Duration(60, "s")
  import PostgresTransferFenceFixture.{current, request, stored, uuid}
  import PostgresFrozenTransferArchiveFiles.{Reads, RootBytes}

  // Size of the supported fixture in the measurement, independent of the exporter's admission code.
  private val Boundary = 146057486
  private val Neighbor = "small-€-tail"
  private val Name = "synthetic.jsonl"
  private val BoundsForRead = Bounds.Production
  private val Kinds = Vector(Kind.File, Kind.FileBlock)
  private final case class Owned(config: Config, db: Database)
  private def owned(use: Owned => Unit): Unit = PostgresAdapter.placementDownDatabase { (config,db) => use(Owned(config,db)) }
  private def run[A](io: IO[A]): A = io.unsafeRunSync()
  private def hash(b: Array[Byte]): Digest = Digest(MessageDigest.getInstance("SHA-256").digest(b).toVector)
  private def base[A](use: Path => A): A = {
    val path = Files.createTempDirectory("chronicle-file-limit-")
    try use(path) finally Using.resource(Files.walk(path))(_.iterator().asScala.toVector.reverse.foreach(Files.delete))
  }
  private def init(dir: PostgresTransferBatchHandle): Unit = {
    var steps = 0
    while (dir.prepareStep() == PostgresTransferBlockSeam.DirectoryState.Checking) {
      steps += 1
      assert(steps < 16)
    }
  }
  private type PostgresTransferBatchHandle = PostgresFrozenTransferBatch.Handle

  private final class Text(val size: Int) {
    val lead = BlockBytes - 1
    private val split = "€".getBytes(UTF_8)
    private val pair = "é".getBytes(UTF_8)
    private val body = size - lead - split.length
    val pairs = body / pair.length
    val tail = body % pair.length
    def bytes(at: Int, n: Int): Array[Byte] = Array.tabulate[Byte](n) { i =>
      val p = at + i - lead
      if (p < 0) 'x'.toByte
      else if (p < split.length) split(p)
      else if (p - split.length < pairs * pair.length) pair((p - split.length) % pair.length)
      else 'z'.toByte
    }
    lazy val digest: Digest = {
      val d = MessageDigest.getInstance("SHA-256")
      (0 until size by BlockBytes).foreach(at => d.update(bytes(at, math.min(size - at, BlockBytes))))
      Digest(d.digest().toVector)
    }
  }

  /** A reader fixture with only immutable snapshots and their source. The large text is generated on the
    * server, but its expected digest and windows are generated separately from the input pattern. */
  private def snapshots(f: Owned, content: Text, superseded: Boolean): RevisionId = {
    val initial = PgFixtures.snapshot()
    val source = new PostgresArchive(f.db, f.config).sourceKey(initial)
    val old = RevisionId(uuid(), 1)
    val neighborHash = hash(Neighbor.getBytes(UTF_8))
    val both = MessageDigest.getInstance("SHA-256")
    both.update(Neighbor.getBytes(UTF_8))
    (0 until content.size by BlockBytes).foreach(at => both.update(content.bytes(at, math.min(content.size-at,BlockBytes))))
    val digest = Digest(both.digest().toVector)
    val current = if (superseded) old.revision + 1 else old.revision
    f.db.transaction { c =>
      Sql.exec(c, "SET LOCAL default_toast_compression = lz4")
      Sql.exec(c, "INSERT INTO ch_sources(id,owner,source_key,revision) VALUES(?,'a',?,?)", old.session, source, current)
      val args = Seq[Sql.Param](old.session, old.revision, EpochWriter.envelope(initial.copy(digest = digest.hex)),
        Neighbor, neighborHash.hex, Name, content.digest.hex, content.lead, content.pairs, content.tail)
      Sql.exec(c, """INSERT INTO ch_revisions(session_id,revision,snapshot) VALUES(?,?,?::jsonb||jsonb_build_object(
        'messages','[]'::jsonb,'files',jsonb_build_array(
          jsonb_build_object('path','neighbor','content',?::text,'sha256',?::text),
          jsonb_build_object('path',?::text,'sha256',?::text,'content',repeat('x',?)||'€'||repeat('é',?)||repeat('z',?)))))""", args*)
      if (superseded) {
        val next = initial.copy(expectedRevision = old.revision, messages = Nil, digest = neighborHash.hex,
          files = List(RawFile("neighbor", neighborHash.hex, Neighbor)))
        Sql.exec(c, "INSERT INTO ch_revisions(session_id,revision,snapshot) VALUES(?,?,?::jsonb)", old.session, current,
          ProductWire.encode(chronicle.api.IngestRequest.codecJson,next).noSpaces)
      }
    }
    old
  }

  private def index(archive: PostgresFrozenTransferArchive, fence: PostgresTransferFence, frozen: Frozen, kinds: Vector[Kind]): Unit = {
    for (compare <- Vector(false,true); kind <- kinds) {
      var steps = 0
      var done = false
      while (!done && steps < 16) {
        done = run(fence.readFrozen(frozen) { s =>
          if (compare) archive.compareStep(s,frozen,kind) else archive.prepareStep(s,frozen,kind)
        })
        steps += 1
      }
      assert(done)
    }
  }

  test("the measured UTF-8 boundary and its smaller neighbor remain readable after reopen") {
    owned { f =>
      val content = new Text(Boundary)
      val id = snapshots(f, content, superseded = false)
      val fence = current(f.db)
      val frozen = run(fence.freeze(request()))
      val origin = ArchiveOrigin.Legacy(id)
      val file = FileId(origin, 1)
      val other = FileId(origin, 0)
      val snap = ExportWitness.Source(frozen).snapshot
      def after(k: Key) = Some(Cursor(k.kind, snap, CursorPosition.Keyset(k)))
      base { path =>
        def open() = PostgresTransferOrderDirectory.open(path, frozen, Set(Kind.Revision), Kinds.toSet)
        def reader(dir: PostgresTransferBatchHandle) = new PostgresFrozenTransferArchive(frozen,
          PostgresTransferDatumRenderer, dir.order, new Reads(None))
        Using.resource(open()) { dir =>
          init(dir)
          index(reader(dir), fence, frozen, Kinds)
        }
        Using.resource(open()) { dir =>
          init(dir)
          val r = reader(dir)
          def page(k: Kind, cursor: Option[Cursor]): Page = run(fence.readFrozen(frozen) { s =>
            r.parents(s,frozen,k,cursor,BoundsForRead).read.page
          })
          val sibling = Neighbor.getBytes(UTF_8)
          val row = Record.File(other, ValueRef(sibling.length.toLong, hash(sibling)))
          val metadata = page(Kind.File,None)
          assertEquals(metadata.records, Vector[Record](row))
          assertEquals(page(Kind.File,metadata.next).records, Vector[Record](Record.File(file, ValueRef(content.size.toLong,content.digest))))
          val splitNeighbor = Neighbor.takeWhile(_ != '€').getBytes(UTF_8).length
          assertEquals(run(r.fileWindow(fence,frozen,other,0,splitNeighbor+1,IO.unit)), sibling.take(splitNeighbor+1).toVector)
          val last = (content.size - 1) / BlockBytes * BlockBytes
          val predecessor = key(Record.FileBlock(other,0,sibling.toVector))
          for (at <- Vector(0,BlockBytes,last)) {
            val size = math.min(content.size-at, BlockBytes)
            val expected = content.bytes(at,size).toVector
            val prev = if (at == 0) predecessor else Key(Kind.FileBlock, Vector(Part.Archive(origin),Part.Num(file.file),Part.Num(at-BlockBytes)))
            assertEquals(page(Kind.FileBlock,after(prev)).records, Vector[Record](Record.FileBlock(file,at.toLong,expected)))
            assertEquals(run(r.fileWindow(fence,frozen,file,at.toLong,size,IO.unit)),expected)
          }
        }
      }
    }
  }

  test("an oversized last file of a superseded revision stops resumed seal preparation") {
    owned { f =>
      val content = new Text(Boundary+1)
      val id = snapshots(f, content, superseded = true)
      val origin = ArchiveOrigin.Legacy(id)
      val target = Key(Kind.File, Vector(Part.Archive(origin),Part.Num(1)))
      val fence = current(f.db)
      val frozen = run(fence.freeze(request()))
      base { path =>
        def opened = PostgresTransferPreparation.open(fence, frozen, path, f.db.profiles, f.config.indexingPolicy.defaultEnabled, None)
        assert(!run(opened.use(_.orderStep(Kind.FileBlock, comparison = false))))
        val refusal = intercept[TransferFailure](run(opened.use(_.prepareForSeal(BoundsForRead,BoundsForRead))))
        assertEquals((refusal.code,refusal.kind,refusal.range), (Refusal.Limit,Some(Kind.File),Some(rangeOf(target))))
      }
    }
  }

  // Lines end below a native epoch segment, with no message or record-id projection work.
  private def productFile(finalNewline: Boolean): (String,Digest) = {
    val total = Boundary + 1
    val stride = BlockBytes / 8
    val line = "\"" + ("x" * (stride - 3)) + "\"\n"
    val content = line * (total / stride) + "\"" + ("y" * (total % stride - (if (finalNewline) 3 else 2))) + (if (finalNewline) "\"\n" else "\"")
    content -> Digest.parse(ProductWire.hash(content))
  }
  private def beyond(archive: PostgresArchive, raw: String, sha: Digest): RevisionId = {
    val ingest = archive.ingest("a", PgFixtures.snapshot().copy(messages = Nil,
      files = List(RawFile(Name,sha.hex,raw)),digest = sha.hex))
    RevisionId(ingest.sessionId,ingest.revision)
  }
  private def largeConfig(f: Owned): Config = f.config.copy(maxBodyBytes = Config.maximumBodyBytes, maxFileBytes = Config.maximumBodyBytes.toLong)

  test("epoch-store windows above the snapshot-only boundary use their epoch bytes") {
    owned { f =>
      val (raw,sha) = productFile(finalNewline = true)
      val id = beyond(new PostgresArchive(f.db,largeConfig(f)),raw,sha)
      val epoch = f.db.transaction(c => Sql.one(c,"SELECT epoch FROM ch_revisions WHERE session_id=? AND revision=?",id.session,id.revision)(_.getObject(1,classOf[java.util.UUID])).get)
      val file = FileId(ArchiveOrigin.Epoch(epoch),0)
      val fence = current(f.db)
      val frozen = run(fence.freeze(request()))
      val order = new PostgresTransferOrderMemory().open(frozen,Set(Kind.File))
      val r = new PostgresFrozenTransferArchive(frozen,PostgresTransferDatumRenderer,order,new Reads(None))
      index(r,fence,frozen,Vector(Kind.File))
      val size = raw.length.toLong // ASCII fixture
      val meta = run(fence.readFrozen(frozen)(s => r.parents(s,frozen,Kind.File,None,BoundsForRead).read.page.records))
      assertEquals(meta,Vector[Record](Record.File(file,ValueRef(size,sha))))
      val at = raw.length - 16
      assertEquals(run(r.fileWindow(fence,frozen,file,at.toLong,raw.length-at,IO.unit)),raw.substring(at).getBytes(UTF_8).toVector)
    }
  }

  test("legacy filesystem extents above the boundary keep exact checked-slice proof") {
    owned { f =>
      val archiveId = run(current(f.db).standing) match {
        case SourceStanding.Active(archive) => archive
        case _ => fail("source not active")
      }
      DiskByteFixture.unbound { disk =>
        val root = disk.reserve().copy(archive = archiveId)
        disk.adopt(root)
        val (raw,sha) = productFile(finalNewline = false)
        val config = largeConfig(f)
        val id = Using.resource(disk.open(root)) { bytes =>
          Using.resource(new Database(config,f.db.profiles)) { sessions =>
            val gate = new PostgresFilePlacement.Gate(sessions)
            val store = new PostgresFileWrites.External(root,bytes)
            val product = store.archive(f.db,config,RevisionLayoutPolicy.production,RawStream.Policy.production,logstage.IzLogger(),gate)
            beyond(product,raw,sha)
          }
        }
        Using.resource(disk.openExclusive(root)) { bytes =>
          val placement = Placement.Files(root)
          val fence = current(f.db,stored.copy(placement = placement))
          val frozen = run(fence.freeze(request(placement)))
          val kinds = Vector(Kind.File,Kind.FileExtent)
          val order = new PostgresTransferOrderMemory().open(frozen,kinds.toSet)
          val r = new PostgresFrozenTransferArchive(frozen,PostgresTransferDatumRenderer,order,new Reads(Some(RootBytes(root,bytes))))
          index(r,fence,frozen,kinds)
          val file = FileId(ArchiveOrigin.Legacy(id),0)
          val at = raw.length - 16
          assertEquals(run(r.fileWindow(fence,frozen,file,at.toLong,raw.length-at,IO.unit)),raw.substring(at).getBytes(UTF_8).toVector)
          val ext = run(fence.readFrozen(frozen)(s => r.parents(s,frozen,Kind.FileExtent,None,BoundsForRead).read.page.records)).collectFirst {
            case e: Record.FileExtent => e
          }.get
          assertEquals(ext.file,file)
          assertEquals(ext.sha256,hash(raw.substring(0,ext.length.toInt).getBytes(UTF_8)))
          Files.write(DiskByteFixture.finalPath(disk.path,ext.objectId),Array[Byte](0),StandardOpenOption.WRITE)
          val refused = intercept[TransferFailure](run(r.fileWindow(fence,frozen,file,0,16,IO.unit)))
          assertEquals((refused.code,refused.kind),(Refusal.InvalidBytes,Some(Kind.File)))
        }
      }
    }
  }
}
