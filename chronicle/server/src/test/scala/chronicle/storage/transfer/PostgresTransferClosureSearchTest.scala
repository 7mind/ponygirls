package chronicle.storage.transfer

import cats.effect.IO
import cats.effect.unsafe.implicits.global
import chronicle.*
import chronicle.api.{Chunk, Span}
import java.nio.file.{Files, Path}
import scala.concurrent.duration.*
import scala.jdk.CollectionConverters.*
import scala.util.Using
import Manifest.*
import PostgresTransferFenceFixture.*
import java.nio.charset.StandardCharsets.UTF_8
import java.util.Base64
import ponygirls.retrieval.postgres.ManifestTransferSearch as Library

final class PostgresTransferClosureSearchTest extends munit.FunSuite {
  private val ExtraSlot = "an installed part cannot retain an extra slot beyond its declared end"
  private val HeldAndOmitted = "a held publication and an actual terminal omission close with their unchanged HEADS admission"
  private val Collected = "a proper carried slice remains closed after its retired predecessor is collected"
  private val WrongOffset = "a carried append cannot substitute another logical offset while its donor survives"
  private val StandaloneLife = "a pieces life can carry without creating an installation or omission"
  private val MissingDonor = "an unsealed child still requires its predecessor's retained mapping"
  private val Ended = "r3: a receipted carried append of a retired child is refused once the detached chain removed its donor's registry row"
  private val Purged = "r3: a carried append right after a purge, before the collector's first turn, closes"
  private val Drained = "r3: a source whose Manifest collection was drained after a purge closes"
  private val Surviving = "r3: a retired child of an ended epoch cannot name a nonexistent donor to evade its donor's surviving mapping"
  private val Foreign = "r3: a child cannot declare another installed predecessor whose stage was collected"
  private val Pruned = "r3: a replaced child whose preparation row was pruned keeps its receipted carried append"
  private val Restore = "r3: a genuine uninstalled restore preparation is scratch"
  private val LostInstallation = "a current publication's installed receipt requires its serving head, version and life"
  private val ForgedDonor = "a child cannot name a nonexistent donor to evade its donor's surviving mapping"
  private val UnexplainedInstalled = "an installed registry row without its stage needs an explanation outside itself"
  private val AbandonedCollected = "an abandoned and collected uninstalled version stays closed"
  private val HiddenDescription = "a serving pieces description keeps the publication's visibility header"
  private val MissingReceipt = "a retired child's carried range at zero cannot lose its receipt"
  private val SubSlice = "a child's first carried sub-slice commits to the same slots as its end"
  private val ForgedBinding = "a forged wrapper is not the immutable binding of an ordinary stage"
  private val ForeignRequest = "a stage cannot name a description request that backs another root"
  private val EightInstallations = "eight installations that each fit their budget alone close"
  private val FakeInitial = "a stored life equal to the never-seen sentinel is not initial absence"
  private val ThreeInstalls = "a three-step carried history closes after its predecessors are collected"
  private val Detach = "a detach of an installed publication by a terminal omission closes"
  // Q619, seconds. First closure suite load 66.16 (admission), 81.20..68.48 (wrapper); limit probe
  // 68.72..77.30. ExtraSlot reproduction 13.891 at 65.84 admission / 78.11 start.
  //              first suite   limit probe    ceiling (3x largest completed, rounded up to 15 s)
  // ExtraSlot        13.276       13.667*      45 s    (* deliberate 1ms timeout)
  // HeldAndOmitted   13.270       18.101       60 s
  // StandaloneLife    9.069       10.249       45 s
  // WrongOffset      22.349       18.610       75 s
  // MissingDonor     20.598**     22.387       75 s    (** fixture's FK-trigger failure)
  // Collected timed out at 31.038 on the first suite, completed at 24.460 on the probe and
  // at 35.209 outside munit with the same case at load 65.44..64.03 -> 120 s.
  private val limits: Map[String,FiniteDuration] = Map(ExtraSlot -> 45.seconds,HeldAndOmitted -> 60.seconds,
    StandaloneLife -> 45.seconds,Collected -> 120.seconds,WrongOffset -> 75.seconds,MissingDonor -> 75.seconds,
    ForgedDonor -> 60.seconds,SubSlice -> 60.seconds,ThreeInstalls -> 90.seconds,EightInstallations -> 1515.seconds,
    Ended -> 45.seconds,Purged -> 75.seconds,Drained -> 75.seconds,Surviving -> 75.seconds,Foreign -> 75.seconds,Pruned -> 75.seconds)
  // Round 2 (Q619), seconds, from three complete suite runs of 13 December: closure unfixed (load 18..26), fixed (load 17..26),
  // and the final commit (load 55 at start, 32..40 during the run; the other cases of that run were not slower than before):
  //   ForgedDonor 16.076 / 9.939 / 16.061   SubSlice 15.494 / 10.357 / 14.921   ThreeInstalls 19.424 / 18.544 / 25.836
  //   EightInstallations 386.156 (refused Limit after the closure ran) / 445.953 / 503.497; 60 s of it prepare the corpus
  // Round 3 (Q619), seconds: closure before the correction (load 13..23) / closure corrected (load 33..48): Ended 12.775 / 12.091; Foreign 21.437 / 16.925; Pruned 17.019 / 23.308; Restore 7.794 / 8.246.
  // Limits: three times the largest completed time, rounded up to 15 s. Every other new case finished below 10 s.
  // The first fixed attempt of EightInstallations timed out at its provisional 600 s limit (run of 07:34 UTC), which
  // shows the limit by case name is in force.
  private var running = Option.empty[String]
  override def munitTimeout: Duration = running.flatMap(limits.get).getOrElse(super.munitTimeout)
  override def munitTestTransforms: List[TestTransform] = super.munitTestTransforms :+
    new TestTransform("bound of the running closure case",t => t.withBody { () => running = Some(t.name); try t.body() finally running = None })

