package blabber.application

import blabber.{IndexStart, SearchApi, SearchModule}
import blabber.domain.*
import blabber.retrieval.{MessageProjection, PartBounds, SearchIndex}
import blabber.storage.{ChatReads, ChatStore, ChatTransaction, Pending, PullRule, SessionPull}
import blabber.support.*
import blabber.support.Fixtures.*
import blabber.support.SearchScenario.*
import cats.effect.IO
import cats.syntax.all.*
import java.time.temporal.ChronoUnit
import java.util.concurrent.atomic.AtomicBoolean
import ponygirls.auth.IndexingPolicy
import ponygirls.retrieval.{CandidatePolicy, ChunkProvenance, CountScope, IndexingWorker, InputChunk, RetrievalError, RetrievalMode, SourceProjection, UnavailableReason}
import ponygirls.runtime.CatsIOInjector
import ponygirls.storage.StorageFailureClass
import scala.concurrent.duration.*

/** Search across stores, by words and across a restart that enables indexing with an embedding profile. */
trait SearchContract { self: ContractBase =>
  /** Every row of the table, by the common word: found or refused as the row says; `total` counts exactly what is found. */
  private def table(world: World, othersDirectAllowed: Boolean): IO[Unit] =
    SearchScenario.build(world, hidden = true) *> SearchScenario.table(othersDirectAllowed).traverse_ { row =>
      SearchScenario.ask(world, row, Common, RetrievalMode.Lexical).map { answer =>
        row.expected match {
          case Right(words) =>
            val page = answer.fold(fault => fail(s"${row.label}: refused ${fault.code.wire}"), identity)
            assertEquals(SearchScenario.words(page).toSet, words, row.label)
            assertEquals((page.total, page.pending, page.hits.size), (words.size.toLong, 0L, words.size), row.label)
          case Left(code) =>
            assertEquals(answer.left.toOption.map(fault => (fault.code, fault.reason)), Some((code, None)), row.label)
        }
      }
    }

  check("search finds for each kind of caller exactly the messages history shows it, never a System message, and counts nothing else") { world =>
    table(world, othersDirectAllowed = true)
  }
  checkWithoutOthersDirect("search refuses othersDirect to an administrator where the service does not allow it, and finds the rest alike") { world =>
    table(world, othersDirectAllowed = false)
  }

  /** What every caller that is no party of bob's direct message to carol gets, for queries that would match it. */
  private def observed(world: World): IO[Vector[Either[(FaultCode, String, Option[Long], Option[FaultReason]), SearchPage]]] = {
    val probes = for {
      caller <- Vector(Alice, AlicePerson, Dave, Erin, Frank, Grace, Root, RootToken)
      room <- Vector(None, Some(MainRoom))
      query <- Vector(Common, Hidden, "carol", s"$Common $Hidden")
      (direct, sender, offset, limit, othersDirect) <- Vector((None, None, 0, 50, false), (Some(true), None, 0, 50, false), (None, Some("bob"), 0, 50, false),
        (None, None, 1, 1, false), (None, None, 0, 50, true))
    } yield world.find(caller, query, room = room, direct = direct, sender = sender, offset = offset, limit = limit, othersDirect = othersDirect && caller != Root)
    probes.traverse(_.attempt.map {
      case Left(fault: Fault) => Left((fault.code, fault.message, fault.retryAfterSeconds, fault.reason))
      case Left(other) => throw other
      case Right(page) => Right(page)
    })
  }
  onStore("no hit, total, pending or refusal tells a non-party whether a direct message between others exists") { adapter =>
    for {
      without <- fresh(adapter)(world => SearchScenario.build(world, hidden = false) *> observed(world))
      present <- fresh(adapter)(world => SearchScenario.build(world, hidden = true) *> observed(world))
      _ = assertEquals(present.size, without.size)
      _ = present.zip(without).zipWithIndex.foreach { case ((a, b), i) => assertEquals(a, b, s"probe $i") }
      // The probes are not vacuous: some find messages and some are refused.
      _ = assert(present.exists(_.exists(_.hits.nonEmpty)) && present.exists(_.isLeft))
    } yield ()
  }

