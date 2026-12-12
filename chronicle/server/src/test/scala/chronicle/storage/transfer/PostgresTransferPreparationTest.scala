package chronicle.storage.transfer

import cats.effect.{IO, Resource}
import cats.effect.unsafe.implicits.global
import chronicle.{Fixtures as PgFixtures, Wire as ProductWire, *}
import chronicle.api.{ClientEnvelope, Operation, Result}
import io.circe.Json
import java.lang.reflect.{InvocationTargetException, Method, Proxy}
import java.nio.file.{Files, Path}
import java.sql.{Connection, DriverManager, PreparedStatement, ResultSet}
import java.util.{Base64, Properties, Random}
import java.util.concurrent.{CountDownLatch, TimeUnit}
import ponygirls.runtime.JdbcConnectionFactory
import scala.concurrent.duration.*
import scala.jdk.CollectionConverters.*
import scala.util.Using
import Manifest.*
import PostgresTransferFenceFixture.*

final class PostgresTransferPreparationTest extends munit.FunSuite {
  private val wide = Bounds.Production
  private val one = Bounds(1,wide.bytes)
  private def run[A](io: IO[A]): A = io.unsafeRunSync()
  private def refuse(code: Refusal)(io: IO[?]): Unit = assertEquals(intercept[TransferFailure](run(io)).code,code)
  private def withBase[A](use: Path => A): A = {
    val path = Files.createTempDirectory("chronicle-preparation")
    try use(path) finally Using.resource(Files.walk(path))(_.iterator().asScala.toVector.reverse.foreach(Files.delete))
  }
  private def opened(db: Database, config: Config, fence: PostgresTransferFence, f: Frozen, base: Path): Resource[IO,PostgresTransferPreparation] =
    PostgresTransferPreparation.open(fence,f,base,db.profiles,config.indexingPolicy.defaultEnabled,None)
  private def scan(p: PostgresTransferPreparation,k: Kind,b: Bounds,after: Option[Cursor] = None): Vector[Record] = {
    val got = Vector.newBuilder[Record]
    var next = after
    var finished = false
    var pages = 0
    while (!finished) {
      val page = run(p.page(k,next,b))
      got ++= page.records
      next = page.next.map(c => decodeCursor(encodeCursor(c)))
      finished = next.isEmpty
      pages += 1
      assert(pages < 300,"fixture scan did not terminate")
    }
    got.result()
  }
  private def blockBytes(rows: Vector[Record], parent: Key, field: ValueField): Bytes =
    rows.collect { case b: Record.ValueBlock if b.parent == parent && b.field == field => b.bytes }.flatten

  private final class Cut extends RuntimeException

  test("the assembly receives the checked batch evidence for a product publication") {
    import PostgresTransferPreparation.ConsumedFrontier
    owned { f =>
      f.db.initialize()
      val root = PostgresTransferPublicationMeasurement.control(f.db,f.config,"a")
      val fence = current(f.db)
      val frozen = run(fence.freeze(request()))
      val kind = Kind.Piece
      val expected = Key(kind,Vector(Part.Id(root.origin),Part.Num(0),Part.Id(root.chunk.id)))
      val at = Cursor(kind,ExportWitness.Source(frozen).snapshot,CursorPosition.Keyset(expected))
      withBase { base =>
        run(opened(f.db,f.config,fence,frozen,base).use { p => p.prepareOrder *> IO {
          val got = run(p.recordParentsStepWithEvidence(kind,Bounds(2,wide.bytes))).get
          assertEquals(got.page.records.map(key),Vector(expected))
          assertEquals(got.evidence.through,ConsumedFrontier.Through(at))
          assert(got.evidence.exhausted && got.evidence.emitted.isEmpty)
          assert(got.evidence.backendBytes.exists(_ > 0) && got.evidence.scratchBytes.exists(_ > 0),
            "the successful batch lost its split charges at the assembly caller")
        }})
      }
    }
  }

