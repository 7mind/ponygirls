package haystack.storage

import cats.effect.{Deferred, IO}
import cats.syntax.all.*
import haystack.domain.*
import haystack.query.SearchInput
import haystack.retrieval.{HaystackRetrieval, ProjectionPolicy}
import ponygirls.auth.{IndexingChoice, IndexingPolicy, IndexingService}
import ponygirls.retrieval.*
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
  private def check(name: String)(body: (StoreUnderTest, HaystackStorage, HaystackRetrieval) => IO[Unit]): Unit = test(name + " [" + adapter.label + "]") {
    run(adapter.store.use { store =>
      val storage = store.open(policy, profile, IndexingPolicy.defaults)
      storage.migrate(Activity) *> storage.initializeProjection *> body(store, storage, new HaystackRetrieval(policy, profile, storage.index, storage.background, None, 16))
    })
  }
  /** The sources of project `p` found by the words, each with the version of its hit. */
  private def found(retrieval: HaystackRetrieval, text: String, includeArchived: Boolean = false): IO[List[(String, String)]] =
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
    other = new HaystackRetrieval(widened, None, restarted.index, restarted.background, None, 16)
    rebuilt <- other.search("beta", RetrievalMode.Lexical, Some("p"), false, 0, 20)
    _ = assertEquals(rebuilt.hits.map(hit => hit.id -> hit.version), List("p:a" -> s"2/${widened.id}"))
    narrowed <- found(other, "alpha"); _ = assertEquals(narrowed, Nil)
    seen <- found(retrieval, "beta"); _ = assertEquals(seen, List("p:a" -> s"2/${widened.id}"))
    _ <- restarted.initializeProjection
    same <- other.search("beta", RetrievalMode.Lexical, Some("p"), false, 0, 20); _ = assertEquals(same, rebuilt)
    after <- authoritative(restarted.items); _ = assertEquals(after, before)
  } yield () }
}
class MemoryStorageContractTest extends StorageContract(MemoryStorageAdapter)
class PostgresStorageContractTest extends StorageContract(PostgresStorageAdapter)
class ClickHouseStorageContractTest extends StorageContract(ClickHouseStorageAdapter)