  check("R38: a request is checked in order: the room's syntax, its readability before any other member, the members, othersDirect, the mode; an empty scope is an empty page") { world => for {
    _ <- world.attach(Alice, "pi:a1", "api")
    _ <- world.post(Alice, "pi:a1", "harbour notes")
    _ <- expectFault(world.find(Grace, "   ", room = Some("Bad Room"), limit = 0), FaultCode.Invalid)
    // An unreadable and an absent room alike, whatever else the request holds.
    hidden <- Vector(Some(MainRoom), Some("nowhere")).flatTraverse { room =>
      Vector(world.find(Grace, "   ", room = room), world.find(Grace, "harbour", room = room, limit = 0), world.find(Grace, "harbour", room = room, offset = -1),
        world.find(Grace, "harbour", room = room, sender = Some("Not An Account")), world.find(Grace, "harbour", room = room, othersDirect = true),
        world.find(Grace, "harbour", room = room, mode = RetrievalMode.Semantic, offset = 1000)).traverse(expectFault(_, FaultCode.NotFound))
    }
    _ = assertEquals(hidden.map(_.message).distinct, Vector("no such room"))
    // R37 as the contract suite judges blankness (JavaScript's trim: an em space is blank); a NUL is invalid.
    _ <- Vector(world.find(Alice, "\u2003\u3000\uFEFF"), world.find(Alice, "\u2028 \t"), world.find(Alice, "harbour\u0000")).traverse_(expectFault(_, FaultCode.Invalid))
    _ <- expectFault(world.find(Grace, "harbour\u0000", room = Some(MainRoom)), FaultCode.NotFound)
    zeroWidth <- world.find(Alice, "\u200B")
    _ = assertEquals(zeroWidth.total, 0L)
    invalid = Vector(world.find(Alice, "   "), world.find(Alice, "a" * (SearchService.MaxQueryUnits + 1)), world.find(Alice, "harbour", limit = 0),
      world.find(Alice, "harbour", limit = SearchService.MaxLimit + 1), world.find(Alice, "harbour", offset = -1), world.find(Alice, "harbour", room = Some("Bad Room")),
      world.find(Alice, "harbour", sender = Some("Not An Account")), world.find(Alice, "harbour", room = Some(MainRoom), limit = 0, othersDirect = true),
      world.find(Alice, "harbour", mode = RetrievalMode.Semantic, offset = 1000), world.find(Alice, "harbour", mode = RetrievalMode.Hybrid, offset = 2000))
    _ <- invalid.traverse_(expectFault(_, FaultCode.Invalid))
    nobody <- world.find(Alice, "harbour", sender = Some("nobody"))
    _ = assertEquals((nobody.hits, nobody.total), (Vector.empty, 0L))
    // The bounds themselves are admitted.
    bound <- world.find(Alice, "😀" * (SearchService.MaxQueryUnits / 2), limit = SearchService.MaxLimit)
    _ = assertEquals(bound.total, 0L)
    _ <- expectFault(world.find(Grace, "harbour", mode = RetrievalMode.Semantic, room = Some(MainRoom)), FaultCode.NotFound)
    _ <- expectFault(world.find(Alice, "harbour", mode = RetrievalMode.Semantic, othersDirect = true), FaultCode.Forbidden)
    unavailable <- Vector(world.find(Alice, "harbour", mode = RetrievalMode.Semantic), world.find(Alice, "harbour", mode = RetrievalMode.Hybrid),
      world.find(Grace, "harbour", mode = RetrievalMode.Semantic), world.find(Alice, "harbour", mode = RetrievalMode.Hybrid, direct = Some(true)))
      .traverse(expectFault(_, FaultCode.Unavailable))
    _ = unavailable.foreach(fault => assertEquals((fault.message, fault.retryAfterSeconds), (UnavailableReason.NotConfigured.text, None)))
    nothing <- world.find(Grace, "harbour")
    _ = assertEquals(nothing, SearchPage(Vector.empty, RetrievalMode.Lexical, CountScope.ExactMatches, 0L, None, 0L))
    found <- world.find(Alice, "harbour")
    _ = assertEquals((found.mode, found.countScope, found.total, found.rankingLimit, found.pending), (RetrievalMode.Lexical, CountScope.ExactMatches, 1L, None, 0L))
    _ = assertEquals(world.search.capabilities, Capabilities(Vector(RetrievalMode.Lexical), Vector(RetrievalMode.Lexical)))
  } yield () }