  private val one = Bounds(1,Bounds.Production.bytes)
  private def run[A](io: IO[A]): A = io.unsafeRunSync()
  private def withBase[A](use: Path => A): A = {
    val path = Files.createTempDirectory("chronicle-closure-search")
    try use(path) finally Using.resource(Files.walk(path))(_.iterator().asScala.toVector.reverse.foreach(Files.delete))
  }
  private def opened(f: PostgresTransferFenceFixture.Fixture, fence: PostgresTransferFence, frozen: Frozen, base: Path) =
    PostgresTransferPreparation.open(fence,frozen,base,f.db.profiles,f.config.indexingPolicy.defaultEnabled,None)

  test(ExtraSlot) {
    owned { f =>
      f.db.initialize()
      val (published,_) = PublicationPiecesContract.publishOne(new PostgresArchive(f.db,f.config),f.config,List(0.125,-0.5,0.875))
      val planted = f.db.transaction(c => Sql.exec(c,"""INSERT INTO pony_retrieval_mf_pieces
        (namespace,part,slot,chunk_id,body,provenance,embedding,offered,segments,terms,frequencies,lex_keys,
         plain_starts,plain_places,parts_starts,parts_places,legacy_tie,tie_ordinal,ann_entry_id)
        SELECT p.namespace,p.part,o.count,p.chunk_id,p.body,p.provenance,p.embedding,p.offered,p.segments,p.terms,p.frequencies,p.lex_keys,
         p.plain_starts,p.plain_places,p.parts_starts,p.parts_places,p.legacy_tie,p.tie_ordinal,p.ann_entry_id
        FROM pony_retrieval_mf_heads h JOIN pony_retrieval_mf_ranges r ON (r.namespace,r.token)=(h.namespace,h.token)
          JOIN pony_retrieval_mf_parts o ON (o.namespace,o.part)=(r.namespace,r.part)
          JOIN pony_retrieval_mf_pieces p ON (p.namespace,p.part,p.slot)=(r.namespace,r.part,r.part_first)
        WHERE h.raw_source=pg_catalog.convert_to(?,'UTF8') AND h.chunk_count=1 AND r.first=0 AND p.embedding IS NOT NULL""",
        published.session.toString))
      assertEquals(planted,1)
      refuse(Refusal.InvalidDensity)(closure(f))
    }
  }

  private val components = List(0.125,-0.5,0.875)
  private def encoded(s: String): String = Base64.getUrlEncoder.withoutPadding().encodeToString(s.getBytes(UTF_8))
  private def refuse(code: Refusal)(body: => Unit): Unit = assertEquals(intercept[TransferFailure](body).code,code)
  private def closure(f: PostgresTransferFenceFixture.Fixture): Unit = published(f) { (fence,frozen,p) =>
    run(PostgresTransferClosureSearch.check(fence,frozen,p,None,one,f.db.profiles,f.config.indexingPolicy.defaultEnabled))
  }
  private def published(f: PostgresTransferFenceFixture.Fixture)(use: (PostgresTransferFence,Frozen,PostgresTransferPreparation) => Unit): Unit = {
    val fence = current(f.db)
    val frozen = run(fence.freeze(request()))
    withBase { base =>
      run(opened(f,fence,frozen,base).use(_.prepareForSeal(one,one)))
      f.reopened { reopened =>
        run(opened(f,reopened,frozen,base).use(p => IO.blocking(use(reopened,frozen,p))))
      }
    }
  }
  private def publication(f: PostgresTransferFenceFixture.Fixture): PublicationPieces.Target.Published = {
    val (target,_) = PublicationPiecesContract.publishOne(new PostgresArchive(f.db,f.config),f.config,components)
    target
  }

  test("an installed final verification frontier refuses a surplus native position") {
    owned { f =>
      f.db.initialize()
      val p = publication(f)
      assertEquals(f.db.transaction(c => Sql.exec(c,s"""INSERT INTO ${Library.Verified}
        SELECT namespace,token,chunk_count,? FROM ${Library.Heads} WHERE raw_source=pg_catalog.convert_to(?,'UTF8')
          AND namespace=?""",encoded(uuid().toString),p.session.toString,encoded(SessionProjection.piecesNamespace))),1)
      refuse(Refusal.InvalidDensity)(closure(f))
    }
  }

  test("an orphan description pair cannot certify a final prefix") {
    owned { f =>
      f.db.initialize()
      val p = publication(f)
      assertEquals(f.db.transaction(c => Sql.exec(c,s"""INSERT INTO ${Library.Pairs}
        SELECT p.namespace,?,p.ordinal,p.key,p.value FROM ${Library.Pairs} p JOIN ${Library.Heads} h
          ON (h.namespace,h.root)=(p.namespace,p.root) WHERE h.raw_source=pg_catalog.convert_to(?,'UTF8')
          AND h.namespace=? AND p.ordinal=0""","ffffffff-ffff-ffff-ffff-ffffffffffff",p.session.toString,encoded(SessionProjection.headsNamespace))),1)
      refuse(Refusal.MissingLink)(closure(f))
    }
  }

  test("an unreferenced part cannot stand in for retired collection residue") {
    owned { f =>
      f.db.initialize()
      val p = publication(f)
      assertEquals(f.db.transaction(c => Sql.exec(c,s"""INSERT INTO ${Library.Parts}
        SELECT o.namespace,?,o.count,o.digest FROM ${Library.Parts} o JOIN ${Library.Ranges} r ON (r.namespace,r.part)=(o.namespace,o.part)
        JOIN ${Library.Heads} h ON (h.namespace,h.token)=(r.namespace,r.token) WHERE h.raw_source=pg_catalog.convert_to(?,'UTF8')
          AND h.namespace=? AND r.first=0""",uuid().toString,p.session.toString,encoded(SessionProjection.piecesNamespace))),1)
      refuse(Refusal.MissingLink)(closure(f))
    }
  }

