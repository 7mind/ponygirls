package chronicle

import io.circe.Json
import java.sql.{Connection,SQLException}

/** The tables of a space of the form `text`, and what every such space rests on
  * (docs/drafts/20261205-2200-chronicle-distinct-vectors-spec.md): the space's two tables with their indexes and the
  * trigger as a start makes them, and what the tables refuse (SV.R2); the queue that every reference leaves its key
  * in when it goes (SV.R18, the negative case N14); the helper of invariant I1T (SV.R5); a text's key (SV.R3), the
  * stored type's rounding (SV.R4), the conversion of a query's vector (SV.R15), the names of a space's relations
  * (SV.R25), and that a session's owner does not change (SV.R28). On the suite's database, the configured space
  * planted in the form `text` where a case needs its tables (PostgresAdapter.database with the form); the values
  * that PostgreSQL computes are asked of that database. */
final class TextVectorTablesTest extends munit.FunSuite {
  private def database(run: PostgresStore => Unit): Unit = PostgresAdapter.database(Fixtures.config())(run)
  /** A store whose configured space is of the form `text`, with the space. */
  private def text(run: (PostgresStore,StoredVector.Text) => Unit): Unit = PostgresAdapter.database(Fixtures.config(),SpaceForm.Text) { store =>
    val space=store.db.transaction(StoredVector.of(_,EmbeddingSpaceDescriptor.from(store.config.embedding).id))
    space match { case Some(text: StoredVector.Text) => run(store,text); case other => fail(s"the configured space of a store of the form text is $other") }
  }
  private def execute(c: Connection,sql: String): Unit = scala.util.Using.resource(c.createStatement())(statement => { statement.execute(sql); () })
  private def state(body: => Any): String = intercept[SQLException](body).getSQLState
  /** A unit vector of the fixtures' dimensions along one axis, as a statement is given one: the store's conversion
    * leaves it as it is (the specification's section 17, A14), so that the statements of the cases, which cast it
    * alone, plant what the store would. */
  private def unit(dimensions: Int,at: Int): String = (0 until dimensions).map(i => if(i==at) "1" else "0").mkString("[",",","]")
  /** Chunks of no generation, planted with `texts`: what a reference needs of a chunk is its row. */
  private def chunks(c: Connection,texts: List[String]): List[java.util.UUID] = texts.map { text =>
    Sql.one(c,"INSERT INTO ch_chunks(id,value,document,embedding,ordinal) VALUES(gen_random_uuid(),jsonb_build_object('text',?::text),to_tsvector('english',''),NULL,0) RETURNING id",text)(_.getObject(1,classOf[java.util.UUID])).get
  }
  private def queued(c: Connection): List[(String,String,String)] = Sql.rows(c,"SELECT space,owner,encode(text_key,'hex') FROM ch_text_erasures ORDER BY id")(r => (r.getString(1),r.getString(2),r.getString(3)))
  /** A connection to the suite's database, outside the service's pool: a statement's own SQLSTATE reaches the case. */
  private def connected(run: Connection => Unit): Unit = { PostgresAdapter.required(); OwnedDatabase.connected(Fixtures.config())(run) }
  private def bits(values: Seq[Float]): Vector[Int] = values.map(java.lang.Float.floatToIntBits).toVector
  /** `text`, a vector as a statement is given one, as the type `halfvec` stores it: its components, each the 4-byte
    * float of its 2-byte value. */
  private def stored(c: Connection,text: String,dimensions: Int): Vector[Float] =
    Sql.one(c,s"SELECT (?::halfvec($dimensions))::real[]",text)(_.getArray(1).getArray.asInstanceOf[Array[java.lang.Float]].toVector.map(_.floatValue)).get
  private def half(bits: Int): Float = java.lang.Float.float16ToFloat(bits.toShort)
  private val infinity = 0x7c00

