package chronicle.storage.transfer

import chronicle.{PostgresFrozenTransferRead, PostgresTransferBlockDirectory, PostgresTransferBlockSeam}
import Manifest.*
import PostgresTransferBlockSeam.*
import java.nio.channels.FileChannel
import java.nio.file.{Files,Path,StandardOpenOption}
import java.util.concurrent.TimeUnit
import scala.jdk.CollectionConverters.*
import scala.util.Using

private[transfer] object BlockDirectoryFixture {
  val kinds = Set(Kind.Profile)
  val header = Fixtures.header(Placement.Store)
  val frozen = Frozen(FreezeRequest(FreezeId(header.freeze),TargetId(Fixtures.id(80),"directory-fixture",Backend.MongoDB),header.placement),header)
  val snapshot = ExportWitness.Source(frozen).snapshot
  val bounds = Bounds.Production
  def cursor(row: Record): Cursor = Cursor(row.kind,snapshot,CursorPosition.Keyset(key(row)))
  def inlineProfile(id: String): Record.Profile = Record.Profile(id,Fixtures.space,"policy",Fixtures.nil)
  def blocked(id: String,length: Long): (Record.Profile,PreparedField) = {
    val ref = ValueRef(length,Digest.hash(utf8(s"descriptor:$id")))
    val row: Record.Profile = Record.Profile(id,Fixtures.space,"policy",Value.Blocked(ValueForm.SemanticJson,ref))
    row -> PreparedField(Entry(key(row),ValueField.Descriptor,ValueForm.SemanticJson,ref,Locator(Vector(Coordinate.Text(id)))),Grid.Datum)
  }
  def parent(rows: Vector[Record], more: Boolean, fields: Vector[PreparedField]): ParentPage = {
    val page = Page(rows,Option.when(more)(cursor(rows.last)))
    ParentPage(PostgresFrozenTransferRead.ReadPage(page,rows.size,0,rows.map(r => encode(r).size.toLong).sum),fields)
  }
  def base[A](use: Path => A): A = {
    val dir = Files.createTempDirectory("chronicle-block-directory")
    try use(dir) finally {
      Using.resource(Files.walk(dir))(_.iterator().asScala.toVector.reverse.foreach(Files.delete))
    }
  }
  def open(base: Path): Directory = PostgresTransferBlockDirectory.open(base,frozen,kinds)
  def prepare(dir: Directory): DirectoryState = {
    var steps = 0
    var result = dir.prepareStep()
    while (result == DirectoryState.Checking && steps < 40) { steps += 1; result = dir.prepareStep() }
    result
  }
}

object PostgresTransferBlockDirectoryChild {
  val Busy = 43
  def main(args: Array[String]): Unit = try {
    Using.resource(BlockDirectoryFixture.open(Path.of(args(0))))(_ => ())
  } catch { case e: TransferFailure if e.code == Refusal.SourceBusy => sys.exit(Busy) }
}

final class PostgresTransferBlockDirectoryTest extends munit.FunSuite {
  import BlockDirectoryFixture.*
  private def refuses(code: Refusal)(act: => Any): Unit = assertEquals(intercept[TransferFailure](act).code,code)
  private def record(dir: Directory,after: Option[Cursor],p: ParentPage): Unit = dir.record(Kind.Profile,after,bounds,p)
  private def compare(dir: Directory,after: Option[Cursor],p: Page): Unit = dir.compare(Kind.Profile,after,bounds,p)
  private def publish(dir: Directory,rows: Vector[Record],fields: Vector[PreparedField]): Unit = {
    val p = parent(rows,false,fields)
    record(dir,None,p); compare(dir,None,p.read.page); dir.publish()
  }
  private def resume(e: Entry,offset: Long): Cursor = Cursor(Kind.ValueBlock,snapshot,
    CursorPosition.Keyset(Key(Kind.ValueBlock,Vector(Part.Parent(e.parent),Part.Num(e.field.ordinal),Part.Num(offset)))))

