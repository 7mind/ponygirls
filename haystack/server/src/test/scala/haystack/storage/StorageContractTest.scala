package haystack.storage

import cats.effect.{Deferred, IO}
import cats.syntax.all.*
import haystack.application.TestQueries
import haystack.domain.*
import haystack.query.SearchInput
import haystack.retrieval.{HaystackRetrieval, ProjectionPolicy}
import ponygirls.auth.{IndexingChoice, IndexingPolicy, IndexingService}
import ponygirls.retrieval.*
import scala.jdk.CollectionConverters.*
import TestSupport.*

/** The contract of [[HaystackStorage]]: what the storage of a server guarantees whatever keeps it, stated once and run
  * on the in-memory storage and on PostgreSQL. The accounts' side of it (retained identities, preferences) is in the
  * suites that reach it through the account plane and the worker. What only PostgreSQL has (the rows of its tables,
  * its locks, its migrations) stays in the suites that say so.
  */
abstract class StorageContract(adapter: StorageAdapter) extends ContractSuite {
  private val policy = ProjectionPolicy("storage-contract-approved-fields", true, Vector("/public"), 4096)
  private val profile = Some(RetrievalProfile(EmbeddingSpace("synthetic-fixture", "v1", 3, true, "", "", "cosine"), policy.id))
  private val key = ItemKey("p", "a")
  /** A started storage of a store of its own, and the retrieval of a server over it that has no embedding client. */
  private def check(name: String)(body: (StoreUnderTest, HaystackStorage, TestQueries) => IO[Unit]): Unit = test(name + " [" + adapter.label + "]") {
    run(adapter.store.use { store =>
      val storage = store.open(policy, profile, IndexingPolicy.defaults)
      storage.migrate(Activity) *> storage.initializeProjection *> body(store, storage, TestQueries(new HaystackRetrieval(policy, profile, storage.index, storage.background, None, 16)))
    })
  }
  /** The sources of project `p` found by the words, each with the version of its hit. */
  private def found(retrieval: TestQueries, text: String, includeArchived: Boolean = false): IO[List[(String, String)]] =
    retrieval.search(text, RetrievalMode.Lexical, Some("p"), includeArchived, 0, 20).map(_.hits.map(hit => hit.id -> hit.version))

  /** What the items hold of the item under `key`: its current revision as it was acknowledged, and its history. */
  private def authoritative(items: ItemRepository): IO[(Option[(Long, String, ItemMetadata)], Vector[RevisionMeta])] =
    (items.current(key).map(_.map(item => (item.revision, item.documentCanonical, item.metadata))), items.history(key)).tupled

  check("a commit and its projection take effect together: the approved text of the new revision is found at once, a replay changes nothing, the archive flag follows the item and only the current revision has a job") { (_, storage, retrieval) => for {
    _ <- IO(assertEquals((storage.index.namespace, storage.index.controlsIndexing, storage.background.namespace), ("haystack", true, "haystack")))
    operation <- IO(op(document = doc("visible title", "{\"public\":{\"note\":\"approved searchable words\"},\"private\":\"confidential\",\"n\":9007199254740993}")))
    first <- storage.items.commit(operation, Alice, Now)
    page <- retrieval.search("searchable", RetrievalMode.Lexical, Some("p"), false, 0, 20)
    _ = assertEquals(page.hits.map(hit => hit.id -> hit.version), List("p:a" -> s"1/${policy.id}"))
    title <- found(retrieval, "visible"); _ = assertEquals(title.map(_._1), List("p:a"))
    unapproved <- List("confidential", "9007199254740993").traverse(found(retrieval, _)); _ = assertEquals(unapproved, List(Nil, Nil))
    replay <- storage.items.commit(operation, Alice, Later); _ = assertEquals(replay, first.copy(replayed = true))
    again <- retrieval.search("searchable", RetrievalMode.Lexical, Some("p"), false, 0, 20); _ = assertEquals(again, page)
    archived <- IO(op(revision = 1L, document = operation.documentCanonical.replace("\"actual\"", "\"archived\"")))
    _ <- storage.items.commit(archived, Bot, Later)
    hidden <- found(retrieval, "searchable"); _ = assertEquals(hidden, Nil)
    explicit <- found(retrieval, "searchable", includeArchived = true); _ = assertEquals(explicit, List("p:a" -> s"2/${policy.id}"))
    claimed <- storage.background.unit(_.claim(30, Later)); _ = assertEquals(claimed.map(claim => claim.sourceId -> claim.version), Some("p:a" -> s"2/${policy.id}"))
    other <- storage.background.unit(_.claim(30, Later)); _ = assertEquals(other, None)
  } yield () }

