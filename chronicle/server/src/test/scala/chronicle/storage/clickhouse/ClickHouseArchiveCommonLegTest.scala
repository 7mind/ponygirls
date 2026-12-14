package chronicle.storage.clickhouse

import chronicle.*
import chronicle.api.*
import java.lang.management.ManagementFactory
import java.util.UUID
import scala.collection.mutable.ListBuffer
import scala.concurrent.duration.*

/** The common Archive contract on the joined door of ClickHouse, as several classes that select its cases by name prefix;
  * the last takes every case that no other selects. The cases that ingest a field of the worst legal escaped size
  * ([[WorstCaseEscapedMetadata]]) are not of this leg: ClickHouseArchiveCommonLegNativeTest states why and holds their twins. */
sealed abstract class ClickHouseArchiveCommonLegTest private[clickhouse] (part: Option[ClickHouseArchiveCommonLegTest.Part])
    extends ArchiveIndexCommonContract(ClickHouseArchiveCommonLegFixture) {
  override val munitTimeout: Duration = ClickHouseAdapter.LegBound

  private lazy val registered = {
    val tests = super.munitTests().filter(test => ClickHouseArchiveCommonLegTest.Part.of(test.name) == part)
    println(s"${getClass.getSimpleName}: inherited cases (${tests.size}):\n${tests.map(_.name).mkString("\n")}")
    tests
  }
  override final def munitTests() = registered

  private val os = ManagementFactory.getOperatingSystemMXBean
  private var sampler = Option.empty[ClickHouseArchiveCommonLegSampler]
  override def beforeEach(context: BeforeEach): Unit = {
    super.beforeEach(context)
    println(f"archive common leg start (load ${os.getSystemLoadAverage}%.2f): ${context.test.name}")
    ClickHouseArchiveCommonLegWire.reset()
    sampler = Some(new ClickHouseArchiveCommonLegSampler)
  }
  override def afterEach(context: AfterEach): Unit = try {
    val sampled = sampler.fold("")(_.stop())
    sampler = None
    println(f"archive common leg end (load ${os.getSystemLoadAverage}%.2f): ${context.test.name}; wire ${ClickHouseArchiveCommonLegWire.statements.get} statements, ${ClickHouseArchiveCommonLegWire.nanos.get / 1e9}%.1f s inside the wire$sampled")
  } finally super.afterEach(context)
}

import ClickHouseArchiveCommonLegTest.Part.*

final class ClickHouseArchiveCommonLegHeaderTest extends ClickHouseArchiveCommonLegTest(Some(Header))
final class ClickHouseArchiveCommonLegTagsTest extends ClickHouseArchiveCommonLegTest(Some(Tags))
final class ClickHouseArchiveCommonLegWindowTest extends ClickHouseArchiveCommonLegTest(Some(Window))
final class ClickHouseArchiveCommonLegTagWalkTest extends ClickHouseArchiveCommonLegTest(Some(TagWalk)) {
  // Its one case completed in 515.6 s at a host load of 41.5 on 14 December 2026 (about 17,800 statements; almost all of
  // it time on the wire). Three times the largest completed time, rounded up to 15 s (Q626). Set by the coordinator.
  override val munitTimeout = 1560.seconds
}
final class ClickHouseArchiveCommonLegKernelTest extends ClickHouseArchiveCommonLegTest(Some(Kernel)) {
  // Its one case completed in 758.0 s at a host load of 54.8 and in 687.1 s at 37.6 on 14 December 2026 (about 17,900
  // statements; almost all of it time on the wire). Three times the largest completed time, rounded up to 15 s (Q626).
  // Set by the coordinator.
  override val munitTimeout = 2280.seconds
}
final class ClickHouseArchiveCommonLegRemainderTest extends ClickHouseArchiveCommonLegTest(None)

private object ClickHouseArchiveCommonLegTest {
  enum Part(val prefixes: List[String]) {
    case Header extends Part(List("BG GoodCommunication specified: every global header sort"))
    case Kernel extends Part(List("same Archive kernel"))
    case Tags extends Part(List("a row carries"))
    case TagWalk extends Part(List("beside a term of several items"))
    case Window extends Part(List("authorization precedes", "a restriction precedes", "under a required field"))
  }
  object Part {
    def of(name: String): Option[Part] = Part.values.find(part => part.prefixes.exists(name.startsWith))
  }
}

/** Where the thread of a case spends its time: every 100 ms the state of the thread that runs the contract's body and the top
  * frame of its stack, so that a wait for a clock (a sleep or a timed wait) is told from a wait for the server (a socket read). */