  onStore("search refusals abort their read; classified store failures are values without retry or provider translation, defects fail the effect") { adapter =>
    adapter.around(new FailingChatStore(_)).use { (store, failures) =>
      val module = new SearchModule(store, None, TimeSource.system, SearchSettings(othersDirectAllowed = true, CandidatePolicy.candidatesPerLeg))
      CatsIOInjector().produceGet[SearchApi](module).use { service =>
        val request = Search("harbour", RetrievalMode.Lexical, None, None, None, false, false, 0, 1)
        val conflict = FailingChatStore.failure(StorageFailureClass.ConflictWithWriter)
        val retrieval = RetrievalError.unavailable(UnavailableReason.DeadlineExceeded)
        val defect = new IllegalStateException("synthetic read failure")
        for {
          _ <- failures.failNext(StoreEntry.Read, conflict, FailurePoint.Refused)
          invalid <- service.search(Alice, request.copy(room = Some("Bad Room")))
          _ = assertEquals(invalid.left.toOption.collect { case fault: Fault => fault.code }, Some(FaultCode.Invalid))
          // Invalid syntax used no read. A valid request meets the still-armed failure and does not retry it.
          refused <- service.search(Alice, request)
          _ = assert(refused.left.exists(_ eq conflict))
          // The store fails only after its callback returns. An unreadable room must instead abort that callback.
          _ <- failures.failNext(StoreEntry.Read, defect, FailurePoint.Refused)
          hidden <- service.search(Alice, request.copy(room = Some(MainRoom), limit = 0))
          _ = assertEquals(hidden.left.toOption.collect { case fault: Fault => fault.code }, Some(FaultCode.NotFound))
          _ <- failures.failNext(StoreEntry.Read, retrieval, FailurePoint.Refused)
          failed <- service.search(Alice, request)
          _ = assert(failed.left.exists(_ eq retrieval))
          _ <- failures.failNext(StoreEntry.Read, defect, FailurePoint.Refused)
          unexpected <- service.search(Alice, request).attempt
          _ = assert(unexpected.left.exists(_ eq defect))
          again <- service.search(Alice, request)
          _ = assert(again.exists(_.hits.isEmpty))
        } yield ()
      }
    }
  }

  check("a search covers at most 512 rooms: more is invalid, archived rooms count only when they are included") { world => for {
    rooms <- IO.pure((0 to SearchService.MaxRooms).map(i => f"room-$i%03d").toVector)
    _ <- rooms.traverse_(room => world.attach(Alice, "pi:a1", "api", room = room))
    _ <- expectFault(world.find(Alice, "harbour"), FaultCode.Invalid)
    _ <- world.archive(Root, archived = true, room = rooms.head)
    admitted <- world.find(Alice, "harbour")
    _ = assertEquals(admitted.total, 0L)
    _ <- expectFault(world.find(Alice, "harbour", includeArchived = true), FaultCode.Invalid)
    named <- world.find(Alice, "harbour", room = Some(rooms.last), includeArchived = true)
    _ = assertEquals(named.total, 0L)
  } yield () }

  onStore("the projection at start applies the current policy and profile to every retained message: what a first run under the answer off kept is found and embedded under it on") { adapter =>
    val off = IndexingPolicy(defaultEnabled = false, allowOptIn = false, allowOptOut = false)
    val batchSize = 4
    val leaseSeconds = 120
    val pollInterval = 500.millis
    def drain(worker: IndexingWorker): IO[Int] = worker.once.flatMap(worked => if (worked) drain(worker).map(_ + 1) else IO.pure(0))
    adapter.searchRestart(off, IndexingPolicy.defaults, ScriptedEmbedding.space).use { (firstStore, next) =>
      val embedding = new ScriptedEmbedding
      for {
        at <- IO.realTimeInstant.map(_.truncatedTo(ChronoUnit.MILLIS))
        first <- World.create(firstStore.chat, firstStore.background, limits, PostLimiter.Capacity,
          othersDirectAllowed = true, SearchSetup.lexical, at)
        _ <- first.attach(Alice, "pi:a1", "api")
        _ <- first.attach(Bob, "pi:b1", "reviewer")
        _ <- first.post(Alice, "pi:a1", "harbour first run")
        _ <- first.post(Bob, "pi:b1", "harbour first run for alice", to = Vector("alice/api"))
        _ <- first.attach(Bob, "pi:b1", "reviewer", topic = Some("harbour topic"))
        before <- first.find(Alice, "harbour")
        _ = assertEquals(before.total, 0L)
        storage <- next
        restartedAt <- IO.realTimeInstant.map(_.truncatedTo(ChronoUnit.MILLIS))
        world <- World.create(storage.chat, storage.background, limits, PostLimiter.Capacity, othersDirectAllowed = true,
          SearchSetup(Some(embedding.client), CandidatePolicy.candidatesPerLeg, Projection), restartedAt)
        index = storage.index.getOrElse(fail("a storage with a profile has the worker's index"))
        worker = SearchIndex.worker(index, embedding.client, batchSize, leaseSeconds, pollInterval, world.time.now, _ => IO.unit)
        _ <- world.reproject
        lexical <- world.find(Alice, "harbour")
        _ = assertEquals(lexical.total, 2L)
        pending <- world.find(Alice, "harbour", RetrievalMode.Semantic)
        _ = assertEquals((pending.total, pending.pending), (0L, 2L))
        _ <- drain(worker)
        semantic <- world.find(Alice, "harbour", RetrievalMode.Semantic)
        _ = assertEquals((semantic.total, semantic.pending), (2L, 0L))
        _ <- world.reproject
        again <- drain(worker)
        _ = assertEquals((again, embedding.sent.size), (0, 2))
      } yield ()
    }
  }

