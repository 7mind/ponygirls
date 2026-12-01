package haystack.storage

import cats.effect.IO
import cats.syntax.all.*
import haystack.domain.QualifiedId
import haystack.query.{Search, SearchInput, SearchSort}
import haystack.retrieval.{HaystackRetrieval, ProjectionPolicy}
import haystack.storage.ClickHouseStorageAdapter.{Observed, Store}
import haystack.storage.clickhouse.{ClickHouseItemRepository, ClickHouseStorage, HaystackKinds}
import java.util.concurrent.CountDownLatch
import ponygirls.auth.IndexingPolicy
import ponygirls.clickhouse.{Columns, Engines, Fault as WireFault, FaultProxy, Row, TestDatabase}
import ponygirls.retrieval.RetrievalMode
import ponygirls.storage.{StorageFailure, StorageFailureClass}
import scala.concurrent.duration.*

/** ClickHouse only: what Haystack's storage does on this store alone, which no port can arrange on the other two. A
  * second engine over the database is a second server process: nothing waits between them, and the later commit is
  * refused. The store can fail between the statements of one commit: the engine's proxy loses an answer or holds a
  * block back, and the fixture kills the server and starts it again on the same data. And a read of all items is
  * several statements, start-up several units. What the engine does at each fault has its own suite
  * (`shared/clickhouse-runtime`); these cases hold what follows for an item, its recorded write and its projection. */
final class ClickHouseItemsTest extends ContractSuite {
  import TestSupport.*
  private val Policy = ProjectionPolicy("clickhouse-items", true, Vector.empty, 4096)
  /** A storage over the store, started as a server starts it. */
  private def started(store: Store): IO[ClickHouseStorage] = {
    val storage = store.open(Policy, None, IndexingPolicy.defaults)
    storage.migrate(Activity) *> storage.initializeProjection.as(storage)
  }
  /** The items whose projection a lexical query for `word` finds. */
  private def found(storage: HaystackStorage, word: String): IO[List[String]] =
    new HaystackRetrieval(Policy, None, storage.index, storage.background, None, 4).search(word, RetrievalMode.Lexical, None, false, 0, 10).map(_.hits.map(_.id))
  private def chunks(db: TestDatabase): IO[Long] = IO.blocking(db.rows("SELECT count() AS chunks FROM retrieval_chunks").head.whole("chunks"))
  private def one[A](body: (Store, Observed) => IO[A]): A = run(ClickHouseStorageAdapter.processes(1).use { case (_, stores) => body(stores.head._1, stores.head._2) })
  private def two[A](body: ((Store, Observed), (Store, Observed)) => IO[A]): A = run(ClickHouseStorageAdapter.processes(2).use { case (_, stores) => body(stores(0), stores(1)) })
  private def reads(kind: String): ponygirls.clickhouse.WireRequest => Boolean = Observed.kinds(_).contains(kind)

  test("a read of all items is several statements, cut by weight: every item is read once and whole, one heavier than a statement's weight too, and search, complete and the value sets answer as the definition does over them") {
    one { (store, wire) =>
      val repository = new ClickHouseItemRepository(store.engine, None, None, 700)
      // The ninth weighs more than a kilobyte: more than a statement asks for, and read alone.
      val written = (1 to 9).toVector.map(i => op(f"p:item$i%02d", 0, doc(title = s"title $i", fields = s"""{"weight":"${"x" * (i * 70)}"}""", extra = s""","tags":["tag$i","shared"]""")))
      val byTitle = SearchInput("type:fact", limit = 4, sort = SearchSort("title", "desc"))
      for {
        _ <- written.traverse_(repository.commit(_, Alice, Now))
        before <- IO(wire.counts(0))
        all <- repository.allCurrent()
        statements <- IO(wire.counts(0) - before)
        _ = assertEquals(all.map(item => item.key.qualified -> item.documentCanonical), written.map(operation => operation.key.qualified -> operation.documentCanonical))
        // The unit's opening read and, for each page, a statement for the weights and one for the items: no two of
        // these items weigh 700 bytes together, and the last five weigh more each.
        _ = assertEquals(statements, 1 + 2 * written.size, "nine items of 520 to 1 080 bytes at 700 a page")
        first <- repository.search(byTitle)
        second <- repository.search(byTitle.copy(cursor = first.cursor))
        _ = assertEquals((first, second), (Search.search(all, byTitle), Search.search(all, byTitle.copy(cursor = first.cursor))))
        _ = assertEquals((first.items.map(_.item), second.items.map(_.item)), (Vector("item09", "item08", "item07", "item06"), Vector("item05", "item04", "item03", "item02")))
        completed <- repository.complete("tag:tag")
        observed <- repository.observedValues("tags")
        _ = assertEquals((completed, observed), (Search.complete(all, "tag:tag"), ("shared" +: (1 to 9).map("tag" + _)).toVector))
      } yield ()
    }
  }

