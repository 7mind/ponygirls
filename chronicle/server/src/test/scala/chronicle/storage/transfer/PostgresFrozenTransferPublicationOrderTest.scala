package chronicle.storage.transfer

import chronicle.{Database,IndexProfileCatalog,PostgresArchive,PostgresFrozenTransferPublication,PostgresFrozenTransferPublicationOrder,PostgresTransferDatumRenderer,PostgresTransferFence,PostgresTransferOrderDirectory,Sql,Wire}
import chronicle.PostgresFrozenTransferRead.Query
import chronicle.api.PassageFormat
import chronicle.PostgresTransferBlockSeam.Coordinate
import chronicle.PostgresTransferOrderSeam.*
import chronicle.storage.transfer.Manifest.*
import io.circe.Json
import java.nio.file.Path
import java.sql.Connection
import java.util.UUID
import scala.util.Using

final class PostgresFrozenTransferPublicationOrderTest extends munit.FunSuite {
  import PostgresTransferFenceFixture.*
  import PostgresTransferPublicationOrderMeasurement.{Meter,kinds,open,plantChunk,plantGeneration,run,seed,temporary}

  private val piece = Kind.Piece
  private def gen(n: Int): UUID = new UUID(0,n.toLong)
  private def address(ids: UUID*): Address = Address(ids.map[Component](Coordinate.Id(_)).toVector,None)
  private def partial(origin: UUID,ordinal: Int,id: Option[UUID]): Frontier.At =
    Frontier.At(0,Address(Vector[Component](Coordinate.Id(origin),Coordinate.Number(ordinal)) ++ id.map(Coordinate.Id(_)),None),None,None)
  private def parent(kind: Kind,ids: UUID*): Entry = {
    val suffix = kind match {
      case Kind.Piece => Vector(ChildColumn.Number,ChildColumn.Id)
      case Kind.PieceLink => Vector(ChildColumn.Id)
      case Kind.Span => Vector(ChildColumn.Number)
      case _ => fail(s"unexpected fixture kind $kind")
    }
    Entry(Span.Parent(Identity.Fixed(kind,ids.map[FixedPart](Part.Id(_)).toVector),suffix),address(ids*))
  }
  private def refuse(code: Refusal)(act: => Any): Unit = assertEquals(intercept[TransferFailure](act).code,code)
  private def withVolume[A](path: Path, fence: PostgresTransferFence, f: Frozen,
    factory: Factory = PostgresTransferOrderDirectory)(use: CombinedDirectory => A): A =
    Using.resource(factory.open(path,f,Set(Kind.Profile),kinds.toSet)) { d => open(d,fence,f); use(d) }
  private def walk(fence: PostgresTransferFence,f: Frozen,index: Index,k: Kind,comparison: Boolean): Unit = {
    val order = new PostgresFrozenTransferPublicationOrder(index)
    var done = false; var units = 0
    while (!done) {
      done = run(fence.readFrozen(f)(s => if (comparison) order.compare(s,f,k) else order.prepare(s,f,k)))
      units += 1
      assert(units < 1024,"fixture order walk did not terminate")
    }
  }
  private def checked[A](d: CombinedDirectory,fence: PostgresTransferFence,f: Frozen,k: Kind)(use: Partition => A): A =
    run(fence.readFrozen(f)(s => use(new PostgresFrozenTransferPublicationOrder(d.order).partition(s,f,k))))
  private def parentKey(e: Entry): Key = e.span match {
    case Span.Parent(Identity.Fixed(k,parts),_) => Key(k,parts)
    case _ => fail("not a parent")
  }
  private def longOrigin(c: Connection,published: UUID,origin: UUID): Unit = {
    plantGeneration(c,origin,published,false)
    Sql.exec(c,"""INSERT INTO ch_chunks(id,generation,ordinal,value)
      SELECT pg_catalog.lpad(pg_catalog.to_hex(200+i),32,'0')::uuid,?,i,'{}'::jsonb
      FROM pg_catalog.generate_series(0,9999) AS series(i)""",origin)
  }
  private def input[A](f: PostgresTransferFenceFixture.Fixture)(use: (UUID,PostgresTransferFence) => A): A = {
    val (_,published) = seed(f)
    use(published,current(f.db))
  }

