package ponygirls.retrieval.clickhouse

import cats.effect.IO
import java.nio.charset.StandardCharsets.UTF_8
import java.util.UUID
import ponygirls.clickhouse.*
import ponygirls.retrieval.*
import ponygirls.retrieval.contract.ControlledFixtures.{profile, provenance, query as readQuery, vector}
import ponygirls.retrieval.lexical.LexicalRule
import scala.concurrent.duration.*
import scala.util.Using

final class ClickHouseManifestCollectionTablesSuite extends ServerSuite with SentStatements {
  private val Source = "session"
  private val Owners = Set("owner")
  private val Authority = Some(ManifestAuthority("build", Some("run")))
  private val Metadata = ManifestDescription(Vector.empty, Set("reader"), eligible = true, archived = false, None)
  private val Other = StagedTable("other_collection", List(StagedColumn.Text("body")), List(StageNames.s1("other.head")))
  private val CatalogField = "manifest_tables"

  private def manifest(namespace: String, configured: Option[RetrievalProfile]): ClickHouseRetrieval =
    new ClickHouseRetrieval(namespace, configured, ClickHouseRetrieval.CandidatesPerLeg, None, RetrievalLayout.Manifest)

  private def clock(db: TestDatabase): Long = db.rows("SELECT toUnixTimestamp64Milli(now64(3)) AS stamp").head.whole("stamp")
  private def opened(stage: String): Long = stage.takeWhile(_ != '-').toLong
  private def count(db: TestDatabase, table: StagedTable, stage: String): Long =
    db.rows(s"SELECT count() AS rows FROM ${table.name} WHERE stage = '$stage'").head.whole("rows")

  private type Stages = List[(StagedTable, String)]
  // Only unnamed fixture rows are backdated. The carried and held rows use the actual stage clock.
  private def orphans(db: TestDatabase, tables: List[StagedTable]): Stages = {
    val stamp = clock(db) - (CollectionLimits.production.stagingHorizon * 3).toMillis
    tables.map { table =>
      val stage = f"$stamp%013d-${UUID.randomUUID()}"
      db.command(s"INSERT INTO ${table.name} (namespace, source, stage, ordinal) VALUES ('fixture', 'orphan', '$stage', 0)")
      table -> stage
    }
  }
  private def counts(db: TestDatabase, stages: Stages): List[Long] = stages.map((table, stage) => count(db, table, stage))
  private def targets(engine: ClickHouseEngine, bindings: ClickHouseRetrieval*): IO[List[StagedTable]] =
    engine.read(ManifestCollectionTables.in(_, bindings.toList))
  private def pass(engine: ClickHouseEngine, bindings: ClickHouseRetrieval*): IO[Collected] =
    targets(engine, bindings*).flatMap(tables => engine.collect(Other :: tables))

  private def snapshot(db: TestDatabase, stages: Stages): (Long, Vector[(Long, Long, String)], List[Long]) = (
    db.rows("SELECT max(seq) AS head FROM control").head.whole("head"),
    db.rows("SELECT seq, n1, s2 FROM control WHERE kind = 'engine.floor' ORDER BY seq").map(r => (r.whole("seq"), r.whole("n1"), r.text("s2"))),
    counts(db, stages))

  private def refused(db: TestDatabase, wire: RecordingWire, stages: Stages)(work: IO[Collected]): IO[Throwable] = for {
    before <- IO.blocking(snapshot(db, stages))
    sent <- IO(wire.requests.size)
    result <- work.attempt
    after <- IO.blocking(snapshot(db, stages))
  } yield {
    assertEquals(before._3, List.fill(stages.size)(1L))
    val cutoff = clock(db) - (CollectionLimits.production.stagingHorizon * 2).toMillis
    assert(stages.forall((_, stage) => cutoff > opened(stage)))
    assertEquals(after, before)
    assert(!wire.requests.drop(sent).map(statement).exists(sql => sql.startsWith("ALTER TABLE ") || sql.startsWith("INSERT INTO control ")))
    result.swap.toOption.getOrElse(fail("physical collection was not refused"))
  }

