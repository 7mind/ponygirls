package ponygirls.retrieval.postgres

import cats.effect.IO
import cats.effect.unsafe.implicits.global
import io.circe.Json
import java.lang.reflect.{InvocationTargetException,Method,Proxy}
import java.sql.{Connection,DriverManager,SQLException,SQLWarning,Statement}
import java.util.UUID
import java.util.concurrent.{CompletableFuture,ExecutionException,FutureTask}
import org.postgresql.util.PSQLWarning
import ponygirls.retrieval.*
import ponygirls.retrieval.contract.ControlledFixtures
import ponygirls.retrieval.lexical.LexicalRule
import scala.concurrent.duration.*
import scala.util.Using

final class DirectAnnMigrationTest extends munit.FunSuite {
  import Jdbc.*
  import DirectAnnFixture.{Store,Mixed,Window,withPredecessor,withLinked}
  import ManifestAnn.{Entries,EntryId}
  private val chunks="pony_retrieval_chunks"
  private val ledger="pony_retrieval_migrations"
  private val namespaces=Set(Mixed.namespace,Mixed.other,"manifest")
  private def snapshot(s: Store)=s.tx(c => SchemaSnapshot.read(c,namespaces))
  private def beforeColumns(row: Json): Json=row.mapObject(_.remove(EntryId))
  private def atIsolation[A](s: Store,level: Int)(f: Connection => A): A=PostgresBackend.tx { c => c.setTransactionIsolation(level); s.prepare(c); f(c) }
  private def config(f: => Any): Unit=assertEquals(intercept[RetrievalError](f).code,"config")
  private def fails(state: String)(f: => Any): Unit=assertEquals(intercept[SQLException](f).getSQLState,state)
  private def check(c: Connection)=one(c,s"""SELECT oid,conname,pg_get_constraintdef(oid),convalidated FROM pg_constraint
    WHERE conrelid='$chunks'::regclass AND contype='c'""")(r => (r.getLong(1),r.getString(2),r.getString(3),r.getBoolean(4))).get

  test("empty start, rollback on stale snapshot, then repeat under the stronger isolation") {
    withPredecessor { s =>
      val old=snapshot(s)
      fails("25001")(atIsolation(s,Connection.TRANSACTION_REPEATABLE_READ)(DirectAnnMigration.apply))
      assertEquals(snapshot(s),old)
      s.tx(c => exec(c,s"ALTER TABLE $chunks VALIDATE CONSTRAINT ${check(c)._2}")); val constraint=s.tx(check)
      s.tx { c => exec(c,"SET LOCAL quote_all_identifiers=on"); DirectAnnMigration(c) }; assertEquals(s.tx(check),constraint)
      val converted=snapshot(s); atIsolation(s,Connection.TRANSACTION_REPEATABLE_READ)(DirectAnnMigration.apply)
      assertEquals(snapshot(s),converted)
    }
  }

  private def manifest(s: Store): (PostgresRetrieval,ManifestPin) = s.tx { c =>
    val p=Mixed.profile; val idx=PostgresRetrieval.manifest("manifest",Some(p),CandidatePolicy.candidatesPerLeg,None)
    idx.bindRule(c)
    exec(c,"INSERT INTO pony_retrieval_profiles VALUES(?,?,?,?,?)",key(idx.namespace),p.id,p.space.id,p.space.json.noSpaces,bytes(p.policy))
    val pin=PostgresRetrieval.joint(c,List(idx)) { joint =>
      val u=joint.view(idx); val name="held"; val v="first"; val auth=ManifestAuthority("writer",None)
      val life=u.createIncarnation(name,Incarnation.Initial)(true)
      val desc=u.beginDescription(DescriptionSpec(name,life,DescriptionTarget.Install(v,None,Set.empty),v,ManifestDescription(Vector.empty,Set("reader"),true,false,None),0))
      val ch=InputChunk("one","origin",ControlledFixtures.provenance); val offered=Some(Mixed.vector)
      val end=StageProgress.append(StageProgress.Empty,ch,offered)
      val t=u.beginStage(StageSpec(name,life,v,None,auth,LexicalRule.id,ManifestMode.Vectors(p,ManifestVectorForm.Float32),1,desc,Set.empty,None,None,end.digest,None))(Some(auth))
      u.stagePart(t,StagePart.Chunks(0,Vector(ch),Vector(offered)))(Some(auth)); assert(u.sealStage(t,end,0)(Some(auth)).sealedVersion)
      u.installStage(t)(Some(auth))
    }; idx -> pin
  }