  test("the part budget refuses before certifying a corpus outside it") {
    owned { f =>
      f.db.initialize()
      publication(f); publication(f)
      published(f) { (fence,frozen,p) =>
        refuse(Refusal.Limit) {
          run(PostgresTransferClosureSearch.check(fence,frozen,p,None,one,f.db.profiles,f.config.indexingPolicy.defaultEnabled,1))
        }
      }
    }
  }

  test("reopening a preparation cannot certify admission after its heap is rewritten") {
    owned { f =>
      f.db.initialize()
      val fence = current(f.db)
      val frozen = run(fence.freeze(request()))
      withBase { base =>
        run(opened(f,fence,frozen,base).use(_.prepareForSeal(one,one)))
        Using.resource(f.connection())(c => Sql.exec(c,s"VACUUM FULL ${Library.Accounts}"))
        f.reopened { reopened =>
          refuse(Refusal.SourceChanged) {
            run(opened(f,reopened,frozen,base).use(p =>
              PostgresTransferClosureSearch.check(reopened,frozen,p,None,one,f.db.profiles,f.config.indexingPolicy.defaultEnabled)))
          }
        }
      }
    }
  }

  test(HeldAndOmitted) {
    owned { f =>
      import ponygirls.auth.{IndexingChoice,IndexingPreferenceSql,IndexingService}
      f.db.initialize()
      publication(f)
      val small = new PostgresArchive(f.db,f.config) { override protected def piecesCountLimit: Int = 0 }
      PublicationPiecesContract.publishOne(small,f.config,components)
      f.db.transaction(c => IndexingPreferenceSql.store(c,IndexingService.Chronicle,f.config.indexingPolicy).setChoice("a",IndexingChoice.Disable))
      closure(f)
    }
  }

  test(StandaloneLife) {
    owned { f =>
      f.db.initialize()
      val archive = new PostgresArchive(f.db,f.config) {
        override protected def piecesPreparationLane(l: PiecesPreparation.CandidateLane): PiecesPreparation.CandidateLane = PiecesFillFixture.noPreparation(l)
        override protected def installPreparedPieces(work: => Unit): Unit = ()
      }
      val (source,_) = PublicationPiecesContract.publishOne(archive,f.config,components)
      val life = f.db.searchUnits.writeJoined { (_,_,p,_) =>
        val raw = source.session.toString
        assert(p.manifestHead(raw).isEmpty)
        p.createIncarnation(raw,p.incarnation(raw))(true)
      }
      published(f) { (fence,frozen,p) =>
        checked(f,fence,frozen,p)
        def locate(after: Option[Cursor]): Record.IndexExpectation = {
          val page = run(p.page(Kind.IndexExpectation,after,one))
          page.records.collectFirst { case e: Record.IndexExpectation if e.session == source.session && e.namespace == SessionProjection.piecesNamespace => e }
            .getOrElse(locate(Some(page.next.get)))
        }
        val e = locate(None)
        assertEquals((e.incarnation,e.live,e.installation),(life.epoch,life.live,None))
        assert(run(p.page(Kind.IndexOmission,None,one)).records.isEmpty)
      }
    }
  }

  // Fault injection as the fixture's table owner, restoring the frozen trigger in the same transaction.
  // The published preparation is deliberately not rebuilt from the replacement.
  private def replace(f: PostgresTransferFenceFixture.Fixture,table: String)(plant: java.sql.Connection => Int): Unit = f.db.transaction { c =>
    Sql.exec(c,s"ALTER TABLE ONLY $table DISABLE TRIGGER ch_transfer_frozen")
    assertEquals(plant(c),1)
    Sql.exec(c,s"ALTER TABLE ONLY $table ENABLE ALWAYS TRIGGER ch_transfer_frozen")
    ()
  }
  private def checked(f: PostgresTransferFenceFixture.Fixture,fence: PostgresTransferFence,frozen: Frozen,p: PostgresTransferPreparation): Unit =
    run(PostgresTransferClosureSearch.check(fence,frozen,p,None,one,f.db.profiles,f.config.indexingPolicy.defaultEnabled))

  test("changing only one stored publication pair after preparation cannot preserve the closure") {
    owned { f =>
      f.db.initialize()
      val source = publication(f).session
      published(f) { (fence,frozen,p) =>
        replace(f,Library.Pairs)(c => Sql.exec(c,s"""UPDATE ${Library.Pairs} p SET value=pg_catalog.convert_to(?,'UTF8')
          FROM ${Library.Heads} h WHERE (p.namespace,p.root)=(h.namespace,h.root) AND p.ordinal=0
            AND h.raw_source=pg_catalog.convert_to(?,'UTF8') AND h.namespace=?""",
          "fixture substitution",source.toString,encoded(SessionProjection.piecesNamespace)))
        refuse(Refusal.ManifestMismatch)(checked(f,fence,frozen,p))
      }
    }
  }

  test("a foreign account cannot discharge one namespace's same-count admission") {
    owned { f =>
      f.db.initialize()
      published(f) { (fence,frozen,p) =>
        replace(f,Library.Accounts)(c => Sql.exec(c,s"""UPDATE ${Library.Accounts} SET account=pg_catalog.convert_to(?,'UTF8')
          WHERE namespace=? AND account=pg_catalog.convert_to(?,'UTF8')""",
          "not a directory account",encoded(SessionProjection.headsNamespace),"a"))
        refuse(Refusal.MissingLink)(checked(f,fence,frozen,p))
      }
    }
  }

  private def openScratch(f: PostgresTransferFenceFixture.Fixture,session: java.util.UUID): ponygirls.retrieval.StageToken =
    f.db.searchUnits.writeJoined { (_,_,p,_) =>
      import ponygirls.retrieval.*
      val raw = session.toString
      val current = p.manifestRecords(None,8).find(_.source == raw).get
      val version = s"${uuid()}.${StageProgress.Empty.digest}"
      val authority = ManifestAuthority("fixture unfinished child",None)
      val owners = Set("a")
      val d = p.beginDescription(DescriptionSpec(raw,current.incarnation,DescriptionTarget.Install(version,Some(current.head),owners),
        uuid().toString,ManifestDescription(Vector.empty,Set.empty,true,false,None),0))
      p.beginStage(StageSpec(raw,current.incarnation,version,Some(current.head),authority,ponygirls.retrieval.lexical.LexicalRule.id,
        current.mode,0,d,owners,Some("a"),Some(current.head.pin),StageProgress.Empty.digest,None))(Some(authority))
    }

