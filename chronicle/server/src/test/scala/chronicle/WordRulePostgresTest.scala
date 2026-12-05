package chronicle

import chronicle.api.*
import io.circe.Json
import java.nio.file.{Files,Path}
import java.sql.{Connection,ResultSet,SQLException}
import java.util.UUID
import scala.concurrent.duration.*
import scala.util.Using

/** PostgreSQL's form of the word rule (word-search specification, sections 3 and 4): the functions of migration 036
  * give exactly [[WordRule.words]] and [[WordRule.parts]], a list is the vector of the words, a gap and the vector of
  * the parts, and the parser reads cut text alike on the stored and on the asked side. Written after
  * TextFoldPostgresTest. PostgreSQL only: the definition is pinned without a store by WordRuleTest. No case builds the
  * query of a typed operand; that is the statement's, in ArchiveWordSearchTest.
  *
  * The statements run on a connection of the fixture's superuser outside the service's pool: a scan of every scalar
  * value is longer than the service's statement deadline allows. */
final class WordRulePostgresTest extends munit.FunSuite {
  override val munitTimeout=15.minutes
  /** The suite's database, started by this release: the functions are those its start made. */
  private def database(run: Connection => Unit): Unit = PostgresAdapter.database(Fixtures.config())(store => connected(store.config)(run))
  /** A connection whose statements are read through a cursor. */
  private def connected(config: Config)(run: Connection => Unit): Unit = OwnedDatabase.connected(config) { c => c.setAutoCommit(false); run(c) }
  /** Every scalar value PostgreSQL holds: all but U+0000. */
  private val scalars="generate_series(1,1114111) cp WHERE cp NOT BETWEEN 55296 AND 57343"
  private val scalarValues=1112063
  private val fetchSize=10000
  private val gap=1024
  private val highestPosition=16383
  private def text(point: Int): String = new String(Character.toChars(point))
  private def show(text: String): String = text.codePoints().toArray.map(point => f"U+$point%04X").mkString(" ")
  private def scan(c: Connection,sql: String)(row: ResultSet => Unit): Int = Using.resource(c.prepareStatement(sql)) { statement =>
    statement.setFetchSize(fetchSize)
    Using.resource(statement.executeQuery()) { rows => var count=0; while(rows.next()) { row(rows); count+=1 }; count }
  }
  /** Where PostgreSQL and the definition differ: how often, and the first few places. */
  private final class Differences {
    private var count=0
    private val first=List.newBuilder[String]
    def add(place: => String): Unit = { if(count<20) first+=place; count+=1 }
    def result: (Int,List[String]) = (count,first.result())
  }
  private val none=(0,List.empty[String])
  /** A scalar value alone and in the ten contexts of letters, capitals, digits and sigmas of the specification's
    * prototype: the SQL expression over `x`, and the same text here. */
  private val contexts: List[(String,String => String)]=List(
    "x" -> (x => x),"'a'||x||'b'" -> (x => s"a${x}b"),"'A'||x||'B'" -> (x => s"A${x}B"),"'a'||x||'B'" -> (x => s"a${x}B"),"'A'||x||'b'" -> (x => s"A${x}b"),
    "x||'Ab'" -> (x => s"${x}Ab"),"'aB'||x" -> (x => s"aB$x"),"'1'||x||'A'" -> (x => s"1${x}A"),"'AB'||x" -> (x => s"AB$x"),"'AΣ'||x||'b'" -> (x => s"AΣ${x}b"),"x||'Σ'" -> (x => s"${x}Σ"))
  private def joined(words: List[String]): String = words.mkString(" ")