  test("the checked archive reply distinguishes lookahead, a charged byte cut, and a terminal consumed key") {
    import PostgresTransferPreparation.{BlockWindow, ConsumedFrontier, PageRead}
    import PostgresTransferBlockSeam.Window
    owned { f =>
      f.db.initialize()
      val messages = Vector.tabulate(5)(i => chronicle.api.Message(s"evidence-$i",None,"user",
        if (i == 1) "x" * (BlockBytes + 73) else s"message $i",None,i))
      val written = PostgresFrozenTransferArchiveBatchFixture.plant(f,messages,legacy = false)
      val expected = written.records
      val payload = canonicalJson(ProductWire.encode(chronicle.api.Message.codecJson,messages(1)))
      val windows = payload.grouped(BlockBytes).zipWithIndex.map { (bytes,i) =>
        Record.ValueBlock(key(expected(1)),ValueField.Message,i.toLong * BlockBytes,bytes)
      }.toVector
      val fence = current(f.db)
      val frozen = run(fence.freeze(request()))
      val snapshot = ExportWitness.Source(frozen).snapshot
      def at(r: Record): Cursor = Cursor(r.kind,snapshot,CursorPosition.Keyset(key(r)))
      def verify(read: PageRead, rows: Vector[Record], examined: Int, next: Option[Cursor], exhausted: Boolean): Unit = {
        assert(read.page.records.map(encode) == rows.map(encode),"wrong independently encoded page")
        assertEquals(read.page.next,next)
        assertEquals(read.evidence.emitted,next)
        assertEquals(read.evidence.examined,examined)
        assertEquals(read.evidence.consumed,rows.size)
        assertEquals(read.evidence.through,rows.lastOption.fold[ConsumedFrontier](ConsumedFrontier.Unmoved)(r => ConsumedFrontier.Through(at(r))))
        assertEquals(read.evidence.exhausted,exhausted)
        assertEquals(read.evidence.frameBytes,rows.iterator.map(encode(_).size.toLong).sum)
      }
      val firstFrame = encode(expected.head).size.toLong
      val cut = Bounds(3,firstFrame)
      withBase { base =>
        val open = opened(f.db,f.config,fence,frozen,base)
        val first = run(open.use { p => p.prepareOrder *> IO {
          refuse(Refusal.Limit)(p.recordParentsStepWithEvidence(Kind.Message,Bounds(cut.records,firstFrame-1)))
          val got = run(p.recordParentsStepWithEvidence(Kind.Message,cut)).get
          verify(got,expected.take(1),4,Some(at(expected.head)),false)
          // The withheld blocked datum was already charged, not simply counted as a lookahead key.
          assert(got.evidence.nativeBytes.exists(_ >= payload.size))
          assert(got.evidence.backendBytes.exists(_ >= payload.size))
          assert(got.evidence.scratchBytes.exists(_ >= payload.size))
          got
        }})
        run(open.use { p => IO {
          val rest = run(p.recordParentsStepWithEvidence(Kind.Message,wide)).get
          verify(rest,expected.drop(1),4,None,true)
          assertEquals(run(p.recordParentsStepWithEvidence(Kind.Message,one)),None)
          val compared = run(p.compareParentsStepWithEvidence(Kind.Message,Bounds(2,wide.bytes))).get
          verify(compared,expected.take(2),3,Some(at(expected(1))),false)
          val compareEnd = run(p.compareParentsStepWithEvidence(Kind.Message,wide)).get
          verify(compareEnd,expected.drop(2),3,None,true)
          assertEquals(run(p.compareParentsStepWithEvidence(Kind.Message,one)),None)
          run(p.prepareForSeal(wide,one))
          val clipped = run(p.pageWithEvidence(Kind.Message,None,cut))
          verify(clipped,expected.take(1),4,Some(at(expected.head)),false)
          val singleton = run(p.pageWithEvidence(Kind.Message,None,one))
          verify(singleton,expected.take(1),2,Some(at(expected.head)),false)
          assert(clipped.evidence.nativeBytes.get > singleton.evidence.nativeBytes.get)
          assert(clipped.evidence.backendBytes.get > singleton.evidence.backendBytes.get)
          assert(clipped.evidence.scratchBytes.get > singleton.evidence.scratchBytes.get)
          assertEquals(clipped.evidence,first.evidence)
          refuse(Refusal.Limit)(p.pageWithEvidence(Kind.ValueBlock,None,Bounds(1,encode(windows.head).size.toLong-1)))
          val block = run(p.pageWithEvidence(Kind.ValueBlock,None,one))
          verify(block,windows.take(1),1,Some(at(windows.head)),false)
          assertEquals(block.evidence.blockWindow,Some(BlockWindow(Window.Datum(0L),BlockBytes.toLong)))
          assertEquals(block.evidence.nativeBytes,None)
        }})
        run(open.use { p => IO {
          val rest = run(p.pageWithEvidence(Kind.Message,first.page.next,wide))
          verify(rest,expected.drop(1),4,None,true)
          val exactWidth = run(p.pageWithEvidence(Kind.Message,Some(at(expected(2))),Bounds(2,wide.bytes)))
          verify(exactWidth,expected.drop(3),2,Some(at(expected.last)),true)
          val eof = run(p.pageWithEvidence(Kind.Message,Some(at(expected.last)),wide))
          verify(eof,Vector.empty,0,None,true)
          assertEquals(eof.evidence.nativeBytes,Some(0L))
          val keys = written.keys.sortBy(key)(using keyOrder)
          val headKeys = run(p.pageWithEvidence(Kind.RecordKey,None,Bounds(2,wide.bytes)))
          verify(headKeys,keys.take(2),3,Some(at(keys(1))),false)
          verify(run(p.pageWithEvidence(Kind.RecordKey,headKeys.page.next,wide)),keys.drop(2),keys.size-2,None,true)
          // The selected blocked datum and its exact bytes survive a different page width and a reopen.
          val block = run(p.pageWithEvidence(Kind.ValueBlock,Some(at(windows.head)),wide))
          verify(block,windows.drop(1),1,None,true)
          assertEquals(block.evidence.blockWindow,Some(BlockWindow(Window.Datum(BlockBytes.toLong),payload.size.toLong-BlockBytes)))
          verify(run(p.pageWithEvidence(Kind.ValueBlock,Some(at(windows.last)),wide)),Vector.empty,0,None,true)
          Using.resource(f.connection())(c => Sql.exec(c,"VACUUM FULL pony_retrieval_enabled_accounts"))
          refuse(Refusal.SourceChanged)(p.pageWithEvidence(Kind.Message,Some(at(expected.last)),wide))
          refuse(Refusal.NotReady)(p.pageWithEvidence(Kind.ValueBlock,Some(at(windows.last)),wide))
        }})
      }
    }
  }

