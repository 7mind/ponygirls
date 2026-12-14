package chronicle.storage.transfer

import chronicle.{SearchWords, Wire}
import chronicle.api.Chunk
import java.lang.management.{ManagementFactory, MemoryType}
import java.nio.file.{Files, Path}
import java.security.MessageDigest
import java.util.UUID
import scala.collection.mutable
import scala.jdk.CollectionConverters.*
import Manifest.*

/** Serial logical frame work only. New rows for every page, pass and repetition. No database or timing assertion.
  * Run once per population so the first seal starts without an earlier piece run in this JVM. */
object TransferFrameMeasurement {
  private val seed = 7193
  private val bounds = Bounds.Production
  private val h = Fixtures.header(Placement.Store)
  private val reservation = Reservation(Frozen(FreezeRequest(FreezeId(h.freeze),
    TargetId(Fixtures.id(seed), "meter", Backend.MongoDB), h.placement), h), Fixtures.hash)
  private val snapshot = ExportWitness.Source(reservation.frozen).snapshot
  private val os = ManagementFactory.getPlatformMXBean(classOf[com.sun.management.OperatingSystemMXBean])

  // Each origin owns 1..127 consecutive ordinals. Unique origin+ordinal and id, text and first vector word.
  private def rows(n: Int): Iterator[Record.Piece] = new Iterator[Record.Piece] {
    private var i = 0
    private var group = 0
    private var ordinal = 0
    def hasNext: Boolean = i < n
    def next(): Record.Piece = {
      val origin = Fixtures.id(group)
      val id = PieceId(origin, ordinal, new UUID(seed, i.toLong))
      val session = Fixtures.id(group + seed)
      val chunk = Fixtures.nativeChunk(id.id, session).copy(text = "quartz zebra " * (1 + i % 64) + s"item$i")
      val bits = VectorBits.Present(256, Vector.tabulate(256)(j =>
        0x3f000000 | ((i + j * 7919 + j * i * seed) & 0x7fffff)))
      val legacy = Option.when(i % 4 == 0) {
        val words = SearchWords.of(SearchWords.document(chunk)).groupMapReduce(identity)(_ => 1L)(_ + _)
        LegacySearch(Some(ordinal), bits, PostingEvidence.fromWords(Fixtures.owner, session,
          IndexSubject.Publication(origin), id.id.toString, words.iterator.map(CountedWord.apply.tupled).toVector))
      }
      i += 1; ordinal += 1
      if (ordinal == 1 + (group * 53 % 127)) { group += 1; ordinal = 0 }
      Record.Piece(id, Value.SemanticJson(Wire.encode(Chunk.codecJson, chunk)), bits, legacy)
    }
  }

