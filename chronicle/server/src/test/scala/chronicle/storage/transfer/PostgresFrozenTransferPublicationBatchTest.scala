package chronicle.storage.transfer

import cats.effect.unsafe.implicits.global
import chronicle.*
import Manifest.*

final class PostgresFrozenTransferPublicationBatchTest extends munit.FunSuite {
  import PostgresTransferFenceFixture.*
  import PostgresTransferPublicationMeasurement.*

  private def checkDamaged(kind: Kind,expected: Refusal)(damage: (Database,Control) => Unit): Unit = owned { f =>
    f.db.initialize()
    val root = control(f.db,f.config,"a")
    plant(f.db,root,8,2,0,25)
    damage(f.db,root)
    val fence = current(f.db)
    val frozen = fence.freeze(request()).unsafeRunSync()
    withVolume(frozen,Vector(kind)) { h =>
      val reader = new PostgresFrozenTransferPublication(PostgresTransferDatumRenderer,h.order)
      prepare(fence,frozen,reader,Vector(kind))
      assertEquals(intercept[TransferFailure](fence.readFrozen(frozen)(s => reader.parents(s,frozen,kind,None,Bounds.Production)).unsafeRunSync()).code,expected)
    }
  }

  test("a link with an existing chunk and a missing passage refuses instead of dropping a row") {
    checkDamaged(Kind.PieceLink,Refusal.MissingLink) { (db,root) => db.transaction { c =>
      Sql.exec(c,"ALTER TABLE ch_problem_pieces DROP CONSTRAINT ch_problem_pieces_generation_passage_ordinal_fkey")
      Sql.exec(c,"UPDATE ch_problem_pieces SET passage_ordinal=777 WHERE generation=? AND piece_ordinal=5",root.origin)
    }}
  }

  test("a link to the wrong ordinal refuses even with both endpoint keys present") {
    checkDamaged(Kind.PieceLink,Refusal.MissingLink) { (db,root) => db.transaction { c =>
      Sql.exec(c,"UPDATE ch_problem_pieces SET piece_ordinal=777 WHERE generation=? AND piece_ordinal=5",root.origin)
    }}
  }

  test("an equal-count substitution of positional postings refuses") {
    checkDamaged(Kind.Piece,Refusal.InvalidPosting) { (db,root) => db.transaction { c =>
      val before = Sql.one(c,"SELECT words FROM ch_search_words WHERE generation=? AND ordinal=4",root.origin)(_.getString(1)).get
      val other = before.replace("'run'","'substitut'")
      assertNotEquals(before,other)
      assertEquals(Sql.exec(c,"UPDATE ch_search_words SET words=?::tsvector WHERE generation=? AND ordinal=4",other,root.origin),1)
    }}
  }