  onStore("U13-06: the library refuses one chunk more than the bound the configuration's check uses") { adapter =>
    adapter.searchRestart(IndexingPolicy.defaults, IndexingPolicy.defaults, ScriptedEmbedding.space).use { (_, profiled) =>
      val chunks = (0 to MessageProjection.MaxSourceChunks).map(i => InputChunk(i.toString, "x", ChunkProvenance("body", None, Some(i), Some(i + 1)))).toList
      val projection = SourceProjection("bound/1", "v", chunks, Vector.empty, Set("r:bound"), true, false, None)
      profiled.flatMap { storage =>
        val index = storage.index.getOrElse(fail("a storage with a profile has the worker's index"))
        index.unit { unit =>
          val refused = intercept[RetrievalError](unit.put(projection))
          assertEquals(refused.code, "invalid")
        }
      }
    }
  }

  onStore("a search's query gives the id prefixes of the rooms it covers, one for each and no other: the named room; a member's rooms, the archived ones only where they are included; and every message of such a room has an id under its room's prefix") { adapter =>
    adapter.around(new WidenedIndexStore(_)).use { (store, index) => World.create(store, limits).flatMap { world =>
      val (second, archived) = ("a-second-room", "an-archived-room")
      def prefixes(rooms: String*): Option[Set[String]] = Some(rooms.map(blabber.storage.SearchSource.prefix).toSet)
      for {
        _ <- Vector(MainRoom, second, archived).traverse_(room => world.attach(Alice, "pi:a1", "api", room = room) *> world.post(Alice, "pi:a1", s"harbour in $room", room = room))
        _ <- world.attach(Bob, "pi:b1", "reviewer", room = "a-room-of-bob") *> world.post(Bob, "pi:b1", "harbour osprey", room = "a-room-of-bob")
        _ <- world.archive(Root, archived = true, room = archived)
        member <- world.find(Alice, "harbour")
        withArchived <- world.find(Alice, "harbour", includeArchived = true)
        named <- world.find(Alice, "harbour", room = Some(second))
        queries <- index.queries
        _ = assertEquals((member.total, withArchived.total, named.total), (2L, 3L, 1L))
        _ = assertEquals(queries.map(_.under.map(_.values)), Vector(prefixes(MainRoom, second), prefixes(MainRoom, second, archived), prefixes(second)))
        // A room's prefix holds the ids of its messages and of no other room's, also of a room whose id begins with it.
        _ = assertEquals(blabber.storage.SearchSource.prefix(second).length, 63)
        _ = assert(Vector(1, 41, 42, 2147483647).forall(seq => blabber.storage.SearchSource.id(second, seq).startsWith(blabber.storage.SearchSource.prefix(second))))
        _ = assert(!Vector("a-second-roo", "a-second-room2", "a-second-rool").exists(other => blabber.storage.SearchSource.id(other, 1).startsWith(blabber.storage.SearchSource.prefix(second))))
      } yield ()
    } }
  }

  onStore("the id prefixes of a query are a hint and decide nothing: a hit outside them is judged by what its reader may read, and is neither shown nor passed over because of where its id lies. One of a room the caller may not read makes every read of the page be discarded, and the search unavailable; one of another room the caller may read fails the search on its scope") { adapter =>
    adapter.around(new WidenedIndexStore(_)).use { (store, index) => World.create(store, limits).flatMap { world =>
      val other = "other-room"
      // An index that answers for the other room too, whatever the query's principals and prefixes say.
      index.widen.set(query => query.copy(principals = ponygirls.retrieval.Principals.of(query.principals.values + blabber.retrieval.Labels.room(other)), under = None))
      for {
        _ <- world.attach(Alice, "pi:a1", "api") *> world.post(Alice, "pi:a1", "harbour kestrel")
        _ <- world.attach(Bob, "pi:b1", "reviewer", room = other) *> world.post(Bob, "pi:b1", "harbour osprey", room = other)
        // Alice is no member of the other room: the hit is refused by the read of its message, each time the page is read.
        refused <- world.find(Alice, "harbour").attempt
        _ = assertEquals(refused, Left(SearchService.Changing))
        (queries, judgements) <- (index.queries, index.judgements).tupled
        outside = blabber.storage.SearchSource.id(other, 1)
        _ = assertEquals(queries.size, SearchService.Attempts)
        _ = assert(queries.forall(query => query.under.exists(prefixes => !prefixes.holds(outside) && prefixes.holds(blabber.storage.SearchSource.id(MainRoom, 1)))), "the hit lies under none of the query's prefixes")
        _ = assertEquals(judgements.count(_ == (other, 1)), SearchService.Attempts, "the hit outside the prefixes was put to the reader's predicates at every read")
        // Alice joins the other room and names the first: the hit of the other room is readable to her, and the
        // search fails on a hit outside its scope. It is not left out for lying outside the prefixes.
        _ <- world.attach(Alice, "pi:a1", "api", room = other)
        before <- index.judgements
        failed <- world.find(Alice, "harbour", room = Some(MainRoom)).attempt
        after <- index.judgements
        _ = assertEquals(failed.left.toOption.map(error => (error.getClass.getName, error.getMessage)), Some(("java.lang.IllegalStateException", "search invariant: a hit outside the query's scope")))
        _ = assertEquals(after.drop(before.size).count(_ == (other, 1)), 1)
      } yield ()
    } }
  }

