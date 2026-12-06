package chronicle

import cats.effect.unsafe.implicits.global
import chronicle.api.*
import io.circe.Json
import java.nio.file.{Files,Path}
import java.security.MessageDigest
import java.sql.Connection
import java.util.UUID
import java.util.concurrent.{ConcurrentHashMap,Executors,TimeUnit}
import scala.jdk.CollectionConverters.*
import scala.util.Using

/** The measurement of the count before a change of the embedding space
  * (docs/drafts/20261206-0100-chronicle-embedding-change-count-spec.md, CC.R20): synthetic rows at the counts of
  * the team's archive, which the count walks as it walks stored sessions, and the walk over them with the time of
  * each unit. A runnable object of the test tree: no suite runs it, and the one case about it is of its interlock
  * (PostgresAdapterInterlockTest). It is run by hand, on a scratch cluster that the runner made for it and removes
  * afterwards, never on a database that holds anything else: every mode refuses, before its first statement, a
  * database that the fixtures' marker does not name ([[run]]), and `generate` refuses one that has a source.
  *
  * '''How its cluster gets the marker.''' As chronicle/scripts/test-postgres.sh gives its clusters theirs: whoever
  * makes the scratch cluster writes the file `.owned-test-only` into a root directory of that run's own, a line a
  * database with the word `ponygirls-owned-chronicle-postgres-test-v1`, a space and the database's JDBC URL as it is
  * given to this object, and names that directory in PONYGIRLS_OWNED_CHRONICLE_POSTGRES_ROOT for this object's
  * process. Nothing else makes a database this object's to open.
  *
  *     Test/runMain chronicle.EmbeddingChangeCountMeasurement generate JDBC_URL SESSIONS.tsv DIRECTORY
  *     Test/runMain chronicle.EmbeddingChangeCountMeasurement walk JDBC_URL SESSIONS.tsv DIRECTORY
  *     Test/runMain chronicle.EmbeddingChangeCountMeasurement jobs JDBC_URL SESSIONS.tsv DIRECTORY
  *
  * `jobs` is the generator's own check, for a trial of a few sessions and never for the measured rows, which it
  * changes: a start under another embedding space and a worker over every job, which must take every decision of
  * the published sessions without an annotation request and publish them.
  *
  *     Test/runMain chronicle.EmbeddingChangeCountMeasurement space JDBC_URL DIRECTORY REVISION
  *
  * `space` writes `DIRECTORY/config-REVISION.json`, the same configuration under another embedding space (the
  * revision `REVISION`): given to the command on rows that the first configuration's start made, it is the
  * configuration of a change that is pending.
  *
  * `SESSIONS.tsv` has a line a session: its number, its kind, its windows, its messages (not read: a window here has
  * [[perWindow]] messages) and its chain's members; docs/drafts/20261205-0030-embedding-models/u7c-measurements/
  * generate.py writes it at the counts of the readings. `DIRECTORY` takes the configuration file of the process
  * (`config.json`, with the files that it names), which is also what the native command is given, and the walk's
  * results.
  *
  * '''What the rows are.''' The schema, the users, the profile and the embedding space are those of a start of the
  * fixtures' configuration on the database ([[Database.initialize]]). Every session is of owner `a`, whose target
  * is that configuration's profile, so the count of the same configuration is of an unknown destination and selects
  * the owner. By kind:
  *  - `E`, published at its head on a revision of an epoch, with a chain of as many members as the line says: each
  *    member a revision of the epoch with its job, its run and its generation; member j begins at the window
  *    `j*windows/members` (several may begin at one window: all but the last of them govern none).
  *  - `L`, published at its head on a revision without an epoch, whose stored snapshot holds its messages and as
  *    much again as its file; one member.
  *  - `B`, on a revision without an epoch, published below a head that does not continue it; the head's job Queued.
  *  - `N`, never published: its head's job Failed (33 of 39) or Queued.
  * A window's decision is in the run of the member that governs it, stored as a run stores one: under the input
  * hash that `PublishedDecisions.inputHash` computes for that run, its job's profile and its revision's binding id
  * and digest, and for the window's input, which `ProblemPassages.input` gives for the window that
  * `ProblemPassages.Source` cuts and the passage that the decisions before carry into it; with its output hash and
  * its content hash. So the count's walk verifies every expected window and goes to the end of every published
  * head, as a job of another embedding space would.
  *
  * '''What is assumed, because no reading has it''' (as in the measurements before, u7c-measurements/README.md): a
  * message is [[messageBytes]] bytes of text of which half repeats, [[perWindow]] of them fill a window, so that a
  * window has the bytes of the readings' 26.46 messages of 3.5 kB; a decision opens one problem with a summary and
  * tags of about 2.5 kB in all; each window has four embedding parts of about 1 kB beside its decision. */