  test("SV.R28: an update that changes ch_sources.owner is refused, and one that names the column with its own value is not") { database { store =>
    val session=store.archive.ingest("a",Fixtures.snapshot()).sessionId
    def owner(): Option[String] = store.db.transaction(c => Sql.one(c,"SELECT owner FROM ch_sources WHERE id=?",session)(_.getString(1)))
    connected { c =>
      val refused=intercept[org.postgresql.util.PSQLException](Sql.exec(c,"UPDATE ch_sources SET owner='b' WHERE id=?",session))
      assertEquals((refused.getSQLState,refused.getServerErrorMessage.getMessage),("23514","immutable source owner"))
      assertEquals(owner(),Some("a"))
      assertEquals(Sql.exec(c,"UPDATE ch_sources SET owner=owner WHERE id=?",session),1)
      assertEquals(Sql.exec(c,"UPDATE ch_sources SET owner='a',tombstone=tombstone WHERE id=?",session),1)
      assertEquals(owner(),Some("a"))
    }
  }}

  test("SV.R2: the start under a space of the form text makes its two tables, its index, the references' index and its trigger, as the specification has them, and a second start leaves them") { text { (store,text) =>
    def made(): List[String] = store.db.transaction { c =>
      def lines(sql: String,args: Sql.Param*): List[String] = Sql.rows(c,sql,args*)(_.getString(1))
      List(text.vectors,text.pieces).flatMap { table =>
        lines("SELECT ?||' '||a.attname||' '||format_type(a.atttypid,a.atttypmod)||' notnull='||a.attnotnull FROM pg_attribute a WHERE a.attrelid=to_regclass(?) AND a.attnum>0 AND NOT a.attisdropped ORDER BY a.attnum",table,table)++
          lines("SELECT ?||' '||pg_get_constraintdef(oid) FROM pg_constraint WHERE conrelid=to_regclass(?) AND contype<>'n' ORDER BY 1",table,table)++
          lines("SELECT ?||' '||array_to_string(reloptions,',') FROM pg_class WHERE oid=to_regclass(?) AND reloptions IS NOT NULL",table,table)++
          lines("SELECT pg_get_indexdef(indexrelid) FROM pg_index WHERE indrelid=to_regclass(?) AND NOT indisprimary ORDER BY 1",table)++
          lines("SELECT pg_get_triggerdef(oid) FROM pg_trigger WHERE tgrelid=to_regclass(?) AND NOT tgisinternal AND tgname NOT LIKE 'text\\_vector\\_test%' ORDER BY 1",table)
      }
    }
    def identities(): List[String] = store.db.transaction(c => Sql.rows(c,"SELECT r.relname||' '||r.oid FROM pg_class r WHERE r.relname=ANY(?::text[]) UNION ALL SELECT t.tgname||' '||t.oid FROM pg_trigger t WHERE t.tgname=? ORDER BY 1",
      List(text.vectors,text.index,text.pieces,text.piecesIndex).mkString("{",",","}"),text.trigger)(_.getString(1)))
    val (v,p,d)=(text.vectors,text.pieces,text.dimensions)
    assertEquals(made(),List(
      s"$v owner text notnull=true",s"$v text_key bytea notnull=true",s"$v embedding halfvec($d) notnull=true",
      s"$v CHECK ((l2_norm(embedding) > (0)::double precision))",s"$v CHECK ((octet_length(text_key) = 32))",s"$v PRIMARY KEY (owner, text_key)",
      s"$v autovacuum_vacuum_scale_factor=0,autovacuum_vacuum_threshold=100000",
      s"CREATE INDEX ${text.index} ON public.$v USING hnsw (embedding halfvec_cosine_ops)",
      s"$p chunk uuid notnull=true",s"$p owner text notnull=true",s"$p text_key bytea notnull=true",
      s"$p FOREIGN KEY (chunk) REFERENCES ch_chunks(id) ON DELETE CASCADE",s"$p FOREIGN KEY (owner, text_key) REFERENCES $v(owner, text_key)",s"$p PRIMARY KEY (chunk)",
      s"CREATE INDEX ${text.piecesIndex} ON public.$p USING btree (owner, text_key)",
      s"CREATE TRIGGER ${text.trigger} AFTER DELETE ON public.$p FOR EACH ROW EXECUTE FUNCTION ch_queue_text_erasure('${text.space}')"))
    val first=identities()
    assertEquals(first.size,5,first.toString)
    store.lifecycle.start(store.declaration(store.config),_ => ())
    assertEquals(identities(),first)
  }}