  onStore("a hit under the id prefixes of its query is shown only when its reader may see it, and never because of where its id lies: a direct message between others that the index returns for the caller's room makes every read of the page be discarded") { adapter =>
    adapter.around(new WidenedIndexStore(_)).use { (store, index) => World.create(store, limits).flatMap { world =>
      // An index that answers the room's direct messages between others to a caller who may not read them.
      index.widen.set(query => query.copy(principals = ponygirls.retrieval.Principals.of(query.principals.values + blabber.retrieval.Labels.othersDirect(MainRoom))))
      for {
        _ <- world.attach(Alice, "pi:a1", "api") *> world.attach(Bob, "pi:b1", "reviewer") *> world.attach(Carol, "pi:c1", "worker")
        _ <- world.post(Bob, "pi:b1", "harbour kestrel") *> world.post(Bob, "pi:b1", "harbour egret", to = Vector("carol/worker"))
        refused <- world.find(Alice, "harbour").attempt
        _ = assertEquals(refused, Left(SearchService.Changing))
        (queries, judgements) <- (index.queries, index.judgements).tupled
        _ = assert(queries.nonEmpty && queries.forall(_.under.exists(_.holds(blabber.storage.SearchSource.id(MainRoom, 2)))), "the hidden message lies under the query's prefixes")
        _ = assertEquals(judgements.count(_ == (MainRoom, 2)), SearchService.Attempts)
        // The same index, asked by a party of the direct message: shown, as history shows it.
        found <- world.find(Carol, "harbour")
        _ = assertEquals(found.hits.map(_.message.seq).toSet, Set(1, 2))
      } yield ()
    } }
  }

  check("pages: offset and limit page through what is found, and total counts all of it") { world => for {
    _ <- world.attach(Alice, "pi:a1", "api")
    _ <- world.attach(Bob, "pi:b1", "reviewer")
    _ <- (1 to 5).toVector.traverse_(i => world.post(Bob, "pi:b1", s"harbour note $i"))
    _ <- world.post(Bob, "pi:b1", "harbour for alice", to = Vector("alice/api"))
    _ <- world.post(Bob, "pi:b1", "unrelated words")
    pages <- Vector(0, 2, 4).traverse(offset => world.find(Alice, "harbour", offset = offset, limit = 2))
    _ = assertEquals(pages.map(_.total), Vector(6L, 6L, 6L))
    _ = assertEquals(pages.flatMap(_.hits.map(_.message.seq)).sorted, Vector(1, 2, 3, 4, 5, 6))
    beyond <- world.find(Alice, "harbour", offset = 6)
    _ = assertEquals((beyond.hits, beyond.total), (Vector.empty, 6L))
  } yield () }

  check("a hit is the message as history shows it, with the UTF-16 offsets of its chunk") { world => for {
    _ <- world.attach(Alice, "pi:a1", "api")
    _ <- world.attach(Bob, "pi:b1", "reviewer")
    body = "harbour 😀 kestrel"
    _ <- world.post(Bob, "pi:b1", body, to = Vector("alice/api"))
    page <- world.find(Alice, "kestrel")
    shown <- world.history(Alice)
    _ = assertEquals(page.hits.map(hit => (hit.message, hit.chunkStart, hit.chunkEnd)), Vector((shown.head, 0, body.length)))
    _ = assert(page.hits.head.score > 0)
  } yield () }