  // Capture exactly what the shipping reader submits; the durable directory itself still owns commit/recovery.
  private final class Submitted(source: Index) extends Index {
    var prepared: Option[Step] = None
    var comparedStep: Option[Step] = None
    def partition(f: Frozen,k: Kind,locked: Long => Option[HeapFile]): Partition = new Partition {
      private val p = source.partition(f,k,locked)
      def state: State = p.state
      def dependencies: Set[Heap] = p.dependencies
      def prepare(s: Step): Unit = { prepared = Some(s); p.prepare(s) }
      def seek(after: Option[Key],limit: Int): Vector[Entry] = p.seek(after,limit)
      def exact(start: Key): Option[Entry] = p.exact(start)
      def covering(child: Key): Option[Entry] = p.covering(child)
      def boundary(start: BlockStart): Option[Boundary] = p.boundary(start)
      def compared: Frontier = p.compared
      def compare(s: Step): Unit = { comparedStep = Some(s); p.compare(s) }
    }
  }

  private def metered[A](fixture: PostgresTransferFenceFixture.Fixture)(use: (PostgresTransferFence,Meter) => A): A = {
    val meter = new Meter(trace=true)
    Using.resource(Database.withFactory(fixture.config,IndexProfileCatalog.current(fixture.config),meter))(db => use(current(db),meter))
  }
  private case class Visit(relation: String,rows: BigDecimal,rejected: BigDecimal)
  private def plan(fence: PostgresTransferFence,frozen: Frozen,label: String,q: Query): Vector[Visit] = {
    val encoded = run(fence.readFrozen(frozen) { s =>
      PostgresFrozenTransferPublicationOrder.enableSeeks(s)
      Sql.one(s.connection,"EXPLAIN (ANALYZE, BUFFERS, FORMAT JSON) "+q.sql,q.args*)(_.getString(1)).get
    })
    val result = Wire.parse(encoded).asArray.get.head.hcursor.downField("Plan").focus.get
    def loop(node: Json): Vector[Visit] = {
      val c = node.hcursor
      val current = c.get[String]("Relation Name").toOption.map { relation =>
        val scan = c.get[String]("Node Type").toOption.get
        assert(Set("Index Scan","Index Only Scan")(scan),s"$label: $relation in $scan")
        def metric(name: String): BigDecimal = c.get[BigDecimal](name).getOrElse(BigDecimal(0))
        val loops = metric("Actual Loops")
        val removed = (metric("Rows Removed by Filter")+metric("Rows Removed by Index Recheck"))*loops
        Visit(relation,metric("Actual Rows")*loops+removed,removed)
      }
      current.toVector ++ c.get[Vector[Json]]("Plans").getOrElse(Vector.empty).flatMap(loop)
    }
    val visits = loop(result)
    println(s"publication order plan $label visits=$visits ${result.noSpaces}")
    visits
  }
  private final class Cut extends RuntimeException
  test("a real mixed step is atomic before replacement and exactly replayable after losing its reply") {
    owned { fixture => input(fixture) { (published,fence) =>
      val empty = gen(1); val shortA = gen(2); val shortB = gen(3); val long = gen(4); val retired = gen(5)
      fixture.db.transaction { c =>
        Vector(empty,shortA,shortB,retired).foreach(g => plantGeneration(c,g,published,g==retired))
        plantChunk(c,gen(101),shortA,0); plantChunk(c,gen(102),shortB,0); plantChunk(c,gen(103),retired,0)
        longOrigin(c,published,long)
      }
      val frozen = run(fence.freeze(request()))
      temporary { path =>
        def stopAt(event: String)(use: (CombinedDirectory,Submitted) => Unit): Unit = {
          var armed = false
          val stop = PostgresTransferOrderDirectory.configured(PostgresTransferOrderDirectory.SortBudget,e =>
            if (armed && e == event) throw new Cut)
          withVolume(path,fence,frozen,stop) { d =>
            val observed = new Submitted(d.order)
            armed = true; use(d,observed)
          }
        }
        def prepare(observed: Submitted): Boolean = run(fence.readFrozen(frozen)(s =>
          new PostgresFrozenTransferPublicationOrder(observed).prepare(s,frozen,piece)))
        var first: Option[Step] = None
        stopAt("runs-forced") { (_,observed) =>
          intercept[Cut](prepare(observed)); first = observed.prepared
        }
        withVolume(path,fence,frozen) { d =>
          checked(d,fence,frozen,piece) { p =>
            assertEquals(p.state,State.Absent)
            refuse(Refusal.NotReady)(p.seek(None,17))
          }
        }
        val step = first.get
        assertEquals(step.entries,Vector(parent(piece,shortA),parent(piece,shortB)))
        assert(step.through match {
          case Frontier.At(_,Address(Vector(Coordinate.Id(g),Coordinate.Number(n),Coordinate.Id(id)),None),None,None) =>
            g == long && n >= 0 && n < 9999 && id == gen(200+n.toInt)
          case _ => false
        },s"not a consumed piece inside the planted long origin: ${step.through}")
        stopAt("committed") { (_,observed) =>
          intercept[Cut](prepare(observed)); assertEquals(observed.prepared,first)
        }
        withVolume(path,fence,frozen) { d =>
          checked(d,fence,frozen,piece) { p =>
            val through = step.through match { case a: Frontier.At => a; case _ => fail("no partial frontier") }
            assertEquals(p.state,State.Preparing(through))
            p.prepare(step)
            refuse(Refusal.JournalDivergence)(p.prepare(step.copy(entries=step.entries.drop(1))))
            refuse(Refusal.JournalGap)(p.prepare(step.copy(before=Frontier.At(0,address(empty),None,None),through=Frontier.End)))
          }
          walk(fence,frozen,d.order,piece,comparison=false)
          val expected = Vector(shortA,shortB,long,published).map(parent(piece,_)).sortBy(parentKey)(using keyOrder)
          assertEquals(checked(d,fence,frozen,piece)(_.seek(None,17)),expected)
        }
        var census: Option[Step] = None
        stopAt("committed") { (_,observed) =>
          intercept[Cut](run(fence.readFrozen(frozen)(s => new PostgresFrozenTransferPublicationOrder(observed).compare(s,frozen,piece))))
          census = observed.comparedStep
        }
        withVolume(path,fence,frozen) { d =>
          checked(d,fence,frozen,piece) { p =>
            assertEquals(p.compared,census.get.through)
            p.compare(census.get)
          }
          walk(fence,frozen,d.order,piece,comparison=true)
          assertEquals(checked(d,fence,frozen,piece)(_.compared),Frontier.End)
          val cancelled = run(fence.beginCancel(frozen.request.id))
          refuse(Refusal.SourceChanged)(run(fence.readFrozen(frozen)(s => new PostgresFrozenTransferPublicationOrder(d.order).compare(s,frozen,piece))))
          run(fence.thaw(cancelled,negative(cancelled),None))
        }
      }
    }}
  }