  test("a stage cannot keep a description by naming an unassigned draft") {
    owned { f =>
      f.db.initialize()
      val s = openScratch(f,publication(f).session)
      published(f) { (fence,frozen,p) =>
        replace(f,Library.Descriptions)(c => Sql.exec(c,s"UPDATE ${Library.Descriptions} SET assigned=NULL WHERE assigned=?",s.id))
        refuse(Refusal.MissingLink)(checked(f,fence,frozen,p))
      }
    }
  }

  private final case class Carry(source: java.util.UUID,donor: String,child: String,grand: String = "")
  private def carry(f: PostgresTransferFenceFixture.Fixture, pinDonor: Boolean, third: Boolean = false, collectFirst: Boolean = false,
    detach: Boolean = false): Carry = {
    val settings = f.config.copy(indexing=f.config.indexing.copy(incrementalPublication=true,metadataHorizonWindows=PiecesCarryFixture.Horizon))
    val trace = new PiecesCarryFixture.Trace(1)
    val archive = new PostgresArchive(f.db,settings) {
      override protected def piecesPreparationLane(l: PiecesPreparation.CandidateLane): PiecesPreparation.CandidateLane = trace.lane(l)
    }
    val root = PublicationFixtures.request(PublicationFixtures.dense(24))
    val session = archive.ingest("a",root).sessionId
    def claim(): Claim = archive.claim(Set(settings.profile),ClaimScope.Owner("a"),300).get
    def token: String = f.db.searchUnits.readForFill((_,p,_) => p.manifestHead(session.toString).get.pin.id)
    val first = claim()
    val vector = PiecesCarryFixture.OrdinaryVector
    val horizon = PiecesCarryFixture.Horizon
    assert(archive.publishProblems(first,new PiecesCarryFixture.Rows(first,None,24,Vector(0,4,8,12,16,20),Vector(0 until 24),vector,horizon,true)))
    val donor = token
    if (pinDonor) openScratch(f,session)
    archive.ingest("a",PublicationFixtures.request(PublicationFixtures.dense(30),Some(root.source),1))
    val next = claim()
    val parent = archive.publicationParent(next).get
    assert(archive.publishProblems(next,new PiecesCarryFixture.Rows(next,Some(parent),30,Vector(0,18,27),Vector(4 until 8,12 until 16,20 until 30),vector,horizon,true)))
    val child = token
    if (collectFirst) collectPieces(f)
    var grand = ""
    if (third) {
      archive.ingest("a",PublicationFixtures.request(PublicationFixtures.dense(36),Some(root.source),2))
      val last = claim()
      val grandparent = archive.publicationParent(last).get
      assert(archive.publishProblems(last,new PiecesCarryFixture.Rows(last,Some(grandparent),36,Vector(0,18,27),Vector(27 until 36),vector,horizon,true)))
      grand = token
    }
    if (detach) {
      // A third revision that cannot be indexed detaches the pieces life (PiecesSwitch withdrawal), as the Detach case does.
      val small = new PostgresArchive(f.db,settings) { override protected def piecesCountLimit: Int = 0 }
      small.ingest("a",PublicationFixtures.request(PublicationFixtures.dense(36),Some(root.source),2))
      val last = small.claim(Set(settings.profile),ClaimScope.Owner("a"),300).get
      val detached = small.publicationParent(last).get
      assert(small.publishProblems(last,new PiecesCarryFixture.Rows(last,Some(detached),36,Vector(0,18,27),Vector(27 until 36),vector,horizon,true)))
    }
    val proper = f.db.transaction(c => Sql.one(c,s"""SELECT true FROM ${Library.Ranges} r JOIN ${Library.Parts} p
      ON (r.namespace,r.part)=(p.namespace,p.part) WHERE r.token=? AND r.carry_digest IS NOT NULL AND r.count<p.count LIMIT 1""",
      child)(_.getBoolean(1)))
    assert(proper.contains(true),"the fixture did not retain a proper carried slice")
    Carry(session,donor,child,grand)
  }
  private def collectPieces(f: PostgresTransferFenceFixture.Fixture): Unit = {
    var done = false
    var steps = 0
    while (!done) {
      done = f.db.searchUnits.writeJoined { (_,_,p,_) => !p.collectManifest(p.collectionCheckpoint).progressed }
      steps += 1
      assert(steps < 128,"fixture collection did not drain")
    }
  }

  test(Collected) {
    owned { f =>
      f.db.initialize()
      val state = carry(f,pinDonor=false)
      collectPieces(f)
      f.db.transaction { c =>
        assertEquals(Sql.one(c,s"SELECT true FROM ${Library.Stages} WHERE token=?",state.donor)(_.getBoolean(1)),None)
        assert(Sql.one(c,s"SELECT installed FROM ${Library.Versions} WHERE latest=?",state.donor)(_.getBoolean(1)).contains(true))
      }
      published(f) { (fence,frozen,p) =>
        checked(f,fence,frozen,p)
        replace(f,Library.Pieces)(c => Sql.exec(c,s"""UPDATE ${Library.Pieces} x SET slot=chosen.count
          FROM (SELECT r.namespace,r.part,r.part_first,o.count FROM ${Library.Ranges} r JOIN ${Library.Parts} o
            ON (r.namespace,r.part)=(o.namespace,o.part) WHERE r.token=? AND r.carry_digest IS NOT NULL AND r.count<o.count
            ORDER BY r.first LIMIT 1) chosen WHERE (x.namespace,x.part,x.slot)=(chosen.namespace,chosen.part,chosen.part_first)""",state.child))
        refuse(Refusal.InvalidDensity)(checked(f,fence,frozen,p))
      }
    }
  }