  test("stored half words and nullable ranks survive a frame cut and an exact-key reopen") {
    owned { f =>
      import java.util.UUID
      import java.nio.ByteBuffer
      f.db.initialize()
      val root = control(f.db,f.config,"a")
      plant(f.db,root,8,2,0,25)
      val expected = f.db.transaction(c => Sql.rows(c,s"""SELECT ch.id,ch.ordinal,ch.value::text,halfvec_send(v.embedding),l.id,l.ordinal
        FROM ch_chunks ch JOIN ${root.space.pieces} refs ON refs.chunk=ch.id
        JOIN ${root.space.vectors} v USING(owner,text_key) LEFT JOIN ch_search_chunks l ON l.id=ch.id
        WHERE ch.generation=? ORDER BY ch.ordinal""",root.origin){ r =>
        val id = r.getObject(1,classOf[UUID]); val bytes = ByteBuffer.wrap(r.getBytes(4)); val width = bytes.getShort().toInt
        assertEquals(bytes.getShort(),0.toShort)
        val bits = VectorBits.Present(width,Vector.fill(width)(java.lang.Float.floatToRawIntBits(java.lang.Float.float16ToFloat(bytes.getShort()))))
        val legacy = Option(r.getObject(5,classOf[UUID])).map(_ => Option(r.getObject(6,classOf[java.lang.Integer])).map(_.intValue))
        (PieceId(root.origin,r.getInt(2),id),Value.SemanticJson(chronicle.Wire.parse(r.getString(3))),bits,legacy)
      }.toVector)
      val fence = current(f.db)
      val frozen = fence.freeze(request()).unsafeRunSync()
      val kind = Kind.Piece
      withVolume(frozen,Vector(kind)) { h =>
        val reader = new PostgresFrozenTransferPublication(PostgresTransferDatumRenderer,h.order)
        prepare(fence,frozen,reader,Vector(kind))
        def page(after: Option[Cursor],bounds: Bounds): Page =
          fence.readFrozen(frozen)(s => reader.parents(s,frozen,kind,after,bounds)).unsafeRunSync().read.page
        val (id,payload,bits,_) = expected(1) // ordinal=1 has no legacy row
        val after = Cursor(kind,ExportWitness.Source(frozen).snapshot,CursorPosition.Keyset(key(Record.Piece(expected.head._1,expected.head._2,expected.head._3,None))))
        val first = Record.Piece(id,payload,bits,None)
        val narrowed = page(Some(after),Bounds(4,encode(first).size.toLong))
        assertEquals(narrowed.records,Vector(first))
        assert(narrowed.next.nonEmpty)
        val reopened = f.reopened { checked =>
          checked.readFrozen(frozen)(s => reader.parents(s,frozen,kind,narrowed.next,Bounds.Production)).unsafeRunSync().read.page
        }
        val observed = reopened.records.collect { case r: Record.Piece => (r.id,r.payload,r.vector,r.legacySearch.map(_.rank)) }
        assertEquals(observed,expected.drop(2))
        assert(observed.last._4.contains(None))
        assertEquals(reopened.next,None)
        val forged = after.copy(position=CursorPosition.Keyset(Key(kind,Vector(Part.Id(root.origin),Part.Num(id.ordinal),Part.Id(uuid())))))
        assertEquals(intercept[TransferFailure](page(Some(forged),Bounds.Production)).code,Refusal.InvalidCursor)
        assertEquals(intercept[TransferFailure](page(Some(after),Bounds(4,1))).code,Refusal.Limit)
      }
    }
  }

  test("a current flat stage contributes linked pieces and signed deltas, not its unlinked chunk") {
    owned { f =>
      import java.util.UUID
      f.db.initialize()
      val root = control(f.db,f.config,"a")
      val archive = new PostgresArchive(f.db,f.config)
      val queued = archive.ingest("b",chronicle.Fixtures.snapshot())
      val claim = archive.claim(IndexProfileCatalog.current(f.config).knownProfiles,ClaimScope.Owner("b"),60,LargeJobs.Admitted).get
      assertEquals(claim.jobId,queued.jobId)
      val stageId = uuid()
      val ids = Vector.fill(3)(uuid())
      f.db.transaction { c =>
        Sql.exec(c,"INSERT INTO ch_generations(id,session_id,revision,profile,passage_format,passage_count,run_id) VALUES(?,?,?,?,?,0,?)",
          stageId,claim.sessionId,claim.revision,claim.profile,chronicle.api.PassageFormat.ContextAwareProblems.toString,claim.runId)
        Sql.exec(c,"INSERT INTO ch_staged_generations(generation,job_id,run_id,phase,resume) VALUES(?,?,?,'Pieces',jsonb_build_object('step',2))",
          stageId,claim.jobId,claim.runId)
        Sql.exec(c,"""INSERT INTO ch_problem_passages(generation,id,ordinal,initial_summary,value,span_count)
          SELECT ?,id,ordinal,initial_summary,value,span_count FROM ch_problem_passages WHERE generation=?""",stageId,root.origin)
        for ((id,i) <- ids.zipWithIndex) {
          Sql.exec(c,"""INSERT INTO ch_chunks(id,generation,value,document,ordinal)
            SELECT ?,?,jsonb_set(jsonb_set(value,'{id}',to_jsonb(?::uuid)),'{sessionId}',to_jsonb(?::uuid)),document,?
            FROM ch_chunks WHERE id=?""",id,stageId,id,claim.sessionId,i,root.chunk.id)
        }
        val refs = root.space.pieces; val v = root.space.vectors
        assertEquals(Sql.exec(c,s"INSERT INTO $v SELECT 'b',v.text_key,v.embedding FROM $v v JOIN $refs r USING(owner,text_key) WHERE r.chunk=?",root.chunk.id),1)
        for (i <- Vector(0,2)) {
          Sql.exec(c,s"INSERT INTO $refs(chunk,owner,text_key) SELECT ?,'b',text_key FROM $refs WHERE chunk=?",ids(i),root.chunk.id)
          Sql.exec(c,"INSERT INTO ch_problem_pieces(generation,chunk_id,passage_ordinal,piece_ordinal) VALUES(?,?,0,?)",stageId,ids(i),i)
        }
        Sql.exec(c,"INSERT INTO ch_lineage_tag_deltas(generation,tag,delta) VALUES (?,'a',-3),(?,'é',4)",stageId,stageId)
      }
      archive.fail(claim,"worker-fault")
      val fence = current(f.db)
      val frozen = fence.freeze(request()).unsafeRunSync()
      val kinds = Vector(Kind.Piece,Kind.PieceLink,Kind.TagDelta)
      withVolume(frozen,kinds) { h =>
        val reader = new PostgresFrozenTransferPublication(PostgresTransferDatumRenderer,h.order)
        prepare(fence,frozen,reader,kinds)
        def read(kind: Kind): Vector[Record] = fence.readFrozen(frozen)(s => reader.parents(s,frozen,kind,None,Bounds.Production)).unsafeRunSync().read.page.records
        assertEquals(read(Kind.Piece).collect { case p: Record.Piece if p.id.origin==stageId => p.id.id },Vector(ids(0),ids(2)))
        assertEquals(read(Kind.PieceLink).collect { case p: Record.PieceLink if p.origin==stageId => p.id }.toSet,Set(ids(0),ids(2)))
        assertEquals(read(Kind.TagDelta),Vector(Record.TagDelta(stageId,"a",-3),Record.TagDelta(stageId,"é",4)))
      }
    }
  }