  test("an older ordinal-only partial and a same-ordinal wrong ID are never adopted at the last child") {
    owned { fixture => input(fixture) { (published,fence) =>
      val origin = gen(1); val id = gen(100)
      fixture.db.transaction { c => plantGeneration(c,origin,published,false); plantChunk(c,id,origin,0) }
      val frozen = run(fence.freeze(request()))
      Vector(None,Some(gen(101))).foreach { badId => temporary { path =>
        val frontier = partial(origin,0,badId)
        withVolume(path,fence,frozen) { d =>
          checked(d,fence,frozen,piece)(_.prepare(Step(Frontier.Start,frontier,Vector.empty,Vector.empty,Set.empty)))
        }
        withVolume(path,fence,frozen) { d =>
          refuse(Refusal.JournalDivergence)(run(fence.readFrozen(frozen)(s => new PostgresFrozenTransferPublicationOrder(d.order).prepare(s,frozen,piece))))
          assertEquals(checked(d,fence,frozen,piece)(_.state),State.Preparing(frontier))
        }
      }}
    }}
  }

  test("aggregate admission stops before the next root, including a batch that emits nothing") {
    owned { fixture => input(fixture) { (published,fence) =>
      val empty = gen(1); val later = gen(2)
      fixture.db.transaction { c =>
        Vector(empty,later).foreach(g => plantGeneration(c,g,published,false))
        // Both admitted singly by the generation metadata proof, not together.
        Sql.exec(c,"UPDATE ch_generations SET profile=pg_catalog.repeat('x',?) WHERE id IN (?,?)",800000,empty,later)
        plantChunk(c,gen(101),later,0)
      }
      val frozen = run(fence.freeze(request()))
      temporary { path =>
        val frontier: Frontier.At = Frontier.At(0,address(empty),None,None)
        withVolume(path,fence,frozen) { d =>
          val observed = new Submitted(d.order)
          assert(!run(fence.readFrozen(frozen)(s => new PostgresFrozenTransferPublicationOrder(observed).prepare(s,frozen,piece))))
          val step = observed.prepared.get
          assertEquals(step.through,frontier)
          assertEquals(step.entries,Vector.empty)
        }
        withVolume(path,fence,frozen) { d =>
          assertEquals(checked(d,fence,frozen,piece)(_.state),State.Preparing(frontier))
          walk(fence,frozen,d.order,piece,comparison=false); walk(fence,frozen,d.order,piece,comparison=true)
          val expected = Vector(parent(piece,later),parent(piece,published)).sortBy(parentKey)(using keyOrder)
          assertEquals(checked(d,fence,frozen,piece)(_.seek(None,17)),expected)
        }
      }
      val cancelling = run(fence.beginCancel(frozen.request.id))
      run(fence.thaw(cancelling,negative(cancelling),None))
      fixture.db.transaction(c => Sql.exec(c,"UPDATE ch_generations SET profile=pg_catalog.repeat('x',?) WHERE id=?",1400000,empty))
      val tooWide = run(fence.freeze(request()))
      temporary { path => withVolume(path,fence,tooWide) { d =>
        refuse(Refusal.Limit)(walk(fence,tooWide,d.order,piece,comparison=false))
        assertEquals(checked(d,fence,tooWide,piece)(_.state),State.Absent)
      }}
    }}
  }