  test("all physical Direct keys retain their original bytes and pins; valid Manifest pieces and entries are untouched") {
    withPredecessor { s =>
      s.plantMixed(); val (m,pin)=manifest(s)
      def readManifest=s.tx { c => val v=m.reads(c); (v.manifestHead("held"),v.manifestPieces("held",pin,0,1)) }
      def page=s.tx { c => s.reader(Mixed.namespace,Mixed.profile,SemanticScan.Exact).search(c,ControlledFixtures.query(RetrievalMode.Semantic).withReader("reader"),Some(Mixed.vector)) }
      val original=page; val previous=readManifest; val old=snapshot(s); val constraint=s.tx(check)
      assertEquals(original.hits.map(h => h.id -> h.generation),List("serving" -> Mixed.publications.head.pin))
      val expected=Mixed.publications.flatMap { p => p.vectors.indices.map { i =>
        val (profile,space)=Mixed.storedBinding(p)
        (key(p.namespace),key(p.projection.id),p.pin,i,profile,space,p.wire(i))
      }}
      s.upgrade(); assertEquals(s.tx(check),constraint); assertEquals(page,original); assertEquals(readManifest,previous)
      val got=s.tx(c => rows(c,s"""SELECT ch.namespace,ch.source_id,ch.generation,ch.ordinal,e.profile,e.space,vector_send(e.embedding),
        ch.$EntryId,e.digest=sha256(vector_send(ch.embedding)) FROM $chunks ch JOIN $Entries e ON e.namespace=ch.namespace AND e.id=ch.$EntryId""")(
        r => ((r.getString(1),r.getString(2),r.getString(3),r.getInt(4),r.getString(5),r.getString(6),r.getBytes(7).toVector),r.getLong(8),r.getBoolean(9))))
      assertEquals(got.map(_._1).toSet,expected.toSet); assertEquals(got.size,expected.size); assert(got.forall(_._3))
      val identities=expected.map(t => (t._1,t._5,t._6,t._7)).distinct
      assertEquals(got.map(x => x._1._1 -> x._2).distinct.size,identities.size)
      val after=snapshot(s)
      assertEquals(after.rows(Entries).size-old.rows(Entries).size,identities.size)
      assert(old.rows(Entries).subsetOf(after.rows(Entries)))
      val fence=DirectAnnMutation.FenceTable
      assertEquals(after.rows.get(fence),Some(Set.empty[Json]))
      assertEquals(after.rows.updated(chunks,after.rows(chunks).map(beforeColumns))--Set(Entries,ledger,fence),old.rows--Set(Entries,ledger))
      s.upgrade(); assertEquals(snapshot(s),after)
      val ns=key(Mixed.namespace); val other=got.find(_._1._1==key(Mixed.other)).get._2
      fails("23502")(s.tx(c => exec(c,s"UPDATE $chunks SET $EntryId=NULL WHERE namespace=?",ns)))
      fails("23503")(s.tx(c => exec(c,s"UPDATE $chunks SET $EntryId=? WHERE namespace=?",other,ns)))
      fails("23001")(s.tx(c => exec(c,s"DELETE FROM $Entries WHERE namespace=?",ns)))
      assertEquals(snapshot(s),after)
    }
  }

  private def broken(name: String)(damage: Connection => Unit): Unit=test(name) {
    withPredecessor { s =>
      s.plantMixed(); s.tx(damage); val old=snapshot(s); fails("23514")(s.upgrade()); assertEquals(snapshot(s),old)
      assert(!s.tx(c => one(c,s"SELECT EXISTS(SELECT FROM pg_attribute WHERE attrelid='$chunks'::regclass AND attname=?)",EntryId)(_.getBoolean(1)).get))
    }
  }
  broken("missing historical registry row")(c => exec(c,"DELETE FROM pony_retrieval_profiles WHERE namespace=? AND id=?",key(Mixed.namespace),Mixed.legacyProfile))
  broken("corrupt historical descriptor")(c => exec(c,"UPDATE pony_retrieval_profiles SET descriptor=? WHERE id=?",Mixed.profile.space.json.noSpaces,Mixed.legacyProfile))
  broken("generation registry policy mismatch")(c => exec(c,"UPDATE pony_retrieval_generations SET policy=? WHERE profile=?",bytes("other"),Mixed.legacyProfile))
  broken("chunk names another source in its namespace")(c => exec(c,s"UPDATE $chunks SET source_id=? WHERE profile=?",key("serving"),Mixed.legacyProfile))
  broken("stored vector has wrong dimensions")(c => exec(c,s"UPDATE $chunks SET embedding='[1,2]'::vector WHERE profile=?",Mixed.legacyProfile))
  broken("lookup digest exists but belongs to different wire bytes")(c => exec(c,s"""INSERT INTO $Entries(namespace,profile,space,digest,embedding)
    VALUES(?,?,?,sha256(vector_send('[1,0,0]'::vector)),'[0,1,0]'::vector)""",key(Mixed.namespace),Mixed.profile.id,Mixed.profile.space.id))

  private val generations="pony_retrieval_generations"

  // Damage a single witness after the actual link update. Earlier binding checks, the byte-equal
  // join in the update, and the later NOT NULL / foreign key must not account for the refusal.
  List(
    "generation key" -> List(s"UPDATE $chunks SET generation='other-generation'"),
    "generation namespace" -> List(s"UPDATE $chunks SET namespace='other-namespace'"),
    "generation source" -> List(s"UPDATE $chunks SET source_id='other-source'"),
    "generation profile" -> List(s"UPDATE $chunks SET profile='other-profile'"),
    "entry key" -> List(s"UPDATE $chunks SET $EntryId=$EntryId+1"),
    "entry namespace" -> List(s"UPDATE $Entries SET namespace='other-namespace'"),
    "entry profile" -> List(s"UPDATE $Entries SET profile='other-profile'"),
    "entry space" -> List(s"UPDATE $Entries SET space='other-space'"),
    "entry digest" -> List(s"UPDATE $Entries SET digest=sha256(vector_send('[0,1,0]'::vector))"),
    "entry wire bytes" -> List(s"UPDATE $Entries SET embedding='[1,-0,0]'::vector"),
    "NULL entry key" -> List(s"UPDATE $chunks SET $EntryId=NULL"),
    "NULL generation space" -> List(s"ALTER TABLE $generations ALTER COLUMN space DROP NOT NULL",s"UPDATE $generations SET space=NULL"),
    "NULL chunk vector" -> List(s"ALTER TABLE $chunks ALTER COLUMN embedding DROP NOT NULL",s"UPDATE $chunks SET embedding=NULL"),
    "NULL entry vector" -> List(s"ALTER TABLE $Entries ALTER COLUMN embedding DROP NOT NULL",s"UPDATE $Entries SET embedding=NULL")
  ).foreach { (fault,damage) => test(s"post-link verification rejects $fault") {
    withPredecessor { s =>
      val source=Mixed.publications.head
      s.plant(List(source.copy(projection=source.projection.copy(chunks=source.projection.chunks.take(1)),vectors=List(Mixed.vector))))
      s.tx { c =>
        val clean=c.setSavepoint()
        try Using.resource(c.createStatement()) { sql =>
          val statements=DirectAnnUpgradeMeasurement.conversionStatements
          val verify=DirectAnnUpgradeMeasurement.verificationIndex(statements)
          statements.take(verify).foreach(sql.execute(_))
          sql.execute(statements(verify))
          // Only the fault injection bypasses referential integrity, on this owned fixture transaction.
          sql.execute("SET LOCAL session_replication_role=replica")
          damage.foreach(sql.executeUpdate(_))
          sql.execute("SET LOCAL session_replication_role=origin")
          fails("23514")(sql.execute(statements(verify)))
        } finally c.rollback(clean)
      }
    }
  }}

