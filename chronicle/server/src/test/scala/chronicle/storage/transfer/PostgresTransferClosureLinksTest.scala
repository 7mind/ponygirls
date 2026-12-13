package chronicle.storage.transfer

import cats.effect.IO
import cats.effect.unsafe.implicits.global
import chronicle.*
import chronicle.storage.files.{DiskByteFixture, Shard}
import chronicle.storage.transfer.Manifest.*
import java.util.UUID
import scala.util.Using
import scala.concurrent.duration.*

final class PostgresTransferClosureLinksTest extends munit.FunSuite {
  import PostgresTransferFenceFixture.*
  import PostgresTransferClosureRead.checked

  // Q619: completed seconds @ one-minute load at suite start. “cut” means the run timed out;
  // “refused early” means the earlier candidate never got through the whole case.
  private val HeldFreeze = "freeze carries publications, not stale proofs or a sealed handoff that is uninstalled"
  private val Accounts = "account continuations close after the last actual key under two bounds and refuse a different issuer"
  private val Bindings = "equal count does not hide a different stored revision binding or a late omitted receipt"
  private val RetryableDonor = "a current failed donor at the head is still retryable"
  private val UnkeyedDonor = "a single-space annotation reference requires a content-keyed donor"
  private val DonorOutput = "an ended annotation donor may have a different input hash, but must have the recorded output"
  private val FlatStage = "queued flat links cross, private lineage staging does not, and a retained pin cannot name either stage"
  private val TerminalCut = "terminal stores preserve the committed receipt and the retained part of an aborted attempt"
  private val RebuildHolder = "a reused head job cannot carry a reference relocated to its confirmed rebuild run"
  private val measured = Map(
    // 28.827@69.07, 25.090@50.95, 28.419@66.57; cut 34.799@69.64, 33.124@70.45; deliberate 1ms probe 31.534@63.88.
    // Earlier candidates refused early: 21.645@74.20, 19.368@72.39, 23.027@75.87, 25.302@79.48.
    HeldFreeze -> 90.seconds,
    // 11.026@69.07, 10.275@50.95, 13.194@69.64, 12.514@66.57, 15.944@70.45, 12.495@63.88; refused early 7.849@79.48.
    Accounts -> 60.seconds,
    // 10.900@79.48, 11.561@69.07, 10.745@50.95, 16.808@69.64, 14.644@66.57, 15.136@70.45, 15.379@63.88.
    Bindings -> 60.seconds,
    // 8.855@70.45, 10.557@63.88.
    RetryableDonor -> 45.seconds,
    // 9.740@70.45, 12.149@63.88.
    UnkeyedDonor -> 45.seconds,
    // 18.315@70.45, 20.075@63.88. Before separating the independent donor faults: 25.300@79.48, 25.801@69.07,
    // 27.153@50.95; cut 58.112@69.64 and 39.311@66.57; refused early 11.973@72.39 and 12.188@75.87.
    DonorOutput -> 75.seconds,
    // 11.694@69.07, 11.618@50.95, 29.309@69.64, 25.863@66.57, 26.603@70.45, 25.039@63.88.
    FlatStage -> 90.seconds,
    // 8.302@50.95, 27.350@69.64, 23.686@66.57, 25.979@70.45, 23.767@63.88.
    TerminalCut -> 90.seconds,
    // 13.744@66.57 (reproduced acceptance), 12.533@70.45, 9.652@63.88; cut 35.016@69.64.
    RebuildHolder -> 45.seconds)
  @volatile private var running = Option.empty[String]
  override def munitTimeout: Duration =
    running.flatMap(measured.get).getOrElse(super.munitTimeout)
  override def munitTestTransforms: List[TestTransform] = super.munitTestTransforms :+
    new TestTransform("measured bound of the running case", test => test.withBody { () =>
      running = Some(test.name)
      try test.body() finally running = None
    })

  private def refusal(code: Refusal)(result: IO[?]): Unit =
    assertEquals(intercept[TransferFailure](result.unsafeRunSync()).code,code)

  private def preparedLinks[A](fence: PostgresTransferFence, frozen: Frozen, db: Database, config: Config)
    (work: PostgresTransferPreparation => A): A = preparedWithRoot(fence,frozen,db,config,None)(work)

  private def preparedWithRoot[A](fence: PostgresTransferFence, frozen: Frozen, db: Database, config: Config,
    root: Option[PostgresTransferPreparation.RootBorrow])(work: PostgresTransferPreparation => A): A = DiskByteFixture.fresh { directory =>
      PostgresTransferPreparation.open(fence,frozen,directory,db.profiles,config.indexingPolicy.defaultEnabled,root).use { prepared =>
        prepared.prepareForSeal(Bounds.Production,Bounds.Production) *> IO.blocking(work(prepared))
      }.unsafeRunSync()
    }

  test("a real foreign filesystem borrow cannot answer an empty range") {
    owned { f =>
      f.db.initialize()
      val SourceStanding.Active(archive) = current(f.db).standing.unsafeRunSync(): @unchecked
      DiskByteFixture.unbound { local => DiskByteFixture.unbound { other =>
        val binding = local.reserve().copy(archive=archive); local.adopt(binding)
        val foreign = other.reserve().copy(archive=archive); other.adopt(foreign)
        val placement = Placement.Files(binding)
        val fence = current(f.db,stored.copy(placement=placement))
        val frozen = fence.freeze(request(placement)).unsafeRunSync()
        for ((disk,bound) <- List(local -> binding,other -> foreign)) Using.resource(disk.openExclusive(bound)) { bytes =>
          val borrow = PostgresTransferPreparation.RootBorrow(PostgresFrozenTransferArchiveFiles.RootBytes(bound,bytes),
            IO.blocking { bytes.candidates(Shard(0),None,1); () })
          if (disk == local) {
            val eof = checked(fence,frozen,Some(borrow))(s => Sql.one(s.connection,s"SELECT id FROM ONLY ${s.table("ch_groups")} LIMIT 1")(_.getObject(1)))
            assertEquals(eof.unsafeRunSync(),None)
          } else refusal(Refusal.RootAuthority)(checked(fence,frozen,Some(borrow))(_ => fail("the foreign root opened a read")))
        }
      }}
    }
  }