  test("a singly admissible wide abandoned stage does not turn the aggregate budget into a source limit") {
    owned { fixture => input(fixture) { (published,fence) =>
      val stage = gen(1)
      val job = new PostgresArchive(fixture.db,fixture.config).ingest("a",chronicle.Fixtures.snapshot()).jobId
      fixture.db.transaction { c =>
        Sql.exec(c,"""INSERT INTO ch_generations(id,session_id,revision,profile,passage_format,passage_count,run_id)
          SELECT ?,session_id,revision,pg_catalog.repeat('x',?),?,0,run_id FROM ch_jobs WHERE id=?""",stage,1390000,
          PassageFormat.ContextAwareProblems.toString,job)
        Sql.exec(c,"""INSERT INTO ch_staged_generations(generation,job_id,run_id,phase,resume)
          SELECT ?,id,run_id,'Pieces','{}'::jsonb FROM ch_jobs WHERE id=?""",stage,job)
        Sql.exec(c,"UPDATE ch_jobs SET run_id=? WHERE id=?",gen(2),job)
        plantChunk(c,gen(101),stage,0)
      }
      val frozen = run(fence.freeze(request()))
      temporary { path => withVolume(path,fence,frozen) { d =>
        walk(fence,frozen,d.order,piece,comparison=false); walk(fence,frozen,d.order,piece,comparison=true)
        assertEquals(checked(d,fence,frozen,piece)(_.seek(None,17)),Vector(parent(piece,published)))
      }}
      val cancelled = run(fence.beginCancel(frozen.request.id))
      run(fence.thaw(cancelled,negative(cancelled),None))
      fixture.db.transaction(c => Sql.exec(c,"UPDATE ch_sources SET published=? WHERE id=(SELECT session_id FROM ch_generations WHERE id=?)",stage,stage))
      val ambiguous = run(fence.freeze(request()))
      temporary { path => withVolume(path,fence,ambiguous) { d =>
        refuse(Refusal.UnrepresentableStaging)(walk(fence,ambiguous,d.order,piece,comparison=false))
        assertEquals(checked(d,fence,ambiguous,piece)(_.state),State.Absent)
      }}
    }}
  }