  check("a commit whose projection the index refuses keeps nothing: no revision, no recorded write, no change of what is found; the same request commits once the index accepts it") { (store, storage, retrieval) => for {
    _ <- storage.items.commit(op(document = doc("original", "{\"public\":\"original searchable\"}")), Alice, Now)
    // The index already holds, with other content, the version the next commit projects: that projection is a conflict.
    squatter = SourceProjection("p:a", s"2/${policy.id}", List(InputChunk("squatter", "squatter text", ChunkProvenance("fields", None, None, None))),
      Vector(ProjectionAttribute(AttributeKey.parse("project"), AttributeValue("p"))), Set("authenticated"), true, false, None, Set(Alice.userId, Bot.userId))
    _ <- storage.index.unit(_.put(squatter))
    operation <- IO(op(revision = 1L, document = doc("changed", "{\"public\":\"replacement searchable\"}")))
    refused <- storage.items.commit(operation, Bot, Later).attempt
    _ = assertEquals(refused.left.toOption.collect { case error: RetrievalError => error.code }, Some("conflict"))
    current <- storage.items.current(key); _ = assertEquals(current.map(item => item.revision -> item.document.title), Some(1L -> "original"))
    history <- storage.items.history(key); _ = assertEquals(history.map(_.revision), Vector(1L))
    writes <- store.recordedWrites; _ = assertEquals(writes, 1L)
    browse <- storage.items.search(SearchInput("replacement")); _ = assertEquals(browse.items, Vector.empty)
    kept <- found(retrieval, "squatter"); _ = assertEquals(kept, List("p:a" -> squatter.version))
    _ <- storage.index.unit(_.purge("p:a"))
    retry <- storage.items.commit(operation, Bot, Later); _ = assertEquals((retry.revision, retry.replayed), (2L, false))
    replaced <- found(retrieval, "replacement"); _ = assertEquals(replaced, List("p:a" -> s"2/${policy.id}"))
    browsed <- storage.items.search(SearchInput("replacement")); _ = assertEquals(browsed.items.map(_.revision), Vector(2L))
    replay <- storage.items.commit(operation, Bot, Later); _ = assertEquals(replay, retry.copy(replayed = true))
  } yield () }

  check("commits that race for one item are decided one after another, each with its projection: one writes, the others are recorded conflicts, and every replay repeats its outcome") { (store, storage, retrieval) => for {
    operations <- IO(Vector.tabulate(10)(i => op(document = doc(s"racer $i", "{\"public\":\"raced words\"}"))))
    start <- Deferred[IO, Unit]
    racers <- operations.traverse(operation => (start.get *> storage.items.commit(operation, Alice, Now).attempt).start)
    _ <- start.complete(())
    results <- racers.traverse(_.joinWithNever)
    outcomes = results.map(_.left.map { case fault: Fault => fault.code -> fault.currentRevision; case other => throw other })
    _ = assertEquals((outcomes.count(_.isRight), outcomes.collect { case Left(refusal) => refusal }), (1, Vector.fill(9)("conflict" -> Some(1L))))
    winner = operations(outcomes.indexWhere(_.isRight))
    held <- authoritative(storage.items)
    _ = assertEquals((held._1.map(current => current._1 -> current._2), held._2.map(_.revision)), (Some(1L -> winner.documentCanonical), Vector(1L)))
    writes <- store.recordedWrites; _ = assertEquals(writes, 10L)
    hits <- found(retrieval, "raced"); _ = assertEquals(hits, List("p:a" -> s"1/${policy.id}"))
    replays <- operations.traverse(storage.items.commit(_, Alice, Later).attempt)
    _ = assertEquals(replays.map(_.left.map { case fault: Fault => fault.code -> fault.currentRevision; case other => throw other }), outcomes.map(_.map(_.copy(replayed = true))))
    again <- authoritative(storage.items); _ = assertEquals(again, held)
  } yield () }