  test("a full resumed record-key page does not certify EOF across a singleton epoch boundary") {
    import PostgresTransferPreparation.ConsumedFrontier
    owned { f =>
      f.db.initialize()
      val ordered = Vector.tabulate(3) { i =>
        val message = PublicationFixtures.message(s"singleton-key-$i",0,"one message in this epoch")
        val input = PublicationFixtures.request(List(message),Some(UploadFixtures.source()))
        val (_,epoch) = PostgresFrozenTransferArchiveBatchFixture.writeProduct(f,input)
        Record.RecordKey(ArchiveOrigin.Epoch(epoch.get),0,Digest.hash(utf8(message.id)))
      }.sortBy(key)(using keyOrder)
      val Vector(a,b,c) = ordered: @unchecked
      val fence = current(f.db)
      val frozen = run(fence.freeze(request()))
      def at(r: Record): Cursor = Cursor(Kind.RecordKey,ExportWitness.Source(frozen).snapshot,CursorPosition.Keyset(key(r)))
      withBase { base =>
        run(opened(f.db,f.config,fence,frozen,base).use { p => p.prepareForSeal(wide,one) *> IO {
          val middle = run(p.pageWithEvidence(Kind.RecordKey,Some(at(a)),one))
          assertEquals(middle.page,Page(Vector(b),Some(at(b))))
          val following = run(p.pageWithEvidence(Kind.RecordKey,middle.page.next,one))
          assertEquals(following.page.records,Vector(c))
          assertEquals((middle.evidence.examined,middle.evidence.consumed),(1,1))
          assertEquals(middle.evidence.through,ConsumedFrontier.Through(at(b)))
          assert(!middle.evidence.exhausted,"the resumed seek returned a successor without proving the end of the stream")
          val terminal = run(p.pageWithEvidence(Kind.RecordKey,Some(at(b)),Bounds(2,wide.bytes)))
          assertEquals(terminal.page,Page(Vector(c),None))
          assert(terminal.evidence.exhausted)
        }})
      }
    }
  }

