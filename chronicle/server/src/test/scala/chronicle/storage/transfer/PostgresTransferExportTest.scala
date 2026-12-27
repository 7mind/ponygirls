package chronicle.storage.transfer

import cats.effect.IO
import cats.effect.unsafe.implicits.global
import chronicle.{Fixtures as PgFixtures, *}
import chronicle.storage.files.DiskByteFixture
import java.nio.file.{Files,Path}
import scala.concurrent.duration.*
import Manifest.*
import PostgresTransferFenceFixture.*
import StoreMigration.{Notice,Result,Step}

final class PostgresTransferExportTest extends munit.FunSuite {
  private val InventedRoot = "a caller cannot retire a real Frozen archive with a self-consistent Verified for an invented root"
  private val Decision = "a dependency rewrite or a winning cancellation between rescan and decision cannot retire"
  private val ClosureFault = "the search closure refuses a surplus native position before touching a pristine target"
  private val IdentityRow = "a source that holds an identity of provider sign-in is refused before a pristine target is touched; the same source without one is sealed"
  private val VerifiedResume = "reopened PostgreSQL bytes and standalone life reach Verified; only the real re-sealed retirement completes"
  // Q619, seconds; columns are the owned PostgreSQL runs' starting loads.
  //                        28.06     28.33 (successful body)     31.52      17.91     limit (3x max, next 15s)
  // InventedRoot           11.343    10.975 (10.955)             11.718†    11.451     45s
  // Decision               26.170    22.345 (22.343)             23.861     22.615     90s
  // ClosureFault           12.562    12.017 (12.015)             11.756     11.066     45s
  // VerifiedResume         82.438*   85.668* (85.664)            86.813     81.323    270s
  // * JUnit rejected the default 30s limit. † Deliberate 1ms probe of the per-case limit.
  // IdentityRow: two sources, each as ClosureFault's one; its bound is twice that case's.
  private val limits = Map(InventedRoot -> 45.seconds,Decision -> 90.seconds,ClosureFault -> 45.seconds,IdentityRow -> 90.seconds,VerifiedResume -> 270.seconds)
  @volatile private var running = Option.empty[String]
  override def munitTimeout: Duration = running.flatMap(limits.get).getOrElse(super.munitTimeout)
  override def munitTestTransforms: List[TestTransform] = super.munitTestTransforms :+
    new TestTransform("bound of the running export case",t => t.withBody { () =>
      running = Some(t.name); try t.body() finally running = None
    })

  private val wide = Bounds.Production
  private val one = Bounds(1,wide.bytes)
  private def run[A](io: IO[A]): A = io.unsafeRunSync()
  private def refuses(code: Refusal)(io: IO[?]): Unit = assertEquals(intercept[TransferFailure](run(io)).code,code)
  private def source(f: PostgresTransferFenceFixture.Fixture, fence: PostgresTransferFence, dir: Path): StoreRetirement =
    new PostgresTransferExport(fence,dir,f.db.profiles,f.config.indexingPolicy.defaultEnabled,one,wide,None)
  private def memory(f: PostgresTransferFenceFixture.Fixture, base: Path)(use: (StoreRetirement,Fixtures.Pair,FreezeRequest,java.util.UUID) => Unit): Unit = {
    val src = source(f,current(f.db),base)
    val SourceStanding.Active(archive) = run(src.standing): @unchecked
    val h = Fixtures.header(Placement.Store).copy(archive=archive,deployment=stored.deployment,adoption=stored.adoption,
      accountKeyIdentity=stored.accountKeyIdentity,policy=stored.policy)
    val empty = Fixtures.Seed(h,Vector.empty,Map.empty)
    run(Fixtures.observingSource(empty,Fixtures.Options(),src.standing).use { pair =>
      IO.blocking(use(src,pair,request().copy(successor=pair.targetId),archive))
    })
  }
  private def runner(src: StoreRetirement, target: StoreImport, archive: java.util.UUID, request: FreezeRequest,
    report: Notice => IO[Unit]) = new StoreMigration(src,target,None,archive,request,wide,IO.pure(false),report)
  private def rows(v: ExportView, kind: Kind, after: Option[Cursor]): IO[Vector[Record]] =
    v.page(kind,after).flatMap(p => p.next.fold(IO.pure(p.records))(c => rows(v,kind,Some(c)).map(p.records ++ _)))