  /** R10, R11: every scalar value but U+0000, alone and in the ten contexts, through both functions. The number of inputs. */
  private def everyScalarValue(c: Connection): (Int,(Int,List[String])) = {
    val differing=new Differences
    val columns=contexts.map((sql,_) => s"btrim(ch_words_plain($sql),' '),btrim(ch_words_cased($sql),' ')").mkString(",")
    val rows=scan(c,s"SELECT cp,$columns FROM (SELECT cp,chr(cp) AS x FROM $scalars) s") { row =>
      val point=text(row.getInt(1))
      contexts.zipWithIndex.foreach { case ((_,context),index) =>
        val input=context(point)
        val (words,parts)=(joined(WordRule.words(input)),joined(WordRule.parts(input)))
        if(row.getString(2+2*index)!=words) differing.add(s"words of ${show(input)}: PostgreSQL ${show(row.getString(2+2*index))}, definition ${show(words)}")
        if(row.getString(3+2*index)!=parts) differing.add(s"parts of ${show(input)}: PostgreSQL ${show(row.getString(3+2*index))}, definition ${show(parts)}")
      }
    }
    (rows*contexts.size,differing.result)
  }
  private val generatedTexts=20000
  private val batch=2000
  /** Texts of up to 15 code points: two in three from the characters the rule and the fold decide on and from all scalar
    * values, one in three from digits, `e` and a few letters and separators, so that words of the shape that
    * PostgreSQL's parser reads as a number in exponent form occur (R13). */
  private def generated(): List[String] = {
    val random=new scala.util.Random(20261204L)
    val chosen=Array[Int](0x3a3,0x3a3,0x3c3,0x3c2,'A','a','Z','z','B','b','1','0','9',0x391,0x3b1,0x410,0x430,0x1c5,0x10400,0x10428,'\'','.',':','_','-','/',' ',' ','\n',0x2019,0x301,0x345,0xad,0x2b0,0x200d,
      0x1f600,0x4e2d,0x65e5,0x130,'I',0x131,0x307,0xdf,0x1e9e,0x212a,0x24b6,0x24d0,0x660,0x966,0xb2,0xbd,0x2167,0x93f,0x1d7ce,0x16a0,0xfb00,'e','E','t','o')
    val numeric="0123456789012345eeeEadxS ._".codePoints().toArray
    def scalar(): Int = { val point=1+random.nextInt(Character.MAX_CODE_POINT); if(point>=Character.MIN_SURROGATE && point<=Character.MAX_SURROGATE) 'x'.toInt else point }
    def mixed(): String = List.fill(random.nextInt(16))(text(if(random.nextInt(4)==0) scalar() else chosen(random.nextInt(chosen.length)))).mkString
    def exponent(): String = List.fill(random.nextInt(16))(text(numeric(random.nextInt(numeric.length)))).mkString
    List.fill(generatedTexts)(if(random.nextInt(3)==0) exponent() else mixed())
  }
  /** A word that begins with digits, `e`, digits and then goes on. */
  private val exponentShape="[0-9]+e[0-9]+[a-z][a-z0-9]*".r
  private def array(texts: List[String]): String = Json.fromValues(texts.map(Json.fromString)).noSpaces
  /** R10 on generated texts. */
  private def generatedCuts(c: Connection,texts: List[String]): (Int,List[String]) = {
    val differing=new Differences
    val observed=texts.grouped(batch).flatMap(group => Sql.rows(c,"SELECT btrim(ch_words_plain(value),' '),btrim(ch_words_cased(value),' ') FROM jsonb_array_elements_text(?::jsonb) WITH ORDINALITY t(value,place) ORDER BY place",
      array(group))(r => (r.getString(1),r.getString(2)))).toList
    assertEquals(observed.size,texts.size)
    texts.zip(observed).foreach { case (input,(words,parts)) =>
      if(words!=joined(WordRule.words(input))) differing.add(s"words of ${show(input)}: PostgreSQL ${show(words)}, definition ${show(joined(WordRule.words(input)))}")
      if(parts!=joined(WordRule.parts(input))) differing.add(s"parts of ${show(input)}: PostgreSQL ${show(parts)}, definition ${show(joined(WordRule.parts(input)))}")
    }
    differing.result
  }
  /** The cut of each text by the definition, bound beside it: `t` the text, `w` its words and `p` its parts, each joined by spaces. */
  private def cuts(texts: List[String]): String = Json.fromValues(texts.map(input =>
    Json.obj("t"->Json.fromString(input),"w"->Json.fromString(joined(WordRule.words(input))),"p"->Json.fromString(joined(WordRule.parts(input)))))).noSpaces
  /** R12: `ch_word_list(t)` has the positions of the vector of the words, and position p of the vector of the parts at
    * h + 1,024 + p, h the highest position of the vector of the words (0 when it has none). No count of words enters. */
  private def lists(c: Connection,texts: List[String]): (Int,List[String]) = {
    val differing=new Differences
    var compared=0
    texts.grouped(batch).foreach { group =>
      val rows=Sql.rows(c,s"""SELECT cut.t,ARRAY(SELECT u.lexeme||':'||position FROM unnest(cut.list) u,unnest(u.positions) position ORDER BY u.lexeme COLLATE "C",position)::text,
          ARRAY(SELECT run.lexeme||':'||run.position FROM (
            SELECT u.lexeme,position::integer AS position FROM unnest(cut.words) u,unnest(u.positions) position
            UNION ALL SELECT u.lexeme,top.highest+$gap+position FROM unnest(cut.parts) u,unnest(u.positions) position) run ORDER BY run.lexeme COLLATE "C",run.position)::text
        FROM (SELECT place,value->>'t' AS t,ch_word_list(value->>'t') AS list,to_tsvector('english',value->>'w') AS words,to_tsvector('english',value->>'p') AS parts
          FROM jsonb_array_elements(?::jsonb) WITH ORDINALITY entry(value,place)) cut
        CROSS JOIN LATERAL (SELECT coalesce(max(position),0)::integer AS highest FROM unnest(cut.words) u,unnest(u.positions) position) top ORDER BY cut.place""",cuts(group))(r => (r.getString(1),r.getString(2),r.getString(3)))
      compared+=rows.size
      rows.foreach((input,list,expected) => if(list!=expected) differing.add(s"${show(input)}: list $list, the words' vector, the gap and the parts' vector $expected"))
    }
    assertEquals(compared,texts.size)
    differing.result
  }
  /** R14, the statement of the specification. */
  private def probe(c: Connection): String =
    Sql.one(c,s"SELECT md5(string_agg(ch_word_list(chr(cp))::text || '|' || ch_word_list('a'||chr(cp)||'B')::text, ',' ORDER BY cp)) FROM $scalars")(_.getString(1)).get
  private def list(c: Connection,sql: String,args: Sql.Param*): String = Sql.one(c,s"SELECT ($sql)::text",args*)(_.getString(1)).get
  private def chunk(text: String,summary: String,tags: List[String]): String = Wire.encode(Chunk.codecJson,Chunk(UUID.randomUUID(),UUID.randomUUID(),text,summary,tags,Nil,0.0)).noSpaces