  // Re-key the whole binding, not just the descriptor: a checksum or binding mismatch must not
  // account for the refusal. Both formats' shape checks apply to otherwise consistent publications.
  private def rekey(c: Connection,p: RetrievalProfile,oldId: String,descriptor: String): Unit = {
    val ns=key(Mixed.namespace)
    val space=RetrievalChecks.hash(descriptor)
    val id=RetrievalChecks.hash(Json.arr(Json.fromString("retrieval-profile-v1"),Json.fromString(space),Json.fromString(p.policy)).noSpaces)
    exec(c,"UPDATE pony_retrieval_profiles SET id=?,space=?,descriptor=? WHERE namespace=? AND id=?",id,space,descriptor,ns,oldId)
    exec(c,"UPDATE pony_retrieval_generations SET profile=?,space=? WHERE namespace=? AND profile=?",id,space,ns,oldId)
    exec(c,s"UPDATE $chunks SET profile=? WHERE namespace=? AND profile=?",id,ns,oldId)
    exec(c,"UPDATE pony_retrieval_sources SET target_profile=? WHERE namespace=? AND target_profile=?",id,ns,oldId)
    exec(c,"UPDATE pony_retrieval_jobs SET profile=? WHERE namespace=? AND profile=?",id,ns,oldId)
    ()
  }
  broken("a descriptor re-keyed from text with a leading space is not the library's verified binding") { c =>
    val p=Mixed.profile; rekey(c,p,p.id," "+p.space.json.noSpaces)
  }
  List[(String,Boolean,Int,Json)](("current string dimension",false,3,Json.fromString("3")),
    ("retired string dimension",true,4,Json.fromString("3")),("retired invalid endpoint digest",true,1,Json.fromString("invalid")),
    ("current nonboolean dimension flag",false,4,Json.fromString("false"))).foreach { (name,retired,pos,value) =>
    broken(name) { c =>
      val p=if(retired) Mixed.retired else Mixed.profile
      val oldId=if(retired) Mixed.legacyProfile else p.id
      val original=if(retired) Mixed.legacyDescriptor else p.space.json
      val descriptor=Json.fromValues(original.asArray.get.updated(pos,value)).noSpaces
      rekey(c,p,oldId,descriptor)
    }
  }

  List(false,true).foreach { retired => test(s"SQL certifies only canonical writer identities (retired=$retired)") {
    withPredecessor { s =>
      val p=Mixed.profile.copy(space=EmbeddingSpace("alpha","immutable",768,false,"query: ","doc: ","cosine"))
      val source=Mixed.publications.head
      s.plant(List(source.copy(binding=p,projection=source.projection.copy(chunks=source.projection.chunks.take(1)),
        vectors=List(1d :: List.fill(p.space.dimensions-1)(0d)))))
      def writerText(space: EmbeddingSpace): String = if(!retired) space.json.noSpaces else
        Json.arr((Vector(Json.fromString("embedding-space-v1"),Json.fromString("b"*64))++space.json.asArray.get.tail)*).noSpaces
      val canonical=writerText(p.space); val slash=92.toChar.toString
      val variants=List("canonical" -> canonical,"leading space" -> (" "+canonical),
        "space after comma" -> canonical.replaceFirst(",",", "),"trailing newline" -> (canonical+"\n"),
        "unnecessary escape" -> canonical.replace("alpha",slash+"u0061lpha"),
        "decimal dimension" -> canonical.replace(",768,",",768.0,"),"exponent dimension" -> canonical.replace(",768,",",7.68e2,"))
        .map((label,text) => (label,canonical,text))
      val strings=List("quote" -> "\"","backslash" -> slash,"backspace" -> "\b","form feed" -> "\f","newline" -> "\n",
        "return" -> "\r","tab" -> "\t","unit separator" -> 31.toChar.toString,"delete" -> 127.toChar.toString,
        "C1" -> 143.toChar.toString,"letter" -> "é","astral" -> "🐴","line separator" -> 0x2028.toChar.toString,
        "NUL / literal escape / adjacent sentinels" -> (0.toChar.toString+slash+"u0000"+1.toChar+2.toChar+slash+0.toChar))
        .map { (label,value) => val text=writerText(p.space.copy(queryPrefix=value)); (label,text,text) }
      val del=writerText(p.space.copy(queryPrefix=127.toChar.toString))
      val rows=variants++strings:+(("literal DEL",del,del.replace(slash+"u007f",127.toChar.toString)))
      s.tx { c =>
        def stored()=one(c,"""SELECT p.descriptor,p.space,p.id,s.published FROM pony_retrieval_sources s
          JOIN pony_retrieval_generations g ON g.namespace=s.namespace AND g.id=s.published
          JOIN pony_retrieval_profiles p ON p.namespace=g.namespace AND p.id=g.profile AND p.space=g.space
          WHERE s.namespace=? AND s.id=?""",key(Mixed.namespace),key(source.projection.id))(r =>
          (r.getString(1),r.getString(2),r.getString(3),r.getString(4))).get
        def library(text: String,id: String): Boolean = {
          val doc=io.circe.parser.parse(text).fold(throw _,identity)
          try { EmbeddingSpace.verified(id,doc); true } catch { case e: RetrievalError if e.code=="unavailable" => false }
        }
        rows.foreach { (label,printed,text) =>
          val branch=c.setSavepoint()
          try {
            rekey(c,p,p.id,text)
            val before=stored(); val verified=library(before._1,before._2)
            val attempt=c.setSavepoint()
            val accepted=try { DirectAnnMigration(c); true } catch {
              case e: SQLException if e.getSQLState=="23514" => c.rollback(attempt); false
            }
            assertEquals(accepted,text==printed,label)
            val after=stored(); assertEquals(after,before,label)
            if(retired) {
              assert(!verified,label); assert(!library(after._1,after._2),label)
            } else assert(!accepted || verified,label)
            if(accepted) assertEquals(one(c,s"""SELECT count(*) FROM $chunks ch JOIN $Entries e ON e.namespace=ch.namespace AND e.id=ch.$EntryId
              WHERE ch.generation=? AND e.space=? AND e.profile=? AND vector_send(e.embedding)=vector_send(ch.embedding)""",
              before._4,before._2,before._3)(_.getLong(1)),Some(1L),label)
          } finally { c.rollback(branch); c.releaseSavepoint(branch) }
        }
      }
    }
  }}

