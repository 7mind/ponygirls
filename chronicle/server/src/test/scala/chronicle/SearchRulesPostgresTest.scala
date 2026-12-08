package chronicle

import chronicle.api.*
import io.circe.Json
import java.nio.charset.StandardCharsets.UTF_8
import java.sql.{Connection,ResultSet}
import java.time.Instant
import java.util.{Locale,UUID}
import scala.util.{Failure,Random,Success,Try,Using}

/** PostgreSQL holds the rules of search and of the archive that the storage port fixes (owner decision Q254; slice F8 of
  * the storage ports): over generated inputs, what it computes in SQL is what the backend-neutral definitions say. Each
  * case names its definition. The first four ask PostgreSQL the expressions as the adapters write them; the others ask
  * the production adapters ([[PostgresSearch]], [[PostgresArchiveIndex]]) over a store the case ingested and published,
  * and apply the definition to what the case stored; the last two ask PostgresExpressionHintStore and
  * [[PostgresActivity]], whose orders are the same text order, over rows their fixtures plant. PostgreSQL only: the
  * in-memory indexes apply the definitions themselves, and what a page is beside these rules is the contracts' of both
  * stores (SearchIndexContract).
  *
  * Every generator is seeded, so a case's inputs are the same in every run; the ids a store gives its sessions are not,
  * and no input is derived from one. A case compares every input before it fails: its failure says how many inputs it
  * compared, how many differed and the first of those. */
final class SearchRulesPostgresTest extends munit.FunSuite {
  private def connection(run: Connection => Unit): Unit = PostgresAdapter.database(Fixtures.config())(_.db.transaction(run))
  private def database(run: PostgresStore => Unit): Unit = PostgresAdapter.database(Fixtures.config())(run)

  /** Where PostgreSQL and a definition differ: how often, and the first places. */
  private final class Differences {
    private var count=0
    private val first=List.newBuilder[String]
    def add(place: => String): Unit = { if(count<6) first+=place; count+=1 }
    def result: (Int,List[String]) = (count,first.result())
  }
  private val none=(0,List.empty[String])
  /** A seeded source of inputs. */
  private final class Generator(seed: Long) {
    val random=new Random(seed)
    def pick[A](values: IndexedSeq[A]): A = values(random.nextInt(values.size))
    def sample[A](values: IndexedSeq[A],count: Int): List[A] = List.fill(count)(pick(values))
    /** True once in `one` times. */
    def chance(one: Int): Boolean = random.nextInt(one)==0
    def between(minimum: Int,maximum: Int): Int = minimum+random.nextInt(maximum-minimum+1)
    /** A scalar value a store holds: not U+0000 and no surrogate. */
    def scalar(): Int = { val point=1+random.nextInt(Character.MAX_CODE_POINT); if(point>=Character.MIN_SURROGATE && point<=Character.MAX_SURROGATE) 0x4e2d else point }
    def text(alphabet: IndexedSeq[Int],minimum: Int,maximum: Int): String = { val size=between(minimum,maximum); new String(Array.fill(size)(pick(alphabet)),0,size) }
    /** A run of at most `maximum` code points of a text that has one. */
    def slice(value: String,maximum: Int): String = {
      val all=points(value); val size=math.min(all.length,between(1,maximum)); val from=random.nextInt(all.length-size+1)
      new String(all,from,size)
    }
  }
  private def text(points: Int*): String = new String(points.toArray,0,points.size)
  private def points(value: String): Array[Int] = value.codePoints().toArray
  private def cut(points: Array[Int],from: Int,until: Int): String = new String(points,from,until-from)
  private def utf8(value: String): Int = value.getBytes(UTF_8).length
  /** A text by its code points, for a failure's message; a long one by its first ones and its length. */
  private def show(value: String): String = {
    val all=points(value); val shown=all.take(16).map(point => f"U+$point%04X").mkString(" ")
    if(all.isEmpty) "(empty)" else if(all.length>16) s"$shown ... (${all.length} code points)" else shown
  }
  private def array(values: Seq[String]): String = Json.fromValues(values.map(Json.fromString)).noSpaces
  private def pairs(values: Seq[(String,String)]): String = Json.fromValues(values.map((left,right) => Json.arr(Json.fromString(left),Json.fromString(right)))).noSpaces
  /** The rows of a statement too large to hold at once, each handed to `row`; returns their number. */
  private def scan(c: Connection,sql: String)(row: ResultSet => Unit): Int = Using.resource(c.prepareStatement(sql)) { statement =>
    statement.setFetchSize(10000)
    Using.resource(statement.executeQuery()) { rows => var count=0; while(rows.next()) { row(rows); count+=1 }; count }
  }

  /** The two collations under which PostgreSQL orders what the port orders: the tag catalog's ([[PostgresSearch]]), and
    * the one of the archive's folded sort keys and of a row's tags ([[PostgresArchiveIndex]]). */
  private val collations=List("\"C\"","pg_unicode_fast")
  /** Every scalar value PostgreSQL holds: all but U+0000. */
  private val scalars="generate_series(1,1114111) cp WHERE cp NOT BETWEEN 55296 AND 57343"
  private val scalarCount=Character.MAX_CODE_POINT-(Character.MAX_SURROGATE-Character.MIN_SURROGATE+1)
  /** ASCII in both cases, the first and the last code point of each UTF-8 length, the code points on each side of the
    * surrogates and the ends of the planes (U+E000 to U+FFFF come before U+10000 by code point and after it by UTF-16
    * unit), a combining mark, a capital and a small sigma. */
  private val orderAlphabet=Vector[Int]('A','Z','a','z','0','9',' ','!','~',0x7f,0x80,0xe9,0x7ff,0x800,0x301,0x3a3,0x3c3,0xd7ff,0xe000,0xfffd,0xffff,0x10000,0x10400,0x1f600,0x10ffff)
  /** The characters the fold has a rule for (the sigmas, U+0130 with the letters and the mark beside it, the sharp s in
    * both cases, a letter with its combining sequence, letters outside the BMP, a titlecase letter, the Kelvin sign),
    * what a capital sigma's form is read from (cased letters, an apostrophe, a full stop, a modifier letter, a digit, a
    * space) and the three characters LIKE gives a meaning to. */
  private val foldAlphabet=Vector[Int]('a','b','A','B','i','I',0x130,0x131,0x307,0x3a3,0x3a3,0x3c3,0x3c2,0x391,0x3b1,0xdf,0x1e9e,'s','S',0xe9,0xc9,'e','E',0x301,'\'','.',0x2b0,'1',' ','%','_','\\',0x10400,0x10428,0x1f600,0x212a,'k',0x1c5)

  test("specified: PostgreSQL orders every scalar value alone as TextOrder.codePoints does, under \"C\" and under pg_unicode_fast") { connection { c =>
    val differing=new Differences
    val counts=collations.map { collation =>
      var before=Option.empty[String]
      // The definition is an order, so the one list that ascends strictly under it is the list it sorts these texts into.
      scan(c,s"SELECT cp FROM $scalars ORDER BY chr(cp) COLLATE $collation") { row =>
        val next=text(row.getInt(1))
        before.foreach(previous => if(TextOrder.codePoints.compare(previous,next)>=0) differing.add(s"COLLATE $collation puts ${show(previous)} before ${show(next)}, and the definition does not"))
        before=Some(next)
      }
    }
    assertEquals(differing.result,none)
    assertEquals(counts,collations.map(_ => scalarCount))
  }}

  test("specified: PostgreSQL orders generated texts as TextOrder.codePoints does: the whole sorted list under each collation, and every pair under its operators") { connection { c =>
    val g=new Generator(20261201L)
    def generated(): String = text(List.fill(g.between(0,6))(if(g.chance(6)) g.scalar() else g.pick(orderAlphabet))*)
    val drawn=List.fill(40000)(generated())
    // Prefixes of one another: every prefix of a text, and the text with one more code point.
    val related=drawn.take(4000).flatMap { value => val all=points(value); (0 to all.length).map(cut(all,0,_)).toList:+(value+text(g.pick(orderAlphabet))) }
    val texts=(""::orderAlphabet.toList.map(text(_))++orderAlphabet.toList.flatMap(first => orderAlphabet.map(second => text(first,second)))++drawn++related).distinct
    val defined=texts.sorted(using TextOrder.codePoints)
    val differing=new Differences
    collations.foreach { collation =>
      val observed=Sql.rows(c,s"SELECT value FROM jsonb_array_elements_text(?::jsonb) item(value) ORDER BY value COLLATE $collation",array(texts))(_.getString(1))
      if(observed.size!=defined.size) differing.add(s"COLLATE $collation: ${observed.size} texts of ${defined.size}")
      observed.zip(defined).zipWithIndex.foreach { case ((stored,wanted),place) => if(stored!=wanted) differing.add(s"COLLATE $collation, place $place: PostgreSQL ${show(stored)}, definition ${show(wanted)}") }
    }
    // The operators a seek compares with (PostgresSearch.tags, PostgresArchiveIndex.seek): a text with itself, with a
    // prefix of itself, with itself and one code point more, with itself but for one code point, and with another text.
    val indexed=texts.toVector
    val compared=List.fill(30000) {
      val left=g.pick(indexed); val all=points(left)
      val right=g.random.nextInt(5) match {
        case 0 => left
        case 1 => cut(all,0,g.random.nextInt(all.length+1))
        case 2 => left+text(g.pick(orderAlphabet))
        case 3 => if(all.isEmpty) left else text(all.updated(g.random.nextInt(all.length),g.pick(orderAlphabet))*)
        case _ => g.pick(indexed)
      }
      left -> right
    }
    val signs=collations.map(collation => s"CASE WHEN l COLLATE $collation<r COLLATE $collation THEN -1 WHEN l COLLATE $collation=r COLLATE $collation THEN 0 WHEN l COLLATE $collation>r COLLATE $collation THEN 1 END").mkString(",")
    val observed=compared.grouped(5000).flatMap { group =>
      Sql.rows(c,s"SELECT $signs FROM (SELECT value->>0 AS l,value->>1 AS r,place FROM jsonb_array_elements(?::jsonb) WITH ORDINALITY pair(value,place)) compared ORDER BY place",pairs(group))(r => List(r.getInt(1),r.getInt(2)))
    }.toList
    compared.zip(observed).foreach { case ((left,right),stored) =>
      val wanted=Integer.signum(TextOrder.codePoints.compare(left,right))
      if(stored!=collations.map(_ => wanted)) differing.add(s"${show(left)} with ${show(right)}: PostgreSQL ${stored.mkString(" and ")}, definition $wanted")
    }
    // An absent text is the last in both directions (PostgresArchiveIndex orders its keys NULLS LAST): TextOrder.absentLast.
    val optional=g.random.shuffle(texts.take(6000).map(Option(_))++List.fill(9)(Option.empty[String]))
    val nullable=Json.fromValues(optional.map(_.fold(Json.Null)(Json.fromString))).noSpaces
    for { collation <- collations; (direction,order) <- List("ASC" -> TextOrder.codePoints,"DESC" -> TextOrder.codePoints.reverse) } {
      val stored=Sql.rows(c,s"SELECT value FROM jsonb_array_elements_text(?::jsonb) item(value) ORDER BY value COLLATE $collation $direction NULLS LAST",nullable)(r => Option(r.getString(1)))
      val wanted=optional.sorted(using TextOrder.absentLast(order))
      if(stored!=wanted) differing.add(s"COLLATE $collation $direction NULLS LAST: from place ${stored.zip(wanted).indexWhere(_!=_)} PostgreSQL and the definition differ, of ${stored.size} texts and ${wanted.size}")
    }
    val units=compared.count((left,right) => Integer.signum(left.compareTo(right))!=Integer.signum(TextOrder.codePoints.compare(left,right)))
    val measured=s"${texts.size} texts sorted under ${collations.size} collations; ${compared.size} pairs compared, ${compared.count(_==_)} of a text with itself, $units that the order of UTF-16 units decides otherwise; ${optional.size} texts, ${optional.count(_.isEmpty)} of them absent, in both directions"
    assertEquals(differing.result,none,measured)
    assertEquals(observed.size,compared.size,measured)
    assert(texts.size>30000 && units>600,measured)
  }}

  test("specified: PostgreSQL's equality of two lower-cased texts is TextFold.same on generated pairs") { connection { c =>
    val g=new Generator(20261202L)
    // One text in five is of capital sigmas and of what decides their form.
    val sigmas=Vector[Int](0x3a3,0x3a3,0x391,'a','1',' ','\'','_',0x2b0,0x301)
    def drawn(): String = if(g.chance(5)) g.text(sigmas,1,5) else g.text(foldAlphabet,0,6)
    def replaced(value: String): String = { val all=points(value); if(all.isEmpty) value else text(all.updated(g.random.nextInt(all.length),g.pick(foldAlphabet))*) }
    def varied(value: String): String = g.random.nextInt(9) match {
      case 0 => value
      case 1 => TextFold.fold(value)
      case 2 => value.toUpperCase(Locale.ROOT)
      case 3 => value.toLowerCase(Locale.ROOT)
      case 4 => text(points(value).map(Character.toUpperCase)*)
      case 5 => replaced(value)
      // What follows a text's last sigma, and what comes before its first, decides the sigma's form.
      case 6 => TextFold.fold(value)+text(g.pick(foldAlphabet))
      case 7 => text(g.pick(foldAlphabet))+TextFold.fold(value)
      case _ => drawn()
    }
    val chosen=List("ΟΔΟΣ"->"οδος","ΟΔΟΣ"->"οδοσ","ΟΔΟΣ Α"->"οδος α","ΟΔΟΣΑ"->"οδοσα","ΟΔΟΣΑ"->"οδοςα","Σ"->"σ","Σ"->"ς","σ"->"ς","ΑΣ"->"ας","ΑΣ"->"ασ","Α'Σ"->"α'ς","Α'Σ"->"α'σ","Α1Σ"->"α1σ","Α1Σ"->"α1ς",
      "\u0130"->"i\u0307","\u0130"->"i","\u0130"->"I\u0307","\u0130"->"\u0131","I"->"\u0131","I"->"i","ß"->"\u1e9e","ß"->"ss","ß"->"SS","\u1e9e"->"SS","É"->"é","É"->"e\u0301","E\u0301"->"e\u0301","E\u0301"->"é",
      "\u212a"->"k","\u212a"->"K","\ud801\udc00"->"\ud801\udc28","\u01c5"->"\u01c4","\u01c5"->"\u01c6",""->"",""->"a","a"->"a ")
    val compared=chosen++List.fill(40000) { val value=drawn(); value -> varied(value) }
    // PostgresArchiveIndex.predicate: the equality of a field of an archive expression whose value is a text.
    val equal="lower((value->>0) COLLATE \"pg_unicode_fast\")=lower((value->>1) COLLATE \"pg_unicode_fast\")"
    val observed=compared.grouped(5000).flatMap(group => Sql.rows(c,s"SELECT $equal FROM jsonb_array_elements(?::jsonb) WITH ORDINALITY pair(value,place) ORDER BY place",pairs(group))(_.getBoolean(1))).toList
    val differing=new Differences
    compared.zip(observed).foreach { case ((left,right),stored) =>
      if(stored!=TextFold.same(left,right)) differing.add(s"${show(left)} and ${show(right)}: PostgreSQL $stored, definition ${TextFold.same(left,right)}")
    }
    val same=compared.count(TextFold.same(_,_))
    val lowered=compared.count((left,right) => (left.toLowerCase(Locale.ROOT)==right.toLowerCase(Locale.ROOT))!=TextFold.same(left,right))
    val ignored=compared.count((left,right) => left.equalsIgnoreCase(right)!=TextFold.same(left,right))
    val measured=s"${compared.size} pairs: $same the same under the fold and ${compared.size-same} not; the JVM's lower case answers $lowered of them otherwise, and its equalsIgnoreCase $ignored"
    assertEquals(differing.result,none,measured)
    assertEquals(observed.size,compared.size,measured)
    assert(same>compared.size/3 && compared.size-same>compared.size/3 && lowered>150 && ignored>1200,measured)
  }}