  private final class CatalogWire(upstream: Wire) extends Wire {
    @volatile var fault: Option[WireRequest => String] = None
    @volatile var observed: Vector[WireAnswer] = Vector.empty
    def send(request: WireRequest): WireAnswer = {
      val sql = statement(request)
      if (!sql.contains("FROM system.tables") || !sql.contains(s"AS $CatalogField")) upstream.send(request)
      else {
        val sent = fault.fold(request) { replacement =>
          val text = replacement(request) + " FORMAT JSONEachRow"
          request.copy(query = request.query.filterNot(_._1 == "query"), body = text.getBytes(UTF_8), contentType = None)
        }
        val start = System.nanoTime()
        val answer = upstream.send(sent)
        observed :+= answer
        println(s"Manifest catalogue: ${answer.body.length} bytes, ${(System.nanoTime() - start).nanos.toMillis} ms, " +
          s"bound ${request.most}, status ${answer.status}, beyond ${answer.beyond}")
        answer
      }
    }
  }

  private def unavailable(error: Throwable): Unit = error match {
    case failure: ClickHouseFailure => assertEquals(failure.kind, ClickHouseFailure.Kind.Unavailable)
    case _ => fail(s"expected a store-unavailable refusal, got ${error.getClass.getName}")
  }

  private def chunk(id: String): InputChunk = InputChunk(id, s"alpha $id", provenance)
  private def spec(unit: RetrievalUnit, version: String, mode: ManifestMode, progress: StageProgress, parent: Option[ManifestPin]): StageSpec = {
    val life = unit.incarnation(Source)
    val expected = unit.manifestHead(Source)
    val draft = unit.beginDescription(DescriptionSpec(Source, life, DescriptionTarget.Install(version, expected, Owners), version, Metadata, 0))
    StageSpec(Source, life, version, expected, Authority.get, LexicalRule.id, mode, progress.next, draft, Owners, None, parent, progress.digest, None)
  }
  private final case class Published(token: StageToken, held: HeldPublication)
  private def publish(index: ClickHouseRetrieval, store: RetrievalStore, version: String, pieces: Vector[(InputChunk, List[Double])],
    carried: Option[(ManifestPin, Int)]): IO[Published] = {
    val mode: ManifestMode.Vectors = ManifestMode.Vectors(index.profile.get, ManifestVectorForm.Float32)
    val progress = pieces.foldLeft(StageProgress.Empty) { case (p, (chunk, values)) => StageProgress.append(p, chunk, Some(values)) }
    val part = carried.fold[StagePart](StagePart.Chunks(0, pieces.map(_._1), pieces.map(p => Some(p._2)))) {
      case (_, first) => StagePart.Carried(0, pieces.size, first)
    }
    for {
      token <- store.unit(u => u.beginStage(spec(u, version, mode, progress, carried.map(_._1)))(Authority))
      appended <- store.unit(_.stagePart(token, part)(Authority))
      _ <- IO(assertEquals(appended, progress))
      sealedStage <- store.unit(_.sealStage(token, progress, 0)(Authority))
      _ <- IO(assert(sealedStage.sealedVersion))
      pin <- store.unit(_.installStage(token)(Authority))
    } yield Published(token, HeldPublication(index.namespace, Source, token.incarnation, pin, Owners, None, LexicalRule.id, mode, progress.next, progress.digest))
  }

  private def restore(index: ClickHouseRetrieval, store: RetrievalStore, piece: RestorePiece): IO[Published] = {
    val progress = HeldProgress.append(StageProgress.Empty, piece)
    val origin = HeldPublication("legacy", Source, Incarnation(0L, true), ManifestPin("exported", "immutable-pin"), Owners, None,
      LexicalRule.id, ManifestMode.Vectors(profile, ManifestVectorForm.Float32), progress.next, progress.digest)
    for {
      request <- store.unit(u => RestoreSpec(spec(u, "held", ManifestMode.WordsOnly, progress, None), origin, "owned-export"))
      proof: HeldProof = _ == HeldAccess.Import(request)
      token <- store.unit(_.beginRestore(request)(Authority, proof))
      appended <- store.unit(_.restorePart(token, RestorePart.Chunks(0, Vector(piece)))(Authority, proof))
      _ <- IO(assertEquals(appended, progress))
      sealedStage <- store.unit(_.sealRestore(token, progress, 0)(Authority, proof))
      _ <- IO(assert(sealedStage.sealedVersion))
      pin <- store.unit(_.restore(token)(Authority, proof))
    } yield Published(token.stage, origin.copy(namespace = index.namespace, incarnation = token.stage.incarnation, pin = pin))
  }