  check("a message is found until its room's retention has passed, before any sweep, and the sweep leaves it in no index") { world => for {
    _ <- world.attach(Alice, "pi:a1", "api")
    _ <- world.post(Alice, "pi:a1", "harbour old")
    _ <- world.time.advance(RetentionDays.days - 1.milli)
    before <- world.find(Alice, "harbour")
    _ = assertEquals(before.total, 1L)
    _ <- world.time.advance(1.milli)
    atTheEnd <- world.find(Alice, "harbour")
    _ = assertEquals(atTheEnd.total, 0L)
    _ <- world.time.advance(1.milli)
    // Alice's session is seen, so that the sweep does not take it for absent.
    _ <- world.pull(Alice, "pi:a1", 0)
    swept <- world.service.sweep
    _ = assertEquals(swept.messages, 1)
    _ <- world.post(Alice, "pi:a1", "harbour new")
    after <- world.find(Alice, "harbour")
    _ = assertEquals(SearchScenario.words(after), Vector("new"))
    // Asked at a time before the expiry, the index finds no row of the deleted message.
    stored <- world.store.transaction(_.searchIndex(ponygirls.retrieval.RetrievalQuery(ponygirls.retrieval.Principals.one(blabber.retrieval.Labels.room(MainRoom)),
      "old", RetrievalMode.Lexical, Vector.empty, true, 0, 10, ponygirls.retrieval.EpochSeconds.fromInstant(Start)), None))
    _ = assertEquals(stored.total, 0L)
  } yield () }

  check("an account whose last participant retention removed no longer searches the room") { world => for {
    _ <- world.attach(Erin, "pi:e1", "scout")
    _ <- world.attach(Bob, "pi:b1", "reviewer")
    _ <- world.detachSession(Erin, "pi:e1")
    _ <- world.time.advance(20.days)
    _ <- world.post(Bob, "pi:b1", "harbour later")
    member <- world.find(Erin, "harbour")
    _ = assertEquals(member.total, 1L)
    _ <- world.time.advance(11.days)
    _ <- world.pull(Bob, "pi:b1", 0)
    _ <- world.service.sweep
    gone <- world.find(Erin, "harbour")
    _ = assertEquals(gone.total, 0L)
    _ <- expectFault(world.find(Erin, "harbour", room = Some(MainRoom)), FaultCode.NotFound)
    kept <- world.find(Bob, "harbour")
    _ = assertEquals(kept.total, 1L)
  } yield () }

  check("a post that rolls back leaves nothing to find") { world =>
    val failing = new AtomicBoolean(false)
    val store: ChatStore = new ChatStore {
      def transaction[A](work: ChatTransaction => A): IO[A] = world.store.transaction { transaction =>
        val result = work(transaction)
        if (failing.get) throw new IllegalStateException("synthetic commit failure, rolled back") else result
      }
      def read[A](work: ChatReads => A): IO[A] = transaction(work)
      def pull(pull: SessionPull, judge: CallerStanding => Unit): IO[Option[Pending]] = PullRule.asUnit(transaction)(pull, judge)
    }
    for {
      rolling <- World.create(store, limits)
      _ <- rolling.attach(Alice, "pi:a1", "api")
      _ = failing.set(true)
      _ <- rolling.post(Alice, "pi:a1", "harbour lost").attempt
      _ = failing.set(false)
      page <- rolling.find(Alice, "harbour")
      _ = assertEquals(page.total, 0L)
    } yield ()
  }

  onStore("the configured answer off: nobody finds or counts a message, also after the projection at start; history shows it") { adapter =>
    freshIndexing(adapter, ponygirls.auth.IndexingPolicy(defaultEnabled = false, allowOptIn = false, allowOptOut = false)) { world => for {
      _ <- world.attach(Alice, "pi:a1", "api")
      _ <- world.attach(Bob, "pi:b1", "reviewer")
      _ <- world.post(Bob, "pi:b1", "harbour room of bob")
      _ <- world.post(Bob, "pi:b1", "harbour direct of bob", to = Vector("alice/api"))
      pages <- Vector(world.find(Alice, "harbour"), world.find(Bob, "harbour"), world.find(Root, "harbour", room = Some(MainRoom), othersDirect = true)).sequence
      _ = assertEquals(pages.map(page => (page.total, page.pending)), Vector.fill(3)((0L, 0L)))
      _ <- world.reproject
      again <- world.find(Alice, "harbour")
      _ = assertEquals(again.total, 0L)
      index <- world.store.transaction(_.searchIndex(ponygirls.retrieval.RetrievalQuery(ponygirls.retrieval.Principals.of(Set(blabber.retrieval.Labels.room(MainRoom),
        blabber.retrieval.Labels.othersDirect(MainRoom))), "harbour", RetrievalMode.Lexical, Vector.empty, true, 0, 10, ponygirls.retrieval.EpochSeconds.fromInstant(Start)), None))
      _ = assertEquals(index.total, 0L)
      shown <- world.history(Alice)
      _ = assertEquals(shown.size, 2)
    } yield () }
  }

