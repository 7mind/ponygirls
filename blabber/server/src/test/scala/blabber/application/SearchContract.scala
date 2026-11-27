package blabber.application

import blabber.domain.*
import blabber.storage.{ChatStore, ChatTransaction}
import blabber.support.*
import blabber.support.Fixtures.*
import blabber.support.SearchScenario.*
import cats.effect.IO
import cats.syntax.all.*
import java.util.concurrent.atomic.AtomicBoolean
import ponygirls.retrieval.{CandidatePolicy, CountScope, RetrievalMode, UnavailableReason}
import scala.concurrent.duration.*

/** Search on both stores, by words: the in-memory store has no embedding profile, as a server without an endpoint. What
  * needs an endpoint or the library's tables is `storage.PostgresSearchSuite`. */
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
  test(s"no hit, total, pending or refusal tells a non-party whether a direct message between others exists [${label}]") {
    run(for {
      without <- fresh(world => SearchScenario.build(world, hidden = false) *> observed(world))
      present <- fresh(world => SearchScenario.build(world, hidden = true) *> observed(world))
      _ = assertEquals(present.size, without.size)
      _ = present.zip(without).zipWithIndex.foreach { case ((a, b), i) => assertEquals(a, b, s"probe $i") }
      // The probes are not vacuous: some find messages and some are refused.
      _ = assert(present.exists(_.exists(_.hits.nonEmpty)) && present.exists(_.isLeft))
    } yield ())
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

  private def preferenceWorld(initial: Boolean)(body: (World, TestPreferences) => IO[Unit]): IO[Unit] =
    TestPreferences.create(initial).flatMap(preferences => fresh(SearchSetup(preferences, None, CandidatePolicy.candidatesPerLeg, Projection), othersDirectAllowed = true)(world =>
      body(world, preferences)))

  test(s"R48: from the moment a sender is answered off nobody finds or counts its messages (R44 until the pause is applied), and on again finds them [${label}]") {
    run(preferenceWorld(initial = true) { (world, preferences) => for {
      _ <- world.attach(Alice, "pi:a1", "api")
      _ <- world.attach(Bob, "pi:b1", "reviewer")
      _ <- world.post(Bob, "pi:b1", "harbour room of bob")
      _ <- world.post(Bob, "pi:b1", "harbour direct of bob", to = Vector("alice/api"))
      _ <- world.post(Alice, "pi:a1", "harbour room of alice")
      _ <- world.attach(Alice, "pi:a1", "api", room = "quiet")
      _ <- world.post(Alice, "pi:a1", "harbour quiet of alice", room = "quiet")
      before <- world.find(Alice, "harbour")
      _ = assertEquals(before.total, 4L)
      // Answered off, not applied yet: a scope with a room where bob may still be found answers R44.
      _ <- preferences.set("bob", false)
      changing <- Vector(world.find(Alice, "harbour"), world.find(Bob, "harbour"), world.find(Root, "harbour", room = Some(MainRoom), othersDirect = true))
        .traverse(expectFault(_, FaultCode.Unavailable))
      _ = assertEquals(changing.map(fault => (fault.message, fault.retryAfterSeconds)).distinct, Vector((SearchService.Changing.message, Some(1L))))
      quiet <- world.find(Alice, "harbour", room = Some("quiet"))
      _ = assertEquals(quiet.total, 1L)
      _ <- world.search.follow.background.surround(for {
        paused <- world.reported
        _ = assertEquals(paused, "search preference applied account=bob")
        _ <- world.post(Bob, "pi:b1", "harbour posted while paused")
        hidden <- Vector(world.find(Alice, "harbour"), world.find(Bob, "harbour"), world.find(Root, "harbour", room = Some(MainRoom), othersDirect = true)).sequence
        _ = assertEquals(hidden.map(page => (page.total, page.hits.map(_.message.actor).distinct)), Vector((2L, Vector("alice")), (1L, Vector("alice")), (1L, Vector("alice"))))
        _ <- preferences.set("bob", true)
        resumed <- world.reported
        _ = assertEquals(resumed, "search preference applied account=bob")
        on <- world.find(Alice, "harbour")
        _ = assertEquals((on.total, on.hits.count(_.message.actor == "bob")), (5L, 3))
      } yield ())
    } yield () })
  }
}
