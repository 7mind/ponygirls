package chronicle.storage.transfer

import cats.effect.IO
import cats.effect.unsafe.implicits.global
import chronicle.{Fixtures as PgFixtures, *}
import chronicle.api.*
import chronicle.storage.transfer.Manifest.*
import java.util.UUID
import ponygirls.retrieval.{ManifestRecord, RetrievalReads}
import ponygirls.retrieval.lexical.LexicalRule
import scala.concurrent.duration.*

// The integration unit supplies the second leg using the order index under the durable directory.
private[chronicle] abstract class PostgresFrozenTransferSearchContract extends munit.FunSuite {
  import PostgresTransferFenceFixture.*
  import PostgresFrozenTransferSearchNative.{heads,pieces,namespaces}

  override val munitTimeout = 2.minutes
  protected def volume(): (Frozen,Set[Kind]) => PostgresTransferOrderSeam.Index
  private val one = Bounds(1,Bounds.Production.bytes)
  private def run[A](io: IO[A]): A = io.unsafeRunSync()
  private def prepare(f: PostgresTransferFence,w: Frozen,r: PostgresFrozenTransferSearch): Unit = {
    r.orderKinds.foreach { kind =>
      def scan(step: PostgresTransferFence.ReadSession => Boolean): Unit = {
        var steps = 0
        var done = false
        while (!done) {
          done = run(f.readFrozen(w)(step))
          steps += 1
          assert(steps < 200,"fixture walk did not terminate")
        }
      }
      scan(r.prepare(_,kind))
      scan(r.compare(_,kind))
    }
  }
  private def scan(f: PostgresTransferFence,w: Frozen,r: PostgresFrozenTransferSearch,k: Kind,b: Bounds,
    after: Option[Cursor] = None): Vector[Record] = {
    val out = Vector.newBuilder[Record]
    var next = after
    var steps = 0
    var done = false
    while (!done) {
      val p = run(f.readFrozen(w)(r.parents(_,w,k,next,b)))
      out ++= p.read.page.records
      next = p.read.page.next.map(c => decodeCursor(encodeCursor(c)))
      done = next.isEmpty
      steps += 1
      assert(steps < 100,"fixture page did not terminate")
    }
    out.result()
  }

  private def collect[A](advance: A => String)(read: Option[String] => List[A]): Vector[A] = {
    val out = Vector.newBuilder[A]
    var next = Option.empty[String]
    var done = false
    while (!done) {
      val got = read(next)
      out ++= got
      next = got.lastOption.map(advance)
      done = next.isEmpty
    }
    out.result()
  }

  private val partitions = Set(Kind.IndexExpectation,Kind.IndexPiece,Kind.AdmissionAccount,Kind.AdmissionMember,Kind.IndexOmission)
  private def search(f: PostgresTransferFenceFixture.Fixture,w: Frozen,open: (Frozen,Set[Kind]) => PostgresTransferOrderSeam.Index): PostgresFrozenTransferSearch =
    new PostgresFrozenTransferSearch(w,PostgresTransferDatumRenderer,open(w,partitions),f.db.profiles,f.config.indexingPolicy.defaultEnabled)

  test("freeze, bounded seeks and reopen preserve real head, publication, omission and admission evidence") {
    owned { fixture =>
      val f = fixture
      val db = f.db
      db.initialize()
      val archive = new PostgresArchive(db,f.config)
      val (published,_) = PublicationPiecesContract.publishOne(archive,f.config,List(0.125,-0.5,0.875))
      val small = new PostgresArchive(db,f.config) { override protected def piecesCountLimit: Int = 0 }
      val (omitted,_) = PublicationPiecesContract.publishOne(small,f.config,List(0.25,0.5,0.875))
      val draft = archive.ingest("a",PgFixtures.snapshot())
      val authority = new PostgresOwnerMutations(new PostgresAccountUnits(db))
      val auth = new Auth(db,f.config)
      val (_,actor) = AccountFixtures.session(auth,"a")
      val group = auth.mutate(actor,ClientEnvelope(uuid(),Operation.CreateGroup("transfer test"))).asInstanceOf[Result.Mutation].receipt.entityId.get
      assert(authority.groups("a").groups.exists(_.id == group))

      val (expectedHeads,expectedAdmissions,expectedReceipts) = db.searchUnits.readForFill { (c,p,h) =>
        val all = Vector(pieces -> p,heads -> h)
        val installed = all.flatMap { (n,r) => collect((a: ManifestRecord) => a.source)(r.manifestRecords(_,8)).map(n -> _) }
        val admissions = all.flatMap { (n,r) =>
          r.admissionAccounts(None,16).rows.map(a => Record.AdmissionAccount(n,a)) ++
            r.admissionMemberships(None,16).rows.map(e => Record.AdmissionMember(n,e.account,e.group))
        }
        val journal = new PostgresPiecesPreparation(c)
        (installed,admissions,journal.latest(PiecesPreparationJournal.Key(omitted.session,omitted.generation)).get)
      }
      val expectedContent = db.searchUnits.readForFill { (c,_,_) =>
        val reader = new PostgresPublicationPieces(c)
        reader.pieces(reader.plan(PublicationPieces.Target.Verify(published.session,published.generation)),0,2,PublicationPieces.Selection.Whole)
      }
      val fence = current(db)
      val witness = run(fence.freeze(request()))
      val open = volume()
      def reader(kinds: Set[Kind]): PostgresFrozenTransferSearch = new PostgresFrozenTransferSearch(witness,PostgresTransferDatumRenderer,
        open(witness,kinds),db.profiles,f.config.indexingPolicy.defaultEnabled)
      val k = Set(Kind.IndexExpectation,Kind.IndexPiece,Kind.AdmissionAccount,Kind.AdmissionMember,Kind.IndexOmission)
      val r = reader(k)
      prepare(fence,witness,r)
      val all = r.kinds.toVector.map { k =>
        val data = scan(fence,witness,r,k,one)
        assertEquals(scan(fence,witness,r,k,Bounds.Production),data)
        k -> data
      }.toMap
      val installations = all(Kind.IndexInstallation).collect { case i: Record.IndexInstallation => i }
      assertEquals(installations.map(i => (i.id.namespace,i.id.session.toString,i.id.version,i.pieceCount,i.projectionDigest.hex)).toSet,
        expectedHeads.map((n,h) => (n,h.source,h.head.pin.version,h.chunkCount,h.digest)).toSet)
      assert(installations.exists(i => i.id.session == draft.sessionId && i.id.namespace == heads))
      expectedHeads.foreach { (namespace,record) =>
        val row = installations.find(i => i.id.namespace == namespace && i.id.session.toString == record.source).get
        val mode = record.mode match {
          case ponygirls.retrieval.ManifestMode.WordsOnly => (None,None,None)
          case ponygirls.retrieval.ManifestMode.Vectors(p,f) =>
            (Some(p.id),Some(p.space.id),Some(PostgresFrozenTransferSearchEvidence.form(f)))
        }
        assertEquals((row.profile,row.space,row.vectorForm),mode)
        assertEquals((row.incarnation,row.owners.toSet,row.admissionOwner),(record.incarnation.epoch,record.owners,record.admissionOwner))
        assertEquals((row.description.audience.toSet,row.description.eligible,row.description.archived,row.description.expiresAt),
          (record.description.audience,record.description.eligible,record.description.archived,record.description.expiresAt.map(_.value)))
      }
      assertEquals((all(Kind.AdmissionAccount) ++ all(Kind.AdmissionMember)).toSet,expectedAdmissions.toSet)
      val omittedRows = all(Kind.IndexOmission).collect { case o: Record.IndexOmission => o }
      assertEquals(omittedRows.map(o => (o.session,o.candidate,o.attempt,o.binding.revisionBinding,o.reason)),
        Vector((omitted.session,omitted.generation,expectedReceipts.number,expectedReceipts.binding.revisionBinding,Omission.Count)))
      val expectedLife = expectedReceipts.receipt.get match {
        case PiecesPreparationJournal.Receipt.NotIndexed(detached,life) =>
          assertEquals(detached,None)
          OmissionReceipt(None,IndexLife(life.epoch,life.live))
        case _ => fail("the product did not record an omission")
      }
      assertEquals(omittedRows.head.receipt,expectedLife)
      val baseline = expectedContent.map { p =>
        val chunk = SessionProjection.pieceChunk(p.value.chunk)
        val origin = IndexSubject.Publication(p.value.pin.location.origin)
        val doc = LexicalRule.analyze(chunk.segments).postings.map(t => CountedWord(t.term.text,t.frequency))
        (p.slot,p.id.toString,PostingEvidence.fromWords("a",published.session,origin,chunk.id,doc),p.vector.widened.toVector.map(java.lang.Float.floatToRawIntBits))
      }
      val actual = all(Kind.IndexPiece).collect { case p: Record.IndexPiece if p.installation.namespace == pieces =>
        val bits = p.vector match { case VectorBits.Present(_,words) => words; case _ => fail("publication lost vectors") }
        (p.slot,p.id,p.postings,bits)
      }
      assertEquals(actual,baseline)

      val firstTwo = all(Kind.IndexExpectation).take(2)
      assertEquals(firstTwo.size,2)
      val shortened = Bounds(2,firstTwo.map(encode(_).size.toLong).sum-1)
      val first = run(fence.readFrozen(witness)(r.parents(_,witness,Kind.IndexExpectation,None,shortened))).read.page
      assertEquals(first.records,firstTwo.take(1))
      f.reopened { reopened =>
        val rest = scan(reopened,witness,reader(k),Kind.IndexExpectation,Bounds.Production,first.next.map(x => decodeCursor(encodeCursor(x))))
        assertEquals(first.records ++ rest,all(Kind.IndexExpectation))
      }
      val receiptPlan = run(fence.readFrozen(witness) { s =>
        val read = new PostgresFrozenTransferSearchNative.Read(s,Kind.IndexOmission,PostgresTransferDatumRenderer)
        val e = new PostgresFrozenTransferSearchEvidence(db.profiles,f.config.indexingPolicy.defaultEnabled)
        val q = e.latestPlan(read,omitted.session,omitted.generation)
        Sql.one(s.connection,"EXPLAIN (ANALYZE, BUFFERS, FORMAT JSON) "+q.sql,q.args*)(r =>
          io.circe.parser.parse(r.getString(1)).toOption.get.asArray.get.head).get
      })
      val leaf = receiptPlan.hcursor.downField("Plan").downField("Plans").downArray
      assertEquals(leaf.get[Long]("Actual Rows").toOption,Some(1L))
      assertEquals(leaf.get[Long]("Rows Removed by Filter").getOrElse(0L),0L)
      println(s"SEARCH RECEIPT SEEK type=${leaf.get[String]("Node Type").toOption.get} visits=1 blocks=${leaf.get[Long]("Shared Hit Blocks").getOrElse(0L)}")
      db.transaction(c => Sql.exec(c,"ALTER TABLE ch_pieces_preparation DROP CONSTRAINT ch_pieces_preparation_pkey"))
      val checked = reader(k)
      val absentOrder = intercept[TransferFailure](run(fence.readFrozen(witness)(checked.parents(_,witness,Kind.IndexOmission,None,one))))
      assertEquals(absentOrder.code,Refusal.SourceLayout)
      run(fence.beginCancel(witness.request.id))
      val refusal = intercept[TransferFailure](run(fence.readFrozen(witness)(r.parents(_,witness,Kind.IndexOmission,None,one))))
      assertEquals(refusal.code,Refusal.SourceChanged)
    }
  }

  test("a committed Vector decision before fill switch changes policy but emits no omission or installation") {
    owned { f =>
      f.db.initialize()
      val stopped = new RuntimeException("fixture stopped before switch",null,false,false) {}
      // The product writes a real legacy publication, then a real fill decision. The controlled
      // read fault represents an absent vector; the database rows are never fabricated or edited.
      val archive = new PostgresArchive(f.db,f.config) {
        override protected def piecesPreparationLane(l: PiecesPreparation.Lane): PiecesPreparation.Lane = PiecesFillFixture.noPreparation(l)
        override protected def installPreparedPieces(work: => Unit): Unit = ()
        override protected def piecesFillLane(real: PiecesFill.Lane): PiecesFill.Lane = new PiecesFill.Lane {
          def read[A](work: PiecesFill.Entrance => A): A = real.read { entrance =>
            val source = entrance.reader
            val reader = new PublicationPieces {
              import PublicationPieces.*
              def plan(t: Target): Plan = source.plan(t)
              def recheck(p: Plan): Unit = source.recheck(p)
              def vectorForm(p: Plan): ponygirls.retrieval.ManifestVectorForm = source.vectorForm(p)
              def pieces(p: Plan,first: Int,n: Int,sel: Selection): Vector[Piece] =
                source.pieces(p,first,n,sel).map(_.copy(vector=PublicationPieces.VectorBits.Absent))
              def tags(p: Plan,after: Option[String],n: Int): TagPage = source.tags(p,after,n)
              def facts(p: Plan): Facts = source.facts(p)
              override def fillSegments(p: Plan,after: Option[Long],n: Int): Option[Vector[FillSegment]] = source.fillSegments(p,after,n)
            }
            work(entrance.copy(reader=reader))
          }
          def unit[A](work: PiecesFill.Scope => A): A = real.unit(work)
          def finish[A](work: PiecesFill.Scope => A): A = throw stopped
          def observe(k: PiecesPreparationJournal.Key,n: Int): PiecesFill.Observed = real.observe(k,n)
        }
      }
      val (target,_) = PublicationPiecesContract.publishOne(archive,f.config,List(0.125,-0.5,0.875))
      assert(intercept[RuntimeException](archive.fillPieces(target.session,ponygirls.retrieval.RetrievalUnit.MaxManifestPieces)) eq stopped)
      val decision = f.db.searchUnits.readForFill { (c,p,_) =>
        val journal = new PostgresPiecesPreparation(c)
        val a = journal.latest(PiecesPreparationJournal.Key(target.session,target.generation)).get
        assert(a.receipt.isEmpty && a.stage.isEmpty && a.description.isEmpty)
        val entrance = new PostgresPiecesFill(f.db,target.session).entrance(c,new PostgresPublicationPieces(c),p)
        PiecesFill.expected(target.session,entrance.authority,ponygirls.retrieval.RetrievalUnit.MaxManifestPieces).expected
      }
      assertEquals(decision,PiecesFill.Expected.NotIndexable(PiecesPreparationJournal.Reason.Vector))
      val fence = current(f.db)
      val witness = run(fence.freeze(request()))
      val r = search(f,witness,volume())
      prepare(fence,witness,r)
      val row = scan(fence,witness,r,Kind.IndexExpectation,one).collectFirst { case e: Record.IndexExpectation if e.namespace == pieces => e }.get
      assertEquals(row.policy,Manifest.IndexPolicy.MetadataOnly(Omission.Vector))
      assertEquals(row.installation,None)
      assertEquals(scan(fence,witness,r,Kind.IndexOmission,one),Vector.empty)
      assert(!scan(fence,witness,r,Kind.IndexInstallation,one).exists { case i: Record.IndexInstallation => i.id.namespace == pieces; case _ => false })
    }
  }

  test("a carried replacement keeps actual origin and predecessor under a disabled indexing preference") {
    owned { f =>
      import ponygirls.auth.{IndexingChoice,IndexingPreferenceSql,IndexingService}
      f.db.initialize()
      val settings = f.config.copy(indexing=f.config.indexing.copy(incrementalPublication=true,metadataHorizonWindows=PiecesCarryFixture.Horizon))
      val trace = new PiecesCarryFixture.Trace(16)
      val archive = new PostgresArchive(f.db,settings) {
        override protected def piecesPreparationLane(l: PiecesPreparation.Lane): PiecesPreparation.Lane = trace.lane(l)
      }
      val root = PublicationFixtures.request(PublicationFixtures.dense(24))
      val session = archive.ingest("a",root).sessionId
      def claim(): Claim = archive.claim(Set(settings.profile),ClaimScope.Owner("a"),300).get
      val first = claim()
      val vector = PiecesCarryFixture.OrdinaryVector
      val horizon = PiecesCarryFixture.Horizon
      assert(archive.publishProblems(first,new PiecesCarryFixture.Rows(first,None,24,Vector(0,4,8,12,16,20),Vector(0 until 24),vector,horizon,true)))
      val prior = archive.session("a",session).view.generationId.get
      val old = f.db.searchUnits.readForFill((_,p,_) => p.manifestHead(session.toString).get.pin.version)
      archive.ingest("a",PublicationFixtures.request(PublicationFixtures.dense(30),Some(root.source),1))
      val next = claim()
      val parent = archive.publicationParent(next).get
      assert(archive.publishProblems(next,new PiecesCarryFixture.Rows(next,Some(parent),30,Vector(0,18,27),Vector(4 until 8,12 until 16,20 until 30),vector,horizon,true)))
      assert(trace.parts.exists(_.parentFirst.nonEmpty),"fixture did not carry an index range")
      val generation = archive.session("a",session).view.generationId.get
      val refreshed = f.db.searchUnits.writeJoined { (_,_,p,_) =>
        val current = p.manifestRecords(None,8).find(_.source == session.toString).get
        p.describeManifest(current.source,current.head,current.description.copy(audience=Set("refresh fixture")))
        assertNotEquals(p.manifestHead(current.source).get.metadataRevision,current.head.metadataRevision)
        current.description.attributes
      }
      f.db.transaction(c => IndexingPreferenceSql.store(c,IndexingService.Chronicle,settings.indexingPolicy).setChoice("a",IndexingChoice.Disable))
      val (want,origins) = f.db.searchUnits.readForFill { (c,p,_) =>
        val archive = new PostgresPublicationPieces(c)
        val entrance = new PostgresPiecesFill(f.db,session).entrance(c,archive,p)
        val expected = PiecesFill.expected(session,entrance.authority,ponygirls.retrieval.RetrievalUnit.MaxManifestPieces).expected
        val plan = archive.plan(PublicationPieces.Target.Verify(session,generation))
        val sources = archive.pieces(plan,0,30,PublicationPieces.Selection.Whole).map(p => p.slot -> p.value.pin.location.origin)
        (expected,sources)
      }
      assertEquals(want,PiecesFill.Expected.Held(PiecesFill.Hold.IndexingDisabled))
      val fence = current(f.db)
      val w = run(fence.freeze(request()))
      val r = search(f,w,volume())
      prepare(fence,w,r)
      val expected = scan(fence,w,r,Kind.IndexExpectation,one).collectFirst { case e: Record.IndexExpectation if e.namespace == pieces => e }.get
      assertEquals(expected.policy,Manifest.IndexPolicy.Held(Hold.IndexingDisabled))
      val installations = scan(fence,w,r,Kind.IndexInstallation,one).collect { case i: Record.IndexInstallation if i.id.namespace == pieces => i }
      assertEquals(installations.map(_.id.subject),Vector(IndexSubject.Publication(generation)))
      assertEquals(installations.head.binding.flatMap(_.previous),Some(IndexId(pieces,session,IndexSubject.Publication(prior),old)))
      assertEquals(installations.head.state,InstallationState.Held)
      val refreshedOracle = canonicalJson(io.circe.Json.fromValues(refreshed.map(p =>
        io.circe.Json.arr(io.circe.Json.fromString(p.key.value),io.circe.Json.fromString(p.value.value)))))
      assertEquals(installations.head.description.digest,Digest.hash(refreshedOracle))
      assertEquals(installations.head.description.audience,Vector("refresh fixture"))
      assertEquals(scan(fence,w,r,Kind.IndexPiece,Bounds.Production).collect { case p: Record.IndexPiece if p.installation.namespace == pieces =>
        p.slot -> p.piece.get.origin
      },origins)
      assert(origins.exists(_._2 == prior))
    }
  }

  test("a late generated-tag expectation block resumes after reopen from a real publication's guarded heap") {
    owned { f =>
      import chronicle.ProblemPassages.{Decision,Part,Point}
      import ponygirls.retrieval.ProjectionAttribute
      import PostgresTransferBlockSeam.{Grid,Window}
      f.db.initialize()
      val archive = new PostgresArchive(f.db,f.config)
      val count = 192
      val input = PiecesPreparationContract.request(count,None,0)
      val session = archive.ingest("a",input).sessionId
      val claim = archive.claim(Set(f.config.profile),ClaimScope.Owner("a"),300).get
      def tags(position: Int): List[String] = List.tabulate(16)(j => f"$position%03d-$j%02d" + "\u0001"*56 + "😀")
      val rows = ProblemPublicationFixtures.build(claim,(window,_) => Decision(window.fragments.zipWithIndex.map { (part,i) =>
        Part(Point(i,0),Point(i+1,0),false,"recorded observation",tags(part.messagePosition))
      }))
      assert(archive.publishProblems(claim,ProblemsPublication.rows(rows)))
      val generation = archive.session("a",session).view.generationId.get
      val expected = SessionProjection.publishedAttributes(SessionProjection.Publication(generation,1,None,input.metadata,
        List.tabulate(count)(tags).flatten)).sorted(using ProjectionAttribute.ordering)
      val oracle = canonicalJson(io.circe.Json.fromValues(expected.map(p => io.circe.Json.arr(io.circe.Json.fromString(p.key.value),io.circe.Json.fromString(p.value.value)))))
      assert(oracle.size > BlockBytes && oracle.size % BlockBytes != 0)
      val fence = current(f.db)
      val w = run(fence.freeze(request()))
      val open = volume()
      val r = search(f,w,open)
      prepare(fence,w,r)
      val start = run(fence.readFrozen(w)(r.parents(_,w,Kind.IndexExpectation,None,one)))
      val resumed = start.read.page.next.map(c => decodeCursor(encodeCursor(c)))
      f.reopened { reopened =>
        val fresh = search(f,w,open)
        val page = run(reopened.readFrozen(w)(fresh.parents(_,w,Kind.IndexExpectation,resumed,one)))
        val desc = page.read.page.records.collectFirst { case p: Record.IndexExpectation if p.namespace == pieces => p.description.get }.get
        assertEquals(desc.pairCount,expected.size)
        assertEquals(desc.digest,Digest.hash(oracle))
        val field = page.fields.head
        val Grid.Elements(positions) = field.grid: @unchecked
        val windows = positions.zipWithIndex.reverse.map { (pos,n) =>
          val started = System.nanoTime()
          val bytes = run(reopened.readFrozen(w)(fresh.block(_,field.entry,Window.Element(n.toLong*BlockBytes,pos))))
          println(s"SEARCH GENERATED WINDOW ordinal=${pos.ordinal} block=$n bytes=${bytes.size} ms=${(System.nanoTime()-started)/1000000L}")
          bytes
        }.reverse
        assertEquals(windows.flatten,oracle)
      }
    }
  }

  test("a same-size original-pair substitution cannot be certified by its new canonical digest") {
    owned { f =>
      f.db.initialize()
      val archive = new PostgresArchive(f.db,f.config)
      val (p,_) = PublicationPiecesContract.publishOne(archive,f.config,List(0.125,-0.5,0.875))
      val old = f.db.searchUnits.readForFill { (_,installed,_) =>
        installed.manifestRecords(None,4).find(_.source == p.session.toString).get.head.metadataRevision
      }
      // A targeted evidence fault on a real produced and sealed pair, using another value the writer
      // accepts at the same ordinal. No fabricated publication, native stage, or receipt is seeded.
      val changed = f.db.transaction(c => Sql.exec(c,"""UPDATE pony_retrieval_mf_pairs SET value=pg_catalog.convert_to(?,'UTF8')
        WHERE root=? AND key='p.tag' AND value=pg_catalog.convert_to(?,'UTF8')""","two",old,"one"))
      assertEquals(changed,1)
      val fence = current(f.db)
      val w = run(fence.freeze(request()))
      val reader = search(f,w,volume())
      val first = run(fence.readFrozen(w)(reader.parents(_,w,Kind.IndexInstallation,None,one))).read.page
      assertEquals(intercept[TransferFailure](run(fence.readFrozen(w)(reader.parents(_,w,Kind.IndexInstallation,first.next,one)))).code,
        Refusal.ManifestMismatch)
    }
  }

  test("stored-pair ordinal windows reproduce an escaped multi-block attribute array after reopen") {
    import ponygirls.retrieval.*
    import ponygirls.retrieval.postgres.{ManifestNamespace, PostgresRetrieval}
    import PostgresFrozenTransferSearchNative.Read
    import PostgresTransferBlockSeam.Grid
    import PostgresFrozenTransferSearchEvidence.{indexKey,locator}
    import io.circe.Json
    owned { f =>
      f.db.initialize()
      val ns = "offline-pair-test"
      val id = uuid()
      val key = AttributeKey.parse("p.tag")
      val values = Vector.tabulate(128)(i => f"$i%04d" + "\n😀\\\"" * 1024).map(s => ProjectionAttribute(key,AttributeValue(s)))
      val port = PostgresRetrieval.manifest(ns,None,32,None)
      val root = f.db.transaction { c =>
        port.initialize(c)
        ManifestNamespace.bind(c,port)
        PostgresRetrieval.joint(c,List(port)) { j =>
          val u = j.view(port)
          val incarnation = u.createIncarnation(id.toString,Incarnation.Initial)(true)
          val token = u.beginDescription(DescriptionSpec(id.toString,incarnation,DescriptionTarget.Install("1",None,Set("a")),
            "many-pair-fixture",ManifestDescription(Vector.empty,Set.empty,true,false,None),values.size))
          values.grouped(16).zipWithIndex.foreach { (page,i) => u.appendDescription(token,i*16,page) }
          val authority = ManifestAuthority("offline-pair-test",None)
          val spec = StageSpec(id.toString,incarnation,"1",None,authority,LexicalRule.id,ManifestMode.WordsOnly,0,token,
            Set("a"),None,None,StageProgress.Empty.digest,None)
          val stage = u.beginStage(spec)(Some(authority))
          u.sealStage(stage,StageProgress.Empty,0)(Some(authority))
          u.installStage(stage)(Some(authority))
          u.manifestHead(id.toString).get.metadataRevision
        }
      }
      val oracle = canonicalJson(Json.fromValues(values.map(a => Json.arr(Json.fromString(a.key.value),Json.fromString(a.value.value)))))
      assert(oracle.size > BlockBytes && oracle.size % BlockBytes != 0)
      val fence = current(f.db)
      val witness = run(fence.freeze(request()))
      val k = indexKey(Kind.IndexInstallation,IndexId(ns,id,IndexSubject.Head(1),"1"))
      val (field,proofSize,proofVisits,proofTime) = run(fence.readFrozen(witness) { s =>
        val started = System.nanoTime()
        val read = new Read(s,k.kind,PostgresTransferDatumRenderer)
        val d = read.lib.description(ns,root).get
        val result = PostgresFrozenTransferSearchAttributes.installed(read,k,locator(k),d,None)
        assertEquals(result.digest,Digest.hash(oracle))
        (result.field.get,read.budget.nativeBytes,read.budget.visits,(System.nanoTime()-started)/1000000L)
      })
      val Grid.Elements(positions) = field.grid: @unchecked
      f.reopened { reopened =>
        val windows = positions.zipWithIndex.map { (position,n) => run(reopened.readFrozen(witness) { s =>
          val started = System.nanoTime()
          val read = new Read(s,k.kind,PostgresTransferDatumRenderer)
          val d = read.lib.description(ns,root).get
          val bytes = PostgresFrozenTransferSearchAttributes.windowInstalled(read,d,ns,field.entry,n.toLong*BlockBytes,position)
          val ms = (System.nanoTime()-started)/1000000L
          (bytes,read.budget.nativeBytes,read.budget.visits,ms)
        }) }
        assertEquals(windows.flatMap(_._1),oracle)
        val w = windows.map((bytes,charge,rows,ms) => s"${bytes.size}/$charge/$rows/$ms").mkString(",")
        println(s"SEARCH ATTRIBUTE MEASUREMENT pairs=${values.size} canonical=${oracle.size} grid=${positions.size} proof=$proofSize/$proofVisits/$proofTime windows=$w")
      }
    }
  }

}

final class PostgresFrozenTransferSearchTest extends PostgresFrozenTransferSearchContract {
  protected def volume(): (Frozen,Set[Kind]) => PostgresTransferOrderSeam.Index = {
    val memory = new PostgresTransferOrderMemory
    memory.open
  }
}
