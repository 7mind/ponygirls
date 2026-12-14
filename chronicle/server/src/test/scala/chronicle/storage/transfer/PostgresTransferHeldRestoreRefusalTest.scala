package chronicle.storage.transfer

import cats.effect.IO
import cats.effect.unsafe.implicits.global
import chronicle.{Admission as _, Fixtures as _, *}
import java.nio.file.{Files, Path}
import java.util.UUID
import scala.concurrent.duration.*
import scala.jdk.CollectionConverters.*
import scala.util.Using
import HeldRestorePreparation.Outcome
import Manifest.*
import PiecesPreparationContract.{Owner, request as input, rows}
import PostgresTransferFenceFixture.{current, owned, uuid}

final class PostgresTransferHeldRestoreRefusalTest extends munit.FunSuite {
  private val CompletedRestore = "a completed held restore refuses source preparation before sealing or target admission"
  // Q619: 6.940 s at suite load 15.07/21.42, 9.584 s at 32.13/49.84, and 11.214 s at 43.34/47.13.
  // Three times 11.214 s rounded up to 15 s gives 45 s for this case only.
  private val completedTimeout = 45.seconds
  private var running = Option.empty[String]
  override def munitTimeout: Duration = if (running.contains(CompletedRestore)) completedTimeout else super.munitTimeout
  override def munitTestTransforms: List[TestTransform] = super.munitTestTransforms :+
    new TestTransform("the held restore case limit",test => test.withBody { () =>
      running = Some(test.name)
      try test.body() finally running = None
    })

  private val bounds = Bounds.Production
  private val direction = List(3d,4d,0d)
  private def run[A](io: IO[A]): A = io.unsafeRunSync()
  private def withBase[A](use: Path => A): A = {
    val path = Files.createTempDirectory("chronicle-held-transfer")
    try use(path) finally Using.resource(Files.walk(path))(_.iterator().asScala.toVector.reverse.foreach(Files.delete))
  }

  private def earlierSpace(work: (PostgresArchive,Config,UUID,api.IngestRequest) => Unit): Unit = owned { f =>
    f.db.initialize()
    val legacy = new PostgresArchive(f.db,f.config) {
      override protected def piecesPreparationLane(lane: PiecesPreparation.CandidateLane): PiecesPreparation.CandidateLane =
        PiecesFillFixture.noPreparation(lane)
      override protected def installPreparedPieces(work: => Unit): Unit = ()
    }
    val source = input(1,None,0)
    val id = legacy.ingest(Owner,source).sessionId
    val claim = legacy.claim(Set(f.config.profile),ClaimScope.Owner(Owner),300).get
    assert(legacy.publishProblems(claim,rows(claim,1,direction)))
    val next = f.config.copy(embedding=f.config.embedding.copy(revision="transfer-held-other-space"))
    Using.resource(new Database(next,IndexProfileCatalog.current(next))) { db =>
      db.initialize()
      work(new PostgresArchive(db,next),next,id,source)
    }
  }

  private def seal(writer: HeldRestoreWriter,id: UUID): Outcome.Prepared = {
    var result = writer.open(id)
    var steps = 0
    while (result.isInstanceOf[Outcome.More] && steps < 100) {
      result = writer.advance(result.asInstanceOf[Outcome.More].cursor,8)
      steps += 1
    }
    result match {
      case prepared: Outcome.Prepared => prepared
      case _ => fail(s"the bounded writer did not produce a sealed restore: $result")
    }
  }

  private def install(lane: PostgresHeldRestoreSwitch,id: UUID): HeldRestoreJournal.Receipt = {
    val receipt = new HeldRestoreSwitch(lane).install(seal(new HeldRestoreWriter(lane.preparation),id))
    lane.read(id,None) { view =>
      assertEquals(view.index.manifestHead(id.toString),Some(receipt.head))
      assertEquals(view.journal.current.flatMap(_.receipt),Some(receipt))
      assertEquals(view.ordinary(PiecesPreparationJournal.Key(id,receipt.binding.source.generation)),Vector.empty)
    }
    receipt
  }