  test("cancellation between checked ranges cannot prove exhaustion") {
    owned { f =>
      f.db.initialize()
      val fence = current(f.db)
      val frozen = fence.freeze(request()).unsafeRunSync()
      val first = checked(fence,frozen,None)(s => Sql.one(s.connection,s"SELECT revision FROM ONLY ${s.table("ch_security_epoch")}")(_.getLong(1)))
      assert(first.unsafeRunSync().nonEmpty)
      val different = frozen.copy(request=frozen.request.copy(successor=frozen.request.successor.copy(instance=uuid())))
      refusal(Refusal.SourceChanged)(checked(fence,different,None)(_ => fail("a different destination opened a read")))
      val end = checked(fence,frozen,None)(s => Sql.one(s.connection,s"SELECT revision FROM ONLY ${s.table("ch_security_epoch")} WHERE singleton>?",true)(_.getLong(1)))
      fence.beginCancel(frozen.request.id).unsafeRunSync()
      refusal(Refusal.SourceChanged)(end)
    }
  }

  test(HeldFreeze) {
    import PiecesPreparationContract.{Owner, claim, rows, request as ingestRequest}
    import HeldPiecesProof.{Outcome as ProofOutcome}
    import HeldRestorePreparation.Outcome
    val config = PiecesCarryFixture.config
    val next = config.copy(embedding=config.embedding.copy(revision="closure-held-next-space"))
    PostgresPiecesPreparationFixture.use(config,SpaceForm.Piece) { fixture =>
      val ids = Vector.fill(9) {
        val id = fixture.archive.ingest(Owner,ingestRequest(1,None,0)).sessionId
        val job = claim(fixture,config)
        assertEquals(job.sessionId,id)
        assert(fixture.withoutPreparation(fixture.archive.publishProblems(job,rows(job,3,List(0.625,-0.75,0.0)))))
        id
      }.sortBy(_.toString)
      val archive = fixture.startTransitionProfile(next)._1.asInstanceOf[PostgresArchive]
      val db = archive.db
      val proof = new PostgresHeldPiecesProof(db).producer
      fixture.indexing(true)
      val initial = ids.map(id => proof.open(id).asInstanceOf[ProofOutcome.More].cursor)
      fixture.indexing(false)
      initial.foreach(cursor => assertEquals(proof.advance(cursor,1),ProofOutcome.Stale))
      val lane = new PostgresHeldRestorePreparation(db)
      val writer = new HeldRestoreWriter(lane)
      val last = ids.last
      var outcome = writer.open(last)
      var steps = 0
      while (outcome.isInstanceOf[Outcome.More] && steps < 128) {
        outcome = writer.advance(outcome.asInstanceOf[Outcome.More].cursor,16)
        steps += 1
      }
      val prepared = outcome.asInstanceOf[Outcome.Prepared]
      assertEquals(writer.open(last),prepared)
      assertEquals(fixture.readIndex((i,_) => i.manifestHead(last.toString)),None)
      db.transaction { c =>
        Sql.exec(c,"LOCK TABLE ONLY ch_held_pieces_proof, ONLY ch_sources IN ACCESS EXCLUSIVE MODE")
        Sql.exec(c,"SET LOCAL enable_seqscan=off")
        Sql.exec(c,"SET LOCAL enable_bitmapscan=off")
        Sql.exec(c,"SET LOCAL enable_sort=off")
        val coarse = """SELECT p.session_id FROM ONLY ch_held_pieces_proof p
          WHERE p.omission IS NULL AND p.generation=(SELECT s.published FROM ONLY ch_sources s WHERE s.id=p.session_id AND NOT s.tombstone)
          ORDER BY p.session_id"""
        assertEquals(Sql.rows(c,coarse)(_.getObject(1,classOf[java.util.UUID])).toVector,ids)
        val plan = Sql.rows(c,s"EXPLAIN (ANALYZE, BUFFERS) $coarse")(_.getString(1))
        println(s"same-generation stale prefix of ${ids.size-1}; last has product sealed/uninstalled restore\n${plan.mkString("\n")}")
      }
      val fence = current(db)
      val freeze = request()
      val frozen = fence.freeze(freeze).unsafeRunSync()
      try {
        preparedLinks(fence,frozen,db,next) { prepared =>
          PostgresTransferClosureLinks.check(fence,frozen,None,prepared,Bounds.Production).unsafeRunSync()
          assertEquals(prepared.page(Kind.StagedGeneration,None,Bounds.Production).unsafeRunSync().records,Vector.empty)
        }
        val error = intercept[StorageFailure] {
          lane.unit(last,false)(scope => writer.withPrepared(scope,prepared) { (proof,authority) =>
            scope.index.restore(prepared.token)(authority(),proof)
          })
        }
        assertEquals(error.state,Some(PostgresTransferFence.GuardState))
        assertEquals(fixture.readIndex((i,_) => i.manifestHead(last.toString)),None)
      } finally {
        val cancelling = fence.beginCancel(frozen.request.id).unsafeRunSync()
        fence.thaw(cancelling,negative(cancelling),None).unsafeRunSync()
      }
      assertEquals(writer.open(last),prepared)
      fixture.indexing(true)
      assertEquals(writer.advance(HeldRestorePreparation.Cursor.Preparing(prepared.row.cursor),1),Outcome.Stale)
    }
  }

  private val one = Bounds(1,Bounds.Production.bytes)
  private val several = Bounds(9,Bounds.Production.bytes)
  private def records(p: PostgresTransferPreparation, kind: Kind, b: Bounds): Vector[Record] = {
    def loop(at: Option[Cursor], acc: Vector[Record]): IO[Vector[Record]] =
      p.page(kind,at,b).flatMap(page => page.next.fold(IO.pure(acc ++ page.records))(next => loop(Some(next),acc ++ page.records)))
    loop(None,Vector.empty).unsafeRunSync()
  }
  private def checkWith(fence: PostgresTransferFence, frozen: Frozen, prepared: PostgresTransferPreparation, bounds: Bounds)
    (change: (Kind,Option[Cursor],Page) => Page): IO[Unit] =
    PostgresTransferClosureLinks.checkPages(fence,frozen,None,
      (kind,after,b) => prepared.page(kind,after,b).map(change(kind,after,_)),bounds)
  private def thaw(fence: PostgresTransferFence, frozen: Frozen): Unit = {
    val cancelling = fence.beginCancel(frozen.request.id).unsafeRunSync()
    fence.thaw(cancelling,negative(cancelling),None).unsafeRunSync()
  }