  test("an exclusive refused JVM handle does not release the OS lock held for a child process") {
    base { path =>
      def child(): Int = {
        val classpath = getClass.getClassLoader match {
          case loader: java.net.URLClassLoader => loader.getURLs.map(u => Path.of(u.toURI).toString).mkString(java.io.File.pathSeparator)
          case _ => System.getProperty("java.class.path")
        }
        val fork = new ProcessBuilder(Path.of(System.getProperty("java.home"),"bin","java").toString,"-cp",classpath,
          "chronicle.storage.transfer.PostgresTransferBlockDirectoryChild",path.toString)
          .redirectError(ProcessBuilder.Redirect.DISCARD).redirectOutput(ProcessBuilder.Redirect.DISCARD).start()
        try {
          assert(fork.waitFor(10,TimeUnit.SECONDS),"the independent handle did not finish")
          fork.exitValue()
        } finally if (fork.isAlive) fork.destroyForcibly()
      }
      Using.resource(open(path)) { _ =>
        refuses(Refusal.SourceBusy)(open(path))
        assertEquals(child(),PostgresTransferBlockDirectoryChild.Busy)
      }
      assertEquals(child(),0)
      Using.resource(open(path))(d => assertEquals(d.recorded(Kind.Profile),Coverage.Start))
    }
  }

  test("losing the atomic frontier replacement leaves a resumable prefix, not its uncommitted fields") {
    base { path =>
      val p1 = parent(Vector(inlineProfile("first")),true,Vector.empty)
      val (row,field) = blocked("second",BlockBytes+13L)
      val p2 = parent(Vector(row),false,Vector(field))
      val frontier = path.resolve("coverage")
      val before = Using.resource(open(path)) { dir =>
        refuses(Refusal.JournalGap)(record(dir,p1.read.page.next,p2))
        record(dir,None,p1)
        val bytes = Files.readAllBytes(frontier)
        record(dir,p1.read.page.next,p2)
        bytes
      }
      // The data/index forces completed, but the atomic replace of the frontier did not survive.
      Files.write(frontier,before,StandardOpenOption.TRUNCATE_EXISTING)
      Using.resource(open(path)) { dir =>
        refuses(Refusal.NotReady)(dir.seek(None))
        assertEquals(prepare(dir),DirectoryState.Building)
        assertEquals(dir.recorded(Kind.Profile),Coverage.After(p1.read.page.next.get))
        refuses(Refusal.NotReady)(dir.publish())
        record(dir,None,p1)
        record(dir,p1.read.page.next,p2)
        record(dir,p1.read.page.next,p2)
        val changed = field.copy(entry=field.entry.copy(locator=Locator(Vector(Coordinate.Number(29)))))
        refuses(Refusal.JournalDivergence)(record(dir,p1.read.page.next,parent(Vector(row),false,Vector(changed))))
        compare(dir,None,Page(p1.read.page.records ++ p2.read.page.records,None))
        dir.publish()
        assert(dir.seek(None).exists(_.entry == field.entry),"recovery lost the committed field")
      }
    }
  }

  test("comparison refuses missing, extra and changed references even when coverage reached EOF") {
    val (row,field) = blocked("one",BlockBytes+19L)
    val inlineRow = inlineProfile(row.id)
    base { path => Using.resource(open(path)) { dir =>
      val p = parent(Vector(row),false,Vector(field))
      refuses(Refusal.ManifestMismatch)(record(dir,None,p.copy(fields=Vector.empty)))
      record(dir,None,p)
      refuses(Refusal.ManifestMismatch)(compare(dir,None,Page(Vector(inlineRow),None)))
      val changed = row.copy(descriptor=Value.Blocked(ValueForm.SemanticJson,field.entry.ref.copy(length=BlockBytes+20L)))
      refuses(Refusal.ManifestMismatch)(compare(dir,None,Page(Vector(changed),None)))
      assertEquals(dir.compared(Kind.Profile),Coverage.Start)
      compare(dir,None,p.read.page); dir.publish()
    }}
    base { path => Using.resource(open(path)) { dir =>
      record(dir,None,parent(Vector(inlineRow),false,Vector.empty))
      refuses(Refusal.ManifestMismatch)(compare(dir,None,Page(Vector(row),None)))
      refuses(Refusal.NotReady)(dir.seek(None))
      compare(dir,None,Page(Vector(inlineRow),None)); dir.publish()
      assertEquals(dir.seek(None),None)
    }}
  }