  check("commits, account transactions that change an indexing preference, queries and item searches run side by side: each one ends, and what is found afterwards follows the last preference") { (_, storage, retrieval) =>
    val count = 12
    def choose(choice: IndexingChoice): IO[Unit] = storage.accounts.transaction { accounts =>
      accounts.indexing(IndexingService.Haystack, IndexingPolicy.defaults).setChoice(Alice.userId, choice)
      ()
    }
    val writers = (1 to count).toVector.map(i => storage.items.commit(op(key = s"p:side$i", document = doc(s"side $i", "{\"public\":\"sidewords\"}")), Alice, Now).void)
    val readers = Vector.fill(count)(found(retrieval, "sidewords").void) ++ Vector.fill(count)(storage.items.search(SearchInput("sidewords")).void)
    // The preference changes in one order, so its last value is known; everything else runs beside it and each other.
    val choices = Vector(IndexingChoice.Disable, IndexingChoice.Enable, IndexingChoice.Disable).traverse_(choose)
    for {
      _ <- (writers ++ readers :+ choices).parSequence_
      hidden <- (found(retrieval, "sidewords"), storage.items.search(SearchInput("sidewords", limit = 100)), storage.items.search(SearchInput("project:p", limit = 100))).tupled
      _ = assertEquals((hidden._1, hidden._2.items, hidden._3.items.size), (Nil, Vector.empty, count))
      _ <- choose(IndexingChoice.Inherit)
      shown <- (found(retrieval, "sidewords"), storage.items.search(SearchInput("sidewords", limit = 100))).tupled
      _ = assertEquals((shown._1.map(_._1).toSet, shown._2.items.map(_.item).toSet), ((1 to count).map(i => s"p:side$i").toSet, (1 to count).map(i => s"side$i").toSet))
    } yield ()
  }

  check("the store is bound to one activity project: the same one again changes nothing, another one is refused as a configuration fault and changes nothing") { (_, storage, _) => for {
    _ <- storage.items.commit(op(), Alice, Now)
    _ <- storage.migrate(Activity)
    _ <- expectFault(storage.migrate("other-namespace"), "config")
    _ <- storage.migrate(Activity)
    current <- storage.items.current(key); _ = assertEquals(current.map(_.revision), Some(1L))
  } yield () }

  check("start-up projects every current item again under the storage's own corpus policy, once, for every storage of the store; items and their history stay as they were") { (store, storage, retrieval) => for {
    _ <- storage.items.commit(op(document = doc("first title", "{\"public\":\"alpha body\",\"internal\":\"beta body\"}")), Alice, Now)
    _ <- storage.items.commit(op(revision = 1L, document = doc("second title", "{\"public\":\"alpha body\",\"internal\":\"beta body\"}")), Bot, Later)
    before <- authoritative(storage.items)
    initial <- List("alpha", "beta").traverse(found(retrieval, _)); _ = assertEquals(initial, List(List("p:a" -> s"2/${policy.id}"), Nil))
    // Another server over the same store: its policy approves the other field, and it has no embedding profile.
    widened = ProjectionPolicy("storage-contract-internal-field", true, Vector("/internal"), 4096)
    restarted = store.open(widened, None, IndexingPolicy.defaults)
    _ <- restarted.migrate(Activity) *> restarted.initializeProjection
    other = TestQueries(new HaystackRetrieval(widened, None, restarted.index, restarted.background, None, 16))
    rebuilt <- other.search("beta", RetrievalMode.Lexical, Some("p"), false, 0, 20)
    _ = assertEquals(rebuilt.hits.map(hit => hit.id -> hit.version), List("p:a" -> s"2/${widened.id}"))
    narrowed <- found(other, "alpha"); _ = assertEquals(narrowed, Nil)
    seen <- found(retrieval, "beta"); _ = assertEquals(seen, List("p:a" -> s"2/${widened.id}"))
    _ <- restarted.initializeProjection
    same <- other.search("beta", RetrievalMode.Lexical, Some("p"), false, 0, 20); _ = assertEquals(same, rebuilt)
    after <- authoritative(restarted.items); _ = assertEquals(after, before)
  } yield () }

