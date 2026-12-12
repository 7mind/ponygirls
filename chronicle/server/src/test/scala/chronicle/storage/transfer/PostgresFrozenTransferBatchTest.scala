package chronicle.storage.transfer

import cats.effect.unsafe.implicits.global
import chronicle.{Fixtures as PgFixtures, *}
import io.circe.{Json, JsonObject}
import java.sql.ResultSet
import java.util.UUID
import Manifest.*
import PostgresFrozenTransferRead.*
import PostgresFrozenTransferBatch.{Admission as BatchAdmission,*}
import PostgresTransferBlockSeam.*
import PostgresTransferFence.ReadSession
import PostgresTransferFenceFixture.*

final class PostgresFrozenTransferBatchTest extends munit.FunSuite {
  private val kind = Kind.Passage
  private val first = new UUID(0,1)
  private val second = new UUID(0,2)
  private def uuidAt(i: Int) = new UUID(0,i.toLong+100)
  private case class Pos(parent: UUID, ordinal: Int, id: UUID)
  private val rows = Vector(Pos(first,0,uuidAt(0)),Pos(first,1,uuidAt(1)),Pos(second,1,uuidAt(2)))
  private def summary(p: Pos) = (if (p.id == rows.head.id) "a" else "z") * (BlockBytes+p.id.getLeastSignificantBits.toInt)
  private def expected(p: Pos): Record = {
    val bytes = utf8(summary(p))
    Record.Passage(p.parent,p.ordinal,p.id,Value.Blocked(ValueForm.Opaque,ValueRef(bytes.size,Digest.hash(bytes))),Value.SemanticJson(Json.Null),1)
  }
  private def fixture(mutate: (PostgresTransferFenceFixture.Fixture,Pos) => Unit)(use: (PostgresTransferFenceFixture.Fixture,Frozen) => Unit): Unit = owned { f =>
    f.db.initialize()
    val seed = new PostgresArchive(f.db,f.config).ingest("a",PgFixtures.snapshot())
    f.db.transaction { c =>
      for (parent <- Vector(first,second)) Sql.exec(c,"INSERT INTO ch_generations(id,session_id,revision,profile,passage_format) VALUES (?,?,?,?,'ContextAwareProblems')",parent,seed.sessionId,seed.revision,f.db.profiles.preferred.profile)
      for (p <- rows) {
        Sql.exec(c,"INSERT INTO ch_chunks(id,generation,ordinal,value) VALUES (?,?,?,'null')",p.id,p.parent,p.ordinal)
        Sql.exec(c,"INSERT INTO ch_problem_passages(generation,ordinal,id,initial_summary,value,span_count) VALUES (?,?,?,?,'null',1)",p.parent,p.ordinal,p.id,summary(p))
        Sql.exec(c,"INSERT INTO ch_problem_spans(generation,passage_id,ordinal,message_id,message_position,start_byte,end_byte) VALUES (?,?,0,?,0,0,1)",p.parent,p.id,p.id.toString)
      }
    }
    mutate(f,rows(1)); use(f,current(f.db).freeze(request()).unsafeRunSync())
  }
  private val unchanged: (PostgresTransferFenceFixture.Fixture,Pos) => Unit = (_,_) => ()
  private val capacity = Charge(NativeBytes,NativeBytes,Runtime.getRuntime.maxMemory()/4)