  test("an item's row without its weight, and a weight without its item's row, are a broken store: a read of all items answers unavailable and passes over no item, in the middle or after the last weight") {
    one { (store, _) =>
      val repository = new ClickHouseItemRepository(store.engine, None, None, ClickHouseItemRepository.PageBytes)
      def held: IO[Vector[String]] = repository.allCurrent().map(_.map(_.key.qualified))
      /** A row of the items' kind under `key` that no commit wrote: the body of another item's row. */
      def stray(key: String): IO[Unit] = store.engine.write(view => view.put(view.get(HaystackKinds.Item, "p:b").get.copy(key = key)))
      def removed(kind: String, key: String): IO[Unit] = store.engine.write(_.delete(kind, key))
      for {
        _ <- Vector("p:b", "p:d").traverse_(key => repository.commit(op(key, 0, doc()), Alice, Now))
        whole <- held
        _ <- stray("p:c")
        _ <- expectFault(held, "unavailable")
        _ <- expectFault(repository.search(SearchInput("type:fact")), "unavailable")
        _ <- removed(HaystackKinds.Item, "p:c") *> stray("p:z")
        _ <- expectFault(held, "unavailable")
        _ <- removed(HaystackKinds.Item, "p:z") *> store.engine.write(_.put(Row(HaystackKinds.Weight, "p:c", "", Columns("", "", 300L, 0L, 0L, Vector.empty, Vector.empty))))
        _ <- expectFault(held, "unavailable")
        _ <- removed(HaystackKinds.Weight, "p:c")
        again <- held
        _ = assertEquals((whole, again), (Vector("p:b", "p:d"), Vector("p:b", "p:d")))
      } yield ()
    }
  }

  test("start-up projects every current item, a bounded number in a unit of work: items written before the store projected are found afterwards, and a second start-up writes nothing") {
    one { (store, wire) =>
      val count = ClickHouseItemRepository.ProjectionItems * 2 + 3
      for {
        (items, _) <- store.unbound(None)
        _ <- (1 to count).toVector.traverse_(i => items.commit(op(f"p:item$i%03d", 0, doc(title = s"word$i")), Alice, Now))
        storage = store.open(Policy, None, IndexingPolicy.defaults)
        _ <- storage.migrate(Activity)
        before <- IO(wire.counts)
        _ <- storage.initializeProjection
        after <- IO(wire.counts)
        // Three units, which project 32, 32 and 3 items.
        _ = assertEquals((after(1) - before(1), after(2) - before(2)), (3, 3))
        hits <- Vector(1, ClickHouseItemRepository.ProjectionItems, ClickHouseItemRepository.ProjectionItems + 1, count).traverse(i => found(storage, s"word$i"))
        _ = assertEquals(hits, Vector("p:item001", "p:item032", "p:item033", f"p:item$count%03d").map(List(_)))
        _ <- storage.initializeProjection
        again <- IO(wire.counts)
        _ = assertEquals(again(2) - after(2), 0)
      } yield ()
    }
  }