  test("SV.R2: the vector table refuses a vector of other dimensions, a key of another length and a vector of norm zero; a vector to which a reference exists cannot be deleted, and without the reference it can") { text { (store,text) => connected { c =>
    val (d,key)=(text.dimensions,StoredVector.key("a text"))
    def vector(key: String,value: String): Int = Sql.exec(c,s"INSERT INTO ${text.vectors}(owner,text_key,embedding) VALUES('a',decode(?,'hex'),?::${text.parameter})",key,value)
    assertEquals(state(Sql.exec(c,s"INSERT INTO ${text.vectors}(owner,text_key,embedding) VALUES('a',decode(?,'hex'),?::halfvec)",key,unit(d+1,0))),"22000","other dimensions")
    assertEquals(state(vector(key.take(62),unit(d,0))),"23514","a key of 31 bytes")
    assertEquals(state(vector(key+"00",unit(d,0))),"23514","a key of 33 bytes")
    assertEquals(state(vector(key,(0 until d).map(_ => "0").mkString("[",",","]"))),"23514","norm zero")
    assertEquals(state(vector(key,(0 until d).map(_ => "1e-30").mkString("[",",","]"))),"23514","norm zero as 2-byte floats")
    assertEquals(Sql.one(c,s"SELECT count(*) FROM ${text.vectors}")(_.getInt(1)),Some(0))
    assertEquals(vector(key,unit(d,0)),1)
    val List(chunk)=chunks(c,List("a text"))
    assertEquals(Sql.exec(c,s"INSERT INTO ${text.pieces}(chunk,owner,text_key) VALUES(?,'a',decode(?,'hex'))",chunk,key),1)
    val List(other)=chunks(c,List("a text"))
    assertEquals(state(Sql.exec(c,s"INSERT INTO ${text.pieces}(chunk,owner,text_key) VALUES(?,'b',decode(?,'hex'))",other,key)),"23503","the vector is another owner's")
    assertEquals(state(Sql.exec(c,s"DELETE FROM ${text.vectors}")),"23503")
    assertEquals(Sql.one(c,s"SELECT count(*) FROM ${text.vectors}")(_.getInt(1)),Some(1))
    assertEquals(Sql.exec(c,s"DELETE FROM ${text.pieces} WHERE chunk=?",chunk),1)
    assertEquals(Sql.exec(c,s"DELETE FROM ${text.vectors}"),1)
  }}}

  test("N14, SV.R18: a reference that is deleted by hand, and one that goes with its chunk, leave their keys in the queue under their space and owner, in each of two spaces of the form text; the queue takes a key twice") { text { (store,first) =>
    // A second space of the form text: its row as a start registers one, its tables by the fixture's registration.
    val next=store.config.copy(embedding=store.config.embedding.copy(revision="text-vector-tables"))
    val descriptor=EmbeddingSpaceDescriptor.from(next.embedding)
    store.db.transaction { c => Sql.exec(c,"INSERT INTO ch_embedding_spaces(id,descriptor,vector_form) VALUES(?,?::jsonb,'text')",descriptor.id,descriptor.json.noSpaces); () }
    store.register(next)
    val second=StoredVector.Text(descriptor.id,next.embedding.dimensions)
    assertNotEquals(first.pieces,second.pieces)
    connected { c =>
      val keys=List("one","two").map(StoredVector.key)
      val expected=List(first,second).flatMap { text =>
        val List(a,b,again)=chunks(c,List("one","two","one"))
        List("a" -> keys(0),"b" -> keys(1)).foreach((owner,key) => Sql.exec(c,s"INSERT INTO ${text.vectors}(owner,text_key,embedding) VALUES(?,decode(?,'hex'),?::${text.parameter})",owner,key,unit(text.dimensions,0)))
        List((a,"a",keys(0)),(b,"b",keys(1)),(again,"a",keys(0))).foreach((chunk,owner,key) => Sql.exec(c,s"INSERT INTO ${text.pieces}(chunk,owner,text_key) VALUES(?,?,decode(?,'hex'))",chunk,owner,key))
        assertEquals(Sql.exec(c,s"DELETE FROM ${text.pieces} WHERE chunk=?",a),1)
        assertEquals(Sql.exec(c,"DELETE FROM ch_chunks WHERE id=?",b),1)
        assertEquals(Sql.exec(c,"DELETE FROM ch_chunks WHERE id=?",again),1)
        assertEquals(Sql.one(c,s"SELECT count(*) FROM ${text.pieces}")(_.getInt(1)),Some(0))
        List((text.space,"a",keys(0)),(text.space,"b",keys(1)),(text.space,"a",keys(0)))
      }
      assertEquals(queued(c),expected)
    }
  }}

