package haystack.application

import cats.effect.{IO, Ref}
import cats.effect.unsafe.IORuntime
import cats.syntax.all.*
import distage.ModuleDef
import haystack.{ItemApi, ItemModule}
import haystack.domain.*
import ponygirls.runtime.{CatsIOInjector, CheckedIO}
import haystack.query.{SearchInput, SearchSort}
import haystack.storage.*
import haystack.storage.TestSupport.*
import java.time.Instant
import ponygirls.storage.{StorageFailure, StorageFailureClass, Store}

final case class ServiceFixture(service: ItemApi, repo: ItemRepository, clock: Ref[IO, Instant], changed: Ref[IO, Vector[(String, Long)]]) {
  def put(key: String = "p:a", document: String = doc(), expected: Long = 0L, id: String = requestId(), principal: Principal = Alice): IO[CommitSuccess] =
    service.put(key, document, expected, id, principal).rethrow
}

/** One application-level characterization, composed over both real and memory
  * repositories. Same assertions, no mock-specific expectations or fake PG leg.
  */
abstract class ServiceContract(choice: Store.AxisChoiceDef) extends ComponentSpec(choice, ContractTimeout) with FaultChecks {
  protected def faultEquals[A](actual: A, expected: A): Unit = assertEquals(actual, expected)
  protected def unexpectedFault(message: String): Nothing = fail(message)

  private type Notifications = Ref[IO, Vector[(String, Long)]] => ItemChanges[CheckedIO]
  private val recording: Notifications = changes => ItemModule.notifications((key, revision) => changes.update(_ :+ (key -> revision)))

  private def fixture(repo: ItemRepository, observed: ItemRepository, notifications: Notifications)(body: ServiceFixture => IO[Unit]): IO[Unit] = for {
    clock <- Ref.of[IO, Instant](Now)
    changes <- Ref.of[IO, Vector[(String, Long)]](Vector.empty)
    graph = new ModuleDef {
      include(ItemModule)
      make[ItemRepository].fromValue(observed)
      make[CheckedIO[Nothing, Instant]].fromValue(clock.get.map(Right(_)))
      make[ItemChanges[CheckedIO]].fromValue(notifications(changes))
    }
    _ <- CatsIOInjector().produceGet[ItemApi](graph).use(service => body(ServiceFixture(service, repo, clock, changes)))
  } yield ()