  test("typed indexed seek skips inline gaps and respects adjacent window and parent order") {
    base { path =>
      val (first,f) = blocked("aa",2L*BlockBytes+7L)
      val (last,l) = blocked("z",BlockBytes+1L)
      val records = Vector(first) ++ Vector.tabulate(200)(i => inlineProfile(f"catalog-$i%04d")) ++ Vector(last)
      Using.resource(open(path))(dir => publish(dir,records,Vector(f,l)))
      Using.resource(open(path)) { dir =>
        assertEquals(prepare(dir),DirectoryState.Published)
        assert(dir.seek(None).contains(Selection(f.entry,Window.Datum(0),true)))
        assert(dir.seek(Some(resume(f.entry,BlockBytes))).contains(Selection(f.entry,Window.Datum(2L*BlockBytes),true)))
        assert(dir.seek(Some(resume(f.entry,2L*BlockBytes))).contains(Selection(l.entry,Window.Datum(0),true)))
        assert(dir.seek(Some(resume(l.entry,0))).contains(Selection(l.entry,Window.Datum(BlockBytes),false)))
        assertEquals(dir.seek(Some(resume(l.entry,BlockBytes))),None)
        refuses(Refusal.InvalidCursor)(dir.seek(Some(resume(l.entry,2L*BlockBytes))))
        refuses(Refusal.InvalidCursor)(dir.seek(Some(resume(l.entry,1))))
        refuses(Refusal.InvalidCursor)(dir.seek(Some(resume(l.entry,0).copy(snapshot=Fixtures.hash))))
      }
    }
  }

  test("element positions select exactly the requested boundary and a Long tail cannot wrap") {
    base { path =>
      val (row,field) = blocked("attributes",2L*BlockBytes+13L)
      val positions = Vector(ElementPosition(0,0),ElementPosition(17,484),ElementPosition(17,484L+BlockBytes))
      val f = field.copy(grid=Grid.Elements(positions))
      Using.resource(open(path)) { dir =>
        publish(dir,Vector(row),Vector(f))
        assert(dir.seek(Some(resume(f.entry,0))).contains(Selection(f.entry,Window.Element(BlockBytes,positions(1)),true)))
        assert(dir.seek(Some(resume(f.entry,BlockBytes))).contains(Selection(f.entry,Window.Element(2L*BlockBytes,positions(2)),false)))
      }
    }
    base { path =>
      val (row,field) = blocked("long",Long.MaxValue)
      val tail = (Long.MaxValue/BlockBytes)*BlockBytes
      Using.resource(open(path)) { dir =>
        publish(dir,Vector(row),Vector(field))
        assert(dir.seek(Some(resume(field.entry,tail-BlockBytes))).contains(Selection(field.entry,Window.Datum(tail),false)))
        assertEquals(dir.seek(Some(resume(field.entry,tail))),None)
      }
    }
  }

  test("stale bindings and foreign files are refused; truncated committed data never means EOF") {
    base { path =>
      val (r,f) = blocked("a",BlockBytes+1L)
      Using.resource(open(path))(dir => publish(dir,Vector(r),Vector(f)))
      val stale = frozen.copy(request=frozen.request.copy(successor=frozen.request.successor.copy(database="other success")))
      refuses(Refusal.SourceChanged)(PostgresTransferBlockDirectory.open(path,stale,kinds))
      val foreign = path.resolve("foreign")
      Files.write(foreign,Array[Byte](10),StandardOpenOption.CREATE_NEW)
      refuses(Refusal.SourceLayout)(open(path))
      assert(Files.readAllBytes(foreign).sameElements(Array[Byte](10)))
      Files.delete(foreign)
      val fields = path.resolve(s"${Kind.Profile.id}-fields")
      Using.resource(FileChannel.open(fields,StandardOpenOption.WRITE))(_.truncate(Files.size(fields)-1))
      Using.resource(open(path)) { dir =>
        refuses(Refusal.JournalGap)(prepare(dir))
        refuses(Refusal.NotReady)(dir.seek(None))
      }
    }
  }