  // The runner owns freeze and sequencing. The fixture supplies only the real preparation entrance, not a seal.
  private def sourceFor(fence: PostgresTransferFence,archive: PostgresArchive,config: Config,base: Path): StoreRetirement =
    new StoreRetirement {
      export fence.{standing,freeze,beginCancel,thaw,retire,terminalEvidence}
      def finishPreparation(decision: TransferTerminal): IO[Unit] =
        PostgresTransferPreparation.finish(fence,decision,base,archive.db.profiles,config.indexingPolicy.defaultEnabled)
      def exporting[A](b: Bounds)(work: ExportView => IO[A]): IO[A] = fence.standing.flatMap {
        case SourceStanding.Frozen(frozen) => work(new ExportView {
          val witness: ExportWitness = ExportWitness.Source(frozen)
          def requireUnchanged: IO[Unit] = fence.readFrozen(frozen)(_ => ())
          def validateClosure: IO[Unit] =
            PostgresTransferPreparation.open(fence,frozen,base,archive.db.profiles,config.indexingPolicy.defaultEnabled,None)
              .use(_.prepareForSeal(b,b))
          def page(kind: Kind,after: Option[Cursor]): IO[Page] = IO(fail("scanned records after preparation"))
          def fileWindow(file: FileId,offset: Long,length: Int): IO[Bytes] = IO(fail("read file after preparation"))
        })
        case _ => IO(fail("runner exported a non-frozen source"))
      }
    }

  private final class ObservedTarget(real: StoreImport) extends StoreImport {
    export real.{standing,exporting,journal,committed,commit,fill,disable,verifyAt,complete,negativeDecision}
    var preflights = 0
    var reservations = 0
    def preflight(r: Reservation,m: SealedManifest,view: ExportView): IO[Admission] =
      IO { preflights += 1 } *> real.preflight(r,m,view)
    def reserve(admission: Admission): IO[TargetStanding] = IO { reservations += 1 } *> real.reserve(admission)
  }

  test(CompletedRestore) {
    earlierSpace { (archive,config,id,_) =>
      val receipt = install(new PostgresHeldRestoreSwitch(archive.db),id)
      val key = installKey(receipt)
      val fence = current(archive.db)
      val active = run(fence.standing).asInstanceOf[SourceStanding.Active]
      withBase { base =>
        run(Fixtures.memory(Fixtures.seed(),Fixtures.Options()).use { pair =>
          val request = FreezeRequest(FreezeId(uuid()),pair.targetId,Placement.Store)
          val observed = new ObservedTarget(pair.target)
          val notices = Vector.newBuilder[StoreMigration.Notice]
          val migrate = new StoreMigration(sourceFor(fence,archive,config,base),observed,None,active.archive,request,bounds,
            IO.pure(false),n => IO { notices += n; () })
          for {
            before <- pair.target.standing(Some(request.id))
            failure <- migrate.run.attempt
            reopened <- pair.reopenTarget
            after <- reopened.standing(Some(request.id))
            linked <- pair.linkedRecords
            standing <- fence.standing
            _ <- IO {
              assert(before.isInstanceOf[TargetStanding.Empty])
              assertEquals(after,before)
              assertEquals(linked,0)
              assertEquals((observed.preflights,observed.reservations),(0,0))
              assert(!notices.result().exists(_.isInstanceOf[StoreMigration.Notice.Sealed]))
              assertEquals(standing.asInstanceOf[SourceStanding.Frozen].witness.request,request)
              failure match {
                case Left(e: TransferFailure) => assertEquals(e,TransferFailure(Refusal.UnrepresentableStaging,Some(Kind.IndexInstallation),Some(rangeOf(key))))
                case Left(other) => throw other
                case Right(_) => fail("the runner did not refuse the installed restore")
              }
            }
          } yield ()
        })
      }
    }
  }

