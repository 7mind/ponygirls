package chronicle

import cats.effect.unsafe.implicits.global
import chronicle.api.*
import io.circe.Json
import java.util.UUID
import java.util.concurrent.{ConcurrentHashMap,ConcurrentLinkedQueue}
import scala.concurrent.duration.*
import scala.jdk.CollectionConverters.*
import EmbeddingChangeCount.{Continued,Moment,Outcome,Reason}

/** What the cases of the count before a change of the embedding space share
  * (docs/drafts/20261206-0100-chronicle-embedding-change-count-spec.md, section 10): a run of the count as the
  * process of a configuration makes it, read from the function that the command prints from; what its lines say,
  * field by field; and an archive in which every source's class is known, with what a start and the jobs then do
  * to each source. */
object EmbeddingChangeCountCases extends munit.Assertions {
  import ArchiveStateFixtures.claim
  import EmbeddingSpaceCases.{annotated,jobs,kept}
  import EmbeddingSpaceJobCases.{Lane,failedUnmatched,unmatchedCode}
  import PublishedDecisionCases.{Session,decisionOf,inputs,lease,lineage,plain}
  import WindowReuseFixtures.{message,request}
  import IndexCheckpoints.annotation
  private val prefix="embedding change count"
  /** The fields `name=value` of a line. */
  def fields(line: String): Map[String,String] = line.split(' ').toList.collect { case s"$name=$value" => name->value }.toMap
  /** The numbers of an owner's line and of a total's, in the line's order. */
  val numbers=List("sessions","verified","nothingExpected","unmatched","unmatchedChain","unmatchedAbsent","unmatchedOwn","unmatchedOwnKeyed","unmatchedOwnCandidate","unmatchedOwnCandidateUnfinished",
    "unmatchedReference","faulty","carriedFailed","carriedFailedPublished","noJob","noJobEmbedded","noJobPublished","unregistered","notWalked","notWalkedTimeout","notWalkedLock")
  /** The numbers of a line as a case states them: every number that it does not name is 0. */
  def stated(named: (String,Int)*): String = { val of=named.toMap; assert(of.keySet.subsetOf(numbers.toSet),of.keySet--numbers); numbers.map(name => s"$name=${of.getOrElse(name,0)}").mkString(" ") }
  /** The owner's id of a line that has one, read back from the line (the specification's amendment E8): the text
    * after ` owner=` up to the next space where it does not begin with a double quote, and otherwise the JSON string
    * that begins there. */
  def ownerOf(line: String)(using munit.Location): String = {
    val from=line.indexOf(" owner=")+" owner=".length
    assert(from>=" owner=".length,s"a line without an owner: $line")
    if(!line.startsWith("\"",from)) line.substring(from).takeWhile(_!=' ')
    else {
      // The quote that ends the string: the first that an even number of backslashes precedes.
      val end=(from+1 until line.length).find(at => line.charAt(at)=='"' && line.substring(from+1,at).reverse.takeWhile(_=='\\').length%2==0).getOrElse(fail(s"an id without its end: $line"))
      io.circe.parser.parse(line.substring(from,end+1)).flatMap(_.as[String]).fold(error => fail(s"$error: $line"),identity)
    }
  }
  /** One run of the count: its lines in their order, the class that the walk told its observer of each session, and
    * what the run answered (whether the count is complete). */
  final case class Counted(lines: List[String],classes: Map[UUID,Outcome],complete: Boolean) {
    private def one(start: String)(using munit.Location): String = lines.filter(_.startsWith(start)) match {
      case List(line) => line
      case found => fail(s"one line was to begin with '$start': $found of $lines")
    }
    def first(using munit.Location): String = one(s"$prefix: ")
    def unselected(using munit.Location): String = one(s"$prefix unselected ")
    def notClassified: List[String] = lines.filter(_.startsWith(s"$prefix not classified"))
    /** The owners' lines, in their order. */
    def owners: List[String] = lines.filter(_.startsWith(s"$prefix owner="))
    def owner(id: String)(using munit.Location): String = one(s"$prefix owner=$id ")
    def totals: List[String] = lines.filter(_.startsWith(s"$prefix total "))
    def last: String = lines.last
    /** The sums that every owner's line and every total's holds (CC.R12), and each total against its owners' lines. */
    def summed()(using munit.Location): Unit = {
      (owners++totals).foreach { line =>
        val of=fields(line).view.filterKeys(numbers.toSet).mapValues(_.toInt).toMap
        assertEquals(of.keySet,numbers.toSet,line)
        assertEquals(of("sessions"),List("verified","nothingExpected","unmatched","faulty","carriedFailed","noJob","unregistered","notWalked").map(of).sum,line)
        assertEquals(of("unmatched"),List("unmatchedChain","unmatchedAbsent","unmatchedOwn","unmatchedReference").map(of).sum,line)
        assertEquals(of("notWalked"),of("notWalkedTimeout")+of("notWalkedLock"),line)
      }
      assertEquals(totals.map(fields(_)("indexing")),List("on","off"),"both totals, `on` first")
      totals.foreach { total =>
        val (of,theirs)=(fields(total),owners.map(fields).filter(_("indexing")==fields(total)("indexing")))
        assertEquals(of("owners").toInt,theirs.size,total)
        numbers.foreach(name => assertEquals(of(name).toInt,theirs.map(_(name).toInt).sum,s"$name of $total"))
      }
      assertEquals(fields(first)("owners").toInt,owners.size)
      assertEquals(fields(first)("sessions").toInt,owners.map(fields(_)("sessions").toInt).sum)
    }
  }
  /** A count on `db`, the pool of a process of `config`, under the identity that the configuration declares, decided
    * on the adoption that the ledger holds: what `migrate` and a start of that configuration resolve. `io` is the
    * count in the command's stage, as `Main` runs it; `lines` and `classes` are what it has printed and what its walk
    * has told the observer of each session so far, also where it then fails or is stopped. */
  final class Run(db: Database,config: Config,observe: Moment => Unit,reading: PublishedDecisions.Reader => PublishedDecisions.Reader,candidates: List[String]=Nil) {
    private val (printed,told)=(new ConcurrentLinkedQueue[String](),new ConcurrentHashMap[UUID,Outcome]())
    private val resolution=EmbeddingResolution.declared(config,db.transaction(EmbeddingLedger.saved))
    val io: cats.effect.IO[Boolean] = ponygirls.runtime.StartFailure.stage("count-embedding-change",new EmbeddingChangeCount(db,config,resolution,candidates,reading).run({ moment =>
      moment match { case Moment.Classed(session,outcome) => assert(told.put(session,outcome)==null,s"$session was classed twice"); case _ => () }
      observe(moment)
    },line => { printed.add(line); () }))
    def lines: List[String] = printed.asScala.toList
    def classes: Map[UUID,Outcome] = told.asScala.toMap
    /** The count, run to its end. */
    def counted(): Counted = { val complete=io.unsafeRunSync(); Counted(lines,classes,complete) }
  }
  def on(db: Database,config: Config,observe: Moment => Unit = _ => (),reading: PublishedDecisions.Reader => PublishedDecisions.Reader = EmbeddingChangeCount.once,candidates: List[String]=Nil): Counted =
    new Run(db,config,observe,reading,candidates).counted()
  /** A count of a process of `config`, which need not be the configuration of any process that started there, on a
    * pool of its own on the database of `s`, closed when `body` has ended. */
  def running[A](s: PostgresStore,config: Config,observe: Moment => Unit)(body: Run => A): A = {
    Check(config.jdbcUrl==s.config.jdbcUrl,"test","the count is of the store's database")
    scala.util.Using.resource(new Database(config,IndexProfileCatalog.current(config)))(db => body(new Run(db,config,observe,EmbeddingChangeCount.once)))
  }
  /** The same, run to its end. */
  def counted(s: PostgresStore,config: Config,observe: Moment => Unit = _ => (),reading: PublishedDecisions.Reader => PublishedDecisions.Reader = EmbeddingChangeCount.once,candidates: List[String]=Nil): Counted = {
    Check(config.jdbcUrl==s.config.jdbcUrl,"test","the count is of the store's database")
    scala.util.Using.resource(new Database(config,IndexProfileCatalog.current(config)))(on(_,config,observe,reading,candidates))
  }
  /** An exclusive lock on `table` that another connection of the store's pool holds from now until `release`: a
    * statement of a unit that reads the table waits for it. */
  final class Held(s: PostgresStore,table: String) {
    private val (taken,let)=(new java.util.concurrent.CountDownLatch(1),new java.util.concurrent.CountDownLatch(1))
    private val holder=java.util.concurrent.CompletableFuture.runAsync { () =>
      s.db.transaction { c => Sql.exec(c,s"LOCK TABLE $table IN ACCESS EXCLUSIVE MODE"); taken.countDown(); let.await(30,java.util.concurrent.TimeUnit.SECONDS); () }
    }
    assert(taken.await(20,java.util.concurrent.TimeUnit.SECONDS),s"$table was not locked")
    def release(): Unit = { let.countDown(); holder.get(20,java.util.concurrent.TimeUnit.SECONDS); () }
  }
  /** `config` with five users beyond the fixture's three. */
  def wide(config: Config): Config = ClaimOrderFixtures.withUsers(config,"d","e","f","g","h")
  /** A terminal code (FailureRecord.terminal): a job that fails with it is Failed at once, whatever its attempts. */
  val failure=IndexingBudget.exceededCode
  /** A session of one message `id`, whose one window's first message it is. */
  def one(id: String): List[Message] = List(message(id,0,s"the one message of $id"))
  /** A session of `owner` with `values`, published at its head by the process of `s` with the decision that
    * WindowReuseFixtures.Annotator gives its first window under `goal`: a session of one window takes that decision
    * when it is embedded again. */
  def publishedBy(s: PostgresStore,owner: String,values: List[Message]): UUID = {
    val receipt=s.archive.ingest(owner,request(values)); val taken=claim(s,owner,lease)
    assertEquals((taken.jobId,taken.profile),(receipt.jobId,s.config.profile))
    val (window,input)=inputs(values,"goal").head
    s.archive.checkpoint(taken,annotation(taken,0,input),decisionOf(window,"goal")); s.storePublication(taken,Nil)
    receipt.sessionId
  }
  /** A process of `declared` on the database of `s` that has made no start, as a release that does not retarget
    * runs one: its ports and hooks, on a pool of its own. `ended` is given what ends it. */
  def unstarted(s: PostgresStore,declared: Config,ended: (() => Unit) => Unit): PostgresStore = {
    Check(declared.jdbcUrl==s.config.jdbcUrl,"test","a process beside a store is one on the store's database")
    val catalog=IndexProfileCatalog.current(declared); val pool=new Database(declared,catalog)
    val process=new PostgresStore(declared,catalog,pool)
    ended(() => try process.close() finally pool.close())
    process
  }
  /** A source of the archive with the class that the count is to give it (`outcome`) and what a start under the
    * counted destination and the jobs are then to make of it (`after`). */
  final case class Source(name: String,session: UUID,outcome: Outcome,after: After,owner: String="a")
  /** What a start and the worker make of a source. `Nothing`: no row of ch_jobs under the destination's profile is
    * inserted or written for it. `Carried`: its head's job is Failed with the earlier job's code. `Completed`: its
    * head's job ends Complete. `Unmatched`: its head's job is Failed `annotation-decision-unmatched` at window 0 of
    * `windows`, and the worker's line says `compared` of the decision's place. */
  enum After {
    case Nothing
    case Carried
    case Completed
    case Unmatched(windows: Int,compared: String)
  }
  /** The archive of CC.N1. `base`: the process of the fixture's configuration with eight users. `sources`: the
    * sources of owner `a`, whose target is the base profile, each with its class. `unselected`: the line of the
    * owners that are not selected, as a case states it. `asked`: the first message of every window that the annotation
    * model may be asked for after a start, which are the windows that are not expected. `returning`: whether the
    * destination `next` is registered and the archive holds what a return to it finds. */
  final class Archive(val base: PostgresStore,val next: Config,val sources: List[Source],val unselected: String,val asked: Set[String],val returning: Boolean) {
    def session(name: String): UUID = sources.find(_.name==name).getOrElse(fail(s"no source $name")).session
  }
  /** Builds the archive of CC.N1 on the store `first` of the fixture's configuration, for a change to `next`, another
    * embedding space of that configuration's annotation identity.
    *
    * Owner `a` targets the base profile and holds a source of each class but `unregistered`, `faulty` and
    * `notWalked`. Owners `d` and `e` target a profile of another descriptor, `e` with its indexing off; `f` targets a
    * registered profile of a policy that is not executable; `g` a profile that no row registers; each has one
    * session published under the base profile. `b`, `c` and `h` target the base profile and have no source.
    *
    * With `returning`, the profile of `next` is registered without a start (ContractStore.register), and beside the
    * above: `h` targets it after a rebuild under it, with two sessions published under the base profile, the job of
    * the one's head under it Queued and of the other's Failed; `d` has a second session, published under it; and `a`
    * has three sources published under it, one at its head, one below its head with a Failed job of the base profile
    * at the head, and one below its head whose head has no job of the base profile. `ended` is given what ends each
    * process that the fixture runs beside the store. */
  def archive(first: PostgresStore,next: Config,returning: Boolean,ended: (() => Unit) => Unit): Archive = {
    val s=first.under(wide(first.config))
    val other=annotated(s.config,"another-annotation-model")
    val (window,x)=inputs(Fixtures.snapshot().messages,"goal").head
    val good=decisionOf(window,"goal")
    val otherSource=inputs(Fixtures.snapshot().messages.map(m => m.copy(text=m.text.dropRight(1)+"f")),"goal").head._2
    assert(x!=otherSource)
    def content(label: String): Option[String] = Some(IndexCheckpoints.hash(Json.fromString(label)))
    def decided(of: PostgresStore,taken: Claim): Unit = { of.archive.checkpoint(taken,annotation(taken,0,x),good); of.storePublication(taken,Nil) }
    /** A session of the fixture's one message whose published run holds what `held` writes under its claim. */
    def scene(held: Claim => Unit): UUID = { val session=new Session; val q=session.next(s); held(q); s.storePublication(q,Nil); session.id }
    val sources=List.newBuilder[Source]
    def source(name: String,session: UUID,outcome: Outcome,after: After): Unit = sources+=Source(name,session,outcome,after)

    // The process of another annotation identity, whose start retargets nobody, and the owner's rebuild under it: the
    // one session that the owner has then is published under that identity at its head, where its job of the base
    // profile is Complete. A second session is ingested while the owner targets that identity: its head has a job of
    // that identity alone, which fails there. Then the owner switches back, without backfill.
    val identity=s.under(other)
    val rebuilt=new Session; decided(s,rebuilt.next(s))
    identity.rebuild("a")
    val again=claim(identity,"a",lease); assertEquals((again.sessionId,again.profile),(rebuilt.id,other.profile)); identity.storePublication(again,Nil)
    val foreign=new Session; identity.archive.fail(foreign.next(identity),failure,IndexingStage.Annotation)
    s.retarget("a",s.config.profile)
    source("noJob, a Complete job whose head is published under another annotation identity",rebuilt.id,Outcome.NoJob(false,true),After.Nothing)
    source("noJob, a head without a job of the earlier target",foreign.id,Outcome.NoJob(false,false),After.Nothing)

    // What a worker of the base profile published, while no other job of that profile can be claimed: two lineages
    // of three versions and four windows, one of which then loses its place in its chain, and a session of two
    // windows that is appended to at the end of the fixture.
    val (whole,gapped)=(lineage(s),lineage(s))
    assertEquals(s.db.transaction(c => Sql.exec(c,"UPDATE ch_generations g SET lineage_version=5 FROM ch_sources s WHERE s.published=g.id AND s.id=?",gapped.session)),1)
    source("verified, a lineage of three versions with a reference",whole.session,Outcome.Verified,After.Completed)
    source("unmatched, a chain with a gap",gapped.session,Outcome.Unmatched(Reason.Chain,false,Continued.Without),After.Unmatched(4,"governingVersion=none stored=none verified=none contentKey=false"))
    def ahead(until: Int): List[Message] = (0 until until).map(i => message(s"ahead$i",i,s"ahead message $i about topic ${i%7}")).toList
    val appended=s.archive.ingest("a",request(ahead(128)))
    assert(ModelFixtures.worker(s.archive,new WindowReuseFixtures.Annotator("goal"),new WindowReuseFixtures.Vectors,s.config,new WorkerLog().logger).once.unsafeRunSync())
    assertEquals(s.job(appended.jobId).state,JobState.Complete)
    source("verified, a head ahead of its publication",appended.sessionId,Outcome.Verified,After.Completed)

    // One window each, published by the ports: the published run holds a decision for the window's input, a decision
    // for another input with a content hash and without one, nothing, and a reference recorded for another input.
    source("verified, one window",scene(q => s.archive.checkpoint(q,annotation(q,0,x),good)),Outcome.Verified,After.Completed)
    source("unmatched, an own decision for another input, with a content hash",scene(q => s.archive.checkpoint(q,annotation(q,0,otherSource),good)),Outcome.Unmatched(Reason.Own,true,Continued.Without),
      After.Unmatched(1,"governingVersion=0 stored=own verified=none contentKey=true"))
    source("unmatched, an own decision for another input, without a content hash",scene(q => s.archive.checkpoint(q,plain(q,0,otherSource),good)),Outcome.Unmatched(Reason.Own,false,Continued.Without),
      After.Unmatched(1,"governingVersion=0 stored=own verified=none contentKey=false"))
    source("unmatched, nothing at the window",scene(_ => ()),Outcome.Unmatched(Reason.Absent,false,Continued.Without),After.Unmatched(1,"governingVersion=0 stored=none verified=none contentKey=false"))
    val referring=new Session
    val named=referring.next(s); s.archive.checkpoint(named,plain(named,0,x).copy(contentHash=content("named")),good); s.storePublication(named,Nil)
    val holder=referring.next(s)
    assertEquals(s.archive.windowWork(holder,plain(holder,0,otherSource).copy(contentHash=content("named"))),Some(WindowWork.Reused(good)))
    s.storePublication(holder,Nil)
    source("unmatched, a reference recorded for another input",referring.id,Outcome.Unmatched(Reason.Reference,true,Continued.Without),After.Unmatched(1,"governingVersion=0 stored=reference verified=none contentKey=true"))

    // Failures at the head: of a session that was never published, and of one that is published below its head.
    val never=new Session; s.archive.fail(never.next(s),failure,IndexingStage.Annotation)
    source("carriedFailed, never published",never.id,Outcome.CarriedFailed(false),After.Carried)
    val above=new Session; decided(s,above.next(s)); s.archive.fail(above.next(s),failure,IndexingStage.Annotation)
    source("carriedFailed, published under the earlier space below its head",above.id,Outcome.CarriedFailed(true),After.Carried)

    // The owners that are not selected, each with a session published under the base profile.
    List("d","e","f","g").foreach(owner => publishedBy(s,owner,one(s"of-$owner")))
    s.retarget("d",other.profile); s.retarget("e",other.profile); s.chooseIndexing("e",false)
    val retired="a-profile-of-a-policy-that-is-not-executable"
    s.db.transaction(c => Sql.exec(c,"INSERT INTO ch_index_profiles(profile,embedding_space,policy,descriptor) VALUES(?,?,'LegacyV4','[]'::jsonb)",retired,EmbeddingSpaceDescriptor.from(s.config.embedding).id))
    s.retarget("f",retired); s.retarget("g","a-profile-that-no-row-registers")

    val pendingOfDestination=if(!returning) None else {
      s.register(next)
      val there=unstarted(s,next,ended)
      // An owner at the destination: two sessions published under the base profile, then the owner's rebuild under
      // the destination, which moves the target and queues a job for each head; one of the two then fails.
      val ofH=List("h-0","h-1").map(id => publishedBy(s,"h",one(id))->id).toMap
      there.rebuild("h")
      assertEquals(EmbeddingSpaceCases.target(there,"h")._1,next.profile)
      val failed=claim(there,"h",lease); there.archive.fail(failed,failure,IndexingStage.Annotation)
      assertEquals(ofH.keys.map(session => there.job(EmbeddingSpaceCases.headJob(there,session,next.profile).get).state).toSet,Set(JobState.Failed,JobState.Queued))
      // A session of the first owner of another descriptor, published under the destination's profile.
      s.retarget("d",next.profile); publishedBy(there,"d",one("of-d-there")); s.retarget("d",other.profile)
      // What a return finds of owner a: three sessions published under the destination's profile. One stays at its
      // head. One's head then moves under the base profile, and that job fails. One's head moves while the owner
      // targets the other annotation identity, so that it has no job of the base profile.
      s.retarget("a",next.profile)
      val (atHead,failedAbove,noneAbove)=(new Session,new Session,new Session)
      List(atHead,failedAbove,noneAbove).foreach(session => decided(there,session.next(there)))
      s.retarget("a",s.config.profile)
      s.archive.fail(failedAbove.next(s),failure,IndexingStage.Annotation)
      s.retarget("a",other.profile); noneAbove.next(identity); s.retarget("a",s.config.profile)
      source("noJob, published under the destination's profile at its head",atHead.id,Outcome.NoJob(true,false),After.Nothing)
      source("carriedFailed, published under the destination's profile below its head",failedAbove.id,Outcome.CarriedFailed(false),After.Carried)
      source("noJob, published under the destination's profile below its head, the head without a job of the earlier target",noneAbove.id,Outcome.NoJob(false,false),After.Nothing)
      // The rebuild's job that is still queued asks the annotation model: a rebuild's run takes no decision.
      ofH.collectFirst { case (session,id) if session!=failed.sessionId => id }
    }

    // What stays queued under the base profile, last: no job of that profile is claimed after this. A session that
    // was never published; a head whose first window has a message beyond its publication; and the append to the
    // session of two windows, whose third window is beyond its publication.
    def grown(until: Int): List[Message] = (0 until until).map(i => message(s"grown$i",i,s"grown message $i")).toList
    val growing=publishedBy(s,"a",grown(10))
    s.archive.ingest("a",request(grown(20),Some(s.headSnapshot("a",growing).source),1))
    source("nothingExpected, the first window has a message beyond the publication",growing,Outcome.NothingExpected,After.Completed)
    val pending=s.archive.ingest("a",request(one("pending")))
    source("nothingExpected, never published",pending.sessionId,Outcome.NothingExpected,After.Completed)
    s.archive.ingest("a",request(ahead(138),Some(s.headSnapshot("a",appended.sessionId).source),1))
    val unselected=if(returning) "atDestinationOwners=1 atDestinationPublished=2 otherIdentityOwners=2 otherIdentityPublished=1 unknownOwners=2 unknownPublished=2"
      else "atDestinationOwners=0 atDestinationPublished=0 otherIdentityOwners=2 otherIdentityPublished=1 unknownOwners=2 unknownPublished=2"
    new Archive(s,next,sources.result(),s"$prefix unselected $unselected",Set("pending","grown0","ahead128")++pendingOfDestination,returning)
  }
  /** The numbers of the line of owner `a` of [[archive]], as CC.N1 states them, by hand from the fixture. */
  def ofA(returning: Boolean): String =
    if(returning) stated("sessions"->17,"verified"->3,"nothingExpected"->2,"unmatched"->5,"unmatchedChain"->1,"unmatchedAbsent"->1,"unmatchedOwn"->2,"unmatchedOwnKeyed"->1,"unmatchedReference"->1,
      "carriedFailed"->3,"carriedFailedPublished"->1,"noJob"->4,"noJobEmbedded"->1,"noJobPublished"->1)
    else stated("sessions"->14,"verified"->3,"nothingExpected"->2,"unmatched"->5,"unmatchedChain"->1,"unmatchedAbsent"->1,"unmatchedOwn"->2,"unmatchedOwnKeyed"->1,"unmatchedReference"->1,
      "carriedFailed"->2,"carriedFailedPublished"->1,"noJob"->2,"noJobPublished"->1)
  /** What the count said of [[archive]] (`counted`, as `word` and under `identity`), and then the start under the
    * destination and the worker over every job: each source's class is what the start and its job do (CC.N1). */
  def held(made: Archive,counted: Counted,word: String,identity: String)(using munit.Location): Unit = {
    val (s,next)=(made.base,made.next)
    val selected=if(made.returning) List("a","b","c") else List("a","b","c","h")
    // The lines.
    assert(counted.complete)
    assertEquals(counted.first,s"$prefix: counted=$word profile=${if(word=="pending") next.profile else s.config.profile} identity=$identity candidates=0 owners=${selected.size} sessions=${made.sources.size}")
    assertEquals(counted.unselected,made.unselected)
    assertEquals(counted.owners,selected.map(owner => s"$prefix owner=$owner indexing=on ${if(owner=="a") ofA(made.returning) else stated()}"))
    assertEquals(counted.totals,List(s"$prefix total indexing=on owners=${selected.size} ${ofA(made.returning)}",s"$prefix total indexing=off owners=0 ${stated()}"))
    assert(counted.last.matches(s"$prefix complete: ${made.sources.size} of ${made.sources.size} sessions walked in \\d+ s"),counted.last)
    val notClassified=if(made.returning) List(s"$prefix not classified: of the atDestinationPublished sources, those that wait today (published under another embedding space, no job of their head under the destination's profile queued or running) are in none of unmatched, carriedFailedPublished, noJobPublished and otherIdentityPublished, and are counted `waiting` by the read of a reader's progress (U7.R23)") else Nil
    assertEquals(counted.lines,List(counted.first,counted.unselected)++notClassified++counted.owners++counted.totals:+counted.last,"the lines, and their order")
    counted.summed()
    // The classes, each against the fixture.
    assertEquals(counted.classes.keySet,made.sources.map(_.session).toSet,"the sessions that were classed are the listed ones")
    made.sources.foreach(source => assertEquals(counted.classes(source.session),source.outcome,source.name))
    assertEquals(started(s,next,made.sources,made.asked).record.owners,selected.size,"the owners counted are the owners retargeted")
  }
  /** What [[started]] made: the record of the retargeting, the process of the destination, and its worker's lane. */
  final case class Started(record: EmbeddingSpaceChange.Record,changed: PostgresStore,lane: Lane)
  /** The start under `next` on the database of `s`, whose process is of another embedding space, and then the worker
    * of that process over every job that it can claim: what they make of each of `sources`, which were classed
    * before the start (CC.N1). The annotation model is asked for the windows whose first messages
    * are `asked`, and for no other: no expected window reaches it. */
  def started(s: PostgresStore,next: Config,sources: List[Source],asked: Set[String])(using munit.Location): Started = {
    def under(session: UUID): Map[(Int,String),UUID] = jobs(s,session).filter(_._1._2==next.profile)
    val before=sources.map(source => source.session -> under(source.session).values.toList.sorted.map(job => job->kept(s,job))).toMap
    val published=sources.map(source => source.session -> s.archive.session(source.owner,source.session).view.generationId).toMap
    val changed=s.under(next)
    val record=changed.spaceChanges.lastOption.getOrElse(fail("the start retargeted nobody"))
    def classed(of: Outcome => Boolean): Int = sources.count(source => of(source.outcome))
    assertEquals(record.jobsQueued,classed(outcome => outcome==Outcome.Verified || outcome==Outcome.NothingExpected || outcome.isInstanceOf[Outcome.Unmatched]),"jobsQueued is the sum of verified, nothingExpected and unmatched")
    assertEquals(record.failuresCarried,classed(_.isInstanceOf[Outcome.CarriedFailed]),"failuresCarried is carriedFailed")
    val lane=new Lane(changed,"asked")
    assertEquals(lane.drained()._1.toSet,asked,"the annotation model is asked for no expected window")
    sources.foreach { source =>
      def head: UUID = EmbeddingSpaceCases.headJob(changed,source.session,next.profile).getOrElse(fail(s"${source.name}: no job of the head under the destination's profile"))
      source.after match {
        case After.Nothing => assertEquals(under(source.session).values.toList.sorted.map(job => job->kept(changed,job)),before(source.session),s"${source.name}: no job under the destination's profile is inserted or written")
        case After.Carried => assertEquals((changed.job(head).state,changed.job(head).error,changed.job(head).stage),(JobState.Failed,Some(failure),Some(IndexingStage.Annotation)),source.name)
        case After.Completed => assertEquals((changed.job(head).state,changed.job(head).error),(JobState.Complete,None),source.name)
        case After.Unmatched(windows,compared) =>
          failedUnmatched(changed,lane,head,0,windows,s"publishedGeneration=${published(source.session).getOrElse(fail(s"${source.name}: not published"))} $compared",source.name)
      }
    }
    assert(!changed.queue.rows.exists(row => row.job.profile==next.profile && row.job.state==JobState.Failed && changed.job(row.job.id).error.contains(unmatchedCode) && !sources.exists(source => source.session==row.job.source && source.after.isInstanceOf[After.Unmatched])),
      "no job but an unmatched source's fails annotation-decision-unmatched")
    Started(record,changed,lane)
  }
  /** A reference of `holder`'s run at the window `window`, as that run records one for `input`: its own input hash
    * for the input, and the coordinates and the output hash of the decision of `named`'s run at that window (the
    * fixture of U7's N20, EmbeddingSpaceJobTest, at any window). */
  def refer(db: Database,holder: Claim,window: Int,input: Json,named: Claim): Unit = db.transaction { c =>
    assertEquals(Sql.exec(c,"""INSERT INTO ch_index_checkpoint_refs(job_id,run_id,stage,window_ordinal,part,input_hash,source_job,source_run,source_stage,source_window,source_part,output_hash)
      SELECT ?,?,'Annotation',?,0,?,k.job_id,k.run_id,k.stage,k.window_ordinal,k.part,k.output_hash FROM ch_index_checkpoints k
      WHERE k.job_id=? AND k.run_id=? AND k.stage='Annotation' AND k.window_ordinal=? AND k.part=0""",holder.jobId,holder.runId,window,annotation(holder,window,input).inputHash,named.jobId,named.runId,window),1)
  }
  /** Three profile ids that no row registers, as a caller names candidates: 64 lower-case hexadecimal digits. */
  val (candidateA,candidateB,candidateC)=("a"*64,"b"*64,"c"*64)
  /** The key of a decision as a release of model identity v1 stored one: no content hash, and the input hash that
    * the claim's run computes for `input` at `window` with `profile` in the place of its job's profile. */
  def under(taken: Claim,window: Int,input: Json,profile: String): CheckpointKey =
    plain(taken,window,input).copy(inputHash=PublishedDecisions.inputHash(taken.runId,profile,taken.revisionBinding.id,taken.snapshot.digest,window,input))
  /** 128 short messages named by `word`: two windows. */
  def twoWindows(word: String): List[Message] = (0 until 128).map(i => message(s"$word$i",i,s"$word message $i about topic ${i%7}")).toList
  /** A session of owner `a` of two windows (`twoWindows(word)`), published at its head by the ports: `hold` writes,
    * under the claim of its job, what its published run holds for the windows, whose inputs it is given. */
  def held(s: PostgresStore,word: String)(hold: (Claim,Vector[(ProblemPassages.Window,Json)]) => Unit): UUID = {
    val values=twoWindows(word)
    val receipt=s.archive.ingest("a",request(values)); val taken=claim(s,"a",lease); assertEquals(taken.jobId,receipt.jobId)
    hold(taken,inputs(values,"goal")); s.storePublication(taken,Nil)
    receipt.sessionId
  }
  /** The command as a process runs it, in process (`Main.run`), for the file of `config` with its identity declared:
    * `chronicle-server count-embedding-change CONFIG.json CANDIDATE…`. The exit status, the lines of standard output
    * and the lines of standard error. */
  def commanded(config: Config,candidates: String*): (Int,List[String],List[String]) =
    IdentityCases.written(IdentityCases.json(config,IdentityCases.declared(config))) { path =>
      val (status,out,err)=IdentityCases.command(("count-embedding-change"::path::candidates.toList)*)
      (status,out.linesIterator.toList,err)
    }
  /** A session's class without what a continuation under candidates gave, which is no part of the class. */
  def classOf(outcome: Outcome): Outcome = outcome match {
    case Outcome.Unmatched(reason,keyed,_) => Outcome.Unmatched(reason,keyed,Continued.Without)
    case other => other
  }
  /** The pool's connections whose statements a case reads, and the count on a pool over them (CC.N17): the count's
    * answer, and what each of its units sent, in the order of the units. A unit begins with the statement that
    * checks its transaction; what the pool sent before the first (the read of the ledger) is no unit's. */
  val unitCheck="SELECT current_setting('transaction_read_only'),current_setting('transaction_isolation')"
  def recorded(config: Config,reading: PublishedDecisions.Reader => PublishedDecisions.Reader): (Counted,List[List[SentStatements.Sent]]) = {
    val recorder=new SentStatements
    scala.util.Using.resource(Database.withFactory(config,IndexProfileCatalog.current(config),recorder)) { db =>
      val counted=on(db,config,reading=reading)
      val units=recorder.taken().foldLeft(List.empty[List[SentStatements.Sent]]) {
        case (found,sent) if sent.sql==unitCheck => List(sent)::found
        case (unit::earlier,sent) => (sent::unit)::earlier
        case (Nil,_) => Nil
      }.map(_.reverse).reverse
      (counted,units)
    }
  }
  /** What a unit read of a publication's decisions, in the order of its statements: the chain of a generation
    * (`chain`), the values of a decision's job (`values`), the row of a decision (`decision`) and the row of a
    * reference (`reference`), each with its bound parameters. The four statements are PublishedDecisions'. */
  def decisionsRead(unit: List[SentStatements.Sent]): List[(String,List[String])] = unit.flatMap { sent =>
    List("chain"->"SELECT g.id,coalesce(g.lineage_version,0),l.parent,pl.last_window,","values"->"SELECT j.profile,r.binding_id,coalesce(r.envelope->>'digest',r.snapshot->>'digest') FROM ch_jobs j",
      "decision"->"SELECT input_hash,output_hash,value,content_hash IS NOT NULL AS keyed FROM ch_index_checkpoints WHERE job_id=? AND run_id=?","reference"->"SELECT r.input_hash,r.output_hash AS accepted,")
      .collectFirst { case (name,start) if sent.sql.startsWith(start) => name->sent.bound.map(_.value) }
  }
}