  test("SV.R5: the helper of invariant I1T reads a published session of a text space as whole, and counts each break that is planted: a piece without a reference, a reference that outlives its piece's use, a reference under another key, under another owner, a vector in a chunk's row and in a search row, a reference of a chunk of another space, and an updated vector row") { text { (store,text) =>
    store.archive.ingest("a",Fixtures.snapshot())
    assert(ArchiveStateFixtures.switched(store,ArchiveStateFixtures.claim(store,"a")))
    def broken(): List[String] = store.db.transaction(TextVectorInvariant.broken).map(_.takeWhile(_!=':'))
    // The session's rows as a publication of a text space leaves them, whatever this build's publication wrote: no
    // vector in a row, a vector row for each text of the owner and a reference for each piece.
    store.db.transaction { c =>
      Sql.exec(c,s"TRUNCATE ${text.pieces},${text.vectors}")
      Sql.exec(c,"UPDATE ch_chunks SET embedding=NULL"); Sql.exec(c,"UPDATE ch_search_chunks SET embedding=NULL")
      Sql.exec(c,s"INSERT INTO ${text.vectors}(owner,text_key,embedding) SELECT 'a',keys.key,?::${text.parameter} FROM (SELECT DISTINCT sha256(convert_to(value->>'text','UTF8')) AS key FROM ch_chunks) keys",unit(text.dimensions,0))
      Sql.exec(c,s"INSERT INTO ${text.pieces}(chunk,owner,text_key) SELECT id,'a',sha256(convert_to(value->>'text','UTF8')) FROM ch_chunks")
    }
    assert(store.searchRows.entries>0)
    assertEquals(broken(),Nil)
    /** `planted`, in a transaction that is rolled back once the helper has read it. */
    def counted(expected: List[String])(planted: Connection => Unit): Unit = {
      store.db.transaction { c =>
        val planting=c.setSavepoint()
        planted(c)
        assertEquals(TextVectorInvariant.broken(c).map(_.takeWhile(_!=':')).distinct,expected)
        c.rollback(planting)
      }
      assertEquals(broken(),Nil)
    }
    val other=StoredVector.key("another text")
    counted(List("a served, staged or held piece without a reference"))(c => { Sql.exec(c,s"DELETE FROM ${text.pieces}"); () })
    counted(List("a reference of a piece that is neither served, staged nor held")) { c =>
      Sql.exec(c,"UPDATE ch_sources SET published=NULL"); Sql.exec(c,"DELETE FROM ch_search_chunks"); ()
    }
    counted(List("a reference under another key than its text's")) { c =>
      Sql.exec(c,s"INSERT INTO ${text.vectors}(owner,text_key,embedding) VALUES('a',decode(?,'hex'),?::${text.parameter})",other,unit(text.dimensions,0))
      Sql.exec(c,s"UPDATE ${text.pieces} SET text_key=decode(?,'hex')",other); ()
    }
    counted(List("a reference under another owner than its session's")) { c =>
      Sql.exec(c,s"INSERT INTO ${text.vectors}(owner,text_key,embedding) SELECT 'b',text_key,embedding FROM ${text.vectors}")
      Sql.exec(c,s"UPDATE ${text.pieces} SET owner='b'"); ()
    }
    counted(List("a chunk with a vector in its row"))(c => { Sql.exec(c,"UPDATE ch_chunks SET embedding=?::vector",unit(text.dimensions,0)); () })
    counted(List("a search row with a vector in its row"))(c => { Sql.exec(c,"UPDATE ch_search_chunks SET embedding=?::vector",unit(text.dimensions,0)); () })
    counted(List("a reference of a chunk of another space")) { c =>
      val uuid: java.sql.ResultSet => java.util.UUID = _.getObject(1,classOf[java.util.UUID])
      val generation=Sql.one(c,"INSERT INTO ch_generations(id,session_id,revision,profile,passage_format,passage_count,run_id) SELECT gen_random_uuid(),s.id,s.revision,'a profile of no registered space','ContextAwareProblems',0,gen_random_uuid() FROM ch_sources s RETURNING id")(uuid).get
      val chunk=Sql.one(c,"INSERT INTO ch_chunks(id,generation,value,document,embedding,ordinal) VALUES(gen_random_uuid(),?,jsonb_build_object('text','another text'),to_tsvector('english',''),NULL,0) RETURNING id",generation)(uuid).get
      Sql.exec(c,s"INSERT INTO ${text.vectors}(owner,text_key,embedding) VALUES('a',decode(?,'hex'),?::${text.parameter})",other,unit(text.dimensions,0))
      Sql.exec(c,s"INSERT INTO ${text.pieces}(chunk,owner,text_key) VALUES(?,'a',decode(?,'hex'))",chunk,other); ()
    }
    counted(List("a vector row updated"))(c => { Sql.exec(c,s"UPDATE ${text.vectors} SET embedding=embedding"); () })
  }}