object EmbeddingChangeCountMeasurement {
  import ProblemPassages.{Decision,Part,Point}
  /** The messages that fill a window: a message of [[messageBytes]] bytes is two fragments, and a window has 64. */
  val perWindow=32
  /** A message's text: a window of [[perWindow]] of them has the bytes of 26.46 messages of 3.5 kB. */
  val messageBytes=2894
  private final case class Spec(i: Int,kind: String,windows: Int,chain: Int) {
    def id(name: String,member: Int=0): UUID = UUID.nameUUIDFromBytes(s"u7c-measurement:$name:$i:$member".getBytes("UTF-8"))
    def session: UUID = id("session")
    def messages: Int = kind match { case "E" | "L" => windows*perWindow; case "B" => 1; case _ => 20 }
    /** The members of the session's chain: one, but for a session on an epoch. */
    def members: Int = if(kind=="E") chain else 1
    /** The window at which the member `member` begins, and the window count for the member beyond the last. */
    def first(member: Int): Int = if(member>=members) windows else (member.toLong*windows/members).toInt
  }
  private def md5(text: String): String = MessageDigest.getInstance("MD5").digest(text.getBytes("UTF-8")).map(b => f"${b & 255}%02x").mkString
  /** `bytes` bytes of text that compresses to about half: 32 hexadecimal digits of a digest, twice, and a space. */
  private def text(seed: String,bytes: Int): String = {
    val out=new java.lang.StringBuilder(bytes+65)
    var n=0
    while(out.length<bytes) { val digest=md5(s"$seed.$n"); out.append(digest).append(digest).append(' '); n+=1 }
    out.substring(0,bytes)
  }
  private def messages(spec: Spec): List[Message] =
    (0 until spec.messages).map(position => WindowReuseFixtures.message(s"m$position",position,text(s"${spec.i}.$position",messageBytes))).toList
  /** The fixtures' configuration on the database `url`, with the files that it names in `directory`, where
    * `config.json` states it with its identity declared: what the process of the measurement and the native
    * command are given. The database's password is the fixtures'. */
  private def config(url: String,directory: Path): Config = {
    Files.createDirectories(directory)
    def kept(name: String,file: String): String = { val target=directory.resolve(name); Files.copy(Path.of(file),target,java.nio.file.StandardCopyOption.REPLACE_EXISTING); target.toString }
    val base=Fixtures.config().copy(jdbcUrl=url)
    val made=base.copy(databasePasswordFile=kept("database-password",base.databasePasswordFile),users=base.users.map(user => user.copy(passwordHashFile=kept("password-hash",user.passwordHashFile))),
      annotation=base.annotation.copy(credentialFile=kept("annotation-credential",base.annotation.credentialFile)),embedding=base.embedding.copy(credentialFile=kept("embedding-credential",base.embedding.credentialFile)))
    Files.writeString(directory.resolve("config.json"),IdentityCases.json(made,IdentityCases.declared(made)).noSpaces)
    made
  }
  private def specs(file: Path): List[Spec] = Files.readAllLines(file).asScala.toList.filter(_.nonEmpty).map(_.split('\t')).map(line => Spec(line(0).toInt,line(1),line(2).toInt,line(4).toInt))
  private final class Batch(c: Connection,sql: String) extends AutoCloseable {
    private val statement=c.prepareStatement(sql); private var pending=0
    def add(values: Sql.Param | Null*): Unit = {
      values.zipWithIndex.foreach { case (value,at) => value match {
        case null => statement.setObject(at+1,null)
        case text: String => statement.setString(at+1,text)
        case number: Int => statement.setInt(at+1,number)
        case number: Long => statement.setLong(at+1,number)
        case flag: Boolean => statement.setBoolean(at+1,flag)
        case id: UUID => statement.setObject(at+1,id)
      }}
      statement.addBatch(); pending+=1
      if(pending>=200) { statement.executeBatch(); pending=0 }
    }
    def close(): Unit = try { if(pending>0) statement.executeBatch(); () } finally statement.close()
  }
  /** One session's rows, in one transaction that checks no trigger and no foreign key (the loader is the cluster's
    * superuser, as the measurements' loader before was): the rows are what the lines above say, and a count that
    * walks them says whether they are what a stored session is. */
  private def session(db: Database,profile: String,spec: Spec): Unit = {
    val id=spec.session
    val values=messages(spec)
    val request=WindowReuseFixtures.request(values)
    val published=spec.kind=="E" || spec.kind=="L"
    def digest(member: Int): String = md5(s"digest:${spec.i}:$member")+md5(s"Digest:${spec.i}:$member")
    def binding(member: Int): UUID = spec.id("binding",member)
    def envelope(member: Int): String = Wire.encode(IngestRequest.codecJson,request.copy(messages=Nil,files=Nil,digest=digest(member))).mapObject(_.remove("messages").remove("files")).noSpaces
    def snapshot(member: Int): String = Wire.encode(IngestRequest.codecJson,request.copy(digest=digest(member))).noSpaces
    val summary=text(s"summary:${spec.i}",1000); val tags=List.tabulate(16)(tag => text(s"tag:${spec.i}:$tag",60))
    db.transaction { c =>
      Sql.exec(c,"SET LOCAL session_replication_role = replica")
      /** A revision's row of the archive's projection, as an ingest writes one: a start refuses a revision of an epoch
        * without it. */
      def info(revision: Int,count: Int): Unit =
        Sql.exec(c,s"INSERT INTO ch_revision_info(session_id,revision,metadata,source,completion,redacted,message_count,lexical_version) VALUES(?,?,?::jsonb,?::jsonb,?,?,?,${ArchiveProjection.lexicalVersion})",
          id,revision,Wire.encode(Metadata.codecJson,request.metadata).noSpaces,Wire.encode(SourceIdentity.codecJson,request.source).noSpaces,request.completion.toString,request.redacted,count)
      val head=spec.kind match { case "E" => spec.members; case "B" => 2; case _ => 1 }
      Using.resource(new Batch(c,"INSERT INTO ch_sources(id,owner,source_key,revision,published,tombstone) VALUES(?,'a',?,?,?::uuid,false)"))(_.add(id,s"u7c-measurement-${spec.i}",head,
        spec.kind match { case "E" | "L" => spec.id("generation",spec.members-1).toString; case "B" => spec.id("generation",0).toString; case _ => null }))
      if(spec.kind=="E" || spec.kind=="N") {
        val epoch=spec.id("epoch")
        Sql.exec(c,"INSERT INTO ch_epochs(id,session_id,raw_path) VALUES(?,?,?)",epoch,id,"session.jsonl")
        Using.resource(new Batch(c,"""INSERT INTO ch_revisions(session_id,revision,binding_id,epoch,envelope,message_count,record_count,raw_bytes,message_bytes,fragment_count,raw_state,message_chain,message_time)
          VALUES(?,?,?,?,?::jsonb,?,?,?,?,?,decode(repeat('00',40),'hex'),decode(repeat('00',32),'hex'),'2026-01-01T00:00:00Z')""")) { revisions =>
          (0 until spec.members).foreach { member =>
            val count=if(member==spec.members-1) spec.messages else ((spec.messages.toLong*(member+1)+spec.members-1)/spec.members).toInt
            revisions.add(id,member+1,binding(member),epoch,envelope(member),count,count,count.toLong*(messageBytes+40),count.toLong*(messageBytes+80),count.toLong*2)
            info(member+1,count)
          }
        }
        Using.resource(new Batch(c,"INSERT INTO ch_epoch_messages(epoch,position,message_id,value) VALUES(?,?,?,?::jsonb)")) { rows =>
          values.zipWithIndex.foreach((message,position) => rows.add(epoch,position,message.id,Wire.encode(Message.codecJson,message).noSpaces))
        }
      } else {
        val revisions=if(spec.kind=="B") List(1,2) else List(1)
        revisions.foreach { revision =>
          Sql.exec(c,"INSERT INTO ch_revisions(session_id,revision,binding_id,snapshot) VALUES(?,?,?,?::jsonb)",id,revision,binding(revision-1),snapshot(revision-1))
          info(revision,spec.messages)
          Using.resource(new Batch(c,"INSERT INTO ch_messages(session_id,revision,position,message_id,value) VALUES(?,?,?,?,?::jsonb)")) { rows =>
            values.zipWithIndex.foreach((message,position) => rows.add(id,revision,position,message.id,Wire.encode(Message.codecJson,message).noSpaces))
          }
        }
      }
      // The jobs: one of each member's revision; of a session that is not published at its head, the head's.
      Using.resource(new Batch(c,"INSERT INTO ch_jobs(id,session_id,revision,profile,state,run_id,error,failure_stage,completed_windows,total_windows) VALUES(?,?,?,?,?,?,?,?,?,?)")) { jobs =>
        spec.kind match {
          case "E" | "L" => (0 until spec.members).foreach(member => jobs.add(spec.id("job",member),id,member+1,profile,"Complete",spec.id("run",member),null,null,spec.windows,spec.windows))
          case "B" =>
            jobs.add(spec.id("job",0),id,1,profile,"Complete",spec.id("run",0),null,null,0,0)
            jobs.add(spec.id("job",1),id,2,profile,"Queued",spec.id("run",1),null,null,0,null)
          case _ =>
            if(spec.i%39<33) jobs.add(spec.id("job",0),id,1,profile,"Failed",spec.id("run",0),"index-budget-exceeded","Annotation",0,null)
            else jobs.add(spec.id("job",0),id,1,profile,"Queued",spec.id("run",0),null,null,0,null)
        }
      }
      if(spec.kind!="N") {
        Using.resource(new Batch(c,"INSERT INTO ch_generations(id,session_id,revision,profile,passage_format,passage_count,run_id,lineage,lineage_version) VALUES(?,?,?,?,'ContextAwareProblemsLineage',?,?,?,?)")) { generations =>
          (0 until spec.members).foreach(member => generations.add(spec.id("generation",member),id,member+1,profile,spec.windows.toLong,spec.id("run",member),spec.id("generation",0),member))
        }
        // A member begins at its parent's last window, which is what the read of the chain takes.
        Using.resource(new Batch(c,"INSERT INTO ch_generation_lineage(generation,parent,last_window,cut,pieces) VALUES(?,?::uuid,?,'{}'::jsonb,?)")) { lineage =>
          (0 until spec.members).foreach(member => lineage.add(spec.id("generation",member),if(member>0) spec.id("generation",member-1).toString else null,
            if(member<spec.members-1) spec.first(member+1) else (spec.windows-1).max(0),spec.windows.toLong*64))
        }
      }
      if(published) Using.resource(new Batch(c,"INSERT INTO ch_index_checkpoints(job_id,run_id,stage,window_ordinal,part,input_hash,output_hash,value,content_hash) VALUES(?,?,?,?,?,?,?,?,?)")) { checkpoints =>
        val source=ProblemPassages.Source(values)
        var state=ProblemPassages.State.start(id,UUID.randomUUID()); var index=0; var member=0
        var next=source.next(state.nextSource)
        while(next.nonEmpty) {
          val window=next.get
          // The member that governs the window: the last that begins at or before it.
          while(member+1<spec.members && spec.first(member+1)<=index) member+=1
          val input=ProblemPassages.input(window,state.carry)
          val decision=Decision(Vector(Part(Point(0,0),window.terminal,false,summary,tags)))
          val value=CheckpointJson.decision(decision)
          val (job,run)=(spec.id("job",member),spec.id("run",member))
          checkpoints.add(job,run,"Annotation",index,0,PublishedDecisions.inputHash(run,profile,binding(member),digest(member),index,input),IndexCheckpoints.hash(value),value.noSpaces,IndexCheckpoints.content(profile,input))
          (0 until 4).foreach(part => checkpoints.add(job,run,"Embedding",index,part,md5(s"embedding-input:${spec.i}:$index:$part")+md5(s"Embedding-input:${spec.i}:$index:$part"),
            md5(s"embedding-output:${spec.i}:$index:$part")+md5(s"Embedding-output:${spec.i}:$index:$part"),text(s"embedding:${spec.i}:$index:$part",1040),null))
          state=ProblemPassages.accept(state,window,decision).state
          index+=1; next=source.next(state.nextSource)
        }
        Check(index==spec.windows,"test",s"session ${spec.i} of ${spec.windows} windows was cut into $index")
      }
    }
  }
  private def generate(url: String,sessions: Path,directory: Path): Unit = {
    val made=config(url,directory)
    val began=System.nanoTime
    Using.resource(new Database(made,IndexProfileCatalog.current(made))) { db =>
      db.initialize()
      Check(db.transaction(c => Sql.one(c,"SELECT count(*) FROM ch_sources")(_.getLong(1))).contains(0L),"test","the database holds sources: the measurement's rows go into a database of their own")
      val all=specs(sessions)
      val done=new java.util.concurrent.atomic.AtomicInteger(0)
      val pool=Executors.newFixedThreadPool(4)
      try {
        val pending=all.map(spec => pool.submit[Unit] { () =>
          session(db,made.profile,spec)
          val count=done.incrementAndGet()
          if(count%500==0) System.err.println(s"generated $count of ${all.size} sessions after ${(System.nanoTime-began)/1000000000L} s")
        })
        pending.foreach(_.get(4,TimeUnit.HOURS))
      } finally pool.shutdownNow()
      System.err.println(s"generated ${all.size} sessions in ${(System.nanoTime-began)/1000000000L} s: ${all.map(_.windows).sum} windows, ${all.map(_.messages.toLong).sum} messages, ${all.map(_.members).sum} chain members")
    }
    // The statistics that a vacuum of a serving database keeps, and the rows on disk.
    Using.resource(java.sql.DriverManager.getConnection(url,made.databaseUser,Files.readString(Path.of(made.databasePasswordFile)).trim)) { c =>
      Using.resource(c.createStatement()) { statement => statement.execute("VACUUM (ANALYZE)"); statement.execute("CHECKPOINT") }
      Sql.rows(c,"""SELECT c.relname||' '||c.reltuples::bigint||' '||pg_size_pretty(pg_table_size(c.oid)) FROM pg_class c
        WHERE c.relname IN ('ch_sources','ch_revisions','ch_epoch_messages','ch_messages','ch_jobs','ch_generations','ch_generation_lineage','ch_index_checkpoints') ORDER BY 1""")(_.getString(1)).foreach(println)
      println("database "+Sql.one(c,"SELECT pg_size_pretty(pg_database_size(current_database()))")(_.getString(1)).get)
    }
  }
  /** The count over the rows, as the command runs it (the same module, the same reader), with the time of each
    * unit: `DIRECTORY/units.tsv` has a line a session (the unit's milliseconds, its class, its reads of messages,
    * and the session's kind, windows, messages and chain members), and standard output the count's lines and a
    * summary. */
  private def walk(url: String,sessions: Path,directory: Path): Unit = {
    val made=config(url,directory)
    val bySession=specs(sessions).map(spec => spec.session -> spec).toMap
    val (begun,reads)=(new ConcurrentHashMap[UUID,java.lang.Long](),new ConcurrentHashMap[UUID,java.lang.Integer]())
    val units=new java.util.concurrent.ConcurrentLinkedQueue[(UUID,Long,String)]()
    val began=System.nanoTime
    val complete=Using.resource(new Database(made,IndexProfileCatalog.current(made))) { db =>
      val resolution=EmbeddingResolution.declared(made,db.transaction(EmbeddingLedger.saved))
      new EmbeddingChangeCount(db,made,resolution,Nil,EmbeddingChangeCount.once).run({
        case EmbeddingChangeCount.Moment.Before(session) => begun.put(session,System.nanoTime); ()
        case EmbeddingChangeCount.Moment.Read(session,_) => reads.merge(session,1,(a,b) => a+b); ()
        case EmbeddingChangeCount.Moment.Classed(session,outcome) => units.add((session,System.nanoTime-begun.get(session),outcome.productPrefix)); ()
        case _ => ()
      },line => println(line)).unsafeRunSync()
    }
    val seconds=(System.nanoTime-began)/1e9
    val rows=units.asScala.toList.map { (session,nanos,outcome) => val spec=bySession(session); (nanos/1000000.0,outcome,Option(reads.get(session)).fold(0)(_.intValue),spec) }
    Files.writeString(directory.resolve("units.tsv"),rows.map((millis,outcome,read,spec) => f"$millis%.3f\t$outcome\t$read\t${spec.kind}\t${spec.windows}\t${spec.messages}\t${spec.members}").mkString("","\n","\n"))
    def quantile(values: List[Double],at: Double): Double = if(values.isEmpty) 0.0 else values.sorted.apply(((values.size-1)*at).toInt)
    println(f"measurement: complete=$complete units=${rows.size} seconds=$seconds%.1f sessionsPerMinute=${rows.size*60/seconds}%.0f reads=${rows.map(_._3).sum} windows=${rows.map(_._4.windows).sum}")
    rows.groupBy(_._4.kind).toList.sortBy(_._1).foreach { (kind,of) =>
      val millis=of.map(_._1)
      println(f"measurement kind=$kind units=${of.size} seconds=${millis.sum/1000}%.1f medianMs=${quantile(millis,0.5)}%.1f p99Ms=${quantile(millis,0.99)}%.1f longestMs=${millis.max}%.1f classes=${of.groupBy(_._2).view.mapValues(_.size).toList.sorted.mkString(",")}")
    }
    rows.sortBy(-_._1).take(10).foreach((millis,outcome,read,spec) => println(f"measurement longest ms=$millis%.1f class=$outcome reads=$read kind=${spec.kind} windows=${spec.windows} messages=${spec.messages} chain=${spec.members}"))
    println(s"measurement units above 1 s, 10 s, 60 s: ${List(1000,10000,60000).map(bound => rows.count(_._1>bound)).mkString(", ")}")
    val memory=java.lang.management.ManagementFactory.getMemoryPoolMXBeans.asScala.filter(_.getType==java.lang.management.MemoryType.HEAP).map(_.getPeakUsage.getUsed).sum
    println(s"measurement jvm heap: the pools' peaks together ${memory/1048576} MiB, the maximum ${Runtime.getRuntime.maxMemory/1048576} MiB")
  }
  /** The generator's check on a trial's rows: what the count calls verified, a job of another space takes. */
  private def jobs(url: String,sessions: Path,directory: Path): Unit = {
    val all=specs(sessions)
    Check(all.size<=100,"test","the check of the generator is for a trial: it retargets the owners and runs every job")
    val base=config(url,directory)
    val next=EmbeddingSpaceCases.space(base,"measurement-space-2")
    val asked=new java.util.concurrent.atomic.AtomicInteger(0)
    val annotator=new ScriptedAnnotator {
      def annotate(owner: String,window: ProblemPassages.Window,previous: Option[ProblemPassages.Carry]): cats.effect.IO[Decision] =
        cats.effect.IO { asked.incrementAndGet(); Decision(Vector(Part(Point(0,0),window.terminal,false,"decided in the trial",List("trial")))) }
    }
    val vectors=new WindowReuseFixtures.Vectors
    val embedder=new Embedder {
      def documents(owner: String,text: List[String]): cats.effect.IO[List[List[Double]]] = vectors.documents(owner,text).map(_.map(_.padTo(next.embedding.dimensions,0.5)))
      def query(owner: String,text: String): cats.effect.IO[List[Double]] = vectors.query(owner,text)
    }
    Using.resource(new Database(next,IndexProfileCatalog.current(next))) { db =>
      db.initialize()
      val worker=ModelFixtures.worker(new PostgresArchive(db,next),annotator,embedder,next,new WorkerLog().logger)
      while(worker.once.unsafeRunSync()) ()
      val states=db.transaction(c => Sql.rows(c,"SELECT s.id,j.state,coalesce(j.error,'') FROM ch_sources s JOIN ch_jobs j ON j.session_id=s.id AND j.revision=s.revision AND j.profile=?",next.profile)(r => r.getObject(1,classOf[UUID]) -> (r.getString(2),r.getString(3)))).toMap
      val published=all.filter(spec => spec.kind=="E" || spec.kind=="L")
      val unpublished=published.filterNot(spec => states.get(spec.session).contains(("Complete","")))
      // What is pending and no expected window: the one window of each head that was never published, or is not continued.
      val pending=all.count(spec => spec.kind=="B" || (spec.kind=="N" && spec.i%39>=33))
      println(s"trial jobs: published sessions ${published.size}, of them Complete under the other space ${published.size-unpublished.size}; annotation requests ${asked.get}, of pending windows $pending; states ${states.values.groupBy(identity).view.mapValues(_.size).toMap}")
      Check(unpublished.isEmpty && asked.get==pending,"test",s"the trial's jobs did not take every decision: ${unpublished.map(spec => spec.i -> states.get(spec.session))}, ${asked.get} annotation requests where $pending are of pending windows")
    }
  }
  /** The mode that `arguments` name, for a runner whose environment is `environment`; false where they name none.
    * In every mode, before anything else: the database that the arguments name is one that the runner's marker
    * names, by the fixtures' own interlock (`PostgresAdapter.owned`), and any other is refused as the fixtures
    * refuse it (an IllegalStateException of `PostgresAdapter.unowned`). `generate` and `jobs` start the server on
    * that database, and `jobs` starts it under another embedding space, which retargets its owners: on a database
    * that is not the run's own no file is written, no connection is asked for and nothing is started. */
  private[chronicle] def run(arguments: List[String],environment: String => Option[String]): Boolean = {
    def own(url: String): String = if(PostgresAdapter.owned(environment)(url)) url else throw new IllegalStateException(PostgresAdapter.unowned)
    arguments match {
      case List("generate",url,sessions,directory) => generate(own(url),Path.of(sessions),Path.of(directory)); true
      case List("walk",url,sessions,directory) => walk(own(url),Path.of(sessions),Path.of(directory)); true
      case List("jobs",url,sessions,directory) => jobs(own(url),Path.of(sessions),Path.of(directory)); true
      case List("space",url,directory,revision) =>
        val next=EmbeddingSpaceCases.space(config(own(url),Path.of(directory)),revision)
        Files.writeString(Path.of(directory).resolve(s"config-$revision.json"),IdentityCases.json(next,IdentityCases.declared(next)).noSpaces); true
      case _ => false
    }
  }
  def main(arguments: Array[String]): Unit = try {
    if(!run(arguments.toList,sys.env.get)) {
      System.err.println("usage: EmbeddingChangeCountMeasurement generate|walk|jobs JDBC_URL SESSIONS.tsv DIRECTORY | space JDBC_URL DIRECTORY REVISION")
      sys.exit(2)
    }
  } catch {
    case refused: DomainError => System.err.println(s"refused: ${refused.code}: ${refused.detail}"); sys.exit(1)
    case unowned: IllegalStateException if unowned.getMessage==PostgresAdapter.unowned => System.err.println(unowned.getMessage); sys.exit(1)
  }
}