/** The count before a change of the embedding space, on PostgreSQL
  * (docs/drafts/20261206-0100-chronicle-embedding-change-count-spec.md, section 10; the cases are named as there). */
final class EmbeddingChangeCountTest extends munit.FunSuite {
  override val munitTimeout=4.minutes
  import ArchiveStateFixtures.claim
  import EmbeddingChangeCountCases.*
  import EmbeddingSpaceCases.space
  import IndexCheckpoints.annotation
  import PublishedDecisionCases.{Session,decisionOf,inputs,lease}
  import WindowReuseFixtures.{message,request}
  private val processes=scala.collection.mutable.ListBuffer.empty[() => Unit]
  private def database(run: PostgresStore => Unit): Unit = PostgresAdapter.database(Fixtures.config()) { s =>
    try run(s) finally { val open=processes.toList; processes.clear(); open.foreach(end => end()) }
  }
  private def ended(end: () => Unit): Unit = { processes+=end; () }

  test("CC.N1, an unknown destination: with the configuration unchanged the count is of a change to a space that no row names (counted=new-space), and what it said of each source is what a start under another space and the jobs then do") { database { first =>
    val made=archive(first,space(wide(first.config),"space-2"),false,ended)
    held(made,counted(made.base,made.base.config),"new-space","kept")
  }}