  test("a vector reference to another owner's equal text is not an optional missing reference") {
    checkDamaged(Kind.Piece,Refusal.MissingLink) { (db,root) => db.transaction { c =>
      val pieces = root.space.pieces; val vectors = root.space.vectors
      assertEquals(Sql.exec(c,s"""INSERT INTO $vectors(owner,text_key,embedding)
        SELECT 'b',r.text_key,v.embedding FROM $pieces r JOIN $vectors v USING(owner,text_key)
        JOIN ch_chunks ch ON ch.id=r.chunk WHERE ch.generation=? AND ch.ordinal=2""",root.origin),1)
      assertEquals(Sql.exec(c,s"""UPDATE $pieces r SET owner='b' FROM ch_chunks ch
        WHERE r.chunk=ch.id AND ch.generation=? AND ch.ordinal=2""",root.origin),1)
    }}
  }

  test("a clipped blocked candidate owns no descriptor until its record is consumed") {
    owned { f =>
      import java.util.UUID
      import PostgresTransferBlockSeam.Window
      f.db.initialize()
      val root = control(f.db,f.config,"a")
      plant(f.db,root,8,2,0,25)
      val kind = Kind.Piece
      val (firstId,firstJson,firstBits,blockedId,canonical) = f.db.transaction { c =>
        val first = Sql.one(c,s"""SELECT ch.id,ch.value::text,halfvec_send(v.embedding)
          FROM ch_chunks ch JOIN ${root.space.pieces} refs ON refs.chunk=ch.id JOIN ${root.space.vectors} v USING(owner,text_key)
          WHERE ch.generation=? AND ch.ordinal=1""",root.origin) { r =>
          val b = java.nio.ByteBuffer.wrap(r.getBytes(3))
          val width = b.getShort().toInt; b.getShort()
          (r.getObject(1,classOf[UUID]),chronicle.Wire.parse(r.getString(2)),
            VectorBits.Present(width,Vector.fill(width)(java.lang.Float.floatToRawIntBits(java.lang.Float.float16ToFloat(b.getShort())))))
        }.get
        val second = Sql.one(c,"SELECT id,value::text FROM ch_chunks WHERE generation=? AND ordinal=2",root.origin)(r =>
          r.getObject(1,classOf[UUID]) -> chronicle.Wire.parse(r.getString(2))).get
        val large = "x"*(BlockBytes+91)
        val expected = canonicalJson(second._2.mapObject(_.add("extra",io.circe.Json.fromString(large))))
        assertEquals(Sql.exec(c,"UPDATE ch_chunks SET value=value || jsonb_build_object('extra',?::text) WHERE id=?",large,second._1),1)
        // A later datum is larger than the existing renderer's binary cap, although its TOAST
        // representation is tiny. It must neither erase a good earlier row nor be read as EOF.
        assertEquals(Sql.exec(c,"UPDATE ch_chunks SET value=value || jsonb_build_object('extra',repeat('x',?)) WHERE generation=? AND ordinal=7",
          3*BlockBytes,root.origin),1)
        (first._1,first._2,first._3,second._1,expected)
      }
      val fence = current(f.db)
      val frozen = fence.freeze(request()).unsafeRunSync()
      withVolume(frozen,Vector(kind)) { h =>
        val reader = new PostgresFrozenTransferPublication(PostgresTransferDatumRenderer,h.order)
        prepare(fence,frozen,reader,Vector(kind))
        val preceding = Key(kind,Vector(Part.Id(root.origin),Part.Num(0),Part.Id(root.chunk.id)))
        val after = Cursor(kind,ExportWitness.Source(frozen).snapshot,CursorPosition.Keyset(preceding))
        val first = Record.Piece(PieceId(root.origin,1,firstId),Value.SemanticJson(firstJson),firstBits,None)
        val cut = fence.readFrozen(frozen)(s => reader.parents(s,frozen,kind,Some(after),Bounds(4,encode(first).size.toLong))).unsafeRunSync()
        assertEquals(cut.read.page.records,Vector(first))
        assertEquals(cut.fields,Vector.empty)
        f.reopened { checked =>
          val rest = checked.readFrozen(frozen)(s => reader.parents(s,frozen,kind,cut.read.page.next,Bounds.Production)).unsafeRunSync()
          val entry = rest.fields.head.entry
          assertEquals(entry.parent,Key(kind,Vector(Part.Id(root.origin),Part.Num(2),Part.Id(blockedId))))
          assertEquals(entry.ref,ValueRef(canonical.length.toLong,Digest.hash(canonical)))
          for (offset <- Vector(0,BlockBytes)) {
            val window = checked.readFrozen(frozen)(s => reader.block(s,entry,Window.Datum(offset.toLong))).unsafeRunSync()
            assertEquals(window,canonical.slice(offset,offset+BlockBytes))
          }
          assertEquals(rest.read.page.records.collect { case r: Record.Piece => r.id.ordinal },(2 to 6).toVector)
          assert(rest.read.page.next.nonEmpty)
          assertEquals(intercept[TransferFailure](checked.readFrozen(frozen)(s =>
            reader.parents(s,frozen,kind,rest.read.page.next,Bounds(2,Bounds.Production.bytes))).unsafeRunSync()).code,Refusal.Limit)
        }
      }
    }
  }