  test("start-up and a read of all items ask the server for bounded ranges of keys only: no statement names a table of all items, so none makes the server read what follows the rows it returns") {
    one { (store, wire) =>
      val count = ClickHouseItemRepository.ProjectionItems + 8
      val listed = Set(HaystackKinds.Item, HaystackKinds.Weight)
      /** How the statements sent by `work` read the items' rows and their weights: each read with its kind, in the
        * order in which the statements were sent. */
      def reading[A](work: IO[A]): IO[Vector[(String, Observed.Read)]] =
        IO(wire.readsOf(listed).size).flatMap(before => work *> IO(wire.readsOf(listed).drop(before)))
      /** A page: the weights of the next items, then exactly the items that fit, each a range of keys with a limit. */
      def page(weights: Long, items: Long): Vector[(String, Observed.Read)] =
        Vector(HaystackKinds.Weight -> Observed.Read.Range(weights), HaystackKinds.Item -> Observed.Read.Range(items))
      // A statement of a read of all items asks for 8 192 weights and one more (`WeightRow.PerRead`).
      val weightsOfAll = 8193L
      for {
        (items, _) <- store.unbound(None)
        _ <- (1 to count).toVector.traverse_(i => items.commit(op(f"p:item$i%03d", 0, doc(title = s"word$i")), Alice, Now))
        storage = store.open(Policy, None, IndexingPolicy.defaults)
        _ <- storage.migrate(Activity)
        startup <- reading(storage.initializeProjection)
        whole <- reading(storage.items.allCurrent())
        searched <- reading(storage.items.search(SearchInput("type:fact")))
        // Two units of start-up: the weights of 32 items and one more, the 32 items; then the weights after them,
        // of which 8 are left, and those 8 items with one more asked for, since no weight says that none follows.
        _ = assertEquals(startup, page(ClickHouseItemRepository.ProjectionItems + 1, ClickHouseItemRepository.ProjectionItems) ++
          page(ClickHouseItemRepository.ProjectionItems + 1, count - ClickHouseItemRepository.ProjectionItems + 1), "start-up")
        // One page holds these items: their weights, then the items and one more.
        _ = assertEquals(whole, page(weightsOfAll, count + 1), "a read of all items")
        _ = assertEquals(searched, page(weightsOfAll, count + 1), "a search")
      } yield ()
    }
  }

  test("an unknown value set is refused before the store is read: no statement is sent") {
    one { (store, wire) =>
      val repository = new ClickHouseItemRepository(store.engine, None, None, ClickHouseItemRepository.PageBytes)
      for {
        _ <- repository.commit(op("p:valued", 0, doc()), Alice, Now)
        known <- repository.observedValues("type")
        before <- IO(wire.counts)
        _ <- expectFault(repository.observedValues("owner"), "not-found")
        after <- IO(wire.counts)
        _ = assertEquals((known, after), (Vector("fact"), before))
      } yield ()
    }
  }

  test("a store laid out by a version this binary does not know is refused as a configuration fault, and nothing is written to it") {
    one { (store, wire) =>
      for {
        _ <- store.engine.write(_.put(Row(HaystackKinds.Store, HaystackKinds.LayoutKey, (HaystackKinds.LayoutVersion + 1).toString, Columns.empty)))
        before <- IO(wire.counts(2))
        _ <- expectFault(store.open(Policy, None, IndexingPolicy.defaults).migrate(Activity), "config")
        bound <- store.engine.read(_.get(HaystackKinds.Store, HaystackKinds.ActivityKey))
        after <- IO(wire.counts(2))
        _ = assertEquals((bound, after - before), (None, 0))
      } yield ()
    }
  }

  test("a store of layout 1, whose items have no weight rows, is refused at migrate as a configuration fault, and nothing is written to it: its reads of many items would each answer unavailable") {
    one { (store, wire) =>
      val repository = new ClickHouseItemRepository(store.engine, None, None, ClickHouseItemRepository.PageBytes)
      for {
        // As the storage wrote a store before an item's row had its weight beside it: the layout's number 1, and an
        // item's row alone.
        _ <- repository.commit(op("p:early", 0, doc()), Alice, Now)
        _ <- store.engine.write { view =>
          view.put(Row(HaystackKinds.Store, HaystackKinds.LayoutKey, "1", Columns.empty))
          view.delete(HaystackKinds.Weight, "p:early")
        }
        _ <- expectFault(repository.allCurrent(), "unavailable")
        before <- IO(wire.counts(2))
        _ <- expectFault(store.open(Policy, None, IndexingPolicy.defaults).migrate(Activity), "config")
        bound <- store.engine.read(_.get(HaystackKinds.Store, HaystackKinds.ActivityKey))
        after <- IO(wire.counts(2))
        _ = assertEquals((bound, after - before), (None, 0))
      } yield ()
    }
  }