  test("specified: PostgreSQL cuts every scalar value as the definition does") { database { c =>
    val (inputs,differing)=everyScalarValue(c)
    assertEquals(differing,none)
    assertEquals(inputs,scalarValues*contexts.size)
    assertEquals(inputs,12232693)
  }}
  test("specified: PostgreSQL agrees with the definition on generated texts") { database { c =>
    val texts=generated()
    assertEquals(generatedCuts(c,texts),none)
    val words=texts.flatMap(WordRule.words)
    assert(words.exists(exponentShape.matches),"no generated word has the exponent shape")
    assert(texts.count(input => WordRule.words(input)!=WordRule.parts(input))>texts.size/10,"the generated texts are cut at changes of case")
  }}
  test("specified: a list is the vector of the words, a gap, the vector of the parts") { database { c =>
    val texts=generated()
    assertEquals(lists(c,texts),none)
    // Fixed values: the words at their positions, the parts behind the gap; an empty field has the empty list.
    assertEquals(list(c,"ch_word_list('chronicle.ArchiveIndex')"),"'archiv':1028 'archiveindex':2 'chronicl':1,1027 'index':1029")
    assertEquals(list(c,"ch_word_list('')"),"")
    assertEquals(list(c,"ch_word_list('-> !=')"),"")
  }}
  test("specified: the parser only splits, and a text matches itself") { database { c =>
    val texts=generated()
    val differing=new Differences
    var split=0; var matched=0
    texts.grouped(batch).foreach { group =>
      // Token type 12 is the parser's blank: what stands between tokens.
      val rows=Sql.rows(c,"""SELECT value->>'t',replace(value->>'w',' ',''),
          (SELECT coalesce(string_agg(token,'' ORDER BY place),'') FROM ts_parse('default',value->>'w') WITH ORDINALITY parsed(tokid,token,place) WHERE tokid<>12),
          (SELECT count(*) FROM ts_parse('default',value->>'w') WHERE tokid<>12),
          numnode(phraseto_tsquery('english',value->>'w'))>0,ch_word_list(value->>'t') @@ phraseto_tsquery('english',value->>'w'),
          numnode(phraseto_tsquery('english',value->>'p'))>0,ch_word_list(value->>'t') @@ phraseto_tsquery('english',value->>'p')
        FROM jsonb_array_elements(?::jsonb) WITH ORDINALITY entry(value,place) ORDER BY place""",cuts(group))(r =>
        (r.getString(1),r.getString(2),r.getString(3),r.getInt(4),r.getBoolean(5),r.getBoolean(6),r.getBoolean(7),r.getBoolean(8)))
      rows.foreach { (input,words,tokens,count,asksWords,matchesWords,asksParts,matchesParts) =>
        if(tokens!=words) differing.add(s"${show(input)}: the tokens joined ${show(tokens)}, the words joined ${show(words)}")
        if(count<WordRule.words(input).size) differing.add(s"${show(input)}: $count tokens of ${WordRule.words(input).size} words")
        if(count>WordRule.words(input).size) split+=1
        if(asksWords && !matchesWords) differing.add(s"${show(input)} does not match its own list by its words")
        if(asksParts && !matchesParts) differing.add(s"${show(input)} does not match its own list by its parts")
        if(asksWords) matched+=1
      }
    }
    assertEquals(differing.result,none)
    assert(split>0,"no generated word was split by the parser")
    assert(matched>texts.size/2,"the generated texts have lexemes")
    def tokens(word: String): List[String] = Sql.rows(c,"SELECT token FROM ts_parse('default',?) WITH ORDINALITY parsed(tokid,token,place) WHERE tokid<>12 ORDER BY place",word)(_.getString(1))
    val fixed=List("5e907de146" -> List("5e907","de146"),"1e4a5b6c" -> List("1e4","a5b6c"),"e907de146" -> List("e907de146"),"1e5" -> List("1e5"),"a1e5b" -> List("a1e5b"),
      "123abc" -> List("123abc"),"0x1f" -> List("0x1f"),"7e" -> List("7e"))
    assertEquals(fixed.map((word,_) => word -> tokens(word)),fixed)
  }}
  test("specified: no phrase runs from one run of a list into the next, and the tags are one field") { database { c =>
    def matches(value: String,phrase: String): Boolean = Sql.one(c,"SELECT ch_passage_words(?::jsonb) @@ phraseto_tsquery('english',?)",value,phrase)(_.getBoolean(1)).get
    val passage=chunk("alpha Beta","gamma delta",List("epsilon","zeta"))
    val phrases=List("alpha beta","gamma delta","epsilon zeta","beta alpha","beta gamma","delta gamma","delta epsilon","zeta epsilon","zeta alpha")
    assertEquals(phrases.map(phrase => phrase -> matches(passage,phrase)),phrases.zip(List(true,true,true,false,false,false,false,false,false)))
    // The six runs in their order: the words and the parts of the text, of the summary and of the tags, 1,024 empty positions between two.
    assertEquals(list(c,"ch_passage_words(?::jsonb)",passage),
      "'alpha':1,1027 'beta':2,1028 'delta':2054,3080 'epsilon':4105,5131 'gamma':2053,3079 'zeta':4106,5132")
    assertEquals(list(c,"ch_word_list('alpha Beta')"),"'alpha':1,1027 'beta':2,1028")
  }}
  test("specified: a passage at its bounds keeps every position") { database { c =>
    // The most positions a piece can have: one-letter words cut at every change of case in each field.
    val bound=chunk("aB"*(ProblemPassages.maximumFragmentBytes/2),"cD"*(ProblemPassages.summaryScalars/2),List.fill(ProblemPassages.maximumTags)("eF"*(ProblemPassages.tagScalars/2)))
    val highest=Sql.one(c,"SELECT max(position) FROM unnest(ch_passage_words(?::jsonb)) u,unnest(u.positions) position",bound)(_.getInt(1)).get
    assert(highest<highestPosition,highest)
    assertEquals(highest,7191)
  }}
  test("specified: the probe of this database is the script's") { database { c =>
    // The constant that the operator's script compares its own probe with, before it makes any object.
    val script=Files.readString(Path.of("scripts","build-036-search-words.sql"))
    val constants="""(?m)^\\set probe_expected ([0-9a-f]{32})$""".r.findAllMatchIn(script).map(_.group(1)).toList
    assertEquals(constants.size,1)
    assertEquals(probe(c),constants.head)
  }}
  test("specified: a database of the production locale gives the same lists") {
    PostgresAdapter.required()
    val original=Fixtures.config()
    val name="word_rule_"+UUID.randomUUID().toString.replace("-","")
    val config=original.copy(jdbcUrl=original.jdbcUrl.take(original.jdbcUrl.lastIndexOf('/')+1)+name)
    def admin(on: Config,statements: String*): Unit = OwnedDatabase.connected(on)(c => statements.foreach(sql => Using.resource(c.createStatement())(_.execute(sql))))
    var here=""
    database(c => here=probe(c))
    admin(original,s"CREATE DATABASE $name TEMPLATE template0 LOCALE_PROVIDER libc LOCALE 'C.UTF-8'")
    try {
      admin(config,"CREATE EXTENSION vector","CREATE EXTENSION pg_trgm")
      OwnedDatabase.service(config)(_.initialize())
      connected(config) { c =>
        assertEquals(Sql.one(c,"SELECT datlocprovider::text||' '||datcollate||' '||datctype FROM pg_database WHERE datname=current_database()")(_.getString(1)),Some("c C.UTF-8 C.UTF-8"))
        val texts=generated()
        assertEquals(everyScalarValue(c),(scalarValues*contexts.size,none))
        assertEquals(generatedCuts(c,texts),none)
        assertEquals(lists(c,texts),none)
        assertEquals(probe(c),here)
      }
    } finally admin(original,s"DROP DATABASE $name WITH (FORCE)")
  }
  test("specified: the values of a head's metadata are the projection's") { database { c =>
    val random=new scala.util.Random(20261205L)
    def optional(value: String): Option[String] = Option.when(random.nextInt(3)>0)(value)
    val heads=for(format <- SourceFormat.all; n <- 0 until 12) yield {
      val metadata=Metadata(s"Title$n fix gateway_deploy.py",optional(s"project$n/ArchiveIndex"),optional(s"/work/dir$n"),optional(s"git@remote$n:team/repo.git"),optional(s"agent/branch$n"),optional(s"e907de14$n"),
        s"producer$n",optional(s"model-$n"),optional("2026-01-01T00:00:00Z"),optional("2026-01-02T00:00:00Z"),List.tabulate(random.nextInt(4))(tag => s"tag$n-$tag flaky"))
      (metadata,SourceIdentity(s"namespace$n",s"root$n",format,s"producer-session-$n",optional(s"subagent$n")))
    }
    val all=Metadata("Title",Some("project"),Some("workdir"),Some("remote"),Some("branch"),Some("commit"),"producer",Some("model"),Some("started"),Some("ended"),List("first tag","second"))
    val differing=new Differences
    ((all,SourceIdentity("namespace","root",SourceFormat.Pi,"session",Some("subagent")))::heads).foreach { (metadata,source) =>
      val values=ArchiveProjection.metadataValues(metadata,source)
      val (lists,expected,count)=Sql.one(c,"""SELECT ch_metadata_words(?::jsonb,?::jsonb)::text,ARRAY(SELECT ch_word_list(value) FROM jsonb_array_elements_text(?::jsonb) WITH ORDINALITY field(value,place) ORDER BY place)::text,
        cardinality(ch_metadata_words(?::jsonb,?::jsonb))""",Wire.encode(Metadata.codecJson,metadata).noSpaces,Wire.encode(SourceIdentity.codecJson,source).noSpaces,array(values),
        Wire.encode(Metadata.codecJson,metadata).noSpaces,Wire.encode(SourceIdentity.codecJson,source).noSpaces)(r => (r.getString(1),r.getString(2),r.getInt(3))).get
      if(lists!=expected || count!=values.size) differing.add(s"$values: $lists, the lists of the projection's values $expected")
    }
    assertEquals(differing.result,none)
    // The order of the projection, every value present: title, producer, format, producer session, project, workdir, remote, branch, commit, model, tags.
    assertEquals(list(c,"ch_metadata_words(?::jsonb,?::jsonb)",Wire.encode(Metadata.codecJson,all).noSpaces,Wire.encode(SourceIdentity.codecJson,SourceIdentity("namespace","root",SourceFormat.Pi,"session",Some("subagent"))).noSpaces),
      """{"'titl':1,1026","'produc':1,1026","'pi':1,1026","'session':1,1026","'project':1,1026","'workdir':1,1026","'remot':1,1026","'branch':1,1026","'commit':1,1026","'model':1,1026","'first':1,1027 'tag':2,1028","'second':1,1026"}""")
  }}
  test("specified: the stored JSON that gives a list, and the one that fails") { database { c =>
    def passage(value: String): Option[String] = Sql.one(c,"SELECT ch_passage_words(?::jsonb)::text",value)(r => Option(r.getString(1))).get
    def metadata(value: String,source: String): String = list(c,"ch_metadata_words(?::jsonb,?::jsonb)",value,source)
    /** The failure of a statement, which ends the connection's transaction: rolled back for the statements that follow. */
    def raised(sql: String,args: Sql.Param*): (String,String) = { val failure=intercept[SQLException](Sql.one(c,sql,args*)(_.getString(1))); c.rollback(); (failure.getSQLState,failure.getMessage.linesIterator.next()) }
    val inside=List(
      """{"text":"alpha Beta","summary":"gamma","tags":["delta"]}""" -> Some("'alpha':1,1027 'beta':2,1028 'delta':4103,5128 'gamma':2053,3078"),
      """{"text":"alpha","summary":"gamma","tags":[]}""" -> Some("'alpha':1,1026 'gamma':2051,3076"),
      """{"text":"alpha","summary":"","tags":["delta"]}""" -> Some("'alpha':1,1026 'delta':3075,4100"),
      """{"text":"","summary":"gamma","tags":[]}""" -> Some("'gamma':1025,2050"),
      """{"text":"","summary":"","tags":[]}""" -> Some(""),
      // A missing `tags` gives a list.
      """{"text":"alpha","summary":"gamma"}""" -> Some("'alpha':1,1026 'gamma':2051,3076"),
      // What the server stores (Wire.encode of the model's Chunk).
      chunk("alpha","gamma",List("delta","epsilon")) -> Some("'alpha':1,1026 'delta':4101,5127 'epsilon':4102,5128 'gamma':2051,3076"))
    assertEquals(inside.map((value,_) => value -> passage(value)),inside)
    // A text or a summary that is missing or JSON null gives SQL NULL, which the column `words NOT NULL` refuses.
    val outside=List("{}","""{"summary":"gamma","tags":[]}""","""{"text":"alpha","tags":[]}""","""{"text":null,"summary":"gamma","tags":[]}""","""{"text":"alpha","summary":null,"tags":[]}""")
    assertEquals(outside.map(value => value -> passage(value)),outside.map(_ -> None))
    val scalar=("22023","ERROR: cannot extract elements from a scalar")
    val objectTags=("22023","ERROR: cannot extract elements from an object")
    val raising=List("""{"text":"alpha","summary":"gamma","tags":"delta"}""" -> scalar,"""{"text":"alpha","summary":"gamma","tags":7}""" -> scalar,"""{"text":"alpha","summary":"gamma","tags":null}""" -> scalar,
      """{"text":"alpha","summary":"gamma","tags":{"a":1}}""" -> objectTags)
    assertEquals(raising.map((value,_) => value -> raised("SELECT ch_passage_words(?::jsonb)::text",value)),raising)
    val source="""{"format":"Pi","producerSessionId":"p1"}"""
    val heads=List(
      ("""{"title":"Fix it","producer":"pi","tags":["a b"]}""",source) -> """{"'fix':1,1026","'pi':1,1026","'pi':1,1026","'p1':1,1026","'b':2,1028"}""",
      ("""{"title":"Fix it","producer":"pi","tags":[]}""",source) -> """{"'fix':1,1026","'pi':1,1026","'pi':1,1026","'p1':1,1026"}""",
      // A missing `tags`, and a value that is missing or null, are left out.
      ("""{"title":"Fix it","producer":"pi"}""",source) -> """{"'fix':1,1026","'pi':1,1026","'pi':1,1026","'p1':1,1026"}""",
      ("""{"title":"Fix it","producer":null,"project":null,"tags":[]}""","""{"format":"Pi"}""") -> """{"'fix':1,1026","'pi':1,1026"}""",
      ("[]",source) -> """{"'pi':1,1026","'p1':1,1026"}""",
      ("{}","{}") -> "{}")
    assertEquals(heads.map((head,_) => head -> metadata(head._1,head._2)),heads)
    val raisingHeads=List("""{"title":"t","tags":"x"}""" -> scalar,"""{"title":"t","tags":{"a":1}}""" -> objectTags)
    assertEquals(raisingHeads.map((value,_) => value -> raised("SELECT ch_metadata_words(?::jsonb,'{}'::jsonb)::text",value)),raisingHeads)
  }}

