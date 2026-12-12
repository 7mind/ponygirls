package chronicle.storage.transfer

import chronicle.{PostgresTransferBlockSeam as B, PostgresTransferOrderDirectory as D, PostgresFrozenTransferRead}
import chronicle.PostgresTransferOrderSeam.*
import java.nio.file.{Files,Path,StandardOpenOption as O}
import java.nio.file.attribute.PosixFilePermissions as Permissions
import scala.jdk.CollectionConverters.*
import scala.util.Using
import Manifest.*

final class PostgresTransferOrderDirectoryTest extends PostgresTransferOrderContract {
  private val blockKinds=Set(Kind.Profile)
  private val k=Kind.Message
  private val h=Fixtures.header(Placement.Store)
  private val witness=Frozen(FreezeRequest(FreezeId(h.freeze),TargetId(Fixtures.id(80),"durable-order",Backend.MongoDB),h.placement),h)
  private def base[A](use: Path=>A): A = {
    val path=Files.createTempDirectory("order-directory-test")
    try use(path) finally Using.resource(Files.walk(path))(_.iterator().asScala.toVector.reverse.foreach(Files.delete))
  }
  private def open(path: Path,f: Factory=D) = f.open(path,witness,blockKinds,Set(k))
  private def recover(d: CombinedDirectory): Int = {
    var remaining=1000; while(d.prepareStep()==B.DirectoryState.Checking && remaining>0) remaining-=1
    assert(remaining>0); 1000-remaining
  }
  private def partition(d: CombinedDirectory) = d.order.partition(witness,k,_=>None)
  private def sample(i: Int) = PostgresTransferOrderMeasurement.sample(0,i)
  private def cursor(i: Int): Key = Key(k,Vector(Part.Archive(ArchiveOrigin.Epoch(new java.util.UUID(0,i))),Part.Num(0)))
  private def at(i: Int): Frontier.At = Frontier.At(0,Address(Vector(B.Coordinate.Number(i)),None),None,None)
  private def step(a: Frontier,b: Frontier,entries: Entry*) = Step(a,b,entries.toVector,Vector.empty,Set.empty)
  private val first=step(Frontier.Start,at(2),sample(3)); private val end=step(at(2),Frontier.End,sample(1))
  private val census=step(Frontier.Start,Frontier.End,sample(1),sample(3))
  private def cleanup(d: CombinedDirectory): Unit = d.cleanup(SourceStanding.Active(h.archive),
    TargetStanding.Disabled(Disabled(witness.request.id,witness.request.successor,Fixtures.id(70))))
  private def refuse(code: Refusal)(act: => Any): Unit = assertEquals(intercept[TransferFailure](act).code,code)
  private def privateFile(path: Path,bytes: Array[Byte]): Unit = {
    Files.createFile(path,Permissions.asFileAttribute(Permissions.fromString("rw-------"))); Files.write(path,bytes)
  }
  protected def withVolume(run: Open=>Unit): Unit = base { path =>
    var held=Option.empty[CombinedDirectory]
    try run { (w,ks) => held.foreach(_.close()); held=None
      val d=D.open(path,w,blockKinds,ks); held=Some(d); recover(d); d.order
    } finally held.foreach(_.close())
  }