  /** A lease that outlasts any case: no case here is about a lease that ends. */
  private val Lease = 3600

  check("an item whose approved fields were not sent in the order of their keys is projected by its commit as every start-up projects it: start-up, of this storage and of another over the store, succeeds and leaves the commit's head, whose chunks are in the order of the stored text") { (store, storage, retrieval) => for {
    // Approved string leaves of an object, of an object in it and of an object in an array, none sent in the order of its
    // keys. The stored text has the members of every object in that order.
    operation <- IO(op(document = doc("unsorted fields", """{"public":{"zulu":"zulu words","mike":[{"b":"array second","a":"array first"}],"alpha":{"y":"nested second","x":"nested first"}},"internal":"unapproved"}""")))
    _ <- storage.items.commit(operation, Alice, Now)
    // The commit's head as the index holds it: the chunks its job is to embed, in their order.
    claimed <- storage.background.unit(_.claim(Lease, Later)).map(_.getOrElse(fail("the commit queued no job")))
    _ <- storage.initializeProjection
    restarted = store.open(policy, profile, IndexingPolicy.defaults)
    _ <- restarted.migrate(Activity) *> restarted.initializeProjection
    // No start-up replaced the head: the claim of the commit's job is still current, and no other job was queued.
    _ <- restarted.background.read(_.requireCurrent(claimed))
    queued <- restarted.background.unit(_.claim(Lease, Later)); _ = assertEquals(queued, None)
    held <- restarted.items.current(key).map(_.getOrElse(fail("the store lost the item")))
    _ = assertEquals((held.revision, held.documentCanonical), (1L, operation.documentCanonical))
    _ = assertEquals((claimed.sourceId, claimed.version, claimed.chunks), ("p:a", s"1/${policy.id}", policy.project(held).chunks))
    _ = assertEquals(claimed.chunks.map(chunk => (chunk.provenance.field, chunk.provenance.pointer, chunk.text)), List(("title", Some("/title"), "unsorted fields"), ("description", Some("/description"), "d"),
      ("fields", Some("/public/alpha/x"), "nested first"), ("fields", Some("/public/alpha/y"), "nested second"), ("fields", Some("/public/mike/0/a"), "array first"),
      ("fields", Some("/public/mike/0/b"), "array second"), ("fields", Some("/public/zulu"), "zulu words")))
    hits <- List("zulu", "nested", "array", "unapproved").traverse(found(retrieval, _))
    _ = assertEquals(hits, List(List("p:a" -> s"1/${policy.id}"), List("p:a" -> s"1/${policy.id}"), List("p:a" -> s"1/${policy.id}"), Nil))
  } yield () }

  check("what a query answers of an item does not depend on the order its request sent the fields in: of two items with the same approved fields, one sent in the order of their keys and one not, a query that several chunks of each match equally is answered with the same chunk of both") { (_, storage, retrieval) => for {
    _ <- storage.items.commit(op(key = "p:in-order", document = doc("first", """{"public":{"a":"tied words","b":"tied words","c":"tied words"}}""")), Alice, Now)
    _ <- storage.items.commit(op(key = "p:otherwise", document = doc("second", """{"public":{"c":"tied words","b":"tied words","a":"tied words"}}""")), Alice, Now)
    page <- retrieval.search("tied", RetrievalMode.Lexical, Some("p"), false, 0, 20)
    // Which of equal chunks a store answers with is the store's choice (the first by chunk id, or the first in the
    // projection's order); it is the same choice for both items.
    answered = page.hits.map(hit => hit.id -> (hit.chunk.provenance.pointer, hit.chunk.text)).toMap
    _ = assertEquals((answered.keySet, answered.get("p:otherwise")), (Set("p:in-order", "p:otherwise"), answered.get("p:in-order")))
  } yield () }

