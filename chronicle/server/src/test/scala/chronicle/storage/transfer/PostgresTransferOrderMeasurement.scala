package chronicle.storage.transfer

import chronicle.PostgresTransferOrderDirectory
import chronicle.PostgresTransferOrderSeam.*
import chronicle.PostgresTransferBlockSeam.Coordinate
import Manifest.*
import java.util.UUID
import java.nio.file.{Files,Path}
import java.lang.management.ManagementFactory
import java.util.concurrent.{Executors,TimeUnit}
import java.util.concurrent.atomic.AtomicLong
import scala.jdk.CollectionConverters.*
import scala.util.Using

object PostgresTransferOrderMeasurement {
  private[transfer] def sample(shape: Int,n: Int): Entry = {
    val epoch: Part.Archive = Part.Archive(ArchiveOrigin.Epoch(new UUID(0,n.toLong)))
    def message(i: Int): Identity = Identity.Fixed(Kind.Message,Vector(epoch,Part.Num(i)))
    val span = shape match {
      case 0 => Span.One(message(0))
      case 1 => Span.Closed(message(0),message(5))
      case _ => Span.Parent(Identity.Fixed(Kind.Message,Vector(epoch)),Vector(ChildColumn.Number))
    }
    Entry(span,Address(Vector(Coordinate.Id(new UUID(13,n)),Coordinate.Number(n)),None))
  }
  private def disk(p: Path): Long = Using.resource(Files.walk(p))(_.iterator().asScala.filter(Files.isRegularFile(_)).map(Files.size).sum)
  private def remove(p: Path): Unit = Using.resource(Files.walk(p))(_.iterator().asScala.toVector.reverse.foreach(Files.delete))
  private val header=Fixtures.header(Placement.Store)
  private val frozen=Frozen(FreezeRequest(FreezeId(header.freeze),TargetId(Fixtures.id(83),"order-measurement",Backend.MongoDB),header.placement),header)
  private def at(n: Int): Frontier = Frontier.At(0,Address(Vector(Coordinate.Number(n)),None),None,None)
  /** Pool peaks need not coincide. Observe the whole heap in each sample instead; this
    * is a sampled maximum of used bytes (including garbage), not an exact live-set peak. */
  private final class HeapSamples extends AutoCloseable {
    private val bean=ManagementFactory.getMemoryMXBean
    val baseline: Long=bean.getHeapMemoryUsage.getUsed
    private val high=new AtomicLong(baseline)
    private def sample(): Long=high.accumulateAndGet(bean.getHeapMemoryUsage.getUsed,java.lang.Math.max)
    private val timer=Executors.newSingleThreadScheduledExecutor()
    private val task=timer.scheduleWithFixedDelay(() => { sample(); () },0,10,TimeUnit.MILLISECONDS)
    def maximum: Long=sample()
    def close(): Unit = { task.cancel(false); timer.shutdownNow(); () }
  }
  def main(args: Array[String]): Unit = {
    val limit=20L*1000*1000*1000
    var deadline=Long.MaxValue
    val thresholdOnly=args.toList==List("threshold")
    val sizes=if (thresholdOnly) Vector.empty else if(args.nonEmpty) args.map(_.toInt).toVector else Vector(100000,1000000,10000000)
    val edges=for (shape<-Vector(0,1,2); extra<-Vector(0,1)) yield {
      val count=PostgresTransferOrderDirectory.SortBudget/PostgresTransferOrderDirectory.charge(sample(shape,0))
      (Math.toIntExact(count)+extra,shape,true)
    }
    val plan=(if(args.isEmpty || thresholdOnly) edges else Vector.empty) ++
      (for(n<-sizes; shape<-Vector(0,1,2)) yield (n,shape,false))
    final class BudgetStop extends RuntimeException
    for ((n,shape,threshold)<-plan) {
      if(n>=10000000 && deadline==Long.MaxValue) deadline=System.nanoTime()+java.util.concurrent.TimeUnit.MINUTES.toNanos(20)
      val p=Files.createTempDirectory("chronicle-order-measurement")
      var reached=0
      try {
        var spills=0L; var reads=0L; var frames=0L
        val factory=PostgresTransferOrderDirectory.configured(PostgresTransferOrderDirectory.SortBudget,s => {
          if(System.nanoTime()>=deadline) throw new BudgetStop
          s match {
            case "spill" => spills+=1; case "read-run" => reads+=1
            case "frame-header" =>
              frames+=1
              // These fixtures have fixed-width keys and <=128 children/page. Even 512 largest
              // pages are much smaller than the reserved half-gigabyte headroom.
              if(frames%512==0 && disk(p)+512L*1024*1024>=limit) throw new BudgetStop
            case _ => ()
          }
        })
        val h=factory.open(p,frozen,Set(Kind.Profile),Set(Kind.Message))
        try {
          while(h.prepareStep()==chronicle.PostgresTransferBlockSeam.DirectoryState.Checking) ()
          System.gc()
          Using.resource(new HeapSamples) { heap =>
            val started=System.nanoTime(); val order=h.order.partition(frozen,Kind.Message,_=>None)
            var i=0; var before: Frontier=Frontier.Start; var space=disk(p)
            // Alternate steps below and above the counted sort bound; reversed native order within both.
            var wide=false
            while(i<n && System.nanoTime()<deadline && space + 512L*1024*1024 < limit) {
              val next=if (threshold) n else math.min(n,i+(if(wide) 10000 else 256)); wide= !wide
              val entries=Vector.tabulate(next-i)(j=>sample(shape,next-j-1)); val after=at(next)
              order.prepare(Step(before,after,entries,Vector.empty,Set.empty)); before=after; i=next; reached=i; space=disk(p)
            }
            if(i<n) throw new BudgetStop
            val built=System.nanoTime(); order.prepare(Step(before,Frontier.End,Vector.empty,Vector.empty,Set.empty)); val completed=System.nanoTime()
            val key=Key(Kind.Message,Vector(Part.Archive(ArchiveOrigin.Epoch(new UUID(0,math.max(0,i-2)))),Part.Num(0)))
            val r=reads; val hits=order.seek(Some(key),1).size; val done=System.nanoTime(); space=disk(p)
            val peak=heap.maximum; val per=PostgresTransferOrderDirectory.charge(sample(shape,0))
            println(s"ORDER shape=$shape target=$n reached=$i charge=$per bytes=$space diskPer=${space.toDouble/i} sampledWholeHeapMaxBytes=$peak baselineBytes=${heap.baseline} sampledMaxAboveBaselinePerEntry=${(peak-heap.baseline).toDouble/i} buildMs=${(built-started)/1000000} completeMs=${(completed-built)/1000000} lateUs=${(done-completed)/1000} reads=${reads-r} hits=$hits spills=$spills maxHeap=${Runtime.getRuntime.maxMemory()}")
          }
        } finally h.close()
      } catch { case _: BudgetStop => println(s"ORDER capped shape=$shape target=$n reached=$reached bytes=${disk(p)}") } finally remove(p)
    }
  }
}