  /** A text of the form `java.time.Instant.parse` reads, which a filter's bound and a stored start are: a year of four
    * digits from 0001 to 9999 or, one in ten, the year 0000 or a year with a sign; every month and day; a time of the
    * day, `24:00:00` or the second 60; no fraction, a point alone, one to nine digits, a half of a microsecond with
    * and without zeros after it, a fraction a nanosecond from a half or from the next second; `Z` or an offset of at
    * most 18 hours, with seconds or without. */
  private def instantText(g: Generator): String = {
    val year=g.random.nextInt(10) match {
      case 0 => g.pick(Vector("0000","+10000","-0001","-0015","-0016","+00015","+09999","+0000002026","-2026","-4713","+294276","+294277","-10000","+999999999"))
      case 1 => g.pick(Vector("0001","0002","0004","0100","0400","1582","1600","1900","1969","1970","2000","2024","9998","9999"))
      case _ => f"${g.between(1,9999)}%04d"
    }
    val month=g.between(1,12); val day=g.between(1,java.time.YearMonth.of(year.toInt,month).lengthOfMonth)
    val clock=g.random.nextInt(20) match {
      case 0 => "24:00:00"
      case 1 | 2 => "23:59:60"
      case 3 => g.pick(Vector("00:00:00","23:59:59","00:00:59","23:59:00","12:00:00"))
      case _ => f"${g.between(0,23)}%02d:${g.between(0,59)}%02d:${g.between(0,59)}%02d"
    }
    def digits(count: Int): String = List.fill(count)(('0'+g.random.nextInt(10)).toChar).mkString
    // The JVM reads 24:00:00 only with a fraction of nothing.
    val fraction=if(clock=="24:00:00") g.pick(Vector("",".",".0",".000000000")) else g.random.nextInt(20) match {
      case 0 | 1 => ""
      case 2 => "."
      case 3 | 4 | 5 => "."+digits(g.between(1,6))
      case 6 | 7 | 8 | 9 | 10 | 11 => "."+digits(6)+g.pick(Vector("5","50","500"))
      case 12 | 13 => "."+digits(6)+g.pick(Vector("499","501","49","51","4","6"))
      case 14 | 15 => g.pick(Vector(".9999995",".999999500",".999999499",".9999994",".999999501",".999999999",".0000005",".000000500",".000000499",".000000501",".0000004",".000000001",".0001265",".0001255",".000126500"))
      case _ => "."+digits(g.between(7,9))
    }
    val zone=g.random.nextInt(20) match {
      case 0 => "z"
      case 1 | 2 | 3 | 4 | 5 | 6 =>
        val hours=g.pick(Vector(0,0,1,5,9,12,14,15,15,15,16,16,17,18)); val whole=hours==18
        f"${g.pick(Vector("+","-"))}$hours%02d:${if(whole) 0 else g.pick(Vector(0,0,30,45,59))}%02d"+(if(g.chance(3)) f":${if(whole) 0 else g.pick(Vector(0,1,30,59))}%02d" else "")
      case _ => "Z"
    }
    f"$year-$month%02d-$day%02d${if(g.chance(25)) "t" else "T"}$clock$fraction$zone"
  }
  /** The fraction of a second at which the decimal rounding to the even microsecond places an instant: 0 to 1,000,000. */
  private def evenMicrosecond(instant: Instant): Long = { val whole=instant.getNano/1000; val rest=instant.getNano%1000; if(rest>500 || (rest==500 && whole%2==1)) whole+1L else whole.toLong }

  test("specified: PostgreSQL's cast of an instant's text to timestamptz is SearchPolicy.microsecond, for every half of a microsecond and for generated texts of every form the JVM reads") { connection { c =>
    val differing=new Differences
    // PostgresSearch.filter casts both sides of a time bound, a text, to timestamptz: its microseconds since the epoch.
    def microseconds(text: String): String = s"(extract(epoch FROM ($text)::timestamptz)*1000000)::bigint"
    // The definition's answer for a text against PostgreSQL's (None: the cast refuses it). A definition that fails for
    // a text the JVM reads differs from PostgreSQL, which places the text or refuses it.
    def compare(text: String,stored: Option[Long],refusal: String): Unit = Try(SearchPolicy.microsecond(text)) match {
      case Success(defined) => if(defined!=stored) differing.add(s"$text: PostgreSQL ${stored.fold(refusal)(_.toString)}, definition ${defined.fold("none")(_.toString)}")
      case Failure(error) => differing.add(s"$text: PostgreSQL ${stored.fold(refusal)(_.toString)}, the definition fails with $error")
    }
    // Every half of a microsecond there is: the 1,000,000 fractions of six digits and a 5.
    val second=Instant.parse("2026-02-03T00:00:00Z").getEpochSecond*1000000L
    var uneven=0; var above=0; var carried=0
    val halves=scan(c,s"SELECT k,${microseconds("'2026-02-03T00:00:00.'||lpad(k::text,6,'0')||'5Z'")} FROM generate_series(0,999999) k") { row =>
      val k=row.getInt(1); val stored=row.getLong(2)
      compare(f"2026-02-03T00:00:00.$k%06d5Z",Some(stored),"refuses it")
      val even=k+k%2
      if(stored-second!=even) { uneven+=1; if(stored-second>even) above+=1 }
      if(stored-second==1000000L) carried+=1
    }
    // Generated texts: whether the cast reads each, and where it places it.
    val g=new Generator(20261209L)
    val drawn=List.fill(240000)(instantText(g)).distinct
    val read=drawn.filter(text => Try(Instant.parse(text)).isSuccess)
    val observed=read.grouped(20000).flatMap { group =>
      Sql.rows(c,s"SELECT pg_input_is_valid(value,'timestamptz'),CASE WHEN pg_input_is_valid(value,'timestamptz') THEN ${microseconds("value")} END,(pg_input_error_info(value,'timestamptz')).sql_error_code " +
        "FROM jsonb_array_elements_text(?::jsonb) WITH ORDINALITY item(value,place) ORDER BY place",array(group))(r => if(r.getBoolean(1)) Right(r.getLong(2)) else Left(r.getString(3)))
    }.toList
    var refused=Map.empty[String,Int]; var another=0; var ties=0; var unevenTies=0; var next=0; var zoned=0
    read.zip(observed).foreach { (text,stored) =>
      compare(text,stored.toOption,stored.fold(state => s"refuses it with $state",_ => ""))
      stored match {
        case Left(state) => refused=refused.updated(state,refused.getOrElse(state,0)+1)
        case Right(value) =>
          val instant=Instant.parse(text); val fraction=value-instant.getEpochSecond*1000000L
          // Only a second 60 is placed elsewhere than at the JVM's instant to the microsecond: a second later.
          if((fraction-instant.getNano/1000).abs>1) another+=1 else {
            if(instant.getNano%1000==500) { ties+=1; if(fraction!=evenMicrosecond(instant)) unevenTies+=1 }
            if(fraction==1000000L) next+=1
          }
          if(!text.toUpperCase(Locale.ROOT).endsWith("Z")) zoned+=1
      }
    }
    val measured=s"$halves halves of a microsecond: $uneven that PostgreSQL does not place at the even microsecond, $above of them above it, $carried in the next second; ${read.size} generated texts that the JVM reads, of ${drawn.size}: " +
      s"PostgreSQL refuses ${refused.values.sum} (${refused.toList.sorted.map((state,count) => s"$count with $state").mkString(", ")}) and places ${read.size-refused.values.sum}, $another of them a second after the JVM's instant (a second 60), " +
      s"$ties at a half of a microsecond ($unevenTies not at the even one), $next in the next second, $zoned with an offset"
    assertEquals(differing.result,none,measured)
    assertEquals((halves,uneven,above,carried),(1000000,11550,5776,1),measured)
    assertEquals((observed.size,read.size),(read.size,drawn.size),measured)
    assert(read.size>230000 && refused.keySet==Set("22007","22008","22009") && refused.values.forall(_>1000) && another>2000 && ties>40000 && unevenTies>300 && next>1500 && zoned>30000,measured)
  }}

  /** Texts at and beyond every end of the time rule's domain, of every form, each dimension against the others: years
    * of four digits from 0000 to 9999, with a sign, with more or fewer digits, at the ends of what PostgreSQL's
    * `timestamptz` holds and of what the JVM's instant holds; the first and the last day of a year, the end of
    * February and a 29th of it; the seconds 59 and 60 at the end of a day and inside it, `24:00:00`; no fraction, a
    * point alone, fractions of one to ten digits, at and around half a microsecond and the next second; `Z`, offsets
    * up to, at and beyond 16 hours and the JVM's 18 in both directions, with seconds and without, in other notations
    * and missing; the designators in capitals, in small letters and missing. Many of them the JVM does not read. */
  private def domainTexts: List[String] = {
    val years=List("0000","0001","0002","0004","0999","1000","1969","1970","2024","2026","9998","9999","+0000","-0000","+0001","-0001","+2026","-2026","+9999","-9999","+10000","-10000","+09999","+010000",
      "+294276","+294277","-4713","-4714","+999999999","-999999999","10000","02026","026")
    val dates=List("-01-01","-12-31","-02-28","-02-29","-06-15"); val times=List("00:00:00","23:59:59","23:59:60","12:34:59","12:34:60","24:00:00")
    val fractions=List("",".",".0",".5",".000000",".000001",".0000001",".0000004",".0000005",".0000006",".000000499",".000000500",".000000501",".999999",".9999995",".999999499",".999999999",
      ".1",".12",".123",".1234",".12345",".123456",".1234567",".12345678",".123456789",".1234567890")
    val zones=List("Z","z","+00:00","-00:00","+01:00","-01:00","+15:59","-15:59","+15:59:59","-15:59:59","+16:00","-16:00","+16:00:00","-16:00:00","+17:00","-17:00","+18:00","-18:00","+18:00:01","-18:00:01","+19:00","","+01","+0100"," UTC")
    val wide=for(year <- years; date <- List("-01-01","-12-31"); time <- times; fraction <- List("",".5",".0000004",".000001"); zone <- zones; designator <- List("T","t"," ")) yield s"$year$date$designator$time$fraction$zone"
    val deep=for(year <- List("0000","0001","2024","2026","9999","+10000","-0001"); date <- dates; time <- times; fraction <- fractions; zone <- List("Z","z","+15:59:59","-15:59:59","+16:00","-16:00","+18:00",""); designator <- List("T","t"))
      yield s"$year$date$designator$time$fraction$zone"
    // The last and the first instant the JVM has, and the text of each beyond them.
    (wide++deep++List("+1000000000-12-31T23:59:59.999999999Z","-1000000000-01-01T00:00:00Z","+1000000001-01-01T00:00:00Z","-1000000001-12-31T23:59:59Z")).distinct
  }

  test("specified: of the texts the JVM reads as instants, SearchPolicy.places holds of exactly those PostgreSQL's cast to timestamptz reads, the refused ones are of the three kinds the definition names, and the start a time filter compares (PostgresSearch.start) is SearchPolicy.microsecond of a text or none, for texts at every end of the domain and for generated ones") { connection { c =>
    val differing=new Differences
    val g=new Generator(20261230L)
    val texts=(domainTexts++List.fill(120000)(instantText(g))).distinct
    // What PostgreSQL makes of each text: whether its cast reads it and with which state it refuses it, and the start
    // PostgresSearch's filter compares, the expression as the adapter writes it, in microseconds since the epoch.
    val start=s"(extract(epoch FROM ${PostgresSearch.start("value")})*1000000)::bigint"
    val observed=texts.grouped(20000).flatMap { group =>
      Sql.rows(c,s"SELECT pg_input_is_valid(value,'timestamptz'),(pg_input_error_info(value,'timestamptz')).sql_error_code,$start FROM jsonb_array_elements_text(?::jsonb) WITH ORDINALITY item(value,place) ORDER BY place",array(group)) { r =>
        val microseconds=r.getLong(3); val compared=Option.when(!r.wasNull())(microseconds)
        (r.getBoolean(1),Option(r.getString(2)),compared)
      }
    }.toList
    // The three kinds of the definition, read off a text's own fields: a year not of the four digits 0001 to 9999, an
    // offset of 16 hours or more, a second 60 with a fraction of a microsecond or more.
    val fields=java.util.regex.Pattern.compile("([+-]?[0-9]+)-[0-9]{2}-[0-9]{2}[Tt][0-9]{2}:[0-9]{2}:([0-9]{2})(\\.[0-9]*)?(?:[Zz]|[+-]([0-9]{2}):[0-9]{2}(?::[0-9]{2})?)")
    def kinds(text: String): Set[String] = {
      val m=fields.matcher(text)
      if(!m.matches()) Set("another form") else Set(
        Option.when(!(m.group(1).matches("[0-9]{4}") && m.group(1)!="0000"))("year"),
        Option.when(Option(m.group(4)).exists(_.toInt>=16))("offset"),
        Option.when(m.group(2)=="60" && Option(m.group(3)).exists(digits => digits.length>1 && new java.math.BigDecimal("0"+digits).compareTo(new java.math.BigDecimal("0.0000005"))>0))("second 60 with a fraction")).flatten
    }
    var read=0; var placed=0; var unread=0; var castOnly=0; var refusedStates=Map.empty[String,Int]; var byKind=Map.empty[String,Int]; var lower=0; var leapPlaced=0; var offsetPlaced=0
    val fractionDigits=scala.collection.mutable.Map.empty[Int,Int]
    texts.zip(observed).foreach { case (text,(valid,state,compared)) =>
      val defined=Try(SearchPolicy.places(text)); val jvm=Try(Instant.parse(text)).isSuccess
      if(defined.isFailure) differing.add(s"$text: SearchPolicy.places fails with ${defined.failed.get}")
      else if(!jvm) {
        // No ingest ever admitted such a text, and no bound is one: the definition places none of them, whatever the cast reads.
        unread+=1; if(valid) castOnly+=1
        if(defined.get) differing.add(s"$text: the JVM does not read it, and SearchPolicy.places holds")
      } else {
        read+=1
        val wanted=SearchPolicy.microsecond(text)
        if(defined.get!=valid) differing.add(s"$text: SearchPolicy.places ${defined.get}, PostgreSQL's cast ${if(valid) "reads it" else s"refuses it with ${state.getOrElse("no state")}"}")
        else if(compared!=wanted) differing.add(s"$text: the start PostgresSearch compares is ${compared.fold("none")(_.toString)}, SearchPolicy.microsecond ${wanted.fold("none")(_.toString)}")
        val named=kinds(text)
        if(valid && named.nonEmpty) differing.add(s"$text: of the kinds ${named.mkString(", ")}, which the definition names as outside the domain, and PostgreSQL's cast reads it")
        if(!valid && (named.isEmpty || named("another form"))) differing.add(s"$text: PostgreSQL's cast refuses it with ${state.getOrElse("no state")}, and it is of none of the kinds the definition names")
        if(valid) {
          placed+=1
          if(text.contains('t') || text.contains('z')) lower+=1
          if(text.contains(":60")) leapPlaced+=1
          if(!text.toUpperCase(Locale.ROOT).endsWith("Z")) offsetPlaced+=1
          val m=fields.matcher(text); if(m.matches()) { val digits=Option(m.group(3)).fold(0)(_.length-1); fractionDigits(digits)=fractionDigits.getOrElse(digits,0)+1 }
        } else {
          state.foreach(value => refusedStates=refusedStates.updated(value,refusedStates.getOrElse(value,0)+1))
          named.foreach(kind => byKind=byKind.updated(kind,byKind.getOrElse(kind,0)+1))
        }
      }
    }
    val measured=s"${texts.size} texts: the JVM reads $read; of those PostgreSQL's cast reads $placed ($lower with a designator in small letters, $leapPlaced with a second 60, $offsetPlaced with an offset; by digits of the fraction ${fractionDigits.toList.sorted.map((digits,count) => s"$digits: $count").mkString(", ")}) " +
      s"and refuses ${read-placed} (${refusedStates.toList.sorted.map((state,count) => s"$count with $state").mkString(", ")}; by kind, a text of two kinds in both: ${byKind.toList.sorted.map((kind,count) => s"$kind $count").mkString(", ")}); " +
      s"the JVM does not read $unread, of which the cast reads $castOnly"
    assertEquals(differing.result,none,measured)
    assertEquals(observed.size,texts.size,measured)
    assert(read>150000 && placed>100000 && refusedStates.keySet==Set("22007","22008","22009") && byKind.keySet==Set("year","offset","second 60 with a fraction") && byKind.values.forall(_>2000) &&
      lower>10000 && leapPlaced>2000 && offsetPlaced>30000 && fractionDigits.keySet==(0 to 9).toSet && fractionDigits.values.forall(_>1000) && unread>20000 && castOnly>1000,measured)
  }}