  test("two open cuts covering the same piece refuse before payload admission") {
    checkDamaged(Kind.Piece,Refusal.InvalidInterval) { (db,root) => db.transaction { c =>
      assertEquals(Sql.exec(c,"""INSERT INTO ch_lineage_segments(lineage,origin,kind,since,lo_major,lo,hi_major,hi)
        SELECT lineage,origin,kind,since,0,1,0,4 FROM ch_lineage_segments WHERE origin=? AND kind='piece' AND until IS NULL""",root.origin),1)
    }}
  }

  test("a late lexical limit preserves every earlier materialized piece") {
    owned { f =>
      f.db.initialize()
      val root = control(f.db,f.config,"a")
      val rejectedOrdinal = 15
      plant(f.db,root,rejectedOrdinal+1,2,0,25)
      val before = f.db.transaction { c =>
        assertEquals(Sql.exec(c,"""UPDATE ch_chunks SET value=value || jsonb_build_object('extra',?::numeric)
          WHERE generation=? AND ordinal=?""","1e10000",root.origin,rejectedOrdinal),1)
        Sql.rows(c,"SELECT id,ordinal FROM ch_chunks WHERE generation=? AND ordinal<? ORDER BY ordinal",root.origin,rejectedOrdinal) { r =>
          Key(Kind.Piece,Vector(Part.Id(root.origin),Part.Num(r.getInt(2)),Part.Id(r.getObject(1,classOf[java.util.UUID]))))
        }.toVector
      }
      val fence = current(f.db); val frozen = fence.freeze(request()).unsafeRunSync()
      withVolume(frozen,Vector(Kind.Piece)) { h =>
        val reader = new PostgresFrozenTransferPublication(PostgresTransferDatumRenderer,h.order)
        prepare(fence,frozen,reader,Vector(Kind.Piece))
        val first = fence.readFrozen(frozen)(s => reader.parents(s,frozen,Kind.Piece,None,Bounds.Production)).unsafeRunSync()
        assertEquals(first.read.page.records.map(key),before)
        assertEquals(first.read.page.next.map(_.position),Some(CursorPosition.Keyset(before.last)))
        assertEquals(intercept[TransferFailure](fence.readFrozen(frozen)(s =>
          reader.parents(s,frozen,Kind.Piece,first.read.page.next,Bounds.Production)).unsafeRunSync()).code,Refusal.Limit)
      }
    }
  }