  test("SV.R5: the helper of invariant I1T does not pass over a registered space of the form text of which a table is missing: under a published session it names the space with its vector table dropped and with its reference table dropped, and a case that ends so fails by the adapter's assertion of the invariant") {
    var space=Option.empty[String]
    val ended=intercept[AssertionError](text { (store,text) =>
      space=Some(text.space)
      store.archive.ingest("a",Fixtures.snapshot())
      assert(ArchiveStateFixtures.switched(store,ArchiveStateFixtures.claim(store,"a")))
      assert(store.searchRows.entries>0)
      val missing=List(s"a registered space of the form text without its two tables: ${text.space}")
      assertEquals(store.db.transaction(TextVectorInvariant.broken),Nil)
      // The vector table, and with it the foreign key of the references; taken back once the helper has read it.
      store.db.transaction { c =>
        val planting=c.setSavepoint()
        execute(c,s"DROP TABLE ${text.vectors} CASCADE")
        assertEquals(TextVectorInvariant.broken(c),missing)
        c.rollback(planting)
      }
      assertEquals(store.db.transaction(TextVectorInvariant.broken),Nil)
      // The reference table stays dropped when the case ends: every served piece of the session is without a reference.
      store.db.transaction(execute(_,s"DROP TABLE ${text.pieces}"))
      assertEquals(store.db.transaction(TextVectorInvariant.broken),missing)
    })
    assertEquals(Option(ended.getMessage),space.map(id => s"the case ended with invariant I1T of a text space broken: a registered space of the form text without its two tables: $id"))
  }

