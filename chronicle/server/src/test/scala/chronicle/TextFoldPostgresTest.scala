package chronicle

import chronicle.api.*
import io.circe.Json
import java.sql.{Connection,ResultSet}
import scala.util.Using

/** PostgreSQL holds the case fold and the place of a literal under it: its expressions give exactly [[TextFold.fold]] and
  * [[TextFold.position]]. The expressions are the production ones, repeated here as they stand in the adapters (each is
  * named where it is used), and the last case reads the fragments an ingest stored. PostgreSQL only: the definitions are
  * pinned without a store by TextFoldTest. */
final class TextFoldPostgresTest extends munit.FunSuite {
  import TextFoldCorpus.*
  private def database(run: Connection => Unit): Unit = PostgresAdapter.database(Fixtures.config())(_.db.transaction(run))
  /** SessionMessageSearch.scala, ArchiveSearch.scala, ArchiveIndex.scala, Search.scala: the fold of a literal. */
  private val literalFold="lower(? COLLATE pg_unicode_fast)"
  /** SessionMessageSearch.scala, ArchiveSearch.scala: the fold of a stored message's text. */
  private val messageFold="lower((value->>'text') COLLATE pg_unicode_fast)"
  /** EpochWriter.scala: the fold whose fragments an epoch stores of a message. */
  private val storedMessageFold="lower(value->>'text' COLLATE pg_unicode_fast)"
  /** ArchiveProjection.scala: the statement whose rows are cut into the stored fragments of a revision's metadata values. */
  private val storedValuesFold="SELECT lower(value COLLATE pg_unicode_fast) FROM jsonb_array_elements_text(?::jsonb) field(value)"
  /** SessionMessageSearch.scala: Find's predicate. */
  private val findMatches=s"strpos($messageFold,$literalFold)>0"
  /** ArchiveSearch.scala: where a literal's evidence begins in the fold of a message, and how many characters it has. */
  private val evidencePlace=s"strpos($messageFold,needle)-1"
  private val evidenceWidth="char_length(needle)"
  /** Every scalar value PostgreSQL holds: all but U+0000. */
  private val scalars="generate_series(1,1114111) cp WHERE cp NOT BETWEEN 55296 AND 57343"
  private val fetchSize=10000
  private def message(text: String): String = Wire.encode(Message.codecJson,Message("m0",None,"user",text,None,2)).noSpaces
  private def array(texts: List[String]): String = Json.fromValues(texts.map(Json.fromString)).noSpaces
  /** The rows of a statement too large to hold at once, each handed to `row`; returns their number. */
  private def scan(c: Connection,sql: String)(row: ResultSet => Unit): Int = Using.resource(c.prepareStatement(sql)) { statement =>
    statement.setFetchSize(fetchSize)
    Using.resource(statement.executeQuery()) { rows => var count=0; while(rows.next()) { row(rows); count+=1 }; count }
  }
  private def show(text: String): String = text.codePoints().toArray.map(point => f"U+$point%04X").mkString(" ")
  /** Where PostgreSQL and the definition differ: how often, and the first few places. */
  private final class Differences {
    private var count=0
    private val first=List.newBuilder[String]
    def add(place: => String): Unit = { if(count<20) first+=place; count+=1 }
    def result: (Int,List[String]) = (count,first.result())
  }
  private val none=(0,List.empty[String])