  test("matching foreign checks on chunks and heads cannot authorize a lexical-backlog conversion") {
    DirectAnnFixture.withLexicalBacklog { s =>
      s.tx { c => List(chunks,"pony_retrieval_head_chunks").foreach { t =>
        exec(c,s"ALTER TABLE $t DROP CONSTRAINT ${t}_check, ADD CONSTRAINT ${t}_check CHECK(true) NOT VALID")
      }}
      val old=snapshot(s); val oldCheck=s.tx(check); config(s.upgrade())
      assertEquals(snapshot(s),old); assertEquals(s.tx(check),oldCheck)
      assert(!s.tx(c => one(c,s"SELECT EXISTS(SELECT FROM pg_attribute WHERE attrelid='$chunks'::regclass AND attname=?)",EntryId)(_.getBoolean(1)).get))
    }
  }

  test("registered JVM policy digests survive the database JSON encoder's control-character differences") {
    withPredecessor { s =>
      val policies=List("delete:"+127.toChar,"control:"+143.toChar,"quote:\" slash:\\" ,"line:\n unit:"+31.toChar,"astral:🐴")
      val ps=policies.zipWithIndex.map { (policy,i) =>
        val row=Mixed.publications.head
        row.copy(binding=row.binding.copy(policy=policy),projection=row.projection.copy(id=s"policy-$i"))
      }
      s.plant(ps)
      val digests=s.tx(c => rows(c,s"SELECT p.id,${DirectAnnMigration.policyDigestSql} FROM pony_retrieval_profiles p")(r => r.getString(1) -> r.getString(2)))
      assertEquals(digests.toSet,ps.map(p => p.binding.id -> p.binding.id).toSet)
      s.upgrade()
      val linked=s.tx(c => rows(c,s"SELECT DISTINCT e.profile FROM $chunks ch JOIN $Entries e ON e.namespace=ch.namespace AND e.id=ch.$EntryId")(_.getString(1)))
      assertEquals(linked.toSet,ps.map(_.binding.id).toSet)
    }
  }
  test("a damaged registry policy refuses before any schema change") {
    withPredecessor { s =>
      s.plantMixed(); s.tx(c => exec(c,"UPDATE pony_retrieval_profiles SET policy=? WHERE id=?",bytes("other"),Mixed.legacyProfile))
      val old=snapshot(s); config(s.upgrade()); assertEquals(snapshot(s),old)
    }
  }

  List[(String,Connection => Unit)](
    "renamed" -> (c => exec(c,s"ALTER TABLE $chunks RENAME CONSTRAINT ${check(c)._2} TO renamed_lex_check")),
    "additional" -> (c => exec(c,s"ALTER TABLE $chunks ADD CHECK (ordinal>=0)")),
    "wrong kind" -> (c => { val name=check(c)._2; exec(c,s"ALTER TABLE $chunks DROP CONSTRAINT $name, ADD CONSTRAINT $name UNIQUE(namespace,id,ordinal)") })
  ).foreach { (fault,change) => test(s"a $fault lexical constraint refuses before conversion") {
    withPredecessor { s =>
      s.tx(change); val old=snapshot(s)
      def columns=s.tx(c => rows(c,s"SELECT attname FROM pg_attribute WHERE attrelid='$chunks'::regclass ORDER BY attnum")(_.getString(1)))
      val held=columns; config(s.upgrade()); assertEquals(snapshot(s),old); assertEquals(columns,held)
    }
  }}