private final class ClickHouseArchiveCommonLegSampler {
  private val counts = scala.collection.mutable.Map.empty[String, Int]
  @volatile private var running = true
  private val thread = new Thread(() => {
    while (running) {
      import scala.jdk.CollectionConverters.*
      val threads = Thread.getAllStackTraces.asScala.toList.filterNot(_._1 eq Thread.currentThread())
      threads.find((_, frames) => frames.exists(_.getClassName.startsWith("chronicle.ArchiveIndexCommonContract"))).foreach { (held, frames) =>
        val top = frames.headOption.fold("")(frame => s"${frame.getClassName}.${frame.getMethodName}")
        val key = s"${held.getState} ${top.take(70)}"
        counts.synchronized { counts(key) = counts.getOrElse(key, 0) + 1 }
      }
      // A thread of the engine or of the store that is asleep by the clock: a pause, not a wait for the server.
      if (threads.exists((_, frames) => frames.headOption.exists(_.getMethodName.startsWith("sleep")) && frames.exists(frame => frame.getClassName.startsWith("ponygirls.clickhouse") || frame.getClassName.startsWith("chronicle.storage.clickhouse"))))
        counts.synchronized { counts("a thread of the engine or the store sleeps") = counts.getOrElse("a thread of the engine or the store sleeps", 0) + 1 }
      try Thread.sleep(100) catch { case _: InterruptedException => () }
    }
  }, "archive-common-leg-sampler")
  thread.setDaemon(true); thread.start()
  def stop(): String = {
    running = false; thread.interrupt(); thread.join(2000)
    val total = counts.synchronized(counts.values.sum).max(1)
    counts.synchronized(counts.toList).sortBy(-_._2).take(6).map((key, n) => f"; ${n * 0.1}%.1f s ($total samples) $key").mkString
  }
}

/** The cases of the common contract that ingest a field of the worst legal escaped size cannot run on this store, and what it
  * does there is stated here (owner decision Q599: a guarantee that would need a change of a shared bound is stated as the
  * measured limit, and refused beyond it). One head's description pairs go to rows of the shared adapter's
  * ManifestWire.ControlBytes, 128 KiB, and a pair cannot be divided; a field of 8,192 U+0000 costs one pair about 156 KiB of
  * it (a NUL is six bytes in the body of the row, seven once the body is escaped as a text, and six in each of the pair's two
  * scope terms), so an ingest of one is refused whole with `UnitTooLarge` ("metadata-head"). A field of the full legal length
  * of ordinary text is admitted. The neutral cases of [[WorstCaseEscapedMetadata]] are therefore of the other stores; the
  * budget case's observation is held here by a twin with ordinary text of the full legal length in the same fields. */
final class ClickHouseArchiveCommonLegNativeTest extends ArchiveIndexCommonContract(ClickHouseArchiveCommonLegFixture) {
  override val munitTimeout: Duration = ClickHouseAdapter.LegBound
  private val limitCase = "the shared control-row cap: the widest all-NUL field that ingest admits, the typed refusal one byte above it that stores nothing, and ordinary text of the full legal length for all five keys"
  private val twinCase = "twin of the budget case, ordinary text of the full legal length in the same seven fields: a source search charges a budget of its own and its caller's alike: the same search of the same state the same, one byte less nothing; its page is bounded whatever the caller, and an indexing switch during it fails it"
  private val lineageCase = "the published format of a table page's row is read from the stored generation: a root's and a lineage version's labels are current, a leftover or a missing label fails the projection"
  override def munitTests() = super.munitTests().filter(test => Set(limitCase, twinCase, lineageCase)(test.name))

  private val ordinary = "x" * 8192
  private def stored(s: ContractStore): (Int, Int, Int) = {
    val storage = s.epochs.asInstanceOf[ClickHouseStorage]
    def count(kind: Kind): Int = storage.reading(view => Users.rest(view, kind, view.range(kind.page()(None, Users.PageRows))).size)
    (count(ChronicleKinds.Src), count(ChronicleKinds.SrcBy), count(ChronicleKinds.Rev))
  }
  /** The refusal of an ingest, by its class and state, or None where it was admitted. A refusal leaves nothing: the rows of
    * sources, of their heads and of their revisions are what they were, read back from the store. */
  private def ingest(s: ContractStore, change: Metadata => Metadata): Option[(StorageFailureClass, Option[String])] = {
    val before = stored(s)
    val request = snapshot(List("small message"))
    try { s.archive.ingest("a", request.copy(requestId = UUID.randomUUID(), metadata = change(request.metadata))); None }
    catch { case failure: StorageFailure => assertEquals(stored(s), before, "a refused ingest left a source, a head or a revision"); Some(failure.failureClass -> failure.state) }
  }

  test(limitCase) { withStore { s =>
    def nul(count: Int)(metadata: Metadata): Metadata = metadata.copy(project = Some("\u0000" * count))
    // The widest legal field is refused; the widest that is admitted is found between none and it.
    assertEquals(ingest(s, nul(8192)), Some(StorageFailureClass.UnitTooLarge -> Some("metadata-head")))
    var (admitted, refused) = (0, 8192)
    while (refused - admitted > 1) { val middle = (admitted + refused) / 2; if (ingest(s, nul(middle)).isEmpty) admitted = middle else refused = middle }
    // Measured on 14 December 2026 (host load 31 to 38): 5,659 U+0000 admitted, 5,660 refused; the whole case took 18 s.
    assertEquals(admitted, 5659)
    assertEquals(ingest(s, nul(admitted + 1)), Some(StorageFailureClass.UnitTooLarge -> Some("metadata-head")))
    assertEquals(ingest(s, nul(admitted)), None)
    // Ordinary text of the full legal length, an ASCII one and one of three-byte characters, for all five keys.
    val keys: List[(String, (Metadata, String) => Metadata)] = List("title" -> ((m, v) => m.copy(title = v)), "project" -> ((m, v) => m.copy(project = Some(v))),
      "branch" -> ((m, v) => m.copy(gitBranch = Some(v))), "producer" -> ((m, v) => m.copy(producer = v)), "model" -> ((m, v) => m.copy(model = Some(v))))
    for (text <- List(ordinary, "\u20ac" * 2730); (key, put) <- keys) assertEquals(ingest(s, put(_, text)), None, key)
  }}