  onStore(s"the projection at start reads twice and then projects each room in units of work of at most ${IndexStart.ProjectionBatch} messages, the Chat messages of a unit by one call of the index in their order; a unit that finds no message asks the index nothing, and what was projected is found") { adapter =>
    val roomy = limits.copy(postsPerMinute = 6000)
    val beyond = 3
    adapter.around(new IndexCallsStore(_)).use { (store, index) => World.create(store, roomy).flatMap { world => for {
      // The first message of the room is a System message, which is no source; then one batch of Chat messages and
      // three more. A second room holds no message at all.
      _ <- world.attach(Alice, "pi:a1", "api", topic = Some("harbour topic"))
      _ <- world.attach(Bob, "pi:b1", "reviewer", room = "z-quiet")
      _ <- (1 to IndexStart.ProjectionBatch + beyond).toList.traverse_(n => world.post(Alice, "pi:a1", s"harbour $n"))
      before <- (world.store.used, index.units).tupled
      _ <- world.reproject
      after <- (world.store.used, index.units).tupled
      sources = (first: Int, last: Int) => (first to last).toVector.map(blabber.storage.SearchSource.id(MainRoom, _))
      // The reads of the large messages and of the room ids; the room's two batches and the unit that finds no more;
      // the quiet room's one unit.
      _ = assertEquals(after._1.ended - before._1.ended, 2 + 3 + 1)
      _ = assertEquals(after._2.drop(before._2.size), Vector(
        IndexCalls(Vector.empty, Vector(sources(2, IndexStart.ProjectionBatch + 1))),
        IndexCalls(Vector.empty, Vector(sources(IndexStart.ProjectionBatch + 2, IndexStart.ProjectionBatch + beyond + 1))),
        IndexCalls(Vector.empty, Vector.empty), IndexCalls(Vector.empty, Vector.empty)))
      found <- world.find(Alice, "harbour", limit = 1)
      _ = assertEquals(found.total, (IndexStart.ProjectionBatch + beyond).toLong)
    } yield () } }
  }

  /** The bounds of one call of the index at start that the worlds of the two cases below give their indexer, in place
    * of the server's (1 MiB of bodies and 100,000 chunks: [[PartBounds.Production]], whose values
    * `retrieval.MessageIndexerPartSuite` holds and which `ConfigSuite` finds in the indexer the server builds). The
    * code that parts a batch is the server's; with these bounds a few short messages cross them, where the server's
    * take megabytes of bodies and, on PostgreSQL, a hundred thousand rows. */
  private val SmallParts = PartBounds(bodyBytes = 1024, chunks = 10)

  onStore(s"the projection at start hands a batch whose bodies are heavier than its indexer's bound of one call (here ${SmallParts.bodyBytes} bytes, where a server's is ${PartBounds.Production.bodyBytes}) to the index in parts, each within that weight or one message, one call a part in the order of the messages and all in the batch's one unit of work: no call is given the projections of the whole batch") { adapter =>
    // A 1024th of the bound: the sizes below are to it what KiB are to the server's bound.
    val K = SmallParts.bodyBytes / 1024
    // Eight bodies of one batch, 2.8 times the bound together: a common word, then a short word of the body's own to
    // its size.
    val sizes = Vector(300 * K, 300 * K, 300 * K, 600 * K, 10, 10, 700 * K, 700 * K)
    val bodies = sizes.zipWithIndex.map((size, n) => ("harbour " + (('a' + n).toChar.toString * 3 + " ") * (size / 4)).take(size))
    adapter.around(new IndexCallsStore(_)).use { (store, index) =>
      World.create(store, store, limits, PostLimiter.Capacity, othersDirectAllowed = true, SearchSetup.lexical, Start, SmallParts).flatMap { world => for {
      _ <- world.attach(Alice, "pi:a1", "api")
      _ <- bodies.traverse_(body => world.post(Alice, "pi:a1", body))
      before <- (world.store.used, index.units, index.handed).tupled
      _ <- world.reproject
      after <- (world.store.used, index.units, index.handed).tupled
      sources = (seqs: Range) => seqs.toVector.map(blabber.storage.SearchSource.id(MainRoom, _))
      // Two reads, the batch's unit and the unit that finds no more. The batch's unit calls the index four times: three
      // bodies of 300, where the fourth would pass the bound; 600 and the two small ones; then each of 700.
      _ = assertEquals(after._1.ended - before._1.ended, 2 + 2)
      _ = assertEquals(after._2.drop(before._2.size), Vector(IndexCalls(Vector.empty, Vector(sources(1 to 3), sources(4 to 6), sources(7 to 7), sources(8 to 8))),
        IndexCalls(Vector.empty, Vector.empty)))
      // What each call was given: at most the bound's bytes of bodies, where one call for the batch would have been
      // given all eight projections and 2.8 times the bound.
      handed = after._3.drop(before._3.size)
      _ = assertEquals(handed, Vector((3, 900L * K), (3, 600L * K + 20), (1, 700L * K), (1, 700L * K)))
      _ = assert(handed.forall(_._2 <= SmallParts.bodyBytes) && sizes.sum > 2 * SmallParts.bodyBytes, handed.toString)
      found <- world.find(Alice, "harbour", limit = 1)
      _ = assertEquals(found.total, sizes.size.toLong)
    } yield () } }
  }