  private def drain(store: RetrievalStore): IO[Unit] = {
    def step(cursor: Long, left: Int): IO[Unit] = store.unit(_.collectManifest(cursor)).flatMap { result =>
      if (!result.progressed) IO.unit
      else if (left == 1) IO(fail("logical collection did not reach idle"))
      else step(result.next, left - 1)
    }
    store.read(_.collectionCheckpoint).flatMap(step(_, 32))
  }
  private def rangeKey(index: ClickHouseRetrieval, token: StageToken): String =
    s"${index.statements.key(Names.base64(token.source))}/${ManifestWire.number(token.incarnation.epoch)}/${ManifestWire.indexed(token.id)}/${ManifestWire.digit(0)}"
  private def range(engine: ClickHouseEngine, key: String): IO[Option[Row]] = engine.read(_.get(ManifestRows.Range, key))
  private def rawRanges(db: TestDatabase, key: String): Long =
    db.rows(s"SELECT count() AS rows FROM control WHERE kind = '${ManifestRows.Range}' AND key = '$key'").head.whole("rows")
  private def exported(store: RetrievalStore, held: HeldPublication): IO[PublishedVectors] =
    store.read(_.publishedVectors(held.source, held.pin, 0, held.chunkCount, ReadDeadline.StoreDefault)(_ == HeldAccess.Export(held)))
  private def bits(vector: List[Double]): List[Long] = vector.map(java.lang.Double.doubleToRawLongBits)

  store.test("a Manifest pass deletes old unnamed stages in the fixed, historical and pre-created tables, not lookalikes") { db =>
    val index = manifest("collection", Some(profile))
    val oldProfile = profile.copy(space = profile.space.copy(dimensions = profile.space.dimensions + 1))
    val formerly = manifest(index.namespace, Some(oldProfile))
    val second = manifest("profileless-peer", None)
    val historical = formerly.vectors.get
    val unused = Vectors.maxDimensions
    val precreated = Names.manifestVectors(unused)
    val lookalike = precreated.copy(name = precreated.name.stripSuffix(unused.toString) + "0" + unused)
    val overflow = precreated.copy(name = precreated.name.stripSuffix(unused.toString) + (unused.toLong + (1L << Integer.SIZE)))
    val foreign = Names.manifestVectors(oldProfile.space.dimensions + 1)
    val swept = List(Other, Names.ManifestChunks, Names.HeldVectors, historical, precreated)
    val kept = List(lookalike, overflow)
    val wire = new CatalogWire(db.wire())
    Using.resource(new TestDatabase(db.server)) { neighbour =>
      neighbour.command(foreign.create)
      val unseen = orphans(neighbour, List(foreign))
      run(Engines.over(db, Engines.Units, wire).use { engine =>
        val prior = formerly.units(engine)
        for {
          _ <- engine.createTables(index.tables ++ List(historical, precreated, lookalike, overflow, Other))
          _ <- prior.unit(_.createIncarnation(Source, Incarnation.Initial)(true))
          _ <- publish(formerly, prior, "old-profile", Vector(chunk("old") -> (vector :+ 0.0)), None)
          _ <- index.migrate(engine)
          _ <- second.migrate(engine)
          direct <- engine.read(CollectionTables.in(_, index.namespace)).attempt
          sentinels <- IO.blocking(orphans(db, swept ++ kept))
          _ <- IO.blocking(assertEquals(counts(db, sentinels), List.fill(sentinels.size)(1L)))
          result <- pass(engine, index, second)
          rows <- IO.blocking(counts(db, sentinels))
        } yield {
          assert(direct.swap.toOption.exists(_.isInstanceOf[IllegalStateException]))
          assert(sentinels.forall((_, stage) => result.stageFloor > opened(stage)))
          assertEquals(rows, List.fill(swept.size)(0L) ++ List.fill(kept.size)(1L))
          assertEquals(counts(neighbour, unseen), List(1L))
          assertEquals(wire.observed.size, 1)
        }
      })
    }
  }