  test("an opaque session continuation is checked by its issuer even when the resumed native read is empty") {
    import PostgresTransferPreparation.ConsumedFrontier
    owned { f =>
      f.db.initialize()
      val (_,actor) = AccountFixtures.session(new Auth(f.db,f.config),"a")
      val fence = current(f.db)
      val frozen = run(fence.freeze(request()))
      withBase { base =>
        val open = opened(f.db,f.config,fence,frozen,base)
        val terminal = run(open.use { p => p.prepareForSeal(wide,one) *> IO {
          val start = run(p.pageWithEvidence(Kind.BrowserSession,None,one))
          assertEquals(start.evidence.consumed,1)
          val cursor = decodeCursor(encodeCursor(start.page.next.get))
          val CursorPosition.Account(_,position) = cursor.position: @unchecked
          val index = ponygirls.auth.AccountRecord.Kinds.indexOf(ponygirls.auth.AccountRecord.Sessions)
          assert(position == utf8(s"$index:${actor.credentialHash}"),"wrong native account position")
          assert(start.evidence.through == ConsumedFrontier.Through(cursor))
          val terminal = run(p.pageWithEvidence(Kind.BrowserSession,None,wide))
          assertEquals(terminal.page.records,start.page.records)
          assertEquals(terminal.evidence.consumed,1)
          assert(terminal.evidence.exhausted && terminal.evidence.emitted.isEmpty)
          assertEquals(terminal.evidence.through,ConsumedFrontier.Unsupported)
          cursor
        }})
        run(open.use { p => IO {
          val CursorPosition.Account(_,position) = terminal.position: @unchecked
          val wrong = terminal.copy(position=CursorPosition.Account(uuid(),position))
          refuse(Refusal.InvalidCursor)(p.pageWithEvidence(Kind.BrowserSession,Some(wrong),wide))
          val end = run(p.pageWithEvidence(Kind.BrowserSession,Some(terminal),wide))
          assertEquals(end.page,Page(Vector.empty,None))
          assertEquals((end.evidence.consumed,end.evidence.examined,end.evidence.nativeBytes),(0,0,Some(0L)))
          assertEquals(end.evidence.through,ConsumedFrontier.Unsupported)
          assert(end.evidence.exhausted)
        }})
      }
    }
  }