  private def preparedInstallations(archive: PostgresArchive,config: Config): Vector[Record.IndexInstallation] = {
    val fence = current(archive.db)
    val frozen = run(fence.freeze(PostgresTransferFenceFixture.request()))
    withBase { base =>
      run(PostgresTransferPreparation.open(fence,frozen,base,archive.db.profiles,config.indexingPolicy.defaultEnabled,None).use { p =>
        def read(after: Option[Cursor]): IO[Vector[Record.IndexInstallation]] = p.page(Kind.IndexInstallation,after,bounds).flatMap { page =>
          val rows = page.records.collect { case i: Record.IndexInstallation if i.id.namespace == SessionProjection.piecesNamespace => i }
          page.next.fold(IO.pure(rows))(cursor => read(Some(cursor)).map(rows ++ _))
        }
        p.prepareForSeal(bounds,bounds) *> read(None)
      })
    }
  }

  private def installKey(receipt: HeldRestoreJournal.Receipt): Key = {
    val source = receipt.binding.source
    Key(Kind.IndexInstallation,Vector(Part.Text(SessionProjection.piecesNamespace),Part.Id(source.session),
      Part.Subject(IndexSubject.Publication(source.generation)),Part.Text(receipt.head.pin.version)))
  }

  private enum Damage {
    case MissingReceipt, NullReceipt, DifferentPin, DifferentRoot, DifferentPhysicalStage, DifferentAttempt, DifferentEmbeddingDescriptor
  }
  for (damage <- Damage.values) test(s"$damage is not evidence of a completed held restore") {
    earlierSpace { (archive,config,id,_) =>
      val receipt = install(new PostgresHeldRestoreSwitch(archive.db),id)
      val replacement: (String,List[Sql.Param]) = damage match {
        case Damage.MissingReceipt => ("checkpoint=checkpoint - 'receipt'",Nil)
        case Damage.NullReceipt => ("checkpoint=jsonb_set(checkpoint,'{receipt}','null'::jsonb)",Nil)
        case Damage.DifferentPin => ("checkpoint=jsonb_set(checkpoint,'{receipt,1,1}',to_jsonb(?::text))",List(uuid().toString))
        case Damage.DifferentRoot => ("checkpoint=jsonb_set(checkpoint,'{receipt,1,2}',to_jsonb(?::text))",List(uuid().toString))
        case Damage.DifferentPhysicalStage => ("stage_id=?",List(uuid().toString))
        case Damage.DifferentAttempt =>
          val other = uuid()
          ("attempt=?, checkpoint=jsonb_set(checkpoint,'{attempt}',to_jsonb(?::uuid))",List(other,other))
        case Damage.DifferentEmbeddingDescriptor => ("checkpoint=jsonb_set(checkpoint,'{profile,3}','{}'::jsonb)",Nil)
      }
      val (edit,args) = replacement
      archive.db.transaction { c =>
        assertEquals(Sql.exec(c,s"UPDATE ch_held_restore_preparation SET $edit WHERE session_id=? AND attempt=?",
          (args ++ List(id,receipt.at.attempt))*),1)
      }
      assertEquals(intercept[TransferFailure](preparedInstallations(archive,config)),TransferFailure(Refusal.MissingLink,Some(Kind.IndexInstallation)))
    }
  }

  for (sealedStage <- List(false,true)) test(s"uninstalled restore work does not veto preparation (sealed=$sealedStage)") {
    earlierSpace { (archive,config,id,_) =>
      val lane = new PostgresHeldRestoreSwitch(archive.db)
      val writer = new HeldRestoreWriter(lane.preparation)
      if (sealedStage) {
        val h = seal(writer,id)
        lane.read(id,None) { view =>
          assertEquals(view.journal.current,Some(h.row))
          assertEquals(view.index.stageStatus(h.token.stage).installed,None)
        }
      } else {
        var result = writer.open(id)
        var steps = 0
        while (result.isInstanceOf[Outcome.More] && !atProof(result) && steps < 100) {
          result = writer.advance(result.asInstanceOf[Outcome.More].cursor,8)
          steps += 1
        }
        assert(atProof(result))
        lane.read(id,None) { view =>
          assert(view.source.checkpoint().exists(_.done))
          assertEquals(view.journal.current,None)
        }
      }
      assertEquals(preparedInstallations(archive,config),Vector.empty)
    }
  }

