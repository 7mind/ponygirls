package chronicle

import io.circe.Json
import java.sql.{Connection,SQLException}

/** What every space of the form `text` rests on (docs/drafts/20261205-2200-chronicle-distinct-vectors-spec.md): a
  * text's key (SV.R3), the stored type's rounding (SV.R4), the conversion of a query's vector (SV.R15), the names of
  * a space's relations (SV.R25), and that a session's owner does not change (SV.R28). The values that PostgreSQL
  * computes are asked of the suite's database. */
final class TextVectorTablesTest extends munit.FunSuite {
  private def database(run: PostgresStore => Unit): Unit = PostgresAdapter.database(Fixtures.config())(run)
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