  test(Accounts) {
    import chronicle.api.{ClientEnvelope,Operation,Result,Scope}
    import ponygirls.auth.{IndexingChoice,IndexingPreferenceSql,IndexingService}
    owned { f =>
      val enabled = AccountFixtures.switchedOn(f.config)
      val config = enabled.copy(accounts=enabled.accounts.map(a => a.copy(enrollment=a.enrollment.copy(enabled=true))))
      Using.resource(new Database(config,IndexProfileCatalog.current(config))) { db =>
        db.initialize()
        val auth = new Auth(db,config)
        val (cookie,admin) = AccountFixtures.session(auth,"a")
        AccountFixtures.session(auth,"b")
        val dispatch = new AccountFixtures.Dispatcher(auth)
        dispatch.signUp(AccountFixtures.username())
        val invited = dispatch.request("POST","/admin/enrollments",Some(io.circe.Json.obj("username" -> io.circe.Json.fromString(AccountFixtures.username()))),Some(cookie),Some("a"))
        assertEquals(invited.status,200)
        val issued = auth.mutate(admin,ClientEnvelope(uuid(),Operation.MintToken("synthetic retained token",List(Scope.Read))))
          .asInstanceOf[Result.Token].result
        auth.mutate(admin,ClientEnvelope(uuid(),Operation.RevokeToken(issued.token.id)))
        db.transaction { c =>
          val prefs = IndexingPreferenceSql.store(c,IndexingService.Chronicle,config.indexingPolicy)
          prefs.setChoice("a",IndexingChoice.Disable); prefs.setChoice("b",IndexingChoice.Enable)
          IndexingPreferenceSql.store(c,IndexingService.Manure,config.indexingPolicy).setChoice("c",IndexingChoice.Disable)
        }
        val fence = current(db,TransferPairSupport.inputs(config,db).binding); val frozen = fence.freeze(request()).unsafeRunSync()
        preparedLinks(fence,frozen,db,config) { prepared =>
          val kinds = Vector(Kind.Fingerprint -> "ponygirls_account_users",Kind.BrowserSession -> "ponygirls_account_sessions",
            Kind.Token -> "ponygirls_account_tokens",Kind.ImperativeUser -> "ponygirls_imperative_users",Kind.Enrollment -> "ponygirls_imperative_enrollments",
            Kind.Preference -> "ponygirls_indexing_preferences")
          kinds.foreach { (kind,table) =>
            val filter = if (kind == Kind.Preference) "WHERE service='chronicle'" else ""
            val size = db.transaction(c => Sql.one(c,s"SELECT count(*) FROM $table $filter")(_.getInt(1)).get)
            val small = records(prepared,kind,one)
            assertEquals(small.size,size,s"scope at $kind")
            assert(small.nonEmpty)
            assertEquals(records(prepared,kind,several),small)
          }
          PostgresTransferClosureLinks.check(fence,frozen,None,prepared,one).unsafeRunSync()
          PostgresTransferClosureLinks.check(fence,frozen,None,prepared,several).unsafeRunSync()
          val start = prepared.page(Kind.Preference,None,one).unsafeRunSync()
          val edge = prepared.page(Kind.Preference,start.next,one).unsafeRunSync()
          assertEquals(prepared.page(Kind.Preference,edge.next,one).unsafeRunSync().records,Vector.empty)
          val cur = edge.next.get
          val CursorPosition.Account(_,position) = cur.position: @unchecked
          val foreign = cur.copy(position=CursorPosition.Account(uuid(),position))
          refusal(Refusal.InvalidCursor)(prepared.page(Kind.Preference,Some(foreign),one))
          refusal(Refusal.InvalidCursor)(checkWith(fence,frozen,prepared,one) { (kind,after,page) =>
            if (kind == Kind.Preference && after == start.next) page.copy(next=Some(foreign)) else page
          })
        }
      }
    }
  }

  test(Bindings) {
    owned { f =>
      f.db.initialize(); val a = new PostgresArchive(f.db,f.config)
      val req = Fixtures.snapshot()
      val left = a.ingest("a",req)
      val right = a.ingest("b",req)
      val reindex = new PostgresOwnerReindex(f.db)
      val shared = uuid()
      for (owner <- Vector("a","b")) {
        val preview = reindex.preview(owner)
        reindex(owner,shared,preview.targetProfile,preview.selectionHash,true)
      }
      val fence = current(f.db); val frozen = fence.freeze(request()).unsafeRunSync()
      preparedLinks(fence,frozen,f.db,f.config) { prepared =>
        val rs = records(prepared,Kind.Revision,several).map(_.asInstanceOf[Record.Revision])
        assertEquals(rs.size,2)
        assertEquals(rs.map(_.id.session).toSet,Set(left.sessionId,right.sessionId))
        assertNotEquals(rs.head.binding,rs.last.binding)
        val visits = checked(fence,frozen,None) { session =>
          Vector(None,Some(rs.head.id),Some(rs.last.id)).map { cut =>
            val query = PostgresTransferClosureLinks.revisionTail(session,cut)
            val explain = Sql.one(session.connection,s"EXPLAIN (ANALYZE,FORMAT JSON) ${query.sql}",query.args*)(row =>
              chronicle.Wire.parse(row.getString(1))).get
            val scan = explain.hcursor.downArray.downField("Plan").downField("Plans").downArray
            assert(scan.get[String]("Node Type").toOption.exists(_.startsWith("Index")))
            if (cut.nonEmpty) assert(scan.downField("Index Cond").succeeded)
            assertEquals(scan.get[Int]("Rows Removed by Filter").getOrElse(0),0)
            scan.get[Int]("Actual Rows").toOption.get
          }
        }.unsafeRunSync()
        assertEquals(visits,Vector(1,1,0))
        println(s"revision range visits (first, last, EOF): $visits")
        assertEquals(records(prepared,Kind.CohortMember,several).map(r => (r.asInstanceOf[Record.CohortMember].owner,r.asInstanceOf[Record.CohortMember].request)),
          Vector("a" -> shared,"b" -> shared))
        PostgresTransferClosureLinks.check(fence,frozen,None,prepared,several).unsafeRunSync()
        refusal(Refusal.MissingLink)(checkWith(fence,frozen,prepared,one) { (kind,after,page) =>
          if (kind == Kind.Revision && after.nonEmpty)
            page.copy(records=page.records.map(r => r.asInstanceOf[Record.Revision].copy(binding=rs.head.binding)))
          else page
        })
        for (tamper <- Vector[Record => Record](
          { case j: Record.Job => j.copy(retryEpoch=j.retryEpoch+1); case r => r },
          { case r: Record.Revision => r.copy(messages=r.messages+1); case r => r })) {
          refusal(Refusal.MissingLink)(checkWith(fence,frozen,prepared,several)((_,_,page) => page.copy(records=page.records.map(tamper))))
        }
        val files = records(prepared,Kind.RevisionFile,several).map(_.asInstanceOf[Record.RevisionFile])
        assertEquals(files.size,2)
        assertEquals(files.head.prefix,files.last.prefix)
        refusal(Refusal.MissingLink)(checkWith(fence,frozen,prepared,one) { (kind,after,page) =>
          if (kind == Kind.RevisionFile && after.nonEmpty)
            page.copy(records=page.records.map(r => r.asInstanceOf[Record.RevisionFile].copy(origin=files.head.origin)))
          else page
        })
        refusal(Refusal.ManifestMismatch)(checkWith(fence,frozen,prepared,one) { (kind,after,page) =>
          if (kind == Kind.IngestReceipt && after.nonEmpty) Page(Vector.empty,None) else page
        })
      }
    }
  }