  test("SV.R3: a text's key is the SHA-256 of its bytes as UTF-8, 32 bytes as 64 hexadecimal digits: for generated texts it is the SQL hash of the text that a chunk's value holds") { connected { c =>
    assertEquals(StoredVector.key(""),"e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855")
    assertEquals(StoredVector.key("abc"),"ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad")
    val random=new scala.util.Random(20261206L)
    // Code points of one, two, three and four bytes as UTF-8, among them what a JSON text escapes; neither U+0000
    // nor a surrogate, which no store holds.
    def point(): Int = random.nextInt(6) match {
      case 0 => random.between(1,0x80)
      case 1 => List('"'.toInt,'\\'.toInt,'\n'.toInt,'\t'.toInt,0x7f,0x85,0x2028)(random.nextInt(7))
      case 2 => random.between(0x80,0x800)
      case 3 => val value=random.between(0x800,0x10000); if(value>=0xd800 && value<0xe000) 0x4e2d else value
      case 4 => random.between(0x10000,0x110000)
      case _ => List(0x301,0x200d,0xfe0f,0x1f3fd)(random.nextInt(4))
    }
    val texts=Vector.fill(400)(new String(Array.fill(random.between(0,40))(point()).flatMap(Character.toChars)))
    assert(texts.distinct.size>300 && texts.exists(_.exists(Character.isHighSurrogate)))
    texts.foreach { text =>
      val value=Json.obj("text"->Json.fromString(text)).noSpaces
      val (hash,bytes)=Sql.one(c,"SELECT encode(sha256(convert_to(?::jsonb->>'text','UTF8')),'hex'),octet_length(decode(?,'hex'))",value,StoredVector.key(text))(r => (r.getString(1),r.getInt(2))).get
      assertEquals((StoredVector.key(text),bytes),(hash,32),value)
    }
  }}

  test("SV.R4: half rounds a value as the type halfvec stores the text of it, to a 4-byte float and that to a 2-byte one, for generated values and at the ties of the second step; what it makes infinite the type refuses") { connected { c =>
    val random=new scala.util.Random(20261206L)
    val scattered=Vector.fill(4000)((if(random.nextBoolean()) 1.0 else -1.0)*random.nextDouble()*math.pow(10,random.between(-9,5).toDouble))
    // Around the type's own values: a 2-byte float, the middle between it and the next one, and the 8-byte floats
    // beside that middle, which the first step rounds onto it: the second step then meets a tie.
    val ties=Vector.fill(500)(random.between(0,infinity-1)).flatMap { low =>
      val middle=(half(low).toDouble+half(low+1).toDouble)/2
      Vector(half(low).toDouble,middle,Math.nextUp(middle),Math.nextDown(middle))
    }
    val edges=Vector(0.0,-0.0,1.0,-1.0,0.1,1.0/3,65504.0,65519.99,-65519.99,math.pow(2,-24),math.pow(2,-25),Math.nextUp(math.pow(2,-25)),1e-30,-1e-30,1e-300)
    val values=scattered++ties++ties.map(-_)++edges
    assert(values.forall(value => math.abs(value)<65520))
    values.grouped(500).foreach { part =>
      assertEquals(bits(part.map(StoredVector.half)),bits(stored(c,part.mkString("[",",","]"),part.size)),part.toString)
    }
    // The last two: the first step rounds the 8-byte float beside half the smallest 2-byte float onto that half, a tie
    // of the second step, which goes to the even side, zero; one and a half times that half is past the tie.
    assertEquals(bits(List(65519.99,0.1,Math.nextUp(math.pow(2,-25)),1.5*math.pow(2,-25)).map(StoredVector.half)),bits(List(65504.0f,0.0999755859375f,0.0f,5.9604645E-8f)))
    List(65520.0,-65520.0,1e39,Double.MaxValue).foreach { beyond =>
      assert(StoredVector.half(beyond).isInfinite,beyond.toString)
      assertEquals(intercept[SQLException](stored(c,s"[$beyond]",1)).getSQLState,"22003",beyond.toString)
    }
  }}