  test(InventedRoot) {
    owned { f => DiskByteFixture.fresh { base =>
      f.db.initialize(); val src = source(f,current(f.db),base)
      val frozen = run(src.freeze(request()))
      val wrong = Reservation(frozen,digest("not the sealed archive"))
      refuses(Refusal.WrongReservation)(src.retire(wrong,proof(wrong)))
      assertEquals(run(src.standing),SourceStanding.Frozen(frozen))
    }}
  }

  // Cut on a decision's first advisory lock, after this connection factory has seen frozen read
  // transactions. Neither the decision lock nor a reader transaction is held by the cut.
  private final class CutBeforeDecision extends ponygirls.runtime.JdbcConnectionFactory {
    import java.lang.reflect.{InvocationTargetException,Proxy}
    import java.sql.{Connection,DriverManager}
    import java.util.concurrent.atomic.{AtomicBoolean,AtomicReference}
    private val armed = new AtomicReference[() => Unit]()
    private val read = new AtomicBoolean(false)
    def during[A](winner: => Unit)(use: => A): A = {
      read.set(false); armed.set(() => winner)
      try use finally assert(armed.getAndSet(null) == null,"no post-read decision reached the cut")
    }
    def open(url: String, props: java.util.Properties): Connection = {
      val c = DriverManager.getConnection(url,props)
      Proxy.newProxyInstance(classOf[Connection].getClassLoader,Array(classOf[Connection]),(_,m,args) => {
        if (m.getName == "prepareStatement" && armed.get() != null) {
          if (args(0) == "SET TRANSACTION ISOLATION LEVEL READ COMMITTED, READ ONLY") read.set(true)
          if (args(0) == PostgresTransferFence.StartLock && read.get()) Option(armed.getAndSet(null)).foreach(_())
        }
        try m.invoke(c,Option(args).getOrElse(Array.empty[Object])*) catch { case e: InvocationTargetException => throw e.getCause }
      }).asInstanceOf[Connection]
    }
  }

  test(Decision) {
    owned { f => DiskByteFixture.fresh { base =>
      import scala.util.Using
      f.db.initialize()
      val ordinary = current(f.db)
      val frozen = run(ordinary.freeze(request()))
      val initial = source(f,ordinary,base)
      val r = Reservation(frozen,run(initial.exporting(wide)(ExportView.scan(_,wide))).root)
      val cut = new CutBeforeDecision
      Using.resource(Database.withFactory(f.config,f.db.profiles,cut)) { db =>
        val src = source(f,current(db),base)
        cut.during(Using.resource(f.connection())(c => Sql.exec(c,"VACUUM FULL pony_retrieval_memberships"))) {
          refuses(Refusal.SourceChanged)(src.retire(r,proof(r)))
        }
        assertEquals(run(src.standing),SourceStanding.Frozen(frozen))
        DiskByteFixture.fresh { other =>
          val rebuilt = source(f,current(db),other)
          cut.during(run(ordinary.beginCancel(frozen.request.id))) {
            refuses(Refusal.WrongRetirement)(rebuilt.retire(r,proof(r)))
          }
          assertEquals(run(src.standing),SourceStanding.Cancelling(run(ordinary.beginCancel(frozen.request.id))))
        }
      }
    }}
  }

  test(ClosureFault) {
    import ponygirls.retrieval.postgres.ManifestTransferSearch as Library
    owned { f => DiskByteFixture.fresh { base =>
      f.db.initialize(); val (published,_) = PublicationPiecesContract.publishOne(new PostgresArchive(f.db,f.config),f.config,List(0.125,-0.5,0.875))
      def encoded(s: String) = java.util.Base64.getUrlEncoder.withoutPadding().encodeToString(utf8(s).toArray)
      assertEquals(f.db.transaction(c => Sql.exec(c,s"""INSERT INTO ${Library.Verified}
        SELECT namespace,token,chunk_count,? FROM ${Library.Heads} WHERE raw_source=pg_catalog.convert_to(?,'UTF8')
          AND namespace=?""",encoded(uuid().toString),published.session.toString,encoded(SessionProjection.piecesNamespace))),1)
      memory(f,base) { (src,pair,req,archive) =>
        val target = pair.target
        val before = run(target.standing(Some(req.id)))
        assert(before.isInstanceOf[TargetStanding.Empty])
        refuses(Refusal.InvalidDensity)(runner(src,target,archive,req,_ => IO.unit).run)
        assertEquals(run(target.standing(Some(req.id))),before)
        assertEquals(run(pair.linkedRecords),0)
        val SourceStanding.Frozen(frozen) = run(src.standing): @unchecked
        assertEquals(frozen.request,req)
      }
    }}
  }