  /** A snapshot of the source `namespace` with one raw record a message; the messages' ids are `m0`, `m1` ... in their
    * order. A second snapshot of one namespace is the next revision of its source. */
  private def snapshot(namespace: String,metadata: Metadata,texts: List[String],times: List[Option[String]]=Nil,source: SourceIdentity => SourceIdentity=identity): IngestRequest = {
    val messages=texts.zipWithIndex.map((value,position) => Message(s"m$position",None,"user",value,times.lift(position).flatten,position))
    val raw=messages.map(message => s"{\"id\":\"${message.id}\"}\n").mkString
    val base=Fixtures.snapshot()
    base.copy(source=source(base.source.copy(collectorNamespace=namespace)),digest=Wire.hash(raw),metadata=metadata,messages=messages,files=List(RawFile("session.jsonl",Wire.hash(raw),raw)))
  }
  private val plain=Metadata("synthetic",None,None,None,None,None,"pi",None,None,None,Nil)
  /** Claims the owner's one claimable job, which is `session`'s, and stores its publication: a piece for each list of
    * generated tags. */
  private def publish(store: PostgresStore,owner: String,session: UUID,tags: List[List[String]]): Unit = {
    val claim=store.archive.claim(Set(store.config.profile),ClaimScope.Owner(owner),300).get
    assertEquals(claim.sessionId,session)
    store.storePublication(claim,tags.map(values => IndexedChunk(Chunk(UUID.randomUUID(),session,"synthetic tag source","synthetic",values,Nil,0.0),ProblemPublicationFixtures.vector)))
  }
  private val unfiltered=SearchFilter(None,None,None,None,Nil)
  /** A published session as search reads it: the metadata of its published revision and its tags, the metadata's and
    * the generated ones. */
  private final case class Published(metadata: Metadata,tags: Set[String])
  /** Whether a session passes a filter, as [[SearchIndex]] states the filters: a start and a bound where
    * [[SearchPolicy.microsecond]] places each. */
  private def passes(filter: SearchFilter,session: Published): Boolean = {
    val started=session.metadata.startedAt.map(placed)
    filter.project.forall(session.metadata.project.contains) && filter.gitBranch.forall(session.metadata.gitBranch.contains) &&
      filter.after.forall(bound => started.exists(_>=placed(bound))) && filter.before.forall(bound => started.exists(_<=placed(bound))) &&
      filter.tags.forall(session.tags)
  }
  /** Where the definition places a text of its domain. */
  private def placed(text: String): Long = SearchPolicy.microsecond(text).getOrElse(throw new AssertionError(s"$text is outside the domain of SearchPolicy.microsecond"))
  /** The values of one field with the count of distinct sessions that have each. */
  private def counted(values: Seq[(Int,String)]): List[Facet] = values.distinct.groupMapReduce(_._2)(_ => 1)(_+_).toList.map(Facet.apply)
  /** The first place where two lists of facets differ, with the entries of both from there. */
  private def apart(stored: List[Facet],wanted: List[Facet]): String = {
    val place=stored.zip(wanted).indexWhere(_!=_) match { case -1 => math.min(stored.size,wanted.size); case found => found }
    def shown(values: List[Facet]): String = values.slice(place,place+3).map(facet => s"${show(facet.value)} in ${facet.count}").mkString("[","; ","]")
    s"${stored.size} entries and ${wanted.size}; from place $place PostgreSQL ${shown(stored)}, definition ${shown(wanted)}"
  }
  /** The start times of the sessions a filter of the next two cases bounds, and its bounds. The second and the third
    * are half a microsecond apart, and PostgreSQL places both at 127 microseconds, as [[SearchPolicy.microsecond]]
    * says: the decimal rounding to the even microsecond parts them, and so does a comparison of the instants. The time
    * rule itself is held by its own cases. */
  private val starts=Vector("2026-01-01T00:00:00Z","2026-02-01T00:00:00.0001265Z","2026-02-01T00:00:00.000127Z","2026-03-01T12:30:00Z")

  test("specified: the pages of the tag catalog are TagSearchPolicy.matches and TagSearchPolicy.order applied to the published tags, for generated queries, filters, limits and positions") { database { store =>
    val g=new Generator(20261203L)
    val alphabet=Vector[Int]('a','b','A','B','t','T','g','G','i','I',0x130,0x307,0x3a3,0x3c3,0x3c2,0x391,0xdf,0x1e9e,0xe9,'e',0x301,'%','_','\\',' ','-',0x7f,0x80,0xe000,0xfffd,0xffff,0x10000,0x10400,0x10428,0x1f600,0x10ffff)
    // Tags of one fold, prefixes of one another, the empty tag, LIKE's characters, capital sigmas whose form the JVM's
    // lower case reads otherwise than the fold (after a digit, before an underscore), and generated ones.
    val chosen=Vector("","Tag","tag","TAG","tAg","a","ab","abc","ΟΔΟΣ","οδος","οδοσ","ΟΔΟΣΑ","\u0130","i\u0307","i","I","ß","\u1e9e","SS","é","e\u0301","%","_","\\","100%","a_c","a%c","Α1Σ","ΑΣ1","ΟΣ_ΑΒ","Α'Σ","ΑΣ'Α","ΑΣ","ΣΑ","ΑΣΑ","ΑΣ Σ")
    val pool=(chosen++Vector.fill(320)(g.text(alphabet,0,6))).distinct
    val projects=Vector("p","P","\u0130"); val branches=Vector("main","Main")
    val sessions=Vector.tabulate(20) { index =>
      // A tag may stand twice in the metadata, in several pieces, and in both. The first session has every chosen tag.
      val own=if(index==0) chosen.take(30).toList else g.sample(pool,g.between(0,24))
      val generated=(if(index==0) List(chosen.drop(30).toList) else Nil)++List.fill(g.between(1,4))(g.sample(pool,g.between(0,20)))
      val metadata=plain.copy(project=Option.when(index%5!=4)(g.pick(projects)),gitBranch=Option.when(index%4!=3)(g.pick(branches)),startedAt=Option.when(index%6!=5)(g.pick(starts)),tags=own)
      publish(store,"a",store.archive.ingest("a",snapshot(s"tags-$index",metadata,List("tagged"))).sessionId,generated)
      Published(metadata,(own++generated.flatten).toSet)
    }
    // Neither is in the reader's corpus: a head without a publication, and another owner's publication.
    store.archive.ingest("a",snapshot("tags-unpublished",plain.copy(tags=List("unpublished","Tag")),List("tagged")))
    publish(store,"b",store.archive.ingest("b",snapshot("tags-private",plain.copy(tags=List("private","Tag")),List("tagged"))).sessionId,List(List("private generated")))
    val stored=sessions.flatMap(_.tags.toVector.sorted).distinct
    def catalog(query: String,filter: SearchFilter): List[Facet] =
      counted(sessions.zipWithIndex.filter((session,_) => passes(filter,session)).flatMap((session,index) => session.tags.toVector.map(index -> _))).filter(facet => TagSearchPolicy.matches(facet.value,query)).sortBy(_.value)(using TagSearchPolicy.order)
    def part(): String = { val tag=g.pick(stored); if(tag.isEmpty) tag else g.slice(tag,3) }
    def query(): String = g.random.nextInt(9) match {
      case 0 => ""
      case 1 => part()
      case 2 => part().toUpperCase(Locale.ROOT)
      case 3 => TextFold.fold(part())
      case 4 => text(points(part()).map(Character.toUpperCase)*)
      case 5 => text(g.pick(alphabet))
      case 6 => g.text(alphabet,1,3)
      case 7 => g.pick(stored)
      case _ => g.pick(stored).toLowerCase(Locale.ROOT)
    }
    def filter(): SearchFilter = g.random.nextInt(12) match {
      case 0 => unfiltered.copy(project=Some(g.pick(projects)))
      case 1 => unfiltered.copy(gitBranch=Some(g.pick(branches)))
      case 2 => unfiltered.copy(tags=List(g.pick(stored.filter(_.nonEmpty))))
      case 3 => unfiltered.copy(after=Some(g.pick(starts)))
      case 4 => unfiltered.copy(before=Some(g.pick(starts)),project=Some(g.pick(projects)))
      case _ => unfiltered
    }
    val differing=new Differences
    var pages=0; var listed=0; var empty=0
    def page(query: String,filter: SearchFilter,position: Option[String],limit: Int): Option[List[Facet]] = {
      val wanted=catalog(query,filter).filter(facet => position.forall(after => TagSearchPolicy.order.gt(facet.value,after))).take(limit)
      pages+=1; listed+=wanted.size; if(wanted.isEmpty) empty+=1
      def place=s"query ${show(query)}, $filter, after ${position.fold("none")(show)}, limit $limit"
      Try(store.search.tags("a",TagSearchQuery(query,filter,position,limit,SessionScope.none))) match {
        case Success(found) if found==wanted => Some(found)
        case Success(found) => differing.add(s"$place: ${apart(found,wanted)}"); None
        case Failure(error) => differing.add(s"$place: PostgreSQL failed with $error, definition ${wanted.size} entries"); None
      }
    }
    // Every page of a query, each from the last tag of the page before, to the page that is not full.
    val queries=List("","Σ","σ","ς","ΟΔΟΣ","οδος","οδοσ","ΔΟΣ","1Σ","ς1","Σ_","σ_","'Σ","Σ'","α1σ","\u0130","i\u0307","i","I","\u0307","ß","\u1e9e","ss","SS","%","_","\\","a_c","A%","TAG","tag","é","É","e\u0301","\u0301","\ud801\udc00","\ud801\udc28")++List.fill(300)(query())
    queries.foreach { asked =>
      val selected=filter()
      val limit=if(asked.codePointCount(0,asked.length)<=1) g.pick(Vector(7,25,50,100)) else g.pick(Vector(1,2,3,5,10,100))
      var position=Option.empty[String]; var more=true
      while(more) page(asked,selected,position,limit) match {
        case Some(found) if found.size==limit => position=Some(found.last.value)
        case _ => more=false
      }
    }
    // A position need not be a tag of the corpus: the empty text, a text after every tag, a tag cut short or made longer.
    val positions=List("",text(0x10ffff,0x10ffff))++List.fill(150)(g.random.nextInt(4) match {
      case 0 => g.text(alphabet,0,3)
      case 1 => val all=points(g.pick(stored)); cut(all,0,g.random.nextInt(all.length+1))
      case 2 => g.pick(stored)+text(g.pick(alphabet))
      case _ => g.pick(stored)
    })
    positions.foreach(position => page(if(g.chance(2)) "" else query(),unfiltered,Some(position),g.pick(Vector(1,5,100))))
    val all=catalog("",unfiltered)
    val units=all.map(_.value)!=all.map(_.value).sorted
    val folded=queries.count(asked => catalog(asked,unfiltered).map(_.value)!=all.map(_.value).filter(tag => tag.toLowerCase(Locale.ROOT).contains(asked.toLowerCase(Locale.ROOT))))
    val measured=s"${all.size} tags of ${sessions.size} sessions, ${all.count(_.count>1)} of them in more than one; ${queries.size} queries (${queries.count(_.isEmpty)} empty, $folded that the JVM's lower case answers otherwise) and ${positions.size} positions: $pages pages with $listed entries, $empty of them empty"
    assertEquals(differing.result,none,measured)
    assert(all.size>200 && all.count(_.count>1)>150 && units && folded>12 && pages>800 && empty>80,measured)
    assert(!all.exists(facet => Set("unpublished","private","private generated")(facet.value)),measured)
  }}

  test("specified: the facets are SearchPolicy.facetOrder applied to the values of the published sessions, where more values than a field lists share a count") { database { store =>
    val g=new Generator(20261204L)
    val alphabet=Vector[Int]('a','b','A','B','z','0','~',' ',0x7f,0x80,0xe9,0x7ff,0x800,0x3a3,0x3c3,0xd7ff,0xe000,0xfffd,0xffff,0x10000,0x10400,0x1f600,0x10ffff)
    def values(count: Int): Vector[String] = Iterator.continually(g.text(alphabet,1,3)).distinct.take(count).toVector
    val projects=values(125); val branches=values(115); val tags=(Vector("Tag","tag","TAG")++values(300)).distinct
    val sessions=Vector.tabulate(150) { index =>
      // The first sessions have a project and a branch each of their own, so more values than a field lists have the
      // count 1; the others repeat some of them.
      val project=Option.when(index%15!=14)(if(index<125) projects(index) else projects((index*7)%30))
      val branch=Option.when(index%11!=10)(if(index<115) branches(index) else branches((index*5)%40))
      val own=g.sample(tags,g.between(0,4)); val generated=List.fill(g.between(1,2))(g.sample(tags,g.between(0,4)))
      val metadata=plain.copy(project=project,gitBranch=branch,startedAt=Option.when(index%7!=6)(g.pick(starts)),tags=own)
      publish(store,"a",store.archive.ingest("a",snapshot(s"facets-$index",metadata,List("faceted"))).sessionId,generated)
      Published(metadata,(own++generated.flatten).toSet)
    }
    def field(values: Seq[(Int,String)]): List[Facet] = counted(values).sorted(using SearchPolicy.facetOrder).take(SearchPolicy.facetValuesPerField)
    def defined(filter: SearchFilter): FacetsResult = {
      val selected=sessions.zipWithIndex.filter((session,_) => passes(filter,session))
      FacetsResult(field(selected.flatMap((session,index) => session.metadata.project.map(index -> _))),field(selected.flatMap((session,index) => session.metadata.gitBranch.map(index -> _))),
        field(selected.flatMap((session,index) => session.tags.toVector.map(index -> _))))
    }
    val filters=unfiltered::List.fill(40)(g.random.nextInt(8) match {
      case 0 => unfiltered.copy(project=Some(g.pick(projects.take(30))))
      case 1 => unfiltered.copy(gitBranch=Some(g.pick(branches.take(40))))
      case 2 => unfiltered.copy(tags=List(g.pick(tags)))
      case 3 => unfiltered.copy(tags=g.sample(tags,2))
      case 4 | 5 => unfiltered.copy(after=Some(g.pick(starts)))
      case _ => unfiltered.copy(before=Some(g.pick(starts)))
    })
    val differing=new Differences
    var listed=0
    filters.foreach { filter =>
      val wanted=defined(filter)
      Try(store.search.facets("a",filter)) match {
        case Failure(error) => differing.add(s"$filter: PostgreSQL failed with $error")
        case Success(found) => List(("projects",found.projects,wanted.projects),("branches",found.branches,wanted.branches),("tags",found.tags,wanted.tags)).foreach { (name,stored,expected) =>
          listed+=expected.size
          if(stored!=expected) differing.add(s"$filter, $name: ${apart(stored,expected)}")
        }
      }
    }
    // Of the whole corpus each field has more values than it lists, and the last it lists has the count of the first it
    // leaves out: which of them stay is the order's; and the order of UTF-16 units keeps and orders other values.
    val whole=defined(unfiltered)
    val all=List(counted(sessions.zipWithIndex.flatMap((session,index) => session.metadata.project.map(index -> _))),counted(sessions.zipWithIndex.flatMap((session,index) => session.metadata.gitBranch.map(index -> _))),
      counted(sessions.zipWithIndex.flatMap((session,index) => session.tags.toVector.map(index -> _))))
    val shared=all.map(_.sorted(using SearchPolicy.facetOrder)).forall(values => values.size>SearchPolicy.facetValuesPerField && values(SearchPolicy.facetValuesPerField-1).count==values(SearchPolicy.facetValuesPerField).count)
    val units=all.map(_.sortBy(facet => (-facet.count,facet.value)).take(SearchPolicy.facetValuesPerField))!=List(whole.projects,whole.branches,whole.tags)
    val measured=s"${sessions.size} sessions with ${all.map(_.size).mkString(", ")} projects, branches and tags, of which ${all.map(_.count(_.count==1)).mkString(", ")} in one session; ${filters.size} filters, $listed values listed"
    assertEquals(differing.result,none,measured)
    assert(shared && units && listed>4000,measured)
  }}