  test("the sweep returns only named entries without either kind of physical reference") {
    withPredecessor { s =>
      s.plantMixed(); manifest(s); s.upgrade()
      s.tx { c =>
        val ns=key(Mixed.namespace); val p=Mixed.profile
        def orphan(v: String): Long = one(c,s"""INSERT INTO $Entries(namespace,profile,space,digest,embedding)
          VALUES(?,?,?,sha256(vector_send(?::vector)),?::vector) RETURNING id""",ns,p.id,p.space.id,v,v)(_.getLong(1)).get
        val eligible=orphan("[1,2,3]"); val unnamed=orphan("[3,2,1]")
        val named=s"SELECT namespace,id AS $EntryId FROM $Entries WHERE id<>?"
        val swept=DirectAnnContracts.deletable(RetrievalPlan(s"$named UNION ALL $named",List(unnamed,unnamed)))
        assertEquals(rows(c,swept.sql,swept.args*)(r => r.getString(1) -> r.getLong(2)),List(ns -> eligible))
      }
    }
  }

  private def transactions(s: Store): RetrievalTransactions = new RetrievalTransactions {
    def transaction[A](work: Connection => A): IO[A]=IO.blocking(s.tx(work))
  }
  test("a pending lexical rebuild and the physical conversion commute, without admitting a bad lexical write") {
    def order(linksFirst: Boolean) = DirectAnnFixture.withLexicalBacklog { s =>
      val ns=Mixed.namespace; val p=Mixed.profile
      s.tx(ponygirls.auth.IndexingPreferenceSql.initialize)
      val idx=new PostgresRetrieval(ns,Some(p),PostgresBackend.service,ponygirls.auth.IndexingPolicy.defaults,SemanticScan.Exact)
      def reject()=fails("23514")(s.tx(c => exec(c,s"UPDATE $chunks SET lex_build=NULL")))
      def rebuild()=PostgresLexicalRebuild.atStartup(ns,transactions(s),reportEmpty=true)(_ => IO.unit).unsafeRunSync()
      def convert()={
        val prior=snapshot(s); val old=s.tx(check); reject(); s.upgrade(); reject(); val state=s.tx(check)
        assertEquals((state._2,state._3,state._4),(old._2,old._3,old._4)); if(!linksFirst) assertEquals(state._1,old._1)
        val after=snapshot(s); val fence=DirectAnnMutation.FenceTable
        assertEquals(after.rows.get(fence),Some(Set.empty[Json]))
        assertEquals(after.rows.updated(chunks,after.rows(chunks).map(beforeColumns))--Set(Entries,ledger,fence),prior.rows--Set(Entries,ledger))
      }
      if(linksFirst) { convert(); rebuild() } else { rebuild(); convert() }
      val state=s.tx(check)
      val pages=s.tx(c => List(RetrievalMode.Hybrid,RetrievalMode.Lexical).map { mode =>
        idx.search(c,LegacyCutoverCorpus.query("\"red the fox\"",mode),Option.when(mode==RetrievalMode.Hybrid)(LegacyCutoverCorpus.vector(p)))
      })
      assertEquals(pages.head.hits.map(h => h.id -> h.generation),List("A" -> LegacyCutoverCorpus.Generation))
      assertEquals(pages.last.hits.map(_.id),List("C")); (state._2,state._3,state._4,pages)
    }
    assertEquals(order(true),order(false))
  }

  private val waitBound=10.seconds
  private def result[A](t: FutureTask[A]): A=try t.get(waitBound.length,waitBound.unit) catch { case e: ExecutionException => throw e.getCause }
  private def backend(c: Connection): Int=one(c,"SELECT pg_backend_pid()")(_.getInt(1)).get
  /** Return only after PostgreSQL identifies the holder as blocking the migrating backend. */
  private def contender(s: Store,holder: Connection): (Int,FutureTask[Unit]) = {
    val peer=new CompletableFuture[Int]()
    val task=new FutureTask[Unit](() => s.tx { c =>
      exec(c,s"SET LOCAL statement_timeout='${waitBound.toMillis}ms'"); peer.complete(backend(c)); DirectAnnMigration(c)
    })
    val thread=new Thread(task,"direct-ann-upgrade"); thread.setDaemon(true); thread.start()
    val pid=peer.get(waitBound.length,waitBound.unit); val ahead=backend(holder); val deadline=waitBound.fromNow
    def blocked=one(holder,"SELECT ?=ANY(pg_blocking_pids(?))",ahead,pid)(_.getBoolean(1)).get
    var seen=blocked; while(!seen && !task.isDone && deadline.hasTimeLeft()) seen=blocked
    if(!seen && task.isDone) result(task)
    assert(seen); pid -> task
  }