  test(IdentityRow) {
    owned { f => DiskByteFixture.fresh { base =>
      f.db.initialize(); val src = source(f,current(f.db),base)
      run(src.freeze(request()))
      run(src.exporting(wide)(ExportView.scan(_,wide)))
    }}
    owned { f => DiskByteFixture.fresh { base =>
      f.db.initialize()
      assertEquals(f.db.transaction(c => Sql.exec(c,"""INSERT INTO ponygirls_account_identities(key,provider,scope,subject,outcome,created_at,checked_at)
        VALUES(repeat('0',64),'acme','example.org','subject-1','admit',clock_timestamp(),clock_timestamp())""")),1)
      memory(f,base) { (src,pair,req,archive) =>
        val target = pair.target
        val before = run(target.standing(Some(req.id)))
        assert(before.isInstanceOf[TargetStanding.Empty])
        refuses(Refusal.SourceLayout)(runner(src,target,archive,req,_ => IO.unit).run)
        assertEquals(run(target.standing(Some(req.id))),before)
        assertEquals(run(pair.linkedRecords),0)
      }
    }}
  }

  test(VerifiedResume) {
    owned { f => DiskByteFixture.fresh { base =>
      f.db.initialize()
      val archive = new PostgresArchive(f.db,f.config) {
        override protected def piecesPreparationLane(l: PiecesPreparation.CandidateLane): PiecesPreparation.CandidateLane = PiecesFillFixture.noPreparation(l)
        override protected def installPreparedPieces(work: => Unit): Unit = ()
      }
      val (published,_) = PublicationPiecesContract.publishOne(archive,f.config,List(0.125,-0.5,0.875))
      val life = f.db.searchUnits.writeJoined { (_,_,p,_) =>
        val raw = published.session.toString
        assert(p.manifestHead(raw).isEmpty)
        p.createIncarnation(raw,p.incarnation(raw))(true)
      }
      val messages = List(PublicationFixtures.message("first",0,"first line"))
      val first = PublicationFixtures.request(messages)
      val last = PublicationFixtures.request(messages :+ PublicationFixtures.message("later",1,"next é line"),Some(first.source),1)
      val receipt = archive.ingest("a",first); archive.ingest("a",last)
      memory(f,base) { (src,pair,req,archiveId) =>
        val frozen = run(src.freeze(req))
        val narrow = run(src.exporting(one)(ExportView.scan(_,one)))
        val reopenedWithoutProof = source(f,current(f.db),base)
        refuses(Refusal.NotReady)(reopenedWithoutProof.exporting(one)(_.page(Kind.User,None)))
        val middle = utf8(last.files.head.content)
        val file = run(src.exporting(wide) { v => for {
          r <- rows(v,Kind.Revision,None)
          cuts <- rows(v,Kind.RevisionFile,None)
        } yield {
          val hist = r.collect { case r: Record.Revision if r.id.session == receipt.sessionId => r.id }.toSet
          assertEquals(hist,Set(RevisionId(receipt.sessionId,1),RevisionId(receipt.sessionId,2)))
          cuts.collectFirst { case c: Record.RevisionFile if c.revision == RevisionId(receipt.sessionId,2) => c.origin }.get
        }})
        val split = utf8(first.files.head.content).length
        val opened = run(src.exporting(one)(v => v.page(Kind.User,None).as(v)))
        refuses(Refusal.SourceChanged)(opened.page(Kind.File,None))
        refuses(Refusal.SourceChanged)(opened.fileWindow(file,0L,1))
        val a = run(src.exporting(one)(_.fileWindow(file,0L,split)))
        val b = run(src.exporting(wide)(_.fileWindow(file,split,middle.size-split)))
        assertEquals(a ++ b,middle)
        val seen = new java.util.concurrent.atomic.AtomicBoolean(false)
        def stopAtRetire(n: Notice): IO[Unit] = n match {
          case Notice.At(Step.Retire) => IO(seen.set(true)) *> IO.raiseError(TransferFailure(Refusal.Interrupted))
          case _ => IO.unit
        }
        val target = pair.target
        refuses(Refusal.Interrupted)(runner(src,target,archiveId,req,stopAtRetire).run)
        assert(seen.get())
        val TargetStanding.Verified(v) = run(target.standing(Some(req.id))): @unchecked
        assertEquals(v.reservation,Reservation(frozen,narrow.root))
        assertEquals(run(src.standing),SourceStanding.Frozen(frozen))
        val targetBytes = run(target.exporting(one)(_.fileWindow(file,split,middle.size-split)))
        assertEquals(targetBytes,middle.drop(split))
        val expectations = run(target.exporting(one)(rows(_,Kind.IndexExpectation,None)))
        val carried = expectations.collectFirst { case r: Record.IndexExpectation if r.session == published.session && r.namespace == SessionProjection.piecesNamespace => r }.get
        assertEquals((carried.incarnation,carried.live,carried.installation),(life.epoch,life.live,None))
        val invented = Retirement(v.reservation,v,uuid())
        refuses(Refusal.WrongRetirement)(target.complete(v,invented,None))
        f.reopened { fence => DiskByteFixture.fresh { rebuilt =>
          val again = source(f,fence,rebuilt)
          val importer = run(pair.reopenTarget)
          // Same marker, guards, successor and both real target heads. A detached earlier digest
          // cannot detect a different valid epoch row when resuming directly from Verified.
          val epoch = f.db.transaction(c => Sql.one(c,"SELECT revision FROM ONLY ch_security_epoch")(_.getLong(1)).get)
          def setEpoch(n: Long): Unit = f.db.transaction { c =>
            Sql.exec(c,"ALTER TABLE ONLY ch_security_epoch DISABLE TRIGGER ch_transfer_frozen")
            assertEquals(Sql.exec(c,"UPDATE ONLY ch_security_epoch SET revision=?",n),1)
            Sql.exec(c,"ALTER TABLE ONLY ch_security_epoch ENABLE ALWAYS TRIGGER ch_transfer_frozen"); ()
          }
          setEpoch(Math.incrementExact(epoch))
          refuses(Refusal.WrongReservation)(runner(again,importer,archiveId,req,_ => IO.unit).run)
          assertEquals(run(importer.standing(Some(req.id))),TargetStanding.Verified(v))
          setEpoch(epoch)
          assertEquals(run(again.standing),SourceStanding.Frozen(frozen))
          val stale = v.reservation.copy(frozen=frozen.copy(request=req.copy(successor=req.successor.copy(instance=uuid()))))
          refuses(Refusal.WrongRetirement)(again.retire(stale,proof(stale)))
          assertEquals(run(again.standing),SourceStanding.Frozen(frozen))
          def beforeComplete(n: Notice): IO[Unit] = n match {
            case Notice.At(Step.Complete) => IO.blocking(refuses(Refusal.WrongRetirement)(importer.complete(v,invented,None)))
            case _ => IO.unit
          }
          val Result.Finished(c) = run(runner(again,importer,archiveId,req,beforeComplete).run): @unchecked
          assertEquals(run(importer.complete(v,c.retirement,None)),c)
          assertEquals(run(again.standing),SourceStanding.Retired(c.retirement))
          val noScratch = source(f,fence,Files.createTempFile(base,"not-a-directory",null))
          assertEquals(run(noScratch.retire(v.reservation,v)),c.retirement)
          val otherRoot = v.reservation.copy(root=digest("not the retired root"))
          refuses(Refusal.WrongRetirement)(noScratch.retire(otherRoot,v.copy(reservation=otherRoot)))
          refuses(Refusal.WrongRetirement)(noScratch.retire(stale,proof(stale)))
          refuses(Refusal.WrongRetirement)(noScratch.retire(v.reservation,v.copy(readHead=v.readHead.copy(token=Vector.empty))))
          refuses(Refusal.WrongRetirement)(noScratch.retire(v.reservation,v.copy(verifiedHead=v.verifiedHead.copy(token=Vector.empty))))
          refuses(Refusal.SourceChanged)(again.beginCancel(req.id))
          // Unavailable scratch neither invalidates nor reverses the retirement: the known outcome, and a cleanup failure
          // the command can retry.
          assertEquals(run(runner(noScratch,importer,archiveId,req,_ => IO.unit).run),
            Result.CleanupIncomplete(TransferTerminal.Completed(c),StoreMigration.CleanupFailure(Refusal.SourceLayout)))
          assertEquals(run(noScratch.standing),SourceStanding.Retired(c.retirement))
        }}
      }
    }}
  }
}