  test(WrongOffset) {
    owned { f =>
      f.db.initialize()
      val state = carry(f,pinDonor=false)
      assertEquals(f.db.transaction(c => Sql.exec(c,"""UPDATE pony_retrieval_mf_carried_appends
        SET parent_first=parent_first+1 WHERE (namespace,token,first)=(SELECT namespace,token,first
          FROM pony_retrieval_mf_carried_appends WHERE token=? ORDER BY first LIMIT 1)""",state.child)),1)
      refuse(Refusal.ManifestMismatch)(closure(f))
    }
  }

  test(MissingDonor) {
    owned { f =>
      f.db.initialize()
      val state = carry(f,pinDonor=true)
      published(f) { (fence,frozen,p) =>
        // Leave the physical slice alive through the installed child and leave the parent's
        // retained range suffix dense. Only the unfinished child's pin requires all of the prefix.
        f.db.transaction { c =>
          val dependent = "pony_retrieval_mf_carried_appends" // the range delete fires ON DELETE CASCADE
          val changed = List(Library.Ranges,dependent,Library.Verified)
          changed.foreach(t => Sql.exec(c,s"ALTER TABLE ONLY $t DISABLE TRIGGER ch_transfer_frozen"))
          val removed = Sql.one(c,s"SELECT count FROM ${Library.Ranges} WHERE token=? AND first=0",state.donor)(_.getInt(1)).get
          assertEquals(Sql.exec(c,s"DELETE FROM ${Library.Ranges} WHERE token=? AND first=0",state.donor),1)
          assertEquals(Sql.exec(c,s"DELETE FROM ${Library.Verified} WHERE token=? AND ordinal>=0 AND ordinal<?",state.donor,removed),removed)
          changed.reverse.foreach(t => Sql.exec(c,s"ALTER TABLE ONLY $t ENABLE ALWAYS TRIGGER ch_transfer_frozen"))
        }
        refuse(Refusal.MissingLink)(checked(f,fence,frozen,p))
      }
    }
  }


  // Round 3 (the second review). The reviewer's sequences first; each expects what the product's own cleanup leaves.
  private def count(f: PostgresTransferFenceFixture.Fixture,sql: String,args: Sql.Param*): Int =
    f.db.transaction(c => Sql.one(c,sql,args*)(_.getInt(1))).get

  // The collector's queue to its end; the bound is for a fixture that does not reach it.
  private def drainManifest(f: PostgresTransferFenceFixture.Fixture): Unit = {
    var steps = 0
    while (f.db.searchUnits.writeJoined((_,_,p,_) => p.collectManifest(p.collectionCheckpoint).progressed)) {
      steps += 1
      assert(steps < 4096,"fixture collection did not drain")
    }
  }

  // The stated limit: a carried append whose donor is no longer whole is refused in every epoch, an ended one included.
  test(Ended) {
    owned { f =>
      f.db.initialize()
      val state = carry(f,pinDonor=false,collectFirst=true,detach=true)
      assertEquals(count(f,s"SELECT count(*) FROM ${Library.Heads} WHERE namespace=?",piecesKey),0)
      var steps = 0
      while (count(f,s"SELECT count(*) FROM ${Library.Versions} WHERE namespace=? AND latest=?",piecesKey,state.donor) > 0) {
        f.db.searchUnits.writeJoined((_,_,p,_) => p.collectManifest(p.collectionCheckpoint))
        steps += 1
        assert(steps < 512,"fixture collection did not reach the donor's registry row")
      }
      // The precondition: no registry row names the donor while the child still holds a carried append.
      assert(count(f,"SELECT count(*) FROM pony_retrieval_mf_carried_appends WHERE token=?",state.child) > 0,"the child's receipts were collected first")
      refuse(Refusal.MissingLink)(closure(f))
    }
  }

  // The reviewer's sequence R3-1: between the purge and the collector's first turn.
  test(Purged) {
    owned { f =>
      f.db.initialize()
      val state = carry(f,pinDonor=false,collectFirst=true,detach=true)
      assertEquals(count(f,s"SELECT count(*) FROM ${Library.Stages} WHERE token=?",state.donor),0)
      assertEquals(count(f,s"SELECT count(*) FROM ${Library.Stages} WHERE token=? AND NOT retired",state.child),1)
      assert(count(f,"SELECT count(*) FROM pony_retrieval_mf_carried_appends WHERE token=?",state.child) > 0,"the child carries no append")
      assertEquals(count(f,s"""SELECT count(*) FROM ${Library.Stages} s JOIN pony_retrieval_mf_lives l ON (l.namespace,l.source_id)=(s.namespace,s.source_id)
        WHERE s.token=? AND s.epoch<l.epoch""",state.child),1)
      // The state is not refused: the donor's registry row is still stored and installed (DetachedVersions has not run).
      assertEquals(count(f,s"SELECT count(*) FROM ${Library.Versions} WHERE namespace=? AND latest=? AND installed",piecesKey,state.donor),1)
      closure(f)
    }
  }

  // The same source after the collector ran to its end: no donor row and no receipt of the child remain. The closure
  // freezes the source, which ends its collection, so the drained state is a source of its own, not a second call.
  test(Drained) {
    owned { f =>
      f.db.initialize()
      val state = carry(f,pinDonor=false,collectFirst=true,detach=true)
      drainManifest(f)
      assertEquals(count(f,s"SELECT count(*) FROM ${Library.Versions} WHERE namespace=? AND latest=?",piecesKey,state.donor),0)
      assertEquals(count(f,"SELECT count(*) FROM pony_retrieval_mf_carried_appends WHERE token=?",state.child),0)
      closure(f)
    }
  }