  private def rawOnlyAppend(input: List[chronicle.api.Message], source: chronicle.api.SourceIdentity): chronicle.api.IngestRequest = {
    val next = WindowReuseFixtures.request(input,Some(source),1)
    val file = next.files.head
    val content = file.content + "{\"id\":\"later-raw-record\"}\n"
    val digest = chronicle.Wire.hash(content)
    next.copy(digest=digest,files=List(file.copy(sha256=digest,content=content)))
  }

  private def withReuseWorker[A](f: PostgresTransferFenceFixture.Fixture, label: String)
    (work: (Config,Database,PostgresArchive,Worker) => A): A = {
    val config = f.config.copy(indexing=f.config.indexing.copy(incrementalPublication=false))
    Using.resource(new Database(config,IndexProfileCatalog.current(config))) { db =>
      db.initialize(); val archive = new PostgresArchive(db,config)
      val embed = new Embedder {
        def documents(owner: String, text: List[String]): IO[List[List[Double]]] = IO.pure(text.map(_ => List(1.0,0.0,0.0)))
        def query(owner: String, text: String): IO[List[Double]] = IO.raiseError(new AssertionError("unexpected query"))
      }
      val worker = ModelFixtures.worker(archive,new WindowReuseFixtures.Annotator(label),embed,config,new WorkerLog().logger)
      work(config,db,archive,worker)
    }
  }

  private def publishReusedWindow(archive: PostgresArchive, worker: Worker): chronicle.api.IngestReceipt = {
    // The second revision changes the raw cut but not the sole annotation window.
    val input = WindowReuseFixtures.messages(0,1)
    val original = archive.ingest("a",WindowReuseFixtures.request(input))
    assert(worker.once.unsafeRunSync())
    val source = archive.headSnapshot("a",original.sessionId).source
    val head = archive.ingest("a",rawOnlyAppend(input,source))
    assert(worker.once.unsafeRunSync())
    head
  }

  test(RetryableDonor) {
    owned { f => withReuseWorker(f,"closure reuse") { (config,db,archive,worker) =>
      val original = archive.ingest("a",WindowReuseFixtures.request(WindowReuseFixtures.messages(0,1)))
      assert(worker.once.unsafeRunSync())
      val fence = current(db)
      db.transaction { c =>
        assertEquals(Sql.exec(c,"UPDATE ch_jobs SET state='Failed' WHERE id=?",original.jobId),1)
        assertEquals(Sql.exec(c,"""INSERT INTO ch_index_checkpoint_refs
          SELECT job_id,?,stage,window_ordinal,part,input_hash,job_id,run_id,stage,window_ordinal,part,output_hash
          FROM ch_index_checkpoints WHERE job_id=? AND stage='Annotation' AND part=0 LIMIT 1""",uuid(),original.jobId),1)
      }
      val retryable = fence.freeze(request()).unsafeRunSync()
      preparedLinks(fence,retryable,db,config)(p => refusal(Refusal.MissingLink)(
        PostgresTransferClosureLinks.check(fence,retryable,None,p,one)))
    }}
  }

  test(DonorOutput) {
    owned { f => withReuseWorker(f,"closure reuse") { (config,db,archive,worker) =>
      publishReusedWindow(archive,worker)
      val fence = current(db)
      val first = fence.freeze(request()).unsafeRunSync()
      val donor = preparedLinks(fence,first,db,config) { prepared =>
        val ref = records(prepared,Kind.CheckpointRef,several).head.asInstanceOf[Record.CheckpointRef]
        val native = records(prepared,Kind.Checkpoint,several).collectFirst { case c: Record.Checkpoint if c.id == ref.source => c }.get
        assertNotEquals(native.inputHash,ref.inputHash)
        assertEquals(native.outputHash,ref.outputHash)
        PostgresTransferClosureLinks.check(fence,first,None,prepared,several).unsafeRunSync()
        native
      }
      thaw(fence,first)
      db.transaction { c =>
        val broken = if (donor.outputHash.startsWith("0")) "1" else "0"
        assertEquals(Sql.exec(c,"""UPDATE ch_index_checkpoints SET output_hash=?
          WHERE job_id=? AND run_id=? AND stage=? AND window_ordinal=? AND part=?""",broken+donor.outputHash.drop(1),
          donor.id.run.job,donor.id.run.run,donor.id.stage.toString,donor.id.window,donor.id.part),1)
      }
      val bad = fence.freeze(request()).unsafeRunSync()
      preparedLinks(fence,bad,db,config) { prepared =>
        val failure = intercept[TransferFailure](PostgresTransferClosureLinks.check(fence,bad,None,prepared,several).unsafeRunSync())
        assertEquals(failure.code -> failure.kind,Refusal.MissingLink -> Some(Kind.CheckpointRef))
      }
    }}
  }

  test(UnkeyedDonor) {
    owned { f => withReuseWorker(f,"closure reuse") { (config,db,archive,worker) =>
      val head = publishReusedWindow(archive,worker)
      db.transaction { c =>
        assertEquals(Sql.exec(c,"""UPDATE ch_index_checkpoints k SET content_hash=NULL
          FROM ch_index_checkpoint_refs r WHERE r.job_id=? AND (k.job_id,k.run_id,k.stage,k.window_ordinal,k.part)=
            (r.source_job,r.source_run,r.source_stage,r.source_window,r.source_part)""",head.jobId),1)
      }
      val fence = current(db); val unreadable = fence.freeze(request()).unsafeRunSync()
      preparedLinks(fence,unreadable,db,config)(p => refusal(Refusal.MissingLink)(
        PostgresTransferClosureLinks.check(fence,unreadable,None,p,one)))
    }}
  }