  test("a non-array legacy tag field refuses as InvalidRecord in a multirow page") {
    checkDamaged(Kind.Piece,Refusal.InvalidRecord) { (db,root) => db.transaction { c =>
      assertEquals(Sql.exec(c,"""UPDATE ch_chunks SET value=jsonb_set(value,'{tags}','{}'::jsonb)
        WHERE generation=? AND ordinal=4""",root.origin),1)
    }}
  }

  // A row the product wrote with a legacy posting, then changed to a wrong JSON shape in one field the server's word
  // function reads. The multirow pages refuse it as the singleton page does, by type, kind and range.
  private def checkWrongShape(set: String): Unit = owned { f =>
    f.db.initialize()
    val root = control(f.db,f.config,"a")
    plant(f.db,root,8,2,0,25)
    val before = f.db.transaction { c =>
      assertEquals(Sql.exec(c,s"UPDATE ch_chunks SET value=$set WHERE generation=? AND ordinal=4",root.origin),1)
      Sql.one(c,"SELECT id FROM ch_chunks WHERE generation=? AND ordinal=3",root.origin)(_.getObject(1,classOf[java.util.UUID])).get
    }
    val fence = current(f.db)
    val frozen = fence.freeze(request()).unsafeRunSync()
    withVolume(frozen,Vector(Kind.Piece)) { h =>
      val reader = new PostgresFrozenTransferPublication(PostgresTransferDatumRenderer,h.order)
      prepare(fence,frozen,reader,Vector(Kind.Piece))
      def refusal(after: Option[Cursor],bounds: Bounds): TransferFailure =
        intercept[TransferFailure](fence.readFrozen(frozen)(s => reader.parents(s,frozen,Kind.Piece,after,bounds)).unsafeRunSync())
      val cut = Key(Kind.Piece,Vector(Part.Id(root.origin),Part.Num(3),Part.Id(before)))
      val after = Cursor(Kind.Piece,ExportWitness.Source(frozen).snapshot,CursorPosition.Keyset(cut))
      val singleton = refusal(Some(after),Bounds(1,Bounds.Production.bytes))
      assertEquals(singleton.code,Refusal.InvalidRecord)
      // A fitting prefix is returned and the damaged row opens the next page, so the pages are read until the refusal.
      def drain(from: Option[Cursor]): TransferFailure = {
        val read = try Right(fence.readFrozen(frozen)(s => reader.parents(s,frozen,Kind.Piece,from,Bounds.Production)).unsafeRunSync().read.page)
          catch { case f: TransferFailure => Left(f) }
        read match {
          case Left(f) => f
          case Right(page) => drain(Some(page.next.getOrElse(fail("the damaged row was returned"))))
        }
      }
      val batch = drain(None)
      assertEquals((batch.code,batch.kind,batch.range),(singleton.code,singleton.kind,singleton.range))
    }
  }

  private val Digits = "(SELECT string_agg(g::text,' ') FROM generate_series(100000,209999) g)"