  test("CC.N1, a known registered destination: owners left on another space by a registration without a start are counted for that profile (counted=pending), with what a return finds published under it; an owner at the destination is in the line `unselected` alone, and the line `not classified` follows it") { database { first =>
    val made=archive(first,space(wide(first.config),"space-2"),true,ended)
    held(made,counted(made.base,made.next),"pending","adopted")
  }}

  test("CC.N1, a known destination that no row registers: the next space's configuration, counted before its start, selects by its four values (counted=pending)") { database { first =>
    val made=archive(first,space(wide(first.config),"space-2"),false,ended)
    held(made,counted(made.base,made.next),"pending","adopted")
  }}

  test("CC.N3: only a verified published decision is taken: a session whose window has a decision for its input in the run of a replaced generation (U7's N4), behind a reference of the published run that names a decision of another input (N20), under a content hash in a superseded job's run (N27), or in the run that the job would continue (the last part of N29) is unmatched under the reason of what the published run holds, and none is verified; the same classes with the reader that asks at each window; and each job then fails with that reason in its line") { database { s =>
    import ProblemPassages.{Decision,Part,Point}
    val (window,x)=inputs(Fixtures.snapshot().messages,"goal").head
    val good=decisionOf(window,"goal")
    val otherSource=inputs(Fixtures.snapshot().messages.map(m => m.copy(text=m.text.dropRight(1)+"f")),"goal").head._2
    /** A session whose published run holds nothing, after an earlier revision whose job decided the window's input
      * and then was published and replaced (`replaced`), or superseded. */
    def later(replaced: Boolean): UUID = {
      val session=new Session; val a=session.next(s); s.archive.checkpoint(a,annotation(a,0,x),good); if(replaced) s.storePublication(a,Nil)
      s.storePublication(session.next(s),Nil); session.id
    }
    val (n4,n27)=(later(true),later(false))
    // N20: the published run's reference carries the input hash of the window's input, and names a genuine decision
    // of another input with the same fragment geometry.
    def texts(word: String): List[Message] = (0 until 3).map(position => message(s"s$position",position,s"$word $position about topic $position")).toList
    val ((geometry,ofOne),(_,ofAnother))=(inputs(texts("message"),"goal").head,inputs(texts("massage"),"goal").head)
    val receipt=s.archive.ingest("a",request(texts("massage")))
    val earlier=claim(s,"a",lease)
    s.archive.checkpoint(earlier,annotation(earlier,0,ofAnother),CheckpointJson.decision(Decision(Vector(Part(Point(0,0),Point(1,0),false,"the first message",List("first")),Part.context(Point(1,0),geometry.terminal)))))
    s.advance((lease+1).seconds)
    s.archive.ingest("a",request(texts("message"),Some(s.headSnapshot("a",receipt.sessionId).source),1))
    val q=claim(s,"a",lease); refer(s.db,q,0,ofOne,earlier); s.storePublication(q,Nil)
    // N29, last: the published decision is for another input, and the job that is unfinished at the change, whose
    // run the new job continues, holds a decision for the input.
    val kept=new Session
    val published=kept.next(s); s.archive.checkpoint(published,annotation(published,0,otherSource),good); s.storePublication(published,Nil)
    val unfinished=kept.next(s); s.archive.checkpoint(unfinished,annotation(unfinished,0,x),decisionOf(window,"continued"))
    val sources=List(
      Source("N4, a decision of the run of a generation that the published one replaced",n4,Outcome.Unmatched(Reason.Absent,false,Continued.Without),After.Unmatched(1,"governingVersion=0 stored=none verified=none contentKey=false")),
      Source("N27, a decision of a superseded job's run under a content hash",n27,Outcome.Unmatched(Reason.Absent,false,Continued.Without),After.Unmatched(1,"governingVersion=0 stored=none verified=none contentKey=false")),
      Source("N20, a reference with the input's hash to a decision of another input",receipt.sessionId,Outcome.Unmatched(Reason.Reference,true,Continued.Without),After.Unmatched(1,"governingVersion=0 stored=reference verified=input contentKey=true")),
      Source("N29, the run that the job continues holds a decision for the input",kept.id,Outcome.Unmatched(Reason.Own,true,Continued.Without),After.Unmatched(1,"governingVersion=0 stored=own verified=none contentKey=true")))
    val made=counted(s,s.config)
    sources.foreach(source => assertEquals(made.classes(source.session),source.outcome,source.name))
    assertEquals(made.owner("a"),s"embedding change count owner=a indexing=on ${stated("sessions"->4,"unmatched"->4,"unmatchedAbsent"->2,"unmatchedOwn"->1,"unmatchedOwnKeyed"->1,"unmatchedReference"->1)}")
    made.summed()
    assertEquals(counted(s,s.config,reading=identity).classes,made.classes,"the reader that asks at each window gives the same classes")
    started(s,space(s.config,"space-2"),sources,Set.empty)
  }}