  test("specified: a time filter passes the sessions whose start SearchPolicy.microsecond places within its bounds, for generated starts and bounds less than a microsecond apart, through PostgresSearch; a bound the definition does not place is `invalid`") { database { store =>
    val g=new Generator(20261219L)
    // Times within a fifth of a millisecond, where PostgreSQL places six halves not at the even microsecond (.0001255,
    // .0001265, .0002485, .0002505, .0002535, .0002555), and at the end of the same second.
    def time(): String = {
      val micro=f"000${g.between(100,299)}%03d"
      val fraction=g.random.nextInt(20) match {
        case 0 | 1 | 2 | 3 | 4 | 5 => micro+g.pick(Vector("5","50","500"))
        case 6 | 7 | 8 => g.pick(Vector("0001255","0001265","0002485","0002505","0002535","0002555","000126500","00012550"))
        case 9 | 10 | 11 | 12 => micro
        case 13 | 14 | 15 => micro+g.pick(Vector("499","501","4","6","49","51","001","999"))
        case 16 => g.pick(Vector("9999995","999999500","999999499","9999994","999999501"))
        case _ => micro+List.fill(g.between(1,3))(('0'+g.random.nextInt(10)).toChar).mkString
      }
      // One instant written with `Z`, in small letters, and with an offset.
      g.random.nextInt(10) match {
        case 0 => s"2026-02-03t00:00:00.${fraction}z"
        case 1 => s"2026-02-03T01:00:00.$fraction+01:00"
        case 2 => s"2026-02-02T08:00:01.$fraction-15:59:59"
        case _ => s"2026-02-03T00:00:00.${fraction}Z"
      }
    }
    // The review's example and its like; the start of the second written as a second 60 and as 24:00:00; no start.
    val chosen=List("2026-02-03T00:00:00.000127Z","2026-02-03T00:00:00.0001265Z","2026-02-03T00:00:00.0001255Z","2026-02-03T00:00:00.000126Z","2026-02-03T00:00:01Z","2026-02-02T23:59:60Z","2026-02-02T24:00:00Z")
    val sessions=(chosen.map(Option(_))++List(None)++List.fill(88)(Option.when(!g.chance(15))(time()))).zipWithIndex.map { (started,index) =>
      val tag=f"s$index%02d"
      publish(store,"a",store.archive.ingest("a",snapshot(s"timed-$index",plain.copy(startedAt=started,tags=List(tag)),List("timed"))).sessionId,List(Nil))
      tag -> started
    }
    // The sessions a filter passes when a text is placed at `at`: by the definition, and by the two rules it is not.
    def passing[A](filter: SearchFilter,at: String => A)(using order: Ordering[A]): List[String] =
      sessions.collect { case (tag,Some(started)) if filter.after.forall(bound => order.gteq(at(started),at(bound))) && filter.before.forall(bound => order.lteq(at(started),at(bound))) => tag }.sorted
    def even(text: String): BigInt = { val instant=Instant.parse(text); BigInt(instant.getEpochSecond)*1000000+evenMicrosecond(instant) }
    def instants(text: String): Instant = Instant.parse(text)
    val differing=new Differences
    var reads=0; var selections=0; var some=0; var decimal=0; var exact=0
    // A definition that does not place a time of this case, each of which PostgreSQL places, differs from it.
    def compare(filter: SearchFilter): Unit = Try(passing(filter,placed)) match {
      case Failure(error) => differing.add(s"after ${filter.after.getOrElse("none")}, before ${filter.before.getOrElse("none")}: the definition fails: $error")
      case Success(wanted) => compared(filter,wanted)
    }
    def compared(filter: SearchFilter,wanted: List[String]): Unit = {
      selections+=wanted.size; if(wanted.nonEmpty && wanted.size<sessions.size-sessions.count(_._2.isEmpty)) some+=1
      if(passing(filter,even)!=wanted) decimal+=1
      if(passing(filter,instants)!=wanted) exact+=1
      def place(read: String)=s"after ${filter.after.getOrElse("none")}, before ${filter.before.getOrElse("none")}, $read"
      def starts(tags: Seq[String]): String = tags.take(4).map(tag => s"$tag at ${sessions.toMap.apply(tag).getOrElse("no start")}").mkString("[","; ","]")
      def listed(read: String,found: => List[Facet]): Unit = { reads+=1; Try(found) match {
        case Failure(error) => differing.add(s"${place(read)}: PostgreSQL failed with $error, definition ${wanted.size} sessions")
        case Success(values) => if(values!=wanted.map(Facet(_,1))) differing.add(s"${place(read)}: PostgreSQL ${values.size} sessions, definition ${wanted.size}; only PostgreSQL ${starts(values.map(_.value).diff(wanted))}, only the definition ${starts(wanted.diff(values.map(_.value)))}")
      }}
      // Each session has a tag of its own, so the tag catalog and the facets name the sessions that pass.
      listed("the tag catalog",store.search.tags("a",TagSearchQuery("",filter,None,100,SessionScope.none)))
      if(reads%6==0) listed("the facets",store.search.facets("a",filter).tags.sortBy(_.value))
      reads+=1
      Try(store.search.search("a",SearchQuery("",SearchMode.Lexical,filter,3,0),None)) match {
        case Failure(error) => differing.add(s"${place("search")}: PostgreSQL failed with $error, definition ${wanted.size} sessions")
        case Success(result) =>
          val tags=result.hits.flatMap(_.session.metadata.tags)
          if(result.total!=wanted.size || tags.size!=math.min(3,wanted.size) || !tags.forall(wanted.contains)) differing.add(s"${place("search")}: PostgreSQL counts ${result.total} sessions with the hits $tags, definition ${wanted.size}")
      }
    }
    val bounds=chosen++List("2026-02-03T00:00:00Z","2026-02-03T00:00:00.9999995Z","2026-02-03T00:00:00.000126500Z","2026-02-03T00:00:00.0002485Z","2026-02-03T00:00:00.0002535Z")
    val filters=bounds.flatMap(bound => List(unfiltered.copy(before=Some(bound)),unfiltered.copy(after=Some(bound)),unfiltered.copy(after=Some(bound),before=Some(bound))))++List.fill(600)(g.random.nextInt(4) match {
      case 0 => unfiltered.copy(after=Some(time()))
      case 1 => unfiltered.copy(before=Some(time()))
      case 2 => unfiltered.copy(after=Some(time()),before=Some(time()))
      case _ => val at=time(); unfiltered.copy(after=Some(at),before=Some(time()).filter(_ => g.chance(3)).orElse(Some(at)))
    })
    filters.foreach(compare)
    // Bounds of every form the JVM reads: the read is refused `invalid` exactly where the definition has no place for
    // the bound, and answers by the definition where it has one.
    val outside=List("0000-01-01T00:00:00Z","0000-12-31T24:00:00Z","+10000-01-01T00:00:00Z","+09999-12-31T00:00:00Z","-0001-01-01T00:00:00Z","-0016-01-01T00:00:00Z","2026-02-03T00:00:00+16:00","2026-02-03T00:00:00-18:00","2026-02-03T23:59:60.5Z","2026-02-03T23:59:60.000000501Z")
    val formed=outside++List.fill(150)(instantText(g)).filter(text => Try(Instant.parse(text)).isSuccess)
    var refused=0
    formed.zipWithIndex.foreach { (bound,index) =>
      val filter=if(index%2==0) unfiltered.copy(after=Some(bound)) else unfiltered.copy(before=Some(bound))
      Try(SearchPolicy.microsecond(bound)) match {
        case Failure(error) => differing.add(s"the bound $bound: the definition fails with $error")
        case Success(Some(_)) => compare(filter)
        case Success(None) =>
          refused+=1
          val failures=List[(String,() => Any)]("the tag catalog" -> (() => store.search.tags("a",TagSearchQuery("",filter,None,100,SessionScope.none))),"the facets" -> (() => store.search.facets("a",filter)),"search" -> (() => store.search.search("a",SearchQuery("",SearchMode.Lexical,filter,3,0),None)))
          failures.foreach { (read,run) => reads+=1; Try(run()) match {
            case Failure(DomainError("invalid",_)) => ()
            case other => differing.add(s"the bound $bound, which the definition does not place, $read: PostgreSQL $other, where the refusal `invalid` is due")
          }}
      }
    }
    val started=sessions.flatMap(_._2)
    val halves=started.count(text => Instant.parse(text).getNano%1000==500)
    val measured=s"${sessions.size} sessions, ${started.size} with a start at ${started.flatMap(text => Try(placed(text)).toOption).distinct.size} microseconds ($halves starts at a half of a microsecond); ${filters.size} filters and ${formed.size} bounds of every form ($refused that the definition does not place) in $reads reads: " +
      s"$selections selections, $some filters that pass some sessions and not all; the decimal rounding to the even microsecond answers $decimal filters otherwise, a comparison of the instants $exact"
    assertEquals(differing.result,none,measured)
    assert(sessions.size==96 && halves>25 && filters.size>630 && some>350 && decimal>60 && exact>100 && refused>25 && formed.size-refused>90,measured)
  }}

  test("specified: a stored start that SearchPolicy does not place is no start to a time filter and fails no read, for generated stored starts of every form the JVM reads, a reader's own and another owner's, through PostgresSearch") { database { store =>
    val g=new Generator(20261231L)
    // Starts of every form the JVM reads, a third of them outside the domain: those a release before the start's
    // domain stored (PostgresStore.ingestLegacy), the others through the port.
    val formed=LazyList.continually(instantText(g)).filter(text => Try(Instant.parse(text)).isSuccess)
    val unplaced=(List("0000-01-01T00:00:00Z","+10000-01-01T00:00:00Z","-0001-01-01T00:00:00Z","2026-01-01T00:00:00+17:00","2026-01-01T00:00:00-16:00","2026-02-03T23:59:60.5Z","+1000000000-12-31T23:59:59.999999999Z")++
      formed.filter(text => !SearchPolicy.places(text)).take(33)).distinct
    val placedStarts=formed.filter(SearchPolicy.places).take(80).toList
    val tagged=scala.collection.mutable.Map.empty[UUID,String]
    def stored(owner: String,started: Option[String],index: Int): (String,Option[String]) = {
      val tag=f"$owner$index%03d"; val request=snapshot(s"start-$owner-$index",plain.copy(startedAt=started,tags=List(tag)),List("timed"))
      val receipt=if(started.forall(SearchPolicy.places)) store.archive.ingest(owner,request) else store.ingestLegacy(owner,request)
      publish(store,owner,receipt.sessionId,List(Nil)); tagged(receipt.sessionId)=tag
      tag -> started
    }
    val sessions=g.random.shuffle(unplaced.map(Option(_))++placedStarts.map(Option(_))++List.fill(4)(None)).zipWithIndex.map((started,index) => stored("a",started,index))
    // Another owner's, which a may not read: published ones and unpublished heads with such starts.
    unplaced.take(12).zipWithIndex.foreach((started,index) => stored("b",Some(started),index))
    unplaced.takeRight(12).zipWithIndex.foreach((started,index) => store.ingestLegacy("b",snapshot(s"head-b-$index",plain.copy(startedAt=Some(started)),List("timed"))))
    /** The sessions the definition has a filter pass: a start it does not place is none. */
    def passing(filter: SearchFilter): List[String] = sessions.collect { case (tag,started) if {
      val at=started.flatMap(SearchPolicy.microsecond)
      filter.after.forall(bound => at.exists(_>=placed(bound))) && filter.before.forall(bound => at.exists(_<=placed(bound)))
    } => tag }.sorted
    val differing=new Differences
    var reads=0; var selections=0; var some=0; var compared=0
    def compare(filter: SearchFilter): Unit = {
      val wanted=passing(filter)
      selections+=wanted.size; if(wanted.nonEmpty && wanted.size<placedStarts.size) some+=1
      compared+=1
      def place(read: String)=s"after ${filter.after.getOrElse("none")}, before ${filter.before.getOrElse("none")}, $read"
      def starts(tags: Seq[String]): String = tags.take(4).map(tag => s"$tag at ${sessions.toMap.apply(tag).getOrElse("no start")}").mkString("[","; ","]")
      // Each session has a tag of its own, so the tag catalog and the facets name the sessions that pass: a page of
      // the catalog and a field of the facets list the first 100 of them (every count is 1).
      def listed(read: String,found: => List[Facet]): Unit = { reads+=1; Try(found) match {
        case Failure(error) => differing.add(s"${place(read)}: PostgreSQL failed with $error, definition ${wanted.size} sessions")
        case Success(values) => if(values!=wanted.take(100).map(Facet(_,1))) differing.add(s"${place(read)}: PostgreSQL ${values.size} sessions, definition ${wanted.size}; only PostgreSQL ${starts(values.map(_.value).diff(wanted))}, only the definition ${starts(wanted.take(100).diff(values.map(_.value)))}")
      }}
      listed("the tag catalog",store.search.tags("a",TagSearchQuery("",filter,None,100,SessionScope.none)))
      listed("the facets",store.search.facets("a",filter).tags.sortBy(_.value))
      reads+=1
      Try(store.search.search("a",SearchQuery("",SearchMode.Lexical,filter,100,0),None)) match {
        case Failure(error) => differing.add(s"${place("search")}: PostgreSQL failed with $error, definition ${wanted.size} sessions")
        case Success(result) =>
          val tags=result.hits.flatMap(_.session.metadata.tags)
          if(result.total!=wanted.size || tags.distinct.size!=math.min(100,wanted.size) || !tags.forall(wanted.contains)) differing.add(s"${place("search")}: PostgreSQL counts ${result.total} sessions with the hits ${starts(tags)}, definition ${wanted.size}")
      }
      // The statements of a semantic leg, under every sixth filter. Through the port: the pass through the index and
      // the count of the leg's visible set (the corpus is smaller than a window, so every session of it is found).
      // And the exact pass, which the port takes only for a leg that came short: its statement as the adapter writes it.
      if(compared%6==1) {
        val q=SearchQuery("",SearchMode.Semantic,filter,100,0)
        reads+=1
        Try(store.search.search("a",q,Some(ProblemPublicationFixtures.vector))) match {
          case Failure(error) => differing.add(s"${place("semantic search")}: PostgreSQL failed with $error, definition ${wanted.size} sessions")
          case Success(result) => if(result.total!=wanted.size || !result.hits.flatMap(_.session.metadata.tags).forall(wanted.contains)) differing.add(s"${place("semantic search")}: PostgreSQL counts ${result.total} sessions, definition ${wanted.size}")
        }
        reads+=1
        val exact=store.search.pageStatement(store.search.statement("a",q,Some(ProblemPublicationFixtures.vector),Some(PostgresAdapter.stored(store.db,store.config)),LegPass.Exact),q)
        Try(store.db.transaction(c => Sql.rows(c,exact.sql,exact.args*)(r => (r.getInt("total"),Option(r.getObject("session_id",classOf[UUID])))))) match {
          case Failure(error) => differing.add(s"${place("the exact pass of a semantic leg")}: PostgreSQL failed with $error, definition ${wanted.size} sessions")
          case Success(rows) =>
            val found=rows.flatMap(_._2).map(id => tagged.getOrElse(id,"a session of another corpus"))
            if(rows.head._1!=wanted.size || found.distinct.size!=math.min(100,wanted.size) || !found.forall(wanted.contains)) differing.add(s"${place("the exact pass of a semantic leg")}: PostgreSQL counts ${rows.head._1} sessions with ${starts(found)}, definition ${wanted.size}")
        }
      }
    }
    // Without a bound every session passes, the ones with such starts among them; then bounds at and between the placed starts, and the widest.
    compare(unfiltered)
    val bounds=placedStarts.toVector
    val filters=List(unfiltered.copy(after=Some("0001-01-01T00:00:00+15:59:59")),unfiltered.copy(before=Some("9999-12-31T23:59:59.999999999-15:59:59")),unfiltered.copy(after=Some("0001-01-01T00:00:00+15:59:59"),before=Some("9999-12-31T23:59:59.999999999-15:59:59")))++
      List.fill(240)(g.random.nextInt(3) match {
        case 0 => unfiltered.copy(after=Some(g.pick(bounds)))
        case 1 => unfiltered.copy(before=Some(g.pick(bounds)))
        case _ => val pair=List(g.pick(bounds),g.pick(bounds)).sortBy(placed); unfiltered.copy(after=Some(pair.head),before=Some(pair.last))
      })
    filters.foreach(compare)
    val measured=s"${sessions.size} published sessions of the reader: ${unplaced.size} with a start the definition does not place, ${placedStarts.size} with a placed one, 4 without one; 12 published sessions and 12 unpublished heads of another owner with such starts; " +
      s"${filters.size+1} filters in $reads reads: $selections selections, $some filters that pass some placed starts and not all"
    assertEquals(differing.result,none,measured)
    assertEquals(passing(unfiltered).size,sessions.size,measured); assertEquals(passing(filters.head).size,placedStarts.size,measured)
    assert(unplaced.size==40 && sessions.size==124 && reads>800 && some>200,measured)
  }}