  test("a tag element that is an object whose words exceed the server's word limit refuses as InvalidRecord in a multirow page") {
    checkWrongShape(s"jsonb_set(value,'{tags}',jsonb_build_array(jsonb_build_object('x',$Digits)))")
  }

  test("a small non-string tag element refuses as InvalidRecord in a multirow page") {
    checkWrongShape("jsonb_set(value,'{tags}','[7]'::jsonb)")
  }

  test("a text field that is an object whose words exceed the server's word limit refuses as InvalidRecord in a multirow page") {
    checkWrongShape(s"jsonb_set(value,'{text}',jsonb_build_object('x',$Digits))")
  }

  test("a summary field that is an object whose words exceed the server's word limit refuses as InvalidRecord in a multirow page") {
    checkWrongShape(s"jsonb_set(value,'{summary}',jsonb_build_object('x',$Digits))")
  }

  test("batch probe charges do not reduce the forwarding renderer's independent first-row allowance") {
    owned { f =>
      import PostgresTransferFence.ReadSession
      import PostgresTransferRenderSeam.*
      import PostgresFrozenTransferRead.{NativeBytes,Query}
      f.db.initialize()
      val root = control(f.db,f.config,"a")
      plant(f.db,root,8,2,0,25)
      val renderer = new Renderer {
        def admit(s: ReadSession,kind: Kind,datum: Query): Admitted = {
          val actual = PostgresTransferDatumRenderer.admit(s,kind,datum)
          new Admitted {
            // Supply a legal per-datum test charge without changing the shipped cap or the real proof.
            val nativeCharge = actual.nativeCharge.copy(expandedBytes=NativeBytes-32L*1024)
            def prove(): Proof = actual.prove()
            def window(expected: ValueRef,offset: Long): Bytes = actual.window(expected,offset)
          }
        }
      }
      val firstKey = f.db.transaction(c => Sql.one(c,"SELECT id FROM ch_chunks WHERE generation=? AND ordinal=1",root.origin)(r =>
        Key(Kind.Piece,Vector(Part.Id(root.origin),Part.Num(1),Part.Id(r.getObject(1,classOf[java.util.UUID]))))).get)
      val fence = current(f.db); val frozen = fence.freeze(request()).unsafeRunSync()
      withVolume(frozen,Vector(Kind.Piece)) { h =>
        val reader = new PostgresFrozenTransferPublication(renderer,h.order)
        prepare(fence,frozen,reader,Vector(Kind.Piece))
        // Start after the product control, so the first selected piece has no legacy posting
        // and the independent portable-word scratch charge does not dominate this test.
        val cut = Key(Kind.Piece,Vector(Part.Id(root.origin),Part.Num(0),Part.Id(root.chunk.id)))
        val after = Cursor(Kind.Piece,ExportWitness.Source(frozen).snapshot,CursorPosition.Keyset(cut))
        def read(bounds: Bounds) = fence.readFrozen(frozen)(s => reader.parents(s,frozen,Kind.Piece,Some(after),bounds)).unsafeRunSync().read.page
        val single = read(Bounds(1,Bounds.Production.bytes))
        assertEquals(single.records.map(key),Vector(firstKey))
        assertEquals(read(Bounds.Production),single)
      }
    }
  }

  test("registered width must match the bits in storage for an admitted vector") {
    checkDamaged(Kind.Piece,Refusal.InvalidRecord) { (db,root) => db.transaction { c =>
      assertEquals(Sql.exec(c,"UPDATE ch_embedding_spaces SET descriptor=jsonb_set(descriptor,'{3}',to_jsonb(?::int)) WHERE id=?",
        root.space.dimensions+1,root.space.space),1)
    }}
  }