  test("CC.N5: a source that is purged, one whose head moves and one whose owner switches to another annotation identity, each between the list and its own unit, is classed as its unit finds it: noJob, the new head's class, noJob; a source that is ingested after the list is in no line") { database { s =>
    val (window,x)=inputs(Fixtures.snapshot().messages,"goal").head
    val purged=publishedBy(s,"a",one("purged"))
    val moving=new Session; val q=moving.next(s); s.archive.checkpoint(q,annotation(q,0,x),decisionOf(window,"goal")); s.storePublication(q,Nil)
    val switching=publishedBy(s,"b",one("switching"))
    val other=EmbeddingSpaceCases.annotated(s.config,"another-annotation-model"); s.register(other)
    val arrived=new java.util.concurrent.atomic.AtomicReference[UUID]()
    val made=counted(s,s.config,{
      case Moment.Listed => arrived.set(s.archive.ingest("c",request(one("arrived"))).sessionId)
      case Moment.Before(session) if session==purged => s.purge(purged)
      case Moment.Before(session) if session==moving.id => s.archive.fail(moving.next(s),failure,IndexingStage.Annotation)
      case Moment.Before(session) if session==switching => s.retarget("b",other.profile)
      case _ => ()
    })
    assert(arrived.get!=null)
    assertEquals(made.classes,Map(purged->Outcome.NoJob(false,false),moving.id->Outcome.CarriedFailed(true),switching->Outcome.NoJob(false,true)),"each as its own unit finds it; the source that arrived after the list is not classed")
    assertEquals(made.lines.init,List(
      s"embedding change count: counted=new-space profile=${s.config.profile} identity=kept candidates=0 owners=3 sessions=3",
      "embedding change count unselected atDestinationOwners=0 atDestinationPublished=0 otherIdentityOwners=0 otherIdentityPublished=0 unknownOwners=0 unknownPublished=0",
      s"embedding change count owner=a indexing=on ${stated("sessions"->2,"carriedFailed"->1,"carriedFailedPublished"->1,"noJob"->1)}",
      s"embedding change count owner=b indexing=on ${stated("sessions"->1,"noJob"->1,"noJobPublished"->1)}",
      s"embedding change count owner=c indexing=on ${stated()}",
      s"embedding change count total indexing=on owners=3 ${stated("sessions"->3,"carriedFailed"->1,"carriedFailedPublished"->1,"noJob"->2,"noJobPublished"->1)}",
      s"embedding change count total indexing=off owners=0 ${stated()}"))
    assert(made.last.matches("embedding change count complete: 3 of 3 sessions walked in \\d+ s"),made.last)
  }}

  test("CC.N6: one snapshot for a session, and a read's settings and lock for the read alone: a purge that commits between two reads of the session's unit leaves its class as the unit's snapshot has it; after each read the unit's enable_sort and enable_incremental_sort are what they were before it; an exclusive lock on ch_jobs is refused from another connection during a unit and granted between two; one on the relation of the session's messages is granted once a read has ended, and is given back before the next read") { database { s =>
    def texts(word: String): List[Message] = (0 until 128).map(i => message(s"$word$i",i,s"$word message $i about topic ${i%7}")).toList
    val worker=ModelFixtures.worker(s.archive,new WindowReuseFixtures.Annotator("goal"),new WindowReuseFixtures.Vectors,s.config,new WorkerLog().logger)
    // A head without an epoch, whose messages are rows of its own that a purge deletes, and a head on an epoch,
    // whose reads set the planner. Two windows each, so two reads at least.
    val legacy=new PostgresArchive(s.db,s.config,RevisionLayoutPolicy.Legacy).ingest("a",request(texts("legacy"))); assert(worker.once.unsafeRunSync())
    val epoch=s.archive.ingest("a",request(texts("epoch"))); assert(worker.once.unsafeRunSync())
    val relation=s.db.transaction(c => List(legacy,epoch).map(receipt => receipt.sessionId -> (RevisionContent.resolve(c,receipt.sessionId,receipt.revision) match {
      case Some(_: RevisionContent.Legacy) => "ch_messages"
      case Some(_: RevisionContent.Epoch) => "ch_epoch_messages"
      case None => fail("a revision without content")
    })).toMap)
    assertEquals(relation,Map(legacy.sessionId->"ch_messages",epoch.sessionId->"ch_epoch_messages"))
    /** Whether another connection is given an exclusive lock on `table` at once; it gives the lock back. */
    def exclusive(table: String): Boolean =
      try { s.db.transaction { c => Sql.exec(c,s"LOCK TABLE $table IN ACCESS EXCLUSIVE MODE NOWAIT"); () }; true }
      catch { case refused: StorageFailure if refused.failureClass==StorageFailureClass.LockTimeout => false }
    def planner(c: java.sql.Connection): (String,String) = (Sql.one(c,"SHOW enable_sort")(_.getString(1)).get,Sql.one(c,"SHOW enable_incremental_sort")(_.getString(1)).get)
    val before=new java.util.concurrent.ConcurrentHashMap[UUID,(String,String)]()
    val reads=new java.util.concurrent.ConcurrentLinkedQueue[(UUID,(String,String),Boolean,Boolean)]()
    val between=new java.util.concurrent.ConcurrentLinkedQueue[Boolean]()
    val made=counted(s,s.config,{
      case Moment.Begun(session,c) => before.put(session,planner(c)); ()
      case Moment.Read(session,c) =>
        // The purge, between the first read of the session's unit and its second.
        if(session==legacy.sessionId && !reads.asScala.exists(_._1==session)) s.purge(session)
        reads.add((session,planner(c),exclusive("ch_jobs"),exclusive(relation(session)))); ()
      case Moment.Classed(_,_) => between.add(exclusive("ch_jobs")); ()
      case _ => ()
    })
    assertEquals(before.asScala.toMap,Map(legacy.sessionId->("on","on"),epoch.sessionId->("on","on")))
    val read=reads.asScala.toList
    List(legacy,epoch).foreach(receipt => assert(read.count(_._1==receipt.sessionId)>=2,s"two reads at least of ${relation(receipt.sessionId)}: $read"))
    read.foreach { (session,planned,jobs,messages) =>
      assertEquals(planned,("on","on"),s"the planner's settings after a read of ${relation(session)}")
      assert(!jobs,s"ch_jobs was locked exclusively beside a unit that read it (${relation(session)})")
      assert(messages,s"${relation(session)} was not locked exclusively once a read had ended")
    }
    assertEquals(between.asScala.toList,List(true,true),"ch_jobs is locked exclusively between two units")
    assertEquals(made.classes,Map(legacy.sessionId->Outcome.Verified,epoch.sessionId->Outcome.Verified),"the purged session is classed as its unit's snapshot has it")
    assert(s.db.transaction(c => Sql.one(c,"SELECT tombstone FROM ch_sources WHERE id=?",legacy.sessionId)(_.getBoolean(1))).contains(true),"the purge committed")
  }}