  /** A published session of owner `a` (a source of its own, `namespace`) whose one piece is `chunk`'s text, summary
    * and tags. The fixture stores the piece's `document` as the product did while it wrote that column, from the same
    * three fields; the statement of the releases before the word lists ([[foundBefore]]) reads it. */
  private def piece(store: PostgresStore,namespace: String,text: String,summary: String,tags: List[String]): UUID = {
    val session=store.archive.ingest("a",snapshot(namespace,plain,List("synthetic"))).sessionId
    val claim=store.archive.claim(Set(store.config.profile),ClaimScope.Owner("a"),300).get
    assertEquals(claim.sessionId,session)
    store.storePublication(claim,List(IndexedChunk(Chunk(UUID.randomUUID(),session,text,summary,tags,Nil,0.0),ProblemPublicationFixtures.vector)))
    session
  }
  private val lexicalPage=100
  private def lexicalQuery(text: String): SearchQuery = SearchQuery(text,SearchMode.Lexical,unfiltered,lexicalPage,0)
  /** The sessions reader `a` finds for a typed text in lexical mode, through [[PostgresSearch.search]]. */
  private def found(store: PostgresStore,text: String): Set[UUID] = {
    val result=store.search.search("a",lexicalQuery(text),None)
    val sessions=result.hits.map(_.session.id).toSet
    assertEquals(result.total,sessions.size,text); assertEquals(result.countScope,SearchCountScope.ExactMatches,text)
    sessions
  }
  /** The sessions the lexical statement of [[PostgresSearch]] found before the word lists (the word-search
    * specification, section 11: "the before side is today's statement kept in the test"): the typed text as it is
    * typed against the pieces' `document`, under the same authorization, paged by the production page statement. */
  private def foundBefore(store: PostgresStore,text: String): Set[UUID] = {
    val authorized=s"(SELECT true FROM ch_sources s CROSS JOIN LATERAL(${GenerationRows.publishedInfo("s.id","s.published","ch")}) r WHERE s.id=ch.session_id AND ${store.postgres.indexVisible} OFFSET 0)"
    val fields="ch.id,ch.generation,ch.session_id,ch.revision,ch.ordinal,ch.document,ch.embedding"
    val before=SearchStatement(s"WITH candidates AS(SELECT $fields,ts_rank_cd(ch.document,websearch_to_tsquery('english',?)) AS lex FROM ch_search_chunks ch WHERE ch.document @@ websearch_to_tsquery('english',?) AND $authorized),scored AS(SELECT *,lex AS score FROM candidates),sessions AS(SELECT DISTINCT ON(session_id) * FROM scored ORDER BY session_id,score DESC,${SearchPolicy.tieBreakSql("")})",
      List(text,text,"a","a","a"))
    val page=store.search.pageStatement(before,lexicalQuery(text))
    store.db.transaction(c => Sql.rows(c,page.sql,page.args*)(r => Option(r.getObject("session_id",classOf[UUID]))).flatten.toSet)
  }

  test("specified: a lexical search finds a word inside a path, a file name and a camel-case name") { database { store =>
    val path=piece(store,"words-path","the unit is deploy/team-services/gateway_deploy.py as written","synthetic",Nil)
    val file=piece(store,"words-file","edit ArchiveIndex.scala next","synthetic",Nil)
    val camel=piece(store,"words-camel","class PostgresArchiveIndex goes first","synthetic",Nil)
    val summarized=piece(store,"words-summary","nothing of that kind","kept in SummaryIndex.scala",List("synthetic","tag.gateway"))
    val expected=List[(String,Set[UUID])](
      // A word inside a path and a file name; the term with punctuation is the phrase of its words (R64).
      "gateway" -> Set(path,summarized),"services" -> Set(path),"gateway_deploy.py" -> Set(path),"deploy.gateway" -> Set.empty,"team-services/gateway" -> Set(path),
      // A typed term is not cut at a change of case (O4): the compound, in any case; the parts are found when typed as words.
      "ArchiveIndex" -> Set(file),"archiveindex" -> Set(file),"ARCHIVEINDEX.SCALA" -> Set(file),"postgresarchiveindex" -> Set(camel),
      "archive index" -> Set(file,camel),"\"archive index\"" -> Set(file,camel),"\"index archive\"" -> Set.empty,"postgres" -> Set(camel),"scala" -> Set(file,summarized),
      // The summary and the tags are in the list as the text is (R16), each a run of its own (R17).
      "summary index" -> Set(summarized),"\"index scala\"" -> Set(file,summarized),"tag" -> Set(summarized),"\"kind kept\"" -> Set.empty,"\"scala synthetic\"" -> Set.empty,
      "chive" -> Set.empty)
    assertEquals(expected.map((text,_) => text -> found(store,text)),expected)
    // What the word lists add: the statement before them finds the word in none of these places.
    assertEquals(foundBefore(store,"gateway"),Set.empty[UUID]); assertEquals(foundBefore(store,"archive index"),Set.empty[UUID])
  }}

  test("regression: a term with a word that is no stop word still matches") { database { store =>
    val phrase=piece(store,"kept-phrase","copper bridge over the river","synthetic",Nil)
    val separated=piece(store,"kept-separated","copper narrow bridge","synthetic",Nil)
    val tunnel=piece(store,"kept-tunnel","copper tunnel","synthetic",Nil)
    val bridge=piece(store,"kept-bridge","plain bridge","synthetic",Nil)
    val hyphenated=piece(store,"kept-hyphenated","the mount is read-only today","synthetic",Nil)
    val dotted=piece(store,"kept-dotted","update flake.lock and commit","synthetic",Nil)
    val expected=List[(String,Set[UUID])](
      "copper" -> Set(phrase,separated,tunnel),"bridges" -> Set(phrase,separated,bridge),"copper bridge" -> Set(phrase,separated),"\"copper bridge\"" -> Set(phrase),
      "copper OR plain" -> Set(phrase,separated,tunnel,bridge),"copper or plain" -> Set(phrase,separated,tunnel,bridge),"copper tunnel OR plain bridge" -> Set(tunnel,bridge),
      "copper -bridge" -> Set(tunnel),"bridge -\"copper bridge\"" -> Set(separated,bridge),"-copper bridge" -> Set(bridge),"\"the river\"" -> Set(phrase),
      "read-only" -> Set(hyphenated),"flake.lock" -> Set(dotted),"-read-only mount" -> Set.empty,"commit -flake.lock" -> Set.empty,"flake.lock OR read-only" -> Set(hyphenated,dotted),
      // A text without a lexeme is no empty query: it matches nothing, before and now (R65).
      "->" -> Set.empty,"!=" -> Set.empty,"   " -> Set.empty,"the" -> Set.empty)
    assertEquals(expected.map((text,_) => text -> foundBefore(store,text)),expected)
    assertEquals(expected.map((text,_) => text -> found(store,text)),expected)
    // The empty query lists the sessions with a piece.
    assertEquals(found(store,""),Set(phrase,separated,tunnel,bridge,hyphenated,dotted))
  }}

  test("specified: a hyphenated or dotted term made only of stop words matched before and matches nothing now") { database { store =>
    val hyphenated=piece(store,"stop-hyphenated","use for-each here","synthetic",Nil)
    val dotted=piece(store,"stop-dotted","call it.each in the test","synthetic",Nil)
    val before=List[(String,Set[UUID])]("for-each" -> Set(hyphenated),"it.each" -> Set(dotted))
    assertEquals(before.map((text,_) => text -> foundBefore(store,text)),before)
    assertEquals(before.map((text,_) => text -> found(store,text)),before.map((text,_) => text -> Set.empty[UUID]))
    // The other words of the same pieces are found as before.
    assertEquals(found(store,"use"),Set(hyphenated)); assertEquals(found(store,"test"),Set(dotted))
  }}

  test("specified: words joined by an operator character or a colon in one run were joined by AND and are a phrase now") { database { store =>
    val calledAdjacent=piece(store,"joined-call","call fn(arg) first","synthetic",Nil)
    val calledApart=piece(store,"apart-call","fn takes one arg","synthetic",Nil)
    val keyedAdjacent=piece(store,"joined-key","set key:value there","synthetic",Nil)
    val keyedApart=piece(store,"apart-key","the key has no value","synthetic",Nil)
    val before=List[(String,Set[UUID])]("fn(arg)" -> Set(calledAdjacent,calledApart),"key:value" -> Set(keyedAdjacent,keyedApart),"fn|arg" -> Set(calledAdjacent,calledApart),"key&value" -> Set(keyedAdjacent,keyedApart))
    val now=List[(String,Set[UUID])]("fn(arg)" -> Set(calledAdjacent),"key:value" -> Set(keyedAdjacent),"fn|arg" -> Set(calledAdjacent),"key&value" -> Set(keyedAdjacent))
    assertEquals(before.map((text,_) => text -> foundBefore(store,text)),before)
    assertEquals(now.map((text,_) => text -> found(store,text)),now)
    // The two words as two terms are joined by AND, as before.
    assertEquals(found(store,"fn arg"),Set(calledAdjacent,calledApart)); assertEquals(foundBefore(store,"fn arg"),Set(calledAdjacent,calledApart))
  }}

  /** Two published sessions of one piece each, of equal vectors. The first one's chunk, and so its list, holds
    * `listedword`; its old `document` columns are set to hold `documentword`, which its chunk does not. */
  private def listedAndDocument(store: PostgresStore): (UUID,UUID) = {
    val listed=piece(store,"lists-listed","listedword in the chunk","synthetic",Nil)
    val other=piece(store,"lists-other","another chunk","synthetic",Nil)
    store.db.transaction { c =>
      assertEquals(Sql.exec(c,"UPDATE ch_chunks ch SET document=to_tsvector('english','documentword') FROM ch_generations g WHERE g.id=ch.generation AND g.session_id=?",listed),1)
      assertEquals(Sql.exec(c,"UPDATE ch_search_chunks SET document=to_tsvector('english','documentword') WHERE session_id=?",listed),1)
    }
    (listed,other)
  }
  private val scoreTolerance=1e-12
  /** Hybrid: both sessions are in the window by their vectors; the lexical credit, the reciprocal of the first lexical
    * rank, goes to the piece whose list holds the text, and a text that only the old column holds earns none. */
  private def creditsTheList(listed: UUID,other: UUID,read: SearchQuery => SearchResult): Unit = {
    def scores(text: String): Map[UUID,Double] = read(SearchQuery(text,SearchMode.Hybrid,unfiltered,lexicalPage,0)).hits.map(hit => hit.session.id -> hit.score).toMap
    val (withList,withDocument,withNeither)=(scores("listedword"),scores("documentword"),scores("neitherword"))
    assertEquals(withNeither.keySet,Set(listed,other))
    assertEqualsDouble(withList(listed)-withNeither(listed),1.0/(SearchPolicy.reciprocalRankConstant+1),scoreTolerance); assertEqualsDouble(withList(other),withNeither(other),scoreTolerance)
    assertEquals(withDocument,withNeither)
  }

  test("specified: lexical and hybrid search read the pieces' word lists, and the old document column not at all") { database { store =>
    val (listed,other)=listedAndDocument(store)
    assertEquals(foundBefore(store,"documentword"),Set(listed)); assertEquals(foundBefore(store,"listedword"),Set.empty[UUID])
    assertEquals(found(store,"listedword"),Set(listed)); assertEquals(found(store,"documentword"),Set.empty[UUID])
    creditsTheList(listed,other,store.search.search("a",_,Some(ProblemPublicationFixtures.vector)))
  }}

  /** A published session of owner `a` (a source of its own, `namespace`) with a piece for each text and vector, in
    * their order. */
  private def pieces(store: PostgresStore,namespace: String,chunks: List[(String,List[Double])]): UUID = {
    val session=store.archive.ingest("a",snapshot(namespace,plain,List("synthetic"))).sessionId
    val claim=store.archive.claim(Set(store.config.profile),ClaimScope.Owner("a"),300).get
    assertEquals(claim.sessionId,session)
    store.storePublication(claim,chunks.map((text,vector) => IndexedChunk(Chunk(UUID.randomUUID(),session,text,"synthetic",Nil,Nil,0.0),vector)))
    session
  }
  private def hybridQuery(text: String): SearchQuery = SearchQuery(text,SearchMode.Hybrid,unfiltered,lexicalPage,0)
  /** A term that the rule cuts: typed as it is, PostgreSQL reads it as one lexeme, which no list holds. */
  private val cutTerm="flake.lock"

  test("specified: in hybrid the lexical credit goes to the piece whose list matches the rewritten term") { database { store =>
    // Two pieces of equal vectors, both among the nearest: only the ranking of the candidates tells them apart.
    val dotted=piece(store,"credit-dotted","update flake.lock and commit","synthetic",Nil)
    val other=piece(store,"credit-other","another chunk","synthetic",Nil)
    def read(text: String): SearchResult = store.search.search("a",hybridQuery(text),Some(ProblemPublicationFixtures.vector))
    def scores(result: SearchResult): Map[UUID,Double] = result.hits.map(hit => hit.session.id -> hit.score).toMap
    val (cut,neither)=(read(cutTerm),read("neitherword"))
    assertEquals(scores(neither).keySet,Set(dotted,other))
    assertEquals(cut.hits.map(_.session.id),List(dotted,other))
    assertEqualsDouble(scores(cut)(dotted)-scores(neither)(dotted),1.0/(SearchPolicy.reciprocalRankConstant+1),scoreTolerance)
    assertEqualsDouble(scores(cut)(other),scores(neither)(other),scoreTolerance)
  }}

  test("specified: in hybrid the lexical leg brings a piece that matches the rewritten term and is not among the nearest") { database { store =>
    // One session holds more pieces than a leg takes, each nearer the query than the one piece of the other session,
    // whose list matches the term. Under a scope the semantic leg ranks exactly: its window is the crowd's nearest.
    val crowded=SearchPolicy.candidatesPerLeg+1
    def near(index: Int): List[Double] = { val angle=0.1+0.0005*index; List(math.cos(angle),math.sin(angle),0.0) }
    val crowd=pieces(store,"leg-crowd",List.tabulate(crowded)(index => s"crowd piece $index" -> near(index)))
    val far=pieces(store,"leg-far",List("update flake.lock and commit" -> List(0.0,0.0,1.0)))
    val scope=SessionScope(List(crowd,far),Nil)
    def read(mode: SearchMode,text: String): SearchResult = store.search.search("a",SearchQuery(text,mode,unfiltered,lexicalPage,0),scope,Some(ProblemPublicationFixtures.vector),ReadBudget.unrestricted)
    assertEquals(read(SearchMode.Semantic,cutTerm).hits.map(_.session.id),List(crowd))
    assertEquals(read(SearchMode.Hybrid,"neitherword").hits.map(_.session.id),List(crowd))
    val found=read(SearchMode.Hybrid,cutTerm)
    assertEquals(found.hits.map(_.session.id).toSet,Set(crowd,far)); assertEquals(found.total,2)
    assertEquals(found.hits.find(_.session.id==far).map(_.chunks.map(_.text)),Some(List("update flake.lock and commit")))
  }}

  test("specified: a lexical search scores and orders its hits by the rewritten term") { database { store =>
    // Two pieces that hold the term, one of them twice: the cover density of the rewritten term tells them apart.
    val twice=piece(store,"scored-twice","flake.lock is updated, then flake.lock is committed","synthetic",Nil)
    val once=piece(store,"scored-once","update flake.lock and commit","synthetic",Nil)
    def scores(result: SearchResult): List[(UUID,Double)] = result.hits.map(hit => hit.session.id -> hit.score)
    val found=scores(store.search.search("a",lexicalQuery(cutTerm),None))
    assertEquals(found.map(_._1).toSet,Set(twice,once))
    assert(found.forall(_._2>0.0),found.toString)
    assert(found.toMap.apply(twice)>found.toMap.apply(once),found.toString)
    assertEquals(found.map(_._1),List(twice,once))
    assertEquals(found.toMap,scores(store.search.searchLegacy("a",lexicalQuery(cutTerm),None)).toMap)
  }}

  test("specified: hybrid's lexical leg takes at most candidatesPerLeg pieces, the best by their rank") { database { store =>
    // One session holds more pieces than a leg takes, each with the word twice and nearer the query than the one
    // piece of the other session, which holds the word once: that piece is in neither leg's window. The pieces
    // beyond a leg's bound are the room the vector index has to miss some of the nearer ones.
    val beyond=200
    def near(index: Int): List[Double] = { val angle=0.1+0.0005*index; List(math.cos(angle),math.sin(angle),0.0) }
    val crowd=pieces(store,"bound-crowd",List.tabulate(SearchPolicy.candidatesPerLeg+beyond)(index => s"boundword and boundword again in piece $index" -> near(index)))
    val far=pieces(store,"bound-far",List("boundword alone" -> List(0.0,0.0,1.0)))
    // Both sessions match: lexical mode, which has no window, finds both.
    assertEquals(found(store,"boundword"),Set(crowd,far))
    val hybrid=store.search.search("a",hybridQuery("boundword"),Some(ProblemPublicationFixtures.vector))
    assertEquals((hybrid.hits.map(_.session.id),hybrid.total),(List(crowd),1))
  }}

  test("specified: the oracle reads the list of each stored chunk and takes the rewritten text") { database { store =>
    val (listed,other)=listedAndDocument(store)
    creditsTheList(listed,other,store.search.searchLegacy("a",_,Some(ProblemPublicationFixtures.vector)))
    val dotted=piece(store,"lists-dotted","update flake.lock and commit","synthetic",Nil)
    def oracle(text: String): Set[UUID] = store.search.searchLegacy("a",lexicalQuery(text),None).hits.map(_.session.id).toSet
    val expected=List[(String,Set[UUID])]("listedword" -> Set(listed),"documentword" -> Set.empty,"flake.lock" -> Set(dotted),"lock" -> Set(dotted),"chunk" -> Set(listed,other))
    assertEquals(expected.map((text,_) => text -> oracle(text)),expected)
    assertEquals(expected.map((text,_) => text -> found(store,text)),expected)
  }}