  test("an equal ordinal in the sentinel slot cannot advance over either twin") {
    owned { fixture => input(fixture) { (published,fence) =>
      val origin = gen(1)
      fixture.db.transaction(c => longOrigin(c,published,origin))
      val intact = run(fence.freeze(request()))
      val boundary = temporary { path => withVolume(path,fence,intact) { d =>
        val observed = new Submitted(d.order)
        assert(!run(fence.readFrozen(intact)(s => new PostgresFrozenTransferPublicationOrder(observed).prepare(s,intact,piece))))
        observed.prepared.get.through match {
          case Frontier.At(_,a,None,None) => a.parts(1) match {
            case Coordinate.Number(n) => Math.toIntExact(n)
            case _ => fail("not an ordinal frontier")
          }
          case _ => fail("a long origin must span steps")
        }
      }}
      val cancelled = run(fence.beginCancel(intact.request.id))
      run(fence.thaw(cancelled,negative(cancelled),None))
      fixture.db.transaction(c => plantChunk(c,gen(20000),origin,boundary))
      val tied = run(fence.freeze(request()))
      temporary { path => withVolume(path,fence,tied) { d =>
        metered(fixture) { (checkedFence,meter) =>
          refuse(Refusal.InvalidDensity)(run(checkedFence.readFrozen(tied)(s => new PostgresFrozenTransferPublicationOrder(d.order).prepare(s,tied,piece))))
          val probes = meter.drain().filter(q => q.sql.startsWith("SELECT ordinal,id FROM ONLY") && q.args.headOption.contains(origin))
          assertEquals(probes.size,1)
          val visits = plan(checkedFence,tied,"same-origin sentinel tie",probes.head)
          assertEquals(visits.map(v => (v.relation,v.rows,v.rejected)),Vector(("ch_chunks",BigDecimal(boundary+2),BigDecimal(0))))
        }
        assertEquals(checked(d,fence,tied,piece)(_.state),State.Absent)
      }}
    }}
  }

  test("executing order probes bound visits at parent transitions, sparse roots, late cuts and exhaustion") {
    owned { fixture => input(fixture) { (published,fence) =>
      val sparse = gen(1); val quick = gen(2); val long = gen(3); val dry = gen(4)
      fixture.db.transaction { c =>
        Vector(sparse,quick,dry).foreach(plantGeneration(c,_,published,false))
        plantChunk(c,gen(101),quick,0)
        longOrigin(c,published,long)
        Sql.exec(c,"""INSERT INTO ch_generations(id,session_id,revision,profile,passage_format)
          SELECT pg_catalog.lpad(pg_catalog.to_hex(i),32,'0')::uuid,session_id,revision,profile,?
          FROM ch_generations CROSS JOIN pg_catalog.generate_series(500,769) AS series(i) WHERE id=?""",
          PassageFormat.ContextAwareProblems.toString,published)
        Sql.exec(c,"""INSERT INTO ch_chunks(id,generation,ordinal,value)
          SELECT pg_catalog.lpad(pg_catalog.to_hex(20000+i),32,'0')::uuid,
            pg_catalog.lpad(pg_catalog.to_hex(i),32,'0')::uuid,0,'{}'::jsonb
          FROM pg_catalog.generate_series(500,769) AS series(i)""")
      }
      val frozen = run(fence.freeze(request()))
      temporary { path => withVolume(path,fence,frozen) { d => metered(fixture) { (checkedFence,meter) =>
        walk(checkedFence,frozen,d.order,piece,comparison=false)
        val data = meter.drain().filter(_.sql.startsWith("SELECT ordinal,id FROM ONLY"))
        val ranged = data.filter(q => q.args.headOption.contains(long) && q.sql.contains("ordinal>?"))
        val points = data.filter(q => q.args.headOption.contains(long) && q.sql.contains("ordinal=?"))
        assert(ranged.size >= 2 && points.size == ranged.size)
        val probes = Vector(
          "sparse parent" -> data.find(_.args.headOption.contains(sparse)).get,
          "short parent" -> data.find(_.args.headOption.contains(quick)).get,
          "early long parent after short parent" -> data.find(_.args.headOption.contains(long)).get,
          "resume point in long parent" -> points.head,
          "late long-parent child seek" -> ranged.last,
          "exhausted empty parent after long parent" -> data.find(_.args.headOption.contains(dry)).get)
        val observed = probes.map { (name,q) =>
          val visits = plan(checkedFence,frozen,name,q)
          assertEquals(visits.map(v => v.relation -> v.rejected),Vector("ch_chunks" -> BigDecimal(0)))
          visits.head.rows
        }
        assertEquals(observed(0),BigDecimal(0)); assertEquals(observed(1),BigDecimal(1))
        assertEquals(observed(3),BigDecimal(1)); assertEquals(observed(5),BigDecimal(0))
        assert(observed(2) < 10000 && observed(4) < observed(2))
        walk(checkedFence,frozen,d.order,piece,comparison=true)
        val scans = meter.drain().filter(_.sql.startsWith("WITH RECURSIVE parents"))
        assert(scans.size >= 2)
        val first = plan(checkedFence,frozen,"reverse early leading-key leaps",scans.head)
        val last = plan(checkedFence,frozen,"reverse late through exhaustion",scans.last)
        // 273 emitting origins, though one origin has 10,000 children. The one lookahead may be revisited.
        assert(first.forall(_.rejected == 0) && last.forall(_.rejected == 0))
        val visited = first.map(_.rows).sum+last.map(_.rows).sum
        assert(visited >= 272 && visited <= 275,s"reverse seek visited $visited rows")
      }}}
    }}
  }