  private def checkPieceSeek(s: PostgresTransferFence.ReadSession,planName: String,q: PostgresFrozenTransferRead.Query,
    expected: Int,hasCut: Boolean): Unit = {
    PostgresFrozenTransferPublicationOrder.enableSeeks(s)
    val explained = Sql.one(s.connection,"EXPLAIN (ANALYZE, BUFFERS, FORMAT JSON) "+q.sql,q.args*)(_.getString(1)).get
    val top = chronicle.Wire.parse(explained).asArray.get.head.hcursor.get[io.circe.Json]("Plan").toOption.get
    def nodes(plan: io.circe.Json): Vector[io.circe.Json] =
      plan +: plan.hcursor.get[Vector[io.circe.Json]]("Plans").getOrElse(Vector.empty).flatMap(nodes)
    val heap = nodes(top).map(_.hcursor).filter(_.get[String]("Relation Name").contains("ch_chunks"))
    assertEquals(heap.size,1)
    val scan = heap.head
    val node = scan.get[String]("Node Type").toOption.get
    val rows = scan.get[Double]("Actual Rows").toOption.get
    val loops = scan.get[Int]("Actual Loops").toOption.get
    val rejects = scan.get[Int]("Rows Removed by Filter").getOrElse(0)
    val indexCond = scan.get[String]("Index Cond").toOption.get
    println(s"shipping piece seek $planName: $node rows=$rows loops=$loops rejects=$rejects")
    assert(Set("Index Scan","Index Only Scan")(node))
    assertEquals(rows,expected.toDouble)
    assertEquals(loops,1)
    assertEquals(rejects,0)
    assert(indexCond.contains("generation") && (!hasCut || indexCond.contains("ordinal")))
  }

  test("lookahead refuses an ordinal tie even when the duplicate would be outside the page") {
    owned { f =>
      import PostgresTransferOrderSeam.*
      import PostgresFrozenTransferPublicationOrder.{ids,parentEntry}
      f.db.initialize()
      val root = control(f.db,f.config,"a")
      plant(f.db,root,8,2,0,25)
      // A deliberately torn index/heap fixture: isolate the reader's lookahead from the earlier order walk,
      // which quite properly refuses to prepare a real directory for this source.
      val duplicate = uuid()
      f.db.transaction { c =>
        Sql.exec(c,"""INSERT INTO ch_chunks(id,generation,value,document,ordinal)
          SELECT ?,generation,jsonb_set(value,'{id}',to_jsonb(?::uuid)),document,ordinal
          FROM ch_chunks WHERE generation=? AND ordinal=1""",duplicate,duplicate,root.origin)
        Sql.exec(c,s"""INSERT INTO ${root.space.pieces}(chunk,owner,text_key)
          SELECT ?,r.owner,r.text_key FROM ${root.space.pieces} r JOIN ch_chunks ch ON r.chunk=ch.id
          WHERE ch.generation=? AND ch.ordinal=1 AND ch.id<>?""",duplicate,root.origin,duplicate)
      }
      val fence = current(f.db)
      val frozen = fence.freeze(request()).unsafeRunSync()
      val kind = Kind.Piece
      val index = new PostgresTransferOrderMemory().open(frozen,Set(kind))
      val partition = index.partition(frozen,kind,_ => None)
      val step = Step(Frontier.Start,Frontier.End,Vector(parentEntry(kind,ids(root.origin))),Vector.empty,Set.empty)
      partition.prepare(step); partition.compare(step)
      val reader = new PostgresFrozenTransferPublication(PostgresTransferDatumRenderer,index)
      val meter = new Meter
      scala.util.Using.resource(Database.withFactory(f.config,IndexProfileCatalog.current(f.config),meter)) { traced =>
        val code = intercept[TransferFailure](current(traced).readFrozen(frozen)(s => reader.parents(s,frozen,kind,None,Bounds(2,Bounds.Production.bytes))).unsafeRunSync()).code
        assertEquals(code,Refusal.InvalidDensity)
      }
      fence.readFrozen(frozen)(s => checkPieceSeek(s,"tie lookahead",meter.plans("piece-seek")._2,3,hasCut=false)).unsafeRunSync()
    }
  }