  test("SV.R15: a query's vector of a text space is its unit vector, computed in 8-byte floats and rounded as the type rounds: the type takes it as it is; a component of 100,000 and components of 1e-30 give the unit vector of their direction; what the check of a query's vector refuses is refused") { connected { c =>
    val width=16; val space=StoredVector.Text("ab"*32,width)
    val random=new scala.util.Random(20261206L)
    val vectors=Vector.fill(200)(List.fill(width)(random.nextGaussian()*math.pow(10,random.between(-30,30).toDouble)))
    vectors.foreach { vector =>
      val norm=math.sqrt(vector.map(value => value*value).sum)
      val converted=space.query(vector)
      assertEquals(bits(converted),bits(vector.map(value => StoredVector.half(value/norm))),vector.toString)
      assertEquals(bits(stored(c,converted.mkString("[",",","]"),width)),bits(converted),vector.toString)
    }
    val four=StoredVector.Text("ab"*32,4)
    assertEquals(four.query(List(100000.0,0.0,0.0,0.0)),Vector(1.0f,0.0f,0.0f,0.0f))
    assertEquals(four.query(List.fill(4)(1e-30)),Vector.fill(4)(0.5f))
    assertEquals(four.query(List(3.0,4.0,0.0,0.0)),Vector(0.60009765625f,0.7998046875f,0.0f,0.0f))
    assertEquals(four.query(List(3e38,-3e38,1e-30,0.0)),Vector(0.70703125f,-0.70703125f,0.0f,0.0f))
    List(List(1.0,0.0,0.0),List(1.0,0.0,0.0,0.0,0.0),List(Double.NaN,0.0,0.0,0.0),List(1e39,0.0,0.0,0.0),List(1e-50,0.0,0.0,0.0),List.fill(4)(0.0)).foreach { refused =>
      val error=intercept[DomainError](four.query(refused))
      assertEquals((error.code,error.detail),("invalid","invalid search vector dimension/value"),refused.toString)
    }
  }}

  test("SV.R4 as amended (A14), SV.R15: one function converts a stored vector and a query's: of a vector that has a direction the store's conversion gives what the query's gives; one that has none, or is of other dimensions, is no vector of the conversion, internal, where the check of a query's vector refuses it, invalid, and the check of a batch says that it is not stored") {
    val four=StoredVector.Text("ab"*32,4)
    val random=new scala.util.Random(20261207L)
    val vectors=Vector.fill(200)(List.fill(4)(random.nextGaussian()*math.pow(10,random.between(-30,30).toDouble)))++Vector(List(100000.0,0.0,0.0,0.0),List.fill(4)(1e-30),List(0.0,java.lang.Float.MIN_VALUE.toDouble,0.0,0.0))
    vectors.foreach { vector =>
      assert(four.storable(vector),vector.toString)
      assertEquals(bits(four.unit(vector)),bits(four.query(vector)),vector.toString)
    }
    val directionless=List(List(Double.NaN,0.0,0.0,0.0),List(1e39,0.0,0.0,0.0),List(Double.NegativeInfinity,0.0,0.0,0.0),List(1e-50,0.0,0.0,0.0),List.fill(4)(0.0))
    assertEquals(directionless.map(four.storable),directionless.map(_ => false))
    (directionless++List(List(1.0,0.0,0.0),List(1.0,0.0,0.0,0.0,0.0))).foreach { refused =>
      assertEquals(intercept[DomainError](four.unit(refused)).code,"internal",refused.toString)
      assertEquals(intercept[DomainError](four.query(refused)).code,"invalid",refused.toString)
    }
  }

  test("SV.R25: the relations of a text space are named by the first 32 hexadecimal digits of its id, within the 63 bytes of an identifier; a value of the form is made of the id and the dimensions of a registered space alone") {
    val id="0123456789abcdef"*4; val space=StoredVector.Text(id,768)
    assertEquals(List(space.vectors,space.index,space.pieces,space.piecesIndex,space.trigger,space.parameter,space.lock("owner a")),
      List("ch_text_vectors_0123456789abcdef0123456789abcdef","ch_text_vectors_0123456789abcdef0123456789abcdef_hnsw","ch_text_pieces_0123456789abcdef0123456789abcdef",
        "ch_text_pieces_0123456789abcdef0123456789abcdef_text","ch_text_pieces_0123456789abcdef0123456789abcdef_removed","halfvec(768)",s"text-vectors:$id:owner a"))
    assert(List(space.vectors,space.index,space.pieces,space.piecesIndex,space.trigger).forall(_.length<=63))
    List((id.take(63),768),(id+"0",768),(id.toUpperCase,768),(id.take(62)+"';",768),(id,0),(id,4001)).foreach { (other,dimensions) =>
      assertEquals(intercept[DomainError](StoredVector.Text(other,dimensions)).code,"internal",s"$other $dimensions")
    }
  }
}