  test("a link is not followed and only an independently observed matching terminal pair cleans up") {
    base { path => base { elsewhere =>
      val foreign = Files.createTempFile(elsewhere,"foreign-",".lock")
      Files.createSymbolicLink(path.resolve("lock"),foreign)
      refuses(Refusal.SourceLayout)(open(path))
      assert(Files.exists(foreign))
      Files.delete(path.resolve("lock"))
      val (r,f) = blocked("retained",BlockBytes+1L)
      val disable = TargetStanding.Disabled(Disabled(frozen.request.id,frozen.request.successor,Fixtures.id(70)))
      val active = SourceStanding.Active(frozen.header.archive)
      Using.resource(open(path)) { dir =>
        publish(dir,Vector(r),Vector(f))
        refuses(Refusal.WrongRetirement)(dir.cleanup(SourceStanding.Frozen(frozen),disable))
      }
      Using.resource(open(path)) { dir =>
        assertEquals(prepare(dir),DirectoryState.Published)
        assert(dir.seek(None).nonEmpty,"interruption deleted a nonterminal directory")
        dir.cleanup(active,disable); dir.cleanup(active,disable)
        refuses(Refusal.NotReady)(dir.seek(None))
      }
      Using.resource(open(path)) { dir =>
        assertEquals(dir.recorded(Kind.Profile),Coverage.Start)
        refuses(Refusal.NotReady)(dir.seek(None))
        dir.cleanup(active,disable)
      }
    }}
  }
  test("a published live handle refuses a truncated coverage file even at block EOF") {
    base { path => Using.resource(open(path)) { dir =>
      publish(dir,Vector(inlineProfile("inline")),Vector.empty)
      assertEquals(dir.seek(None),None)
      Using.resource(FileChannel.open(path.resolve("coverage"),StandardOpenOption.WRITE))(_.truncate(0))
      refuses(Refusal.JournalDivergence)(dir.seek(None))
    }}
  }

  test("a foreign file at the name of an unused published log survives recovery and cleanup") {
    def sentinel(path: Path)(step: => Unit): Unit = {
      val held = path.resolve(s"${Kind.Profile.id}-fields")
      val bytes = Array[Byte](1,3,7)
      privateFile(held,bytes)
      try refuses(Refusal.SourceLayout)(step)
      finally assert(Files.readAllBytes(held).sameElements(bytes),"recovery or cleanup touched foreign bytes")
    }
    base { path =>
      Using.resource(open(path))(d => publish(d,Vector(inlineProfile("inline")),Vector.empty))
      sentinel(path)(Using.resource(open(path))(d => { prepare(d); () }))
    }
    base { path => Using.resource(open(path)) { d =>
      publish(d,Vector(inlineProfile("inline")),Vector.empty)
      sentinel(path)(matchingCleanup(d))
    }}
  }

  private def matchingCleanup(dir: Directory): Unit =
    dir.cleanup(SourceStanding.Active(frozen.header.archive),TargetStanding.Disabled(Disabled(frozen.request.id,frozen.request.successor,Fixtures.id(70))))

  test("terminal residue refuses preparation and permits matching cleanup") {
    base { path =>
      val (dir,storage) = PostgresTransferBlockDirectory.openTogether(path,frozen,kinds)
      val foreign = path.resolve("prepared-order").resolve("foreign")
      val sentinel = Array[Byte](1,3,7)
      Using.resource(dir) { d =>
        storage()
        publish(d,Vector(inlineProfile("inline")),Vector.empty)
        privateFile(foreign,sentinel)
        // The terminal frontier commits; cleanup stops instead of deleting the unowned leaf.
        refuses(Refusal.SourceLayout)(matchingCleanup(d))
        assert(Files.readAllBytes(foreign).sameElements(sentinel))
      }
      Files.delete(foreign)
      Using.resource(open(path)) { dir =>
        refuses(Refusal.NotReady)(dir.prepareStep())
        matchingCleanup(dir)
      }
      Using.resource(open(path))(d => assertEquals(d.recorded(Kind.Profile),Coverage.Start))
    }
  }

  private def privateFile(path: Path, bytes: Array[Byte]): Unit = {
    Files.createFile(path,java.nio.file.attribute.PosixFilePermissions.asFileAttribute(java.nio.file.attribute.PosixFilePermissions.fromString("rw-------")))
    Files.write(path,bytes)
  }