  store.test("the physical pass keeps carried slices and held restores past the stage floor after retiring the ancestor") { db =>
    val index = manifest("pieces", Some(profile))
    val parking = manifest("parking", None)
    val horizon = 4.seconds
    val config = Engines.collecting(db, 2.seconds, horizon, horizon)
    val leaf = chunk("carried")
    val carriedVector = List(0.0, 0.5, 0.75)
    val heldPiece = RestorePiece(chunk("held"), HeldOrdinal.Legacy(None), Some(List(0.123456789f.toDouble, -0.0, 1e-20f.toDouble)))
    run(ClickHouseEngine.resource(config).use { engine =>
      val serving = index.units(engine)
      val held = parking.units(engine)
      def readback(child: HeldPublication, parked: HeldPublication) = for {
        sample <- serving.read(_.manifestPieces(Source, child.pin, 0, 1))
        hits <- serving.read(_.search(readQuery(RetrievalMode.Semantic), Some(carriedVector)).hits.map(_.chunk))
        carried <- exported(serving, child)
        restored <- exported(held, parked)
      } yield (sample, hits, carried.pieces.map(p => p.chunkId -> bits(p.components)), restored.pieces.map(p => (p.chunkId, p.ordinal, bits(p.components))))
      for {
        _ <- engine.createTables(index.tables :+ Other)
        _ <- serving.unit(_.createIncarnation(Source, Incarnation.Initial)(true))
        _ <- held.unit(_.createIncarnation(Source, Incarnation.Initial)(true))
        parent <- publish(index, serving, "parent", Vector(chunk("omitted") -> vector, leaf -> carriedVector), None)
        key = rangeKey(index, parent.token)
        origin <- range(engine, key).map(_.get)
        child <- publish(index, serving, "child", Vector(leaf -> carriedVector), Some(parent.held.pin -> 1))
        parked <- restore(parking, held, heldPiece)
        heldRange <- range(engine, rangeKey(parking, parked.token)).map(_.get)
        _ <- drain(serving)
        retired <- range(engine, key)
        _ <- IO.blocking { assertEquals(retired, None); assert(rawRanges(db, key) > 0) }
        named = List(Names.ManifestChunks -> origin.columns.s1, index.vectors.get -> origin.columns.s2,
          Names.ManifestChunks -> heldRange.columns.s1, Names.HeldVectors -> heldRange.columns.s2)
        sentinels <- IO.blocking(orphans(db, named.map(_._1).distinct))
        before <- readback(child.held, parked.held)
        _ <- IO.blocking {
          assertEquals(counts(db, named), List(2L, 2L, 1L, 1L))
          assertEquals(counts(db, sentinels), List.fill(sentinels.size)(1L))
          assertEquals(before._1.map(p => (p.ordinal, p.chunkId, p.hasVector)), Vector((0, leaf.id, true)))
          assertEquals(before._2, List(leaf))
          assertEquals(before._3, Vector(leaf.id -> bits(carriedVector)))
          assertEquals(before._4, Vector((heldPiece.chunk.id, heldPiece.ordinal, bits(heldPiece.components.get))))
        }
        _ <- IO.sleep(horizon * 2 + 1.second)
        result <- pass(engine, index, parking)
        after <- readback(child.held, parked.held)
      } yield {
        assert(named.forall((_, stage) => result.stageFloor > opened(stage)))
        assertEquals(rawRanges(db, key), 0L)
        assertEquals(counts(db, named), List(2L, 2L, 1L, 1L))
        assertEquals(counts(db, sentinels), List.fill(sentinels.size)(0L))
        assertEquals(after, before)
      }
    })
  }

  store.test("the ordinary service role sees its own pre-created dimension; a missing delete grant writes neither floor") { db =>
    val index = manifest("restricted", Some(profile))
    val precreated = Names.manifestVectors(profile.space.dimensions + 1)
    val user = "collection_test_" + UUID.randomUUID().toString.replace("-", "")
    db.command(s"CREATE USER $user IDENTIFIED WITH no_password")
    try {
      db.command(s"GRANT SELECT, INSERT, CREATE TABLE ON ${db.name}.*, TABLE ENGINE ON Join, TABLE ENGINE ON MergeTree TO $user")
      val config = Engines.config(db, Engines.Units)
      Using.resource(HttpWire(db.endpoint.copy(user = user, passwordFile = None), config.connectTimeout, config.maxAnswerBytes)) { http =>
        val catalog = new CatalogWire(http)
        val wire = new RecordingWire(catalog)
        run(Engines.over(db, Engines.Units, wire).use { engine =>
          val regular = Other :: index.tables
          for {
            _ <- engine.createTables(precreated :: regular)
            _ <- index.migrate(engine)
            visible <- targets(engine, index)
            _ <- IO(assert(visible.contains(precreated)))
            sentinels <- IO.blocking {
              val grants = ("control" :: regular.map(_.name)).map(name => s"ALTER DELETE ON ${db.name}.$name") :+ "SELECT ON system.mutations"
              db.command(s"GRANT ${grants.mkString(", ")} TO $user")
              orphans(db, precreated :: regular)
            }
            failure <- refused(db, wire, sentinels)(pass(engine, index))
          } yield failure match {
            case denied: CollectionNotPermitted => assertEquals(denied.missing, List(s"ALTER DELETE ON ${db.name}.${precreated.name}"))
            case other => fail(s"expected a collection grant refusal, got ${other.getClass.getName}")
          }
        })
      }
    } finally db.command(s"DROP USER $user")
  }