  test("separate walks survive controlled stops and a different frame bound; semantic and raw windows use their owning reader") {
    owned { fixture =>
      fixture.db.initialize()
      val noise = new Array[Byte](BlockBytes*3/4+65536)
      new Random(47L).nextBytes(noise)
      val config = fixture.config.copy(annotation=fixture.config.annotation.copy(model=Base64.getEncoder.withoutPadding().encodeToString(noise)))
      Using.resource(new Database(config,IndexProfileCatalog.current(config))) { db =>
        db.initialize()
        val configured = db.profiles.preferred
        val semantic = canonicalJson(configured.descriptor)
        assert(semantic.size > BlockBytes)
        val original = fixture.db.profiles.preferred
        val oracle = Vector(
          Record.Profile(original.profile,original.embedding.id,original.policy.toString,Value.SemanticJson(original.descriptor)),
          Record.Profile(configured.profile,configured.embedding.id,configured.policy.toString,
            Value.Blocked(ValueForm.SemanticJson,ValueRef(semantic.size,Digest.hash(semantic))))
        ).sortBy(key)(using keyOrder)
        val auth = new Auth(db,config)
        val (_, actor) = AccountFixtures.session(auth,"a")
        val operation = ClientEnvelope(uuid(),Operation.CreateGroup("prepared source"))
        auth.mutate(actor,operation)
        val mutation = Value.SemanticJson(ProductWire.encode(Result.codecJson,auth.receipt(actor,operation.requestId)))
        // Registering another annotation profile doesn't retarget the existing owners.
        val archive = new PostgresArchive(fixture.db,fixture.config)
        val ingest = archive.ingest("a",PgFixtures.snapshot())
        val claim = archive.claim(archive.knownProfiles,ClaimScope.Owner("a"),300).get
        assertEquals(claim.jobId,ingest.jobId)
        def decision(summary: String): Json = {
          import ProblemPassages.{Decision, Part, Point}
          CheckpointJson.decision(Decision(Vector(Part(Point(0,0),Point(1,0),false,summary,Nil))))
        }
        val scalar = "😀"
        val prefix = utf8(decision(scalar).noSpaces).indexOfSlice(utf8(scalar))
        assert(prefix >= 0)
        val accepted = decision("x" * (BlockBytes-prefix-1) + scalar)
        val opaque = utf8(accepted.noSpaces)
        assertEquals(opaque.indexOfSlice(utf8(scalar)),BlockBytes-1)
        val input = Json.arr(Json.fromString("fixture window"),Json.Null)
        val work = IndexCheckpoints.annotation(claim,0,input)
        archive.checkpoint(claim,work,accepted)
        assert(archive.checkpoint(claim,work).contains(accepted))
        archive.fail(claim,"model-timeout",IndexingStage.Annotation)
        val fence = current(db)
        val frozen = run(fence.freeze(request()))
        val snap = ExportWitness.Source(frozen).snapshot
        withBase { base =>
          var armed = false
          val stop = PostgresTransferOrderDirectory.configured(PostgresTransferOrderDirectory.SortBudget,cut =>
            if (armed && cut == "runs-forced") throw new Cut)
          intercept[Cut](run(PostgresTransferPreparation.openWith(fence,frozen,base,db.profiles,
            config.indexingPolicy.defaultEnabled,None,stop).use { p =>
            IO { armed = true } *> p.orderStep(Kind.Origin,false)
          }))
          val first = run(opened(db,config,fence,frozen,base).use { p =>
            p.prepareOrder *> IO {
              val shortened = Bounds(wide.records,oracle.map(encode(_).size.toLong).max)
              refuse(Refusal.NotReady)(p.page(Kind.Profile,None,wide))
              refuse(Refusal.NotReady)(p.page(Kind.ValueBlock,None,wide))
              val prefix = run(p.recordParentsStep(Kind.Profile,shortened)).get
              assert(prefix.records == oracle.take(1) && prefix.next.nonEmpty)
              prefix
            }
          })
          val profiles = run(opened(db,config,fence,frozen,base).use { p => IO {
            val rest = run(p.recordParentsStep(Kind.Profile,wide)).get
            assert(rest.next.isEmpty)
            val profiles = first.records ++ rest.records
            assert(profiles == oracle)
            profiles
          }})
          val eof = run(opened(db,config,fence,frozen,base).use { p => IO {
            val selected = profiles.collectFirst { case row: Record.Profile if row.id == configured.profile => row }.get
            assert(selected.descriptor == Value.Blocked(ValueForm.SemanticJson,ValueRef(semantic.size,Digest.hash(semantic))))
            val recorded = run(p.compareParentsStep(Kind.Profile,wide)).get
            assert(recorded.records == profiles)
            refuse(Refusal.NotReady)(p.page(Kind.ValueBlock,None,wide))
            run(p.prepareForSeal(one,wide))
            assert(scan(p,Kind.Profile,one) == oracle)
            assert(scan(p,Kind.Space,one).contains(Record.Space(configured.embedding.id,configured.embedding.dimensions,Value.SemanticJson(configured.embedding.json))))
            assert(scan(p,Kind.Mutation,one).exists {
              case row: Record.Mutation => row.request == operation.requestId && row.result == mutation
              case _ => false
            })
            assert(scan(p,Kind.Revision,one).exists { case row: Record.Revision => row.id.session == ingest.sessionId; case _ => false })
            assert(scan(p,Kind.Job,one).exists { case row: Record.Job => row.job == claim.jobId; case _ => false })
            assert(scan(p,Kind.IndexExpectation,one).exists { case row: Record.IndexExpectation => row.session == ingest.sessionId; case _ => false })
            val account = run(p.page(Kind.Fingerprint,None,one))
            val native = decodeCursor(encodeCursor(account.next.get))
            assert(account.records ++ scan(p,Kind.Fingerprint,wide,Some(native)) == scan(p,Kind.Fingerprint,wide))
            val CursorPosition.Account(_,position) = native.position: @unchecked
            refuse(Refusal.InvalidCursor)(p.page(Kind.Fingerprint,Some(native.copy(position=CursorPosition.Account(uuid(),position))),wide))
            refuse(Refusal.InvalidCursor)(p.page(Kind.User,Some(native),wide))
            val checkpoint = scan(p,Kind.Checkpoint,one).collectFirst { case row: Record.Checkpoint if row.id.run.job == claim.jobId => row }.get
            assert(checkpoint.payload == Value.Blocked(ValueForm.Opaque,ValueRef(opaque.size,Digest.hash(opaque))))
            refuse(Refusal.Limit)(p.page(Kind.ValueBlock,None,Bounds(1,1L)))
            val blocks = scan(p,Kind.ValueBlock,one)
            assert(blockBytes(blocks,key(selected),ValueField.Descriptor) == semantic)
            assert(blockBytes(blocks,key(checkpoint),ValueField.Payload) == opaque)
            val after = Cursor(Kind.ValueBlock,snap,CursorPosition.Keyset(key(blocks.last)))
            assert(run(p.page(Kind.ValueBlock,Some(after),one)).records.isEmpty)
            decodeCursor(encodeCursor(after))
          }})
          run(opened(db,config,fence,frozen,base).use { p => IO {
            assert(run(p.page(Kind.ValueBlock,Some(eof),wide)) == Page(Vector.empty,None))
            val cancel = run(fence.beginCancel(frozen.request.id))
            refuse(Refusal.SourceChanged)(p.page(Kind.ValueBlock,Some(eof),one))
            run(fence.thaw(cancel,negative(cancel),None))
          }})
          val fresh = run(fence.freeze(request()))
          refuse(Refusal.SourceChanged)(opened(db,config,fence,fresh,base).use(_ => IO.unit))
          withBase { empty =>
            refuse(Refusal.InvalidCursor)(opened(db,config,fence,fresh,empty).use(_.page(Kind.ValueBlock,Some(eof),one)))
          }
        }
      }
    }
  }