  test("the prepared-order namespace shares recovery and terminal cleanup without sharing block contents") {
    base { path =>
      val name = "partition"
      val sentinel = Array[Byte](4,7,9)
      val leaf = path.resolve("prepared-order").resolve(name)
      val (d,storage) = PostgresTransferBlockDirectory.openTogether(path,frozen,kinds)
      val saved = Using.resource(d) { dir =>
        val fs = storage()
        fs.replace(name,"pending")(()) { file => file.write(java.nio.ByteBuffer.wrap(sentinel)); () }
        publish(dir,Vector(inlineProfile("inline")),Vector.empty)
        Files.readAllBytes(leaf)
      }
      val foreign = path.resolve("foreign")
      privateFile(foreign,sentinel)
      refuses(Refusal.SourceLayout)(open(path))
      assert(Files.readAllBytes(foreign).sameElements(sentinel))
      Files.delete(foreign)
      Using.resource(open(path)) { dir =>
        assertEquals(prepare(dir),DirectoryState.Published)
        assert(Files.readAllBytes(leaf).sameElements(saved),"block recovery altered the other namespace")
        matchingCleanup(dir)
        assert(!Files.exists(leaf.getParent),"terminal cleanup kept the other namespace")
      }
    }
  }

  for (reopen <- Vector(false,true)) test(if (reopen) "reopened terminal cleanup removes a forced pending order replacement"
    else "terminal cleanup removes a forced pending order replacement on the existing handle") {
    base { path =>
      val (dir,storage) = PostgresTransferBlockDirectory.openTogether(path,frozen,kinds)
      val order = path.resolve("prepared-order")
      val pending = order.resolve("pending")
      val stopped = new IllegalStateException("fixture stops after forcing the replacement")
      Using.resource(dir) { d =>
        val fs = storage()
        publish(d,Vector(inlineProfile("inline")),Vector.empty)
        val error = intercept[IllegalStateException] {
          fs.replace("partition","pending")(()) { file =>
            file.write(java.nio.ByteBuffer.wrap(Array[Byte](4,7,9)))
            file.force(true)
            throw stopped
          }
        }
        assert(error eq stopped)
        assert(Files.exists(pending) && !Files.exists(order.resolve("partition")))
        if (reopen) {
          // Commit terminal coverage but stop before removing any leaf of the order namespace.
          val foreign = path.resolve("foreign")
          val bytes = Array[Byte](1,3,7)
          privateFile(foreign,bytes)
          refuses(Refusal.SourceLayout)(matchingCleanup(d))
          assert(Files.readAllBytes(foreign).sameElements(bytes))
          Files.delete(foreign)
        } else matchingCleanup(d)
      }
      if (reopen) Using.resource(open(path)) { d =>
        refuses(Refusal.NotReady)(d.prepareStep())
        assert(Files.exists(pending))
        matchingCleanup(d)
      }
      assert(!Files.exists(order))
    }
  }

  test("reopening recognizes an empty protected order directory created before coverage committed its identity") {
    for (attach <- Vector(false,true)) base { path =>
      Using.resource(open(path))(_ => ())
      val order = path.resolve("prepared-order")
      import java.nio.file.attribute.PosixFilePermissions.*
      Files.createDirectory(order,asFileAttribute(fromString("rwx------")))
      // Coverage still records no order identity, as if the creator stopped after syncing the directory.
      val (dir,storage) = PostgresTransferBlockDirectory.openTogether(path,frozen,kinds)
      Using.resource(dir) { d =>
        assertEquals(prepare(d),DirectoryState.Building)
        if (attach) {
          storage().replace("partition","pending")(())(c => { c.write(java.nio.ByteBuffer.wrap(Array[Byte](4))); () })
          assert(Files.exists(order.resolve("partition")))
        }
        matchingCleanup(d)
      }
      assert(!Files.exists(order))
    }
  }


  test("an unclaimed order directory with foreign contents or permissions is not adopted") {
    import java.nio.file.attribute.PosixFilePermissions.*
    for (nonempty <- Vector(false,true)) base { path =>
      Using.resource(open(path))(_ => ())
      val order = path.resolve("prepared-order")
      Files.createDirectory(order,asFileAttribute(fromString(if (nonempty) "rwx------" else "rwxr-x---")))
      val sentinel = order.resolve("sentinel")
      val bytes = Array[Byte](5,8,13)
      if (nonempty) privateFile(sentinel,bytes)
      refuses(Refusal.SourceLayout)(open(path))
      if (nonempty) assert(Files.readAllBytes(sentinel).sameElements(bytes))
      else assert(Files.isDirectory(order))
    }
  }