  test(FlatStage) {
    PostgresAdapter.database(Fixtures.config(),SpaceForm.Piece) { store =>
      val db = store.db; val archive = store.postgres
      def claim(owner: String): Claim = {
        archive.ingest(owner,Fixtures.snapshot())
        archive.claim(db.profiles.knownProfiles,ClaimScope.Owner(owner),300).get
      }
      val a = claim("a"); val flat = uuid()
      val logical = ProblemsPublication.rows(CurrentIndexDatabase.publication(a,false))
      db.transaction { c =>
        // Pre-lineage P0 (964db53e4); P1 and P2 below are the persisted logical values of the stage.
        Sql.exec(c,"INSERT INTO ch_generations(id,session_id,revision,profile,passage_format,passage_count,run_id) VALUES(?,?,?,?,?,0,?)",
          flat,a.sessionId,a.revision,a.profile,chronicle.api.PassageFormat.ContextAwareProblems.toString,a.runId)
        Sql.exec(c,"INSERT INTO ch_staged_generations(generation,job_id,run_id,phase,resume) VALUES(?,?,?,'Passages','{\"step\":0}'::jsonb)",
          flat,a.jobId,a.runId)
      }
      val wrote = logical.passages(0)((_,row) => db.transaction(c => PassageStorage.writePassages(c,flat,Vector(row))))
      val frontier = chronicle.StagedGeneration(flat,StagedPhase.Pieces,0,Some(wrote.counts))
      assert(db.transaction(c => PassageStorage.resume(c,a,frontier)))
      val stored = new ProblemRows.Stored {
        def passage(ordinal: Int): ProblemRows.Final = db.transaction(c => PassageStorage.finals(c,flat,ordinal,1)).head
        def carried(ordinals: Vector[Long]): Vector[ProblemRows.Final] = fail("flat stage tried to read a carry")
        def members(from: Long,until: Long): Vector[ProblemRows.Piece] = fail("flat stage tried to read inherited members")
      }
      val written = Vector.newBuilder[UUID]
      logical.pieces(0,stored) { (step,part) =>
        db.transaction { c =>
          part.foreach { piece =>
            val chunk = piece.chunk
            Sql.exec(c,"""INSERT INTO ch_chunks(id,generation,value,document,embedding,ordinal)
              VALUES(?,?,?::jsonb,to_tsvector('english',?),?::vector,?)""",chunk.id,flat,
              chronicle.Wire.encode(chronicle.api.Chunk.codecJson,chunk).noSpaces,SearchWords.document(chunk),piece.vector.get.mkString("[",",","]"),piece.ordinal)
            Sql.exec(c,"INSERT INTO ch_problem_pieces(generation,chunk_id,passage_ordinal,piece_ordinal) VALUES(?,?,?,?)",
              flat,chunk.id,piece.passageOrdinal,piece.ordinal)
            written += chunk.id
          }
          assert(PassageStorage.resume(c,a,frontier.copy(step=step)))
        }
      }
      archive.fail(a,"fixture-stop")
      val b = claim("b")
      val redo = db.transaction(c => PassageStorage.stage(c,b,1)).generation
      archive.fail(b,"fixture-stop")
      val observed = written.result()
      assert(observed.nonEmpty)
      val fence = current(db)
      val frozen = fence.freeze(request()).unsafeRunSync()
      try preparedLinks(fence,frozen,db,store.config) { prepared =>
        assertEquals(records(prepared,Kind.StagedGeneration,several).map(_.asInstanceOf[Record.StagedGeneration].generation),Vector(flat))
        assertEquals(records(prepared,Kind.Piece,several).map(_.asInstanceOf[Record.Piece].id.id),observed)
        assert(!records(prepared,Kind.Generation,several).exists(_.asInstanceOf[Record.Generation].id.id == redo))
        PostgresTransferClosureLinks.check(fence,frozen,None,prepared,one).unsafeRunSync()
        refusal(Refusal.ManifestMismatch)(checkWith(fence,frozen,prepared,one) { (kind,_,page) =>
          if (kind == Kind.Piece) Page(Vector.empty,None) else page
        })
        assert(records(prepared,Kind.Passage,one).nonEmpty)
        refusal(Refusal.ManifestMismatch)(checkWith(fence,frozen,prepared,one) { (kind,_,page) =>
          if (kind == Kind.Passage) Page(Vector.empty,None) else page
        })
      } finally thaw(fence,frozen)
      for ((session,stage) <- Vector(a.sessionId -> flat,b.sessionId -> redo)) {
        db.transaction(c => assertEquals(Sql.exec(c,"UPDATE ch_sources SET published=? WHERE id=?",stage,session),1))
        val bad = fence.freeze(request()).unsafeRunSync()
        try refusal(Refusal.UnrepresentableStaging)(PostgresTransferClosureLinks.checkPages(fence,bad,None,
          (_,_,_) => IO.raiseError(new AssertionError("a pinned stage reached the prepared reader")),one))
        finally thaw(fence,bad)
        db.transaction(c => assertEquals(Sql.exec(c,"UPDATE ch_sources SET published=NULL WHERE id=?",session),1))
      }
      val reindex = new PostgresOwnerReindex(db)
      val plan = reindex.preview("b")
      reindex("b",uuid(),plan.targetProfile,plan.selectionHash,true)
      db.transaction(c => assertEquals(Sql.exec(c,"UPDATE ch_reindex_members SET previous_generation=? WHERE owner='b'",redo),1))
      val entangled = fence.freeze(request()).unsafeRunSync()
      try preparedLinks(fence,entangled,db,store.config)(p => refusal(Refusal.UnrepresentableStaging)(
        PostgresTransferClosureLinks.check(fence,entangled,None,p,one)))
      finally thaw(fence,entangled)
    }
  }