  test("specified: no search reads the old document columns or their index: every mode, both passes of the semantic leg, the empty query and the oracle answer the same once they are dropped") {
    // A database of the case's own: the columns go, which no other suite may find gone.
    OwnedDatabase.created("search_without_document") { config => OwnedDatabase.service(config) { db =>
      db.initialize()
      val store=new PostgresStore(config,IndexProfileCatalog.current(config),db)
      val sessions=List("copper bridge over the river","copper narrow bridge","copper tunnel","update flake.lock and commit","the mount is read-only today").zipWithIndex.map((text,index) => piece(store,s"dropped-$index",text,"synthetic",Nil))
      val texts=List("","copper bridge","\"copper bridge\"","copper -bridge","copper OR flake.lock","read-only","->","neitherword")
      // Without a scope the semantic leg runs through the index; under one it ranks the scope's pieces exactly.
      val scopes=List("no scope" -> SessionScope.none,"scope" -> SessionScope(sessions.take(4),Nil))
      def shown(result: SearchResult): String = s"${result.hits.map(hit => (hit.session.id,hit.chunks.map(_.id),hit.score))} total ${result.total} ${result.countScope} ${result.rankingLimit}"
      def answers(): List[(String,String)] = for(mode <- List(SearchMode.Lexical,SearchMode.Semantic,SearchMode.Hybrid); text <- texts; read <- scopes.map(_._1):+"oracle") yield {
        val query=SearchQuery(text,mode,unfiltered,lexicalPage,0); val vector=Option.when(mode!=SearchMode.Lexical)(ProblemPublicationFixtures.vector)
        s"$mode [$text] $read" -> shown(scopes.toMap.get(read).fold(store.search.searchLegacy("a",query,vector))(scope => store.search.search("a",query,scope,vector,ReadBudget.unrestricted)))
      }
      val before=answers()
      assertEquals(before.size,3*texts.size*3)
      assert(before.exists((read,answer) => read=="Lexical [copper bridge] no scope" && answer.contains("total 2 ")) && before.exists((read,answer) => read=="Semantic [] scope" && answer.contains("total 4 ")),before.mkString("\n"))
      OwnedDatabase.connected(config) { c =>
        List("ALTER TABLE ch_search_chunks DROP COLUMN document","ALTER TABLE ch_chunks DROP COLUMN document").foreach(Sql.exec(c,_))
      }
      assertEquals(answers(),before)
    }}
  }

  /** A session of the archive as a case ingests it: by the layout before epochs or by epochs, and its revisions in
    * their order, the last of which is its head. */
  private final case class Planned(label: String,legacy: Boolean,revisions: List[IngestRequest]) {
    def head: IngestRequest = revisions.last
    /** What the archive projects of the head for literal matching, field by field. */
    def fields: List[String] = ArchiveProjection.metadataValues(head.metadata,head.source)++head.messages.map(_.text)
  }
  private def ingest(store: PostgresStore,owner: String,planned: Planned): UUID = {
    val archive=if(planned.legacy) new PostgresArchive(store.db,store.config,RevisionLayoutPolicy.Legacy) else store.postgres
    planned.revisions.zipWithIndex.map((request,revision) => archive.ingest(owner,request.copy(expectedRevision=revision)).sessionId).last
  }
  /** The expression of one quoted text operand in the lexical mode, and its parse. ExpressionSyntax bounds a literal to
    * 512 UTF-8 bytes, so to 512 code points of its fold; a longer operand reaches the port only from a caller that
    * builds the parsed expression itself, as here. */
  private def lexical(operand: String): (ArchiveQuery,ParsedArchiveExpression) = {
    val expression="mode:lexical "+Json.fromString(operand).noSpaces
    val parsed=if(utf8(operand)<=512) ArchiveExpression.parse(expression) else ParsedArchiveExpression(ArchiveExpression.Text(operand),SearchMode.Lexical,List(TextTerm.single(operand)),ArchiveExpression.True)
    (ArchiveQuery(expression,ArchiveSort.Title,SortDirection.Asc,None,100,false),parsed)
  }
  /** Each fragment of a folded field by its first code point and the one after its last, counted in the fold. */
  private def fragmentBounds(folded: String): List[(Int,Int)] = {
    var start=0
    ArchiveProjection.fragments(folded).toList.map { fragment =>
      val size=fragment.codePointCount(0,fragment.length); val bounds=(start,start+size)
      start=start+size-ArchiveProjection.overlapScalars
      bounds
    }
  }

  private val lexicalAlphabet=foldAlphabet++Vector[Int]('"','\n',0x7,0x7f,0xfffd,0x4e2d,'n','d')
  /** Ingests the corpus of the lexical cases and returns its heads, which are the reader's: generated titles, metadata
    * values and message texts with sigmas, U+0130, characters of up to four bytes and LIKE's three; fields of several
    * fragments, with an occurrence across the end of a fragment and with runs that stand once; heads after an earlier
    * revision; one head in four of the layout before epochs. */
  private def lexicalCorpus(store: PostgresStore): List[(UUID,Planned)] = {
    val g=new Generator(20261205L)
    def drawn(minimum: Int,maximum: Int): String = g.text(lexicalAlphabet,minimum,maximum)
    def metadata(index: Int,title: String): Metadata = Metadata(title,Option.when(!g.chance(4))(drawn(1,8)),Option.when(g.chance(2))(s"/work_$index/100%\\"+drawn(0,4)),Option.when(g.chance(3))("git@host:"+drawn(1,6)),
      Option.when(!g.chance(4))(drawn(1,8)),Option.when(g.chance(3))(f"${index*7919}%040x"),g.pick(Vector("pi","Claude Code","codex_%","Π\u0130Σ")),Option.when(!g.chance(3))(drawn(1,6)),Some("2026-01-01T00:00:00Z"),None,List.fill(g.between(0,3))(drawn(1,6)))
    var planned=0
    def plan(label: String,title: String,texts: List[String]): Planned = {
      planned+=1
      val format=g.pick(SourceFormat.all.toVector)
      Planned(label,planned%4==0,List(snapshot(s"lexical-$planned",metadata(planned,title),texts,Nil,_.copy(format=format,producerSessionId=s"sess_$planned%"+drawn(0,3)))))
    }
    def numbered(token: Int => String,count: Int): String = (0 until count).map(token).mkString
    val generated=List.tabulate(10)(index => plan(s"short $index",drawn(0,12),List.fill(g.between(1,3))(drawn(0,30))))++
      List.tabulate(8)(index => plan(s"medium $index",drawn(1,20),List.fill(g.between(1,2))(drawn(100,600))))++
      // Texts of several fragments.
      List.tabulate(6)(index => plan(s"long $index",drawn(1,20),List(drawn(3000,7000),drawn(0,20))))
    // An occurrence across the end of a fragment, which the next fragment holds whole.
    val across=List(plan("across, ASCII","across",List("x"*4090+"Needle Boundary"+"z"*5000)),plan("across, of several bytes","\u0130 across",List("é"*2040+"ΟΔΟΣ \u0130stanbul"+"\ud83d\ude00"*1500)))
    // Fields of several fragments in which every run of a dozen code points stands once: a message of ASCII, one whose
    // fold is longer than the text in code points and in bytes, one with a sigma of each form, and a title.
    val runs=List(plan("run, ASCII","run",List(numbered(index => f"w$index%04d ",2500))),plan("run, of several bytes","run \u0130",List(numbered(index => f"ω$index%04d\u0130",2000))),
      plan("run, sigmas","run Σ",List(numbered(index => f"Σ$index%04dΑΣ ",1500))),plan("run, a title",numbered(index => f"t$index%04d-",1200),List("titled")))
    // Heads after an earlier revision: what only the earlier one held is not the head's.
    val revised=List(
      Planned("appended",false,List(snapshot("lexical-appended",plain.copy(title="appended"),List("antecedent \u0130 kept")),snapshot("lexical-appended",plain.copy(title="appended"),List("antecedent \u0130 kept","successor added ΟΔΟΣ")))),
      Planned("rewritten",false,List(snapshot("lexical-rewritten",plain.copy(title="retired title"),List("antecedent dropped Σ")),snapshot("lexical-rewritten",plain.copy(title="current title"),List("successor only")))),
      Planned("rewritten, legacy",true,List(snapshot("lexical-legacy",plain.copy(title="retired legacy"),List("antecedent legacy dropped")),snapshot("lexical-legacy",plain.copy(title="current legacy"),List("successor legacy")))))
    val heads=(generated++across++runs++revised).map(session => ingest(store,"a",session) -> session)
    // Another owner's head holds what these hold and is no row of this reader.
    ingest(store,"b",plan("private","private",generated.flatMap(_.head.messages.map(_.text)).take(4)))
    heads
  }
  /** Operand by operand, the heads PostgreSQL selects for the reader against those for which the definition holds. */
  private final class Selections(store: PostgresStore,heads: List[(UUID,Planned)]) {
    val differing=new Differences
    var selected=0; var unheld=0; var parsed=0; var candidates=0
    private val labels=heads.map((id,session) => id -> session.label).toMap
    def holds(session: Planned,operand: String): Boolean = ArchiveProjection.holds(session.head.metadata,session.head.source,session.head.messages.iterator,operand)
    def compare(operand: String): Unit = {
      val (query,expression)=lexical(operand)
      if(utf8(operand)<=512) { parsed+=1; if(expression.textOperands!=List(operand)) differing.add(s"${show(operand)}: the expression language reads ${expression.textOperands.map(show)}") }
      val wanted=heads.collect { case (id,session) if holds(session,operand) => id }.toSet
      // PostgresArchiveIndex.compile: by the fragments the trigram index names, or head by head.
      selected+=wanted.size; if(wanted.isEmpty) unheld+=1; if(LexicalCandidates.trigrams(operand)) candidates+=1
      def named(ids: Set[UUID]): String = ids.toList.map(id => labels.getOrElse(id,id.toString)).sorted.mkString("[",", ","]")
      Try(store.archiveIndex.browse("a",query,expression,Nil)) match {
        case Failure(error) => differing.add(s"${show(operand)}: PostgreSQL failed with $error, definition ${named(wanted)}")
        case Success(page) =>
          val found=page.rows.map(_.head.id).toSet
          if(found!=wanted || page.total!=wanted.size) differing.add(s"${show(operand)}: PostgreSQL ${named(found)} of ${page.total}, definition ${named(wanted)}")
      }
    }
    def corpus: String = s"${heads.size} heads (${heads.count(_._2.legacy)} of the layout before epochs) with ${heads.map(_._2.fields.size).sum} fields, ${heads.flatMap(_._2.fields).count(utf8(_)>ArchiveProjection.fragmentBytes)} of them of several fragments"
  }

  test("specified: the heads a lexical text operand selects are those for which ArchiveProjection.holds, for generated operands through the expression language") { database { store =>
    val heads=lexicalCorpus(store)
    val g=new Generator(20261215L)
    val fields=heads.flatMap(_._2.fields).filter(_.nonEmpty).toVector
    val large=fields.filter(field => field.codePointCount(0,field.length)>=100)
    def field(): String = if(g.chance(3)) g.pick(fields) else g.pick(large)
    val lengths=Vector(1,1,2,2,3,3,4,5,8,13,21,40,100,300,512)
    def varied(value: String): String = g.random.nextInt(5) match {
      case 0 | 1 => value
      case 2 => value.toUpperCase(Locale.ROOT)
      case 3 => text(points(value).map(Character.toUpperCase)*)
      case _ => TextFold.fold(value)
    }
    // A run of a field under the fold or as it stands, as it is or in capitals; such a run with one code point changed,
    // dropped, or replaced by a character that LIKE would read as any one or as any run.
    def held(): String = varied(g.slice(if(g.chance(3)) field() else TextFold.fold(field()),g.pick(lengths)))
    def near(): String = {
      val all=points(g.slice(TextFold.fold(field()),g.pick(lengths.filter(_>1)))); val at=g.random.nextInt(all.length)
      g.random.nextInt(4) match {
        case 0 => text(all.updated(at,g.pick(lexicalAlphabet))*)
        case 1 => text(all.updated(at,'_'.toInt)*)
        case 2 => text((all.take(at):+'%'.toInt)++all.drop(at+1+g.random.nextInt(3))*)
        case _ => text(all.patch(at,Nil,1)*)
      }
    }
    // The longest operand the language carries, 512 code points of one byte each, which is the fragments' overlap.
    val ascii=large.filter(field => utf8(field)==field.length && field.length>=ArchiveProjection.overlapScalars)
    def widest(): String = { val folded=TextFold.fold(g.pick(ascii)); val from=g.random.nextInt(folded.length-ArchiveProjection.overlapScalars+1); folded.substring(from,from+ArchiveProjection.overlapScalars) }
    val chosen=List("%","_","\\","%%","__","%_","\\\\","\\%","i","I","\u0131","\u0130","\u0307","i\u0307","Σ","σ","ς","ΟΔΟΣ","οδοσ","οδος","ΑΣ","ß","\u1e9e","ss","é","É","e\u0301","E\u0301","\ud801\udc00","\ud801\udc28","\ud83d\ude00",
      "needle boundary","NEEDLE BOUNDARY","needle  boundary","xneedle","boundaryz","ΟΔΟΣ \u0130STANBUL","οδοσ i\u0307","\"","\n"," ","antecedent","successor","kept","dropped","retired","current","legacy","sess_","pi","PI","historian","titled")
    val operands=(chosen++List.fill(330)(held())++List.fill(12)(widest())++List.fill(130)(near())++List.fill(70)(g.text(lexicalAlphabet,1,4))).filter(operand => operand.nonEmpty && utf8(operand)<=512).distinct
    val selections=new Selections(store,heads)
    operands.foreach(selections.compare)
    val widths=operands.map(operand => TextFold.fold(operand).codePointCount(0,TextFold.fold(operand).length))
    val measured=s"${selections.corpus}; ${operands.size} operands of 1 to ${widths.max} code points, ${widths.count(_>100)} of more than 100: ${selections.unheld} held by no head, ${selections.selected} selections; " +
      s"${selections.candidates} matched through the trigram index's candidates and ${operands.size-selections.candidates} head by head"
    assertEquals(selections.differing.result,none,measured)
    assertEquals(selections.parsed,operands.size,measured)
    assert(operands.size>380 && widths.max==ArchiveProjection.overlapScalars && widths.count(_>100)>25 && selections.unheld>90 && selections.selected>2100 && selections.candidates>90 && operands.size-selections.candidates>280,measured)
  }}

  test("specified: the heads a lexical text operand selects are those for which ArchiveProjection.holds, for operands longer than the expression language carries, which only a fragment that holds them whole selects") { database { store =>
    val heads=lexicalCorpus(store)
    val g=new Generator(20261225L)
    val folds=heads.flatMap(_._2.fields).map(TextFold.fold)
    // Of 512 code points, the fragments' overlap, in more than 512 bytes: the next fragment holds what the end of one cuts.
    val wide=folds.filter(folded => folded.codePointCount(0,folded.length)>=ArchiveProjection.overlapScalars && utf8(folded)>folded.length).toVector
    val widest=List.fill(45) { val all=points(g.pick(wide)); val from=g.random.nextInt(all.length-ArchiveProjection.overlapScalars+1); cut(all,from,from+ArchiveProjection.overlapScalars) }.filter(utf8(_)>512).distinct
    // Longer than 512 code points: runs of the fields of several fragments that end at, before and after the end of a
    // fragment, begin at, before and after the start of the next, or are a whole fragment and one code point more.
    val long=heads.map(_._2).filter(_.label.startsWith("run")).flatMap(_.fields).map(TextFold.fold).filter(utf8(_)>ArchiveProjection.fragmentBytes).flatMap { folded =>
      val all=points(folded)
      fragmentBounds(folded).dropRight(1).take(2).flatMap { (start,end) =>
        val sizes=List(ArchiveProjection.overlapScalars+1,ArchiveProjection.overlapScalars+2,600,1500,end-start,end-start+1)
        sizes.flatMap(size => List(end-size,end-size+1,end-ArchiveProjection.overlapScalars-1,end-ArchiveProjection.overlapScalars,start).map(_ -> size))
      }.distinct.collect { case (from,size) if from>=0 && from+size<=all.length => cut(all,from,from+size) }
    }.distinct
    val selections=new Selections(store,heads)
    widest.foreach(selections.compare)
    val (widestSelected,widestUnheld)=(selections.selected,selections.unheld)
    long.foreach(selections.compare)
    // A longer operand that occurs in a field and that no fragment of the field holds whole: the rule is the
    // fragments', not the field's.
    val apart=long.count(operand => !heads.exists((_,session) => selections.holds(session,operand)) && folds.exists(_.contains(operand)))
    val measured=s"${selections.corpus}; ${widest.size} operands of 512 code points in more bytes ($widestUnheld held by no head, $widestSelected selections) and ${long.size} of 513 to ${long.map(operand => operand.codePointCount(0,operand.length)).max} code points " +
      s"(${selections.unheld-widestUnheld} held by no head, $apart of those in a field that no fragment holds whole, ${selections.selected-widestSelected} selections)"
    assertEquals(selections.differing.result,none,measured)
    assertEquals((selections.parsed,widestUnheld),(0,0),measured)
    assert(widest.size>35 && long.size>120 && apart>50 && selections.selected-widestSelected>65,measured)
  }}