  test("the actual last product child permits EOF but a same-ordinal public cut with another ID does not") {
    owned { fixture => input(fixture) { (published,fence) =>
      val (ordinal,id) = fixture.db.transaction(c => Sql.one(c,
        "SELECT ordinal,id FROM ch_chunks WHERE generation=? ORDER BY ordinal DESC LIMIT 1",published)(r => r.getInt(1) -> r.getObject(2,classOf[UUID])).get)
      val frozen = run(fence.freeze(request()))
      temporary { path => withVolume(path,fence,frozen) { d =>
        walk(fence,frozen,d.order,piece,comparison=false); walk(fence,frozen,d.order,piece,comparison=true)
        val publication = new PostgresFrozenTransferPublication(PostgresTransferDatumRenderer,d.order)
        def page(cut: UUID): Page = {
          val cursor = Cursor(piece,ExportWitness.Source(frozen).snapshot,CursorPosition.Keyset(Key(piece,Vector(Part.Id(published),Part.Num(ordinal),Part.Id(cut)))))
          run(fence.readFrozen(frozen)(s => publication.parents(s,frozen,piece,Some(cursor),Bounds.Production).read.page))
        }
        assertEquals(page(id),Page(Vector.empty,None))
        refuse(Refusal.InvalidCursor)(page(gen(100)))
      }}
    }}
  }

  private def passage(c: Connection,g: UUID,id: UUID,n: Int): Unit =
    Sql.exec(c,"""INSERT INTO ch_problem_passages(generation,id,ordinal,initial_summary,value,span_count)
      VALUES(?,?,?,'','{}'::jsonb,1)""",g,id,n)
  private def link(c: Connection,g: UUID,id: UUID,n: Int,pass: Int): Unit =
    Sql.exec(c,"INSERT INTO ch_problem_pieces(generation,chunk_id,piece_ordinal,passage_ordinal) VALUES(?,?,?,?)",g,id,n,pass)
  private def span(c: Connection,g: UUID,id: UUID): Unit =
    Sql.exec(c,"""INSERT INTO ch_problem_spans(generation,passage_id,ordinal,message_id,message_position,start_byte,end_byte)
      VALUES(?,?,0,'fixture',0,0,1)""",g,id)