  // Enumerate the writes of the real protocol. Each repetition throws ONLY at the selected cut,
  // closes the process handle, and observes the same files through a fresh bounded recovery.
  private final class Stop extends RuntimeException
  for (phase<-Vector("preparation","completion","comparison")) test(s"controlled stops throughout $phase leave precisely a replayable prefix") {
    val survived=scala.collection.mutable.Set.empty[Boolean]
    def exercise(stopAt: Option[Int]): Int = base { path =>
      var writes=0; var armed=false
      val factory=D.configured(D.SortBudget,s => if (armed && s!="read-run" && s!="spill") {
        writes+=1; if(stopAt.contains(writes)) throw new Stop
      })
      Using.resource(open(path,factory)) { d =>
        recover(d); val p=partition(d)
        if (phase!="preparation") p.prepare(first)
        if (phase=="comparison") p.prepare(end)
        def action(): Unit = phase match {
          case "preparation" => p.prepare(first); case "completion" => p.prepare(end); case _ => p.compare(census)
        }
        armed=true
        if (stopAt.nonEmpty) intercept[Stop](action()) else action()
        armed=false
      }
      Using.resource(open(path)) { d =>
        recover(d); val p=partition(d)
        phase match {
          case "preparation" => assert(Set[State](State.Absent,State.Preparing(at(2)))(p.state)); refuse(Refusal.NotReady)(p.seek(None,1))
          case "completion" => assert(Set[State](State.Preparing(at(2)),State.Complete)(p.state))
          case _ => assert(Set[Frontier](Frontier.Start,Frontier.End)(p.compared))
        }
        if (stopAt.nonEmpty) survived += (phase match {
          case "preparation" => p.state==State.Preparing(at(2)); case "completion" => p.state==State.Complete; case _ => p.compared==Frontier.End
        })
        p.prepare(first); p.prepare(end)
        assertEquals(p.seek(None,3),Vector(sample(1),sample(3)))
        p.compare(census); assertEquals(p.compared,Frontier.End); cleanup(d)
      }; writes
    }
    val cuts=exercise(None); (1 to cuts).foreach(n=>exercise(Some(n)))
    assert(survived(true) && survived(false),"cuts must observe both sides of the atomic replacement")
  }

  test("cleanup can resume across the terminal replacement and each unlink under the same lock") {
    def exercise(stopAt: Option[Int]): Int = base { path =>
      var writes=0; var armed=false
      val f=D.configured(D.SortBudget,s => if (armed && s!="read-run") { writes+=1; if(stopAt.contains(writes)) throw new Stop })
      Using.resource(open(path,f)) { d =>
        recover(d); val p=partition(d); p.prepare(first); p.prepare(end); p.compare(census)
        val row: Record.Profile=Record.Profile("small",Fixtures.space,"policy",Fixtures.nil)
        val page=Page(Vector(row),None)
        d.record(Kind.Profile,None,Bounds.Production,B.ParentPage(PostgresFrozenTransferRead.ReadPage(page,1,0,encode(row).size),Vector.empty))
        d.compare(Kind.Profile,None,Bounds.Production,page); d.publish()
        armed=true
        if(stopAt.nonEmpty) intercept[Stop](cleanup(d)) else cleanup(d)
        armed=false
      }
      Using.resource(open(path)) { d =>
        try recover(d) catch { case f: TransferFailure if f.code==Refusal.NotReady => () } // terminal frontier already committed
        cleanup(d)
        assert(!Files.exists(path.resolve("prepared-order"))); assert(!Files.exists(path.resolve("coverage")))
      }; writes
    }
    val cuts=exercise(None); assert(cuts>0); (1 to cuts).foreach(n=>exercise(Some(n)))
  }

  private def publishEmptyBlocks(d: B.Directory): Unit = {
    val empty=Page(Vector.empty,None)
    d.record(Kind.Profile,None,Bounds.Production,B.ParentPage(PostgresFrozenTransferRead.ReadPage(empty,0,0,0),Vector.empty))
    d.compare(Kind.Profile,None,Bounds.Production,empty); d.publish()
  }
  private def buildingWithoutBlockAccess(d: CombinedDirectory): Unit = {
    val phase=d.prepareStep()
    refuse(Refusal.NotReady)(d.seek(None)); refuse(Refusal.NotReady)(d.publish())
    assertEquals(phase,B.DirectoryState.Building)
  }