  test(TerminalCut) {
    import UploadFixtures.{Content,declaration,header,part,pi,send,source}
    owned { f =>
      f.db.initialize()
      val uploads = new PostgresUploads(f.db,f.config,UploadPolicy.production)
      val first = Content(header(3).lines.map(_.dropRight(1)+",\"uuid\":\"additional-parent-key\"}"),Nil)
      val body = first ++ pi("m","s","user","kept work",1)
      val open = uploads.open("a",declaration(source(),0,body,None))
      val accepted = send(uploads,"a",open.uploadId,part(0,body))
      val receipt = uploads.commit("a",open.uploadId)
      val abandoned = uploads.open("a",declaration(source(),0,body,None))
      send(uploads,"a",abandoned.uploadId,part(0,body))
      uploads.abort("a",abandoned.uploadId)
      val fence = current(f.db); val frozen = fence.freeze(request()).unsafeRunSync()
      preparedLinks(fence,frozen,f.db,f.config) { prepared =>
        val terminals = records(prepared,Kind.TerminalUpload,several).map(_.asInstanceOf[Record.TerminalUpload])
        val committed = terminals.find(_.upload==open.uploadId).get
        assertEquals(committed.session,receipt.sessionId)
        assertEquals(committed.receipt,Some(Value.SemanticJson(chronicle.Wire.encode(chronicle.api.IngestReceipt.codecJson,receipt))))
        val aborted = terminals.find(_.upload==abandoned.uploadId).get
        assertEquals(aborted.terminal,Terminal.Aborted)
        assertEquals(aborted.receipt,None)
        val parts = records(prepared,Kind.UploadPart,several).map(_.asInstanceOf[Record.UploadPart])
        assertEquals(parts.map(p => p.upload -> p.sha256).toSet,Set(open.uploadId -> accepted.lastPartSha256.get,
          abandoned.uploadId -> accepted.lastPartSha256.get))
        PostgresTransferClosureLinks.check(fence,frozen,None,prepared,one).unsafeRunSync()
        assert(records(prepared,Kind.RecordKey,one).size > committed.end.recordCount)
        for (missing <- Vector(Kind.Message,Kind.RecordKey)) {
          assert(records(prepared,missing,one).nonEmpty)
          refusal(Refusal.ManifestMismatch)(checkWith(fence,frozen,prepared,one) { (kind,_,page) =>
            if (kind == missing) Page(Vector.empty,None) else page
          })
        }
        val substitutions = Vector[Record => Record](
          { case r: Record.Revision => r.copy(prefix=r.prefix.map(p => p.copy(fragmentCount=p.fragmentCount+1))); case r => r },
          { case r: Record.TerminalUpload => r.copy(end=r.end.copy(messageTime=r.end.messageTime.map(_.plusNanos(1)))); case r => r })
        for (substitute <- substitutions)
          refusal(Refusal.MissingLink)(checkWith(fence,frozen,prepared,one)((_,_,page) => page.copy(records=page.records.map(substitute))))
      }
      thaw(fence,frozen)
      val second = uploads.open("a",declaration(source(),0,body,None))
      send(uploads,"a",second.uploadId,part(0,body)); uploads.commit("a",second.uploadId)
      f.db.transaction(c => assertEquals(Sql.exec(c,"UPDATE ch_uploads SET epoch=(SELECT epoch FROM ch_uploads WHERE id=?) WHERE id=?",
        second.uploadId,open.uploadId),1))
      val substituted = fence.freeze(request()).unsafeRunSync()
      preparedLinks(fence,substituted,f.db,f.config)(p => refusal(Refusal.MissingLink)(
        PostgresTransferClosureLinks.check(fence,substituted,None,p,one)))
    }
  }

  for (surplus <- List(false,true)) test(s"filesystem terminal placement and reverse revision manifest coverage, surplus=$surplus") {
    import UploadFixtures.{declaration,header,part,pi,send,source}
    owned { f =>
      f.db.initialize()
      val SourceStanding.Active(archive) = current(f.db).standing.unsafeRunSync(): @unchecked
      DiskByteFixture.unbound { disk =>
        val root = disk.reserve(archive); disk.adopt(root)
        val body = header(3) ++ pi("m","s","user","compact state on disk",1)
        val (upload,receipt) = Using.resource(disk.open(root)) { bytes =>
          Using.resource(new Database(f.config,f.db.profiles)) { sessions =>
            val gate = new PostgresFilePlacement.Gate(sessions)
            val uploads = new PostgresFileWrites.External(root,bytes).uploads(f.db,f.config,UploadPolicy.production,gate)
            val open = uploads.open("a",declaration(source(),0,body,None))
            send(uploads,"a",open.uploadId,part(0,body))
            open.uploadId -> uploads.commit("a",open.uploadId)
          }
        }
        if (surplus) f.db.transaction { c =>
          assertEquals(Sql.exec(c,"""INSERT INTO ch_file_epochs(source,epoch,file_index,frontier,published)
            SELECT source,epoch,1,frontier,published FROM ch_file_epochs WHERE source=? AND file_index=0""",receipt.sessionId),1)
          assertEquals(Sql.exec(c,"""INSERT INTO ch_file_manifest(revision_binding,source,epoch,file_index,committed_end,path,sha256)
            SELECT revision_binding,source,epoch,1,committed_end,path,sha256 FROM ch_file_manifest WHERE source=? AND file_index=0""",receipt.sessionId),1)
        }
        val native = f.db.transaction(c => Sql.one(c,"SELECT raw_state FROM ch_uploads WHERE id=?",upload)(_.getBytes(1).toVector).get)
        val placement = Placement.Files(root)
        val fence = current(f.db,stored.copy(placement=placement))
        Using.resource(disk.openExclusive(root)) { bytes =>
          val borrow = Some(PostgresTransferPreparation.RootBorrow(PostgresFrozenTransferArchiveFiles.RootBytes(root,bytes),
            IO.blocking { bytes.candidates(Shard(0),None,1); () }))
          val frozen = fence.freeze(request(placement)).unsafeRunSync()
          preparedWithRoot(fence,frozen,f.db,f.config,borrow) { prepared =>
            val terminal = records(prepared,Kind.TerminalUpload,several).head.asInstanceOf[Record.TerminalUpload]
            assertEquals(terminal.upload,upload)
            assertEquals(terminal.end.rawState,native)
            assert(native.size < ResumableSha256().update(utf8(body.raw).toArray).state.length)
            assertEquals(records(prepared,Kind.RevisionFile,several).size,1)
            val proof = PostgresTransferClosureLinks.check(fence,frozen,borrow,prepared,several)
            if (surplus) refusal(Refusal.ManifestMismatch)(proof) else proof.unsafeRunSync()
          }
        }
      }
    }
  }