  test("specified: PostgreSQL folds every text of the corpus to the value the definition gives it") { database { c =>
    val observed=folds.map { entry =>
      val literal=Sql.one(c,s"SELECT $literalFold",entry.text)(_.getString(1)).get
      val (stored,read)=Sql.one(c,s"SELECT $storedMessageFold,$messageFold FROM (SELECT ?::jsonb AS value) m",message(entry.text))(r => (r.getString(1),r.getString(2))).get
      entry.label -> (literal,stored,read)
    }
    assertEquals(observed,folds.map(entry => entry.label -> (entry.fold,entry.fold,entry.fold)))
    assertEquals(Sql.rows(c,storedValuesFold,array(folds.map(_.text)))(_.getString(1)),folds.map(_.fold))
  }}
  test("specified: PostgreSQL places every query of the corpus where the definition does, in characters") { database { c =>
    val observed=places.map { entry =>
      entry.label -> Sql.one(c,s"SELECT $findMatches,$evidencePlace,$evidenceWidth FROM (SELECT ?::jsonb AS value) m CROSS JOIN (SELECT $literalFold AS needle) operands",
        entry.query,message(entry.text),entry.query)(r => (r.getBoolean(1),r.getInt(2),r.getInt(3))).get
    }
    assertEquals(observed,places.map { entry => val folded=TextFold.fold(entry.query); entry.label -> (entry.position>0,entry.position-1,folded.codePointCount(0,folded.length)) })
  }}
  test("specified: PostgreSQL folds every scalar value as the definition does") { database { c =>
    val differing=new Differences
    var folded=0
    val count=scan(c,s"SELECT cp,$storedMessageFold,$messageFold FROM (SELECT cp,jsonb_build_object('text',chr(cp)) AS value FROM $scalars) m ORDER BY cp") { row =>
      val point=text(row.getInt(1)); val defined=TextFold.fold(point)
      if(row.getString(2)!=defined || row.getString(3)!=defined) differing.add(s"${show(point)}: PostgreSQL ${show(row.getString(2))} and ${show(row.getString(3))}, definition ${show(defined)}")
      if(defined!=point) folded+=1
    }
    assertEquals(differing.result,none)
    // U+0000 is the one scalar value PostgreSQL does not hold.
    assertEquals((count,folded),(scalarValues-1,foldedScalarValues))
  }}
  test("specified: PostgreSQL folds a capital sigma beside every scalar value as the definition does") { database { c =>
    val differing=new Differences
    val count=scan(c,s"SELECT cp,lower((x||'Σ') COLLATE pg_unicode_fast),lower(('Α'||x||'Σ') COLLATE pg_unicode_fast),lower(('ΑΣ'||x) COLLATE pg_unicode_fast),lower(('ΑΣ'||x||'Α') COLLATE pg_unicode_fast) FROM (SELECT cp,chr(cp) AS x FROM $scalars) s ORDER BY cp") { row =>
      val point=text(row.getInt(1))
      besideSigma(point).zipWithIndex.foreach { (beside,index) =>
        val defined=TextFold.fold(beside)
        if(row.getString(index+2)!=defined) differing.add(s"${show(beside)}: PostgreSQL ${show(row.getString(index+2))}, definition ${show(defined)}")
      }
    }
    assertEquals(differing.result,none)
    assertEquals(count,scalarValues-1)
  }}
  test("specified: PostgreSQL agrees with the definition on generated texts and queries") { database { c =>
    val random=new scala.util.Random(20261130L)
    // The characters the fold has a rule for and those that decide a sigma's form, each kind in and outside the BMP.
    val chosen=Array(0x3a3,0x3a3,0x3a3,0x3c3,0x3c2,'A'.toInt,'a'.toInt,'Z'.toInt,0x391,0x3b1,0x1c5,0x10400,0x10428,'\''.toInt,'.'.toInt,':'.toInt,0x2019,0x301,0x345,0xad,0x2b0,0x200d,0xe0001,0x1f3fb,
      '^'.toInt,'`'.toInt,'1'.toInt,' '.toInt,'-'.toInt,'\n'.toInt,0x1f600,0x4e2d,'%'.toInt,'_'.toInt,'\\'.toInt,0x130,0x130,'I'.toInt,0x131,0x307,0xdf,0x1e9e,0x212a,0x212b,0x1f88,0x1fbc,0xfb00,0x149,0x1f0,0x390)
    def scalar(): Int = { val point=1+random.nextInt(Character.MAX_CODE_POINT); if(point>=Character.MIN_SURROGATE && point<=Character.MAX_SURROGATE) 'x'.toInt else point }
    def generated(): String = List.fill(random.nextInt(13))(text(if(random.nextInt(3)==0) scalar() else chosen(random.nextInt(chosen.length)))).mkString
    def slice(value: String): String = {
      val points=value.codePoints().toArray
      if(points.isEmpty) "" else { val from=random.nextInt(points.length); new String(points,from,1+random.nextInt(points.length-from)) }
    }
    val texts=List.fill(20000)(generated())
    val folded=texts.grouped(2000).flatMap(group => Sql.rows(c,storedValuesFold,array(group))(_.getString(1))).toList
    assertEquals(folded.size,texts.size)
    val misfolded=new Differences
    texts.zip(folded).foreach { (value,observed) => if(observed!=TextFold.fold(value)) misfolded.add(s"${show(value)}: PostgreSQL ${show(observed)}, definition ${show(TextFold.fold(value))}") }
    assertEquals(misfolded.result,none)
    // A query that occurs (a slice of the text as it is, in capitals, folded), one that need not, the empty one, the text
    // itself and a longer one.
    val pairs=texts.take(4000).flatMap { value =>
      List(slice(value),slice(value).toUpperCase(java.util.Locale.ROOT),TextFold.fold(slice(value)),generated(),"",value,value+"x").map(value -> _)
    }
    val positions=pairs.grouped(2000).flatMap { group =>
      val json=Json.fromValues(group.map((value,query) => Json.obj("text"->Json.fromString(value),"query"->Json.fromString(query)))).noSpaces
      Sql.rows(c,s"SELECT strpos($messageFold,lower((value->>'query') COLLATE pg_unicode_fast)) FROM jsonb_array_elements(?::jsonb) WITH ORDINALITY pair(value,place) ORDER BY place",json)(_.getInt(1))
    }.toList
    assertEquals(positions.size,pairs.size)
    val misplaced=new Differences
    pairs.zip(positions).foreach { case ((value,query),observed) => if(observed!=TextFold.position(value,query)) misplaced.add(s"${show(query)} in ${show(value)}: PostgreSQL $observed, definition ${TextFold.position(value,query)}") }
    assertEquals(misplaced.result,none)
    assert(positions.count(_>0)>pairs.size/3 && positions.count(_==0)>pairs.size/10,"the generated queries occur and do not occur")
  }}
  test("specified: the fragments an ingest stores are the fragments of the fold of each message text and metadata value") { PostgresAdapter.database(Fixtures.config()) { store =>
    // A capital sigma that begins the second fragment of its message: it is final in the fold of the whole text, and
    // would not be in a fold of the fragment.
    val across="x"*(ArchiveProjection.fragmentBytes-ArchiveProjection.overlapScalars-3)+"ΑΣ "+"y"*ArchiveProjection.fragmentBytes
    assert(ArchiveProjection.fragments(across).toList(1).startsWith("Σ "))
    assertEquals(TextFold.fold(ArchiveProjection.fragments(across).toList(1)).take(2),"σ ")
    val texts=folds.map(_.text):+across
    def request(): IngestRequest = {
      val base=Fixtures.snapshot()
      base.copy(metadata=base.metadata.copy(title="ΟΔΟΣ Α1Σ",project=Some("ΟΣ_ΑΒ"),gitBranch=Some("\u02b0Σ"),model=Some("\u0130stanbul"),tags=List("Α'Σ","ΑΣ1Α")),
        messages=texts.zipWithIndex.map((text,index) => Message(s"m$index",None,"user",text,None,2)))
    }
    def fragments(value: String): List[String] = ArchiveProjection.fragments(TextFold.fold(value)).toList
    def storedValues(id: java.util.UUID): List[String] = store.db.transaction(c => Sql.rows(c,"SELECT value FROM ch_archive_fragments WHERE session_id=? AND revision=1 ORDER BY ordinal",id)(_.getString(1)))
    val epoch=request()
    val stored=store.postgres.ingest("a",epoch)
    val messageFragments=store.db.transaction(c => Sql.rows(c,"SELECT f.position,f.part,f.value FROM ch_epoch_fragments f JOIN ch_revisions r ON r.epoch=f.epoch WHERE r.session_id=? AND r.revision=1 ORDER BY f.position,f.part",stored.sessionId)(r => (r.getInt(1),r.getInt(2),r.getString(3))))
    assertEquals(messageFragments,epoch.messages.zipWithIndex.flatMap((message,position) => fragments(message.text).zipWithIndex.map((value,part) => (position,part,value))))
    assertEquals(messageFragments.collect { case (position,1,value) if position==texts.size-1 => value.take(2) },List("ς "))
    val values=ArchiveProjection.metadataValues(epoch.metadata,epoch.source).flatMap(fragments)
    assertEquals(storedValues(stored.sessionId),values)
    // A revision of the layout before epochs keeps the fragments of its message texts beside those of its metadata values.
    val legacy=request()
    val kept=new PostgresArchive(store.db,store.config,RevisionLayoutPolicy.Legacy).ingest("a",legacy)
    assertEquals(storedValues(kept.sessionId).sorted,(ArchiveProjection.metadataValues(legacy.metadata,legacy.source).flatMap(fragments)++legacy.messages.flatMap(message => fragments(message.text))).sorted)
  }}
}