  /** A bounded join of two real native identities, deliberately separate from the product reader:
    * the chunk prefix obligates one passage at its origin/ordinal with the same planted UUID;
    * a native piece link is optional. No joins or payload columns participate in prefix selection. */
  private class Queries(explain: Boolean) extends BatchQueries[Pos,UUID] {
    var fetched = Vector.empty[Pos]
    var singletons = Vector.empty[Pos]
    private def run[A](s: ReadSession,q: Query,visitBound: Int)(decode: ResultSet => A): Vector[A] = {
      if (explain) {
        val raw = Sql.one(s.connection,"EXPLAIN (ANALYZE, BUFFERS, FORMAT JSON) "+q.sql,q.args*)(_.getString(1)).get
        val plan = io.circe.parser.parse(raw).toOption.get.asArray.get.head.hcursor.downField("Plan").focus.get
        def nodes(p: Json): Vector[JsonObject] = Vector(p.asObject.get) ++ p.hcursor.get[Vector[Json]]("Plans").getOrElse(Vector.empty).flatMap(nodes)
        val ns = nodes(plan)
        val scans = ns.filter(_("Relation Name").nonEmpty)
        val visits = scans.map { n =>
          def count(k: String) = n(k).flatMap(_.asNumber).flatMap(_.toLong).getOrElse(0L)
          count("Actual Loops")*(count("Actual Rows")+count("Rows Removed by Filter")+count("Rows Removed by Index Recheck"))
        }.sum
        assert(scans.nonEmpty && scans.forall(_("Index Name").nonEmpty) && !ns.exists(_("Node Type").flatMap(_.asString).contains("Sort")),plan.noSpaces)
        assert(visits <= visitBound,plan.noSpaces)
        println(s"batch plan visits=$visits bound=$visitBound ${plan.noSpaces}")
      }
      Sql.rows(s.connection,q.sql,q.args*)(decode).toVector
    }
    private def pos(r: ResultSet) = Pos(r.getObject(1,classOf[UUID]),r.getInt(2),r.getObject(3,classOf[UUID]))
    def layout(s: ReadSession): Unit = {
      PostgresFrozenTransferPublicationSql.requireNative(s,Kind.Piece)
      requireOrders(s,Vector(Ordered("ch_problem_passages",Vector("generation","ordinal")),Ordered("ch_problem_passages",Vector("generation","id")),Ordered("ch_problem_spans",Vector("generation","passage_id","ordinal")),Ordered("ch_problem_pieces",Vector("generation","chunk_id"))))
    }
    def positionKey(p: Pos) = Key(kind,Vector(Part.Id(p.parent),Part.Num(p.ordinal),Part.Id(p.id)))
    def resolve(s: ReadSession,k: Key): Option[Pos] = k.parts match {
      case Vector(Part.Id(g),Part.Num(n),Part.Id(_)) =>
        val all = run(s,Query(s"SELECT generation,ordinal,id FROM ONLY ${s.table("ch_chunks")} WHERE generation=? AND ordinal=? LIMIT 2",Seq(g,n)),2)(pos)
        requireRead(all.size <= 1,Refusal.InvalidDensity,kind); all.headOption
      case _ => None
    }
    def seek(s: ReadSession, prior: Option[Pos], limit: Int): Vector[Pos] = {
      val tail = prior.fold("")(_ => "WHERE (generation,ordinal) > (?,?)")
      val args = prior.toVector.flatMap(p => Vector[Sql.Param](p.parent,p.ordinal)) :+ limit
      run(s,Query(s"SELECT generation,ordinal,id FROM ONLY ${s.table("ch_chunks")} $tail ORDER BY generation,ordinal LIMIT ?",args),limit)(pos)
    }
    def tied(left: Pos,right: Pos) = left.parent == right.parent && left.ordinal == right.ordinal
    def workspace(slots: Int) = Charge(slots*256L,slots*256L,slots*512L)
    def admitSingletonProbe(s: ReadSession, required: Charge): Unit =
      requireRead(required.native <= NativeBytes && required.backend <= NativeBytes,Refusal.Limit,kind)
    def sizes(s: ReadSession, ps: Vector[Pos]): Vector[Candidate[Pos,UUID]] = ps.map { p =>
      val matches = run(s,Query(s"SELECT id,octet_length(initial_summary) FROM ONLY ${s.table("ch_problem_passages")} WHERE generation=? AND ordinal=? LIMIT 2",Seq(p.parent,p.ordinal)),2)(r => r.getObject(1,classOf[UUID]) -> r.getLong(2))
      val spans = run(s,Query(s"SELECT CASE WHEN octet_length(message_id)=? THEN message_id::uuid END FROM ONLY ${s.table("ch_problem_spans")} WHERE generation=? AND passage_id=? ORDER BY ordinal LIMIT 2",Seq(p.id.toString.length,p.parent,p.id)),2)(_.getObject(1,classOf[UUID]))
      val link = run(s,Query(s"SELECT chunk_id FROM ONLY ${s.table("ch_problem_pieces")} WHERE generation=? AND chunk_id=? LIMIT 2",Seq(p.parent,p.id)),2)(_.getObject(1,classOf[UUID]))
      def evidence(ids: Vector[UUID]): Matches[UUID] = ids match {
        case Vector() => Matches.Zero
        case Vector(id) => Matches.One(id)
        case _ => Matches.Multiple
      }
      val length = matches.headOption.fold(0L)(_._2)
      Candidate(p,Charge(length,2*length+256,32*length+1024),Vector(Obligation(p.id,true,evidence(matches.map(_._1))),Obligation(p.id,true,evidence(spans)),Obligation(p.id,false,evidence(link))))
    }
    def singleton(s: ReadSession, first: Candidate[Pos,UUID], work: Charge): Charge = {
      val actual = sizes(s,Vector(first.position)).head.charge
      requireRead(actual.native <= NativeBytes-work.native && actual.backend <= NativeBytes-work.backend,Refusal.Limit,kind)
      PostgresTransferFrozenBudget.reserve(kind,actual.scratch+work.scratch)
      singletons :+= first.position
      Charge(actual.native+work.native,actual.backend+work.backend,actual.scratch+work.scratch)
    }
    def load(s: ReadSession,admitted: BatchAdmission[Pos,UUID]): Vector[(Pos,Record,Vector[PreparedField])] = {
      val ps = admitted match {
        case BatchAdmission.Prefix(rows) => rows.map(_.position)
        case BatchAdmission.Singleton(first) => Vector(first.position)
      }
      ps.flatMap { p =>
        run(s,Query(s"SELECT generation,ordinal,id,initial_summary,span_count FROM ONLY ${s.table("ch_problem_passages")} WHERE generation=? AND id=?",Seq(p.parent,p.id)),1) { r =>
          val found = pos(r); fetched :+= found
          val bytes = utf8(r.getString(4)); val ref = ValueRef(bytes.size,Digest.hash(bytes))
          val value = Value.Blocked(ValueForm.Opaque,ref)
          val data = Record.Passage(found.parent,found.ordinal,found.id,value,Value.SemanticJson(Json.Null),r.getLong(5))
          val entry = Entry(key(data),ValueField.Summary,ValueForm.Opaque,ref,Locator(Vector(Coordinate.Id(found.parent),Coordinate.Id(found.id))))
          (found,data,Vector(PreparedField(entry,Grid.Raw)))
        }
      }
    }
  }
  private def read(fence: PostgresTransferFence, f: Frozen, q: Queries, cap: Charge, b: Bounds, after: Option[Cursor]) =
    fence.readFrozen(f)(s => batchPage(s,f,kind,after,b,cap,q)).unsafeRunSync()
  private val page = Bounds(2,Bounds.Production.bytes)