  check("a store that an earlier server left with an item's chunks in the order of its request is refused at start-up under that policy, as a conflict of the index, and nothing changes; a storage under a policy of another name starts on it and projects every item afresh, each found by words at once and by vector once it is embedded again; after that the first name starts too") { (store, storage, _) =>
    val space = profile.map(_.space).getOrElse(fail("the suite's profile"))
    /** Answers every text with one vector and keeps the texts of each call, in their order. */
    val batches = new java.util.concurrent.ConcurrentLinkedQueue[List[String]]()
    val embedding = new EmbeddingClient {
      def documents(text: List[String]): IO[List[List[Double]]] = IO { batches.add(text); text.map(_ => List(1.0, 0.0, 0.0)) }
      def query(text: String): IO[List[Double]] = IO.pure(List(1.0, 0.0, 0.0))
    }
    def embedded: Vector[List[String]] = batches.asScala.toVector
    def served(storage: HaystackStorage, policy: ProjectionPolicy): HaystackRetrieval =
      new HaystackRetrieval(policy, Some(RetrievalProfile(space, policy.id)), storage.index, storage.background, Some(embedding), 16)
    /** The worker, until no job is due. */
    def embed(retrieval: HaystackRetrieval): IO[Unit] = retrieval.worker(event => IO.raiseError(new AssertionError(event.line))).get.once.iterateWhile(identity).void
    /** The sources found by words, each with the version of its hit; those found by vector; and how many are still to be embedded. */
    def state(retrieval: HaystackRetrieval): IO[(List[(String, String)], List[String], Long)] = for {
      lexical <- TestQueries(retrieval).search("words", RetrievalMode.Lexical, Some("p"), false, 0, 20)
      semantic <- TestQueries(retrieval).search("words", RetrievalMode.Semantic, Some("p"), false, 0, 20)
    } yield (lexical.hits.map(hit => hit.id -> hit.version).sorted, semantic.hits.map(_.id).sorted, semantic.pending)
    /** Every current item as it was acknowledged. */
    def current(items: ItemRepository): IO[Set[(ItemKey, Long, String, ItemMetadata)]] = items.allCurrent().map(_.map(held => (held.key, held.revision, held.documentCanonical, held.metadata)).toSet)
    /** A storage of the store as a server with this policy and its embedding profile opens it, started. */
    def started(policy: ProjectionPolicy): IO[HaystackStorage] = IO(store.open(policy, Some(RetrievalProfile(space, policy.id)), IndexingPolicy.defaults)).flatTap(opened => opened.migrate(Activity) *> opened.initializeProjection)
    // The same approvals under another name: another identity of the policy, so another version of every head.
    val renamed = ProjectionPolicy(policy.name + "-renamed", policy.includeMetadata, policy.approvedFieldPrefixes, policy.maxChunkBytes)
    val first = served(storage, policy)
    for {
      unsorted <- IO(op(key = "p:unsorted", document = doc("unsorted", """{"public":{"b":"beta words","a":"alpha words"}}""")))
      _ <- storage.items.commit(unsorted, Alice, Now)
      _ <- storage.items.commit(op(key = "p:sorted", document = doc("sorted", """{"public":{"a":"gamma words","b":"delta words"}}""")), Alice, Now)
      item <- storage.items.current(unsorted.key).map(_.getOrElse(fail("the store lost the item")))
      // What a server before the correction left of the first item: its head under the same version, with the chunks of
      // its fields in the order of the request, b before a.
      head = policy.project(item)
      left = head.copy(chunks = head.chunks.take(2) ++ head.chunks.drop(2).reverse)
      _ = assertEquals(left.chunks.flatMap(_.provenance.pointer), List("/title", "/description", "/public/b", "/public/a"))
      _ <- storage.index.unit { view => view.purge("p:unsorted"); view.put(left) }
      _ <- embed(first)
      _ = assertEquals(embedded.toSet, Set(List("unsorted", "d", "beta words", "alpha words"), List("sorted", "d", "gamma words", "delta words")))
      before <- state(first)
      _ = assertEquals(before, (List("p:sorted" -> s"1/${policy.id}", "p:unsorted" -> s"1/${policy.id}"), List("p:sorted", "p:unsorted"), 0L))
      items <- current(storage.items)
      // Start-up under the policy that projected the item: of this storage, and of another over the store.
      again <- storage.initializeProjection.attempt
      restart <- started(policy).attempt
      _ = assertEquals(List(again, restart).map(_.left.toOption.collect { case error: RetrievalError => error.code }), List(Some("conflict"), Some("conflict")))
      unchanged <- (state(first), current(storage.items)).tupled; _ = assertEquals(unchanged, (before, items))
      recovered <- started(renamed)
      second = served(recovered, renamed)
      afresh <- state(second)
      _ = assertEquals(afresh, (List("p:sorted" -> s"1/${renamed.id}", "p:unsorted" -> s"1/${renamed.id}"), Nil, 2L))
      _ <- embed(second)
      // Every item was embedded again, the affected one with its chunks in the order of the stored text.
      _ = assertEquals((embedded.size, embedded.drop(2).toSet), (4, Set(List("unsorted", "d", "alpha words", "beta words"), List("sorted", "d", "gamma words", "delta words"))))
      published <- state(second); _ = assertEquals(published, (afresh._1, List("p:sorted", "p:unsorted"), 0L))
      // The next start-up under the new name finds every head as it left it: nothing is to be embedded.
      later <- started(renamed)
      _ <- embed(served(later, renamed))
      settled <- state(second); _ = assertEquals((settled, embedded.size), (published, 4))
      // The first name again is once more another version of every head: start-up replaces each and refuses none.
      back <- started(policy)
      _ <- back.initializeProjection
      returned <- state(served(back, policy)); _ = assertEquals(returned, (before._1, Nil, 2L))
      kept <- current(back.items); _ = assertEquals(kept, items)
    } yield ()
  }

