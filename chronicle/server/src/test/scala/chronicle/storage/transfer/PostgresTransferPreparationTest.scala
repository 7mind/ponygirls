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
import ponygirls.retrieval.ProjectionAttribute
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

  test("the expected and independently installed attribute streams materialize the product pairs on the value grid") {
    val started = System.nanoTime()
    owned { f =>
      import ProblemPassages.{Decision, Part, Point}
      f.db.initialize()
      val archive = new PostgresArchive(f.db,f.config)
      // Each scalar expands to six canonical bytes; use distinct tags near the product's tag bound
      // rather than paying for extra pieces. The parent comparison doesn't need singleton framing.
      val count = 166
      val input = PublicationFixtures.request(List.tabulate(count)(i => PublicationFixtures.message(s"m$i",i,"x")))
      val session = archive.ingest("a",input).sessionId
      val claim = archive.claim(Set(f.config.profile),ClaimScope.Owner("a"),300).get
      def tags(position: Int): List[String] = List.tabulate(ProblemPassages.maximumTags) { j =>
        val number = position*ProblemPassages.maximumTags+j
        val digits = Iterator.iterate(number)(_ / 7).take(5).map(n => (1 + n % 7).toChar).mkString
        digits + "\u0001"*(ProblemPassages.tagScalars-digits.length)
      }
      val rows = ProblemPublicationFixtures.build(claim,(window,_) => Decision(window.fragments.zipWithIndex.map { (part,i) =>
        Part(Point(i,0),Point(i+1,0),false,"recorded observation",tags(part.messagePosition))
      }))
      assert(archive.publishProblems(claim,ProblemsPublication.rows(rows)))
      val generation = archive.session("a",session).view.generationId.get
      val attrs = SessionProjection.publishedAttributes(SessionProjection.Publication(generation,1,None,input.metadata,
        List.tabulate(count)(tags).flatten)).sorted(using ProjectionAttribute.ordering)
      val expected = canonicalJson(Json.fromValues(attrs.map(p => Json.arr(Json.fromString(p.key.value),Json.fromString(p.value.value)))))
      assert(expected.size > BlockBytes)
      val fence = current(f.db)
      val frozen = run(fence.freeze(request()))
      val planted = System.nanoTime()
      withBase { base =>
        val kinds = Vector(Kind.IndexExpectation,Kind.IndexInstallation)
        val reference = Value.Blocked(ValueForm.SemanticJson,ValueRef(expected.size,Digest.hash(expected)))
        val use = opened(f.db,f.config,fence,frozen,base)
        val parents = run(use.use { p =>
          def record(k: Kind): IO[Vector[Record]] = p.recordParentsStep(k,wide).flatMap {
            case Some(page) if page.next.nonEmpty => record(k).map(page.records ++ _)
            case Some(page) => IO.pure(page.records)
            case None => IO.pure(Vector.empty)
          }
          p.prepareOrder *> record(kinds.head).flatMap { expectedRows =>
            record(kinds.last).flatMap { installedRows =>
              p.prepareForSeal(wide,wide).as((expectedRows ++ installedRows).filter { row =>
                values(row).contains(ValueField.Attributes -> reference)
              })
            }
          }
        })
        assertEquals(parents.map(_.kind),kinds)
        val prepared = System.nanoTime()
        run(use.use { p => IO {
          val blocks = scan(p,Kind.ValueBlock,wide)
          parents.foreach(r => assert(blockBytes(blocks,key(r),ValueField.Attributes) == expected))
        }})
        println(s"streamed transfer fixture ms: plant=${(planted-started)/1000000L} prepare=${(prepared-planted)/1000000L} reopen and blocks=${(System.nanoTime()-prepared)/1000000L}")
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