  test("native and framed cuts keep only the consumed fields; reopen finds the withheld row exactly once") {
    fixture(unchanged) { (f,w) =>
      val expectedRows = rows.map(expected)
      for (frameCut <- Vector(false,true)) {
        val b = if (frameCut) Bounds(2,encode(expectedRows.head).size) else page
        val cap = if (frameCut) capacity else capacity.copy(native=2L*BlockBytes)
        val q = new Queries(true)
        val (first,progress) = read(current(f.db),w,q,cap,b,None)
        assertEquals(first.read.page.records,expectedRows.take(1))
        assertEquals(q.fetched,rows.take(if (frameCut) 2 else 1))
        assertEquals(progress.through,rows.headOption)
        assertEquals(first.fields.map(_.entry.ref),expectedRows.take(1).flatMap(values).collect { case (_,Value.Blocked(_,r)) => r })
        f.reopened { fresh =>
          val (rest,last) = read(fresh,w,new Queries(true),capacity,page,first.read.page.next)
          assertEquals(rest.read.page.records,expectedRows.tail); assert(last.exhausted)
          assertEquals(last.through,rows.lastOption); assert(last.emitted.isEmpty,"a final page emitted no continuation")
          assertEquals(rest.fields.map(_.entry.parent),expectedRows.tail.map(key))
        }
      }
    }
  }
  test("an unfit first candidate takes checked singleton admission or refuses without progress") {
    fixture(unchanged) { (f,w) =>
      val q = new Queries(false); val cap = capacity.copy(native=BlockBytes/2)
      assertEquals(read(current(f.db),w,q,cap,page,None)._1.read.page.records,Vector(expected(rows.head)))
      assertEquals(q.singletons,rows.take(1)); assertEquals(q.fetched,rows.take(1))
      val tooSmall = Bounds(1,encode(expected(rows.head)).size-1)
      assertEquals(intercept[TransferFailure](read(current(f.db),w,q,cap,tooSmall,None)).code,Refusal.Limit)
    }
  }
  test("a wide probe exceeding a soft page allowance does not exclude a legal singleton") {
    fixture(unchanged) { (f,w) =>
      for (cap <- Vector(capacity.copy(native=512),capacity.copy(native=1))) {
        val q = new Queries(false)
        val (p,progress) = read(current(f.db),w,q,cap,Bounds.Production,None)
        assertEquals(p.read.page.records,Vector(expected(rows.head))); assert(!progress.exhausted)
        assertEquals(q.fetched,rows.take(1))
      }
    }
  }
  test("widening the native probe cannot spend the legal first passage's singleton allowance") {
    val p = rows.head
    val length = 4*BlockBytes-512
    val ref = ValueRef(length.toLong,Digest.hash(utf8("q"*length)))
    val expectedRow = Record.Passage(p.parent,p.ordinal,p.id,Value.Blocked(ValueForm.Opaque,ref),Value.SemanticJson(Json.Null),1)
    val field = PreparedField(Entry(key(expectedRow),ValueField.Summary,ValueForm.Opaque,ref,Locator(Vector(Coordinate.Id(p.parent),Coordinate.Id(p.id)))),Grid.Raw)
    fixture((f,_) => f.db.transaction(c => { Sql.exec(c,"UPDATE ch_problem_passages SET initial_summary=repeat('q',?::int) WHERE generation=? AND id=?",length,p.parent,p.id); () })) { (f,w) =>
      for (bounds <- Vector(Bounds(1,Bounds.Production.bytes),Bounds.Production)) {
        val q = new Queries(false)
        val (got,progress) = read(current(f.db),w,q,capacity,bounds,None)
        assertEquals(got.read.page.records,Vector(expectedRow)); assertEquals(got.fields,Vector(field))
        assertEquals(q.fetched,Vector(p)); assertEquals(progress.through,Some(p)); assert(!progress.exhausted)
      }
    }
  }
  test("a singleton outside independent raw admission refuses before fetching its payload") {
    fixture((f,_) => f.db.transaction(c => { Sql.exec(c,"UPDATE ch_problem_passages SET initial_summary=repeat('x',?::int) WHERE id=?",NativeBytes.toInt+1,rows.head.id); () })) { (f,w) =>
      val q = new Queries(false)
      assertEquals(intercept[TransferFailure](read(current(f.db),w,q,capacity,page,None)).code,Refusal.Limit)
      assert(q.fetched.isEmpty)
    }
  }
  test("late and sparse seeks and joined point reads stay bounded as the preceding population grows") {
    for (n <- Vector(8,2048)) fixture((f,_) => f.db.transaction { c =>
      val earlier = new UUID(0,0)
      Sql.exec(c,"INSERT INTO ch_generations(id,session_id,revision,profile,passage_format) SELECT ?,session_id,revision,profile,passage_format FROM ch_generations WHERE id=?",earlier,first)
      Sql.exec(c,"INSERT INTO ch_chunks(id,generation,ordinal,value) SELECT gen_random_uuid(),?,i,'null' FROM generate_series(1,?::int) i",earlier,n)
      // The late chunk has no optional link, but its own generation has many. A scan by
      // generation alone must now reject those rows to prove absence.
      val late = rows.last
      Sql.exec(c,"INSERT INTO ch_chunks(id,generation,ordinal,value) SELECT gen_random_uuid(),?,?::int+i,'null' FROM generate_series(1,?::int) i",late.parent,late.ordinal,n)
      Sql.exec(c,"INSERT INTO ch_problem_pieces(generation,chunk_id,passage_ordinal,piece_ordinal) SELECT generation,id,?,ordinal FROM ch_chunks WHERE generation=? AND ordinal>?",late.ordinal,late.parent,late.ordinal)
      ()
    }) { (f,w) =>
      val q = new Queries(true)
      val after = Cursor(kind,ExportWitness.Source(w).snapshot,CursorPosition.Keyset(q.positionKey(rows.head)))
      assertEquals(read(current(f.db),w,q,capacity,page,Some(after))._1.read.page.records,rows.tail.map(expected))
    }
  }
  test("a tie in the sentinel slot refuses before emitting either ordinal") {
    fixture((f,p) => f.db.transaction(c => { Sql.exec(c,"INSERT INTO ch_chunks(id,generation,ordinal,value) VALUES(?,?,?,'null')",uuid(),p.parent,p.ordinal); () })) { (f,w) =>
      val q = new Queries(true)
      assertEquals(intercept[TransferFailure](read(current(f.db),w,q,capacity,page,None)).code,Refusal.InvalidDensity)
      assert(q.fetched.isEmpty)
    }
  }
  test("missing mandatory match and equal-count substituted identity are not native exhaustion") {
    for (absent <- Vector(true,false)) fixture((f,p) => f.db.transaction { c =>
      if (absent) Sql.exec(c,"DELETE FROM ch_problem_spans WHERE generation=? AND passage_id=?",p.parent,p.id)
      else Sql.exec(c,"UPDATE ch_problem_spans SET message_id=? WHERE generation=? AND passage_id=?",uuid().toString,p.parent,p.id)
      ()
    }) { (f,w) =>
      val q = new Queries(true)
      assertEquals(intercept[TransferFailure](read(current(f.db),w,q,capacity,page,None)).code,if (absent) Refusal.MissingLink else Refusal.ManifestMismatch)
      assert(q.fetched.isEmpty)
    }
  }
  test("doubling A's obligation and dropping B's is not a two-row match") {
    fixture((f,b) => f.db.transaction { c =>
      val a = rows.head
      Sql.exec(c,"DELETE FROM ch_problem_spans WHERE generation=? AND passage_id=?",b.parent,b.id)
      Sql.exec(c,"INSERT INTO ch_problem_spans(generation,passage_id,ordinal,message_id,message_position,start_byte,end_byte) VALUES (?,?,1,?,0,0,1)",a.parent,a.id,a.id.toString)
      ()
    }) { (f,w) =>
      val q = new Queries(true)
      assertEquals(intercept[TransferFailure](read(current(f.db),w,q,capacity,page,None)).code,Refusal.Duplicate)
      assert(q.fetched.isEmpty)
    }
  }
  test("resume verifies the UUID even at the last ordinal, and empty reads still observe cancellation") {
    fixture(unchanged) { (f,w) =>
      val fence = current(f.db); val q = new Queries(true)
      def at(p: Pos) = Some(Cursor(kind,ExportWitness.Source(w).snapshot,CursorPosition.Keyset(q.positionKey(p))))
      assertEquals(read(fence,w,q,capacity,page,at(rows(1)))._1.read.page.records,Vector(expected(rows.last)))
      assertEquals(intercept[TransferFailure](read(fence,w,q,capacity,page,at(rows.last.copy(id=uuid())))).code,Refusal.InvalidCursor)
      val (_,progress) = read(fence,w,q,capacity,page,at(rows.last)); assert(progress.exhausted && progress.through.isEmpty)
      fence.beginCancel(w.request.id).unsafeRunSync()
      assertEquals(intercept[TransferFailure](read(fence,w,q,capacity,page,at(rows.last))).code,Refusal.SourceChanged)
    }
  }
}