  test("a physical rewrite refuses the resumed order walk and a published block EOF") {
    owned { f =>
      f.db.initialize()
      val fence = current(f.db)
      val frozen = run(fence.freeze(request()))
      def rewrite(): Unit = Using.resource(f.connection())(c => Sql.exec(c,"VACUUM FULL pony_retrieval_enabled_accounts"))
      withBase { base =>
        val use = opened(f.db,f.config,fence,frozen,base)
        assert(!run(use.use(_.orderStep(Kind.AdmissionAccount,false))))
        rewrite()
        refuse(Refusal.SourceChanged)(use.use(_.orderStep(Kind.AdmissionAccount,false)))
      }
      Vector(Kind.ValueBlock,Kind.User).foreach { first =>
        withBase { base =>
          val use = opened(f.db,f.config,fence,frozen,base)
          run(use.use(_.prepareForSeal(wide,one)))
          run(use.use { p => IO {
            assert(run(p.page(Kind.ValueBlock,None,one)) == Page(Vector.empty,None))
            rewrite()
            refuse(Refusal.SourceChanged)(p.page(first,None,one))
            refuse(Refusal.NotReady)(p.page(Kind.User,None,one))
            refuse(Refusal.NotReady)(p.page(Kind.ValueBlock,None,one))
          }})
          refuse(Refusal.NotReady)(use.use(_.page(Kind.User,None,one)))
          refuse(Refusal.NotReady)(use.use(_.page(Kind.ValueBlock,None,one)))
          refuse(Refusal.SourceChanged)(use.use(_.prepareForSeal(wide,one)))
        }
      }
    }
  }

