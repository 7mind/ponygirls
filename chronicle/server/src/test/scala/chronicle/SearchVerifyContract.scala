package chronicle

import cats.effect.IO
import cats.effect.unsafe.implicits.global
import chronicle.api.IngestRequest
import java.util.UUID
import ponygirls.retrieval.*
import ponygirls.retrieval.lexical.LexicalRule
import scala.collection.mutable.ListBuffer
import scala.concurrent.duration.*

abstract class SearchVerifyContract(backend: PiecesPreparationContract.Backend) extends munit.FunSuite {
  import PiecesPreparationContract.{Fixture as PublicationFixture,Owner,claim,request,rows}
  import PiecesPreparationJournal.*
  import PiecesCarryFixture.{OrdinaryVector,config}
  import SearchVerify.Kind
  import SearchVerify.Kind.*

  override val munitTimeout=2.minutes
  private def fixture(test: PublicationFixture => Unit): Unit = backend.use(config,SpaceForm.Piece)(test)
  private def lane(f: PublicationFixture): SearchVerify.Lane = f.verifyLane(f.archive,config)
  private def ingest(f: PublicationFixture): (UUID,IngestRequest) = {
    val offered=request(1,None,0)
    (f.archive.ingest(Owner,offered).sessionId,offered)
  }
  private def publish(f: PublicationFixture,count: Int,indexed: Boolean): Key = publishing(f,count,indexed)._1
  private def publishing(f: PublicationFixture,count: Int,indexed: Boolean): (Key,Claim) = {
    val id=f.archive.ingest(Owner,request(count,None,0)).sessionId
    val c=claim(f,config)
    assertEquals(c.sessionId,id)
    def switch(): Boolean = f.archive.publishProblems(c,rows(c,2,OrdinaryVector))
    assert(if(indexed) switch() else f.withoutPreparation(switch()))
    (Key(id,f.archive.session(Owner,id).view.generationId.get),c)
  }
  private def drop(unit: RetrievalUnit,id: UUID): Unit = { PiecesPurge.detach(unit,id.toString); () }
  private def withHeads[A](f: PublicationFixture)(work: RetrievalUnit => A): A = f.verifyWrite((_,heads) => work(heads))

  private final case class Report(ok: Boolean,lines: List[String]) {
    val finalLine=lines.last
    val counts=finalLine.split(" ").iterator.flatMap { field =>
      field.split("=",2) match { case Array(k,v) => v.toLongOption.map(k -> _); case _ => None }
    }.toMap
    val details=lines.init.filterNot(_.startsWith("search-verify progress"))
  }
  private def run(reader: SearchVerify.Lane,pieces: Boolean,pause: IO[Unit]): Report = {
    val lines=ListBuffer.empty[String]
    val verifier=new SearchVerify(reader,pause)
    val ok=SearchVerify.reporting(line => { lines+=line; () })(verifier.run(pieces,_)).unsafeRunSync()
    Report(ok,lines.toList)
  }
  private def verify(f: PublicationFixture,pieces: Boolean): Report = run(lane(f),pieces,IO.unit)
  private def discrepancies(report: Report,expected: (Kind,Long)*): Unit = {
    assertEquals(report.counts.filter((k,_) => Kind.values.exists(_.label==k)),
      Kind.values.map(kind => kind.label -> 0L).toMap++expected.map((kind,n) => kind.label -> n))
    assertEquals(report.ok,expected.forall(_._2==0L))
  }
  private def only(report: Report,kind: Kind,detail: String): Unit = {
    discrepancies(report,kind -> 1L)
    assertEquals(report.counts("moving"),0L)
    assertEquals(report.details.size,1)
    assert(report.details.head.startsWith(s"search-verify ${kind.label} $detail"),report.details.head)
  }
  private def onlySession(report: Report,kind: Kind,id: UUID): Unit = only(report,kind,s"session=$id")

