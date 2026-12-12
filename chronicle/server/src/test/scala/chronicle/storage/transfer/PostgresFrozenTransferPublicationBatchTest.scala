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
    plant(f.db,root,8,2,0)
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
      plant(f.db,root,8,2,0)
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

  test("registered width must match the bits in storage for an admitted vector") {
    checkDamaged(Kind.Piece,Refusal.InvalidRecord) { (db,root) => db.transaction { c =>
      assertEquals(Sql.exec(c,"UPDATE ch_embedding_spaces SET descriptor=jsonb_set(descriptor,'{3}',to_jsonb(?::int)) WHERE id=?",
        root.space.dimensions+1,root.space.space),1)
    }}
  }

  test("lookahead refuses an ordinal tie even when the duplicate would be outside the page") {
    owned { f =>
      import PostgresTransferOrderSeam.*
      import PostgresFrozenTransferPublicationOrder.{ids,parentEntry}
      f.db.initialize()
      val root = control(f.db,f.config,"a")
      plant(f.db,root,8,2,0)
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
      val code = intercept[TransferFailure](fence.readFrozen(frozen)(s => reader.parents(s,frozen,kind,None,Bounds(2,Bounds.Production.bytes))).unsafeRunSync()).code
      assertEquals(code,Refusal.InvalidDensity)
    }
  }

  test("a span prefix crosses passage boundaries in native order and reopens at its exact last key") {
    owned { f =>
      f.db.initialize()
      val root = control(f.db,f.config,"a")
      plant(f.db,root,8,2,0)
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
