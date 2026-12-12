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
      assertEquals((all(Kind.AdmissionAccount) ++ all(Kind.AdmissionMember)).toSet,expectedAdmissions.toSet)
      val omittedRows = all(Kind.IndexOmission).collect { case o: Record.IndexOmission => o }
      assertEquals(omittedRows.map(o => (o.session,o.candidate,o.attempt,o.binding.revisionBinding,o.reason)),
        Vector((omitted.session,omitted.generation,expectedReceipts.number,expectedReceipts.binding.revisionBinding,Omission.Count)))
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

      val first = run(fence.readFrozen(witness)(r.parents(_,witness,Kind.IndexExpectation,None,one))).read.page
      f.reopened { reopened =>
        val rest = scan(reopened,witness,reader(k),Kind.IndexExpectation,Bounds.Production,first.next.map(x => decodeCursor(encodeCursor(x))))
        assertEquals(first.records ++ rest,all(Kind.IndexExpectation))
      }
      run(fence.beginCancel(witness.request.id))
      val refusal = intercept[TransferFailure](run(fence.readFrozen(witness)(r.parents(_,witness,Kind.IndexOmission,None,one))))
      assertEquals(refusal.code,Refusal.SourceChanged)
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