  test("contention refuses before a second operation can enter the checked read") {
    owned { f =>
      f.db.initialize()
      val fence = current(f.db)
      val frozen = run(fence.freeze(request()))
      val entered = new CountDownLatch(1)
      val release = new CountDownLatch(1)
      val stop = PostgresTransferOrderDirectory.configured(PostgresTransferOrderDirectory.SortBudget,cut =>
        if (cut == "runs-forced") {
          entered.countDown()
          assert(release.await(10,TimeUnit.SECONDS),"fixture did not release its writer")
        })
      withBase { base =>
        run(PostgresTransferPreparation.openWith(fence,frozen,base,f.db.profiles,
          f.config.indexingPolicy.defaultEnabled,None,stop).use { p =>
          p.orderStep(Kind.Origin,false).start.flatMap { first =>
            (IO.blocking(assert(entered.await(5,TimeUnit.SECONDS),"writer did not reach its commit")) *>
              p.orderStep(Kind.Message,false).attempt.timeout(2.seconds))
              .flatMap { got =>
                p.pageWithEvidence(Kind.Message,None,wide).attempt.timeout(2.seconds).map { contending =>
                  assertEquals(contending.left.toOption.collect { case e: TransferFailure => e.code },Some(Refusal.SourceBusy))
                  got
                }
              }
              .guarantee(IO(release.countDown())).flatMap { got =>
                first.joinWithNever.map { _ =>
                  assertEquals(got.left.toOption.collect { case e: TransferFailure => e.code },Some(Refusal.SourceBusy))
                }
              }
          }
        })
      }
    }
  }