  test("a foreign prepared handle refuses before it can read a page") {
    owned { a => owned { b =>
      a.db.initialize(); b.db.initialize()
      val source = current(a.db); val original = source.freeze(request()).unsafeRunSync()
      val foreign = current(b.db); val other = foreign.freeze(request()).unsafeRunSync()
      DiskByteFixture.fresh { directory =>
        val open = PostgresTransferPreparation.open(foreign,other,directory,b.db.profiles,b.config.indexingPolicy.defaultEnabled,None)
        refusal(Refusal.SourceChanged)(open.use(p => PostgresTransferClosureLinks.check(source,original,None,p,one)))
      }
    }}
  }

  test("native timestamp rounding cannot hide a substituted invitation expiry") {
    import chronicle.api.{ClientEnvelope,Operation,Result}
    owned { f =>
      f.db.initialize(); val auth = new Auth(f.db,f.config)
      val (_,actor) = AccountFixtures.session(auth,"a")
      val g = auth.mutate(actor,ClientEnvelope(uuid(),Operation.CreateGroup("synthetic group"))).asInstanceOf[Result.Mutation].receipt.entityId.get
      auth.mutate(actor,ClientEnvelope(uuid(),Operation.Invite(g,"b")))
      val fence = current(f.db); val frozen = fence.freeze(request()).unsafeRunSync()
      preparedLinks(fence,frozen,f.db,f.config) { p =>
        assert(records(p,Kind.Invite,one).nonEmpty)
        refusal(Refusal.InvalidRecord)(checkWith(fence,frozen,p,one)((_,_,page) => page.copy(records=page.records.map {
          case i: Record.Invite => i.copy(expires=i.expires.plusNanos(1)); case r => r
        })))
      }
    }
  }

  for (blocked <- Vector(false,true)) test(s"refuse an unredacted mint receipt, blocked=$blocked") {
    import chronicle.api.{ClientEnvelope,Operation,Result,Scope}
    owned { f =>
      f.db.initialize(); val auth = new Auth(f.db,f.config)
      val (_,actor) = AccountFixtures.session(auth,"a")
      val call = ClientEnvelope(uuid(),Operation.MintToken("synthetic mint",List(Scope.Read)))
      val issued = auth.mutate(actor,call).asInstanceOf[Result.Token]
      assert(issued.result.secret.isDefined)
      val unsafe = chronicle.Wire.encode(Result.codecJson,issued)
      val exact = if (blocked) {
        // A compressed repeated character would test the earlier size refusal, not blocked receipt inspection.
        val bytes = new Array[Byte](BlockBytes*3/4+256)
        new java.util.Random(47L).nextBytes(bytes)
        val padding = java.util.Base64.getEncoder.withoutPadding().encodeToString(bytes)
        unsafe.mapObject(_.add("Token",unsafe.hcursor.downField("Token").focus.get.mapObject(
          _.add("padding",io.circe.Json.fromString(padding)))))
      } else unsafe
      f.db.transaction(c => assertEquals(Sql.exec(c,"UPDATE ch_mutations SET result=?::jsonb WHERE owner='a' AND request_id=?",exact.noSpaces,call.requestId),1))
      val fence = current(f.db); val frozen = fence.freeze(request()).unsafeRunSync()
      preparedLinks(fence,frozen,f.db,f.config) { p =>
        val stored = records(p,Kind.Mutation,one).head.asInstanceOf[Record.Mutation]
        assertEquals(stored.result.isInstanceOf[Value.Blocked],blocked)
        refusal(Refusal.InvalidRecord)(PostgresTransferClosureLinks.check(fence,frozen,None,p,one))
      }
    }
  }

  test("an imperative account stays bound to the admitted vault, not its substituted label") {
    owned { f =>
      val config = AccountFixtures.switchedOn(f.config)
      Using.resource(new Database(config,IndexProfileCatalog.current(config))) { db =>
        db.initialize(); val auth = new Auth(db,config)
        val username = AccountFixtures.username()
        new AccountFixtures.Dispatcher(auth).signUp(username)
        val input = TransferPairSupport.inputs(config,db)
        val key = input.keyId.get; val wrong = (if (key.startsWith("0")) "1" else "0")+key.drop(1)
        db.transaction(c => assertEquals(Sql.exec(c,"UPDATE ponygirls_imperative_users SET totp_key_id=? WHERE id=?",wrong,username),1))
        val fence = current(db,input.binding); val frozen = fence.freeze(request()).unsafeRunSync()
        preparedLinks(fence,frozen,db,config)(p => refusal(Refusal.AccountKey)(PostgresTransferClosureLinks.check(fence,frozen,None,p,one)))
      }
    }
  }

  test("a mutation cannot attribute its actor to another owner's retained token") {
    import chronicle.api.{ClientEnvelope,Operation,Result,Scope}
    owned { f =>
      val (operator,secret) = AccountFixtures.configured("a")
      val config = f.config.copy(staticTokens=List(operator.copy(operateJobs=true)))
      Using.resource(new Database(config,IndexProfileCatalog.current(config))) { db =>
        db.initialize(); val auth = new Auth(db,config); val archive = new PostgresArchive(db,config)
        val (_,other) = AccountFixtures.session(auth,"b")
        val token = auth.mutate(other,ClientEnvelope(uuid(),Operation.MintToken("synthetic other actor",List(Scope.Read))))
          .asInstanceOf[Result.Token].result.token.id
        val receipt = archive.ingest("a",Fixtures.snapshot())
        val claim = archive.claim(db.profiles.knownProfiles,ClaimScope.Owner("a"),60).get
        archive.fail(claim,"model-http")
        val call = ClientEnvelope(uuid(),Operation.RetryJob(receipt.jobId))
        auth.mutate(auth.bearer(secret),call)
        db.transaction(c => assertEquals(Sql.exec(c,"UPDATE ch_mutations SET token=? WHERE owner='a' AND request_id=? AND token IS NOT NULL",
          token,call.requestId),1))
        val fence = current(db); val frozen = fence.freeze(request()).unsafeRunSync()
        preparedLinks(fence,frozen,db,config)(p => refusal(Refusal.MissingLink)(PostgresTransferClosureLinks.check(fence,frozen,None,p,one)))
      }
    }
  }