  test("a published block base loses combined publication when a heap rewrite invalidates its comparison") {
    base { path =>
      val old=Heap(HeapFile(63,15,32),17); val now=old.identity.copy(file=70)
      Using.resource(open(path)) { d =>
        recover(d); val p=d.order.partition(witness,k,_=>Some(old.identity))
        p.prepare(first.copy(reads=Set(old))); p.prepare(end); p.compare(census)
        publishEmptyBlocks(d); assertEquals(d.seek(None),None)
        refuse(Refusal.SourceChanged)(d.order.partition(witness,k,_=>Some(now)))
        buildingWithoutBlockAccess(d)
      }
      Using.resource(open(path)) { d =>
        recover(d); buildingWithoutBlockAccess(d)
        val p=d.order.partition(witness,k,_=>Some(now)); p.prepare(first.copy(reads=Set(Heap(now,17)))); p.prepare(end)
        buildingWithoutBlockAccess(d); p.compare(census); d.publish()
        assertEquals(d.prepareStep(),B.DirectoryState.Published); assertEquals(d.seek(None),None)
      }
    }
  }

  test("attaching required order partitions to published blocks cannot expose block EOF before the census") {
    base { path =>
      Using.resource(chronicle.PostgresTransferBlockDirectory.open(path,witness,blockKinds))(publishEmptyBlocks)
      Using.resource(open(path)) { d =>
        recover(d); buildingWithoutBlockAccess(d)
        val p=partition(d); p.prepare(first); p.prepare(end); buildingWithoutBlockAccess(d)
        p.compare(census); d.publish(); assertEquals(d.prepareStep(),B.DirectoryState.Published); assertEquals(d.seek(None),None)
      }
    }
  }

  test("a heap rewrite between consumed ranges refuses the next step and clears its frontier after reopen") {
    base { path =>
      val old=Heap(HeapFile(63,15,32),17); val replacement=old.identity.copy(file=70)
      Using.resource(open(path)) { d => recover(d)
        d.order.partition(witness,k,_=>Some(old.identity)).prepare(first.copy(reads=Set(old)))
      }
      Using.resource(open(path)) { d => recover(d)
        refuse(Refusal.SourceChanged)(d.order.partition(witness,k,_=>Some(replacement)).prepare(end))
      }
      Using.resource(open(path)) { d => recover(d)
        val p=d.order.partition(witness,k,_=>Some(replacement)); assertEquals(p.state,State.Absent)
        refuse(Refusal.JournalGap)(p.prepare(end)); refuse(Refusal.NotReady)(p.seek(Some(cursor(3)),1))
      }
    }
  }

  for (terminal<-Vector(false,true)) test(s"reserved order creation cut versus an unstamped foreign byte (terminal=$terminal)") {
    for (bytes<-Vector(Array.emptyByteArray,Array[Byte](17))) base { path =>
      val leaf=path.resolve("prepared-order/order-runs")
      val handle=if (bytes.nonEmpty) {
        val d=open(path); recover(d); privateFile(leaf,bytes)
        if (terminal) d else { d.close(); open(path) }
      } else {
        val f=D.configured(D.SortBudget,s => if(s=="created:"+leaf.getFileName) throw new Stop)
        Using.resource(open(path,f)) { d=> recover(d); intercept[Stop](partition(d).prepare(first)) }
        assertEquals(Files.size(leaf),0L); open(path)
      }
      Using.resource(handle) { next =>
        def resume(): Unit = if (terminal) cleanup(next) else { recover(next); () }
        if (bytes.nonEmpty) { refuse(Refusal.SourceLayout)(resume()); assert(Files.readAllBytes(leaf).sameElements(bytes)) }
        else { resume(); assert(!Files.exists(leaf)) }
      }
    }
  }
  test("looking up a transient tag leaves every order artifact byte-for-byte unchanged") {
    base { path =>
      val kind=Kind.PublicationTag
      val parent=Identity.Fixed(kind,Vector(Part.Id(Fixtures.gen)))
      val entry=Entry(Span.Parent(parent,Vector(ChildColumn.Text)),Address(Vector.empty,None))
      Using.resource(D.open(path,witness,blockKinds,Set(kind))) { d =>
        recover(d); val p=d.order.partition(witness,kind,_=>None)
        p.prepare(Step(Frontier.Start,Frontier.End,Vector(entry),Vector.empty,Set.empty))
        def contents = Using.resource(Files.list(path.resolve("prepared-order")))(_.iterator().asScala.map(f=>f->Files.readAllBytes(f).toVector).toMap)
        val before=contents
        val transient=Key(kind,Vector(Part.Id(Fixtures.gen),Part.Text(java.util.UUID.randomUUID().toString)))
        assertEquals(p.covering(transient),Some(entry)); assertEquals(p.exact(transient),None)
        assertEquals(p.seek(Some(transient),1),Vector.empty[Entry]); assertEquals(contents,before)
      }
    }
  }

