package chronicle.storage.mongodb

import chronicle.*
import chronicle.api.ContentView
import java.util.UUID
import ponygirls.mongodb.ServerSuite
import scala.concurrent.duration.*

/** What publications cost on the MongoDB storage: the statements that the server took for each unit of a publication
  * and of a retirement on the storage's collections and on the store's head, in their order, as the server's profiler
  * kept them (StatementLog); that every read of what a generation holds goes by the index of its collection's keys,
  * or by the index of the passages' ids, and examines no more keys than it answers documents; the bound of time
  * that each statement of those reads travels with; and what the switch's unit holds at the bound of the tags that
  * one switch changes, measured. The lists are pinned: a unit that came to read a document by a statement more, or
  * to write where it only read, fails here. A unit's reading of the store's clock, its commit and its end without
  * one are commands of other namespaces and are not among the statements. */
final class MongoPublicationCostsTest extends munit.FunSuite with MongoPublicationFixtures {
  override val munitTimeout: Duration = 10.minutes
  private def read(collection: String): String = s"$collection query"
  private def insert(collection: String): String = s"$collection insert"
  private def put(collection: String): String = s"$collection update"
  private def remove(collection: String): String = s"$collection remove"
  private val (staged, generations, passages, spans, pieces, words, vectors, deltas, counts, published, leftovers, members) =
    ("ch_staged", "ch_generations", "ch_passages", "ch_spans", "ch_pieces", "ch_words", "ch_vectors", "ch_tag_deltas", "ch_tag_counts", "ch_published", "ch_leftovers", "ch_rebuild_members")
  /** The authority of a claim: its job, its source, its owner's user, target and preference, each by its id. */
  private val authority = "ponygirls_indexing_preferences query" :: List("ch_jobs aggregate", read("ch_sources"), read("ch_users"), read("ch_targets"))
  private val head = "ponygirls_store findAndModify"
  /** What every unit of a call reads first: the claim's authority and the run's staged generation. */
  private val held = authority :+ read(staged)
  private def load: String = java.nio.file.Files.readString(java.nio.file.Path.of("/proc/loadavg")).takeWhile(_ != ' ')

