package ponygirls.retrieval.clickhouse

import java.time.Instant
import java.util.UUID
import scala.util.Random
import ponygirls.clickhouse.{RequestLimits, ServerSuite}
import ponygirls.retrieval.*
import ponygirls.retrieval.contract.ControlledFixtures
import ponygirls.retrieval.lexical.{LexicalRule, WordCandidates}

final class ClickHouseRankingTransportSuite extends ServerSuite with SentStatements {
  import ControlledFixtures.{field, profile, provenance, query, source, vector}
  private val lexical = RankRequest(query(RetrievalMode.Lexical).scope, RetrievalMode.Lexical, Some(LexicalRule.compileWeb("alpha")),
    Vector.empty, HybridReach.Embedded, WordCandidates.AllMatches, SemanticWindow.Chunks,
    RankRequest.SemanticScan.BestEffort, SourceOrder.Utf8, 2, RankPage.Page(0, 10), ReadDeadline.StoreDefault)
  private val clause = MemberClause(LexicalRule.compileTerm(Vector("alpha")), Vector.empty, Vector.empty)
  private val membership = MembersRequest(lexical.scope, ValueCorpus.Heads, Vector(clause), lexical.sourceOrder, lexical.deadline)

  store.test("ranking and membership refuse an indivisible scope wider than the request envelope before sending a selection") { db =>
    val index = new ClickHouseRetrieval(UUID.randomUUID().toString, None, 2, None)
    val random = new Random(743L)
    val filters = Vector.fill(16)(AttributeFilter.Equal(field, AttributeValue(random.alphanumeric.take(90000).mkString)))
    val scope = lexical.scope.copy(filters = filters)
    run(recorded(db, index).use { (store, wire) =>
      wireRequests(store, wire) { u =>
        val rank = intercept[RetrievalError](u.rank(lexical.copy(scope = scope), None))
        val members = intercept[RetrievalError](u.members(membership.copy(scope = scope), ())((_, _) => ()))
        assertEquals(rank.reason, Some(UnavailableReason.CapacityExceeded))
        assertEquals(members.reason, Some(UnavailableReason.CapacityExceeded))
      }
    })
  }

  private def wireRequests(store: RetrievalStore, wire: ponygirls.clickhouse.RecordingWire)(f: RetrievalReads => Unit): cats.effect.IO[Unit] =
    requests(wire)(store.read(f)).map(sent => assertEquals(sent.map(named), List("opening read")))

  store.test("references and membership keep one order across measured answer frames") { db =>
    val index = new ClickHouseRetrieval(UUID.randomUUID().toString, None, 1, None, RankReadLimits.production.copy(answerBytes = 1024))
    def chunk(id: String) = InputChunk(id, "alpha", provenance)
    val ids = Vector("c", "b", "a")
    val piece = "x" * 500
    def heads = ids.map(id => source(id, "alpha", Set("reader")).copy(chunks = List(chunk(piece + "a"), chunk(piece + "b"))))
    run(recorded(db, index).use { (store, wire) => requests(wire)(store.unit { u =>
      u.putAll(heads)
      val answer = u.rank(lexical.copy(page = RankPage.Page(1, 2)), None)
      assertEquals(answer.total, 3L)
      assertEquals(answer.refs.map(r => (r.source, r.ordinal, r.chunkId)), List("b", "c").flatMap(id =>
        List((id, 0, piece + "a"), (id, 1, piece + "b"))))
      val clauses = membership.copy(clauses = Vector(clause, clause))
      val found = u.members(clauses, Vector.empty[MemberRef])(_ :+ _)
      assertEquals(found.map(r => (r.source, r.matches)), ids.sorted.map(id =>
        id -> Vector(MemberMatch(0, 0, piece + "a"), MemberMatch(1, 0, piece + "a"))))
    }).map(sent => assertEquals(sent.count(_.query.exists(_._1 == "param_frame")), 10)) })
  }

  store.test("ranking and membership execute prepared spelling alternatives, stop gaps and segment boundaries") { db =>
    val index = new ClickHouseRetrieval(UUID.randomUUID().toString, None, 2, None)
    val chunks = List(
      InputChunk("gap", "red the fox", provenance),
      InputChunk("adjacent", "red fox", provenance),
      InputChunk("split", "red the fox", provenance, Vector("red", "the fox")),
      InputChunk("parts", "E-mail and running runs", provenance))
    val plan = LexicalRule.compileWeb("\"red the fox\" or run -quiet")
    val term = LexicalRule.compileTerm(Vector("e mail"))
    val head = source("source", "alpha", Set("reader")).copy(chunks = chunks)
    val expected = chunks.zipWithIndex.flatMap { (chunk, ordinal) =>
      LexicalRule.evaluate(plan, LexicalRule.analyze(chunk.segments)).map(points => (chunk.id, ordinal, points))
    }.sortBy((_, ordinal, points) => (-points, ordinal))
    run(recorded(db, index).use { (store, _) => store.unit { u =>
      u.put(head)
      assertEquals(u.rank(lexical.copy(plan = Some(plan)), None).refs.map(ref => (ref.chunkId, ref.ordinal, ref.credit)), expected)
      val members = membership.copy(clauses = Vector(clause.copy(plan = term)))
      assertEquals(u.members(members, Vector.empty[MemberRef])(_ :+ _),
        Vector(MemberRef(head.id, head.version, None, Vector(MemberMatch(0, 3, "parts")))))
    }})
  }