  test("shipping piece seeks cross a sparse ordinal gap and prove the empty successor with indexed work") {
    owned { f =>
      f.db.initialize()
      val root = control(f.db,f.config,"a")
      val tail = 69
      val far = 1000000
      plant(f.db,root,tail,2,0,25)
      val keys = f.db.transaction { c =>
        assertEquals(Sql.exec(c,"UPDATE ch_chunks SET ordinal=? WHERE generation=? AND ordinal=?",far,root.origin,tail),1)
        assertEquals(Sql.exec(c,"UPDATE ch_problem_pieces SET piece_ordinal=? WHERE generation=? AND piece_ordinal=?",far,root.origin,tail),1)
        Sql.rows(c,"SELECT id,ordinal FROM ch_chunks WHERE generation=? AND ordinal>=? ORDER BY ordinal",root.origin,tail-1) { r =>
          Key(Kind.Piece,Vector(Part.Id(root.origin),Part.Num(r.getInt(2)),Part.Id(r.getObject(1,classOf[java.util.UUID]))))
        }.toVector
      }
      val fence = current(f.db); val frozen = fence.freeze(request()).unsafeRunSync()
      withVolume(frozen,Vector(Kind.Piece)) { h =>
        val reader = new PostgresFrozenTransferPublication(PostgresTransferDatumRenderer,h.order)
        prepare(fence,frozen,reader,Vector(Kind.Piece))
        val meter = new Meter
        scala.util.Using.resource(Database.withFactory(f.config,IndexProfileCatalog.current(f.config),meter)) { traced =>
          Vector(("sparse gap",keys.head,keys.tail),("empty successor",keys.last,Vector.empty)).foreach { (label,cut,expected) =>
            meter.plans.clear()
            val after = Cursor(Kind.Piece,ExportWitness.Source(frozen).snapshot,CursorPosition.Keyset(cut))
            val page = current(traced).readFrozen(frozen)(s => reader.parents(s,frozen,Kind.Piece,Some(after),Bounds.Production)).unsafeRunSync().read.page
            assertEquals(page.records.map(key),expected)
            assertEquals(page.next,None)
            fence.readFrozen(frozen)(s => checkPieceSeek(s,label,meter.plans("piece-seek")._2,expected.size,hasCut=true)).unsafeRunSync()
          }
        }
      }
    }
  }

  test("a span prefix crosses passage boundaries in native order and reopens at its exact last key") {
    owned { f =>
      f.db.initialize()
      val root = control(f.db,f.config,"a")
      plant(f.db,root,8,2,0,25)
      val expected = f.db.transaction(c => Sql.rows(c,"""SELECT generation,passage_id,ordinal,message_id,message_position,start_byte,end_byte
        FROM ch_problem_spans ORDER BY generation,passage_id,ordinal""")(r =>
        Record.Span(r.getObject(1,classOf[java.util.UUID]),r.getObject(2,classOf[java.util.UUID]),r.getLong(3),SpanBytes(r.getString(4),r.getInt(5),r.getInt(6),r.getInt(7)))).toVector)
      val fence = current(f.db)
      val frozen = fence.freeze(request()).unsafeRunSync()
      withVolume(frozen,Vector(Kind.Span)) { h =>
        val reader = new PostgresFrozenTransferPublication(PostgresTransferDatumRenderer,h.order)
        prepare(fence,frozen,reader,Vector(Kind.Span))
        val first = fence.readFrozen(frozen)(s => reader.parents(s,frozen,Kind.Span,None,Bounds(44,Bounds.Production.bytes))).unsafeRunSync().read.page
        assertEquals(first.records,expected.take(44))
        val last = first.next.map(c => decodeCursor(encodeCursor(c)))
        assert(last.nonEmpty)
        val rest = f.reopened { reopened =>
          reopened.readFrozen(frozen)(s => reader.parents(s,frozen,Kind.Span,last,Bounds.Production)).unsafeRunSync().read.page
        }
        assertEquals(rest.records,expected.drop(44))
        assertEquals(rest.next,None)
        val eof = Some(Cursor(Kind.Span,ExportWitness.Source(frozen).snapshot,CursorPosition.Keyset(key(expected.last))))
        assertEquals(fence.readFrozen(frozen)(s => reader.parents(s,frozen,Kind.Span,eof,Bounds.Production)).unsafeRunSync().read.page,Page(Vector.empty,None))
        fence.beginCancel(frozen.request.id).unsafeRunSync()
        assertEquals(intercept[TransferFailure](fence.readFrozen(frozen)(s => reader.parents(s,frozen,Kind.Span,eof,Bounds.Production)).unsafeRunSync()).code,Refusal.SourceChanged)
      }
    }
  }
}