  test("what the units of a publication cost: each reads the claim's authority by five ids and the run's staged generation by its key, then what it decides of, and writes its rows, a statement a collection, the staged generation and the store's head; the reads between two units are units that only read; the switch writes the generation, the source, the scope document, the lineage's tag counts, the staged changes removed, what it leaves, the staged generation removed and the job; a retirement reads its entry, counts the words of what it takes and removes them with their vectors") { MongoFixture { fixture =>
    val storage = started(fixture)
    val log = new StatementLog(fixture)
    try {
      def cost(what: String, expected: List[String])(work: => Unit): Vector[Statement] = {
        val sent = log.during(work)
        println(s"chronicle-mongodb cost: $what: ${sent.size}: ${sent.mkString("; ")}")
        assertEquals(sent.map(_.named).toList, expected, what)
        assert(!sent.exists(_.scanned), s"$what: no statement reads a collection without an index")
        sent
      }
      // A root's start asks, before the job's staged generations, what its switch will write for the cohorts of its
      // source: the source's members at the claim's target, by the members' index of source and epoch.
      val start = authority ++ List(read(members), read(staged), insert(staged), head)
      // A version's start asks, after the job's staged generations, whether its claim must publish a root: whether
      // its run is a cohort member's, by the members' index of job and run, and whether a member of its source
      // waits for its retirement, by the index of source and epoch.
      val versionStart = authority ++ List(read(staged), read(members), read(members), insert(staged), head)
      val (memberRun, sourceMembers) = ("IXSCAN { job: 1, run: 1 }", "IXSCAN { source: 1, epoch: 1 }")
      val lastPassages = held ++ List(insert(passages), insert(spans), insert(generations), put(staged), head)
      val finals = held :+ read(passages)
      val made = source(storage)
      val first = claimed(storage)
      val root = Outline.root(made.session, pieces = 9, perPassage = 3, perWindow = 3, "root")
      cost("publishProblems, a root of 3 passages and 9 pieces",
        start ++ lastPassages ++ finals ++
          held ++ List(read(deltas), insert(pieces), insert(words), insert(vectors), insert(deltas), put(staged), head) ++
          held ++ List(read(generations), read(deltas), read(members), put(generations), put("ch_sources"), put(published), insert(counts), remove(deltas), remove(staged), put("ch_jobs"), head))(
        assert(storage.publishProblems(first, rootRows(first, root))))
      cost("publishProblems, a claim whose job is Complete", authority :+ read(staged))(assert(!storage.publishProblems(first, rootRows(first, root))))
      cost("retire, a source whose switches left nothing", List(read(leftovers), read("ch_work")))(storage.retire(first))
      val asked = cost("publicationParent, a source without a later revision's claim", List(read("ch_sources"), read(members), read(members), read(generations), read("ch_revisions"), read(generations)))(assert(storage.publicationParent(first).nonEmpty))
      assertEquals(List(asked(1), asked(2)).map(read => (read.plan, read.keys, read.answered)), List((Some(memberRun), 0L, 0L), (Some(sourceMembers), 0L, 0L)),
        "the claim's run is no member's and its source has none: asked by the members' index of job and run, then by the one of source and epoch")
      appended(storage, made, 5)
      val next = claimed(storage)
      val grown = root.continued(pieces = 12, label = "next", relabel = true)
      val written = versionRows(storage, next, grown, root)
      val parent = List(read(generations), read(generations))
      cost("publishProblems, a version that writes 3 of its parent's pieces again and 6 of its own",
        versionStart ++ lastPassages ++
          held ++ parent ++ List(read(pieces)) ++
          held ++ parent ++ List(read(vectors), read(pieces)) ++
          finals ++
          held ++ List(read(generations), read(pieces), read(deltas), insert(pieces), insert(words), insert(vectors), insert(deltas), put(staged), head) ++
          held ++ List(read(generations), read(generations), read(generations), read(deltas), read(counts), read(published), read(members), put(generations), put("ch_sources"), put(published), put(counts), put(counts), insert(counts),
            remove(deltas), put(leftovers), remove(staged), put("ch_jobs"), head))(
        assert(storage.publishProblems(next, written)))
      cost("retire, the pieces that a version wrote again", List(read(leftovers), read(leftovers), s"$words aggregate", remove(words), remove(vectors), read(vectors), remove(leftovers), head, read("ch_work")))(storage.retire(next))
      cost("StorageMaintenance.retire and sweepStaged, a store without work", List(read(leftovers), read("ch_window_leftovers"), read("ch_ended_windows"), read("ch_part_retirement"), read("ch_work"), s"$staged aggregate", read(leftovers))) {
        import cats.effect.unsafe.implicits.global
        storage.maintenance.retire.unsafeRunSync(); storage.maintenance.sweepStaged.unsafeRunSync()
      }
    } finally log.close()
  }}