  private def pass(n: Int, repeat: String, copy: Boolean): Unit = {
    val timings = mutable.LinkedHashMap.empty[String, Long]
    def timed[A](name: String)(run: => A): A = {
      val t = System.nanoTime(); val result = run
      timings.update(name, timings.getOrElse(name, 0L) + (System.nanoTime() - t)); result
    }
    val acc = new KindAccumulator(Kind.Piece)
    val units = MessageDigest.getInstance("SHA-256")
    val pages = mutable.Map.empty[Int, Int].withDefaultValue(0)
    var after = Option.empty[Cursor]; var seq = Sequence(0)
    var origins = 0; var postings = 0; var consumed = 0; var bytes = 0L; var peakPage = 0L
    val input = rows(n)
    val memory = ManagementFactory.getMemoryMXBean
    // A GC in the middle of a page can erase its temporary frames before the next page-end sample.
    // Pool peaks include allocations between samples. Their sum is an upper bound, not a simultaneous peak.
    val pools = ManagementFactory.getMemoryPoolMXBeans.asScala.filter(_.getType == MemoryType.HEAP).toVector
    pools.foreach(_.resetPeakUsage())
    val threads = ManagementFactory.getPlatformMXBean(classOf[com.sun.management.ThreadMXBean])
    require(threads.isThreadAllocatedMemoryEnabled)
    var maxPageAllocated = 0L; var maxPageCpuCores = 0.0
    val firstLoad = os.getSystemLoadAverage; val cpu = os.getProcessCpuTime; val start = System.nanoTime()
    var peak = memory.getHeapMemoryUsage.getUsed
    while (input.hasNext) {
      val priorAlloc = threads.getTotalThreadAllocatedBytes
      val priorWall = System.nanoTime(); val priorCpu = os.getProcessCpuTime
      val batch = timed("fixture")(input.take(bounds.records).toVector)
      // Validate the actual generated discriminators, without retaining an archive's worth of fixture data.
      batch.zipWithIndex.foreach { (p, j) =>
        require(p.id.id.getLeastSignificantBits == consumed + j &&
          p.vector.asInstanceOf[VectorBits.Present].words.head == (0x3f000000 | (consumed + j)))
        if (p.id.ordinal == 0) origins += 1
        if (p.legacySearch.nonEmpty) postings += 1
      }
      var pageBytes = 0L; var frameNanos = 0L
      val page = timed("admissionInclusive") {
        val prefix = batch.takeWhile { r =>
          val t = System.nanoTime(); val length = encode(r).size.toLong; frameNanos += System.nanoTime() - t
          val fits = length <= bounds.bytes - pageBytes
          if (fits) pageBytes += length
          fits
        }
        require(prefix.size == batch.size, "fixture did not fit this page")
        Page(prefix, Option.when(input.hasNext)(Cursor(Kind.Piece, snapshot, CursorPosition.Keyset(key(prefix.last)))))
      }
      timings.update("firstFrame", timings.getOrElse("firstFrame", 0L) + frameNanos)
      timed("readerCheck")(page.check(Kind.Piece, after, snapshot, bounds))
      if (copy) {
        val prepared = timed("prepare")(ImportUnit.prepare(reservation, Progress(seq, Phase.Copy(Kind.Piece, after)), page, bounds))
        timed("suppliedCheck")(prepared.check(bounds))
        units.update(prepared.digest.bytes.toArray)
      } else {
        timed("scanCheck")(page.check(Kind.Piece, after, snapshot, bounds))
        timed("accumulate")(page.records.foreach(acc.add))
      }
      bytes += pageBytes; peakPage = peakPage.max(pageBytes); consumed += page.records.size
      pages.update(page.records.size, pages(page.records.size) + 1); after = page.next; seq = seq.next
      peak = peak.max(memory.getHeapMemoryUsage.getUsed)
      maxPageAllocated = maxPageAllocated.max(threads.getTotalThreadAllocatedBytes - priorAlloc)
      maxPageCpuCores = maxPageCpuCores.max((os.getProcessCpuTime - priorCpu).toDouble / (System.nanoTime() - priorWall))
    }
    require(consumed == n && after.isEmpty)
    val hash = if (copy) Digest(units.digest().toVector) else timed("finish")(acc.finish()).digest
    val total = System.nanoTime() - start
    val cpuSecs = (os.getProcessCpuTime - cpu) / 1e9
    if (!copy) timings += "checkedSeal" -> Seq("admissionInclusive", "readerCheck", "scanCheck", "accumulate", "finish").map(timings).sum
    println(f"METER $repeat copy=$copy n=$n seed=$seed origins=$origins uniqueIdsTextsVectors=$consumed width=256 postings=$postings bytes=$bytes peakPageBytes=$peakPage pages=${pages.toSeq.sorted.mkString(",")} hash=${hash.hex} wall=${total/1e9}%.3f cpuSeconds=$cpuSecs%.3f pageSampledHeapMax=$peak load=$firstLoad%.2f->${os.getSystemLoadAverage}%.2f")
    val poolPeak = pools.map(_.getPeakUsage.getUsed).sum
    // Linux VmHWM is the kernel's process-lifetime resident high-water mark, including heap and native memory.
    val hwm = Files.readString(Path.of("/proc/self/status")).linesIterator.find(_.startsWith("VmHWM:")).get
    println(f"MEMORY sumHeapPoolPeaks=$poolPeak maxPageAllocatedBytes=$maxPageAllocated maxPageCpuCores=$maxPageCpuCores%.2f $hwm")
    timings.filterNot(_._1 == "finish").foreach { (name, ns) =>
      println(f"RATE $name seconds=${ns/1e9}%.6f records/s=${n*1e9/ns}%.0f framedMB/s=${bytes*1e3/ns}%.2f")
    }
  }
  def main(args: Array[String]): Unit = {
    val n = args.head.toInt
    require(n > 0 && n <= 0x800000)
    for (repeat <- List("cold", "warm"); copy <- List(false, true)) pass(n, repeat, copy)
  }
}