  private val evidenceAlphabet=Vector[Int]('a','i','I',0x130,0x130,0x307,0x131,0x3a3,0x3c3,0x3c2,0x391,' ','n',0xe9,0x1f600,0x10400,0x10428,'s',0xdf)
  /** The message texts of the evidence cases: U+0130 before, inside and after an occurrence, alone and repeated; sigmas
    * of each form; characters of two, three and four bytes; an occurrence far into a text of several fragments, after
    * hundreds of U+0130; generated texts of single characters, and of words, for runs of which the trigram index names
    * candidates (the last twelve). */
  private def evidenceTexts(g: Generator): List[String] = {
    val chosen=List("\u0130","\u0130\u0130","a\u0130b","\u0130stanbul'da \u0130Y\u0130 i\u015fler","x\u0130\u0130\u0130 needle \u0130 after","need\u0130le \u0130needle needle\u0130","ΟΔΟΣ ΟΔΟΣΑ Σ ΑΣ","\ud83d\ude00\u0130\ud83d\ude00 i\u0307 \ud801\udc00\ud801\udc28",
      "i\u0307\u0130I\u0307\u0131","Stra\u00dfe STRA\u1e9eE \u00c9 e\u0301","\u0130"*700+"needle \u0130"+"x"*20,"é\u0130"*1200+"ΟΔΟΣ needle"+"\ud83d\ude00"*600)
    val words=Vector("needle","alpha","beta","delta","\u0130","\u0130","i\u0307","\u0131","Σ","ΟΔΟΣ","σα","\ud83d\ude00","é","\ud801\udc00"," "," ","n","a","\u0130stanbul")
    chosen++List.fill(8)(g.text(evidenceAlphabet,3,160))++List.fill(12)(List.fill(g.between(2,24))(g.pick(words)).mkString)
  }
  /** A head of the evidence cases. No value of its metadata, nor of its source, holds an operand of the cases but `codex`. */
  private def evidenceSession(index: Int,texts: List[String]): Planned = Planned(s"evidence $index",index%4==3,
    List(snapshot(s"evidence-$index",plain.copy(title=s"T$index",producer="QQ"),texts,Nil,_.copy(format=SourceFormat.Codex,producerSessionId="ZZ"))))
  /** A run of a text under the fold or as it stands, as it is or in capitals. */
  private def evidenceOperand(g: Generator,texts: Vector[String],maximum: Int): String = {
    val value=g.slice(if(g.chance(2)) g.pick(texts) else TextFold.fold(g.pick(texts)),maximum)
    g.random.nextInt(4) match {
      case 0 | 1 => value
      case 2 => value.toUpperCase(Locale.ROOT)
      case _ => text(points(value).map(Character.toUpperCase)*)
    }
  }
  /** Operand by operand, every page of an archive search for the reader: its rows against the heads for which
    * ArchiveProjection.holds, and each row's evidence against the first occurrences the definition places. */
  private final class Evidence(store: PostgresStore,heads: Map[UUID,Planned]) {
    val differing=new Differences
    var rows=0; var spans=0; var moved=0; var widened=0; var second=0; var bare=0; var searches=0
    def compare(operand: String): Unit = {
      val (query,expression)=lexical(operand)
      val wanted=heads.collect { case (id,session) if ArchiveProjection.holds(session.head.metadata,session.head.source,session.head.messages.iterator,operand) => id }.toSet
      var cursor=Option.empty[String]; var more=true; var found=Set.empty[UUID]
      while(more) Try(store.archiveIndex.sourceSearch("a",query.copy(cursor=cursor,limit=ArchiveSearchPolicy.maximumPageSize),expression,Nil,ReadBudget.unrestricted)) match {
        case Failure(error) => differing.add(s"${show(operand)}: PostgreSQL failed with $error"); more=false
        case Success(result) =>
          searches+=1
          if(result.evidence.map(_.sessionId)!=result.page.rows.map(_.head.id)) differing.add(s"${show(operand)}: evidence of ${result.evidence.size} sessions for ${result.page.rows.size} rows")
          else result.page.rows.zip(result.evidence).foreach { (row,evidence) =>
            val session=heads(row.head.id)
            // By the positions of the messages: the place of the operand's first occurrence in each of the first that hold it.
            val occurrences=session.head.messages.zipWithIndex.flatMap((message,position) => TextFold.occurrence(message.text,operand).map((message,position,_))).take(ArchiveSearchPolicy.maximumMatches)
            val defined=occurrences.map((message,_,span) => ArchiveSourceMatch(row.head.view,Span(message.id,span.start,span.end),ArchiveMatchKind.Literal,operand,None))
            rows+=1; spans+=defined.size; if(defined.isEmpty) bare+=1
            occurrences.foreach { (message,position,span) =>
              val all=points(message.text); val at=TextFold.position(message.text,operand)-1; val width=TextFold.fold(operand).codePointCount(0,TextFold.fold(operand).length)
              // Where the span would be were the fold of every code point one code point.
              if(at+width>all.length || (utf8(cut(all,0,at)),utf8(cut(all,0,at+width)))!=(span.start,span.end)) moved+=1
              // A span whose fold has more code points than the operand's: the occurrence begins or ends inside the fold
              // of a U+0130, which the span takes whole.
              val bytes=message.text.getBytes(UTF_8)
              if(span.start>=0 && span.start<=span.end && span.end<=bytes.length) {
                val spanned=new String(bytes,span.start,span.end-span.start,UTF_8)
                if(spanned.codePointCount(0,spanned.length)+spanned.count(_=='\u0130')>width) widened+=1
              }
              // Not the head's first message: messages before it do not hold the operand, or one does and this is the second.
              if(position>0) second+=1
            }
            if(evidence.matches!=defined) differing.add(s"${show(operand)} in ${session.label} (${session.head.messages.map(message => show(message.text)).mkString("; ")}): PostgreSQL ${evidence.matches.map(found => (found.span,found.kind,found.view))}, definition ${defined.map(_.span)} in the head's view")
          }
          found++=result.page.rows.map(_.head.id); cursor=result.page.nextCursor; more=cursor.nonEmpty
      }
      if(found!=wanted) differing.add(s"${show(operand)}: PostgreSQL selects ${found.toList.map(heads(_).label).sorted}, the definition ${wanted.toList.map(heads(_).label).sorted}")
    }
    def measured(operands: List[String]): String = s"${heads.size} heads (${heads.values.count(_.head.messages.size>1)} of several messages, ${heads.values.count(_.legacy)} of the layout before epochs); ${operands.size} operands (${operands.count(utf8(_)>512)} longer than the expression language carries, " +
      s"${operands.count(operand => LexicalCandidates.trigrams(operand) && utf8(operand)<=512)} with candidates of the trigram index) in $searches searches: $rows rows with $spans spans, $bare rows without one; $moved spans that a U+0130 before or in them moves, $widened that take a U+0130 whole for a part of its fold, $second not in the head's first message"
  }

  test("specified: the span of a literal's evidence is TextFold.occurrence of the operand in the message that holds it") { database { store =>
    val g=new Generator(20261206L)
    val texts=evidenceTexts(g)
    // Letters whose fold has another number of bytes than they have: the Kelvin sign, U+023A and the capital sharp s.
    val sized="\u212aelvin \u023a\u1e9e needle \u212a"
    val heads=(texts:+sized).zipWithIndex.map((value,index) => evidenceSession(index,List(value))).map(session => ingest(store,"a",session) -> session).toMap
    val operands=(List("k","\u212a","kelvin","\u2c65","\u023a\u1e9e","\u1e9e needle","needle \u212a","i","I","\u0307","i\u0307","\u0130","I\u0307","\u0131","\u0130\u0130","\u0307i","i\u0307i","\u0307\u0130","Σ","σ","ς","ΟΔΟΣ","οδοσ","οδος","ΔΟΣ","ΑΣ","ας","σα","needle","NEEDLE","Needle \u0130","e \u0130","le\u0130","\u0130needle",
      "\ud83d\ude00","\ud83d\ude00\u0130","\u0130\ud83d\ude00","\ud801\udc00","\ud801\udc28","é","É","é\u0130","é\u0130ο","ß","\u1e9e","e\u0301","\u0301"," ","codex","absent everywhere")++
      // Longer than the expression language carries: their heads are found by the fragments, their evidence by a scan.
      List("\u0130"*257,"\u0130"*300,"é\u0130"*200)++
      List.fill(170)(evidenceOperand(g,texts.toVector,g.pick(Vector(1,2,3,3,4,4,6,8,12,30))))++
      // Runs of the texts of words: most have the trigrams by which the index names their messages.
      List.fill(50)(evidenceOperand(g,texts.takeRight(12).toVector,24))).distinct
    val evidence=new Evidence(store,heads)
    operands.foreach(evidence.compare)
    val measured=evidence.measured(operands)
    assertEquals(evidence.differing.result,none,measured)
    assert(operands.size>180 && evidence.spans>900 && evidence.moved>540 && evidence.widened>100 && evidence.bare>=heads.size,measured)
  }}

  test("specified: a literal's evidence is of the first two messages that hold the operand, by their positions") { database { store =>
    val g=new Generator(20261216L)
    val texts=evidenceTexts(g).toVector
    // Sessions of three or four messages, of which several hold an operand; one begins with a message without text.
    val planned=List.tabulate(9)(index => evidenceSession(index,g.sample(texts,g.between(3,4))))++List(evidenceSession(9,""::g.sample(texts,3)),evidenceSession(10,List(texts(4))))
    val heads=planned.map(session => ingest(store,"a",session) -> session).toMap
    val operands=(List("i","\u0307","i\u0307","\u0130","Σ","σ","ς","ΟΔΟΣ","needle","é","\ud83d\ude00"," ","codex","absent everywhere","\u0130"*257)++List.fill(110)(evidenceOperand(g,texts,g.pick(Vector(1,2,3,4,6,12,24))))).distinct
    val evidence=new Evidence(store,heads)
    operands.foreach(evidence.compare)
    val measured=evidence.measured(operands)
    assertEquals(evidence.differing.result,none,measured)
    assert(operands.size>80 && evidence.spans>520 && evidence.second>350 && evidence.moved>360,measured)
  }}

  private val archiveValues=Vector("Alpha","alpha","ALPHA","Beta","beta","ΟΔΟΣ","οδος","οδοσ","ΟΔΟΣ Α","Σ","σ","ς","\u0130stanbul","i\u0307stanbul","istanbul","ISTANBUL","\u0131stanbul","Straße","STRASSE","STRA\u1e9eE","é","É","e\u0301","E\u0301",
    "\ue000x","\uffffz","\ufffd","\ud801\udc00","\ud801\udc28","\ud83d\ude00","a","A","B","b","Z","z","Tag","tag","TAG","tAg","a_c","abc","a%c","100%","x y","\u212a","k")
  private val archiveInstants=Vector("2026-03-01T00:00:00Z","2026-03-01T00:00:00.000000001Z","2026-03-01T00:00:00.500Z","2026-03-01T00:00:00.999999999Z","2026-03-01T00:00:01Z","2026-03-01T00:00:01.123456789Z","2026-03-02T00:00:00Z")
  private val archiveRoots=Vector("native","yolo:Foo","yolo:foo","yolo:a.b_c-1","yolo:..","yolo:","yolo:a b","yolo:é","Yolo:Foo","yolo:Foo/bar")
  /** Ingests the corpus of the archive's cases: heads of two owners, the second's shared with the first, whose titles,
    * projects, branches, producers, models and tags are drawn from a few values of mixed case with sigmas, U+0130,
    * characters outside the BMP and high in it (so many keys are equal, and many are equal only under the fold) or are
    * absent; with a last timestamp from a message, from the metadata or none; in every state of a head's job. Returns,
    * by session, the tags stored of each head: its head's metadata's and the generated ones of its publication, in the
    * order they were stored. */
  private def archiveCorpus(store: PostgresStore): Map[UUID,List[String]] = {
    val g=new Generator(20261207L)
    val alphabet=Vector[Int]('a','A','b','Σ','σ','ς',0x130,'i',0xe000,0xffff,0x10400,0x10428,' ')
    def value(): String = if(g.chance(4)) g.text(alphabet,1,3) else g.pick(archiveValues)
    // Tags of one fold, which only the second key orders; the empty tag; a tag twice.
    val folds=Vector(List("Tag","tag","TAG","tAg"),List("ΟΔΟΣ","οδος"),List("Σ","σ"),List("\u0130stanbul","i\u0307stanbul","I\u0307STANBUL"),List("Straße","STRA\u1e9eE","straße"),List("\ud801\udc00x","\ud801\udc28x","\ud801\udc28X"),List("é","É"),List("\ue000A","\ue000a"))
    def tags(maximum: Int): List[String] = if(g.chance(5)) Nil else g.random.shuffle(List.fill(g.between(1,maximum))(if(g.chance(12)) "" else value())++(if(g.chance(2)) g.pick(folds) else Nil))
    def request(index: Int): IngestRequest = {
      // The last timestamp: none, the metadata's start, its end rather than its start, or the latest of the messages'.
      val timed=g.random.nextInt(5)
      val metadata=Metadata(if(g.chance(15)) "" else value(),Option.when(!g.chance(4))(value()),None,None,Option.when(!g.chance(4))(value()),None,value(),Option.when(!g.chance(3))(value()),
        Option.when(timed>=1)(g.pick(archiveInstants)),Option.when(timed>=2)(g.pick(archiveInstants)),tags(6))
      val count=g.between(1,5)
      val times=List.fill(count)(Option.when(timed>=3 && !g.chance(3))(g.pick(archiveInstants)))
      val format=g.pick(SourceFormat.all.toVector); val root=g.pick(archiveRoots); val subagent=Option.when(g.chance(3))("child")
      snapshot(s"archive-$index",metadata,List.fill(count)("listed"),times,_.copy(format=format,discoveryRootId=root,subagentId=subagent))
    }
    val heads=Map.newBuilder[UUID,List[String]]
    var index=0
    def next(): IngestRequest = { index+=1; request(index) }
    def generated(): List[List[String]] = List.fill(g.between(1,2))(tags(5))
    // The jobs that are claimed first: a head's job Complete under its publication, Running under a claim, and Failed.
    (0 until 20).foreach { _ => val head=next(); val pieces=generated(); val id=store.archive.ingest("a",head).sessionId; publish(store,"a",id,pieces); heads+=id -> (head.metadata.tags++pieces.flatten) }
    (0 until 8).foreach { _ => val head=next(); val id=store.archive.ingest("a",head).sessionId; assertEquals(store.archive.claim(Set(store.config.profile),ClaimScope.Owner("a"),300).map(_.sessionId),Some(id)); heads+=id -> head.metadata.tags }
    (0 until 8).foreach { _ => val head=next(); val receipt=store.archive.ingest("a",head); store.plant(receipt.jobId)(_.copy(state=JobState.Failed,attempts=5,error=Some("model-http"))); heads+=receipt.sessionId -> head.metadata.tags }
    // A head newer than its publication: its row has the head's metadata and the publication's generated tags.
    val republished=List.fill(6) { val first=next(); val pieces=generated(); val id=store.archive.ingest("a",first).sessionId; publish(store,"a",id,pieces); (id,first,pieces) }
    republished.foreach { (id,first,pieces) =>
      val head=next().copy(source=first.source,expectedRevision=1)
      assertEquals(store.archive.ingest("a",head).sessionId,id); heads+=id -> (head.metadata.tags++pieces.flatten)
    }
    // Queued: no claim follows these.
    (0 until 16).foreach { _ => val head=next(); heads+=store.archive.ingest("a",head).sessionId -> head.metadata.tags }
    // The other owner's heads, published or not, have no job under the owner's target once that is another profile.
    (0 until 10).foreach { _ => val head=next(); val pieces=generated(); val id=store.archive.ingest("b",head).sessionId; publish(store,"b",id,pieces); heads+=id -> (head.metadata.tags++pieces.flatten) }
    (0 until 8).foreach { _ => val head=next(); heads+=store.archive.ingest("b",head).sessionId -> head.metadata.tags }
    store.share("b","a"); store.retarget("b","unresolvable")
    heads.result()
  }
  private def browse(store: PostgresStore,expression: String,sort: ArchiveSort,direction: SortDirection,cursor: Option[String],limit: Int): ArchiveResult =
    store.archiveIndex.browse("a",ArchiveQuery(expression,sort,direction,cursor,limit,false),ArchiveExpression.parse(expression),Nil)
  private def keyed(sort: ArchiveSort,row: ArchiveRow): String = ArchiveRows.key(sort,row) match {
    case None => "no key"
    case Some(ArchiveRows.Key.Number(number)) => s"the key $number"
    case Some(ArchiveRows.Key.Text(key)) => s"the key ${show(key)}"
  }

