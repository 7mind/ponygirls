package haystack.storage

import cats.effect.IO
import cats.effect.unsafe.implicits.global
import cats.syntax.all.*
import haystack.application.TestQueries
import haystack.domain.{Fault, ItemMetadata, QualifiedId}
import haystack.query.{Search, SearchInput, SearchSort}
import haystack.retrieval.{HaystackRetrieval, ProjectionPolicy}
import haystack.storage.ClickHouseStorageAdapter.{Observed, Store}
import haystack.storage.clickhouse.{ClickHouseItemRepository, ClickHouseProjection, ClickHouseStorage, HaystackKinds, StoreCollection}
import java.util.concurrent.CountDownLatch
import ponygirls.auth.IndexingPolicy
import ponygirls.clickhouse.{ClickHouseEngine, Columns, EngineConfig, Engines, Fault as WireFault, FaultProxy, Row, StagedRow, StagedValue, TestDatabase}
import ponygirls.retrieval.{EmbeddingSpace, RetrievalMode, RetrievalProfile}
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
    TestQueries(new HaystackRetrieval(Policy, None, storage.index, storage.background, None, 4)).search(word, RetrievalMode.Lexical, None, false, 0, 10).map(_.hits.map(_.id))
  private val ChunkTable = "retrieval_chunks_v3"
  private def chunks(db: TestDatabase): IO[Long] = IO.blocking(db.rows(s"SELECT count() AS chunks FROM $ChunkTable").head.whole("chunks"))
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

  // The slot and stage floors use the server's clock. An early pass does not remove a recent delete or stage.
  test("collection removes superseded versions and a purged projection after their horizons without changing reads") {
    val horizon = 5.seconds
    run(ClickHouseStorageAdapter.collecting(2.seconds, horizon).use { case (db, store) =>
      val collect = new StoreCollection(store.engine, Activity)
      val words = Vector("word1", "changed1", "changed2", "word3", "word4", "word6", "absent")
      val oldSpace = EmbeddingSpace("historical", "v1", 3, true, "", "", "cosine")
      val oldVectors = ClickHouseStorage.index(Some(RetrievalProfile(oldSpace, Policy.id)), IndexingPolicy.defaults).tables.find(_.name == "retrieval_vectors_3").get
      def vectorRows: IO[Long] = IO.blocking(db.rows("SELECT count() AS n FROM retrieval_vectors_3").head.whole("n"))
      def itemVersions: IO[Long] = IO.blocking(db.rows(s"SELECT count() AS n FROM control WHERE kind = '${HaystackKinds.Item}'").head.whole("n"))
      def purgedChunk: IO[Long] = IO.blocking(db.rows("SELECT count() AS n FROM retrieval_chunks_v3 WHERE position(body, 'word4') > 0").head.whole("n"))
      for {
        storage <- started(store)
        _ <- (1 to 6).toVector.traverse_(i => storage.items.commit(op(s"p:item$i", 0, doc(title = s"word$i")), Alice, Now))
        _ <- storage.items.commit(op("p:item1", 1, doc(title = "changed1")), Alice, Now)
        _ <- storage.items.commit(op("p:item2", 1, doc(title = "changed2")), Alice, Now)
        _ <- storage.index.unit(_.purge("p:item4"))
        _ <- store.engine.createTables(List(oldVectors))
        _ <- store.engine.staging { staging =>
          staging.open(oldVectors, "historical", "unnamed").insert(List(StagedRow(0, List(StagedValue.Vector(Vector(1.0f, 0.0f, 0.0f))))))
        }
        deleted <- store.engine.read(_.head)
        early <- collect.once
        _ = assert(early.floorAfter < deleted, early.line)
        _ <- purgedChunk.map(n => assert(n > 0L))
        earlyVectors <- vectorRows
        _ = assertEquals(earlyVectors, 1L)
        before <- words.traverse(found(storage, _))
        written <- store.recordedWrites
        held <- (chunks(db), itemVersions).tupled
        _ <- IO.sleep(horizon * 2 + 500.millis)
        done <- collect.once
        after <- words.traverse(found(storage, _))
        again <- store.recordedWrites
        left <- (chunks(db), itemVersions, purgedChunk, vectorRows).tupled
        _ <- storage.items.commit(op("p:item3", 1, doc(title = "changed3")), Alice, Now)
        _ <- storage.items.commit(op("p:item7", 0, doc(title = "word7")), Alice, Now)
        later <- Vector("changed3", "word7", "word3").traverse(found(storage, _))
      } yield {
        assertEquals(before, Vector(Nil, List("p:item1"), List("p:item2"), List("p:item3"), Nil, List("p:item6"), Nil))
        assertEquals((after, again), (before, written))
        assertEquals((done.ended, done.unfinished, done.floorAfter >= deleted), (Nil, Nil, true))
        assertEquals((held._2, left._2, left._3, left._4), (8L, 6L, 0L, 0L))
        assertEquals(done.staged.getOrElse(oldVectors.name, 0L), 1L)
        assertEquals(done.superseded.getOrElse(HaystackKinds.Item, 0L), 2L)
        assert(held._1 > left._1, done.line)
        assertEquals(held._1 - left._1, done.staged.getOrElse(ChunkTable, 0L), done.line)
        assertEquals(later, Vector(List("p:item3"), List("p:item7"), Nil))
      }
    })
  }

  test("a collection pass can take the slot of a writer in another process; that writer is told it lost and nothing of it exists") {
    run(ClickHouseStorageAdapter.processes(1).use { case (db, stores) =>
      val store = stores.head._1
      ClickHouseEngine.resource(EngineConfig.production(db.endpoint)).use { writer =>
        val (opened, release) = (new CountDownLatch(1), new CountDownLatch(1))
        val kind = "test.collection.writer"
        started(store) *> writer.write { view =>
          view.put(Row(kind, "a", "not committed", Columns.empty))
          opened.countDown()
          Engines.await(release)
        }.attempt.background.use { answer =>
          for {
            _ <- IO.blocking(Engines.await(opened))
            pass <- new StoreCollection(store.engine, Activity).once.guarantee(IO(release.countDown()))
            written <- answer.flatMap(_.embedNever)
            row <- store.engine.read(_.get(kind, "a"))
          } yield {
            assertEquals(pass.floorConflicts, 0)
            assert(pass.stageFloor > 0)
            assertEquals(written.left.toOption.flatMap(StorageFailure.classOf), Some(StorageFailureClass.ConflictWithWriter))
            assertEquals(row, None)
          }
        }
      }
    })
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

  test("a store of layout 2 with an empty index is taken to the current layout by migrate, which lays the index out in the same unit; made again it writes nothing") {
    one { (store, wire) =>
      val storage = store.open(Policy, None, IndexingPolicy.defaults)
      val index = base64(HaystackStorage.IndexNamespace)
      for {
        _ <- storage.migrate(Activity)
        // The earlier service layout, but no index rows to convert or refuse.
        _ <- store.engine.write { view =>
          view.put(Row(HaystackKinds.Store, HaystackKinds.LayoutKey, HaystackKinds.PreviousLayout.toString, Columns.empty))
          view.delete(LayoutRows, index)
          view.delete(RuleRows, index)
        }
        before <- IO(wire.counts(2))
        _ <- storage.migrate(Activity)
        raised <- store.engine.read(view => (view.get(HaystackKinds.Store, HaystackKinds.LayoutKey).map(_.body),
          view.get(LayoutRows, index).map(_.body), view.get(RuleRows, index).map(row => row.body -> row.columns.n1)))
        once <- IO(wire.counts(2))
        _ <- storage.migrate(Activity)
        again <- IO(wire.counts(2))
        _ = assertEquals((raised, once - before, again - once), ((Some(HaystackKinds.LayoutVersion.toString), Some("3"),
          Some(ponygirls.retrieval.lexical.LexicalRule.id.specSha256 -> 3L)), 1, 0))
      } yield ()
    }
  }

  test("an earlier index layout is refused by migrate and projection startup without writing the service upgrade or any index rows") {
    one { (store, wire) =>
      val storage = store.open(Policy, None, IndexingPolicy.defaults)
      val index = base64(HaystackStorage.IndexNamespace)
      val earlier = Row(LayoutRows, index, "2", Columns.empty)
      val refusal = Fault("config", "incompatible retrieval layout: rebuild the retrieval namespace from authoritative projections")
      for {
        _ <- storage.migrate(Activity)
        _ <- store.engine.write { view =>
          view.put(Row(HaystackKinds.Store, HaystackKinds.LayoutKey, HaystackKinds.PreviousLayout.toString, Columns.empty))
          view.put(earlier)
          view.delete(RuleRows, index)
        }
        before <- IO(wire.counts(2))
        migrated <- storage.migrate(Activity).attempt
        _ = assertEquals(migrated, Left(refusal))
        held <- store.engine.read(view => (view.get(HaystackKinds.Store, HaystackKinds.LayoutKey).map(_.body),
          view.get(LayoutRows, index), view.get(RuleRows, index)))
        _ = assertEquals(held, (Some(HaystackKinds.PreviousLayout.toString), Some(earlier), None))
        _ = assertEquals(wire.counts(2), before)
        // A current service layout is not evidence that the lexical layout is current.
        _ <- store.engine.write(_.put(Row(HaystackKinds.Store, HaystackKinds.LayoutKey, HaystackKinds.LayoutVersion.toString, Columns.empty)))
        before <- IO(wire.counts(2))
        opened <- storage.openIndex(_ => ()).attempt
        _ = assertEquals(opened.left.toOption, Some(refusal))
        _ = assertEquals(wire.counts(2), before)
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

  // What follows holds a start's projection page by page (`ClickHouseItemRepository.initializeProjection`). The
  // contract cases of start-up are `StorageContract`'s, on three stores; these hold what only this store has to
  // keep: what a start sends for the items the index already holds, what it writes, and what a start that did not
  // end leaves to the next one.

  /** Item `i` of a store whose keys are in the order of their sources' keys in the index too, which orders ids by
    * their base64url form: two digits and one, apart, so that no digit is the third byte of a group of three. With
    * such keys the sources of a page lie together in the index, and one range of keys reads them. */
  private def ordered(i: Int): String = f"p:i${i / 10}%02d-${i % 10}"
  private def base64(text: String): String = java.util.Base64.getUrlEncoder.withoutPadding.encodeToString(text.getBytes(java.nio.charset.StandardCharsets.UTF_8))
  private val SourceRows = "retrieval.source"
  private val PublicationRows = "retrieval.publication"
  private val JobRows = "retrieval.job"
  private val LayoutRows = "retrieval.layout"
  private val RuleRows = "retrieval.lex-rule"
  /** The key of the index's rows of an item. */
  private def sourceKey(item: String): String = base64(HaystackStorage.IndexNamespace) + "/" + base64(item)
  /** `count` items that no index holds, as a server without an index wrote them: item `i` has `word<i>` in its title. */
  private def unprojected(store: Store, count: Int): IO[ItemRepository] = for {
    (items, _) <- store.unbound(None)
    _ <- (1 to count).toVector.traverse_(i => items.commit(op(ordered(i), 0, doc(title = s"word$i")), Alice, Now))
  } yield items
  /** The heads the index holds, read below the ports: for each source its version and the id of its head, which
    * every new head changes. */
  private def heads(db: TestDatabase): IO[Map[String, (String, String)]] = IO.blocking {
    db.rows(s"SELECT key, argMax(body, seq) AS head, argMax(deleted, seq) AS gone FROM control WHERE kind = '$SourceRows' GROUP BY key").filter(_.whole("gone") == 0L).map { row =>
      val head = io.circe.parser.parse(row.text("head")).fold(throw _, _.hcursor)
      new String(java.util.Base64.getUrlDecoder.decode(row.text("key").split('/')(1)), java.nio.charset.StandardCharsets.UTF_8) ->
        (head.get[String]("version").fold(throw _, identity), head.get[String]("generation").fold(throw _, identity))
    }.toMap
  }
  /** The slot of the newest unit of the store's log. */
  private def slot(db: TestDatabase): IO[Long] = IO.blocking(db.rows("SELECT ifNull(max(seq), 0) AS head FROM control WHERE kind = 'commit'").head.whole("head"))
  /** The rows the units after slot `since` wrote, each by its kind and key. */
  private def written(db: TestDatabase, since: Long): IO[Vector[(String, String)]] =
    IO.blocking(db.rows(s"SELECT kind, key FROM control WHERE seq > $since AND kind != 'commit' ORDER BY kind, key").map(row => row.text("kind") -> row.text("key")))
  private def version(revision: Int): String = s"$revision/${Policy.id}"
  /** What a page of start-up reads of the index when every one of its `items` lies together there: the sources' rows
    * by one range of keys and, of those that have a row, the publications by another, after checking the rule. */
  private def asked(items: Int): Vector[String] = Vector(Observed.key(RuleRows), Observed.range(SourceRows, items), Observed.range(PublicationRows, items))
  /** The unit of a page of at most `rows` items that finds `items` of them with `weights` weights listed: its
    * opening read, the weights, the items (one more is asked for where no weight says that none follows). */
  private def read(rows: Int, weights: Int, items: Int): Vector[String] =
    Vector(Observed.Opening, Observed.range(HaystackKinds.Weight, rows + 1), Observed.range(HaystackKinds.Item, if (weights > items) items else items + 1))
  /** The unit of a start's first page: after its opening read it reads the store's layout row by its key, which
    * says whether an import of the store has not ended ([[StoreImport]]), and then its page. No other unit of a start
    * reads that row. */
  private def first(page: Vector[String]): Vector[String] = page.head +: Observed.key(HaystackKinds.Store) +: page.tail

  test("a start on a store whose items the index holds as they are projected sends one statement for the start, six for a page and none for an item, and writes nothing: the first page's unit reads the store's layout row, by which a store in the middle of an import is refused; a page is 32 items, then twice as many as the page before, each read by ranges of keys with a limit; no unit commits and nothing is staged") {
    run(ClickHouseStorageAdapter.processes(1).use { case (db, stores) =>
      val (store, wire) = stores.head
      // Pages of 32 and of 64 items, and the 4 that are left for a page of up to 128.
      val count = 100
      for {
        _ <- unprojected(store, count)
        _ = assertEquals((1 to count).map(ordered).sortBy(base64), (1 to count).map(ordered), "the items' keys are in the order of their sources'")
        storage <- started(store)
        held <- heads(db)
        before <- IO((wire.counts, wire.sent.size, wire.readsOf(Set(SourceRows, PublicationRows, JobRows)).size))
        at <- slot(db)
        _ <- storage.initializeProjection
        sent <- IO(wire.sent.drop(before._2))
        counts <- IO(wire.counts.zip(before._1).map(_ - _))
        after <- (heads(db), slot(db), written(db, at)).tupled
        // The tables of the engine and of a lexical index, each made where it is not there, and the engine's read of
        // what collection recorded in the store, by which it would refuse one it cannot keep; then the three pages.
        _ = assertEquals(sent, Vector.fill(4)(Observed.Created) ++ Vector("SELECT groupArray(n1) AS floors, groupArray(n2) ") ++ first(read(32, 33, 32)) ++ asked(32) ++ read(64, 65, 64) ++ asked(64) ++
          read(128, 4, 4) ++ asked(4))
        _ = assertEquals(sent.size, 4 + 1 + 1 + 6 * 3, "the engine's read of the recorded floor, one statement for the start and six for each of three pages")
        _ = assertEquals(counts, Vector(4 + 1 + 1 + 6 * 3, 3, 0, 3), "statements, units opened, blocks, units that ended without one")
        _ = assertEquals(wire.readsOf(Set(SourceRows, PublicationRows, JobRows)).drop(before._3).map(_._2), Vector(32L, 32L, 64L, 64L, 4L, 4L).map(Observed.Read.Range(_)))
        _ = assertEquals(after, (held, at, Vector.empty))
        _ = assertEquals(held.view.mapValues(_._1).toMap, (1 to count).map(i => ordered(i) -> version(1)).toMap)
      } yield ()
    })
  }

  test("a start reads the index by ranges of keys with a limit whether its items lie together there or not, never by a key and never by a statement over all rows of a kind: for a page whose sources other sources lie between, a range more for each such place at the most") {
    one { (store, wire) =>
      val count = ClickHouseItemRepository.ProjectionItems + 8
      val index = Set(SourceRows, PublicationRows, JobRows)
      def reading[A](work: IO[A]): IO[Vector[(String, Observed.Read)]] = IO(wire.readsOf(index).size).flatMap(before => work *> IO(wire.readsOf(index).drop(before)))
      for {
        // Keys that the index holds in another order than the items': 004 to 009 before 001 to 003, and so on.
        (items, _) <- store.unbound(None)
        _ <- (1 to count).toVector.traverse_(i => items.commit(op(f"p:item$i%03d", 0, doc(title = s"word$i")), Alice, Now))
        _ = assertNotEquals((1 to count).map(i => f"p:item$i%03d").sortBy(base64), (1 to count).map(i => f"p:item$i%03d"))
        storage = store.open(Policy, None, IndexingPolicy.defaults)
        _ <- storage.migrate(Activity)
        first <- reading(storage.initializeProjection)
        again <- reading(storage.initializeProjection)
        hits <- Vector(1, ClickHouseItemRepository.ProjectionItems, count).traverse(i => found(storage, s"word$i"))
        _ = assertEquals(hits, Vector("p:item001", "p:item032", f"p:item$count%03d").map(List(_)))
        ranges = (first ++ again).collect { case (kind, Observed.Read.Range(limit)) => kind -> limit }
        _ = assertEquals((first ++ again).size, ranges.size, "every read of the index is a range of keys with a limit: " + (first ++ again))
        _ = assert(ranges.forall(_._2 <= ClickHouseItemRepository.ProjectionItems.toLong), ranges.toString)
        // The first start: for each of its two units the sources' rows, twice (what is left to do, and the projections'
        // own reads), and the jobs a lexical index supersedes. Nothing has a publication to ask for.
        _ = assertEquals(first.map(_._1).distinct.toSet, Set(SourceRows, JobRows))
        // The second start, a page of 32 items and one of 8. In the index the first page's sources are 29 that lie
        // together and, after six of the other page, three more; the second page's are six, and after two of the first
        // page two more. Each page costs one range more than a page that lies together.
        _ = assertEquals(again, Vector(SourceRows -> 32L, SourceRows -> 3L, PublicationRows -> 32L, SourceRows -> 8L, SourceRows -> 2L, PublicationRows -> 8L).map((kind, limit) => kind -> Observed.Read.Range(limit)))
      } yield ()
    }
  }

  test("a start on a store where some heads lack their projection writes exactly those: a source the index lost, an item with a revision that was never projected, a source that was removed; every other head and its row stay as they were") {
    run(ClickHouseStorageAdapter.processes(1).use { case (db, stores) =>
      val (store, wire) = stores.head
      val count = 70
      // One in the first page, three in the second, at its beginning, inside and at its end, and the last item.
      val (lost, revised, removed) = (Vector(3, 40), Vector(33, 64), Vector(70))
      val lacking = lost ++ revised ++ removed
      for {
        items <- unprojected(store, count)
        storage <- started(store)
        _ <- storage.index.unit { index => lost.foreach(i => index.purge(ordered(i))); removed.foreach(i => index.remove(ordered(i))) }
        _ <- revised.traverse_(i => items.commit(op(ordered(i), 1, doc(title = s"word$i revised")), Bot, Later))
        held <- heads(db)
        at <- slot(db)
        before <- IO((wire.counts, wire.sent.size))
        _ <- storage.initializeProjection
        sent <- IO(wire.sent.drop(before._2))
        counts <- IO(wire.counts.zip(before._1).map(_ - _))
        rows <- written(db, at)
        after <- heads(db)
        // A row of the source for each, and nothing else: a lexical index has no job to write, and no item's row is touched.
        _ = assertEquals(rows, lacking.map(i => SourceRows -> sourceKey(ordered(i))).sorted)
        _ = assertEquals(sent.count(_ == Observed.Staged), lacking.size, "the chunks of each are staged by one statement")
        // Three pages of 32, 32 and 6 items: each had something to project, so none is larger.
        _ = assertEquals((counts(1), counts(2)), (3, 3))
        _ = assertEquals(after.view.mapValues(_._1).toMap, (1 to count).map(i => ordered(i) -> version(if (revised.contains(i)) 2 else 1)).toMap)
        _ = assertEquals(after -- lacking.map(ordered), held -- lacking.map(ordered), "the other heads are the ones that were there")
        _ = assert(lacking.forall(i => !held.get(ordered(i)).contains(after(ordered(i)))))
        hits <- (lacking.map(i => s"word$i") :+ "revised").traverse(found(storage, _))
        _ = assertEquals(hits.map(_.toSet), lacking.map(i => Set(ordered(i))) :+ revised.map(ordered).toSet)
        settled <- slot(db)
        _ <- storage.initializeProjection
        _ <- (heads(db), slot(db)).tupled.map(assertEquals(_, (after, settled)))
      } yield ()
    })
  }

  test("a page that grew over items the index holds and then meets more to project than a unit takes is cut there, and the next page begins at the first item it left: every item is projected once, none is passed over at the cut") {
    run(ClickHouseStorageAdapter.processes(1).use { case (db, stores) =>
      val (store, wire) = stores.head
      val count = 96
      // The first page of 32 is held; the second, of 64, holds 17 items the index has and 47 it lost.
      val lost = (50 to count).toVector
      for {
        _ <- unprojected(store, count)
        storage <- started(store)
        _ <- storage.index.unit(index => lost.foreach(i => index.purge(ordered(i))))
        held <- heads(db)
        at <- slot(db)
        before <- IO((wire.counts, wire.readsOf(Set(HaystackKinds.Item, HaystackKinds.Weight)).size, wire.sent.size))
        _ <- storage.initializeProjection
        counts <- IO(wire.counts.zip(before._1).map(_ - _))
        pages <- IO(wire.readsOf(Set(HaystackKinds.Item, HaystackKinds.Weight)).drop(before._2).map(_._2))
        staged <- IO(wire.sent.drop(before._3).count(_ == Observed.Staged))
        rows <- written(db, at)
        after <- heads(db)
        // 32 items held; the 64 that follow read, of which the unit projects the first 32 it has to (50 to 81); then the
        // 15 that are left. Where the weights say that none follows, one item more is asked for.
        _ = assertEquals(after.view.mapValues(_._1).toMap, (1 to count).map(i => ordered(i) -> version(1)).toMap)
        _ = assertEquals(rows, lost.map(i => SourceRows -> sourceKey(ordered(i))).sorted)
        _ = assertEquals(after -- lost.map(ordered), held)
        _ = assertEquals(pages, Vector(33L, 32L, 65L, 65L, 33L, 16L).map(Observed.Read.Range(_)))
        _ = assertEquals((counts(1), counts(2), staged), (3, 2, lost.size))
      } yield ()
    })
  }

  test("a unit of start-up stages no more chunks than its bound, and an item with more chunks than that alone: the page is cut before the item that would pass it") {
    one { (store, wire) =>
      // Chunks of four bytes: an item's title of five letters is two chunks and its description one.
      val small = ProjectionPolicy("clickhouse-items-small-chunks", true, Vector.empty, 4)
      def repository(chunks: Long): ClickHouseItemRepository = new ClickHouseItemRepository(store.engine,
        Some(new ClickHouseProjection(small.copy(name = small.name + chunks), ClickHouseStorage.index(None, IndexingPolicy.defaults))), Some(IndexingPolicy.defaults), ClickHouseItemRepository.PageBytes, chunks)
      def blocks[A](work: IO[A]): IO[Int] = IO(wire.counts(2)).flatMap(before => work *> IO(wire.counts(2) - before))
      for {
        (items, _) <- store.unbound(None)
        _ <- (1 to 6).toVector.traverse_(i => items.commit(op(ordered(i), 0, doc(title = s"word$i")), Alice, Now))
        _ <- store.open(Policy, None, IndexingPolicy.defaults).migrate(Activity)
        // Seven chunks: two items of three, and the third would make nine. Two chunks: every item alone.
        pairs <- blocks(repository(7).initializeProjection())
        alone <- blocks(repository(2).initializeProjection())
        all <- blocks(repository(18).initializeProjection())
        _ = assertEquals((pairs, alone, all), (3, 6, 1))
      } yield ()
    }
  }

  test("a start whose process ends between two pages leaves the first page projected and nothing of the second: the next start finds the first as it is, projects the rest, and the store is as a start that was not interrupted leaves it") {
    run(ClickHouseStorageAdapter.processes(2).use { case (db, stores) =>
      val ((first, dying), (second, wire)) = (stores(0), stores(1))
      val count = 70
      for {
        _ <- unprojected(first, count)
        _ <- first.open(Policy, None, IndexingPolicy.defaults).migrate(Activity)
        at <- slot(db)
        // The first page's unit commits; the process is gone when the second opens.
        opened = new java.util.concurrent.atomic.AtomicInteger
        _ <- IO(dying.cut(request => Observed.name(request) == Observed.Opening && opened.incrementAndGet() == 2))
        ended <- first.open(Policy, None, IndexingPolicy.defaults).initializeProjection.attempt
        _ = assertEquals(ended.left.map(Engines.storeCode), Left(Some("store-unavailable")))
        left <- (heads(db), written(db, at)).tupled
        _ = assertEquals((left._1.keySet, left._2), ((1 to 32).map(ordered).toSet, (1 to 32).toVector.map(i => SourceRows -> sourceKey(ordered(i))).sorted))
        // Another process: the next start.
        storage = second.open(Policy, None, IndexingPolicy.defaults)
        before <- IO((wire.counts, wire.sent.size))
        _ <- storage.migrate(Activity) *> storage.initializeProjection
        counts <- IO(wire.counts.zip(before._1).map(_ - _))
        staged <- IO(wire.sent.drop(before._2).count(_ == Observed.Staged))
        after <- heads(db)
        // The page of 32 is held; then 32 and 6 items are projected, in two units.
        _ = assertEquals((counts(2), staged), (2, count - 32))
        _ = assertEquals(after.view.mapValues(_._1).toMap, (1 to count).map(i => ordered(i) -> version(1)).toMap)
        _ = assertEquals(after.view.filterKeys(left._1.keySet).toMap, left._1, "what the interrupted start projected is not projected again")
        hits <- Vector(1, 32, 33, 64, 65, count).traverse(i => found(storage, s"word$i"))
        _ = assertEquals(hits, Vector(1, 32, 33, 64, 65, count).map(i => List(ordered(i))))
        settled <- slot(db)
        _ <- storage.initializeProjection
        _ <- (heads(db), slot(db)).tupled.map(assertEquals(_, (after, settled)))
      } yield ()
    })
  }

  /** Revision `number` of item `i` as an import brings it: the text a commit would have kept, the item's creation by
    * `alice` and, of a revision after the first, `bot` as its author. */
  private def imported(i: Int, number: Long, current: Boolean, title: String): RevisionSnapshot =
    RevisionSnapshot(QualifiedId.decodeKey(ordered(i)), number, op(document = doc(title = title)).documentCanonical,
      ItemMetadata(Now, "alice", Now.plusSeconds(number), if (number == 1L) "alice" else "bot"), "token-" + number, current)

  test("the first start after an import, which leaves the index empty: while the import is unfinished a start is refused by its first unit, which has read the layout's row and no item; after its last unit a start whose process ends between two pages leaves the first page projected, and the next start, which the completed import's layout row does not refuse, reads that row once, finds the first page as it is and projects the rest; every imported item is projected once, under its current revision") {
    run(ClickHouseStorageAdapter.processes(3).use { case (db, stores) =>
      val ((importing, _), (first, dying), (second, wire)) = (stores(0), stores(1), stores(2))
      val count = 70
      // Every tenth item has two revisions: the import brings both, and a start projects the current one.
      val revised = (10 to count by 10).toVector
      val records = (1 to count).toVector.flatMap(i =>
        if (revised.contains(i)) Vector(imported(i, 1L, false, s"word$i"), imported(i, 2L, true, s"word$i revised")) else Vector(imported(i, 1L, true, s"word$i")))
      val target = importing.target(Policy, None, IndexingPolicy.defaults)
      val storage = second.open(Policy, None, IndexingPolicy.defaults)
      for {
        _ <- target.beginImport(Activity, ImportSource("store-of-the-case", "content-of-the-case"), "start")
        _ <- target.importRevisions(1L, records, "after the revisions")
        // A server in the middle of the import: `migrate` is refused, and the projection too, by its first unit: the
        // tables, then two statements, and nothing of an item.
        unfinished <- storage.migrate(Activity).attempt
        before <- IO(wire.sent.size)
        refused <- storage.initializeProjection.attempt
        _ = assertEquals((unfinished, refused), (Left(Fault("config", StoreImport.UnfinishedText)), Left(Fault("config", StoreImport.UnfinishedText))))
        _ = assertEquals(wire.sent.drop(before), Vector.fill(4)(Observed.Created) ++ Vector("SELECT groupArray(n1) AS floors, groupArray(n2) ") ++ Vector(Observed.Opening, Observed.key(HaystackKinds.Store)))
        _ <- target.completeImport(1L)
        // The import wrote nothing of the index: no source has a row, and nothing is staged.
        _ <- (heads(db), chunks(db)).tupled.map(assertEquals(_, (Map.empty[String, (String, String)], 0L)))
        at <- slot(db)
        // The first start: `migrate` finds the layout, the first page's unit commits, and the process is gone when
        // the second page's unit opens.
        opened = new java.util.concurrent.atomic.AtomicInteger
        _ <- IO(dying.cut(request => Observed.name(request) == Observed.Opening && opened.incrementAndGet() == 3))
        starting = first.open(Policy, None, IndexingPolicy.defaults)
        ended <- (starting.migrate(Activity) *> starting.initializeProjection).attempt
        _ = assertEquals(ended.left.map(Engines.storeCode), Left(Some("store-unavailable")))
        left <- (heads(db), written(db, at)).tupled
        // `migrate` binds the layout and the rule before the first page: the import leaves both absent.
        namespace = base64(HaystackStorage.IndexNamespace)
        _ = assertEquals((left._1.keySet, left._2), ((1 to 32).map(ordered).toSet,
          Vector(LayoutRows -> namespace, RuleRows -> namespace) ++ (1 to 32).toVector.map(i => SourceRows -> sourceKey(ordered(i))).sorted))
        // Another process: the next start.
        _ <- storage.migrate(Activity)
        counted <- IO((wire.counts, wire.sent.size))
        _ <- storage.initializeProjection
        sent <- IO(wire.sent.drop(counted._2))
        counts <- IO(wire.counts.zip(counted._1).map(_ - _))
        after <- heads(db)
        // The layout's row of the completed import is read by the first page's unit, once, and refuses nothing.
        _ = assertEquals((sent.take(7), sent.count(_ == Observed.key(HaystackKinds.Store))), (Vector.fill(4)(Observed.Created) ++ Vector("SELECT groupArray(n1) AS floors, groupArray(n2) ") ++ Vector(Observed.Opening, Observed.key(HaystackKinds.Store)), 1))
        // The page of 32 is held; then 32 and 6 items are projected, in two units.
        _ = assertEquals((counts(1), counts(2), sent.count(_ == Observed.Staged)), (3, 2, count - 32))
        _ = assertEquals(after.view.mapValues(_._1).toMap, (1 to count).map(i => ordered(i) -> version(if (revised.contains(i)) 2 else 1)).toMap)
        _ = assertEquals(after.view.filterKeys(left._1.keySet).toMap, left._1, "what the interrupted start projected is not projected again")
        hits <- (Vector(1, 32, 33, 64, 65, count).map(i => s"word$i") :+ "revised").traverse(found(storage, _))
        _ = assertEquals(hits.map(_.toSet), Vector(1, 32, 33, 64, 65, count).map(i => Set(ordered(i))) :+ revised.map(ordered).toSet)
        settled <- slot(db)
        _ <- storage.initializeProjection
        _ <- (heads(db), slot(db)).tupled.map(assertEquals(_, (after, settled)))
      } yield ()
    })
  }

  // Real time: the unit's duration of the one engine whose commit goes into doubt, given short through that engine's
  // configuration, as for the item commit above. A page of that start is one item, so that its unit is short.
  test("a start whose unit's outcome is unknown, its block landed and its answer lost while the server is away, fails outcome-unknown; the next start finds that page projected, projects the rest, and writes no item twice") {
    run(ClickHouseStorageAdapter.proxiedBeside(Engines.Units.copy(duration = 2.seconds)).use { case (db, proxy, steady, hurried) =>
      val killed = new CountDownLatch(1)
      // A second process on the store, whose units alone last two seconds at the most: a page of it is one item.
      val repository = new ClickHouseItemRepository(hurried.engine, Some(new ClickHouseProjection(Policy, ClickHouseStorage.index(None, IndexingPolicy.defaults))), Some(IndexingPolicy.defaults), 1L)
      for {
        _ <- unprojected(steady, 3)
        storage = steady.open(Policy, None, IndexingPolicy.defaults)
        _ <- storage.migrate(Activity)
        at <- slot(db)
        _ <- IO(proxy.arm(FaultProxy.commit, WireFault.DropAnswer(() => { db.server.kill(); killed.countDown() })))
        pending <- repository.initializeProjection().attempt.start
        _ <- IO.blocking(Engines.await(killed))
        unknown <- pending.joinWithNever
        _ = assertEquals(unknown.left.map(StorageFailure.classOf), Left(Some(StorageFailureClass.OutcomeUnknown)))
        _ <- IO.blocking(db.server.start())
        left <- (heads(db), written(db, at)).tupled
        _ = assertEquals((left._1.keySet, left._2), (Set(ordered(1)), Vector(SourceRows -> sourceKey(ordered(1)))))
        _ <- repository.initializeProjection()
        after <- (heads(db), written(db, at), slot(db)).tupled
        _ = assertEquals(after._1.view.mapValues(_._1).toMap, (1 to 3).map(i => ordered(i) -> version(1)).toMap)
        _ = assertEquals((after._1.get(ordered(1)), after._2, after._3 - at, proxy.unused), (left._1.get(ordered(1)), (1 to 3).toVector.map(i => SourceRows -> sourceKey(ordered(i))), 3L, 0))
        hits <- (1 to 3).toVector.traverse(i => found(storage, s"word$i"))
        _ = assertEquals(hits, (1 to 3).toVector.map(i => List(ordered(i))))
      } yield ()
    })
  }

  test("a start beside a second process that commits while a page's unit is under way: the unit is refused conflict-with-writer and leaves nothing, the page is decided again from what the other process left, at half as many items, and the start ends; the item the other process wrote keeps the head that process gave it") {
    run(ClickHouseStorageAdapter.processes(2).use { case (db, stores) =>
      val ((first, _), (second, wire)) = (stores(0), stores(1))
      val count = 40
      val once = new java.util.concurrent.atomic.AtomicBoolean(false)
      for {
        _ <- unprojected(first, count)
        ours = first.open(Policy, None, IndexingPolicy.defaults)
        _ <- ours.migrate(Activity)
        theirs = second.open(Policy, None, IndexingPolicy.defaults)
        at <- slot(db)
        // The start's first unit has read its 32 items and what the index holds of them, and stages its first chunks:
        // the other process commits a revision of one of those items, with its projection, before the unit's block.
        revision = op(ordered(5), 1, doc(title = "word5 rewritten"), requestId())
        _ <- IO(wire.interpose(request => Observed.name(request) == Observed.Staged) { () =>
          if (once.compareAndSet(false, true)) { ours.items.commit(revision, Bot, Later).unsafeRunSync(); () }
        })
        before <- IO((wire.counts, wire.readsOf(Set(HaystackKinds.Item, HaystackKinds.Weight)).size))
        _ <- theirs.initializeProjection
        counts <- IO(wire.counts.zip(before._1).map(_ - _))
        pages <- IO(wire.readsOf(Set(HaystackKinds.Item, HaystackKinds.Weight)).drop(before._2).map(_._2))
        after <- (heads(db), slot(db), written(db, at)).tupled
        // The refused unit of 32; the page again with 16, of which one is held; then 24 in a page of 32.
        _ = assertEquals(after._1.view.mapValues(_._1).toMap, (1 to count).map(i => ordered(i) -> version(if (i == 5) 2 else 1)).toMap)
        _ = assertEquals(pages, Vector(33L, 32L, 17L, 16L, 33L, 25L).map(Observed.Read.Range(_)))
        _ = assertEquals((counts(1), after._2 - at), (3, 3L), "three units of the start, of which two committed beside the other process's one")
        // Each source has one row of the start or of the other process's commit: the refused unit left none.
        _ = assertEquals(after._3.filter(_._1 == SourceRows), (1 to count).toVector.map(i => SourceRows -> sourceKey(ordered(i))).sorted)
        hits <- Vector("rewritten", "word5", "word4", "word16", "word17", s"word$count").traverse(found(theirs, _))
        _ = assertEquals(hits, Vector(5, 5, 4, 16, 17, count).map(i => List(ordered(i))))
        current <- theirs.items.current(QualifiedId.decodeKey(ordered(5)))
        _ = assertEquals(current.map(item => item.revision -> item.document.title), Some(2L -> "word5 rewritten"))
      } yield ()
    })
  }

  test("a start beside a writer that commits during every unit of one page decides the page again with half as many items each time, down to one, and gives up after twenty refusals with the store's conflict-with-writer; nothing of it exists, and the next start, alone, projects everything") {
    run(ClickHouseStorageAdapter.processes(2).use { case (db, stores) =>
      val ((first, _), (second, wire)) = (stores(0), stores(1))
      val count = 34
      val commits = new java.util.concurrent.atomic.AtomicInteger
      for {
        _ <- unprojected(first, count)
        ours = first.open(Policy, None, IndexingPolicy.defaults)
        _ <- ours.migrate(Activity)
        theirs = second.open(Policy, None, IndexingPolicy.defaults)
        at <- slot(db)
        // Before each block of the start, the other process commits an item of its own.
        _ <- IO(wire.interpose(request => Observed.name(request) == Observed.Block) { () =>
          ours.items.commit(op(s"q:other${commits.incrementAndGet()}", 0, doc()), Bot, Later).unsafeRunSync(); ()
        })
        before <- IO((wire.counts, wire.readsOf(Set(HaystackKinds.Weight)).size))
        refused <- theirs.initializeProjection.attempt
        counts <- IO(wire.counts.zip(before._1).map(_ - _))
        weights <- IO(wire.readsOf(Set(HaystackKinds.Weight)).drop(before._2).map(_._2))
        left <- written(db, at)
        _ = assertEquals(refused.left.map(StorageFailure.classOf), Left(Some(StorageFailureClass.ConflictWithWriter)))
        // The page of 32 and twenty more decisions of it: 16, 8, 4, 2 items, then one item each time.
        _ = assertEquals(weights, (Vector(32, 16, 8, 4, 2) ++ Vector.fill(16)(1)).map(rows => Observed.Read.Range(rows + 1L)))
        _ = assertEquals((counts(1), commits.get, left.count(_._1 == SourceRows)), (21, 21, 21), "21 units, each refused by a commit of the other process: only that process's sources have rows")
        _ <- IO(wire.interpose(_ => false)(() => ()))
        _ <- theirs.initializeProjection
        after <- heads(db)
        _ = assertEquals(after.view.filterKeys(_.startsWith("p:")).mapValues(_._1).toMap, (1 to count).map(i => ordered(i) -> version(1)).toMap)
      } yield ()
    })
  }

  test("what a second process commits between two units of a start is not undone: a page is written from the state its own unit read, so an item of which that process wrote a revision after the start's first page keeps the head of that revision") {
    run(ClickHouseStorageAdapter.processes(2).use { case (db, stores) =>
      val ((first, _), (second, wire)) = (stores(0), stores(1))
      val count = 40
      val opened = new java.util.concurrent.atomic.AtomicInteger
      for {
        _ <- unprojected(first, count)
        ours = first.open(Policy, None, IndexingPolicy.defaults)
        _ <- ours.migrate(Activity)
        theirs = second.open(Policy, None, IndexingPolicy.defaults)
        _ <- theirs.migrate(Activity)
        at <- slot(db)
        // Before the start opens its second unit, the other process commits a revision of an item of the first page.
        revision = op(ordered(5), 1, doc(title = "word5 rewritten"), requestId())
        _ <- IO(wire.interpose(request => Observed.name(request) == Observed.Opening && opened.incrementAndGet() == 2) { () =>
          ours.items.commit(revision, Bot, Later).unsafeRunSync(); ()
        })
        before <- IO(wire.counts)
        _ <- theirs.initializeProjection
        counts <- IO(wire.counts.zip(before).map(_ - _))
        after <- (heads(db), slot(db)).tupled
        // Two units of the start, the pages of 32 and of 8 items, and the other process's commit between them.
        _ = assertEquals(after._1.view.mapValues(_._1).toMap, (1 to count).map(i => ordered(i) -> version(if (i == 5) 2 else 1)).toMap)
        hits <- Vector("rewritten", "word5").traverse(found(theirs, _))
        _ = assertEquals(hits, Vector(List(ordered(5)), List(ordered(5))))
        _ = assertEquals((counts(1), after._2 - at), (2, 3L))
      } yield ()
    })
  }
}