  test("a real queued flat stage owes only linked children; same total with one wrong binding refuses") {
    owned { fixture => input(fixture) { (published,fence) =>
      val stage = gen(1); val other = gen(2); val linked = gen(101); val scratch = gen(102); val notOurs = gen(103)
      val job = new PostgresArchive(fixture.db,fixture.config).ingest("a",chronicle.Fixtures.snapshot()).jobId
      fixture.db.transaction { c =>
        Sql.exec(c,"""INSERT INTO ch_generations(id,session_id,revision,profile,passage_format,passage_count,run_id)
          SELECT ?,session_id,revision,profile,?,1,run_id FROM ch_jobs WHERE id=?""",stage,PassageFormat.ContextAwareProblems.toString,job)
        Sql.exec(c,"""INSERT INTO ch_staged_generations(generation,job_id,run_id,phase,resume)
          SELECT ?,id,run_id,'Pieces','{}'::jsonb FROM ch_jobs WHERE id=?""",stage,job)
        plantGeneration(c,other,published,false)
        passage(c,stage,gen(50),0)
        plantChunk(c,linked,stage,0); plantChunk(c,scratch,stage,0); plantChunk(c,notOurs,other,0)
        link(c,stage,linked,0,0)
      }
      val first = run(fence.freeze(request()))
      temporary { path => withVolume(path,fence,first) { d =>
        metered(fixture) { (checkedFence,meter) =>
          walk(checkedFence,first,d.order,piece,comparison=false); walk(checkedFence,first,d.order,piece,comparison=true)
          val allQueries = meter.drain()
          val queries = allQueries.filter(q => q.sql.startsWith("WITH selected(ordinal,id) AS MATERIALIZED") && q.args.headOption.contains(stage))
          assertEquals(queries.size,1)
          val visits = plan(checkedFence,first,"queued flat linked order",queries.head)
          assertEquals(visits.map(v => (v.relation,v.rows,v.rejected)).toSet,
            Set(("ch_problem_pieces",BigDecimal(1),BigDecimal(0)),("ch_chunks",BigDecimal(1),BigDecimal(0))))
          val census = allQueries.find(q => q.sql.startsWith("WITH asked(id,slot)") && q.sql.contains("j.queued")).get
          val owing = plan(checkedFence,first,"queued job independently finds first flat link",census)
          assertEquals(owing.filter(_.relation == "ch_problem_pieces").map(_.rows),Vector(BigDecimal(1)))
        }
        assertEquals(checked(d,fence,first,piece)(_.exact(Key(piece,Vector(Part.Id(stage))))),Some(parent(piece,stage)))
      }}
      val cancelled = run(fence.beginCancel(first.request.id))
      run(fence.thaw(cancelled,negative(cancelled),None))
      fixture.db.transaction { c =>
        Sql.exec(c,"ALTER TABLE ch_problem_pieces DROP CONSTRAINT ch_problem_pieces_generation_chunk_id_fkey")
        Sql.exec(c,"UPDATE ch_problem_pieces SET chunk_id=? WHERE generation=? AND chunk_id=?",notOurs,stage,linked)
      }
      val broken = run(fence.freeze(request()))
      temporary { path => withVolume(path,fence,broken) { d =>
        refuse(Refusal.MissingLink)(walk(fence,broken,d.order,piece,comparison=false))
        assertEquals(checked(d,fence,broken,piece)(_.state),State.Absent)
      }}
    }}
  }

  for (resuming <- Vector(false,true)) test(s"damaged flat ordinal refuses before ${if (resuming) "a resumed seek" else "the initial seek"}") {
    owned { fixture => input(fixture) { (_,fence) =>
      val stage = gen(1); val good = gen(101); val damaged = gen(102)
      val job = new PostgresArchive(fixture.db,fixture.config).ingest("a",chronicle.Fixtures.snapshot()).jobId
      fixture.db.transaction { c =>
        Sql.exec(c,"""INSERT INTO ch_generations(id,session_id,revision,profile,passage_format,passage_count,run_id)
          SELECT ?,session_id,revision,profile,?,1,run_id FROM ch_jobs WHERE id=?""",stage,PassageFormat.ContextAwareProblems.toString,job)
        Sql.exec(c,"""INSERT INTO ch_staged_generations(generation,job_id,run_id,phase,resume)
          SELECT ?,id,run_id,'Pieces','{}'::jsonb FROM ch_jobs WHERE id=?""",stage,job)
        passage(c,stage,gen(50),0)
        if (resuming) { plantChunk(c,good,stage,0); link(c,stage,good,0,0) }
        val ordinal = if (resuming) 1 else 0
        plantChunk(c,damaged,stage,ordinal); link(c,stage,damaged,ordinal,0)
        Sql.exec(c,"ALTER TABLE ch_problem_pieces ALTER COLUMN piece_ordinal DROP NOT NULL")
        Sql.exec(c,"UPDATE ch_problem_pieces SET piece_ordinal=NULL WHERE generation=? AND chunk_id=?",stage,damaged)
      }
      val frozen = run(fence.freeze(request()))
      temporary { path => withVolume(path,fence,frozen) { d =>
        val saved = partial(stage,0,Some(good))
        if (resuming) checked(d,fence,frozen,piece)(_.prepare(Step(Frontier.Start,saved,Vector.empty,Vector.empty,Set.empty)))
        val before = if (resuming) State.Preparing(saved) else State.Absent
        metered(fixture) { (checkedFence,meter) =>
          refuse(Refusal.MissingLink)(walk(checkedFence,frozen,d.order,piece,comparison=false))
          val probes = meter.drain().filter(q => q.sql.contains("NULLS FIRST") && q.args == Vector(stage))
          assertEquals(probes.size,1)
          val visits = plan(checkedFence,frozen,"damaged flat ordinal reverse edge",probes.head)
          assertEquals(visits,Vector(Visit("ch_problem_pieces",BigDecimal(1),BigDecimal(0))))
        }
        assertEquals(checked(d,fence,frozen,piece)(_.state),before)
      }}
    }}
  }