  onStore(s"the projection at start hands a batch whose projections have more chunks together than its indexer's bound of one call (here ${SmallParts.chunks}, where a server's is as many as one source may have, ${PartBounds.Production.chunks}) to the index in parts too, though its bodies are light: two bodies whose chunks are exactly that many are one call, and the next message is another, in the batch's one unit of work") { adapter =>
    // The smallest chunks a configuration permits: a body of 20 bytes is 5 chunks, and 44 bytes of bodies, well within
    // the weight of one call, are 11 chunks.
    val small = SearchSetup(None, ponygirls.retrieval.CandidatePolicy.candidatesPerLeg, blabber.retrieval.ProjectionPolicy(4))
    val half = SmallParts.chunks / 2
    val bodies = Vector("sea " * half, "sea " * (half - 1) + "bay ", "sea!")
    adapter.around(new IndexCallsStore(_)).use { (store, index) =>
      World.create(store, store, limits, PostLimiter.Capacity, othersDirectAllowed = true, small, Start, SmallParts).flatMap { world => for {
      _ <- world.attach(Alice, "pi:a1", "api")
      _ <- bodies.traverse_(body => world.post(Alice, "pi:a1", body))
      before <- (world.store.used, index.units, index.handed).tupled
      _ <- world.reproject
      after <- (world.store.used, index.units, index.handed).tupled
      sources = (seqs: Range) => seqs.toVector.map(blabber.storage.SearchSource.id(MainRoom, _))
      _ = assertEquals(after._1.ended - before._1.ended, 2 + 2)
      _ = assertEquals(after._2.drop(before._2.size), Vector(IndexCalls(Vector.empty, Vector(sources(1 to 2), sources(3 to 3))), IndexCalls(Vector.empty, Vector.empty)))
      _ = assertEquals(after._3.drop(before._3.size), Vector((2, 2L * 4 * half), (1, 4L)))
      found <- world.find(Alice, "sea", limit = 1)
      _ = assertEquals(found.total, 3L)
    } yield () } }
  }

  onStore("F5: equal scores are ordered by numeric sequence across a digit boundary, whether or not a hidden message precedes them") { adapter => fresh(adapter) { world =>
    /** Alice's view of two messages of equal score: the same words in another order. */
    def ordered(hidden: Boolean): IO[Vector[String]] = fresh(adapter) { other => for {
      _ <- other.attach(Alice, "pi:a1", "api")
      _ <- other.attach(Bob, "pi:b1", "reviewer")
      _ <- other.attach(Carol, "pi:c1", "worker")
      _ <- (1 to 7).toVector.traverse_(i => other.post(Bob, "pi:b1", s"filler $i"))
      _ <- IO.whenA(hidden)(other.post(Bob, "pi:b1", "hidden note", to = Vector("carol/worker")).void)
      _ <- other.post(Carol, "pi:c1", "kestrel alpha")
      _ <- other.post(Bob, "pi:b1", "alpha kestrel")
      _ <- other.post(Carol, "pi:c1", "kestrel alpha!")
      page <- other.find(Alice, "kestrel alpha")
      _ = assertEquals(page.hits.map(_.score).distinct.size, 1, page.hits.map(_.score))
    } yield page.hits.map(hit => s"${hit.message.seq} ${hit.message.body}") }
    for {
      without <- ordered(hidden = false)
      present <- ordered(hidden = true)
      _ = assertEquals(without, Vector("8 kestrel alpha", "9 alpha kestrel", "10 kestrel alpha!"))
      _ = assertEquals(present, Vector("9 kestrel alpha", "10 alpha kestrel", "11 kestrel alpha!"))
      _ = assertEquals(blabber.storage.SearchSource.parse(blabber.storage.SearchSource.id("a-b.c_9", 2147483647)), ("a-b.c_9", 2147483647))
      _ = assert(Vector(9, 10, 99, 100, 2147483647).map(seq => blabber.storage.SearchSource.id("aa", seq)).sliding(2).forall(pair => pair(0) < pair(1)))
    } yield ()
  } }
}
