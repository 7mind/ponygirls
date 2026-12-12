package chronicle.storage.transfer

import chronicle.{PostgresTransferDatumRenderer,PostgresTransferFrozenBudget}
import Manifest.*
import java.lang.management.{ManagementFactory,MemoryType}
import scala.jdk.CollectionConverters.*

/** A bounded measurement of the actual renderer; no synthetic SQL rows or archive payload. */
object PostgresTransferDatumMeasurement {
  private val kind = Kind.Profile
  private val opening = "{\"𐀀\":-2.0e-100,\"\uE000\":[0,1e100,\"a\\t\\\\\\\"\\u2028\"],\"body\":\""
  private val depth = 60
  private val wide = 2048
  private val prefix = "["*depth + "[" + "0,"*wide + opening
  private val suffix = "\"}]" + "]"*depth
  private def value(n: Int): String = prefix + "x"*(n-prefix.length-suffix.length) + suffix
  private val heap = ManagementFactory.getMemoryPoolMXBeans.asScala.filter(_.getType == MemoryType.HEAP).toVector
  private def timed[A](tier: String,phase: String)(run: => A): Either[Refusal,A] = {
    System.gc()
    heap.foreach(_.resetPeakUsage())
    val before = heap.map(_.getUsage.getUsed).sum
    val start = System.nanoTime()
    val result = try Right(run) catch { case e: TransferFailure => Left(e.code) }
    val ms = (System.nanoTime()-start)/1000000.0
    val peak = heap.map(_.getPeakUsage.getUsed).sum
    println(f"renderer tier=$tier phase=$phase ms=$ms%.2f beforeHeap=$before peakHeapUpper=$peak result=${result.fold(_.toString,_ => "admitted")}")
    result
  }
  private def sample(tier: String,n: Int): Unit = {
    val source = value(n)
    timed(tier,"proof")(PostgresTransferDatumRenderer.proof(kind,source)).foreach { r =>
      println(s"renderer tier=$tier lexicalUnits=$n canonicalBytes=${r.ref.length}")
      if (r.ref.length > BlockBytes) {
        timed(tier,"early")(PostgresTransferDatumRenderer.window(kind,source,r.ref,0))
        val late = (r.ref.length-1)/BlockBytes * BlockBytes
        timed(tier,"late")(PostgresTransferDatumRenderer.window(kind,source,r.ref,late))
      }
    }
  }
  private val NearNativeCap = "pg-near-native-cap" -> (2*BlockBytes-1024)
  private def postgres(tiers: Vector[(String,Int)]): Unit = {
    import cats.effect.unsafe.implicits.global
    import chronicle.{Database,IndexProfileCatalog,PostgresFrozenTransferRead,PostgresFrozenTransferRegistry,Sql}
    import java.util.Base64
    import scala.util.Using
    import PostgresTransferFenceFixture.*
    tiers.foreach { (label,n) => owned { f =>
      val source = new Array[Byte](n*3/4)
      new java.util.Random(837L).nextBytes(source)
      val name = Base64.getEncoder.withoutPadding().encodeToString(source)
      val config = f.config.copy(annotation=f.config.annotation.copy(model=name))
      Using.resource(new Database(config,IndexProfileCatalog.current(config))) { db =>
        db.initialize()
        val profile = db.profiles.preferred.profile
        val size = db.transaction(c => Sql.one(c,"SELECT pg_catalog.pg_column_size(descriptor) FROM ch_index_profiles WHERE profile=?",profile)(_.getLong(1))).get
        println(s"renderer tier=$label storedBytes=$size")
        val fence = current(db)
        val frozen = fence.freeze(request()).unsafeRunSync()
        val registry = new PostgresFrozenTransferRegistry(fence,frozen)
        def read[A](work: chronicle.PostgresTransferRenderSeam.Admitted => A): A = fence.readFrozen(frozen) { s =>
          val range = registry.blockOrderedRange(s,kind,None)
          val q = PostgresFrozenTransferRead.Query(s"SELECT descriptor FROM ONLY ${range.table} WHERE profile=?",Vector(profile))
          work(PostgresTransferDatumRenderer.admit(s,kind,q))
        }.unsafeRunSync()
        timed(label,"proof")(read(a => a.nativeCharge -> a.prove())).foreach { (charge,p) =>
          println(s"renderer tier=$label expandedCharge=${charge.expandedBytes} textCharge=${charge.textBytes} canonicalBytes=${p.ref.length}")
          timed(label,"early")(read(_.window(p.ref,0)))
          val late = (p.ref.length-1)/BlockBytes * BlockBytes
          timed(label,"late")(read(_.window(p.ref,late)))
        }
      }
    }}
  }

  def main(args: Array[String]): Unit = {
    println(s"renderer maxHeap=${Runtime.getRuntime.maxMemory()}")
    args.toVector match {
      case Vector("--registry") => postgres(Vector("pg-1MiB" -> BlockBytes,"pg-8MiB" -> (8*BlockBytes),"pg-64MiB" -> (64*BlockBytes),NearNativeCap))
      case Vector("--near-native-cap") => postgres(Vector(NearNativeCap))
      case Vector() => local()
      case _ => throw new IllegalArgumentException("unknown measurement mode")
    }
  }
  private def local(): Unit = {
    sample("1MiB",BlockBytes)
    sample("8MiB",8*BlockBytes)
    sample("64MiB",64*BlockBytes)
    // Determine the exact lexical step for this shape before running the costly path at the last admitted
    // and first refused sizes. This measures a shape, not a universal bound on all JSONB inputs.
    var low = prefix.length+suffix.length; var high = 16*BlockBytes
    while (high-low > 1) {
      val next = low + (high-low)/2
      try { PostgresTransferFrozenBudget.preflight(kind,value(next),true); low = next }
      catch { case e: TransferFailure if e.code == Refusal.Limit => high = next }
    }
    println(s"renderer lexicalWindowCap=$low firstRefused=$high")
    sample("window-cap",low)
    val above = value(high)
    timed("above-window-cap","proof")(PostgresTransferDatumRenderer.proof(kind,above)).foreach { r =>
      timed("above-window-cap","early")(PostgresTransferDatumRenderer.window(kind,above,r.ref,0))
    }
    timed("wide","proof")(PostgresTransferDatumRenderer.proof(kind,"[" + "0,"*100000 + "0]"))
    timed("deep","proof")(PostgresTransferDatumRenderer.proof(kind,"["*100 + "0" + "]"*100))
    timed("expansive","proof")(PostgresTransferDatumRenderer.proof(kind,"1e-20000000"))
  }
}