  test("the upgrade reads the last committing physical writer after waiting on chunks") {
    withPredecessor { s =>
      s.plantMixed(); val revised="[0,1,1]"; val ns=key(Mixed.other)
      val (_,task)=s.tx { c => exec(c,s"UPDATE $chunks SET embedding=?::vector WHERE namespace=?",revised,ns); contender(s,c) }
      result(task)
      assertEquals(s.tx(c => rows(c,s"""SELECT vector_send(e.embedding)=vector_send(?::vector) FROM $chunks ch
        JOIN $Entries e ON e.namespace=ch.namespace AND e.id=ch.$EntryId WHERE ch.namespace=?""",revised,ns)(_.getBoolean(1))),List(true))
    }
  }
  test("an expired chunk lock wait leaves the schema, constraint and rows at the predecessor") {
    DirectAnnFixture.withLexicalBacklog { s =>
      val old=snapshot(s); val constraint=s.tx(check)
      s.tx { c => exec(c,s"LOCK TABLE $chunks IN ACCESS SHARE MODE")
        fails("55P03")(s.tx { writer => exec(writer,"SET LOCAL lock_timeout='150ms'"); DirectAnnMigration(writer) })
      }; assertEquals(snapshot(s),old); assertEquals(s.tx(check),constraint); s.upgrade()
    }
  }
  test("cancel during the update with the lexical check removed, then restart") {
    DirectAnnFixture.withLexicalBacklog { s =>
      // A test-only rendezvous inside the UPDATE, after DROP CONSTRAINT, before its first row version.
      val gate=UUID.randomUUID().getLeastSignificantBits
      s.tx { c => exec(c,s"""CREATE FUNCTION pause_link_update() RETURNS trigger LANGUAGE plpgsql AS $$$$ BEGIN
        PERFORM pg_advisory_xact_lock($gate); RETURN NEW; END $$$$"""); exec(c,s"CREATE TRIGGER pause_link BEFORE UPDATE ON $chunks FOR EACH ROW EXECUTE FUNCTION pause_link_update()") }
      val old=snapshot(s); val constraint=s.tx(check)
      s.tx { c => exec(c,"SELECT pg_advisory_xact_lock(?)",gate)
        val (pid,task)=contender(s,c); assert(one(c,"SELECT pg_cancel_backend(?)",pid)(_.getBoolean(1)).get); fails("57014")(result(task))
      }; assertEquals(snapshot(s),old); assertEquals(s.tx(check),constraint); s.upgrade()
    }
  }
  test("a disconnected migration rolls back, a committed migration survives reconnect and another start") {
    DirectAnnFixture.withLexicalBacklog { s =>
      val prior=snapshot(s); val constraint=s.tx(check)
      Using.resource(DriverManager.getConnection(PostgresBackend.url,"postgres","")) { c => c.setAutoCommit(false); s.prepare(c); DirectAnnMigration(c) }
      assertEquals(snapshot(s),prior); assertEquals(s.tx(check),constraint)
      s.upgrade(); val after=snapshot(s); assert(after!=prior); s.upgrade(); assertEquals(snapshot(s),after)
    }
  }

  test("reader and writer can use the linked fixture independently of the link-writing publisher") {
    withLinked { s => s.tx { c =>
      val ns=key(Mixed.namespace); val p=Mixed.profile
      val admitted=RetrievalPlan(s"""SELECT ch.namespace,ch.$EntryId FROM $chunks ch JOIN pony_retrieval_sources s
        ON s.namespace=ch.namespace AND s.id=ch.source_id AND s.published=ch.generation WHERE ch.source_id=?""",List(key("serving")))
      val scan=DirectAnnContracts.orderedEntries(ns,p,VectorText("[1,0,0]"),admitted,1L)
      val nearest=rows(c,scan.sql,scan.args*)(r => (r.getString("namespace"),r.getLong(EntryId),r.getLong("matches")))
      val stored=RetrievalPlan("SELECT ?::text AS namespace,?::int AS ref_key,?::text AS profile,?::text AS space,?::vector AS embedding",
        List(ns,5,p.id,p.space.id,VectorText("[1,0,0]")))
      DirectAnnContracts.intern(c,stored); val plan=DirectAnnContracts.verified(stored)
      val found=rows(c,plan.sql,plan.args*)(r => (r.getString("namespace"),r.getInt("ref_key"),r.getLong(EntryId)))
      assertEquals(nearest,List((ns,found.head._3,1L))); assertEquals(found.map(t => t._1 -> t._2),List(ns -> 5))
      val orphan=DirectAnnContracts.deletable(plan); assertEquals(rows(c,orphan.sql,orphan.args*)(_.getLong(EntryId)),Nil)
    }}
  }

  private val legacyDim=Mixed.profile.space.dimensions
  private def graphName(d: Int)=s"pony_retrieval_hnsw_d$d"
  private def graphCatalog(c: Connection,schemas: String*): List[List[String]] = rows(c,s"""SELECT n.nspname,idx.relname,idx.oid,
    idx.relkind,pg_get_indexdef(i.indexrelid),i.indisvalid,i.indisready,i.indislive,idx.reloptions::text
    FROM pg_class idx JOIN pg_namespace n ON n.oid=idx.relnamespace LEFT JOIN pg_index i ON i.indexrelid=idx.oid
    WHERE n.nspname IN (${schemas.map(_ => "?").mkString(",")}) AND (i.indexrelid IS NOT NULL OR starts_with(idx.relname::text,'pony_retrieval_hnsw_d'))
    ORDER BY n.nspname,idx.relname""",schemas*)(r => (1 to 9).map(r.getString).toList)

  test("retirement recognizes an unused dimension and leaves Manifest and other schemas' indexes untouched") {
    withPredecessor { s =>
      s.plantMixed()
      val second=DirectAnnFixture.Window.profile
      val other=s"${s.schema}_shadow"
      s.tx { c =>
        LegacyCutoverCorpus.registerProfile(c,key("unused"),second)
        exec(c,"DELETE FROM pony_retrieval_profiles WHERE namespace=?",key("unused"))
        exec(c,ManifestAnnIndex.createSql(legacyDim)); exec(c,s"CREATE SCHEMA $other")
        exec(c,s"CREATE TABLE $other.unrelated(id integer)")
        exec(c,s"CREATE INDEX ${graphName(legacyDim)} ON $other.unrelated(id)")
      }
      try {
        val before=s.tx(c => graphCatalog(c,s.schema,other))
        val retired=Set(graphName(legacyDim),graphName(second.space.dimensions))
        val removable=before.filter(r => r.head==s.schema && retired(r(1)))
        assertEquals(removable.map(_(1)).toSet,retired)
        s.tx { c => exec(c,s"SET LOCAL search_path TO ${s.schema},$other,public"); exec(c,"SET LOCAL quote_all_identifiers=on"); DirectAnnMigration(c) }
        val after=s.tx(c => graphCatalog(c,s.schema,other))
        val predecessorObjects=before.map(_(2)).toSet
        assertEquals(after.filter(r => predecessorObjects(r(2))),before.filterNot(removable.toSet))
        assert(!after.exists(r => r.head==s.schema && retired(r(1))))
        s.upgrade(); assertEquals(s.tx(c => graphCatalog(c,s.schema,other)),after)
      } finally s.tx { c => exec(c,s"DROP SCHEMA $other CASCADE"); () }
    }
  }