  test("a filled publication, unpublished and tombstoned sessions and a journaled omission are clean") { fixture { f =>
    val installed=publish(f,3,false)
    assertEquals(f.fill(installed.session,RetrievalUnit.MaxManifestPieces),PiecesFill.Outcome.Installed)
    val omitted=publish(f,2,false)
    assertEquals(f.fill(omitted.session,0),PiecesFill.Outcome.NotIndexed(Reason.Count))
    val (unpublished,_)=ingest(f)
    val (gone,_)=ingest(f)
    f.purgeFilled(gone)
    def held() = f.readTransition((j,i,h,drafts) => (j.history(installed),j.history(omitted),
      i.manifestHead(installed.session.toString),h.manifestHead(unpublished.toString),drafts))
    val before=held()
    val report=verify(f,true)
    discrepancies(report)
    assertEquals(report.details,Nil)
    assertEquals(report.counts("examined"),4L)
    assertEquals(report.counts("not-indexable-count"),1L)
    assertEquals(held(),before)
  }}

  for((why,reason) <- List(PiecesFill.Hold.EmbeddingSpace -> "embedding-space",PiecesFill.Hold.StoredForm -> "stored-form",
    PiecesFill.Hold.OwnerDisabled -> "owner-disabled",PiecesFill.Hold.IndexingDisabled -> "indexing-disabled")) {
    test(s"a published session held by $reason is counted but not a discrepancy") { fixture { f =>
      val key=publish(f,1,false)
      val (candidate,settings)=why match {
        case PiecesFill.Hold.EmbeddingSpace =>
          val changed=config.copy(embedding=config.embedding.copy(revision="verify-new-space"))
          (f.startTransitionProfile(changed)._1,changed)
        case PiecesFill.Hold.OwnerDisabled =>
          val changed=config.copy(users=config.users.map(u => u.copy(enabled=u.id!=Owner)))
          (f.startTransitionProfile(changed)._1,changed)
        case PiecesFill.Hold.StoredForm => f.retireFilled(key.candidate); (f.archive,config)
        case PiecesFill.Hold.IndexingDisabled => f.indexing(false); (f.archive,config)
      }
      val report=run(f.verifyLane(candidate,settings),true,IO.unit)
      discrepancies(report)
      assertEquals(report.details,Nil)
      assertEquals(report.counts(s"held-$reason"),1L)
    }}
  }

  test("tombstone-live: a headless live pieces incarnation is still wrong") { fixture { f =>
    val (id,_)=ingest(f)
    f.purgeFilled(id)
    f.verifyWrite((pieces,_) => pieces.createIncarnation(id.toString,pieces.incarnation(id.toString))(true))
    onlySession(verify(f,false),TombstoneLive,id)
  }}

  test("head-missing: a live session's head was detached") { fixture { f =>
    val (id,_)=ingest(f)
    withHeads(f)(drop(_,id))
    onlySession(verify(f,false),HeadMissing,id)
  }}

  test("cancellation between looks finishes only the interrupted report; rerunning starts a fresh count") { fixture { f =>
    val (id,_)=ingest(f)
    withHeads(f)(drop(_,id))
    val lines=ListBuffer.empty[String]
    var cancel=true
    val verifier=new SearchVerify(lane(f),IO.defer(if(cancel) IO.canceled else IO.unit))
    val check=SearchVerify.reporting(line => { lines+=line; () })(verifier.run(false,_))
    val interrupted=check.start.flatMap(_.join).unsafeRunSync()
    assert(interrupted.isCanceled)
    assertEquals(lines.size,1)
    assert(lines.head.split(" ").contains("completed=false"))
    assertEquals(Report(false,lines.toList).counts("examined"),0L)
    cancel=false
    lines.clear()
    onlySession(Report(check.unsafeRunSync(),lines.toList),HeadMissing,id)
    assert(lines.last.split(" ").contains("completed=true"))
  }}