  test("terminal cleanup refuses a forced order replacement moved away from its pending name") {
    base { path =>
      val (dir,storage) = PostgresTransferBlockDirectory.openTogether(path,frozen,kinds)
      Using.resource(dir) { d =>
        val order = path.resolve("prepared-order")
        val stop = new IllegalStateException("controlled stop")
        intercept[IllegalStateException](storage().replace("partition","pending")(()) { c => c.force(true); throw stop })
        val moved = Files.move(order.resolve("pending"),order.resolve("unrelated"))
        val before = Files.readAllBytes(moved)
        refuses(Refusal.SourceLayout)(matchingCleanup(d))
        assert(Files.readAllBytes(moved).sameElements(before))
      }
    }
  }

  for (terminal <- Vector(false,true)) test(s"interrupted block log creation is removed, not adopted (terminal=$terminal)") {
    for (bytes <- Vector(Array.emptyByteArray,Array[Byte](37))) base { path =>
      val leaf = path.resolve(s"${Kind.Profile.id}-fields")
      val handle = if (bytes.nonEmpty) {
        val first=open(path); privateFile(leaf,bytes)
        if (terminal) first else { first.close(); open(path) }
      } else {
        val stop=new IllegalStateException("stop at log creation")
        val (first,_)=PostgresTransferBlockDirectory.openTogether(path,frozen,kinds,s => if(s=="created:"+leaf.getFileName) throw stop)
        Using.resource(first) { d =>
          val (row,field)=blocked("large",BlockBytes+13L)
          assert(intercept[IllegalStateException](record(d,None,parent(Vector(row),false,Vector(field)))) eq stop)
        }
        assertEquals(Files.size(leaf),0L); open(path)
      }
      Using.resource(handle) { dir =>
        def resume(): Unit = if (terminal) matchingCleanup(dir) else { prepare(dir); () }
        if (bytes.nonEmpty) {
          refuses(Refusal.SourceLayout)(resume())
          assert(Files.readAllBytes(leaf).sameElements(bytes))
        } else { resume(); assert(!Files.exists(leaf)) }
      }
    }
  }
  test("only the exact interrupted bootstrap layout can surrender empty coverage") {
    base { path =>
      val sentinel=Array[Byte](37,91); val other=path.resolve("unrelated"); val coverage=path.resolve("coverage")
      privateFile(path.resolve("lock"),Array.emptyByteArray); privateFile(coverage,Array.emptyByteArray); privateFile(other,sentinel)
      refuses(Refusal.SourceLayout)(Using.resource(open(path))(_ => ()))
      assertEquals(Files.size(coverage),0L); assert(Files.readAllBytes(other).sameElements(sentinel))
      Files.delete(other) // now this really is the layout immediately after CREATE_NEW on coverage
      Using.resource(open(path))(d => assertEquals(d.recorded(Kind.Profile),Coverage.Start))
      assert(Files.size(coverage)>0)
    }
  }

  test("nonempty bootstrap coverage too short for an ownership stamp remains foreign") {
    base { path =>
      privateFile(path.resolve("lock"),Array.emptyByteArray)
      val coverage=path.resolve("coverage"); val sentinel=Array[Byte](113); privateFile(coverage,sentinel)
      refuses(Refusal.SourceLayout)(Using.resource(open(path))(_ => ()))
      assert(Files.readAllBytes(coverage).sameElements(sentinel))
    }
  }

  test("a foreign Frozen refuses the combined open independently of the caller's kind registration") {
    base { path =>
      Using.resource(open(path))(d => publish(d,Vector(inlineProfile("retained")),Vector.empty))
      val changed=frozen.copy(request=frozen.request.copy(successor=frozen.request.successor.copy(database="other")))
      def contents = Using.resource(Files.list(path))(_.iterator().asScala.map(p=>p->Files.readAllBytes(p).toVector).toMap)
      val before=contents
      for (otherKinds<-Vector(Set(Kind.Generation),Set(Kind.Profile,Kind.Generation))) {
        refuses(Refusal.SourceChanged)(Using.resource(chronicle.PostgresTransferOrderDirectory.open(path,changed,otherKinds,Set(Kind.Generation)))(_=>()))
        assertEquals(contents,before)
      }
      Using.resource(open(path)) { d => assertEquals(prepare(d),DirectoryState.Published); matchingCleanup(d) }
    }
  }

}