  test("every read of what a generation holds goes by an index and examines no more keys than it answers documents, whatever the generation's size: of a root of 10 000 pieces and of a version over it that holds the root's pieces and its own, a page of chunks with its costs, across the boundary of the two runs too, a page of passages, a passage by its id and a page of its spans; and each statement of those reads travels under the bound of the read that asks, while `passages` and `passageSpans`, which take no budget, send every statement of theirs under the store's bound of a statement") { MongoFixture { fixture =>
    val storage = started(fixture)
    val log = new StatementLog(fixture)
    try {
      val made = source(storage)
      val first = claimed(storage)
      val root = Outline.root(made.session, pieces = 10000, perPassage = 100, perWindow = 50, "root")
      assert(storage.publishProblems(first, rootRows(first, root)))
      val rootView = viewOf(storage, made.session)
      appended(storage, made, 5)
      val next = claimed(storage)
      val grown = root.continued(pieces = 10400, label = "next", relabel = true)
      assert(storage.publishProblems(next, versionRows(storage, next, grown, root)))
      val view = viewOf(storage, made.session)
      val bound = storage.limits.content.admittedStatement
      val keyed = Set("EXPRESS_IXSCAN { _id: 1 }", "IXSCAN { _id: 1 }")
      /** The statements of `work`, each by scans of `plans` alone (a page across two runs is a scan a run) and examining no more keys than the documents it answers. */
      def cost(what: String, plans: Set[String], expected: List[String], within: Option[Long])(work: => Unit): Unit = {
        val sent = log.during(work)
        println(s"chronicle-mongodb cost: $what: ${sent.size}: ${sent.mkString("; ")}")
        assertEquals(sent.map(_.named).toList, expected, what)
        sent.foreach(statement => assert(statement.plan.exists(_.split(", ").forall(plans)) && statement.keys <= statement.answered && statement.documents <= statement.answered, s"$what: $statement"))
        assertEquals(sent.map(_.bound).distinct.toList, List(within), s"$what: the bound of each statement")
      }
      for ((name, pin, outline) <- List(("the root", rootView, root), ("the version", view, grown)); under <- List(Some(bound), None)) {
        val (generation, revision) = (pin.generationId.get, pin.revision)
        def viewed[A](work: (ponygirls.mongodb.ReadUnit, ViewedGeneration) => A): A = storage.reading(unit => work(unit, PublicationPorts.forView(unit, made.session, generation, revision, under)))
        val within = under.map(_.toMillis).orElse(Some(ServerSuite.Limits.statement.toMillis))
        val bounded = under.fold("under the store's bound")(of => s"under ${of.toMillis} ms")
        // A page of chunks: under a bound its costs first, by a statement that fetches none of them.
        val page = List("ch_generations query") ++ under.map(_ => "ch_pieces query") :+ "ch_pieces query"
        List(0, 9850, outline.pieces - 30).foreach { offset =>
          cost(s"a page of 100 chunks of $name from $offset, $bounded", keyed, page, within)(viewed { (unit, of) =>
            val (charge, total, fetch) = PublicationPorts.chunkPage(unit, of, offset, 100, under)
            val chunks = fetch()
            assertEquals((total, chunks.map(_.text), charge > 0L), (outline.pieces, (offset until math.min(outline.pieces, offset + 100)).map(outline.text).toList, under.nonEmpty))
          })
        }
        cost(s"a page of 100 passages of $name from 40, $bounded", keyed, List("ch_generations query", "ch_passages query"), within)(viewed { (unit, of) =>
          assertEquals(Generations.passages(unit, of, 40, 100, under).map(_.ordinal).toList, (40 until math.min(outline.passages, 140)).toList)
        })
        cost(s"a passage of $name by its id and a page of its spans, $bounded", keyed + "IXSCAN { pid: 1 }", List("ch_generations query", "ch_passages query", "ch_spans query"), within)(viewed { (unit, of) =>
          val passage = Generations.passage(unit, of, outline.id(99), under).getOrElse(fail("the generation holds the passage"))
          assertEquals((passage.ordinal, Generations.spans(unit, of, passage, 0, 100, under).size), (99, Outline.Spans))
        })
      }
      // The two reads of the port: no budget, so the store's bound, on every statement of the frame and of the page.
      val store = Some(ServerSuite.Limits.statement.toMillis)
      // The frame: the source and its reader, the view's generation, the extent of the view's revision.
      val frame = List("ch_sources query", "ch_users query", "ponygirls_indexing_preferences query", "ch_generations query", "ch_revisions query")
      val epoch = "ch_epochs query"
      def port(what: String, expected: List[String])(work: => Unit): Unit = {
        val sent = log.during(work)
        println(s"chronicle-mongodb cost: $what: ${sent.size}: ${sent.mkString("; ")}")
        assertEquals((sent.map(_.named).toList, sent.map(_.bound).distinct.toList, sent.exists(_.scanned)), (expected, List(store), false), what)
      }
      port("passages, a page of the version's", frame ++ List("ch_passages query", epoch, epoch))(assertEquals(storage.passages("a", made.session, 0, 100, Some(view)).total, grown.passages.toLong))
      port("passageSpans, a passage of the version's", frame ++ List("ch_passages query", "ch_spans query", epoch, epoch))(
        assertEquals(storage.passageSpans("a", made.session, grown.id(99), 0, 100, Some(view)).total, Outline.Spans.toLong))
      port("passages, a view without a generation", List("ch_sources query", "ch_users query", "ponygirls_indexing_preferences query", "ch_revisions query"))(
        assertEquals(storage.passages("a", made.session, 0, 100, Some(ContentView(2, None))).total, 0L))
    } finally log.close()
  }}