  private def atProof(out: Outcome): Boolean = out match {
    case Outcome.More(HeldRestorePreparation.Cursor.Start(_)) => true
    case _ => false
  }

  test("the anchor seeks one keyed row with or without a long restore history") {
    earlierSpace { (archive,_,id,_) =>
      import PostgresFrozenTransferSearchEvidence.{restoreAnchor,RestoreSizing}
      val receipt = install(new PostgresHeldRestoreSwitch(archive.db),id)
      val table = "ch_held_restore_preparation"
      val version = receipt.head.pin.version
      val point: Vector[Sql.Param] = Vector(id,receipt.life.epoch,version)
      val history = 4096
      archive.db.transaction { c =>
        Sql.exec(c,"SET LOCAL enable_seqscan=off")
        Sql.exec(c,"SET LOCAL enable_bitmapscan=off")
        def measure(older: Int): Unit = {
          Sql.exec(c,s"ANALYZE $table")
          val plan = Sql.one(c,s"EXPLAIN (ANALYZE,FORMAT JSON) ${restoreAnchor(table)} $RestoreSizing FROM anchor",
            (point ++ point ++ Vector(version,receipt.head.pin.id))*)(r => chronicle.Wire.parse(r.getString(1))).get
          def nodes(j: io.circe.Json): Vector[io.circe.Json] =
            j +: j.hcursor.get[Vector[io.circe.Json]]("Plans").getOrElse(Vector.empty).flatMap(nodes)
          val visits = nodes(plan.asArray.get.head.hcursor.downField("Plan").focus.get)
            .filter(_.hcursor.get[String]("Relation Name").toOption.contains(table))
          assertEquals(visits.size,1)
          val scan = visits.head.hcursor
          assertEquals(scan.get[String]("Index Name").toOption,Some("ch_held_restore_anchor"))
          val condition = scan.get[String]("Index Cond").toOption.get
          assert(Vector("session_id","epoch","version").forall(condition.contains))
          assertEquals(scan.get[Int]("Actual Loops").toOption,Some(1))
          assertEquals(scan.get[Int]("Actual Rows").toOption,Some(1))
          assertEquals(scan.get[Int]("Rows Removed by Filter").getOrElse(0),0)
          println(s"held restore anchor: history=$older $condition rows=1 filters=0")
        }
        measure(0)
        // Both prior unassigned rows at this version and assigned rows for other versions share the session.
        assertEquals(Sql.exec(c,s"""INSERT INTO $table (session_id,attempt,ordinal,epoch,version,stage_id,checkpoint)
          SELECT ?,gen_random_uuid(),n+1,?,CASE WHEN n%2=0 THEN ? ELSE 'old-'||n::text END,
            CASE WHEN n%2=0 THEN NULL ELSE 'stage-'||n::text END,'{}'::jsonb FROM generate_series(1,?) n""",
          id,receipt.life.epoch,version,history),history)
        measure(history)
      }
    }
  }