  test("legacy revision counts match the stored snapshot and its record-key stream is empty") {
    owned { f =>
      f.db.initialize(); val archive = new PostgresArchive(f.db,f.config)
      val source = Fixtures.snapshot()
      val extra = chronicle.api.RawFile("empty",chronicle.Wire.hash(""),"")
      archive.ingest("a",source.copy(files=source.files :+ extra))
      val fence = current(f.db); val frozen = fence.freeze(request()).unsafeRunSync()
      preparedLinks(fence,frozen,f.db,f.config) { p =>
        val row = records(p,Kind.Revision,one).head.asInstanceOf[Record.Revision]
        assert(row.origin.isInstanceOf[ArchiveOrigin.Legacy])
        assertEquals(records(p,Kind.RecordKey,one),Vector.empty)
        PostgresTransferClosureLinks.check(fence,frozen,None,p,one).unsafeRunSync()
        refusal(Refusal.MissingLink)(checkWith(fence,frozen,p,one)((_,_,page) => page.copy(records=page.records.map {
          case revision: Record.Revision => revision.copy(messages=revision.messages+1); case r => r
        })))
      }
    }
  }

  test("a committed upload and its surviving revision must agree on stored raw state") {
    import UploadFixtures.{declaration,header,part,pi,send,source}
    owned { f =>
      f.db.initialize(); val uploads = new PostgresUploads(f.db,f.config,UploadPolicy.production)
      val body = header(3) ++ pi("m","s","user","stored cut",1)
      val open = uploads.open("a",declaration(source(),0,body,None))
      send(uploads,"a",open.uploadId,part(0,body)); uploads.commit("a",open.uploadId)
      f.db.transaction(c => assertEquals(Sql.exec(c,"UPDATE ch_uploads SET raw_state=set_byte(raw_state,0,get_byte(raw_state,0)#1) WHERE id=?",
        open.uploadId),1))
      val fence = current(f.db); val frozen = fence.freeze(request()).unsafeRunSync()
      preparedLinks(fence,frozen,f.db,f.config) { p =>
        val error = intercept[TransferFailure](PostgresTransferClosureLinks.check(fence,frozen,None,p,one).unsafeRunSync())
        assertEquals(error.code -> error.kind,Refusal.MissingLink -> Some(Kind.TerminalUpload))
      }
    }
  }

  test("a product receipt survives removing and reinstalling its configured actor id for another owner") {
    import chronicle.api.{ClientEnvelope,Operation}
    owned { f =>
      val (first,secret) = AccountFixtures.configured("a")
      val withActor = f.config.copy(staticTokens=List(first.copy(operateJobs=true)))
      val requestId = uuid()
      Using.resource(new Database(withActor,IndexProfileCatalog.current(withActor))) { db =>
        db.initialize(); val auth = new Auth(db,withActor); val archive = new PostgresArchive(db,withActor)
        val receipt = archive.ingest("a",Fixtures.snapshot())
        val claim = archive.claim(db.profiles.knownProfiles,ClaimScope.Owner("a"),60).get
        archive.fail(claim,"model-http")
        auth.mutate(auth.bearer(secret),ClientEnvelope(requestId,Operation.RetryJob(receipt.jobId)))
      }
      val removed = withActor.copy(staticTokens=Nil)
      Using.resource(new Database(removed,IndexProfileCatalog.current(removed))) { db =>
        db.initialize()
        assert(db.transaction(c => Sql.one(c,"SELECT id FROM ponygirls_account_tokens WHERE id=?",first.id.toString)(_.getString(1))).isEmpty)
      }
      val (other,_) = AccountFixtures.configured("b")
      val reinstalled = removed.copy(staticTokens=List(other.copy(id=first.id)))
      Using.resource(new Database(reinstalled,IndexProfileCatalog.current(reinstalled))) { db =>
        db.initialize()
        assertEquals(db.transaction(c => Sql.one(c,"SELECT owner FROM ponygirls_account_tokens WHERE id=?",first.id.toString)(_.getString(1))),Some("b"))
        val fence = current(db,TransferPairSupport.inputs(reinstalled,db).binding)
        val frozen = fence.freeze(request()).unsafeRunSync()
        preparedLinks(fence,frozen,db,reinstalled) { p =>
          val receipt = records(p,Kind.Mutation,one).collectFirst { case row: Record.Mutation if row.request == requestId => row }.get
          assertEquals(receipt.owner -> receipt.token,"a" -> Some(first.id))
          PostgresTransferClosureLinks.check(fence,frozen,None,p,one).unsafeRunSync()
        }
      }
    }
  }

  test(RebuildHolder) {
    owned { f => withReuseWorker(f,"closure rebuild") { (config,db,archive,worker) =>
      val head = publishReusedWindow(archive,worker)
      val (prior,window) = db.transaction(c => Sql.one(c,"""SELECT run_id,window_ordinal FROM ch_index_checkpoint_refs
        WHERE job_id=? AND stage='Annotation' AND part=0 ORDER BY run_id,window_ordinal LIMIT 1""",head.jobId)(x => (x.getObject(1,classOf[UUID]),x.getInt(2))).get)
      val rebuild = new PostgresOwnerReindex(db)
      val plan = rebuild.preview("a"); val cohort = uuid()
      rebuild("a",cohort,plan.targetProfile,plan.selectionHash,true)
      val run = db.transaction { c =>
        val next = Sql.one(c,"SELECT run_id FROM ch_reindex_members WHERE owner='a' AND request_id=? AND session_id=? AND job_id=?",
          cohort,head.sessionId,head.jobId)(_.getObject(1,classOf[UUID])).get
        assertNotEquals(next,prior)
        assertEquals(Sql.exec(c,"""UPDATE ch_index_checkpoint_refs SET run_id=?
          WHERE job_id=? AND run_id=? AND stage='Annotation' AND window_ordinal=? AND part=0""",next,head.jobId,prior,window),1)
        next
      }
      val fence = current(db); val frozen = fence.freeze(request()).unsafeRunSync()
      preparedLinks(fence,frozen,db,config) { p =>
        assert(records(p,Kind.CheckpointRef,one).exists { case ref: Record.CheckpointRef => ref.id.run == Run(head.jobId,run); case _ => false })
        val error = intercept[TransferFailure](PostgresTransferClosureLinks.check(fence,frozen,None,p,one).unsafeRunSync())
        assertEquals(error.code -> error.kind,Refusal.MissingLink -> Some(Kind.CheckpointRef))
      }
    }}
  }

}
