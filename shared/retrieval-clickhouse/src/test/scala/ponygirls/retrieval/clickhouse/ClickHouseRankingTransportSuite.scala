package ponygirls.retrieval.clickhouse

import java.net.URLEncoder
import java.nio.charset.StandardCharsets.UTF_8
import java.time.Instant
import java.util.UUID
import scala.concurrent.duration.*
import scala.util.Random
import ponygirls.clickhouse.{RecordingWire, RequestLimits, RetrievalTimedEngine, ServerSuite, StatementLimits, WireRequest}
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

  private def wideScope(valueBytes: Int): RetrievalScope = lexical.scope.copy(filters = Vector(
    AttributeFilter.Not(AttributeFilter.Equal(AttributeKey.parse("k"), AttributeValue("x" * valueBytes)))))
  private def maximalId(suffix: Char): String = "s" * (RetrievalChecks.MaxSourceIdBytes - 1) + suffix

  store.test("rank and members admit maximal explicit ids beside one wide scope") { db =>
    val index = new ClickHouseRetrieval(UUID.randomUUID().toString, None, 2, None)
    val a = maximalId('a')
    val b = maximalId('b')
    val scope = wideScope(771750).copy(among = Some(SourceIds.of(Set(a, b))))
    run(recorded(db, index).use { (store, _) => for {
      _ <- store.unit(_.putAll(List(a, b, maximalId('c')).map(source(_, "alpha", Set("reader")))))
      _ <- store.read { u =>
        val rank = u.rank(lexical.copy(scope = scope), None)
        assertEquals(rank.refs.map(_.source), List(a, b))
        assertEquals(rank.total, 2L)
        assertEquals(u.members(membership.copy(scope = scope), Vector.empty[String])((acc, ref) => acc :+ ref.source), Vector(a, b))
      }
    } yield () })
  }

  private def targetBytes(request: WireRequest): Long =
    1L + request.query.iterator.map { (name, value) =>
      URLEncoder.encode(name, UTF_8).length.toLong + URLEncoder.encode(value, UTF_8).length + 2L
    }.sum

  private def capacity(error: RetrievalError): Unit =
    assertEquals((error.code, error.reason), ("unavailable", Some(UnavailableReason.CapacityExceeded)))

  store.test("rank and membership refuse when a wide scope leaves no room for one maximal id") { db =>
    val index = new ClickHouseRetrieval("edge", None, 2, None)
    val id = maximalId('a')
    val shortId = "a"
    val scope = wideScope(782_000).copy(among = Some(SourceIds.of(Set(id))))
    val withShortId = scope.copy(among = Some(SourceIds.of(Set(shortId))))
    run(recorded(db, index).use { (store, wire) => for {
      _ <- store.unit(_.putAll(List(id, shortId).map(source(_, "alpha", Set("reader")))))
      fitting <- requests(wire)(store.read { u =>
        assertEquals(u.rank(lexical.copy(scope = withShortId), None).refs.map(_.source), List(shortId))
      })
      seen <- requests(wire)(store.read { u =>
        capacity(intercept[RetrievalError](u.rank(lexical.copy(scope = scope), None)))
        var appended = 0
        capacity(intercept[RetrievalError](u.members(membership.copy(scope = scope), ()) { (_, _) => appended += 1 }))
        assertEquals(appended, 0)
      })
    } yield {
      assertEquals(seen.map(named), List("opening read", "statement over retrieval.lex-rule,retrieval.source", Floor,
        "statement over retrieval.lex-rule,retrieval.source", Floor))
      assertEquals(seen.filter(_.query.exists(_._1 == "param_rule_digest")).map(targetBytes), List.fill(2)(1_044_343L))
      val lookup = fitting.find(r => r.query.exists(_._1 == "param_among") && r.query.exists(_._1 == "param_scope_operand_0")).get
      assertEquals(Names.base64(id).length, 10_923)
      assertEquals(targetBytes(lookup), 1_044_228L)
      // In this request the id replaces exactly the short id's unpadded base64url bytes.
      assertEquals(targetBytes(lookup) + Names.base64(id).length - Names.base64(shortId).length, 1_055_149L)
    } })
  }

  store.test("rank refuses its larger statement after a scope binding read with own writes") { db =>
    val index = new ClickHouseRetrieval("edge", None, 2, None)
    val head = source("one", "alpha", Set("reader"))
    val scope = wideScope(781_000)
    run(recorded(db, index).use { (store, wire) => for {
      _ <- store.unit(_.put(head))
      _ <- store.read(u => assertEquals(u.rank(lexical.copy(scope = scope), None).total, 1L))
      seen <- requests(wire)(store.unit { u =>
        u.describe(head.id, head.version, head.attributes, Set("uncommitted"), head.eligible, head.archived, head.expiresAt)
        assertEquals(u.rank(lexical.copy(scope = wideScope(776_000)), None).total, 0L)
        u.rank(lexical.copy(scope = scope), None)
      }.attempt.map {
        case Left(error: RetrievalError) => capacity(error)
        case Left(error) => throw error
        case Right(answer) => fail(s"rank answered despite the request bound: $answer")
      })
      _ <- store.read(u => assertEquals(u.rank(lexical.copy(scope = scope), None).total, 1L))
    } yield {
      val binding = seen.filter(_.query.exists(_._1 == "param_rule_digest"))
      assertEquals(binding.size, 2)
      assert(binding.forall(_.query.exists(_._1 == "query")))
      val frames = seen.filter(_.query.exists(_._1 == "param_frame"))
      assertEquals(frames.map(targetBytes), List(1_044_948L))
      assert(!seen.map(named).exists(name => name == "block" || name == "staged INSERT"))
      assertEquals(binding.map(targetBytes), List(1_038_577L, 1_045_244L))
      // Both scopes use the same fields and SQL. The larger operand adds the same bytes to binding and rank.
      assertEquals(targetBytes(frames.head) + targetBytes(binding.last) - targetBytes(binding.head), 1_051_615L)
    } })
  }

  store.test("scope preflight beside one short id admits the target at the envelope but not one byte more") { db =>
    val index = new ClickHouseRetrieval("edg", None, 2, None)
    val id = "a"
    val largest = 785_179
    def scope(size: Int) = wideScope(size).copy(among = Some(SourceIds.of(Set(id))))
    run(recorded(db, index).use { (store, wire) => for {
      _ <- store.unit(_.put(source(id, "alpha", Set("reader"))))
      accepted <- requests(wire)(store.read { u =>
        assertEquals(u.rank(lexical.copy(scope = scope(largest)), None).refs.map(_.source), List(id))
        assertEquals(u.members(membership.copy(scope = scope(largest)), List.empty[String])((acc, ref) => acc :+ ref.source), List(id))
      })
      _ <- wireRequests(store, wire) { u =>
        val refused = scope(largest + 1)
        capacity(intercept[RetrievalError](u.rank(lexical.copy(scope = refused), None)))
        var appended = 0
        capacity(intercept[RetrievalError](u.members(membership.copy(scope = refused), ()) { (_, _) => appended += 1 }))
        assertEquals(appended, 0)
      }
    } yield {
      val lookup = accepted.filter(r => r.query.exists(_._1 == "param_among") && r.query.exists(_._1 == "param_scope_operand_0"))
      val binding = accepted.filter(_.query.exists(_._1 == "param_rule_digest"))
      assertEquals(lookup.map(targetBytes), List.fill(2)(1_048_463L))
      assertEquals(binding.map(targetBytes), List.fill(2)(RequestLimits.server.lineBytes.toLong))
      def encodedOperand(size: Int): Int = Names.base64(SourceRow.attribute(AttributeKey.parse("k"), "x" * size)).length
      assertEquals(encodedOperand(largest + 1) - encodedOperand(largest), 1)
    } })
  }

  store.test("membership can continue a near-limit request without rebinding a maximal source key") { db =>
    val index = new ClickHouseRetrieval(UUID.randomUUID().toString, None, 2, None, RankReadLimits.production.copy(answerBytes = 16 * 1024))
    val ids = Vector(maximalId('a'), maximalId('b'), maximalId('c'))
    val scope = wideScope(782000)
    run(recorded(db, index).use { (store, wire) => for {
      _ <- store.unit(_.putAll(ids.map(source(_, "alpha", Set("reader")))))
      seen <- requests(wire)(store.read { u =>
        assertEquals(u.members(membership.copy(scope = scope), Vector.empty[String])((acc, ref) => acc :+ ref.source), ids)
      })
    } yield assertEquals(seen.count(_.query.exists(_._1 == "param_frame")), ids.size) })
  }

  store.test("scope preflight includes wire field names before the lexical binding read") { db =>
    val index = new ClickHouseRetrieval(UUID.randomUUID().toString, None, 1, None)
    val scope = wideScope(786420)
    run(recorded(db, index).use { (store, wire) => wireRequests(store, wire) { u =>
      assertEquals(intercept[RetrievalError](u.rank(lexical.copy(scope = scope), None)).reason, Some(UnavailableReason.CapacityExceeded))
      assertEquals(intercept[RetrievalError](u.members(membership.copy(scope = scope), ())((_, _) => ())).reason, Some(UnavailableReason.CapacityExceeded))
    }})
  }

  store.test("rank and members use the engine's tightest admissible explicit timeout") { db =>
    val index = new ClickHouseRetrieval(UUID.randomUUID().toString, None, 2, None)
    val wire = new RecordingWire(db.wire())
    val limits = StatementLimits(20, 3.seconds)
    val deadline = ReadDeadline.Within(5.seconds)
    run(RetrievalTimedEngine.over(db, wire, limits).use { engine =>
      val store = index.units(engine)
      for {
        _ <- engine.createTables(index.tables)
        _ <- store.unit(_.put(source("one", "alpha", Set("reader"))))
        sent <- requests(wire)(store.read { u =>
          assertEquals(u.rank(lexical.copy(deadline = deadline), None).total, 1L)
          assertEquals(u.members(membership.copy(deadline = deadline), 0)((n, _) => n + 1), 1)
        })
      } yield {
        val scoped = sent.filter(_.query.exists(_._1 == "param_snapshot_kind_0"))
        assertEquals(scoped.size, 4)
        assertEquals(scoped.map(request => request.query.toMap.apply("max_execution_time")), List.fill(4)("2.000"))
      }
    })
  }

  private def wireRequests(store: RetrievalStore, wire: RecordingWire)(f: RetrievalReads => Unit): cats.effect.IO[Unit] =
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

  store.test("a redundant restriction batches its lookup answers without changing the exact page") { db =>
    val index = new ClickHouseRetrieval("lookup-answer-envelope", None, 2, None)
    val ids = Vector.tabulate(512)(n => new UUID(0L, n.toLong).toString)
    val sources = ids.map { id =>
      val pieces = if (id == ids.head) List(InputChunk("other", "alpha", provenance))
        else if (id == ids.last) List(InputChunk("chosen", "alpha alpha", provenance)) else Nil
      source(id, "alpha", Set("reader")).copy(chunks = pieces)
    }
    val rank = lexical.copy(scope = lexical.scope.copy(among = Some(SourceIds.of(ids.toSet))), page = RankPage.Page(0, 1))
    val expected = Ranked(List(RankedRef(ids.last, sources.last.version, None, 0, "chosen", true, 2L, None, 2.0, 1)),
      2L, CountScope.ExactMatches, None, None)
    val config = ponygirls.clickhouse.Engines.config(db, ponygirls.clickhouse.Engines.Units).copy(maxAnswerBytes = 16L * 1024L)
    run(ponygirls.clickhouse.ClickHouseEngine.resource(config).use { engine =>
      val store = index.units(engine)
      for {
        _ <- engine.createTables(index.tables)
        _ <- store.unit(_.putAll(sources))
        _ <- store.read { u =>
          assertEquals(u.rank(rank, None), expected)
          assertEquals(u.rank(rank.copy(restriction = Some(RankRestriction.of(ids))), None), expected)
        }
      } yield ()
    })
  }

  store.test("restricted Manifest rank reads installed metadata, including a description changed in its own unit") { db =>
    val index = new ClickHouseRetrieval("restricted-manifest", None, 2, None, RetrievalLayout.Manifest)
    val writer = ManifestAuthority("test", None)
    val authority = Some(writer)
    val description = ManifestDescription(Vector.empty, Set("reader"), eligible = true, archived = false, None)
    val pair = ProjectionAttribute(field, AttributeValue("wanted"))
    val piece = InputChunk("installed", "alpha", provenance)
    val progress = StageProgress.append(StageProgress.Empty, piece, None)
    def install(u: RetrievalUnit, id: String): Unit = {
      val life = u.createIncarnation(id, Incarnation.Initial)(true)
      val d = u.beginDescription(DescriptionSpec(id, life, DescriptionTarget.Install("v", None, Set.empty), "prepare", description, 1))
      u.appendDescription(d, 0, Vector(pair))
      val token = u.beginStage(StageSpec(id, life, "v", None, writer, LexicalRule.id, ManifestMode.WordsOnly, 1, d,
        Set.empty, None, None, progress.digest, None))(authority)
      u.stagePart(token, StagePart.Chunks(0, Vector(piece), Vector(None)))(authority)
      assert(u.sealStage(token, progress, 0)(authority).sealedVersion)
      u.installStage(token)(authority)
    }
    val rank = lexical.copy(scope = lexical.scope.copy(filters = Vector(AttributeFilter.Equal(pair.key, pair.value))),
      restriction = Some(RankRestriction.of(List("inside"))))
    val expected = Ranked(List(RankedRef("inside", "v", None, 0, "installed", true, 1L, None, 1.0, 1)), 1L, CountScope.ExactMatches, None, None)
    run(recorded(db, index).use { (store, _) => for {
      _ <- store.unit(install(_, "inside"))
      _ <- store.unit(install(_, "outside"))
      _ <- store.read(u => assertEquals(u.rank(rank, None), expected))
      _ <- store.unit { u =>
        assertEquals(u.rank(rank, None), expected)
        u.describeManifest("inside", u.manifestHead("inside").get, description.copy(audience = Set("another")))
        assertEquals(u.rank(rank, None), expected.copy(refs = Nil, total = 0L))
      }
    } yield () })
  }

  store.test("restricted lookup batches feed one veto and evidence continuation, or refuse a later oversized request whole") { db =>
    val index = new ClickHouseRetrieval("restricted-envelope", Some(profile), 3, None, RankReadLimits.production.copy(answerBytes = 1024))
    val pieceId = "p" * 440
    val head = source("inside", "alpha", Set("reader")).copy(chunks = List.tabulate(3)(i =>
      InputChunk(pieceId + i, if (i == 0) "tunnel" else "alpha", provenance)))
    val wide = Vector.tabulate(16)(i => LexicalRule.compileTerm(Vector("q" * 50000 + i)))
    val offered = Vector.tabulate(96)(i => "missing" + ("x" * 100) + i) :+ head.id
    val rank = lexical.copy(mode = RetrievalMode.Semantic, scope = wideScope(775000), page = RankPage.WholeWindow,
      excluded = wide :+ LexicalRule.compileTerm(Vector("tunnel")), restriction = Some(RankRestriction.of(offered)))
    def lookup(r: WireRequest): Boolean = statement(r).contains(" AS generation FROM ")
    def has(r: WireRequest, name: String): Boolean = r.query.exists(_._1.startsWith(name))
    run(recorded(db, index).use { (store, wire) => for {
      _ <- store.unit(_.put(head))
      claim <- store.unit(_.claim(60, Instant.now()).get)
      _ <- store.unit(_.accept(claim, 0, List.fill(head.chunks.size)(vector)))
      pin <- store.unit(_.publish(claim))
      accepted <- requests(wire)(store.unit { u =>
        u.describe(head.id, head.version, head.attributes, head.audience + "extra", head.eligible, head.archived, head.expiresAt)
        val expected = List(1, 2).map(i => RankedRef(head.id, head.version, Some(pin), i, pieceId + i, false, 0L, Some(0.0), 1.0, i))
        assertEquals(u.rank(rank, Some(vector)), Ranked(expected, 1L, CountScope.CandidateWindow, Some(3L), Some(3L)))
      })
      refused <- requests(wire)(store.unit { u =>
        u.describe(head.id, head.version, head.attributes, head.audience + "attempted", head.eligible, head.archived, head.expiresAt)
        val wideTerm = LexicalRule.compileTerm(Vector("q" * 589000))
        u.rank(rank.copy(excluded = Vector(wideTerm)), Some(vector))
      }.attempt.map {
        case Left(error: RetrievalError) => capacity(error)
        case Left(error) => throw error
        case Right(answer) => fail(s"rank answered despite the request bound: $answer")
      })
    } yield {
      val lookups = accepted.filter(lookup)
      assert(lookups.size >= 2)
      assert(lookups.exists(r => targetBytes(r) >= 1_030_000L && r.contentType.exists(_.startsWith("multipart/"))))
      assert(accepted.exists(r => has(r, "param_frame") && !has(r, "param_rank_veto_") && has(r, "param_rank_word_")))
      assertEquals(accepted.count(has(_, "param_rank_veto_")), 2)
      assert(refused.exists(lookup))
      assert(!refused.exists(r => has(r, "param_frame") || named(r) == "block"))
      assert((accepted ++ refused).forall(r => targetBytes(r) <= RequestLimits.server.lineBytes))
    } })
  }
}