  test("foreign witness, foreign names and truncated committed runs never yield an empty tail") {
    base { path =>
      Using.resource(open(path)) { d=>recover(d); val p=partition(d); p.prepare(first); p.prepare(end) }
      val order=path.resolve("prepared-order"); val head=order.resolve("order-state"); val saved=Files.readAllBytes(head)
      val other=witness.copy(request=witness.request.copy(successor=witness.request.successor.copy(database="other")))
      refuse(Refusal.SourceChanged)(D.open(path,other,blockKinds,Set(k))); assert(Files.readAllBytes(head).sameElements(saved))
      val foreign=order.resolve("unrelated"); privateFile(foreign,Array[Byte](24))
      Using.resource(open(path)) { d=> refuse(Refusal.SourceLayout)(recover(d)); assertEquals(Files.readAllBytes(foreign).toVector,Vector(24.toByte)) }
      Files.delete(foreign); val arena=order.resolve("order-runs")
      Using.resource(open(path)) { d=> recover(d); val p=partition(d)
        Using.resource(java.nio.channels.FileChannel.open(arena,O.WRITE))(_.truncate(Files.size(arena)-1))
        refuse(Refusal.JournalGap)(p.seek(Some(cursor(3)),1))
      }
      Using.resource(open(path)) { d=> refuse(Refusal.JournalGap)(recover(d)); refuse(Refusal.NotReady)(partition(d)) }
    }
  }
  test("spilled runs recover with block coverage in one handle; a late lookup does not read the preceding runs") {
    base { path =>
      var spills=0; var reads=0
      val f=D.configured(4096, { case "spill" => spills+=1; case "read-run" => reads+=1; case _ => () })
      val n=503; val ordered=Vector.tabulate(n)(sample); val input=scala.util.Random(712).shuffle(ordered)
      Using.resource(open(path,f)) { d => recover(d); val p=partition(d)
        val row: Record.Profile=Record.Profile("small",Fixtures.space,"policy",Fixtures.nil)
        val page=Page(Vector(row),None); val parent=B.ParentPage(PostgresFrozenTransferRead.ReadPage(page,1,0,encode(row).size),Vector.empty)
        refuse(Refusal.NotReady)(d.record(Kind.Profile,None,Bounds.Production,parent))
        p.prepare(Step(Frontier.Start,Frontier.End,input,Vector.empty,Set.empty)); assert(spills>0)
        d.record(Kind.Profile,None,Bounds.Production,parent); d.compare(Kind.Profile,None,Bounds.Production,page)
        refuse(Refusal.NotReady)(d.publish()); p.compare(Step(Frontier.Start,Frontier.End,ordered.reverse,Vector.empty,Set.empty)); d.publish()
      }
      Using.resource(open(path,f)) { d =>
        refuse(Refusal.NotReady)(partition(d)); assert(recover(d)>1)
        val p=partition(d); reads=0
        assertEquals(p.seek(Some(cursor(n-2)),1),Vector(sample(n-1))); assert(reads<n/8,s"late seek read $reads runs")
        assertEquals(d.seek(None),None); cleanup(d)
        assertEquals(Using.resource(Files.list(path))(_.iterator().asScala.map(_.getFileName.toString).toSet),Set("lock"))
      }
    }
  }
}