  test("a unit of a version's pieces reads of its parent the pieces at the ordinals that it writes and no other, however far apart they lie: a version of a parent of 201 pieces in one open passage, a piece a step, that writes the parent's first piece again and two pieces from its parent's cut on, reads in the unit that records the three the two pieces of its parent that they take the place of") { MongoFixture { fixture =>
    val storage = started(fixture)
    val log = new StatementLog(fixture)
    try {
      val made = source(storage)
      val first = claimed(storage)
      val root = Outline.root(made.session, pieces = 201, perPassage = 1000, perWindow = 1, "root")
      assert(storage.publishProblems(first, rootRows(first, root)))
      val lineage = viewOf(storage, made.session).generationId.get
      appended(storage, made, 5)
      val next = claimed(storage)
      // The version's first piece carries a tag more than the parent's, as a piece does whose metadata horizon
      // reaches the redone step; the pieces between it and the cut carry what they carried.
      val grown = root.continued(pieces = 202, label = "root", relabel = false).copy(marked = Set(0))
      val written = versionRows(storage, next, grown, root)
      val sent = log.during(assert(storage.publishProblems(next, written)))
      assertEquals((written.carried.size, written.rewritten.toList), (200, List((0L, 1L))), "one window before the cut is written again")
      // The unit of the part: the last read of pieces before its insert is the read of the parent's, with the
      // further batches of its answer, if it has any. It examines the two documents that it answers; a scan of the
      // keys' index for two keys that are apart examines the key after the first once more.
      val inserts = sent.indexWhere(_.named == insert(pieces))
      val parent = sent.take(inserts).drop(sent.take(inserts).lastIndexWhere(_.named == read(pieces))).filter(_.collection == pieces)
      println(s"chronicle-mongodb cost: a unit of pieces 0, 200 and 201 of a version, its read of the parent's pieces: ${parent.mkString("; ")}")
      assertEquals((sent.count(_.named == insert(pieces)), parent.map(_.named).toList, parent.map(_.documents).sum, parent.map(_.answered).sum), (1, List(read(pieces)), 2L, 2L),
        s"the pieces of the parent at the ordinals 0 and 200: ${parent.mkString("; ")}")
      assert(parent.map(_.keys).sum <= 3L && !parent.exists(_.scanned), parent.mkString("; "))
      assertEquals((read(storage, made.session, viewOf(storage, made.session)), tagCounts(storage, lineage)), (grown.content, grown.tagCounts))
    } finally log.close()
  }}