  test("of two processes that migrate an empty store at once, one takes effect and the other fails conflict-with-writer; made again it finds the work done and writes nothing") {
    two { case ((first, _), (second, wire)) =>
      for {
        // The second process's unit has read the head and waits at its first read while the first one commits.
        (arrived, release) <- IO(wire.hold(reads(HaystackKinds.Store)))
        late <- second.open(Policy, None, IndexingPolicy.defaults).migrate(Activity).attempt.start
        _ <- IO.blocking(Engines.await(arrived))
        _ <- first.open(Policy, None, IndexingPolicy.defaults).migrate(Activity)
        _ <- IO(release.countDown())
        refused <- late.joinWithNever
        _ = assertEquals(refused.left.map(StorageFailure.classOf), Left(Some(StorageFailureClass.ConflictWithWriter)))
        before <- IO(wire.counts(2))
        _ <- second.open(Policy, None, IndexingPolicy.defaults).migrate(Activity)
        _ <- expectFault(second.open(Policy, None, IndexingPolicy.defaults).migrate("other-namespace"), "config")
        after <- IO(wire.counts(2))
        _ = assertEquals(after - before, 0)
      } yield ()
    }
  }

  test("of two processes that commit to one item from the same state, one writes and the other fails conflict-with-writer: nothing of its commit exists, neither a revision, a recorded write nor a projection; sent again it is decided against what the first one left") {
    two { case ((first, _), (second, wire)) =>
      val key = QualifiedId.decodeKey("p:raced")
      val (winning, losing) = (op("p:raced", 0, doc(title = "alpha")), op("p:raced", 0, doc(title = "beta")))
      for {
        ours <- started(first)
        theirs <- started(second)
        (arrived, release) <- IO(wire.hold(reads(HaystackKinds.Write)))
        late <- theirs.items.commit(losing, Bot, Now).attempt.start
        _ <- IO.blocking(Engines.await(arrived))
        won <- ours.items.commit(winning, Alice, Now)
        _ <- IO(release.countDown())
        refused <- late.joinWithNever
        _ = assertEquals((won.revision, refused.left.map(StorageFailure.classOf)), (1L, Left(Some(StorageFailureClass.ConflictWithWriter))))
        current <- theirs.items.current(key)
        history <- theirs.items.history(key)
        recorded <- second.recordedWrites
        hits <- (found(theirs, "alpha"), found(theirs, "beta")).tupled
        _ = assertEquals((current.map(item => item.revision -> item.document.title), history.map(meta => meta.revision -> meta.modifiedBy), recorded, hits),
          (Some(1L -> "alpha"), Vector(1L -> "alice"), 1L, (List("p:raced"), Nil)))
        _ <- expectFault(theirs.items.commit(losing, Bot, Now), "conflict", Some(1L))
        recorded <- first.recordedWrites
        _ = assertEquals(recorded, 2L)
      } yield ()
    }
  }