  // The reviewer's sequence R3-2: the ForgedDonor substitution on a retired child of an ended epoch whose donor survives.
  test(Surviving) {
    owned { f =>
      f.db.initialize()
      val state = carry(f,pinDonor=false,detach=true)
      var steps = 0
      while (count(f,s"SELECT count(*) FROM ${Library.Stages} WHERE token=? AND retired",state.child) == 0) {
        f.db.searchUnits.writeJoined((_,_,p,_) => p.collectManifest(p.collectionCheckpoint))
        steps += 1
        assert(steps < 512,"fixture collection did not retire the child")
      }
      assertEquals(count(f,s"SELECT count(*) FROM ${Library.Stages} WHERE token=?",state.donor),1)
      assertEquals(count(f,s"SELECT count(*) FROM ${Library.Versions} WHERE namespace=? AND latest=?",piecesKey,state.donor),1)
      val fake = uuid().toString
      update(f,s"""UPDATE ${Library.Stages} SET spec=pg_catalog.convert_to(jsonb_set(jsonb_set(pg_catalog.convert_from(spec,'UTF8')::jsonb,
        '{3,0,1}',to_jsonb(?::text)),'{8,1}',to_jsonb(?::text))::text,'UTF8') WHERE token=?""",fake,fake,state.child)
      update(f,"""UPDATE pony_retrieval_mf_carried_appends SET parent_first=parent_first+1 WHERE (namespace,token,first)=(SELECT namespace,token,first
        FROM pony_retrieval_mf_carried_appends WHERE token=? ORDER BY first LIMIT 1)""",state.child)
      refuse(Refusal.MissingLink)(closure(f))
    }
  }

  test(Foreign) {
    owned { f =>
      f.db.initialize()
      val state = carry(f,pinDonor=false,third=true,collectFirst=true)
      assertEquals(count(f,s"SELECT count(*) FROM ${Library.Stages} WHERE token=?",state.donor),0)
      assertEquals(count(f,s"SELECT count(*) FROM ${Library.Stages} WHERE token=?",state.child),1)
      val version = f.db.transaction(c => Sql.one(c,s"SELECT pg_catalog.convert_from(spec,'UTF8')::jsonb #>> '{8,0}' FROM ${Library.Stages} WHERE token=?",state.child)(_.getString(1))).get
      update(f,s"""UPDATE ${Library.Stages} SET spec=pg_catalog.convert_to(jsonb_set(jsonb_set(jsonb_set(jsonb_set(pg_catalog.convert_from(spec,'UTF8')::jsonb,
        '{3,0,0}',to_jsonb(?::text)),'{8,0}',to_jsonb(?::text)),'{3,0,1}',to_jsonb(?::text)),'{8,1}',to_jsonb(?::text))::text,'UTF8') WHERE token=?""",
        version,version,state.donor,state.donor,state.grand)
      update(f,"""UPDATE pony_retrieval_mf_carried_appends SET parent_first=parent_first+1 WHERE (namespace,token,first)=(SELECT namespace,token,first
        FROM pony_retrieval_mf_carried_appends WHERE token=? ORDER BY first LIMIT 1)""",state.grand)
      refuse(Refusal.ManifestMismatch)(closure(f))
    }
  }

  test(Pruned) {
    owned { f =>
      f.db.initialize()
      val state = carry(f,pinDonor=false,third=true,collectFirst=true)
      assertEquals(count(f,s"SELECT count(*) FROM ${Library.Stages} WHERE token=?",state.donor),0)
      // What the sweep's removePrunable deletes: the journal row of a candidate that is no longer published.
      assertEquals(f.db.transaction(c => Sql.exec(c,"DELETE FROM ch_pieces_preparation WHERE installed_pin=?",state.child)),1)
      closure(f)
    }
  }

  test(Restore) {
    owned { f =>
      import ponygirls.retrieval.*
      f.db.initialize()
      val session = publication(f).session
      f.db.searchUnits.writeJoined { (_,_,p,_) =>
        val raw = session.toString
        val current = p.manifestRecords(None,8).find(_.source == raw).get
        val version = s"${uuid()}.${current.digest}"
        val authority = ManifestAuthority("fixture unfinished restore",None)
        val owners = current.owners
        val d = p.beginDescription(DescriptionSpec(raw,current.incarnation,DescriptionTarget.Install(version,Some(current.head),owners),
          uuid().toString,ManifestDescription(Vector.empty,Set.empty,true,false,None),0))
        val target = StageSpec(raw,current.incarnation,version,Some(current.head),authority,ponygirls.retrieval.lexical.LexicalRule.id,
          current.mode,current.chunkCount,d,owners,current.admissionOwner,None,current.digest,None)
        val held = HeldPublication(SessionProjection.piecesNamespace,raw,current.incarnation,current.head.pin,owners,current.admissionOwner,
          ponygirls.retrieval.lexical.LexicalRule.id,current.mode.asInstanceOf[ManifestMode.Vectors],current.chunkCount,current.digest)
        p.beginRestore(RestoreSpec(target,held,"fixture-checkpoint"))(Some(authority),new HeldProof { def verify(access: HeldAccess): Boolean = true })
      }
      assertEquals(count(f,s"SELECT count(*) FROM ${Library.Stages} WHERE namespace=? AND restore_binding IS NOT NULL",piecesKey),1)
      closure(f)
    }
  }
  private val piecesKey = encoded(SessionProjection.piecesNamespace)
  private def pieceHead(f: PostgresTransferFenceFixture.Fixture,session: java.util.UUID): String = f.db.transaction(c =>
    Sql.one(c,s"SELECT token FROM ${Library.Heads} WHERE namespace=? AND raw_source=pg_catalog.convert_to(?,'UTF8')",
      piecesKey,session.toString)(_.getString(1))).get
  private def update(f: PostgresTransferFenceFixture.Fixture,sql: String,args: Sql.Param*): Unit =
    assertEquals(f.db.transaction(c => Sql.exec(c,sql,args*)),1)

  test(LostInstallation) {
    owned { f =>
      f.db.initialize()
      val p = publication(f)
      val token = pieceHead(f,p.session)
      assertEquals(f.db.transaction(c => Sql.exec(c,s"DELETE FROM ${Library.Heads} WHERE namespace=? AND token=?",piecesKey,token)),1)
      update(f,s"UPDATE ${Library.Versions} SET installed=false WHERE namespace=? AND latest=?",piecesKey,token)
      refuse(Refusal.MissingLink)(closure(f))
    }
  }

