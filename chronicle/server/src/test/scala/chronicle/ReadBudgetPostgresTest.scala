package chronicle

import io.circe.Json
import java.sql.Connection

/** PostgreSQL holds the read budget's measure: its measuring statements charge exactly [[ReadBudget.bytes]]. The
  * statements are the production ones ([[ReadSources.bytes]], the cursor of an admitted [[ReadMaterialization]]); the two
  * expressions that the adapters write out themselves are repeated here as they stand in ArchiveIndex.scala and
  * Database.scala. PostgreSQL only: the definition is pinned without a store by ReadBudgetTest. */
final class ReadBudgetPostgresTest extends munit.FunSuite {
  import ReadBudgetCorpus.*
  private def database(run: Connection => Unit): Unit = PostgresAdapter.database(Fixtures.config())(_.db.transaction(run))
  /** What the measuring query and the admitted cursor charge for one selection, and the rows the cursor hands out. */
  private def measured(c: Connection,query: ReadSources.Query,maximumRows: Int): (Long,Long,List[Json]) = {
    var charged=List.empty[Long]
    val admitted=ReadMaterialization.admitted(new ReadAdmission { def consume(bytes: Long): Unit = charged=charged:+bytes })
    val rows=admitted.selected(c,ReadSources.Selection(query,"1",maximumRows))(identity)
    assertEquals(charged.size,1)
    (ReadSources.bytes(c,query),charged.head,rows)
  }
  private def value(json: Json): ReadSources.Query = ReadSources.Query("SELECT ?::jsonb AS value",List(json.noSpaces))

  test("specified: PostgreSQL charges every value of the corpus the bytes the definition gives it") { database { c =>
    val observed=values.map { entry =>
      val (bytes,charged,rows)=measured(c,value(entry.json),1)
      assertEquals(rows.map(ReadBudget.bytes),List(bytes),entry.label)
      entry.label -> (bytes,charged)
    }
    assertEquals(observed,values.map(entry => entry.label -> (11L+entry.bytes,11L+entry.bytes)))
  }}
  test("specified: PostgreSQL makes every row of the corpus the JSON the definition measures, and charges its bytes") { database { c =>
    val observed=rows.map { entry =>
      val (bytes,charged,returned)=measured(c,ReadSources.Query("SELECT "+entry.columns,Nil),1)
      entry.label -> (returned.map(_.noSpacesSortKeys),bytes,charged)
    }
    assertEquals(observed,rows.map(entry => entry.label -> (List(entry.json.noSpacesSortKeys),entry.bytes,entry.bytes)))
  }}
  test("specified: a selection of several rows is charged the sum of its rows, and an empty one nothing") { database { c =>
    val selection=ReadSources.Query(rows.map(entry => s"SELECT to_jsonb(corpus_row) AS value FROM (SELECT ${entry.columns}) corpus_row").mkString(" UNION ALL "),Nil)
    val (bytes,charged,returned)=measured(c,selection,rows.size)
    assertEquals(returned.size,rows.size)
    assertEquals(bytes,rows.map(entry => 11L+entry.bytes).sum); assertEquals(charged,bytes); assertEquals(returned.map(ReadBudget.bytes).sum,bytes)
    assertEquals(measured(c,ReadSources.Query("SELECT 1 AS n WHERE false",Nil),1),(0L,0L,List.empty[Json]))
  }}
  test("specified: PostgreSQL agrees with the definition on generated values") { database { c =>
    val random=new scala.util.Random(20261130L)
    def scalar(): String = {
      val code=random.nextInt(8) match {
        case 0 => 1+random.nextInt(0x1f)
        case 1 => 0x20+random.nextInt(0x60)
        case 2 => 0x7f+random.nextInt(0x21)
        case 3 => 0x80+random.nextInt(0x780)
        case 4 => 0x800+random.nextInt(0xf800)
        case 5 => 0x10000+random.nextInt(0x100000)
        case 6 => List('"'.toInt,'\\'.toInt,'/'.toInt,0x2028,0x2029)(random.nextInt(5))
        case _ => 1+random.nextInt(Character.MAX_CODE_POINT)
      }
      new String(Character.toChars(if(code>=0xd800 && code<=0xdfff) 'x'.toInt else code))
    }
    def text(): String = List.fill(random.nextInt(12))(scalar()).mkString
    def digits(count: Int): String = List.fill(count)(random.nextInt(10)).mkString
    def number(): Json = {
      val sign=if(random.nextBoolean()) "-" else ""
      val whole=if(random.nextInt(4)==0) "0" else (1+random.nextInt(9)).toString+digits(random.nextInt(20))
      val fraction=if(random.nextBoolean()) "" else "."+digits(1+random.nextInt(12))
      val exponent=if(random.nextInt(3)>0) "" else List("e","E")(random.nextInt(2))+List("","+","-")(random.nextInt(3))+random.nextInt(40).toString
      Wire.parse(sign+whole+fraction+exponent)
    }
    def generated(depth: Int): Json = random.nextInt(if(depth<3) 8 else 5) match {
      case 0 => Json.Null
      case 1 => Json.fromBoolean(random.nextBoolean())
      case 2 => number()
      case 3 => Json.fromDoubleOrNull(random.nextGaussian()*math.pow(10,random.nextInt(40)-20))
      case 4 => Json.fromString(text())
      case 5 => Json.fromValues(List.fill(random.nextInt(5))(generated(depth+1)))
      // PostgreSQL keeps one member of a key: the generated keys are distinct.
      case _ => Json.fromFields(List.fill(random.nextInt(5))(generated(depth+1)).zipWithIndex.map((member,index) => (index.toString+text()) -> member))
    }
    val mismatches=List.fill(400)(generated(0)).flatMap { json =>
      val (bytes,charged,rows)=measured(c,value(json),1)
      val defined=ReadBudget.bytes(Json.obj("value"->json))
      Option.when(bytes!=defined || charged!=defined || rows.map(ReadBudget.bytes)!=List(defined))(s"${json.noSpaces}: PostgreSQL $bytes, cursor $charged, definition $defined")
    }
    assertEquals(mismatches,List.empty[String])
  }}
  test("specified: the archive page and the message page cut are measured by the same rule") { database { c =>
    rows.foreach { entry =>
      // ArchiveIndex.scala: a page row without its uncharged columns.
      val page=Sql.one(c,s"SELECT coalesce(sum(octet_length(convert_to((to_jsonb(p)-ARRAY['indexing_allowed','ann_rows_0']::text[])::text,'UTF8'))::numeric),0) FROM (SELECT ${entry.columns},true AS indexing_allowed,7::bigint AS ann_rows_0) p")(row => ReadSources.checked(row.getBigDecimal(1))).get
      assertEquals(page,entry.bytes,entry.label)
    }
    values.foreach { entry =>
      // Database.scala: the running size by which a message page is cut.
      val cut=Sql.one(c,"SELECT sum(octet_length(convert_to(jsonb_build_object('value',p.value)::text,'UTF8'))) FROM (SELECT ?::jsonb AS value) p",entry.json.noSpaces)(_.getLong(1)).get
      assertEquals(cut,11L+entry.bytes,entry.label)
    }
  }}
}