  /** Two sources of owner `a`, published at their heads by generations of `profile`, which no row registers: the
    * head's job of the first is Failed, of the second Queued (the owner's retry of each, and the failure of one). */
  private def unregistered(s: PostgresStore,profile: String): (UUID,UUID) = {
    val (window,x)=inputs(Fixtures.snapshot().messages,"goal").head
    def scene(): (UUID,UUID) = { val session=new Session; val q=session.next(s); s.archive.checkpoint(q,annotation(q,0,x),decisionOf(window,"goal")); s.storePublication(q,Nil); (session.id,q.jobId) }
    val (failedSource,failedJob)=scene()
    s.retry(failedJob); val again=claim(s,"a",lease); assertEquals(again.jobId,failedJob); s.archive.fail(again,failure,IndexingStage.Annotation)
    val (queuedSource,queuedJob)=scene()
    s.retry(queuedJob)
    assertEquals((s.job(failedJob).state,s.job(queuedJob).state),(JobState.Failed,JobState.Queued))
    assertEquals(s.db.transaction(c => Sql.exec(c,"UPDATE ch_generations SET profile=? WHERE session_id IN(?,?)",profile,failedSource,queuedSource)),2)
    val made=counted(s,s.config)
    assertEquals(made.classes,Map(failedSource->Outcome.Unregistered,queuedSource->Outcome.Unregistered),"with an unknown destination what a start does depends on which profile the destination is")
    assertEquals(made.owner("a"),s"embedding change count owner=a indexing=on ${stated("sessions"->2,"unregistered"->2)}")
    made.summed()
    (failedSource,queuedSource)
  }

  test("CC.N7, where the unregistered profile is the destination: two sources published at their heads under a profile that no row registers, the head's job Failed and Queued, are unregistered with an unknown destination; counted for that profile both are noJob and noJobEmbedded and neither is noJobPublished, and the start under it makes no job for either") { database { s =>
    val next=space(s.config,"space-2")
    val (failedSource,queuedSource)=unregistered(s,next.profile)
    val made=counted(s,next)
    assertEquals(made.classes,Map(failedSource->Outcome.NoJob(true,false),queuedSource->Outcome.NoJob(true,false)))
    assertEquals(made.owner("a"),s"embedding change count owner=a indexing=on ${stated("sessions"->2,"noJob"->2,"noJobEmbedded"->2)}")
    made.summed()
    val record=started(s,next,List(Source("the head's job Failed",failedSource,made.classes(failedSource),After.Nothing),Source("the head's job Queued",queuedSource,made.classes(queuedSource),After.Nothing)),Set.empty).record
    assertEquals((record.owners,record.jobsQueued,record.failuresCarried),(3,0,0))
  }}

  test("CC.N7, where another profile is the destination: of the two sources published under a profile that no row registers, the one whose head's job is Failed is carriedFailed and not carriedFailedPublished, and the start carries its failure; the other is nothingExpected, and the start queues its job, which runs without an expected window") { database { s =>
    val (failedSource,queuedSource)=unregistered(s,space(s.config,"space-2").profile)
    val next=space(s.config,"space-3")
    val made=counted(s,next)
    assertEquals(made.classes,Map(failedSource->Outcome.CarriedFailed(false),queuedSource->Outcome.NothingExpected))
    assertEquals(made.owner("a"),s"embedding change count owner=a indexing=on ${stated("sessions"->2,"nothingExpected"->1,"carriedFailed"->1)}")
    made.summed()
    // The queued job has no expected window: the worker says of its one window that it is not of published content,
    // and the read takes, as it would without the change, the session's own earlier decision under its content hash.
    val after=started(s,next,List(Source("the head's job Failed",failedSource,made.classes(failedSource),After.Carried),Source("the head's job Queued",queuedSource,made.classes(queuedSource),After.Completed)),Set.empty)
    assertEquals((after.record.owners,after.record.jobsQueued,after.record.failuresCarried),(3,1,1))
    assertEquals(after.lane.published(EmbeddingSpaceJobCases.job(after.changed,queuedSource)),List(0->false),"the job's one window is not expected")
  }}

  test("CC.N8: an owner whose user is disabled and one whose user is enabled with indexing off each have a line with indexing=off and their classes, and their sessions are in the second total alone; after the start no claim takes their jobs") { database { s =>
    val of=List("a","b","c").map(owner => owner->publishedBy(s,owner,one(s"of-$owner"))).toMap
    s.disable("b"); s.chooseIndexing("c",false)
    val made=counted(s,s.config)
    assertEquals(made.classes,of.values.map(_->Outcome.Verified).toMap)
    assertEquals(made.owners,List("a"->"on","b"->"off","c"->"off").map((owner,indexing) => s"embedding change count owner=$owner indexing=$indexing ${stated("sessions"->1,"verified"->1)}"))
    assertEquals(made.totals,List(s"embedding change count total indexing=on owners=1 ${stated("sessions"->1,"verified"->1)}",s"embedding change count total indexing=off owners=2 ${stated("sessions"->2,"verified"->2)}"))
    made.summed()
    // The start declares the users as they are: it projects the declared users before it retargets.
    val next=space(s.config,"space-2")
    val changed=s.under(next.copy(users=next.users.map(user => if(user.id=="b") user.copy(enabled=false) else user)))
    assertEquals(changed.spaceChanges.map(record => (record.owners,record.jobsQueued)),List((3,3)),"every owner is retargeted, and each session gets its job")
    List("b","c").foreach(owner => assertEquals(changed.archive.claim(Set(next.profile),ClaimScope.Owner(owner),lease),None,s"no claim takes a job of $owner"))
    val lane=new EmbeddingSpaceJobCases.Lane(changed,"asked")
    assertEquals(lane.drained()._1,Nil)
    assertEquals(of.map((owner,session) => owner->changed.job(EmbeddingSpaceJobCases.job(changed,session)).state),Map("a"->JobState.Complete,"b"->JobState.Queued,"c"->JobState.Queued))
  }}

  test("an owner's id in a line (the specification's amendment E8): an id that holds a line feed, a space, a double quote, a backslash, a control character, a character outside ASCII or one outside the Basic Multilingual Plane is written as a JSON string of printable ASCII, so that every line is one line and each id is read back from its line exactly; an id of printable ASCII without those three is written as it is") { database { first =>
    // Each with the form that its line must have.
    val odd=List("team\nops"->"\"team\\u000aops\"","two words"->"\"two words\"","say \"so\""->"\"say \\\"so\\\"\"","back\\slash"->"\"back\\\\slash\"","del\u007f"->"\"del\\u007f\"",
      "zo\u00eb"->"\"zo\\u00eb\"","\ud83d\ude00smile"->"\"\\ud83d\\ude00smile\"","p=q:r/s~{t}"->"p=q:r/s~{t}")
    val declared=first.config.copy(users=first.config.users++odd.zipWithIndex.map { case ((id,_),at) => first.config.users.head.copy(id=id,login=s"odd-$at") })
    val s=first.under(declared)
    val session=publishedBy(s,"team\nops",one("of the owner whose id holds a line feed"))
    val made=counted(s,declared)
    assertEquals(made.classes,Map(session->Outcome.Verified))
    // What standard output holds is the lines, each followed by a line feed: no id writes a second line, or a character that is not printable ASCII.
    assertEquals(made.lines.mkString("\n").split('\n').toList,made.lines,"every line is one line")
    made.lines.foreach(line => assert(line.forall(char => char>=' ' && char<='~'),s"a character outside printable ASCII: $line"))
    assertEquals(made.owners.map(ownerOf).toSet,(List("a","b","c")++odd.map(_._1)).toSet,"each id is read back from its line")
    odd.foreach { (id,written) =>
      val numbers=if(id=="team\nops") stated("sessions"->1,"verified"->1) else stated()
      assertEquals(made.owners.filter(ownerOf(_)==id),List(s"embedding change count owner=$written indexing=on $numbers"),s"the line of $written")
    }
    List("a","b","c").foreach(id => assertEquals(made.owner(id),s"embedding change count owner=$id indexing=on ${stated()}"))
    assertEquals(made.totals.head,s"embedding change count total indexing=on owners=${3+odd.size} ${stated("sessions"->1,"verified"->1)}")
    assert(made.complete)
  }}

  test("CC.N17: what a unit reads once, and what at each reference: for a head without an epoch with three windows of own decisions, the chain once, the values of its one job once, and the row of a decision at each window; for a chain of four members of which one governs no window, the chain once and the values of each of the three governing jobs once, at the first window that it governs, and never those of the fourth; for a session that a change embedded again, the chain once, at each window the row of a decision, which is none, and then the row of the reference, and the values of the named job once, after the first reference; the classes are those of the reader that asks at each window") { database { s =>
    import WindowReuseFixtures.{Annotator,Vectors}
    def texts(word: String,until: Int): List[Message] = (0 until until).map(i => message(s"$word$i",i,s"$word message $i about topic ${i%7}")).toList
    def worker(of: PostgresStore): Worker = ModelFixtures.worker(of.archive,new Annotator("goal"),new Vectors,of.config,new WorkerLog().logger)
    // (c) first: two windows published under the first space, then the change, and its job, which takes both
    // decisions by a reference to the decisions of the job of the earlier profile.
    val embeddedAgain=s.archive.ingest("a",request(texts("again",128))); assert(worker(s).once.unsafeRunSync())
    val changed=s.under(space(s.config,"space-2"))
    assertEquals(new EmbeddingSpaceJobCases.Lane(changed,"asked").drained()._1,Nil)
    val again=EmbeddingSpaceJobCases.job(changed,embeddedAgain.sessionId)
    assertEquals(changed.references(again).view.mapValues(_._1).toMap,Map((IndexingStage.Annotation,0,0)->embeddedAgain.jobId,(IndexingStage.Annotation,1,0)->embeddedAgain.jobId))
    // (a) a head without an epoch: three windows, decided by its job's run under the second space.
    val lane=worker(changed)
    val whole=new PostgresArchive(changed.db,changed.config,RevisionLayoutPolicy.Legacy).ingest("a",request(texts("whole",192))); assert(lane.once.unsafeRunSync())
    // (b) four versions on an epoch. Version 1 begins at window 1, versions 2 and 3 at window 2: version 2 governs none.
    val first=changed.archive.ingest("a",request(texts("chain",100))); assert(lane.once.unsafeRunSync())
    val versions=first.jobId::List(140,150,160).zipWithIndex.map { (until,index) =>
      val receipt=changed.archive.ingest("a",request(texts("chain",until),Some(changed.headSnapshot("a",first.sessionId).source),index+1)); assert(lane.once.unsafeRunSync()); receipt.jobId
    }
    def chain(session: UUID): List[PublishedDecisions.Version] = changed.db.transaction(c => PublishedDecisions.chained(c,PublishedDecisionCases.published(changed,session)))
    assertEquals(chain(first.sessionId).map(version => (version.version,version.first,version.job)),List((0,Some(0),Some(versions(0))),(1,Some(1),Some(versions(1))),(2,Some(2),Some(versions(2))),(3,Some(2),Some(versions(3)))))
    assertEquals(changed.db.transaction(c => List(whole,first).map(receipt => RevisionContent.resolve(c,receipt.sessionId,receipt.revision).map(_.getClass.getSimpleName))),List(Some("Legacy"),Some("Legacy")).take(1):+Some("Epoch"))
    val profile=changed.config.profile
    val (made,units)=recorded(changed.config,EmbeddingChangeCount.once)
    assertEquals(made.classes,Map(embeddedAgain.sessionId->Outcome.Verified,whole.sessionId->Outcome.Verified,first.sessionId->Outcome.Verified))
    def unit(session: UUID): List[(String,List[String])] = units.filter(_.exists(_.bound.exists(_.value==session.toString))) match {
      case List(one) => decisionsRead(one)
      case found => fail(s"one unit was to read $session: ${found.size}")
    }
    def run(session: UUID,version: Int): String = chain(session)(version).run.get.toString
    def generation(session: UUID): String = PublishedDecisionCases.published(changed,session).toString
    def decision(job: UUID,run: String,window: Int): (String,List[String]) = "decision"->List(job.toString,run,window.toString)
    def values(job: UUID,session: UUID): (String,List[String]) = "values"->List(profile,job.toString,session.toString)
    assertEquals(unit(whole.sessionId),List("chain"->List(generation(whole.sessionId)),
      decision(whole.jobId,run(whole.sessionId,0),0),values(whole.jobId,whole.sessionId),decision(whole.jobId,run(whole.sessionId,0),1),decision(whole.jobId,run(whole.sessionId,0),2)),"(a) a head without an epoch")
    assertEquals(unit(first.sessionId),List("chain"->List(generation(first.sessionId)),
      decision(versions(0),run(first.sessionId,0),0),values(versions(0),first.sessionId),
      decision(versions(1),run(first.sessionId,1),1),values(versions(1),first.sessionId),
      decision(versions(3),run(first.sessionId,3),2),values(versions(3),first.sessionId)),"(b) a chain of four members, the third of which governs no window")
    val root=run(embeddedAgain.sessionId,0)
    def reference(window: Int): (String,List[String]) = "reference"->List(again.toString,root,window.toString)
    assertEquals(unit(embeddedAgain.sessionId),List("chain"->List(generation(embeddedAgain.sessionId)),
      decision(again,root,0),reference(0),values(embeddedAgain.jobId,embeddedAgain.sessionId),decision(again,root,1),reference(1)),"(c) a session that a change embedded again")
    assertEquals(counted(changed,changed.config,reading=identity).classes,made.classes,"the reader that asks at each window gives the same classes")
  }}