  List(
    "table with the reserved name" -> "CREATE TABLE NAME(id integer)",
    "wrong parent" -> "CREATE INDEX NAME ON pony_retrieval_sources(id)",
    "wrong opclass" -> s"CREATE INDEX NAME ON $chunks USING hnsw ((l2_normalize(embedding)::halfvec($legacyDim)) halfvec_l2_ops) WHERE vector_dims(embedding)=$legacyDim",
    "options" -> s"CREATE INDEX NAME ON $chunks USING hnsw ((l2_normalize(embedding)::halfvec($legacyDim)) halfvec_cosine_ops) WITH (m=8) WHERE vector_dims(embedding)=$legacyDim",
    "lookalike function" -> s"CREATE INDEX NAME ON $chunks USING hnsw ((l2_normalize(embedding)::halfvec($legacyDim)) halfvec_cosine_ops) WHERE vector_dims(embedding)=$legacyDim"
  ).foreach { (kind,replacement) => test(s"refuse graph $kind without collateral retirement") {
    withPredecessor { s =>
      s.plantMixed()
      val authentic=Mixed.profile.copy(space=Mixed.profile.space.copy(dimensions=legacyDim-1))
      s.tx { c =>
        LegacyCutoverCorpus.registerProfile(c,key("unused"),authentic)
        exec(c,s"DROP INDEX ${graphName(legacyDim)}")
        if(kind=="lookalike function") exec(c,"""CREATE FUNCTION l2_normalize(public.vector) RETURNS public.vector
          LANGUAGE sql IMMUTABLE STRICT AS 'SELECT public.l2_normalize($1)'""")
        exec(c,replacement.replace("NAME",graphName(legacyDim)))
      }
      val prior=snapshot(s); val catalog=s.tx(c => graphCatalog(c,s.schema))
      config(s.upgrade()); assertEquals(snapshot(s),prior); assertEquals(s.tx(c => graphCatalog(c,s.schema)),catalog)
    }
  }}

  test("retirement refuses a later graph whose options change after enumeration") {
    withPredecessor { s =>
      s.plantMixed()
      val second=DirectAnnFixture.Window.profile
      val firstName=s"${s.schema}.${graphName(legacyDim)}"
      val secondName=s"${s.schema}.${graphName(second.space.dimensions)}"
      val hook=s"${s.schema}_after_drop"
      s.tx { c =>
        LegacyCutoverCorpus.registerProfile(c,key("unused"),second)
        exec(c,s"""CREATE FUNCTION $hook() RETURNS event_trigger LANGUAGE plpgsql AS $$$$ BEGIN
          IF TG_TAG='DROP INDEX' AND to_regclass('$firstName') IS NULL AND to_regclass('$secondName') IS NOT NULL THEN
            ALTER INDEX $secondName SET (m=8);
          END IF;
        END $$$$""")
        exec(c,s"CREATE EVENT TRIGGER $hook ON ddl_command_end EXECUTE FUNCTION $hook()")
      }
      try {
        val prior=snapshot(s); val catalog=s.tx(c => graphCatalog(c,s.schema))
        config(s.upgrade())
        assertEquals(snapshot(s),prior); assertEquals(s.tx(c => graphCatalog(c,s.schema)),catalog)
      } finally s.tx(c => exec(c,s"DROP EVENT TRIGGER $hook"))
      s.upgrade()
      assert(!s.tx(c => graphCatalog(c,s.schema)).exists(r => Set(graphName(legacyDim),graphName(second.space.dimensions))(r(1))))
    }
  }

  test("retirement waits for a concurrent options change on the index, then authenticates again") {
    withPredecessor { s =>
      s.plantMixed()
      val graph=graphName(legacyDim)
      val prior=snapshot(s)
      val task=s.tx { holder =>
        exec(holder,s"ALTER INDEX $graph SET (m=8)")
        val (pid,migration)=contender(s,holder)
        assert(one(holder,s"""SELECT EXISTS(SELECT FROM pg_locks WHERE pid=? AND relation='$graph'::regclass AND NOT granted)
          AND EXISTS(SELECT FROM pg_locks WHERE pid=? AND relation='$chunks'::regclass AND mode='AccessExclusiveLock' AND granted)""",
          pid,pid)(_.getBoolean(1)).contains(true))
        migration
      }
      config(result(task)); assertEquals(snapshot(s),prior)
      assert(s.tx(c => graphCatalog(c,s.schema)).exists(r => r(1)==graph && Option(r(8)).exists(_.contains("m=8"))))
    }
  }