  /** The pieces a query of R63's kind is made of: words of small ASCII letters and digits (a stop word, a word that
    * begins with `or`), `or` in several cases, dashes, quotes and spaces. */
  private val queryPieces=Vector("alpha","beta","gamma9","k8s","or","OR","Or","the","a","-","--","\"","\""," "," "," ","  ","x1","orb","for","-alpha","-\"","or "," or ")
  private val generatedQueries=20000
  private val mostPieces=9
  /** A dash directly after a letter or a digit: a hyphen inside a term, where the rewrite cuts on purpose (R63). */
  private val hyphen="[A-Za-z0-9]-".r
  /** Texts of one to nine pieces, of which those with a hyphen inside a term are left out. */
  private def queries(): List[String] = {
    val random=new scala.util.Random(20261205L)
    List.fill(generatedQueries)(List.fill(1+random.nextInt(mostPieces))(queryPieces(random.nextInt(queryPieces.size))).mkString).filter(hyphen.findFirstIn(_).isEmpty)
  }
  /** What PostgreSQL makes of each text as it is typed and as [[WordRule.websearch]] rewrites it. */
  private def asked(c: Connection,texts: List[String]): List[(String,String,String)] = texts.grouped(batch).flatMap { group =>
    val bound=Json.fromValues(group.map(input => Json.obj("t"->Json.fromString(input),"r"->Json.fromString(WordRule.websearch(input))))).noSpaces
    Sql.rows(c,"SELECT value->>'t',websearch_to_tsquery('english',value->>'t')::text,websearch_to_tsquery('english',value->>'r')::text FROM jsonb_array_elements(?::jsonb) WITH ORDINALITY entry(value,place) ORDER BY place",bound)(r =>
      (r.getString(1),r.getString(2),r.getString(3)))
  }.toList
  test("specified: the rewritten query keeps the query's operators") { database { c =>
    val texts=queries()
    val differing=new Differences
    val rows=asked(c,texts)
    assertEquals(rows.map(_._1),texts)
    rows.foreach((input,typed,rewritten) => if(typed!=rewritten) differing.add(s"$input: typed $typed, rewritten (${WordRule.websearch(input)}) $rewritten"))
    assertEquals(differing.result,none)
    val queried=rows.map(_._2)
    assert(queried.count(_.contains("|"))>texts.size/100 && queried.count(_.contains("!"))>texts.size/100 && queried.count(_.contains("<->"))>texts.size/100 && queried.count(_.isEmpty)>0,
      s"${queried.count(_.contains("|"))} with OR, ${queried.count(_.contains("!"))} with NOT, ${queried.count(_.contains("<->"))} with a phrase, ${queried.count(_.isEmpty)} without a lexeme of ${texts.size}")
    assert(texts.size>generatedQueries/2,texts.size)
    // Precedence, as fixed values, typed and rewritten alike: AND binds tighter than `or`; a leading dash negates the
    // next term or phrase, also across a space; there is no grouping; `or` inside quotes is a stop word of the phrase.
    val fixed=List("a1 b1 or c1 d1" -> "'a1' & 'b1' | 'c1' & 'd1'","a1 b1 OR c1 d1" -> "'a1' & 'b1' | 'c1' & 'd1'","-a1 b1" -> "!'a1' & 'b1'","a1 - b1" -> "'a1' & !'b1'",
      "a1 -\"b1 c1\"" -> "'a1' & !( 'b1' <-> 'c1' )","a1 (b1 or c1)" -> "'a1' & 'b1' | 'c1'","\"a1 or b1\"" -> "'a1' <2> 'b1'","a1 or -b1" -> "'a1' | !'b1'")
    assertEquals(asked(c,fixed.map(_._1)),fixed.map((input,query) => (input,query,query)))
    // A hyphen inside a term is a separator, as on the stored side: there the rewrite changes the query on purpose.
    assertEquals(WordRule.websearch("a-x1"),"\"a x1\"")
    assertEquals(asked(c,List("a-x1")),List(("a-x1","'a-x1' <2> 'x1'","'x1'")))
  }}
}