  test("CC.N4, a session's unit: a unit whose statement runs into the statement timeout is notWalkedTimeout, one whose statement waits out the lock timeout is notWalkedLock, and nothing is tried again; the other session is classed, the last line says incomplete, and the count answers that it is not complete") { database { s =>
    val of=List("timeout","lock","walked").map(name => name->publishedBy(s,"a",one(name))).toMap
    val held=new ConcurrentHashMap[UUID,Held]()
    val begun=new ConcurrentLinkedQueue[UUID]()
    val made=counted(s,s.config,{
      // The unit's limit is set on its own connection; its next statement reads ch_jobs, which another connection holds.
      case Moment.Begun(session,c) =>
        begun.add(session)
        if(session==of("timeout")) Sql.exec(c,"SET LOCAL statement_timeout='300ms'") else if(session==of("lock")) Sql.exec(c,"SET LOCAL lock_timeout='300ms'")
        if(session!=of("walked")) held.put(session,new Held(s,"ch_jobs"))
        ()
      case Moment.Classed(session,_) => Option(held.remove(session)).foreach(_.release())
      case _ => ()
    })
    assertEquals(made.classes,Map(of("timeout")->Outcome.NotWalked(EmbeddingChangeCount.Missed.Timeout),of("lock")->Outcome.NotWalked(EmbeddingChangeCount.Missed.Lock),of("walked")->Outcome.Verified))
    assertEquals(begun.asScala.toList.sorted,of.values.toList.sorted,"each unit ran once")
    assertEquals(made.owner("a"),s"embedding change count owner=a indexing=on ${stated("sessions"->3,"verified"->1,"notWalked"->2,"notWalkedTimeout"->1,"notWalkedLock"->1)}")
    made.summed()
    assert(made.last.matches("embedding change count incomplete: 1 of 3 sessions walked in \\d+ s"),made.last)
    assert(!made.complete,"a count with a session that was not walked is not complete")
    // Each is named with its reason, in the order of the sessions' ids, after the totals and before the last line (the specification's amendment E7).
    assertEquals(made.lines.drop(made.lines.indexOf(made.totals.last)+1).init,List(of("timeout")->"timeout",of("lock")->"lock").sortBy(_._1.toString).map((session,reason) => s"embedding change count notWalked session=$session owner=a reason=$reason"))
  }}

  test("CC.N4, a lost connection: a unit whose connection ends does not end as a session that was not walked: the count ends there with the one line of a failed command, no last line is written, and no later session is read") { database { s =>
    List.tabulate(3)(index => publishedBy(s,"a",one(s"lost-$index")))
    val before=new ConcurrentLinkedQueue[UUID]()
    running(s,s.config,{
      case Moment.Before(session) => before.add(session); ()
      case Moment.Begun(_,c) =>
        val backend=Sql.one(c,"SELECT pg_backend_pid()")(_.getInt(1)).get
        assert(s.db.transaction(other => Sql.one(other,"SELECT pg_terminate_backend(?)",backend)(_.getBoolean(1))).contains(true))
      case _ => ()
    }) { run =>
      val failed=intercept[Throwable](run.io.unsafeRunSync())
      assert(Main.failureLine(failed).startsWith("chronicle failure stage=count-embedding-change code=jdbc-"),Main.failureLine(failed))
      assertEquals(ponygirls.runtime.StartFailure.unstage(failed)._3 match { case storage: StorageFailure => Some(storage.failureClass); case _ => None },Some(StorageFailureClass.Unavailable))
      assertEquals(run.lines.map(_.split(' ').take(4).mkString(" ")),List("embedding change count: counted=new-space","embedding change count unselected"),"the lines of the list, and no line after them")
      assertEquals((before.size,run.classes.size),(1,0),"the first session's unit ended the count, and no later session was read")
    }
  }}

  test("CC.N4, the list's unit: a statement timeout in the list's unit ends the count with the one line of a failed command, and no line of the count is written") { database { s =>
    publishedBy(s,"a",one("listed"))
    val held=new java.util.concurrent.atomic.AtomicReference[Held]()
    try running(s,s.config,{
      case Moment.Listing(c) => Sql.exec(c,"SET LOCAL statement_timeout='300ms'"); held.set(new Held(s,"ch_owner_targets"))
      case _ => ()
    }) { run =>
      val failed=intercept[Throwable](run.io.unsafeRunSync())
      assertEquals(Main.failureLine(failed).split(' ').take(4).mkString(" "),"chronicle failure stage=count-embedding-change code=jdbc-57014")
      assertEquals((run.lines,run.classes),(Nil,Map.empty[UUID,Outcome]))
    } finally Option(held.get).foreach(_.release())
  }}

  test("CC.N4, a stop: a count that is stopped during a unit ends when that unit has ended, and has written no line after the stop: no owner's line, no total and no last line") { database { s =>
    List.tabulate(3)(index => publishedBy(s,"a",one(s"stopped-$index")))
    val (inUnit,proceed)=(new java.util.concurrent.CountDownLatch(1),new java.util.concurrent.CountDownLatch(1))
    val before=new ConcurrentLinkedQueue[UUID]()
    val held=new java.util.concurrent.atomic.AtomicBoolean(true)
    running(s,s.config,{
      case Moment.Before(session) => before.add(session); ()
      // The unit in hand: it goes on when the case lets it, which is after the stop was asked for.
      case Moment.Begun(_,_) => inUnit.countDown(); held.set(proceed.await(50,java.util.concurrent.TimeUnit.SECONDS))
      case _ => ()
    }) { run =>
      // The count as a process runs it, and what stops it: no answer of the runtime is waited for before the unit.
      val (ended,stop)=run.io.unsafeToFutureCancelable()
      assert(inUnit.await(60,java.util.concurrent.TimeUnit.SECONDS),"no unit began")
      val stopping=stop()
      Thread.sleep(500)
      assert(!stopping.isCompleted,"the stop took effect while a unit was in hand")
      proceed.countDown()
      scala.concurrent.Await.result(stopping,60.seconds)
      intercept[java.util.concurrent.CancellationException](scala.concurrent.Await.result(ended,60.seconds))
      assert(held.get,"the unit was let go on by the case, after the stop was asked for")
      assertEquals(run.lines.map(_.split(' ').take(4).mkString(" ")),List("embedding change count: counted=new-space","embedding change count unselected"),"the lines of the list, and no line after the stop")
      assertEquals((before.size,run.classes.size),(1,1),"the unit in hand ended, and no unit began after the stop")
    }
  }}

  test("CC.N4, a stop while the totals are written (the specification's amendment E6): the last line is a step of its own, so a count that is stopped while the line of its first total is being written ends when the lines of that step are written, and writes no last line, neither complete nor incomplete") { database { s =>
    publishedBy(s,"a",one("stopped at the totals"))
    val (writing,proceed)=(new java.util.concurrent.CountDownLatch(1),new java.util.concurrent.CountDownLatch(1))
    val held=new java.util.concurrent.atomic.AtomicBoolean(true)
    val printed=new ConcurrentLinkedQueue[String]()
    scala.util.Using.resource(new Database(s.config,IndexProfileCatalog.current(s.config))) { db =>
      val count=new EmbeddingChangeCount(db,s.config,EmbeddingResolution.declared(s.config,db.transaction(EmbeddingLedger.saved)),Nil,EmbeddingChangeCount.once).run(_ => (),line => {
        // The line of the first total: its writing goes on when the case lets it, which is after the stop was asked for.
        if(line.startsWith("embedding change count total indexing=on ")) { writing.countDown(); held.set(proceed.await(50,java.util.concurrent.TimeUnit.SECONDS)) }
        printed.add(line); ()
      })
      val (ended,stop)=count.unsafeToFutureCancelable()
      assert(writing.await(60,java.util.concurrent.TimeUnit.SECONDS),"no total was written")
      val stopping=stop()
      Thread.sleep(500)
      assert(!stopping.isCompleted,"the stop took effect while a line was being written")
      proceed.countDown()
      scala.concurrent.Await.result(stopping,60.seconds)
      assert(held.get,"the writing was let go on by the case, after the stop was asked for")
      val lines=printed.asScala.toList
      assert(!lines.exists(line => line.startsWith("embedding change count complete") || line.startsWith("embedding change count incomplete")),s"a last line after the stop: ${lines.last}")
      assertEquals(lines.map(_.split(' ').take(5).mkString(" ")),List("embedding change count: counted=new-space profile="+s.config.profile,"embedding change count unselected atDestinationOwners=0",
        "embedding change count owner=a indexing=on","embedding change count owner=b indexing=on","embedding change count owner=c indexing=on",
        "embedding change count total indexing=on","embedding change count total indexing=off"),"the lines of the step in hand, and no line after it")
      intercept[java.util.concurrent.CancellationException](scala.concurrent.Await.result(ended,60.seconds))
    }
  }}