  test(Detach) {
    owned { f =>
      f.db.initialize()
      val archive = new PostgresArchive(f.db,f.config)
      val text = "one publication piece"
      val message = PublicationFixtures.message("m0",0,text)
      val first = PublicationFixtures.request(List(message))
      val session = archive.ingest("a",first).sessionId
      def publish(a: PostgresArchive): Unit = {
        val claim = a.claim(Set(f.config.profile),ClaimScope.Owner("a"),300).get
        val chunk = Chunk(java.util.UUID.randomUUID(),session,text,"one piece",List("one"),List(Span(message.id,0,text.length)),0.0)
        assert(a.publish(claim,List(IndexedChunk(chunk,components))))
      }
      publish(archive)
      assert(f.db.transaction(c => Sql.one(c,s"SELECT true FROM ${Library.Heads} WHERE namespace=?",piecesKey)(_.getBoolean(1))).nonEmpty)
      archive.ingest("a",PublicationFixtures.request(List(message),Some(first.source),1))
      publish(new PostgresArchive(f.db,f.config) { override protected def piecesCountLimit: Int = 0 })
      assertEquals(f.db.transaction(c => Sql.one(c,s"SELECT true FROM ${Library.Heads} WHERE namespace=?",piecesKey)(_.getBoolean(1))),None)
      closure(f)
    }
  }

  test(ForgedDonor) {
    owned { f =>
      f.db.initialize()
      val state = carry(f,pinDonor=false)
      val fake = uuid().toString
      update(f,s"""UPDATE ${Library.Stages} SET spec=pg_catalog.convert_to(jsonb_set(jsonb_set(pg_catalog.convert_from(spec,'UTF8')::jsonb,
        '{3,0,1}',to_jsonb(?::text)),'{8,1}',to_jsonb(?::text))::text,'UTF8') WHERE token=?""",fake,fake,state.child)
      update(f,"""UPDATE pony_retrieval_mf_carried_appends SET parent_first=parent_first+1 WHERE (namespace,token,first)=(SELECT namespace,token,first
        FROM pony_retrieval_mf_carried_appends WHERE token=? ORDER BY first LIMIT 1)""",state.child)
      refuse(Refusal.MissingLink)(closure(f))
    }
  }

  private def abandonedScratch(f: PostgresTransferFenceFixture.Fixture): ponygirls.retrieval.StageToken = {
    val s = openScratch(f,publication(f).session)
    f.db.searchUnits.writeJoined((_,_,p,_) => p.abandonStage(s))
    collectPieces(f)
    s
  }

  test(UnexplainedInstalled) {
    owned { f =>
      f.db.initialize()
      val s = abandonedScratch(f)
      update(f,s"UPDATE ${Library.Versions} SET installed=true WHERE namespace=? AND latest=?",piecesKey,s.id)
      refuse(Refusal.MissingLink)(closure(f))
    }
  }

  test(AbandonedCollected) {
    owned { f =>
      f.db.initialize()
      val s = abandonedScratch(f)
      assertEquals(f.db.transaction(c => Sql.one(c,s"SELECT installed FROM ${Library.Versions} WHERE latest=?",s.id)(_.getBoolean(1))),Some(false))
      closure(f)
    }
  }

  test(ThreeInstalls) {
    owned { f =>
      f.db.initialize()
      val state = carry(f,pinDonor=false,third=true)
      collectPieces(f)
      f.db.transaction { c =>
        assertEquals(Sql.one(c,s"SELECT true FROM ${Library.Stages} WHERE token=?",state.donor)(_.getBoolean(1)),None)
        assertEquals(Sql.one(c,s"SELECT true FROM ${Library.Stages} WHERE token=?",state.child)(_.getBoolean(1)),None)
        assertEquals(Sql.one(c,s"SELECT count(*) FROM ${Library.Versions} WHERE namespace=? AND installed",piecesKey)(_.getInt(1)),Some(3))
      }
      closure(f)
    }
  }

  test(HiddenDescription) {
    owned { f =>
      f.db.initialize()
      val p = publication(f)
      assertEquals(f.db.transaction(c => Sql.exec(c,s"""UPDATE ${Library.Descriptions} d SET eligible=false FROM ${Library.Heads} h
        WHERE (d.namespace,d.root)=(h.namespace,h.root) AND h.namespace=?""",piecesKey)),1)
      assertEquals(pieceHead(f,p.session).nonEmpty,true)
      refuse(Refusal.ManifestMismatch)(closure(f))
    }
  }

  private def openCarrying(f: PostgresTransferFenceFixture.Fixture,session: java.util.UUID,count: Int,parentFirst: Int): ponygirls.retrieval.StageToken =
    f.db.searchUnits.writeJoined { (_,_,p,_) =>
      import ponygirls.retrieval.*
      val raw = session.toString
      val current = p.manifestRecords(None,8).find(_.source == raw).get
      val version = s"${uuid()}.${StageProgress.Empty.digest}"
      val authority = ManifestAuthority("fixture unfinished carrying child",None)
      val owners = Set("a")
      val d = p.beginDescription(DescriptionSpec(raw,current.incarnation,DescriptionTarget.Install(version,Some(current.head),owners),
        uuid().toString,ManifestDescription(Vector.empty,Set.empty,true,false,None),0))
      val stage = p.beginStage(StageSpec(raw,current.incarnation,version,Some(current.head),authority,ponygirls.retrieval.lexical.LexicalRule.id,
        current.mode,count,d,owners,Some("a"),Some(current.head.pin),StageProgress.Empty.digest,None))(Some(authority))
      p.stagePart(stage,StagePart.Carried(0,count,parentFirst))(Some(authority))
      stage
    }

  test(MissingReceipt) {
    owned { f =>
      f.db.initialize()
      val s = openCarrying(f,publication(f).session,1,0)
      f.db.searchUnits.writeJoined((_,_,p,_) => p.abandonStage(s))
      update(f,"DELETE FROM pony_retrieval_mf_carried_appends WHERE token=?",s.id)
      refuse(Refusal.MissingLink)(closure(f))
    }
  }