  test("actual child prefixes owe missing or substituted parents, and unmatched extras refuse at census EOF") {
    owned { fixture => input(fixture) { (published,fence) =>
      val a = gen(1); val b = gen(2); val passageA = gen(21); val passageB = gen(22); val passageC = gen(23)
      val extra = gen(3)
      fixture.db.transaction { c =>
        Vector(a,b,extra).foreach(g => plantGeneration(c,g,published,false))
        passage(c,a,passageB,0); passage(c,a,passageA,1); passage(c,b,passageC,0)
        plantChunk(c,gen(101),a,0); plantChunk(c,gen(102),b,0)
        link(c,a,gen(101),0,1); link(c,b,gen(102),0,0)
        span(c,a,passageA); span(c,a,passageB); span(c,b,passageC)
      }
      val product = fixture.db.transaction(c => Sql.rows(c,"SELECT DISTINCT passage_id FROM ch_problem_spans WHERE generation=?",published)(_.getObject(1,classOf[UUID])).toVector)
      val frozen = run(fence.freeze(request()))
      for (k <- kinds) {
        val expected = if (k == Kind.Span) Vector(parent(k,a,passageA),parent(k,a,passageB),parent(k,b,passageC)) ++ product.map(parent(k,published,_))
          else Vector(parent(k,a),parent(k,b),parent(k,published))
        val extraEntry = if (k == Kind.Span) parent(k,extra,passageA) else parent(k,extra)
        val wrongLocator = expected.head.copy(locator=extraEntry.locator)
        temporary { path => withVolume(path,fence,frozen) { d =>
          metered(fixture) { (checkedFence,meter) =>
            walk(checkedFence,frozen,d.order,k,comparison=false); walk(checkedFence,frozen,d.order,k,comparison=true)
            if (k != Kind.Piece) {
              val candidates = meter.drain()
              val forward = candidates.find(_.sql.startsWith("WITH admitted(slot,")).get
              val reverse = candidates.find(_.sql.startsWith("WITH RECURSIVE parents")).get
              val child = if (k == Kind.PieceLink) "ch_problem_pieces" else "ch_problem_spans"
              val first = plan(checkedFence,frozen,s"$k sparse parents and transitions",forward).filter(_.relation == child)
              val obligation = plan(checkedFence,frozen,s"$k independent transitions through EOF",reverse).filter(_.relation == child)
              // EXPLAIN reports rows per loop rounded to two decimals; these small probes have
              // fewer than ten loops, so rounding their reconstructed total recovers the count.
              def total(visits: Vector[Visit]): Int = visits.map(_.rows).sum.setScale(0,BigDecimal.RoundingMode.HALF_UP).toInt
              assert(total(first) <= expected.size && first.forall(_.rejected == 0))
              assertEquals(total(obligation),expected.size)
              assert(obligation.forall(_.rejected == 0))
            }
          }
          assertEquals(checked(d,fence,frozen,k)(_.seek(None,17)),expected.sortBy(parentKey)(using keyOrder))
        }}
        for (wrong <- Vector(expected.drop(1),wrongLocator +: expected.drop(1),expected :+ extraEntry)) temporary { path =>
          withVolume(path,fence,frozen) { d =>
            checked(d,fence,frozen,k)(_.prepare(Step(Frontier.Start,Frontier.End,wrong,Vector.empty,Set.empty)))
            refuse(Refusal.ManifestMismatch)(walk(fence,frozen,d.order,k,comparison=true))
            assert(checked(d,fence,frozen,k)(_.compared) != Frontier.End)
          }
        }
      }
    }}
  }
}