  test("the faulty and the notWalked sessions are named (the specification's amendment E7): after the lines of the codes and before the last line, in the order of the owners' ids and then of the sessions' ids, first a line for each faulty session with its id, its owner and the failure's code, then a line for each session that was not walked with its reason; an owner's id is written there as in its own line") { database { first =>
    val odd="two words"
    val declared=first.config.copy(maxIndexingBudgetBytes=50000,users=first.config.users:+first.config.users.head.copy(id=odd,login="odd"))
    val s=first.under(declared)
    // For each of two owners: a session whose decision does not hash to its output hash, one with a message beyond the budget, one whose unit waits out a lock, and one that is walked.
    val made=List("a"->"a",odd->"\"two words\"").zipWithIndex.map { case ((owner,written),at) =>
      val corrupt=publishedBy(s,owner,one(s"corrupt-$at"))
      assertEquals(s.db.transaction(c => Sql.exec(c,"UPDATE ch_index_checkpoints k SET output_hash=repeat('0',64) FROM ch_jobs j WHERE j.id=k.job_id AND j.session_id=? AND k.stage='Annotation'",corrupt)),1)
      (written,List(corrupt->"internal",publishedBy(s,owner,List(message(s"beyond-$at",0,"x"*20000)))->IndexingBudget.exceededCode),publishedBy(s,owner,one(s"locked-$at")),publishedBy(s,owner,one(s"walked-$at")))
    }
    val locked=made.map(_._3).toSet
    val held=new ConcurrentHashMap[UUID,Held]()
    val counted=EmbeddingChangeCountCases.counted(s,declared,{
      // The unit's limit is set on its own connection; its next statement reads ch_jobs, which another connection holds.
      case Moment.Begun(session,c) if locked(session) => Sql.exec(c,"SET LOCAL lock_timeout='300ms'"); held.put(session,new Held(s,"ch_jobs")); ()
      case Moment.Classed(session,_) => Option(held.remove(session)).foreach(_.release())
      case _ => ()
    })
    val faulty=made.flatMap((written,sessions,_,_) => sessions.sortBy(_._1.toString).map((session,code) => s"embedding change count faulty session=$session owner=$written code=$code"))
    val notWalked=made.map((written,_,session,_) => s"embedding change count notWalked session=$session owner=$written reason=lock")
    assertEquals(counted.lines.drop(counted.lines.indexOf(counted.totals.last)+1),List("embedding change count faulty code=index-budget-exceeded sessions=2","embedding change count faulty code=internal sessions=2")++faulty++notWalked:+counted.last)
    assert(counted.last.matches("embedding change count incomplete: 6 of 8 sessions walked in \\d+ s") && !counted.complete,counted.last)
    assertEquals(counted.owners.map(ownerOf),List("a","b","c",odd),"the owners in the order of their ids, which is the order of the named sessions' owners")
    counted.lines.foreach(line => assert(line.forall(char => char>=' ' && char<='~'),line))
  }}

  test("CC.N10: a session whose taken decision does not hash to its output hash and one whose decision does not decode are faulty under internal, and a session with a message beyond the indexing budget is faulty under index-budget-exceeded; a line for each code, and the count completes; after a start the worker ends internal on each of the first two sessions' jobs, and the third's job fails index-budget-exceeded for good") { database { first =>
    // The process's budget of a message: 7 times a message's stored text is within it for every message but one.
    val s=first.under(first.config.copy(maxIndexingBudgetBytes=50000))
    val corrupt=publishedBy(s,"a",one("corrupt"))
    assertEquals(s.db.transaction(c => Sql.exec(c,"UPDATE ch_index_checkpoints k SET output_hash=repeat('0',64) FROM ch_jobs j WHERE j.id=k.job_id AND j.session_id=? AND k.stage='Annotation'",corrupt)),1)
    val undecodable={
      val values=one("undecodable")
      val receipt=s.archive.ingest("a",request(values)); val taken=claim(s,"a",lease)
      s.archive.checkpoint(taken,annotation(taken,0,inputs(values,"goal").head._2),PublishedDecisionCases.value("no decision")); s.storePublication(taken,Nil)
      receipt.sessionId
    }
    val beyond=publishedBy(s,"a",List(message("beyond",0,"x"*20000)))
    val fine=publishedBy(s,"a",one("fine"))
    val made=counted(s,s.config)
    assertEquals(made.classes,Map(corrupt->Outcome.Faulty("internal"),undecodable->Outcome.Faulty("internal"),beyond->Outcome.Faulty(IndexingBudget.exceededCode),fine->Outcome.Verified))
    // Each faulty session is named with the failure's code, in the order of the sessions' ids, after the lines of the codes (the specification's amendment E7).
    val named=List(corrupt->"internal",undecodable->"internal",beyond->IndexingBudget.exceededCode).sortBy(_._1.toString).map((session,code) => s"embedding change count faulty session=$session owner=a code=$code")
    assertEquals(made.lines.drop(2).init,List(
      s"embedding change count owner=a indexing=on ${stated("sessions"->4,"verified"->1,"faulty"->3)}",s"embedding change count owner=b indexing=on ${stated()}",s"embedding change count owner=c indexing=on ${stated()}",
      s"embedding change count total indexing=on owners=3 ${stated("sessions"->4,"verified"->1,"faulty"->3)}",s"embedding change count total indexing=off owners=0 ${stated()}",
      "embedding change count faulty code=index-budget-exceeded sessions=1","embedding change count faulty code=internal sessions=2")++named)
    // A failure's detail, which holds sizes and what the failure found, is in no line: of the three failures here, "corrupt checkpoint output",
    // "invalid accepted checkpoint payload" and "message 0 of ... stored bytes would take ... bytes to decode, above the budget of 50000".
    List("corrupt","invalid","payload","stored bytes","would take","budget of").foreach(part => assert(!made.lines.exists(_.contains(part)),s"'$part' of a failure's detail is in a line"))
    made.summed()
    assert(made.last.matches("embedding change count complete: 4 of 4 sessions walked in \\d+ s") && made.complete,made.last)
    // After a start: the worker over the four jobs, one at a time. It ends `internal` twice, and goes on otherwise.
    val changed=s.under(space(s.config,"space-2"))
    val lane=new EmbeddingSpaceJobCases.Lane(changed,"asked")
    val ends=List.fill(4)(try { lane.once(); "ended" } catch { case failed: DomainError => failed.code })
    assertEquals(ends.sorted,List("ended","ended","internal","internal"))
    def job(session: UUID): UUID = EmbeddingSpaceJobCases.job(changed,session)
    assertEquals((changed.job(job(beyond)).state,changed.job(job(beyond)).error),(JobState.Failed,Some(IndexingBudget.exceededCode)),"the job of the session beyond the budget fails for good")
    assertEquals(changed.job(job(fine)).state,JobState.Complete)
    List(corrupt,undecodable).foreach { session =>
      assertEquals(lane.published(job(session)),List(0->true),"the worker ended while it read the expected window of this session's job")
      assertEquals(changed.job(job(session)).state,JobState.Running,"the worker ended on this session's job")
    }
  }}

  test("CC.N9: a session whose published run stored its decisions under another profile id is unmatched with the reason own, with and without candidates; with that id as a candidate it is counted in unmatchedOwnCandidate, and the candidate's line has the session and its windows; a second candidate beside it has a line of its own, in the order of the arguments; a session one of whose windows is under a third id is not counted, nor one whose window is a reference to a decision of another session's job that matches under the candidate; a keyed decision that does not verify is in unmatchedOwnKeyed; and after the start each of these sessions' jobs fails annotation-decision-unmatched, since a job tries no candidate") { database { s =>
    def genuine(profile: Int => String)(taken: Claim,windows: Vector[(ProblemPassages.Window,Json)]): Unit =
      windows.zipWithIndex.foreach { case ((window,input),index) => s.archive.checkpoint(taken,under(taken,index,input,profile(index)),decisionOf(window,"goal")) }
    val recovered=held(s,"recovered")(genuine(_ => candidateA))
    val partly=held(s,"partly")(genuine(index => if(index==0) candidateA else candidateC))
    // Another session with the same text, of owner b. Its job holds at window 1 a decision whose stored hash is the
    // one computed for its own run with the candidate; the job then fails for good.
    val elsewhere=s.archive.ingest("b",request(twoWindows("foreign"))); val other=claim(s,"b",lease)
    val (second,ofSecond)=inputs(twoWindows("foreign"),"goal")(1)
    s.archive.checkpoint(other,under(other,1,ofSecond,candidateA),decisionOf(second,"goal"))
    s.archive.fail(other,failure,IndexingStage.Annotation)
    // The session whose published run holds window 0 as its own decision under the candidate, and window 1 by a
    // reference that it recorded for the input, to that decision of the other session's job.
    val foreign=held(s,"foreign") { (taken,windows) =>
      s.archive.checkpoint(taken,under(taken,0,windows(0)._2,candidateA),decisionOf(windows(0)._1,"goal"))
      refer(s.db,taken,1,windows(1)._2,other)
    }
    // One window, a decision for another input with a content hash.
    val (window,_)=inputs(Fixtures.snapshot().messages,"goal").head
    val otherSource=inputs(Fixtures.snapshot().messages.map(m => m.copy(text=m.text.dropRight(1)+"f")),"goal").head._2
    val keyed=new Session; val holder=keyed.next(s); s.archive.checkpoint(holder,annotation(holder,0,otherSource),decisionOf(window,"goal")); s.storePublication(holder,Nil)
    val own=Outcome.Unmatched(Reason.Own,false,Continued.Without)
    val classes=Map(recovered->own,partly->own,foreign->own,keyed.id->Outcome.Unmatched(Reason.Own,true,Continued.Without),elsewhere.sessionId->Outcome.CarriedFailed(false))
    /** One count with `candidates`: the classes are the fixture's whatever the candidates; what each continuation
      * gave, by session; the line of owner `a` with `whole` sessions in unmatchedOwnCandidate; and the candidates'
      * lines, each with its sessions and its windows. */
    def run(candidates: List[String],continued: Map[UUID,Continued],whole: Int,lines: List[(Int,Int)])(using munit.Location): Unit = {
      val made=counted(s,s.config,candidates=candidates)
      assertEquals(made.classes.view.mapValues(classOf).toMap,classes,s"the classes with $candidates")
      assertEquals(made.classes.collect { case (session,Outcome.Unmatched(_,_,gave)) => session->gave },continued,s"what the continuations gave with $candidates")
      assertEquals(made.first,s"embedding change count: counted=new-space profile=${s.config.profile} identity=kept candidates=${candidates.size} owners=3 sessions=5")
      assertEquals(made.owner("a"),s"embedding change count owner=a indexing=on ${stated("sessions"->4,"unmatched"->4,"unmatchedOwn"->4,"unmatchedOwnKeyed"->1,"unmatchedOwnCandidate"->whole)}")
      assertEquals(made.owner("b"),s"embedding change count owner=b indexing=on ${stated("sessions"->1,"carriedFailed"->1)}")
      assertEquals(made.lines.filter(_.startsWith("embedding change count candidate=")),lines.zipWithIndex.map { case ((sessions,windows),place) => s"embedding change count candidate=${place+1} sessions=$sessions windows=$windows" })
      assertEquals(made.lines.indexWhere(_.startsWith("embedding change count candidate=")),if(candidates.isEmpty) -1 else made.lines.indexOf(made.totals.last)+1,"the candidates' lines follow the totals")
      made.summed()
      assert(made.complete && !made.lines.exists(line => (candidates++classes.keys.map(_.toString)).exists(line.contains)),"a line holds no candidate's id and no session's")
    }
    val without=Map(recovered->Continued.Without,partly->Continued.Without,foreign->Continued.Without,keyed.id->Continued.Without)
    run(Nil,without,0,Nil)
    val short=Map(partly->Continued.Short,foreign->Continued.Short,keyed.id->Continued.Short)
    run(List(candidateA),short+(recovered->Continued.Whole(Map(1->2))),1,List((1,2)))
    run(List(candidateA,candidateB),short+(recovered->Continued.Whole(Map(1->2))),1,List((1,2),(0,0)))
    run(List(candidateB,candidateA),short+(recovered->Continued.Whole(Map(2->2))),1,List((0,0),(1,2)))
    run(List(candidateA,candidateC),short+(recovered->Continued.Whole(Map(1->2)))+(partly->Continued.Whole(Map(1->1,2->1))),2,List((2,3),(1,1)))
    // A job tries no candidate: each of the sessions' jobs fails at its first window, as the count classed it.
    val unmatched=After.Unmatched(2,"governingVersion=0 stored=own verified=none contentKey=false")
    started(s,space(s.config,"space-2"),List(
      Source("its decisions under another profile id",recovered,own,unmatched),Source("a window under a third id",partly,own,unmatched),
      Source("a window by a reference to a decision of another session's job",foreign,own,unmatched),
      Source("a keyed decision for another input",keyed.id,classes(keyed.id),After.Unmatched(1,"governingVersion=0 stored=own verified=none contentKey=true")),
      Source("the other session, whose job failed",elsewhere.sessionId,Outcome.CarriedFailed(false),After.Carried,"b")),Set.empty)
  }}