  test(lineageCase) { withStore { s =>
    val id = publish(s, "a", source(List("a piece of a lineage")))
    val generation = s.archive.session("a", id).view.generationId.get
    val storage = s.epochs.asInstanceOf[ClickHouseStorage]
    def stored: StoredGeneration = storage.reading(view =>
      Users.rest(view, GenRow.kind, view.range(GenRow.kind.page()(None, Users.PageRows))).map(GenRow.value).find(_.id == generation).get)
    // The label is planted on the generation's own row and read back from it; the scope row follows as the hook keeps it.
    def label(format: String | Null): Unit = {
      storage.writing { view =>
        val owner = view.get(ChronicleKinds.Src.name, SrcRow.kind.key(stored.source)).map(SrcRow.value).get.owner
        PublishedRows.relabel(view, owner, stored.copy(format = format))
      }
      assertEquals(stored.formatLabel, Option(format))
    }
    def page = browse(s, "a", query("", ArchiveSort.Title, SortDirection.Asc, None, 10)).rows.map(row => row.head.id -> row.publishedFormat)
    val delivered = List(id -> Some(PassageFormat.ContextAwareProblems))
    assertEquals(page, delivered)
    label(GenerationRows.lineageFormat)
    assertEquals(page, delivered)
    for (leftover <- List(PassageFormat.LegacyAnnotations.toString, null)) {
      label(leftover)
      assertEquals(intercept[DomainError](page).code, "projection", s"$leftover")
    }
  }}

  // The neutral case of the same name, with the one difference that its heavy sessions hold ordinary text: so many of them
  // that the fields of the page alone, 57,344 bytes a session, pass the search's own bound.
  test(twinCase) { withStore { s =>
    publish(s,"a",source(List("needle one","second needle")),index => if(index==0) east else List(0.0,1.0,0.0))
    s.archive.ingest("a",source(List("needle two")))
    List("mode:lexical needle","mode:semantic needle","needle","project:project").foreach { expression =>
      val q=card(expression); val charges=ListBuffer.empty[Long]
      val result=cards(s,"a",q,ReadBudget.admitted(new ReadAdmission { def consume(bytes: Long): Unit = { charges+=bytes; () } }))
      assertEquals(result,cards(s,"a",q),expression); assert(result.page.rows.nonEmpty,expression)
      assert(charges.sum>0 && charges.sum<=ArchiveSearchPolicy.maximumSourceBytes,expression)
      def limited(bytes: Long): ReadBudget = ReadBudget.admitted(ReadAdmission.limited(bytes).unsafeRunSync()(using cats.effect.unsafe.implicits.global))
      assertEquals(cards(s,"a",q,limited(charges.sum)),result,expression)
      assertEquals(intercept[DomainError](cards(s,"a",q,limited(charges.sum-1))).code,"read-budget",expression)
    }
    assertEquals(intercept[DomainError](cards(s,"a",card("").copy(limit=11))).code,"invalid")
    assertEquals(intercept[DomainError](browse(s,"a",card("").copy(limit=101))).code,"invalid")
    var change=Option.empty[() => Unit]
    val switching=ReadBudget.admitted(new ReadAdmission { def consume(bytes: Long): Unit = { change.foreach(_()); change=None } })
    change=Some(() => s.chooseIndexing("c",false))
    assertEquals(intercept[DomainError](cards(s,"a",card("mode:lexical needle"),switching)).code,"unavailable")
    // A page whose selected rows are beyond the search's own bound is refused for an unrestricted caller too, in that
    // bound's words: the result of this page is beyond the result's bound as well, which refuses with the same code.
    val wide=Some(ordinary)
    val sessions=(ArchiveSearchPolicy.maximumSourceBytes/(7L*ordinary.length)).toInt+1
    (0 until sessions).foreach { _ =>
      val heavy=snapshot(List("needle heavy"))
      s.archive.ingest("c",heavy.copy(metadata=heavy.metadata.copy(title=ordinary,producer=ordinary,project=wide,gitBranch=wide,gitCommit=wide,gitRemote=wide,model=wide)))
    }
    val refused=intercept[DomainError](cards(s,"c",card("")))
    assertEquals((refused.code,refused.detail),("read-budget","archive search source byte budget exceeded"))
    assertEquals(browse(s,"c",card("")).total,sessions.toLong)
  }}
}