  def check(name: String)(body: ServiceFixture => IO[Unit]): Unit = check(name, recording)(body)
  private def check(name: String, notifications: Notifications)(body: ServiceFixture => IO[Unit]): Unit = caseName(name) in {
    (adapter: RepositoryAdapter, runtime: IORuntime) => guarded(runtime) {
      adapter.resource.use(repo => fixture(repo, repo, notifications)(body))
    }
  }
  /** As `check`, with the service over a repository that fails where the case says; the fixture's repository is the
    * one beneath it. */
  def failing(name: String)(body: (ServiceFixture, StoreFailures) => IO[Unit]): Unit = caseName(name) in {
    (adapter: RepositoryAdapter, runtime: IORuntime) => guarded(runtime) {
      adapter.resource.use { repo =>
        val failures = new StoreFailures
        fixture(repo, new FailingItems(repo, failures), recording)(body(_, failures))
      }
    }
  }
  failing("a failure of the store is raised as the store raised it, whatever its class, and notifies nobody: after one that left nothing the same request commits and notifies once; after an unknown outcome that took effect it is a replay, which never notifies") { (f, failures) =>
    val unknown = StorageFailure(StorageFailureClass.OutcomeUnknown, None)
    def notified(key: String): IO[Vector[(String, Long)]] = f.changed.get.map(_.filter(_._1 == key))
    for {
      _ <- StorageFailureClass.values.toVector.zipWithIndex.traverse_ { (failureClass, i) =>
        val failure = StorageFailure(failureClass, None); val key = s"p:refused$i"; val id = requestId()
        for {
          _ <- failures.failNext(StorageOperation.ItemCommit, failure, FailurePoint.Refused)
          refused <- f.put(key = key, id = id).attempt; _ = assertEquals(refused, Left(failure))
          held <- f.repo.current(QualifiedId.decodeKey(key)); told <- notified(key)
          _ = assertEquals((held, told), (None, Vector.empty), failureClass.code)
          again <- f.put(key = key, id = id); told <- notified(key)
          _ = assertEquals((again.revision, again.replayed, told), (1L, false, Vector(key -> 1L)), failureClass.code)
        } yield ()
      }
      id <- IO(requestId())
      _ <- failures.failNext(StorageOperation.ItemCommit, unknown, FailurePoint.AfterCommit)
      failed <- f.put(key = "p:unknown", id = id).attempt; _ = assertEquals(failed, Left(unknown))
      held <- f.repo.current(ItemKey("p", "unknown")); _ = assertEquals(held.map(_.revision), Some(1L))
      replay <- f.put(key = "p:unknown", id = id); told <- notified("p:unknown")
      _ = assertEquals((replay.revision, replay.replayed, told), (1L, true, Vector.empty))
      // A read that the store fails leaves nothing behind and answers when it is made again.
      _ <- failures.failNext(StorageOperation.ItemRead, unknown, FailurePoint.Refused)
      read <- f.service.get("p:unknown", None); _ = assertEquals(read.left.toOption, Some(unknown))
      again <- f.service.get("p:unknown", None).rethrow; _ = assertEquals(again.revision, 1L)
    } yield ()
  }
  failing("refusals are values; an unexpected store failure remains a failed effect") { (f, failures) =>
    val defect = new IllegalStateException("synthetic store defect")
    val id = requestId()
    for {
      _ <- failures.failNext(StorageOperation.ItemCommit, defect, FailurePoint.Refused)
      invalid <- f.service.put("p:%61", doc(), 0L, id, Alice)
      _ = assertEquals(invalid.left.toOption.collect { case fault: Fault => fault.code }, Some("invalid-id"))
      failed <- f.service.put("p:a", doc(), 0L, id, Alice).attempt
      _ = assertEquals(failed.left.toOption, Some(defect))
      first <- f.put(id = id)
      conflict <- f.service.put("p:a", doc(), 0L, requestId(), Alice)
      _ = assertEquals(conflict.left.toOption.collect { case fault: Fault => (fault.code, fault.currentRevision) }, Some(("conflict", Some(first.revision))))
      invalidQuery <- f.service.search(SearchInput("", limit = 0))
      _ = assert(invalidQuery.left.exists(_.isInstanceOf[haystack.query.InvalidQuery]))
      notified <- f.changed.get
      _ = assertEquals(notified, Vector("p:a" -> first.revision))
    } yield ()
  }
  failing("a bad caret is refused before the store; valid completion uses the token only up to the caret") { (f, failures) =>
    val fault = StorageFailure(StorageFailureClass.UnitTooLong, None)
    val query = "😀 type:fignored"
    val caret = query.indexOf("ignored")
    for {
      _ <- f.put()
      _ <- failures.failNext(StorageOperation.ItemRead, fault, FailurePoint.Refused)
      invalid <- f.service.completeAt(query, 1)
      _ = assert(invalid.left.exists { case e: Fault => e.code == "bad-envelope"; case _ => false })
      refused <- f.service.completeAt(query, caret)
      _ = assertEquals(refused.left.toOption, Some(fault))
      suggestions <- f.service.completeAt(query, caret).rethrow
      _ = assert(suggestions.contains("type:fact"))
    } yield ()
  }
  check("exact big integers/decimals/prototype keys and all JSON roots survive service") { f =>
    Vector("9007199254740993", "0.123456789012345678901", "null", "true", "[null,1.00e2]", "{\"__proto__\":9007199254740993,\"constructor\":{\"prototype\":-0}}").zipWithIndex.traverse_ { case (fields, i) => for {
      raw <- IO(doc(fields = fields)); _ <- f.put(key = s"p:kind-$i", document = raw)
      got <- f.service.get(s"p:kind-$i", None).rethrow
      _ = assertEquals(ponygirls.losslessjson.LosslessJson.encode(got.document.fields), fields)
      _ = assertEquals(got.documentCanonical, OperationEnvelope.accept(s"p:kind-$i", raw, 0L, requestId()).documentCanonical)
    } yield () }
  }
  check("authorship comes only from principal and clock across human/agent writers") { f => for {
    _ <- f.put(principal = Bot); _ <- f.clock.set(Later)
    _ <- f.put(document = doc("human-edit"), expected = 1L, principal = Alice)
    _ <- f.clock.set(Later.plusSeconds(1))
    _ <- f.put(document = doc("agent-edit"), expected = 2L, principal = Bot)
    got <- f.service.get("p:a", None).rethrow; history <- f.service.history("p:a").rethrow
    _ = assertEquals(got.metadata, ItemMetadata(Now, "bot", Later.plusSeconds(1), "bot"))
    _ = assertEquals(history.map(h => (h.revision, h.modifiedBy, h.tokenId)), Vector((3L, "bot", "t2"), (2L, "alice", "t1"), (1L, "bot", "t2")))
    old <- f.service.get("p:a", Some(2L)).rethrow; _ = assertEquals(old.document.title, "human-edit")
  } yield () }
  check("nanosecond server clocks yield durable microsecond receipt/get/history/replay equality") { f => for {
    id <- IO(requestId())
    _ <- f.clock.set(Now.plusNanos(123456789L))
    first <- f.put(id = id)
    _ = assertEquals(first.metadata.modifiedAt, Now.plusNanos(123456000L))
    _ <- f.clock.set(Later.plusNanos(999999999L))
    second <- f.put(document = doc("changed"), expected = 1L)
    _ = assertEquals(second.metadata.modifiedAt, Later.plusNanos(999999000L))
    got <- f.service.get("p:a", None).rethrow; _ = assertEquals(got.metadata, second.metadata)
    old <- f.service.get("p:a", Some(1L)).rethrow; _ = assertEquals(old.metadata, first.metadata)
    history <- f.service.history("p:a").rethrow
    _ = assertEquals(history.map(_.modifiedAt), Vector(second.metadata.modifiedAt, first.metadata.modifiedAt))
    replay <- f.put(id = id); _ = assertEquals(replay, first.copy(replayed = true))
    changes <- f.changed.get; _ = assertEquals(changes, Vector("p:a" -> 1L, "p:a" -> 2L))
  } yield () }
  check("identical replay returns original acknowledgement and publishes no second notification") { f => for {
    id <- IO(requestId()); first <- f.put(id = id); _ <- f.clock.set(Later)
    replay <- f.put(id = id)
    _ = assertEquals(replay, first.copy(replayed = true))
    changed <- f.changed.get; _ = assertEquals(changed, Vector("p:a" -> 1L))
    history <- f.service.history("p:a").rethrow; _ = assertEquals(history.size, 1)
  } yield () }
  check("terminal CAS, missing and validation outcomes never notify") { f => for {
    _ <- f.put()
    _ <- expectFault(f.put(), "conflict", Some(1L))
    _ <- expectFault(f.put(expected = 9L), "conflict", Some(1L))
    _ <- expectFault(f.put(key = "p:absent", expected = 1L), "not-found")
    _ <- expectFault(f.put(key = "p:bad", document = "{}"), "invalid-document")
    changed <- f.changed.get; _ = assertEquals(changed, Vector("p:a" -> 1L))
  } yield () }
  check("accepted invalid-document identity remains terminal, not reusable after correction") { f => for {
    id <- IO(requestId())
    first <- expectFault(f.put(document = "{}", id = id), "invalid-document")
    retry <- expectFault(f.put(document = "{}", id = id), "invalid-document")
    _ = assertEquals(retry, first)
    _ <- expectFault(f.put(id = id), "replay-conflict")
    _ <- expectFault(f.service.get("p:a", None).rethrow, "not-found")
    history <- f.service.history("p:a").rethrow; _ = assertEquals(history, Vector.empty)
  } yield () }
  Vector("malformed-json", "duplicate-key", "nul", "id", "revision", "uuid").foreach { kind =>
    check("unaccepted envelope " + kind + " does not consume replay identity") { f => for {
      id <- IO(requestId())
      invalid = kind match {
        case "malformed-json" => f.put(document = "{", id = id)
        case "duplicate-key" => f.put(document = "{\"a\":1,\"a\":2}", id = id)
        case "nul" => f.put(document = doc(fields = "\"\\u0000\""), id = id)
        case "id" => f.put(key = "p:%61", id = id)
        case "revision" => f.put(expected = -1L, id = id)
        case _ => f.put(id = id.replace("-7a1b-", "-4a1b-"))
      }
      _ <- expectFault(invalid, if (kind == "id") "invalid-id" else "bad-envelope")
      valid <- f.put(id = id); _ = assertEquals(valid.revision, 1L); _ = assert(!valid.replayed)
    } yield () }
  }
  check("Unicode qualified keys are canonical and never decoded twice") { f => for {
    key <- IO(ItemKey("a:b", "café 🐎%3A").qualified)
    _ <- f.put(key = key)
    got <- f.service.get(key, None).rethrow; _ = assertEquals(got.key, ItemKey("a:b", "café 🐎%3A"))
    _ <- expectFault(f.service.get("p:%61", None).rethrow, "invalid-id")
  } yield () }
  check("get revision bounds and absent revision faults are typed") { f => for {
    _ <- f.put()
    _ <- expectFault(f.service.get("p:a", Some(0L)).rethrow, "bad-envelope")
    _ <- expectFault(f.service.get("p:a", Some(-1L)).rethrow, "bad-envelope")
    _ <- expectFault(f.service.get("p:a", Some(Int.MaxValue.toLong + 1)).rethrow, "bad-envelope")
    _ <- expectFault(f.service.get("p:a", Some(2L)).rethrow, "not-found")
    _ <- expectFault(f.service.get("p:missing", None).rethrow, "not-found")
  } yield () }
  check("archive excluded by default, readable/history intact; unarchive is CAS write") { f => for {
    _ <- f.put(); _ <- f.put(document = doc().replace("\"actual\"", "\"archived\""), expected = 1L)
    hidden <- f.service.search(SearchInput("")).rethrow; _ = assertEquals(hidden.items, Vector.empty)
    explicit <- f.service.search(SearchInput("status:archived")).rethrow; _ = assertEquals(explicit.items.map(_.item), Vector("a"))
    archived <- f.service.get("p:a", None).rethrow; _ = assertEquals(archived.document.status, "archived")
    old <- f.service.get("p:a", Some(1L)).rethrow; _ = assertEquals(old.document.status, "actual")
    _ <- f.put(expected = 2L)
    visible <- f.service.search(SearchInput("")).rethrow; _ = assertEquals(visible.items.map(_.revision), Vector(3L))
  } yield () }
  check("tags default empty, preserve order/duplicates, search and restore snapshots") { f => for {
    _ <- f.put(document = doc(extra = ",\"tags\":[\"mcp\",\"Machine Learning\",\"mcp\"]"))
    tagged <- f.service.search(SearchInput("tag:mcp")).rethrow; _ = assertEquals(tagged.items.map(_.item), Vector("a"))
    _ <- f.put(expected = 1L)
    current <- f.service.get("p:a", None).rethrow; _ = assertEquals(current.document.tags, Vector.empty)
    saved <- f.service.get("p:a", Some(1L)).rethrow; _ = assertEquals(saved.document.tags, Vector("mcp", "Machine Learning", "mcp"))
    _ <- f.put(document = saved.documentCanonical, expected = 2L)
    restored <- f.service.search(SearchInput("tag:mcp")).rethrow; _ = assertEquals(restored.items.map(_.revision), Vector(3L))
  } yield () }
  check("search covers complete current set before sort/page and cursor continuation") { f => for {
    _ <- f.put(key = "p:a", document = doc("Zulu")); _ <- f.put(key = "p:b", document = doc("Alpha"))
    _ <- f.put(key = "p:c", document = doc("Middle")); _ <- f.put(key = "other:d", document = doc("Earlier"))
    input = SearchInput("", project = Some("p"), limit = 1, sort = SearchSort("title", "asc"))
    page1 <- f.service.search(input).rethrow; _ = assertEquals(page1.items.map(_.item), Vector("b")); _ = assert(page1.cursor.nonEmpty)
    page2 <- f.service.search(input.copy(cursor = page1.cursor)).rethrow; _ = assertEquals(page2.items.map(_.item), Vector("c")); _ = assert(page2.cursor.nonEmpty)
    page3 <- f.service.search(input.copy(cursor = page2.cursor)).rethrow; _ = assertEquals(page3.items.map(_.item), Vector("a")); _ = assertEquals(page3.cursor, None)
  } yield () }
  check("complete/values observe latest current documents, deduplicate and validate names") { f => for {
    _ <- f.put(document = doc(extra = ",\"tags\":[\"mcp\",\"mcp\",\"auth\"]"))
    _ <- f.put(key = "p:b", document = doc().replace("\"fact\"", "\"future-type\""))
    tags <- f.service.values("tags").rethrow; _ = assertEquals(tags, Vector("auth", "mcp"))
    types <- f.service.values("type").rethrow; _ = assertEquals(types, Vector("fact", "future-type"))
    statuses <- f.service.values("status").rethrow; _ = assertEquals(statuses, Vector("actual"))
    importance <- f.service.values("importance").rethrow; _ = assertEquals(importance, Vector("low"))
    _ <- expectFault(f.service.values("secret").rethrow, "not-found")
    suggestions <- f.service.complete("type:f").rethrow; _ = assert(suggestions.contains("type:fact")); _ = assert(suggestions.contains("type:future-type"))
    _ <- f.put(expected = 1L)
    noTags <- f.service.values("tags").rethrow; _ = assertEquals(noTags, Vector.empty)
  } yield () }
  check("notification failure cannot undo acknowledged commit or trigger duplicate replay",
    _ => ItemModule.notifications((_, _) => IO.raiseError(new IllegalStateException("synthetic notification outage")))) { f =>
    val service = f.service
    for {
      id <- IO(requestId())
      first <- service.put("p:a", doc(), 0L, id, Alice).rethrow; _ = assertEquals(first.revision, 1L)
      replay <- service.put("p:a", doc(), 0L, id, Alice).rethrow; _ = assert(replay.replayed)
      got <- service.get("p:a", None).rethrow; _ = assertEquals(got.revision, 1L)
      history <- service.history("p:a").rethrow; _ = assertEquals(history.size, 1)
    } yield ()
  }
}
final class MemoryServiceContractTest extends ServiceContract(Store.Memory)
final class PostgresServiceContractTest extends ServiceContract(Store.Postgres)
final class ClickHouseServiceContractTest extends ServiceContract(Store.ClickHouse)