  test("CC.N16: the continuation under candidates changes no class: of two sessions that are unmatched with the reason own and whose decision at that window verifies under the candidate, the continuation of one ends by a statement timeout and that of the other at a later decision that does not decode; both stay unmatched and unmatchedOwn and are in unmatchedOwnCandidateUnfinished, the candidate's line has no session, no session is notWalked or faulty, and the count is complete; without the candidate the classes are the same") { database { s =>
    val timedOut=held(s,"timeout")((taken,windows) => windows.zipWithIndex.foreach { case ((window,input),index) => s.archive.checkpoint(taken,under(taken,index,input,candidateA),decisionOf(window,"goal")) })
    val undecodable=held(s,"undecodable") { (taken,windows) =>
      s.archive.checkpoint(taken,under(taken,0,windows(0)._2,candidateA),decisionOf(windows(0)._1,"goal"))
      s.archive.checkpoint(taken,under(taken,1,windows(1)._2,candidateA),PublishedDecisionCases.value("no decision"))
    }
    val continuing=new ConcurrentLinkedQueue[UUID]()
    val made=counted(s,s.config,{
      // A statement of the continuation that runs into the statement timeout, on the unit's connection.
      case Moment.Continuing(session,c) =>
        continuing.add(session)
        if(session==timedOut) { Sql.exec(c,"SET LOCAL statement_timeout='200ms'"); Sql.exec(c,"SELECT pg_sleep(5)"); () }
      case _ => ()
    },candidates=List(candidateA))
    assertEquals(continuing.asScala.toSet,Set(timedOut,undecodable),"both sessions were walked on under the candidate")
    assertEquals(made.classes,Map(timedOut->Outcome.Unmatched(Reason.Own,false,Continued.Unfinished),undecodable->Outcome.Unmatched(Reason.Own,false,Continued.Unfinished)))
    assertEquals(made.lines.drop(2).init,List(
      s"embedding change count owner=a indexing=on ${stated("sessions"->2,"unmatched"->2,"unmatchedOwn"->2,"unmatchedOwnCandidateUnfinished"->2)}",s"embedding change count owner=b indexing=on ${stated()}",s"embedding change count owner=c indexing=on ${stated()}",
      s"embedding change count total indexing=on owners=3 ${stated("sessions"->2,"unmatched"->2,"unmatchedOwn"->2,"unmatchedOwnCandidateUnfinished"->2)}",s"embedding change count total indexing=off owners=0 ${stated()}",
      "embedding change count candidate=1 sessions=0 windows=0"),"no session is notWalked or faulty, and no line of a code follows the candidate's")
    made.summed()
    assert(made.last.matches("embedding change count complete: 2 of 2 sessions walked in \\d+ s") && made.complete,made.last)
    val without=counted(s,s.config)
    assertEquals(without.classes,Map(timedOut->Outcome.Unmatched(Reason.Own,false,Continued.Without),undecodable->Outcome.Unmatched(Reason.Own,false,Continued.Without)))
    assertEquals(without.owner("a"),s"embedding change count owner=a indexing=on ${stated("sessions"->2,"unmatched"->2,"unmatchedOwn"->2)}")
  }}

  test("CC.N2: nothing is written, in the whole command: over the archive of CC.N1 and the configuration of the next space, whose manifest is not the saved one and whose profile no row registers, the rows of the decisions, the references, the jobs, the targets, the sources, the registry, the ledger of adoptions, the continued runs and the records of a retargeting are the same before the command and after it; the command ends as a count, with the last line complete, the status of success and no line of a failed command; each unit is read-only at repeatable read; and the output holds no id of a session and no id of a candidate") { database { first =>
    val made=archive(first,space(wide(first.config),"space-2"),false,ended)
    val db=made.base.db
    val tables=List("ch_index_checkpoints","ch_index_checkpoint_refs","ch_jobs","ch_owner_targets","ch_sources","ch_index_profiles","ch_embedding_spaces","ch_embedding_manifests","ch_run_continuations","ch_embedding_space_changes")
    /** Each table's rows by content: their number, and a digest of their texts in the order of the texts. */
    def stored(): Map[String,(Long,String)] = db.transaction(c => tables.map(table => table -> Sql.one(c,s"SELECT count(*),coalesce(md5(string_agg(t::text,E'\\n' ORDER BY t::text)),'') FROM $table t")(r => (r.getLong(1),r.getString(2))).get).toMap)
    val before=stored()
    assert(tables.take(8).forall(before(_)._1>0),s"the archive holds rows of every table that a count could write: $before")
    assertEquals(db.transaction(c => Sql.one(c,"SELECT count(*) FROM ch_index_profiles WHERE profile=?",made.next.profile)(_.getInt(1))),Some(0),"no row registers the resolved profile")
    val (status,out,err)=commanded(made.next,candidateA)
    assertEquals(stored(),before,"no row of the ten tables differs after the command")
    assertEquals((status,err),(0,Nil),"the status of success, and no line of a failed command")
    assertEquals(out.head,s"embedding change count: counted=pending profile=${made.next.profile} identity=adopted candidates=1 owners=4 sessions=${made.sources.size}")
    assert(out.last.matches(s"embedding change count complete: ${made.sources.size} of ${made.sources.size} sessions walked in \\d+ s"),out.last)
    assertEquals(out.filter(_.startsWith("embedding change count owner=a ")),List(s"embedding change count owner=a indexing=on ${ofA(false)}"))
    val sessions=db.transaction(c => Sql.rows(c,"SELECT id::text FROM ch_sources")(_.getString(1)))
    assert(sessions.size>=made.sources.size && !out.exists(line => (candidateA::sessions).exists(line.contains)),"no line holds a session's id or the candidate's")
    // Each unit of the same count, as the walk's observer finds it after its first statement.
    def transaction(c: java.sql.Connection): (String,String) = (Sql.one(c,"SHOW transaction_read_only")(_.getString(1)).get,Sql.one(c,"SHOW transaction_isolation")(_.getString(1)).get)
    val units=new ConcurrentLinkedQueue[(String,String)]()
    val again=counted(made.base,made.next,{
      case Moment.Listing(c) => units.add(transaction(c)); ()
      case Moment.Begun(_,c) => units.add(transaction(c)); ()
      case _ => ()
    },candidates=List(candidateA))
    assertEquals((units.size,units.asScala.toSet),(made.sources.size+1,Set(("on","repeatable read"))),"the list's unit and each session's are read-only at repeatable read")
    assertEquals(again.lines.init,out.init,"the command prints the lines of the count")
    assertEquals(stored(),before,"no row of the ten tables differs after the second count")
  }}

  test("CC.N11: on a database without the two tables of migration 040 and without its row of the ledger of migrations the command prints the lines that it prints with them, those of CC.N1's second run; without row 33 of that ledger it refuses migration-required with the reseed's message, and no unit follows the check") { database { first =>
    val made=archive(first,space(wide(first.config),"space-2"),true,ended)
    val db=made.base.db
    /** The command's lines, the seconds of the last one apart. */
    def lines(): List[String] = { val (status,out,err)=commanded(made.next); assertEquals((status,err),(0,Nil)); out.init:+out.last.replaceFirst("in \\d+ s$","in N s") }
    val migrated=lines()
    assertEquals(migrated.take(3).map(_.take(60)),List(s"embedding change count: counted=pending profile=${made.next.profile} identity=adopted candidates=0 owners=3 sessions=${made.sources.size}",made.unselected,
      "embedding change count not classified: of the atDestinationPublished sources, those that wait today").map(_.take(60)))
    assertEquals(migrated.filter(_.startsWith("embedding change count owner=a ")),List(s"embedding change count owner=a indexing=on ${ofA(true)}"))
    assertEquals(migrated.last,s"embedding change count complete: ${made.sources.size} of ${made.sources.size} sessions walked in N s")
    try {
      db.transaction { c => Sql.exec(c,"DROP TABLE ch_run_continuations"); Sql.exec(c,"DROP TABLE ch_embedding_space_changes"); assertEquals(Sql.exec(c,"DELETE FROM ch_schema_migrations WHERE version=40"),1) }
      assertEquals(lines(),migrated,"the same lines on a database that no start of migration 040 has migrated")
      assertEquals(db.transaction(c => Sql.exec(c,"DELETE FROM ch_schema_migrations WHERE version=33")),1)
      assertEquals(commanded(made.next),(1,Nil,List("chronicle failure stage=count-embedding-change code=migration-required error=DomainError message=\"migration 033 is not applied; start this release (or run migrate) first\"")))
      val moments=new ConcurrentLinkedQueue[String]()
      running(made.base,made.next,moment => { moments.add(moment.toString.takeWhile(_!='(')); () }) { run =>
        val refused=intercept[Throwable](run.io.unsafeRunSync())
        assertEquals(ponygirls.runtime.StartFailure.unstage(refused)._3 match { case failed: DomainError => Some((failed.code,failed.detail)); case _ => None },Some(("migration-required",EmbeddingChangeCount.migrationRequired)))
        assertEquals((run.lines,moments.asScala.toList),(Nil,Nil),"no line, and no unit after the check")
      }
    } finally db.transaction { c =>
      // What the case took away is put back by the migration itself, which every start runs.
      Sql.exec(c,"INSERT INTO ch_schema_migrations VALUES(33) ON CONFLICT DO NOTHING")
      scala.util.Using.resource(c.createStatement())(_.execute(java.nio.file.Files.readString(java.nio.file.Path.of("migrations","040_embedding_space_change.sql")))); ()
    }
    assertEquals(lines(),migrated,"and the same lines again once both are back")
  }}

  test("CC.N15: a candidate that is no profile id of 64 lower-case hexadecimal digits, and one given twice, are refused invalid before the configuration's database is read; the first line has the number of candidates and the word of how the identity was decided: kept, adopted, or unverified where the embedding service cannot be asked") { IdentityCases.scenario(identity) { (config,store,stub) =>
    import IdentityCases.{command,declared,json,manifest,reported,written}
    val refused=(1,"",List("chronicle failure stage=count-embedding-change code=invalid error=DomainError message=\"invalid\""))
    // A file whose database does not answer: a command that read it would wait for it, and fail otherwise.
    val nowhere=config.copy(jdbcUrl="jdbc:postgresql://127.0.0.1:1/nowhere")
    written(json(nowhere,declared(nowhere))) { path =>
      for(arguments <- List(List("not-an-id"),List(candidateA.toUpperCase),List(candidateA.dropRight(1)),List(candidateA+"0"),List("g"+candidateA.drop(1)),List(""),List(candidateA,candidateB,candidateA)))
        assertEquals(command(("count-embedding-change"::path::arguments)*),refused,arguments.toString)
    }
    def first(run: (Int,String,List[String])): String = { assertEquals((run._1,run._3),(0,Nil),run.toString); run._2.linesIterator.next() }
    def line(profile: String,word: String,identity: String,candidates: Int): String = s"embedding change count: counted=$word profile=$profile identity=$identity candidates=$candidates owners=3 sessions=0"
    written(json(config,declared(config))) { path =>
      assertEquals(first(command("count-embedding-change",path)),line(config.profile,"new-space","kept",0))
      assertEquals(first(command("count-embedding-change",path,candidateA,candidateB)),line(config.profile,"new-space","kept",2))
    }
    val next=space(config,"space-2")
    written(json(next,declared(next)))(path => assertEquals(first(command("count-embedding-change",path,candidateC)),line(next.profile,"pending","adopted",1)))
    // A reported identity: a start adopts what the service reports; then the service cannot be asked, and the count
    // is of the saved manifest, unverified.
    written(json(config,reported(config,stub.manifestUrl))) { path =>
      stub.serve(manifest(config))
      assertEquals(command("migrate",path)._1,0)
      assertEquals(first(command("count-embedding-change",path)),line(config.profile,"new-space","kept",0))
      stub.manifest=None
      assertEquals(first(command("count-embedding-change",path,candidateA)),line(config.profile,"new-space","unverified",1))
    }
  }}
}