  store.test("a configured width missing after startup refuses the whole pass") { db =>
    val index = manifest("missing", Some(profile))
    val active = index.vectors.get
    val wire = new RecordingWire(db.wire())
    run(Engines.over(db, Engines.Units, wire).use { engine =>
      for {
        _ <- engine.createTables(index.tables :+ Other)
        _ <- index.migrate(engine)
        sentinels <- IO.blocking {
          db.command(s"DROP TABLE ${active.name} SYNC")
          orphans(db, Other :: index.tables.filterNot(_ == active))
        }
        failure <- refused(db, wire, sentinels)(pass(engine, index))
      } yield unavailable(failure)
    })
  }

  store.test("a Direct lexical binding under the second namespace refuses the whole Manifest pass") { db =>
    val left = manifest("laid-out", None)
    val other = new ClickHouseRetrieval("direct", None, ClickHouseRetrieval.CandidatesPerLeg, None)
    val wire = new RecordingWire(db.wire())
    run(Engines.over(db, Engines.Units, wire).use { engine =>
      for {
        _ <- engine.createTables(left.tables ++ other.tables :+ Other)
        _ <- left.migrate(engine)
        _ <- other.migrate(engine)
        sentinels <- IO.blocking(orphans(db, Other :: left.tables))
        failure <- refused(db, wire, sentinels)(pass(engine, left, manifest(other.namespace, None)))
      } yield failure match {
        case error: RetrievalError => assertEquals(error.code, "config")
        case other => fail(s"expected a configuration refusal, got ${other.getClass.getName}")
      }
    })
  }

  store.test("an empty width set still collects the fixed Manifest tables") { db =>
    val index = manifest("profileless", None)
    val catalog = new CatalogWire(db.wire())
    run(Engines.over(db, Engines.Units, catalog).use { engine =>
      for {
        _ <- engine.createTables(index.tables :+ Other)
        _ <- index.migrate(engine)
        sentinels <- IO.blocking(orphans(db, index.tables))
        _ <- IO.blocking(assertEquals(counts(db, sentinels), List.fill(sentinels.size)(1L)))
        result <- pass(engine, index)
        rows <- IO.blocking(counts(db, sentinels))
      } yield {
        assert(sentinels.forall((_, stage) => result.stageFloor > opened(stage)))
        assertEquals(rows, List.fill(sentinels.size)(0L))
      }
    })
  }

  private val faults: List[(String, WireRequest => String, WireAnswer => Boolean)] = List(
    ("failed", _ => s"SELECT throwIf(1) AS $CatalogField", a => a.exceptionCode.nonEmpty),
    ("missing", _ => s"SELECT ['unused'] AS $CatalogField WHERE 0", a => a.status == 200 && a.body.isEmpty && !a.beyond),
    ("malformed", _ => s"SELECT 1 AS $CatalogField", a => a.status == 200 && a.body.nonEmpty && !a.beyond),
    ("out-of-domain", _ => {
      val invalid = Names.manifestVectors(Vectors.maxDimensions + 1)
      val names = (List(Names.ManifestChunks, Names.HeldVectors, Names.manifestVectors(profile.space.dimensions), invalid)).map(t => s"'${t.name}'").mkString(", ")
      s"SELECT [$names] AS $CatalogField"
    }, a => a.status == 200 && a.body.nonEmpty && !a.beyond),
    ("over the wire bound", r => {
      val block = "x" * 1024
      s"SELECT [] AS $CatalogField, repeat('$block', ${r.most.get / block.length + 1}) AS ballast"
    }, _.beyond))

  faults.foreach { (label, query, observed) =>
    store.test(s"a $label catalogue answer refuses before either floor and any delete") { db =>
      val index = manifest("faulted-catalogue", Some(profile))
      val catalog = new CatalogWire(db.wire())
      val wire = new RecordingWire(catalog)
      run(Engines.over(db, Engines.Units, wire).use { engine =>
        for {
          _ <- engine.createTables(index.tables :+ Other)
          _ <- index.migrate(engine)
          sentinels <- IO.blocking(orphans(db, Other :: index.tables))
          _ <- IO { catalog.fault = Some(query) }
          failure <- refused(db, wire, sentinels)(pass(engine, index))
        } yield {
          unavailable(failure)
          assertEquals(catalog.observed.size, 1)
          assert(observed(catalog.observed.head))
        }
      })
    }
  }
}