  // Real time: the unit's duration of the one engine whose commit goes into doubt, given short through that engine's
  // configuration. The storage starts on an engine with production's bounds, and its table keeps production's bound.
  test("an item commit whose block landed while its answer was lost, the server away beyond the unit's deadline, is told outcome-unknown and not that nothing was written; the same request sent again answers the recorded outcome") {
    run(ClickHouseStorageAdapter.proxiedBeside(Engines.Units.copy(duration = 2.seconds)).use { case (db, proxy, steady, hurried) =>
      val key = QualifiedId.decodeKey("p:unknown")
      val operation = op("p:unknown", 0, doc(title = "gamma"))
      val killed = new CountDownLatch(1)
      for {
        _ <- started(steady)
        // A second process on the started store: its units alone last two seconds at the most.
        storage = hurried.open(Policy, None, IndexingPolicy.defaults)
        _ <- IO(proxy.arm(FaultProxy.commit, WireFault.DropAnswer(() => { db.server.kill(); killed.countDown() })))
        pending <- storage.items.commit(operation, Alice, Now).attempt.start
        _ <- IO.blocking(Engines.await(killed))
        unknown <- pending.joinWithNever
        _ = assertEquals(unknown.left.map(StorageFailure.classOf), Left(Some(StorageFailureClass.OutcomeUnknown)))
        _ <- IO.blocking(db.server.start())
        again <- storage.items.commit(operation, Alice, Now)
        current <- storage.items.current(key)
        recorded <- hurried.recordedWrites
        hits <- found(storage, "gamma")
        _ = assertEquals(((again.revision, again.replayed), current.map(_.revision), recorded, hits, proxy.unused), ((1L, true), Some(1L), 1L, List("p:unknown"), 0))
      } yield ()
    })
  }

  test("the server is killed after an item's chunks were staged and before its block reaches it: nothing of the commit exists, neither the revision, the recorded write nor a projection that names the staged chunks; the same request sent again writes all of it") {
    run(ClickHouseStorageAdapter.proxied(Engines.Units).use { case (db, proxy, store) =>
      val key = QualifiedId.decodeKey("p:staged")
      val operation = op("p:staged", 0, doc(title = "delta"))
      val (parked, gate) = (new CountDownLatch(1), new CountDownLatch(1))
      for {
        storage <- started(store)
        before <- chunks(db)
        _ <- IO(proxy.arm(FaultProxy.commit, WireFault.Pause(parked, gate)))
        pending <- storage.items.commit(operation, Alice, Now).attempt.start
        // The block waits in the proxy: the chunks' INSERT was acknowledged before it was sent.
        _ <- IO.blocking { Engines.await(parked); db.server.kill(); gate.countDown(); db.server.start() }
        failed <- pending.joinWithNever
        _ = assertEquals(failed.left.map(Engines.storeCode), Left(Some("store-unavailable")))
        staged <- chunks(db)
        current <- storage.items.current(key)
        recorded <- store.recordedWrites
        hits <- found(storage, "delta")
        // The title and the description of the item are in the table, under a stage that no row names.
        _ = assertEquals((staged - before, current, recorded, hits), (2L, None, 0L, Nil))
        again <- storage.items.commit(operation, Alice, Now)
        current <- storage.items.current(key)
        hits <- found(storage, "delta")
        _ = assertEquals(((again.revision, again.replayed), current.map(_.revision), hits, proxy.unused), ((1L, false), Some(1L), List("p:staged"), 0))
      } yield ()
    })
  }

  test("the server is killed after an item's block landed and before its answer: once the server is back the commit is answered as done, and the revision, its recorded write and its projection all exist") {
    run(ClickHouseStorageAdapter.proxied(Engines.Units).use { case (db, proxy, store) =>
      val key = QualifiedId.decodeKey("p:landed")
      val operation = op("p:landed", 0, doc(title = "epsilon"))
      val killed = new CountDownLatch(1)
      for {
        storage <- started(store)
        _ <- IO(proxy.arm(FaultProxy.commit, WireFault.DropAnswer(() => { db.server.kill(); killed.countDown() })))
        pending <- storage.items.commit(operation, Alice, Now).attempt.start
        _ <- IO.blocking { Engines.await(killed); db.server.start() }
        done <- pending.joinWithNever
        _ = assertEquals(done.map(success => success.revision -> success.replayed), Right(1L -> false))
        current <- storage.items.current(key)
        history <- storage.items.history(key)
        hits <- found(storage, "epsilon")
        replay <- storage.items.commit(operation, Alice, Now)
        recorded <- store.recordedWrites
        _ = assertEquals((current.map(_.revision), history.map(_.revision), hits, replay.replayed, recorded, proxy.unused), (Some(1L), Vector(1L), List("p:landed"), true, 1L, 0))
      } yield ()
    })
  }
}