  test("specified: every column-ordered page of the archive is in ArchiveRows.ordering, and a page continues where ArchiveRows.after says") { database { store =>
    val heads=archiveCorpus(store)
    val differing=new Differences
    var pages=0; var ties=0; var absent=0; var units=0
    ArchiveSort.all.foreach { sort => SortDirection.all.foreach { direction =>
      def place=s"$sort $direction"
      val whole=browse(store,"",sort,direction,None,100)
      if(whole.rows.map(_.head.id).toSet!=heads.keySet || whole.total!=heads.size || whole.nextCursor.nonEmpty) differing.add(s"$place: ${whole.rows.size} rows of ${whole.total} for ${heads.size} heads")
      val ordered=whole.rows.sorted(using ArchiveRows.ordering(sort,direction))
      whole.rows.zip(ordered).zipWithIndex.find { case ((stored,wanted),_) => stored.head.id!=wanted.head.id }.foreach { case ((stored,wanted),index) =>
        differing.add(s"$place, place $index: PostgreSQL the row of ${keyed(sort,stored)}, ${stored.head.id}; the definition the row of ${keyed(sort,wanted)}, ${wanted.head.id}")
      }
      val keys=whole.rows.map(ArchiveRows.key(sort,_).map(_.text))
      ties+=keys.flatten.size-keys.flatten.distinct.size; absent+=keys.count(_.isEmpty)
      if(keys.flatten.sorted!=keys.flatten.sorted(using TextOrder.codePoints)) units+=1
      // Pages of seven: each is the rows after the last row of the page before, and has a cursor exactly when rows follow.
      var cursor=Option.empty[String]; var last=Option.empty[ArchiveRow]; var more=true
      while(more) {
        val remaining=last.fold(whole.rows)(row => whole.rows.filter(ArchiveRows.after(sort,direction,ArchiveRows.key(sort,row).map(_.text),row.head.id)))
        pages+=1
        Try(browse(store,"",sort,direction,cursor,7)) match {
          case Failure(error) => differing.add(s"$place, after ${last.map(_.head.id)}: PostgreSQL failed with $error"); more=false
          case Success(page) =>
            val agree=page.rows==remaining.take(7) && page.nextCursor.nonEmpty==(remaining.size>7)
            if(!agree) differing.add(s"$place, after ${last.fold("no row")(row => s"the row of ${keyed(sort,row)}, ${row.head.id}")}: PostgreSQL ${page.rows.map(_.head.id)}${if(page.nextCursor.nonEmpty) " and more" else ""}, definition ${remaining.take(7).map(_.head.id)} of ${remaining.size}")
            cursor=page.nextCursor; last=page.rows.lastOption; more=agree && cursor.nonEmpty
        }
      }
    }}
    val measured=s"${heads.size} heads under ${ArchiveSort.all.size} columns in ${SortDirection.all.size} directions: $pages pages of seven; $ties rows with the key of a row before them, $absent rows without a key, $units orders of text keys that the order of UTF-16 units decides otherwise"
    assertEquals(differing.result,none,measured)
    assert(heads.size>70 && pages>200 && ties>800 && absent>150 && units>=10,measured)
  }}

  test("specified: a row's tags are the first ArchiveRows.shownTags of ArchiveRows.tags of its head's and its publication's tags") { database { store =>
    val heads=archiveCorpus(store)
    val rows=browse(store,"",ArchiveSort.Tags,SortDirection.Asc,None,100).rows
    val differing=new Differences
    rows.foreach { row =>
      val stored=heads(row.head.id)
      if(row.tags!=ArchiveRows.shown(ArchiveRows.tags(stored))) differing.add(s"of the stored ${stored.map(show)}: PostgreSQL ${row.tags.map(show)}, definition ${ArchiveRows.shown(ArchiveRows.tags(stored)).map(show)}")
      // Of themselves, in whatever order they are given.
      if(row.tags!=ArchiveRows.tags(row.tags.reverse)) differing.add(s"PostgreSQL ${row.tags.map(show)}, definition of these ${ArchiveRows.tags(row.tags.reverse).map(show)}")
    }
    val all=heads.values.toList
    val repeated=all.count(tags => tags.distinct.size<tags.size)
    val folds=all.count(tags => tags.distinct.map(TextFold.fold).distinct.size<tags.distinct.size)
    val unordered=all.count(tags => tags.distinct!=ArchiveRows.tags(tags))
    val units=all.count(tags => ArchiveRows.tags(tags)!=tags.distinct.sortBy(tag => (TextFold.fold(tag),tag)))
    val measured=s"${rows.size} rows with ${rows.map(_.tags.size).sum} tags of ${all.map(_.size).sum} stored: $repeated rows with a tag stored twice, $folds with tags of one fold, $unordered stored in another order, $units that the order of UTF-16 units orders otherwise"
    assertEquals(differing.result,none,measured)
    assertEquals(rows.map(_.head.id).toSet,heads.keySet,measured)
    assert(repeated>15 && folds>35 && unordered>45 && units>3,measured)
  }}

  test("specified: a field expression selects the rows for which ArchiveRows.holds") { database { store =>
    val heads=archiveCorpus(store)
    val g=new Generator(20261208L)
    val rows=browse(store,"",ArchiveSort.Title,SortDirection.Asc,None,100).rows
    def quoted(value: String): String = Json.fromString(value).noSpaces
    // A value of the corpus as it is stored, in capitals, in small letters or folded, and now and then another text.
    def value(): String = {
      val stored=g.pick(archiveValues)
      g.random.nextInt(6) match {
        case 0 => stored.toUpperCase(Locale.ROOT)
        case 1 => stored.toLowerCase(Locale.ROOT)
        case 2 => TextFold.fold(stored)
        case 3 => text(points(stored).map(Character.toUpperCase)*)
        case 4 => stored+"x"
        case _ => stored
      }
    }
    def instant(): String = if(g.chance(5)) g.pick(Vector("2026-03-01","2026-03-02","2026-02-28")) else quoted(g.pick(archiveInstants))
    val fields=Vector[() => String](() => "tag:"+quoted(value()),() => "tags:"+quoted(value()),() => "project:"+quoted(value()),() => "branch:"+quoted(value()),() => "producer:"+quoted(value()),() => "model:"+quoted(value()),
      () => "format:"+g.pick(Vector("pi","Pi","CLAUDE","codex","Historian")),() => "user:"+g.pick(Vector("a","b","A","c")),() => "agent:"+g.pick(Vector("main","subagent","MAIN")),
      () => "status:"+g.pick(Vector("queued","running","failed","complete","unscheduled","Queued")),() => "after:"+instant(),() => "before:"+instant(),() => "yolo-profile:"+g.pick(Vector("Foo","foo","FOO","a.b_c-1","..","x")))
    def expression(depth: Int): String = if(depth==0 || g.chance(3)) g.pick(fields)() else g.random.nextInt(4) match {
      case 0 => s"(${expression(depth-1)} AND ${expression(depth-1)})"
      case 1 => s"(${expression(depth-1)} OR ${expression(depth-1)})"
      case 2 => s"NOT ${expression(depth-1)}"
      case _ => s"(${expression(depth-1)} ${expression(depth-1)})"
    }
    // Every field alone, each several times, and expressions of them.
    val expressions=(fields.toList.flatMap(field => List.fill(12)(field()))++List.fill(260)(expression(3))).distinct
    val differing=new Differences
    var selected=0; var some=0
    expressions.foreach { asked =>
      val parsed=ArchiveExpression.parse(asked).expression
      val wanted=rows.filter(row => parsed.evaluate(_ => false,ArchiveRows.holds(_,row)))
      selected+=wanted.size; if(wanted.nonEmpty && wanted.size<rows.size) some+=1
      Try(browse(store,asked,ArchiveSort.Title,SortDirection.Asc,None,100)) match {
        case Failure(error) => differing.add(s"$asked: PostgreSQL failed with $error")
        case Success(page) => if(page.rows!=wanted || page.total!=wanted.size) {
          val (found,defined)=(page.rows.map(_.head.id),wanted.map(_.head.id))
          differing.add(s"$asked: PostgreSQL ${found.size} rows of ${page.total}, definition ${defined.size}; only PostgreSQL ${found.diff(defined).take(3)}, only the definition ${defined.diff(found).take(3)}${if(found.sorted==defined.sorted) "; in another order" else ""}")
        }
      }
    }
    val states=rows.map(_.headJob.map(_.state.toString)).distinct.size
    val measured=s"${rows.size} rows (jobs of $states kinds, ${rows.count(_.lastTimestamp.isEmpty)} without a timestamp, ${rows.count(_.head.ownerId=="b")} of another owner); ${expressions.size} expressions, $some of which select some rows and not all, $selected selections"
    assertEquals(differing.result,none,measured)
    assertEquals(rows.map(_.head.id).toSet,heads.keySet,measured)
    assert(states==5 && expressions.size>300 && some>170,measured)
  }}

  test("specified: the values PostgresExpressionHintStore reads are in the order of their folds and then of themselves, both by TextOrder.codePoints, for generated tags") {
    val g=new Generator(20261226L)
    // Tags of the archive's values of mixed case (so many are of one fold) and generated ones; a head's own, and those of its publication.
    def value(): String = if(g.chance(3)) g.pick(archiveValues) else g.text(orderAlphabet,1,4)
    val heads=List.tabulate(12)(index => HintTestData.head(index+1,"a",s"hinted-$index",List("project"),List.fill(g.between(5,40))(value()),List.fill(g.between(0,20))(value()).distinct))
    // Another owner's head, which the reader may not read, holds tags of its own.
    val foreign=HintTestData.head(100,"b","hinted-private",List("project"),List("private only"),List("private generated"))
    PostgresAdapter.hintsDatabase(HintTestData.seed.copy(heads=heads:+foreign,jobs=Nil,reports=Nil,disabled=Set.empty,shared=Set.empty)) { (_,db) =>
      val store=new PostgresExpressionHintStore(db,new PostgresArchive(db,Fixtures.config()),java.time.Clock.fixed(HintTestData.now,java.time.ZoneOffset.UTC))
      val stored=heads.flatMap(head => head.current.metadata.tags++head.publishedTags).distinct
      // ExpressionHintStore.read: the candidates by their folds and then by themselves.
      def defined(prefix: String): List[String] = stored.filter(tag => TextFold.fold(tag).startsWith(TextFold.fold(prefix))).sortBy(tag => (TextFold.fold(tag),tag))(using Ordering.Tuple2(using TextOrder.codePoints,TextOrder.codePoints))
      val prefixes=""::List.fill(60)(g.slice(g.pick(stored.toVector),2)).distinct
      val differing=new Differences
      var listed=0
      for(prefix <- prefixes; limit <- List(1000,5)) {
        val wanted=defined(prefix).take(limit); listed+=wanted.size
        Try(store.read("a",HintTestData.archive,Some(HintField.Tag),prefix,limit)) match {
          case Failure(error) => differing.add(s"prefix ${show(prefix)}, limit $limit: PostgreSQL failed with $error")
          case Success(found) => if(found.values!=wanted) {
            val place=found.values.zip(wanted).indexWhere(_!=_) match { case -1 => math.min(found.values.size,wanted.size); case at => at }
            differing.add(s"prefix ${show(prefix)}, limit $limit: ${found.values.size} values and ${wanted.size}; at place $place PostgreSQL ${found.values.lift(place).fold("nothing")(show)}, definition ${wanted.lift(place).fold("nothing")(show)}")
          }
        }
      }
      val all=defined("")
      val folds=all.groupBy(TextFold.fold).values.count(_.size>1)
      val units=all!=stored.sortBy(tag => (TextFold.fold(tag),tag))
      val measured=s"${all.size} tags of ${heads.size} heads, $folds folds that several tags share; ${prefixes.size} prefixes under two limits, $listed values listed; the order of UTF-16 units ${if(units) "orders them otherwise" else "orders them alike"}"
      assertEquals(differing.result,none,measured)
      assert(all.size>200 && folds>8 && units && listed>400 && !all.exists(_.startsWith("private")),measured)
    }
  }

  test("specified: PostgresActivity pages collectors by their ids, and jobs by the fold of a text sort key, in TextOrder.codePoints") {
    val g=new Generator(20261236L)
    val ids=Iterator.continually(g.text(orderAlphabet,1,4)).distinct.take(150).toList
    // A job's reason is its sort key under the fold; one job in eight has none, and many share a fold.
    val reasons=List.fill(70)(Option.when(!g.chance(8))(if(g.chance(3)) g.pick(archiveValues) else g.text(foldAlphabet,1,4)))
    val heads=reasons.indices.toList.map(index => ActivityTestData.head(index+1,"a",1,s"job/$index",false))
    val jobs=reasons.zipWithIndex.map { (reason,index) => val planted=ActivityTestData.job(index+1001,index+1,1,ActivityTestData.target,JobState.Failed,None); planted.copy(info=planted.info.copy(error=reason)) }
    PostgresAdapter.activity(ActivityTestData.Seed(heads,jobs,ids.map(ActivityTestData.report("a",_,0)),Set.empty,ActivityTestData.now)) { index =>
      val differing=new Differences
      var pages=0
      /** Every page of a read from its first, by its cursors. */
      def paged[A](page: Option[String] => (List[A],Option[String])): List[A] = {
        val out=List.newBuilder[A]; var cursor=Option.empty[String]; var more=true
        while(more) { val (rows,next)=page(cursor); out++=rows; cursor=next; pages+=1; more=next.nonEmpty && pages<2000 }
        out.result()
      }
      // A head's namespace is its collector where no report names one: these ids are collectors too.
      val collectors=ids++heads.map(_.namespace)
      for(direction <- SortDirection.all; limit <- List(100,7)) {
        val order=if(direction==SortDirection.Asc) TextOrder.codePoints else TextOrder.codePoints.reverse
        def place=s"$direction, pages of $limit"
        Try(paged(cursor => { val page=index.summary(ActivityTestData.user,ActivityQuery("",ActivityCollectorSort.CollectorId,direction,cursor,limit)); (page.collectors.map(_.collectorId),page.nextCursor) })) match {
          case Failure(error) => differing.add(s"collectors $place: PostgreSQL failed with $error")
          case Success(found) => val wanted=collectors.sorted(using order); if(found!=wanted) differing.add(s"collectors $place: ${found.size} ids and ${wanted.size}; at place ${found.zip(wanted).indexWhere(_!=_)} PostgreSQL ${found.zip(wanted).find(_!=_).fold("the same")((stored,defined) => s"${show(stored)}, definition ${show(defined)}")}")
        }
        // The jobs by the folds of their reasons, a job without one last in both directions, jobs of one fold by their ids.
        val wanted=jobs.sortBy(job => (job.info.error.map(TextFold.fold),job.info.id.toString))(using Ordering.Tuple2(using TextOrder.absentLast(order),Ordering.String)).map(_.info.id)
        Try(paged(cursor => { val page=index.jobs("a",ActivityJobsQuery(None,ActivityJobScope.All,"",ActivityJobSort.Reason,direction,cursor,limit)); (page.jobs.map(_.job.id),page.nextCursor) })) match {
          case Failure(error) => differing.add(s"jobs $place: PostgreSQL failed with $error")
          case Success(found) => if(found!=wanted) differing.add(s"jobs $place: ${found.size} jobs and ${wanted.size}; from place ${found.zip(wanted).indexWhere(_!=_)} PostgreSQL and the definition differ")
        }
      }
      val keys=reasons.flatten.map(TextFold.fold)
      val units=collectors.sorted!=collectors.sorted(using TextOrder.codePoints) && keys.sorted!=keys.sorted(using TextOrder.codePoints)
      val measured=s"${collectors.size} collectors and ${jobs.size} jobs (${reasons.count(_.isEmpty)} without a reason, ${keys.size-keys.distinct.size} with the fold of a job before them) in both directions, $pages pages; the order of UTF-16 units ${if(units) "orders both otherwise" else "orders one of them alike"}"
      assertEquals(differing.result,none,measured)
      assert(collectors.size==220 && reasons.count(_.isEmpty)>3 && keys.size-keys.distinct.size>8 && units && pages>80,measured)
    }
  }
}