  test("generated documents, each written in another order and spelling than its stored text has, are projected by their commits as start-up projects them: start-up, of this storage and of another over the store, leaves every head, and the leaves of each are in the order of the stored text [" + adapter.label + "]") {
    import GeneratedDocuments.{Policy as every, document, leavesOf}
    val embedded = Some(RetrievalProfile(EmbeddingSpace("synthetic-fixture", "v1", 3, true, "", "", "cosine"), every.id))
    val documents = (1L to 16L).toVector.map(seed => s"p:generated$seed" -> document(seed))
    run(adapter.store.use { store =>
      val storage = store.open(every, embedded, IndexingPolicy.defaults)
      /** Every job that is due, each claimed once: the heads as the index holds them. */
      def claims(found: Vector[WorkClaim]): IO[Vector[WorkClaim]] = storage.background.unit(_.claim(Lease, Later)).flatMap(_.fold(IO.pure(found))(claim => claims(found :+ claim)))
      for {
        _ <- storage.migrate(Activity) *> storage.initializeProjection
        operations <- documents.traverse((id, generated) => IO(op(key = id, document = generated.json)))
        _ <- operations.traverse_(storage.items.commit(_, Alice, Now))
        claimed <- claims(Vector.empty)
        _ = assertEquals(claimed.map(_.sourceId).sorted, documents.map(_._1).sorted)
        _ <- storage.initializeProjection
        restarted = store.open(every, embedded, IndexingPolicy.defaults)
        _ <- restarted.migrate(Activity) *> restarted.initializeProjection
        // No start-up replaced a head: every claim is still current, and no other job was queued.
        _ <- claimed.traverse_(claim => restarted.background.read(_.requireCurrent(claim)))
        queued <- restarted.background.unit(_.claim(Lease, Later)); _ = assertEquals(queued, None)
        held <- restarted.items.allCurrent()
        _ = documents.zip(operations).foreach { case ((id, generated), operation) =>
          val head = claimed.find(_.sourceId == id).getOrElse(fail(s"no head of $id"))
          val item = held.find(_.key == operation.key).getOrElse(fail(s"the store lost $id"))
          assertEquals(item.documentCanonical, operation.documentCanonical, id)
          assertEquals((head.version, head.chunks), (s"1/${every.id}", every.project(item).chunks), id)
          assertEquals(leavesOf(head.chunks), generated.stored, id)
        }
        // The sample holds what the case is about: documents whose leaves are written in another order than their stored text has.
        _ = assert(documents.count((_, generated) => generated.written != generated.stored) > documents.size / 3)
      } yield ()
    })
  }
}
class MemoryStorageContractTest extends StorageContract(MemoryStorageAdapter)
class PostgresStorageContractTest extends StorageContract(PostgresStorageAdapter)
class ClickHouseStorageContractTest extends StorageContract(ClickHouseStorageAdapter)