  test("the production mask shares the request operand byte envelope") {
    assertEquals(RankReadLimits.production.operandBytes, 1048576L)
    assertEquals(RankReadLimits.production.operandBytes, RequestLimits.server.lineBytes.toLong)
  }

  store.test("a veto mask at the scaled envelope preserves the entire cut; one more position is capacity exceeded") { db =>
    val limits = RankReadLimits.production.copy(operandBytes = 3L)
    val namespace = UUID.randomUUID().toString
    def index(leg: Int) = new ClickHouseRetrieval(namespace, Some(profile), leg, None, limits)
    val wide = Vector.tabulate(16)(i => LexicalRule.compileTerm(Vector("q" * 50000 + i)))
    val exclusions = wide :+ LexicalRule.compileTerm(Vector("tunnel"))
    val head = source("source", "alpha", Set("reader")).copy(chunks = List.tabulate(17)(i =>
      InputChunk(s"p$i", if (i == 0) "tunnel" else "alpha", provenance)))
    val request = lexical.copy(mode = RetrievalMode.Semantic, page = RankPage.WholeWindow, excluded = exclusions)
    run(recorded(db, index(16)).use { (store, _) => for {
      _ <- store.unit(_.put(head))
      claim <- store.unit(_.claim(60, Instant.now()).get)
      _ <- store.unit(_.accept(claim, 0, List.fill(head.chunks.size)(vector)))
      pin <- store.unit(_.publish(claim))
      answer <- store.read(_.rank(request, Some(vector)))
      _ = assertEquals(answer, Ranked(List(1, 2).map(i => RankedRef(head.id, head.version, Some(pin), i, s"p$i", false, 0L, Some(0.0), 1.0, i)),
        1L, CountScope.CandidateWindow, Some(16L), Some(16L)))
    } yield () })
    run(recorded(db, index(17)).use { (store, wire) =>
      requests(wire)(store.read { u =>
        val refused = intercept[RetrievalError](u.rank(request, Some(vector)))
        assertEquals(refused.reason, Some(UnavailableReason.CapacityExceeded))
      }).map(sent => assert(!sent.exists(_.query.exists(_._1.startsWith("param_rank_veto_")))))
    })
  }

  store.test("exclusion batches never refill a ranking leg and keep head veto separate from piece veto") { db =>
    val index = new ClickHouseRetrieval(UUID.randomUUID().toString, Some(profile), 2, None)
    val wide = Vector.tabulate(16)(i => LexicalRule.compileTerm(Vector("q" * 50000 + i)))
    val exclusions = wide :+ LexicalRule.compileTerm(Vector("tunnel"))
    val head = source("source", "alpha", Set("reader")).copy(chunks = List(
      InputChunk("veto", "alpha tunnel", provenance), InputChunk("kept", "alpha", provenance)))
    val rank = lexical.copy(mode = RetrievalMode.Hybrid, policy = WordCandidates.BoundedPieces, page = RankPage.WholeWindow, excluded = exclusions)
    val members = membership.copy(clauses = Vector(clause.copy(excluded = exclusions)))
    run(recorded(db, index).use { (store, _) => for {
      _ <- store.unit(_.put(head))
      claim <- store.unit(_.claim(60, Instant.now()).get)
      _ <- store.unit(_.accept(claim, 0, List(vector, vector)))
      pin <- store.unit(_.publish(claim))
      _ <- store.read { u =>
        val answer = u.rank(rank, Some(vector))
        assertEquals(answer.legRows, Some(2L))
        assertEquals(answer.refs.map(r => (r.chunkId, r.score)), List("kept" -> (2d / 61)))
        assertEquals(u.members(members, Vector.empty[MemberRef])(_ :+ _), Vector.empty)
        assertEquals(u.members(members.copy(corpus = ValueCorpus.Publications), Vector.empty[MemberRef])(_ :+ _),
          Vector(MemberRef(head.id, head.version, Some(pin), Vector(MemberMatch(0, 1, "kept")))))
      }
    } yield () })
  }
}