  test(SubSlice) {
    owned { f =>
      f.db.initialize()
      val state = carry(f,pinDonor=false)
      // The donor's range [4,8) is one origin range of four slots; parent slot 5 is its second slot.
      val s = openCarrying(f,state.source,1,5)
      update(f,s"UPDATE ${Library.Ranges} SET carry_digest=? WHERE token=? AND first=0",ponygirls.retrieval.RetrievalChecks.hash("a different commitment"),s.id)
      refuse(Refusal.ManifestMismatch)(closure(f))
    }
  }

  test(ForgedBinding) {
    owned { f =>
      f.db.initialize()
      val s = openScratch(f,publication(f).session)
      update(f,s"""UPDATE ${Library.Versions} SET binding=pg_catalog.convert_to(
        jsonb_build_array(pg_catalog.convert_from(binding,'UTF8')::jsonb,null)::text,'UTF8') WHERE namespace=? AND latest=?""",piecesKey,s.id)
      refuse(Refusal.ManifestMismatch)(closure(f))
    }
  }

  test(ForeignRequest) {
    owned { f =>
      f.db.initialize()
      val s = openScratch(f,publication(f).session)
      update(f,s"""UPDATE ${Library.Stages} SET spec=pg_catalog.convert_to(jsonb_set(pg_catalog.convert_from(spec,'UTF8')::jsonb,
        '{6,3}',to_jsonb(?::text))::text,'UTF8') WHERE namespace=? AND token=?""",uuid().toString,piecesKey,s.id)
      refuse(Refusal.MissingLink)(closure(f))
    }
  }

  test(EightInstallations) {
    owned { f =>
      f.db.initialize()
      val archive = new PostgresArchive(f.db,f.config)
      // A passage holds at most 16 tags, so 132 passages carry 2,112 distinct tags: one installation's description
      // alone needs about 2 * 2,112 statement visits; eight of them exceed the 32,768 of one checked unit.
      (0 until 8).foreach { _ =>
        val messages = List.tabulate(132)(i => PublicationFixtures.message(s"m$i",i,s"piece $i"))
        val receipt = archive.ingest("a",PublicationFixtures.request(messages))
        val claim = archive.claim(Set(f.config.profile),ClaimScope.Owner("a"),300).get
        val chunks = messages.zipWithIndex.map { (m,i) =>
          IndexedChunk(Chunk(java.util.UUID.randomUUID(),receipt.sessionId,m.text,"one piece",List.tabulate(16)(j => s"t${i*16+j}"),
            List(Span(m.id,0,m.text.length)),0.0),components)
        }
        assert(archive.publish(claim,chunks))
      }
      assertEquals(f.db.transaction(c => Sql.one(c,s"SELECT count(*) FROM ${Library.Heads} WHERE namespace=?",piecesKey)(_.getInt(1))),Some(8))
      val production = Bounds.Production
      val fence = current(f.db)
      val frozen = run(fence.freeze(request()))
      withBase { base =>
        run(opened(f,fence,frozen,base).use(_.prepareForSeal(production,production)))
          f.reopened { reopened =>
          run(opened(f,reopened,frozen,base).use(p => PostgresTransferClosureSearch.check(reopened,frozen,p,None,production,f.db.profiles,f.config.indexingPolicy.defaultEnabled)))
        }
        }
    }
  }

  test(FakeInitial) {
    owned { f =>
      f.db.initialize()
      val archive = new PostgresArchive(f.db,f.config) {
        override protected def piecesPreparationLane(l: PiecesPreparation.CandidateLane): PiecesPreparation.CandidateLane = PiecesFillFixture.noPreparation(l)
        override protected def installPreparedPieces(work: => Unit): Unit = ()
      }
      val (source,_) = PublicationPiecesContract.publishOne(archive,f.config,components)
      f.db.searchUnits.writeJoined { (_,_,p,_) =>
        val raw = source.session.toString
        p.createIncarnation(raw,p.incarnation(raw))(true)
      }
      update(f,s"UPDATE ${Library.Lives} SET epoch=0,live=false WHERE namespace=? AND source_id=?",piecesKey,encoded(source.session.toString))
      refuse(Refusal.ManifestMismatch)(closure(f))
    }
  }
}

/** An offline measurement, not a case: `Test/runMain chronicle.storage.transfer.PartSetMeasurement`. It fills the
  * closure's part set with its production cap of distinct ids (memory only, no database) and prints the heap the
  * set retains next to the conservative allocation charge the closure reserves for it. */
object PartSetMeasurement {
  private def heap(): Long = {
    (0 until 3).foreach { _ => System.gc(); Thread.sleep(200) }
    val mx = java.lang.management.ManagementFactory.getMemoryMXBean.getHeapMemoryUsage
    mx.getUsed
  }
  private def fill(label: String,id: Int => java.util.UUID): Unit = {
    val limit = PostgresTransferClosureSearch.MaxParts
    val before = heap()
    val set = new PostgresTransferClosureSearch.Parts(limit)
    val digest = "0123456789abcdef" * 4
    val t0 = System.nanoTime()
    (0 until limit).foreach(i => assert(set.addRange(id(i),0,1,true,Some(digest))))
    val millis = (System.nanoTime()-t0)/1000000
    val after = heap()
    val groups = (limit+4095)/4096
    println(f"PART SET $label: ids=$limit retained=${after-before}%d bytes charge=${set.chargeFor(groups)}%d bytes fill=${millis}%d ms maxMemory=${Runtime.getRuntime.maxMemory}%d")
    assert(set.hashCode != 0)
  }
  def main(args: Array[String]): Unit = {
    val random = new java.util.SplittableRandom(20261213L)
    fill("random ids",_ => new java.util.UUID(random.nextLong(),random.nextLong()))
    fill("consecutive ids",i => new java.util.UUID(0L,i.toLong))
  }
}