  test("an oversized compressed restore checkpoint refuses with the read limit") {
    earlierSpace { (archive,config,id,_) =>
      val receipt = install(new PostgresHeldRestoreSwitch(archive.db),id)
      archive.db.transaction { c =>
        assertEquals(Sql.exec(c,"""UPDATE ch_held_restore_preparation SET checkpoint=
          jsonb_set(checkpoint,'{padding}',to_jsonb(repeat('x',?))) WHERE session_id=? AND attempt=?""",
          3 * BlockBytes,id,receipt.at.attempt),1)
        assert(Sql.one(c,"""SELECT pg_column_compression(checkpoint) IS NOT NULL AND pg_column_size(checkpoint)<?
          FROM ch_held_restore_preparation WHERE session_id=? AND attempt=?""",BlockBytes,id,receipt.at.attempt)(_.getBoolean(1)).contains(true))
      }
      val trace = new PostgresAdapter.FileConnectionStops
      val factory = new ponygirls.runtime.JdbcConnectionFactory {
        def open(url: String,properties: java.util.Properties): java.sql.Connection = {
          require(url == config.jdbcUrl)
          trace.wrap(ponygirls.runtime.JdbcConnectionFactory.driverManager.open(url,properties))
        }
      }
      Using.resource(Database.withFactory(config,archive.db.profiles,factory)) { db =>
        val (refusal,statements) = trace.traceSql(intercept[TransferFailure](preparedInstallations(new PostgresArchive(db,config),config)))
        assertEquals(refusal,TransferFailure(Refusal.Limit,Some(Kind.IndexInstallation)))
        // Preparation can return the preceding head as a prefix and then meet the bad row again.
        // Every encounter must stop at stored-size metadata, without sending a detoasting probe.
        val probes = statements.filter(s => s.contains("ch_held_restore_preparation") && s.contains("FROM anchor"))
        val sizing = probes.filter(_.contains("pg_column_compression(checkpoint)"))
        assert(sizing.nonEmpty)
        assertEquals(probes.size,sizing.size)
      }
    }
  }

  test("a product description refresh leaves the original restore receipt authoritative") {
    earlierSpace { (archive,config,id,_) =>
      import ponygirls.retrieval.{DescriptionSpec, DescriptionTarget, ManifestDescription}
      val receipt = install(new PostgresHeldRestoreSwitch(archive.db),id)
      val now = archive.db.searchUnits.writeJoined { (_,_,pieces,_) =>
        val spec = DescriptionSpec(id.toString,receipt.life,DescriptionTarget.Refresh(receipt.head),"held-transfer-refresh",
          ManifestDescription(Vector.empty,Set.empty,true,false,None),0)
        pieces.applyDescription(pieces.beginDescription(spec))
      }
      assertEquals(now.pin,receipt.head.pin)
      assertNotEquals(now.metadataRevision,receipt.head.metadataRevision)
      assertEquals(intercept[TransferFailure](preparedInstallations(archive,config)),
        TransferFailure(Refusal.UnrepresentableStaging,Some(Kind.IndexInstallation),Some(rangeOf(installKey(receipt)))))
    }
  }

  test("a retained held receipt does not veto the ordinary installation after a detach") {
    earlierSpace { (archive,config,id,source) =>
      val lane = new PostgresHeldRestoreSwitch(archive.db)
      def claim(): Claim = archive.claim(Set(config.profile),ClaimScope.Owner(Owner),300).get
      archive.ingest(Owner,input(1,Some(source.source),1))
      val receipt = install(lane,id)
      val omitted = claim()
      val small = new PostgresArchive(archive.db,config) { override protected def piecesCountLimit: Int = 0 }
      assert(small.publishProblems(omitted,rows(omitted,1,direction)))
      val omittedKey = PiecesPreparationJournal.Key(id,archive.session(Owner,id).view.generationId.get)
      val reconcile = new PostgresHeldOmissionReconcile(archive.db)
      assert(reconcile.settle(omittedKey).isInstanceOf[HeldOmissionReconcile.Outcome.Settled])
      archive.ingest(Owner,input(1,Some(omitted.snapshot.source),omitted.revision))
      val successor = claim()
      assert(archive.publishProblems(successor,rows(successor,1,direction)))
      val generation = archive.session(Owner,id).view.generationId.get
      val pin = lane.read(id,None) { view =>
        assertEquals(view.journal.current.flatMap(_.receipt),Some(receipt))
        val pin = view.index.manifestHead(id.toString).get.pin
        assertNotEquals(pin,receipt.head.pin)
        assertEquals(view.ordinary(PiecesPreparationJournal.Key(id,generation)).last.receipt,Some(PiecesPreparationJournal.Receipt.Installed(pin)))
        pin
      }
      val installations = preparedInstallations(archive,config)
      assertEquals(installations.map(_.id),Vector(IndexId(SessionProjection.piecesNamespace,id,IndexSubject.Publication(generation),pin.version)))
    }
  }
}