  test("no evidence escapes a PostgreSQL transaction lost after directory replacement") {
    import PostgresTransferPreparation.ConsumedFrontier
    owned { f =>
      f.db.initialize()
      val messages = Vector.tabulate(2)(i => chronicle.api.Message(s"replacement-$i",None,"user",s"read $i",None,i))
      val rows = PostgresFrozenTransferArchiveBatchFixture.plant(f,messages,legacy = false).records
      val fence = current(f.db)
      val frozen = run(fence.freeze(request()))
      def at(r: Record): Cursor = Cursor(r.kind,ExportWitness.Source(frozen).snapshot,CursorPosition.Keyset(key(r)))
      var armed = false
      val factory = PostgresTransferOrderDirectory.configured(PostgresTransferOrderDirectory.SortBudget,cut =>
        if (armed && cut == "renamed") {
          armed = false
          Using.resource(f.connection()) { c =>
            // In this fixture's owned database and role, only the one checked call holds an advisory share lock.
            val pids = Sql.rows(c,"""SELECT l.pid FROM pg_catalog.pg_locks l JOIN pg_catalog.pg_stat_activity a USING(pid)
              WHERE l.locktype='advisory' AND l.mode='ShareLock' AND l.granted AND a.datname=pg_catalog.current_database()
              AND a.usename=current_user AND l.pid<>pg_catalog.pg_backend_pid()""")(_.getInt(1))
            assertEquals(pids.size,1)
            assert(Sql.one(c,"SELECT pg_catalog.pg_terminate_backend(?,?)",pids.head,1000)(_.getBoolean(1)).contains(true))
          }
        })
      withBase { base =>
        val cut = PostgresTransferPreparation.openWith(fence,frozen,base,f.db.profiles,f.config.indexingPolicy.defaultEnabled,None,factory)
        intercept[StorageFailure](run(cut.use(p => p.prepareOrder *> IO { armed = true } *>
          p.recordParentsStepWithEvidence(Kind.Message,one))))
        assert(!armed,"the transaction was not lost at the replacement")
        run(opened(f.db,f.config,fence,frozen,base).use { p => IO {
          val resumed = run(p.recordParentsStepWithEvidence(Kind.Message,wide)).get
          assertEquals(resumed.page.records.map(encode),rows.drop(1).map(encode))
          assertEquals(resumed.evidence.through,ConsumedFrontier.Through(at(rows.last)))
          assert(resumed.evidence.exhausted && resumed.evidence.emitted.isEmpty)
          val compared = run(p.compareParentsStepWithEvidence(Kind.Message,wide)).get
          assertEquals(compared.page.records.map(encode),rows.map(encode))
          assertEquals(run(p.recordParentsStepWithEvidence(Kind.Message,wide)),None)
        }})
        val cancel = run(fence.beginCancel(frozen.request.id))
        run(fence.thaw(cancel,negative(cancel),None))
        val fresh = run(fence.freeze(request()))
        refuse(Refusal.SourceChanged)(opened(f.db,f.config,fence,fresh,base).use(_.recordParentsStepWithEvidence(Kind.Message,one)))
      }
    }
  }

  test("an omitted native preparation selection is refused by the separate obligation walk") {
    owned { f =>
      f.db.initialize()
      new PostgresArchive(f.db,f.config).ingest("a",PgFixtures.snapshot())
      val frozen = run(current(f.db).freeze(request()))
      Using.resource(Database.withFactory(f.config,f.db.profiles,new OmitRevisionSelection)) { db =>
        withBase { base =>
          run(opened(db,f.config,current(db),frozen,base).use { p => IO {
            assert(run(p.orderStep(Kind.Origin,false)))
            def census(): IO[Unit] = p.orderStep(Kind.Origin,true).flatMap {
              case true => IO.unit
              case false => census()
            }
            refuse(Refusal.ManifestMismatch)(census())
          }})
        }
      }
    }
  }

  private final class OmitRevisionSelection extends JdbcConnectionFactory {
    private def invoke(target: AnyRef,m: Method,args: Array[AnyRef]): AnyRef =
      try m.invoke(target,Option(args).getOrElse(Array.empty[AnyRef])*)
      catch { case e: InvocationTargetException => throw e.getCause }
    private def proxy[A](t: Class[A])(call: (Method,Array[AnyRef]) => AnyRef): A =
      t.cast(Proxy.newProxyInstance(t.getClassLoader,Array(t),(_,m,a) => call(m,a)))
    def open(url: String, properties: Properties): Connection = {
      val c = DriverManager.getConnection(url,properties)
      proxy(classOf[Connection]) { (method,args) =>
        val result = invoke(c,method,args)
        if (method.getName != "prepareStatement") result
        else {
          val sql = args(0).asInstanceOf[String]
          if (!sql.startsWith("SELECT session_id,revision FROM ONLY ") || !sql.contains("\"ch_revisions\"") ||
            !sql.endsWith("ORDER BY session_id ASC,revision ASC LIMIT 1")) result
          else proxy(classOf[PreparedStatement]) { (m,a) =>
            val reply = invoke(result,m,a)
            if (m.getName != "executeQuery") reply
            else proxy(classOf[ResultSet]) { (read,params) =>
              if (read.getName == "next") java.lang.Boolean.FALSE else invoke(reply,read,params)
            }
          }
        }
      }
    }
  }
}