  /** Keep the server warnings of a migration statement before the adapter closes it, even on failure. */
  private def captureStatementWarnings(c: Connection)(record: SQLWarning => Unit): Connection = {
    def invoke(target: AnyRef,method: Method,args: Array[AnyRef]): AnyRef =
      try method.invoke(target,Option(args).getOrElse(Array.empty[AnyRef])*)
      catch { case e: InvocationTargetException => throw e.getCause }
    Proxy.newProxyInstance(getClass.getClassLoader,Array(classOf[Connection]),(_,method,args) => {
      val result=invoke(c,method,args)
      if(method.getName!="createStatement") result else {
        val statement=result.asInstanceOf[Statement]
        Proxy.newProxyInstance(getClass.getClassLoader,Array(classOf[Statement]),(_,method,args) => {
          if(method.getName=="close") {
            try Iterator.unfold(Option(statement.getWarnings))(_.map(w => w -> Option(w.getNextWarning))).foreach(record)
            finally statement.close()
            null
          } else invoke(statement,method,args)
        })
      }
    }).asInstanceOf[Connection]
  }

  test("an active concurrent builder blocks retirement; its abandoned authenticated index is recoverable") {
    withPredecessor { s =>
      s.plantMixed()
      val g=graphName(legacyDim)
      s.tx(c => exec(c,s"DROP INDEX $g"))
      val peer=new CompletableFuture[Int]()
      val task=new FutureTask[Unit](() => Using.resource(DriverManager.getConnection(PostgresBackend.url,"postgres","")) { c =>
        exec(c,s"SET search_path TO ${s.schema},public"); peer.complete(backend(c))
        exec(c,s"""CREATE INDEX CONCURRENTLY $g ON $chunks USING hnsw ((l2_normalize(embedding)::halfvec($legacyDim)) halfvec_cosine_ops)
          WHERE vector_dims(embedding)=$legacyDim"""); ()
      })
      atIsolation(s,Connection.TRANSACTION_REPEATABLE_READ) { holder =>
        val blocker=backend(holder)
        assert(one(holder,"SELECT pg_current_snapshot()::text")(_.getString(1)).nonEmpty)
        assert(one(holder,s"SELECT NOT EXISTS(SELECT FROM pg_locks WHERE pid=? AND relation='$chunks'::regclass)",blocker)(_.getBoolean(1)).contains(true))
        val thread=new Thread(task,"predecessor-concurrent-index-builder"); thread.setDaemon(true); thread.start()
        val builder=peer.get(waitBound.length,waitBound.unit)
        s.tx { c =>
          val until=waitBound.fromNow
          def blocked(): Boolean=one(c,"""SELECT ?=ANY(pg_blocking_pids(?)) AND EXISTS (SELECT FROM pg_stat_progress_create_index
            WHERE pid=? AND phase='waiting for old snapshots')""",blocker,builder,builder)(_.getBoolean(1)).get
          var seen=blocked()
          while(!seen && !task.isDone && until.hasTimeLeft()) { exec(c,"SELECT pg_stat_clear_snapshot()"); seen=blocked() }
          if(task.isDone) result(task)
          assert(seen)
          try {
            val (table,database)=one(c,s"""SELECT '$chunks'::regclass::oid::bigint,oid::bigint FROM pg_database
              WHERE datname=current_database()""")(r => (r.getLong(1),r.getLong(2))).get
            def chunkLockHolders(): Set[Int]=rows(c,"""SELECT pid FROM pg_locks WHERE locktype='relation'
              AND relation=?::oid AND database=?::oid AND granted""",table,database)(_.getInt(1)).toSet
            // The held old snapshot keeps the builder here, retaining the only granted lock on the chunks.
            assertEquals(chunkLockHolders(),Set(builder))
            val waiting=Vector.newBuilder[String]
            val starting=new CompletableFuture[Int]()
            val upgrade=new FutureTask[Unit](() => s.tx { migrator =>
              // The fixture's default deadlock_timeout (1 s) emits the wait notice before the lock timeout (2 s).
              exec(migrator,"SET LOCAL lock_timeout='2s'")
              exec(migrator,"SET LOCAL log_lock_waits=on")
              exec(migrator,"SET LOCAL client_min_messages=log")
              starting.complete(backend(migrator))
              DirectAnnMigration(captureStatementWarnings(migrator) {
                case warning: PSQLWarning => waiting += warning.getServerErrorMessage.getMessage; ()
                case _ => ()
              })
            })
            val starter=new Thread(upgrade,"direct-ann-behind-index-builder"); starter.setDaemon(true); starter.start()
            val migrator=starting.get(waitBound.length,waitBound.unit)
            fails("55P03")(result(upgrade))
            val notices=waiting.result()
            val chunkWait=s"process $migrator still waiting for AccessExclusiveLock on relation $table of database $database after "
            assert(notices.exists(_.startsWith(chunkWait)),s"missing chunk lock wait: $notices")
            assertEquals(chunkLockHolders(),Set(builder))
          } finally if(!task.isDone) assert(one(c,"SELECT pg_cancel_backend(?)",builder)(_.getBoolean(1)).contains(true))
          fails("57014")(result(task))
        }
      }
      val prior=snapshot(s); val abandoned=s.tx(c => graphCatalog(c,s.schema)).find(_(1)==g).get
      assertEquals(abandoned.drop(5).take(3),List("f","t","t"))
      s.upgrade()
      assert(!s.tx(c => graphCatalog(c,s.schema)).exists(_(1)==g))
      val after=snapshot(s)
      assertEquals(after.rows(SchemaSnapshot.SourcesTable),prior.rows(SchemaSnapshot.SourcesTable))
      s.upgrade(); assertEquals(snapshot(s),after)
    }
  }
}