  test("head-outdated: an installed head names an older revision") { fixture { f =>
    val (id,original)=ingest(f)
    assertEquals(f.archive.ingest(Owner,request(2,Some(original.source),1)).sessionId,id)
    withHeads(f) { h => drop(h,id); f.verifyPlantHead(h,Owner,id,1,original) }
    // The finding names the stale revision the fixture installed, whichever writer a store's fixture uses for it.
    only(verify(f,false),HeadOutdated,s"""session=$id revision=2 installed="1"""")
  }}

  test("pieces-missing: an eligible published generation has not entered the index") { fixture { f =>
    val key=publish(f,1,false)
    onlySession(verify(f,true),PiecesMissing,key.session)
  }}

  test("pieces-other: the installed version names a different generation") { fixture { f =>
    val key=publish(f,1,false)
    f.joined((_,unit) => plant(unit,Key(key.session,UUID.randomUUID()),Vector.empty,None))
    onlySession(verify(f,false),PiecesOther,key.session)
  }}

  test("pieces-unexpected: a version is installed for an unpublished session") { fixture { f =>
    val (id,_)=ingest(f)
    f.joined((_,unit) => plant(unit,Key(id,UUID.randomUUID()),Vector.empty,None))
    onlySession(verify(f,false),PiecesUnexpected,id)
  }}

  test("receipt-missing: an installed current generation has no installed journal receipt") { fixture { f =>
    val key=publish(f,1,false)
    f.joined((_,unit) => plant(unit,key,Vector.empty,None))
    onlySession(verify(f,true),ReceiptMissing,key.session)
  }}

  test("receipt-mismatch: replacing an installation leaves the receipt for the old version, pin and count") { fixture { f =>
    val key=publish(f,1,true)
    f.verifyJoined { (_,unit) => drop(unit,key.session); plant(unit,key,Vector.empty,None) }
    onlySession(verify(f,true),ReceiptMismatch,key.session)
  }}

  test("receipt-mismatch: a different pin of the published generation is not retained when indexing is off") { fixture { f =>
    val key=publish(f,0,true)
    val old=f.readIndex((unit,_) => unit.manifestHead(key.session.toString).get.pin)
    f.indexing(false)
    val (_,replacement,_,_)=f.verifyJoined { (_,unit) => drop(unit,key.session); plant(unit,key,Vector.empty,None) }
    assertEquals(replacement.version,old.version)
    assertNotEquals(replacement.id,old.id)
    val report=verify(f,true)
    onlySession(report,ReceiptMismatch,key.session)
    assertEquals(report.counts("retained-installations"),0L)
  }}

  test("orphan: an installed head has no Chronicle session") { fixture { f =>
    val id=UUID.randomUUID()
    withHeads(f)(h => f.verifyPlantHead(h,Owner,id,1,request(1,None,0)))
    onlySession(verify(f,false),Orphan,id)
  }}

  test("admission-missing: the heads namespace lacks an enabled account") { fixture { f =>
    withHeads(f)(_.setAdmissionEnabled(Owner,false))
    only(verify(f,false),AdmissionMissing,s"namespace=${SessionProjection.headsNamespace} account=\"$Owner\" fact=enabled")
  }}

  test("admission-extra: a pieces membership is independent of enablement") { fixture { f =>
    val group=UUID.randomUUID()
    f.joined((_,unit) => unit.setAdmissionMembership(Owner,group.toString,true))
    only(verify(f,false),AdmissionExtra,s"namespace=${SessionProjection.piecesNamespace} account=\"$Owner\" fact=membership group=\"$group\"")
  }}

  test("a real membership must be present in both namespaces") { fixture { f =>
    val group=UUID.randomUUID()
    val invitation=UUID.randomUUID()
    val reader="b"
    val directory=f.verifyOwners
    directory.mutate(Owner) { unit => unit.created(group,"verify"); unit.invited(invitation,group,reader) }
    directory.mutate(reader)(_.accepted(invitation,group))
    discrepancies(verify(f,false))
    f.joined((_,unit) => unit.setAdmissionMembership(reader,group.toString,false))
    only(verify(f,false),AdmissionMissing,s"namespace=${SessionProjection.piecesNamespace} account=\"$reader\" fact=membership group=\"$group\"")
  }}

  test("pieces-content: a matching receipt does not prove a piece's projected content") { fixture { f =>
    val (key,published)=publishing(f,3,false)
    val (plan,payload,form)=f.read { reader =>
      val plan=reader.plan(PublicationPieces.Target.Fill(key.session,key.candidate))
      (plan,reader.pieces(plan,0,3,PublicationPieces.Selection.Whole),reader.vectorForm(plan))
    }
    val projection=payload.map { piece =>
      val chunk=piece.value.chunk
      val changed=if(piece.slot==1) chunk.copy(summary="altered synthetic summary") else chunk
      (SessionProjection.pieceChunk(changed),Some(piece.vector.widened.map(_.toDouble).toList))
    }
    // The installation and its receipt are those of the real publishing claim: its revision binding, owner, profile,
    // epochs and request. Only the projection of slot 1 differs from the native publication.
    val binding=Binding(Origin.PublishedFill,published.owner,published.targetEpoch,published.indexingEpoch,published.profile,
      published.revision,published.revisionBinding.id,Some(key.candidate),plan.count,None)
    val opening=pending(key,1,binding)
    val (pin,attempt)=f.joined { (journal,unit) =>
      val profile=SearchUnits.profile(IndexProfileCatalog.current(config).preferred)
      val (token,pin,desc,progress)=plant(unit,key,projection,Some(ManifestMode.Vectors(profile,form)),f.verifyDescriptionRequest(opening),
        opening.authority)
      val indexed=Indexed(token.incarnation,None,form,progress.digest,0,Wire.hash(""),None)
      val attempt=opening.copy(binding=binding.copy(indexed=Some(indexed)),state=State.Sealed,description=Some(desc),stage=Some(token),
        appended=progress,checked=plan.count)
      journal.beforeNewFill(key)
      journal.record(attempt,None)
      journal.switched(attempt,Receipt.Installed(pin))
      (pin,attempt)
    }
    // Before either verification: the native publication, the head, the life, the count and the receipt agree, and the
    // Manifest sample differs from the native projection at slot 1 only.
    val (head,life,sample)=f.readIndex((unit,_) => (unit.manifestHead(key.session.toString),unit.incarnation(key.session.toString),
      unit.manifestPieces(key.session.toString,pin,0,plan.count)))
    assertEquals(head.map(_.pin),Some(pin))
    assertEquals(attempt.binding.indexed.map(_.incarnation),Some(life))
    assertEquals(f.readTransition((j,_,_,_) => j.history(key).map(a => (a.binding,a.receipt))),
      Vector((attempt.binding,Some(Receipt.Installed(pin)))))
    assertEquals(sample.map(_.ordinal),payload.map(_.slot))
    assertEquals(sample.size,plan.count)
    assertEquals(payload.zip(sample).map((piece,seen) => StageProgress.pieceDigest(SessionProjection.pieceChunk(piece.value.chunk),
      Some(piece.vector.widened.map(_.toDouble).toList))==seen.digest).toList,List(true,false,true))
    discrepancies(verify(f,false))
    only(verify(f,true),PiecesContent,s"session=${key.session} slot=1")
  }}

  test("fresh second looks suppress a purge and a new publication but keep a stable discrepancy") { fixture { f =>
    val missing=publish(f,1,false)
    val next=request(2,Some(f.archive.session(Owner,missing.session).source),1)
    assertEquals(f.archive.ingest(Owner,next).sessionId,missing.session)
    val successor=claim(f,config)
    assertEquals(successor.sessionId,missing.session)
    val (purged,_)=ingest(f)
    val (stable,_)=ingest(f)
    withHeads(f) { h => drop(h,purged); drop(h,stable) }
    var switched=false
    val report=run(lane(f),true,IO {
      if(!switched) {
        switched=true
        f.purgeFilled(purged)
        assert(f.archive.publishProblems(successor,rows(successor,2,OrdinaryVector)))
      }
    })
    discrepancies(report,HeadMissing -> 1L)
    assertEquals(report.details.size,1)
    assert(report.details.head.contains(stable.toString))
    assertEquals(report.counts("moving"),2L)
    assert(report.finalLine.contains("rerun=settles-moving"))
  }}

  test("piece readback passes more than one 256-slot page and printed ids are capped without losing counts") { fixture { f =>
    val key=publish(f,SearchVerify.PiecePage+9,true)
    val (old,_)=ingest(f)
    withHeads(f)(drop(_,old))
    val broken=(0 until SearchVerify.PrintedPerClass).map(_ => ingest(f)._1)
    broken.foreach(id => withHeads(f)(drop(_,id)))
    val report=verify(f,true)
    discrepancies(report,HeadMissing -> (broken.size.toLong+1))
    assertEquals(report.details.size,SearchVerify.PrintedPerClass)
    assertEquals(report.counts("examined"),broken.size.toLong+2)
    assert(!report.details.exists(_.contains(key.session.toString)))
  }}

  test("plain verification reads no pieces; a pin withdrawn between content pages is moving") { fixture { f =>
    val key=publish(f,SearchVerify.PiecePage+9,true)
    val sampled=ListBuffer.empty[(Int,Int)]
    def observing(afterSample: () => Unit): SearchVerify.Lane = new SearchVerify.Lane {
      val real=lane(f)
      def preflight(): Unit = real.preflight()
      def accountOrder: Ordering[String] = real.accountOrder
      override def edgeOrder: Ordering[AdmissionEdge] = real.edgeOrder
      def read[A](work: SearchVerify.Reading => A): A = {
        var page=Option.empty[(Int,Int)]
        def observe[B](cls: Class[B],view: B)(seen: (String,Array[AnyRef],AnyRef) => AnyRef): B =
          cls.cast(java.lang.reflect.Proxy.newProxyInstance(cls.getClassLoader,Array(cls),(_,method,raw) => {
            val args=Option(raw).getOrElse(Array.empty[AnyRef])
            val result=try method.invoke(view,args*) catch { case e: java.lang.reflect.InvocationTargetException => throw e.getCause }
            seen(method.getName,args,result)
          }))
        val result=real.read { at =>
          work(observe(classOf[SearchVerify.Reading],at) { (name,_,value) =>
            if(name!="index") value else observe(classOf[RetrievalReads],value.asInstanceOf[RetrievalReads]) { (method,args,out) =>
              if(method=="manifestPieces") {
                assertEquals(page,None)
                page=Some((args(2).asInstanceOf[Int],args(3).asInstanceOf[Int]))
              }
              out
            }
          })
        }
        page.foreach { read => sampled+=read; afterSample() }
        result
      }
    }
    val trace=observing(() => ())
    discrepancies(run(trace,false,IO.unit))
    assertEquals(sampled.toList,Nil)
    discrepancies(run(trace,true,IO.unit))
    assertEquals(sampled.toList,List((0,SearchVerify.PiecePage),(SearchVerify.PiecePage,9)))
    sampled.clear()
    val moving=run(observing(() => f.joined((_,unit) => drop(unit,key.session))),true,IO.unit)
    discrepancies(moving)
    assertEquals(sampled.toList,List((0,SearchVerify.PiecePage)))
    assertEquals(moving.counts("moving"),1L)
    assert(moving.details.isEmpty)
  }}

  test("a committed terminal omission counts before the fill writes its switch receipt") { fixture { f =>
    val key=publish(f,1,false)
    val hooks=new PiecesFillFixture.Hooks
    var sawTerminal=false
    hooks.refuseLeaf=true
    hooks.committed=() => {
      val attempt=f.readTransition((j,_,_,_) => j.history(key).lastOption)
      if(!sawTerminal && attempt.exists(a => a.state==State.NotIndexable && a.receipt.isEmpty)) {
        sawTerminal=true
        assertEquals(attempt.flatMap(_.reason),Some(Reason.Piece))
        val report=verify(f,false)
        discrepancies(report)
        assertEquals(report.counts("not-indexable-piece"),1L)
      }
    }
    assertEquals(f.withFill(hooks)(f.fill(key.session,RetrievalUnit.MaxManifestPieces)),PiecesFill.Outcome.NotIndexed(Reason.Piece))
    assert(sawTerminal)
  }}

  test("turning indexing off retains a settled installation, as the fill recognizes") { fixture { f =>
    val key=publish(f,1,true)
    f.indexing(false)
    assertEquals(f.fill(key.session,RetrievalUnit.MaxManifestPieces),PiecesFill.Outcome.AlreadyInstalled)
    val report=verify(f,true)
    discrepancies(report)
    assertEquals(report.counts("held-indexing-disabled"),0L)
    assertEquals(report.counts("retained-installations"),1L)
  }}

  test("an orphan displaced from the first record page is still confirmed") { fixture { f =>
    val last=UUID.fromString("ffffffff-ffff-ffff-ffff-ffffffffffff")
    val recordPage=SearchVerify.RecordPage
    (1 until recordPage).foreach(_ => ingest(f))
    withHeads(f)(h => f.verifyPlantHead(h,Owner,last,1,request(1,None,0)))
    var displaced=false
    val report=run(lane(f),false,IO {
      if(!displaced) {
        displaced=true
        assert(ingest(f)._1.toString < last.toString)
      }
    })
    assert(displaced)
    // The orphan is the planted HEAD: a fixture that plants it elsewhere must not satisfy this case.
    only(report,Orphan,s"session=$last namespace=${SearchVerify.Namespace.Heads.label}")
  }}

  test("a receipt finding displaced by a new installed record is still confirmed") { fixture { f =>
    val recordPage=SearchVerify.RecordPage
    val published=List.fill(recordPage)(publish(f,0,true))
    val last=published.maxBy(_.session.toString)
    f.verifyJoined { (_,unit) => drop(unit,last.session); plant(unit,Key(last.session,last.candidate),Vector.empty,None) }
    val earlier=UUID.fromString("00000000-0000-0000-0000-000000000000")
    var displaced=false
    val report=run(lane(f),false,IO {
      if(!displaced) {
        displaced=true
        f.joined((_,unit) => plant(unit,Key(earlier,UUID.randomUUID()),Vector.empty,None))
      }
    })
    assert(displaced)
    onlySession(report,ReceiptMismatch,last.session)
  }}

  test("an extra edge displaced by a legitimate membership is still confirmed") { fixture { f =>
    val factPage=SearchVerify.AdmissionRows
    val extra=UUID.fromString("ffffffff-ffff-ffff-ffff-fffffffffffe")
    val last=UUID.fromString("ffffffff-ffff-ffff-ffff-ffffffffffff")
    val directory=f.verifyOwners
    def join(group: UUID): Unit = directory.mutate(Owner)(_.created(group,"verify displacement"))
    (1 until factPage).foreach(i => join(new UUID(0L,i.toLong)))
    join(last)
    f.joined((_,unit) => unit.setAdmissionMembership(Owner,extra.toString,true))
    var displaced=false
    val report=run(lane(f),false,IO {
      if(!displaced) { displaced=true; join(new UUID(0L,0L)) }
    })
    assert(displaced)
    only(report,AdmissionExtra,s"namespace=${SessionProjection.piecesNamespace} account=\"$Owner\" fact=membership group=\"$extra\"")
  }}

  private def plant(unit: RetrievalUnit,key: Key,pieces: Vector[(InputChunk,Option[List[Double]])],mode: Option[ManifestMode],
    descriptionRequest: => String = UUID.randomUUID().toString,
    authority: ManifestAuthority = ManifestAuthority("verify-contract",None)):
    (StageToken,ManifestPin,DescriptionToken,StageProgress) = {
    val id=key.session.toString
    val life=unit.createIncarnation(id,unit.incarnation(id))(true)
    val held=unit.manifestHead(id)
    val progress=pieces.foldLeft(StageProgress.Empty)((p,row) => StageProgress.append(p,row._1,row._2))
    val version=s"${key.candidate}.${progress.digest}"
    val owners=Set(Owner)
    val desc=unit.beginDescription(DescriptionSpec(id,life,DescriptionTarget.Install(version,held,owners),descriptionRequest,
      ManifestDescription(Vector.empty,Set.empty,true,false,None),0))
    val token=unit.beginStage(StageSpec(id,life,version,held,authority,LexicalRule.id,mode.getOrElse(ManifestMode.WordsOnly),
      pieces.size,desc,owners,Some(Owner),None,progress.digest,None))(Some(authority))
    if(pieces.nonEmpty) assertEquals(unit.stagePart(token,StagePart.Chunks(0,pieces.map(_._1),pieces.map(_._2)))(Some(authority)),progress)
    assert(unit.sealStage(token,progress,0)(Some(authority)).sealedVersion)
    (token,unit.installStage(token)(Some(authority)),desc,progress)
  }
}
