package chronicle.storage.transfer

import cats.effect.IO
import cats.effect.unsafe.implicits.global
import chronicle.*
import chronicle.storage.files.{DiskByteFixture, Shard}
import chronicle.storage.transfer.Manifest.*
import java.util.UUID
import scala.util.Using

final class PostgresTransferClosureLinksTest extends munit.FunSuite {
  import PostgresTransferFenceFixture.*
  import PostgresTransferClosureRead.checked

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

  test("freeze carries publications, not stale proofs or a sealed handoff that is uninstalled") {
    import PiecesPreparationContract.{Owner, claim, rows, request as ingestRequest}
    import HeldPiecesProof.{Outcome as ProofOutcome}
    import HeldRestorePreparation.Outcome
    val config = PiecesCarryFixture.config
    val next = config.copy(embedding=config.embedding.copy(revision="closure-held-next-space"))
    PostgresPiecesPreparationFixture.use(config,SpaceForm.Piece) { fixture =>
      val ids = Vector.fill(9) {
        val id = fixture.archive.ingest(Owner,ingestRequest(2,None,0)).sessionId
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

  test("account continuations close after the last actual key under two bounds and refuse a different issuer") {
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
        val fence = current(db); val frozen = fence.freeze(request()).unsafeRunSync()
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

  test("equal count does not hide a different stored revision binding or a late omitted receipt") {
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

  test("an ended annotation donor may have a different input hash, but must have the recorded output") {
    owned { f =>
      val config = f.config.copy(indexing=f.config.indexing.copy(incrementalPublication=false))
      Using.resource(new Database(config,IndexProfileCatalog.current(config))) { db =>
        db.initialize(); val archive = new PostgresArchive(db,config)
        val ann = new WindowReuseFixtures.Annotator("closure reuse")
        val embed = new Embedder {
          def documents(owner: String, text: List[String]): IO[List[List[Double]]] = IO.pure(text.map(_ => List(1.0,0.0,0.0)))
          def query(owner: String, text: String): IO[List[Double]] = IO.raiseError(new AssertionError("unexpected query"))
        }
        val worker = ModelFixtures.worker(archive,ann,embed,config,new WorkerLog().logger)
        val original = archive.ingest("a",WindowReuseFixtures.request(WindowReuseFixtures.messages(0,68)))
        assert(worker.once.unsafeRunSync())
        val source = archive.headSnapshot("a",original.sessionId).source
        archive.ingest("a",WindowReuseFixtures.request(WindowReuseFixtures.messages(0,72),Some(source),1))
        assert(worker.once.unsafeRunSync())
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
      }
    }
  }

  test("queued flat links cross, private lineage staging does not, and a retained pin cannot name either stage") {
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
      } finally thaw(fence,frozen)
      for ((session,stage) <- Vector(a.sessionId -> flat,b.sessionId -> redo)) {
        db.transaction(c => assertEquals(Sql.exec(c,"UPDATE ch_sources SET published=? WHERE id=?",stage,session),1))
        val bad = fence.freeze(request()).unsafeRunSync()
        try refusal(Refusal.UnrepresentableStaging)(PostgresTransferClosureLinks.checkPages(fence,bad,None,
          (_,_,_) => IO.raiseError(new AssertionError("a pinned stage reached the prepared reader")),one))
        finally thaw(fence,bad)
        db.transaction(c => assertEquals(Sql.exec(c,"UPDATE ch_sources SET published=NULL WHERE id=?",session),1))
      }
    }
  }

  test("terminal stores preserve the committed receipt and the retained part of an aborted attempt") {
    import UploadFixtures.{declaration,header,part,pi,send,source}
    owned { f =>
      f.db.initialize()
      val uploads = new PostgresUploads(f.db,f.config,UploadPolicy.production)
      val body = header(3) ++ pi("m","s","user","kept work",1)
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
      }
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
}