  test("the switch's unit at the bound of the tags that one switch changes, measured: a root whose pieces carry 12 000 tags inserts their counts and removes its 12 000 staged changes, 24 005 documents with its own five; a version that takes 6 000 tags from its lineage's counts and adds 6 000 removes and inserts as many counts and removes its 12 000 staged changes, 24 006 documents with what it leaves; each is one unit under the bounds of every unit, 25 000 documents; a root of one tag more is refused before its switch writes, as often as it is made") { MongoFixture { fixture =>
    val seam = new CaseSeam
    val storage = started(fixture, seam = seam)
    assertEquals((storage.limits.publications.tags, storage.limits.unit.documents), (12000, 25000), "production's bounds")
    def count(collection: Collection): Int = fixture.db.rows(collection.name).size
    /** The publication of `rows` up to its switch, as a process ends there, and then the call that switches: a start
      * that writes nothing and the switch's unit, timed together. What the unit changed of the tags' documents. */
    def switched(what: String, documents: Int, claim: Claim, rows: () => OutlinedRows): Unit = {
      seam.outside { case (Units.PublishSwitch, 0) => throw new Abandoned }
      intercept[Abandoned](storage.publishProblems(claim, rows()))
      seam.reset()
      val staged = count(TagCounts.deltas.collection)
      val (before, started) = (head(storage), System.nanoTime())
      assert(storage.publishProblems(claim, rows()))
      val took = (System.nanoTime() - started) / 1000000L
      assertEquals((staged, count(TagCounts.deltas.collection), head(storage) - before, seam.units), (12000, 0, 1L, Vector(Units.PublishStart, Units.PublishSwitch)), what)
      println(s"chronicle-mongodb measure: the switch of $what at ${storage.limits.publications.tags} changed tags: one unit of $documents documents in $took ms (load $load)")
    }
    // A root of one passage whose 1 333 pieces carry nine tags of their own: 12 000 tags with the passage's three.
    val whole = source(storage)
    val first = claimed(storage)
    val root = Outline.root(whole.session, pieces = 1333, perPassage = 1333, perWindow = 100, "old").copy(own = 9)
    assertEquals(root.tagCounts.size, 12000)
    switched("a root", 24005, first, () => rootRows(first, root))
    assertEquals((count(TagCounts.counts.collection), tagCounts(storage, viewOf(storage, whole.session).generationId.get) == root.tagCounts), (12000, true))
    // A version that writes every piece of its parent again under other tags: 5 999 tags of the pieces' own and the
    // passage's label go, and as many come.
    val made = source(storage)
    val parent = claimed(storage)
    val old = Outline.root(made.session, pieces = 857, perPassage = 857, perWindow = 100, "old").copy(own = 7)
    assert(storage.publishProblems(parent, rootRows(parent, old)))
    val lineage = viewOf(storage, made.session).generationId.get
    appended(storage, made, 5)
    val next = claimed(storage)
    val grown = old.continued(pieces = 857, label = "new", relabel = true)
    assertEquals(((old.tagCounts.keySet -- grown.tagCounts.keySet).size, (grown.tagCounts.keySet -- old.tagCounts.keySet).size), (6000, 6000))
    switched("a version", 24006, next, () => versionRows(storage, next, grown, old))
    assertEquals((tagCounts(storage, lineage), storage.reading(Published.get(_, made.session)).map(_.generated.toSet), read(storage, made.session, viewOf(storage, made.session)).chunks.size),
      (grown.tagCounts, Some(grown.tagCounts.keySet), 857))
    // One tag more than a switch changes: two passages, so a fourth tag of the passages.
    val beyond = source(storage)
    val refused = claimed(storage)
    val many = Outline.root(beyond.session, pieces = 1333, perPassage = 667, perWindow = 100, "old").copy(own = 9)
    assertEquals(many.tagCounts.size, 12001)
    def failure(): (StorageFailureClass, Option[String]) = { val error = intercept[StorageFailure](storage.publishProblems(refused, rootRows(refused, many))); (error.failureClass, error.state) }
    assertEquals(failure(), (StorageFailureClass.UnitTooLarge, Some(Publication.Beyond.Tags)))
    val before = head(storage)
    assertEquals((failure(), head(storage), publishedOf(storage, beyond.session), stagedOf(storage, refused).map(_.step)), ((StorageFailureClass.UnitTooLarge, Some(Publication.Beyond.Tags)), before, None, Some(15)))
  }}
}
