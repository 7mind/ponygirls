package chronicle

import chronicle.api.*
import io.circe.Json
import java.nio.charset.StandardCharsets.UTF_8
import java.util.{Base64,UUID}
import scala.concurrent.duration.*

/** Where PostgreSQL builds a session's tag list for a page of the archive (unit D4, owner decision Q130).
  *
  * The first relation of a page statement, `corpus`, is the row of every session the reader may see. The statements of
  * an expression with `tag:` and the statements of an order by Tags read each session's whole list, and build it in
  * that relation (here: the corpus form). Every other statement builds the list of a row of its page alone, in its
  * final select (the page form): a page carries the first [[ArchiveRows.shownTags]] tags of at most its limit and one
  * rows. The two forms answer alike.
  *
  * A search that is answered by clauses (ArchiveClauses.route; unit D of the one retrieval, ruling 1 of that unit)
  * sends neither: its one statement that sends `corpus` is the statement of its page's rows (here: the rows form),
  * whose corpus is of the page's sessions alone and builds no tag list, and which builds the list of each row of the
  * page from the row's own columns. Such a search is compared with the search of its expression joined to `NOT tag:`
  * as any other read is, and both send that statement: there a `tag:` stands among a clause's fields, which the
  * clause's admission reads, and in no corpus.
  *
  * The cases hold them to that by the rule that chooses the form, and by nothing else of the product: a read is
  * compared with the read of its expression joined by a written AND to `NOT tag:` of a tag that no session carries
  * ([[inCorpus]]). That expression selects the same sessions through the same terms, and its statements have the
  * corpus form, as those of every expression with `tag:`. Each comparison asserts both: the terms, and the forms of
  * the statements by their texts.
  *
  * PostgreSQL only: the statements are PostgreSQL's. What a row's tags are on both stores is ArchiveIndexContract's,
  * and what a page is charged for them ArchiveRowTagsTest's.
  *
  * The cases run once for each stored form of the configured embedding space, as ArchiveOneTermCases' do
  * (docs/drafts/20261205-2200-chronicle-distinct-vectors-spec.md, SV.R26): the form decides the statement of a
  * semantic operand's leg and of the count of its visible set, and each of those sends the corpus in one of the two
  * forms of the tag lists. */
abstract class ArchivePageTagsCases(form: SpaceForm) extends munit.FunSuite {
  override val munitTimeout=10.minutes
  private val east=List(1.0,0.0,0.0)
  private def database(run: PostgresStore => Unit): Unit = PostgresAdapter.database(Fixtures.config(),form)(run)

  /** A statement as it was sent: its text and its bound values. */
  private final case class Sent(sql: String,args: List[Sql.Param])
  /** A pool on the case's database that records every statement prepared on it, and an archive index on that pool,
    * built as the service builds its own. */
  private final class Recorded(s: PostgresStore) extends ponygirls.runtime.JdbcConnectionFactory {
    import java.lang.reflect.{InvocationHandler,InvocationTargetException,Method,Proxy}
    import java.sql.{Connection,DriverManager,PreparedStatement}
    private val statements=scala.collection.mutable.ListBuffer.empty[(String,scala.collection.mutable.SortedMap[Int,Sql.Param])]
    private val setters=Set("setString","setInt","setLong","setBoolean","setObject")
    private def forward(target: AnyRef,method: Method,args: Array[AnyRef]): AnyRef =
      try method.invoke(target,(if(args==null) Array.empty[AnyRef] else args)*) catch { case e: InvocationTargetException => throw e.getCause }
    private def bound(value: AnyRef): Sql.Param = value match {
      case text: String => text
      case number: java.lang.Integer => number.intValue
      case number: java.lang.Long => number.longValue
      case flag: java.lang.Boolean => flag.booleanValue
      case id: UUID => id
      case other => throw new IllegalStateException(s"a bound value of a kind Sql.bind does not send: $other")
    }
    def open(url: String,properties: java.util.Properties): Connection = {
      val connection=DriverManager.getConnection(url,properties)
      Proxy.newProxyInstance(getClass.getClassLoader,Array(classOf[Connection]),new InvocationHandler {
        def invoke(proxy: AnyRef,method: Method,args: Array[AnyRef]): AnyRef =
          if(method.getName=="prepareStatement" && args!=null && args.length==1) {
            val values=scala.collection.mutable.SortedMap.empty[Int,Sql.Param]
            statements.synchronized { statements+=((args(0).asInstanceOf[String],values)) }
            val inner=connection.prepareStatement(args(0).asInstanceOf[String])
            Proxy.newProxyInstance(getClass.getClassLoader,Array(classOf[PreparedStatement]),new InvocationHandler {
              def invoke(proxy: AnyRef,method: Method,args: Array[AnyRef]): AnyRef = {
                if(setters(method.getName) && args!=null && args.length==2) values(args(0).asInstanceOf[Integer].intValue)=bound(args(1))
                forward(inner,method,args)
              }
            })
          } else forward(connection,method,args)
      }).asInstanceOf[Connection]
    }
    val db: Database = Database.withFactory(s.config,s.catalog,this)
    private val archive=new PostgresArchive(db,s.config)
    val index=new PostgresArchiveIndex(db,archive,s.config)
    /** The stored form of the vectors of the case's embedding space, which a compiled statement is given. */
    lazy val stored: StoredVector = PostgresAdapter.stored(s.db,s.config)
    /** What `read` returns, and every statement it sent, in the order they were prepared. */
    def every[A](read: => A): (A,List[Sent]) = {
      statements.synchronized(statements.clear())
      val result=read
      (result,statements.synchronized(statements.toList).map((sql,values) => Sent(sql,values.values.toList)))
    }
    /** What `read` returns, and the statements it sent that send the corpus, in the order they were prepared. */
    def sent[A](read: => A): (A,List[Sent]) = { val (result,all)=every(read); (result,all.filter(_.sql.contains(corpusRelation))) }
  }
  private def recorded(run: (PostgresStore,Recorded) => Unit): Unit = database { s => val r=new Recorded(s); try run(s,r) finally r.db.close() }

  // The parts of a statement's text by which a case tells its form. Nothing else of a text is asserted here but the
  // digests of the statements that the unit left as they were (`today`).
  private val corpusRelation="corpus AS MATERIALIZED("
  private val corpusSource="FROM ch_sources s JOIN ch_revision_info i"
  private val pageRelation="matched AS MATERIALIZED(SELECT "
  private val finalSelect=") SELECT counted.total,"
  private val visibleCount="SELECT count(*) FROM (SELECT 1 FROM corpus c CROSS JOIN LATERAL(SELECT 1 FROM ch_search_chunks ch"
  /** The relation of a page's rows in the statement of a search that is answered by clauses, and the last condition
    * of that statement's corpus: the sessions that the statement names. */
  private val rowsRelation="page AS MATERIALIZED(SELECT "
  private val rowsNamed=" AND s.id=ANY(?::uuid[])),"
  /** The tables of the generated tags: only the expression that builds a session's tag list names them. */
  private val tagTables=List("ch_lineage_tags","ch_generation_tags")
  private def named(text: String): Int = tagTables.count(text.contains)
  private enum Form { case Corpus, Page, Rows }
  /** The form of a statement that sends the corpus. `Corpus`: the relation's columns build the tag list (they name both
    * tag tables and have the column `tags`) and nothing after them names a tag table. `Page`: the relation's columns
    * name no tag table and have no column `tags`, and the statement reads no `c.tags`; of a page statement, `matched`
    * has no `tag_values` and the final select builds the tag list as `tag_values`; any other statement names no tag
    * table at all. `Rows`, the statement of the rows of a page of a search that is answered by clauses: the
    * relation's columns name no tag table and have no column `tags`, the statement reads no `c.tags`, the relation
    * is of the sessions that the statement names (its last condition) and names no tag table; the relation of the
    * page's rows, which follows it, reads the corpus alone and builds the tag list of each of its rows, once, as
    * `tag_values`; and nothing after that relation names a tag table. A text of no form fails the case. */
  private def form(statement: Sent): Form = {
    val sql=statement.sql
    val from=sql.indexOf(corpusRelation); val to=sql.indexOf(corpusSource,from)
    assert(from>=0 && to>from,s"not a statement that sends the corpus: $sql")
    val columns=sql.substring(from,to); val rest=sql.substring(to)
    val page=sql.indexOf(pageRelation,to)
    def pageSelect: Boolean = {
      val relation=sql.substring(page); val source=relation.indexOf(" FROM corpus c "); val select=relation.indexOf(finalSelect)
      source>0 && select>source && !relation.substring(0,source).contains("tag_values") && named(relation.substring(0,select))==0 &&
        named(relation.substring(select))==tagTables.size && relation.substring(select).contains(" AS tag_values")
    }
    val rows=sql.indexOf(rowsRelation,to)
    def rowsSelect: Boolean = {
      val corpus=sql.substring(to,rows); val relation=sql.substring(rows); val source=relation.indexOf(" FROM corpus c) ")
      corpus.endsWith(rowsNamed) && named(corpus)==0 && source>0 && named(relation.substring(0,source))==tagTables.size && relation.substring(0,source).contains(" AS tag_values") &&
        relation.indexOf(" AS tag_values")==relation.lastIndexOf(" AS tag_values") && named(relation.substring(source))==0
    }
    if(named(columns)==tagTables.size && columns.contains(" AS tags") && named(rest)==0) Form.Corpus
    else if(named(columns)==0 && !columns.contains(" AS tags") && !sql.contains("c.tags") && rows<0 && (if(page<0) named(rest)==0 else pageSelect)) Form.Page
    else if(named(columns)==0 && !columns.contains(" AS tags") && !sql.contains("c.tags") && page<0 && rows>to && rowsSelect) Form.Rows
    else fail(s"a statement of no form: $sql")
  }
  private def forms(statements: List[Sent]): Set[Form] = statements.map(form).toSet
  /** A tag that no session of a fixture carries. */
  private val absent="tag-of-no-session"
  /** `expression` joined by a written AND to NOT of a tag that no session carries: it selects the sessions that
    * `expression` selects, through the same terms in the same mode, and its statements build the tag lists in the
    * corpus (the rule: a field `tag:` anywhere, negated too). A `mode:` stays in the first place; an expression with a
    * written OR is put in a group. */
  private def inCorpus(expression: String): String = {
    val (mode,rest)=if(expression.startsWith("mode:")) expression.splitAt(expression.indexOf(' ')+1) else ("",expression)
    mode+(if(rest.isEmpty) "" else (if(rest.contains(" OR ")) s"($rest)" else rest)+" AND ")+s"NOT tag:$absent"
  }
  private def inCorpus(query: ArchiveQuery): ArchiveQuery = query.copy(expression=inCorpus(query.expression))

  private enum Published { case Lineage, Plain, Not }
  import Published.*
  /** A session of the fixture. `own`: the tags of its metadata; `generated`: the tags of its pieces, given to them
    * from the last to the first, at most ProblemPassages.maximumTags a piece; `texts`: its messages, one piece each
    * (further messages are added while the tags need pieces). `published`: by the production publication, which makes
    * a lineage (`Lineage`), as a generation without a lineage (`Plain`), or not at all (`Not`). `revised`: the tags
    * of the metadata of a second revision, ingested after the publication of the first: a head that is not published
    * over a publication of an earlier revision. */
  private final case class Spec(owner: String,title: String,own: List[String],generated: List[String],texts: List[String],published: Published,time: Option[String],
    project: Option[String]=Some("alpha"),branch: Option[String]=Some("main"),model: Option[String]=None,producer: String="pi",revised: Option[List[String]]=None)
  private def request(spec: Spec): IngestRequest = {
    val base=Fixtures.snapshot()
    val pieces=math.max(spec.texts.size,(spec.generated.size+ProblemPassages.maximumTags-1)/ProblemPassages.maximumTags)
    val texts=spec.texts++List.tabulate(pieces-spec.texts.size)(number => s"a further note, number $number")
    val messages=texts.zipWithIndex.map((text,index) => Message(s"m$index",None,"user",text,spec.time,index))
    val raw=messages.map(message => Json.obj("id"->Json.fromString(message.id),"text"->Json.fromString(message.text)).noSpaces+"\n").mkString
    base.copy(metadata=base.metadata.copy(title=spec.title,project=spec.project,gitBranch=spec.branch,model=spec.model,producer=spec.producer,startedAt=spec.time,endedAt=None,tags=spec.own),
      messages=messages,files=List(RawFile("session.jsonl",Wire.hash(raw),raw)),digest=Wire.hash(raw))
  }
  /** The sessions of a case as they were stored: of each its owner and its session's whole tag list in the port's
    * order ([[ArchiveRows.tags]]), of which a row carries the start ([[ArchiveRows.shown]]). */
  private final case class Stored(owners: Map[UUID,String],whole: Map[UUID,List[String]],titles: Map[String,UUID]) {
    def shown(id: UUID): List[String] = ArchiveRows.shown(whole(id))
    /** The sessions with a tag that is `tag` under the fold, among those of `owners`. */
    def tagged(tag: String,of: Set[String]): Set[UUID] = whole.collect { case (id,tags) if of(owners(id)) && tags.exists(TextFold.same(_,tag)) => id }.toSet
  }
  /** Stores `specs`; then each owner of `shared` and reader a are made a group, whose members read one another's
    * sessions, and the owners of `off` switch their indexing off: a session of theirs keeps the tags of its metadata
    * and shows none of its publication. */
  private def store(s: PostgresStore,specs: List[Spec],shared: Set[String],off: Set[String]): Stored = {
    var piece=0
    // Every piece at a distance of its own from the terms' vector, so that no two sessions have one rank.
    def vector(): List[Double] = { piece+=1; List(1.0,0.0005*piece,0.0) }
    // The published sessions one after another: an owner's claim takes the owner's one queued job.
    val published=specs.filter(_.published!=Not).map { spec =>
      val asked=request(spec)
      val id=s.postgres.ingest(spec.owner,asked).sessionId
      val claim=s.postgres.claim(Set(s.config.profile),ClaimScope.Owner(spec.owner),300).get
      assertEquals(claim.sessionId,id)
      val groups=spec.generated.reverse.grouped(ProblemPassages.maximumTags).toList
      val chunks=Fragments.split(asked.messages)
      assertEquals(chunks.size,asked.messages.size,"one piece a message")
      assert(groups.size<=chunks.size,"a piece for every group of tags")
      val pieces=chunks.zipWithIndex.map((chunk,ordinal) => IndexedChunk(chunk.copy(sessionId=id,summary="a passage",tags=groups.lift(ordinal).getOrElse(Nil)),vector()))
      if(spec.published==Lineage) assert(s.postgres.publish(claim,pieces),spec.title) else s.storePublication(claim,pieces)
      (spec,id,asked)
    }
    published.foreach { (spec,id,asked) => spec.revised.foreach { tags =>
      assertEquals(s.postgres.ingest(spec.owner,asked.copy(requestId=UUID.randomUUID(),expectedRevision=1,metadata=asked.metadata.copy(tags=tags))).sessionId,id)
    }}
    val heads=specs.filter(_.published==Not).map(spec => (spec,s.postgres.ingest(spec.owner,request(spec)).sessionId))
    shared.foreach(s.share(_,"a"))
    off.foreach(s.chooseIndexing(_,false))
    val all=published.map((spec,id,_) => (spec,id))++heads
    assert(!specs.exists(spec => (spec.own++spec.generated++spec.revised.getOrElse(Nil)).exists(TextFold.same(_,absent))),s"no session carries $absent")
    Stored(all.map((spec,id) => id -> spec.owner).toMap,
      all.map((spec,id) => id -> ArchiveRows.tags(spec.revised.getOrElse(spec.own)++(if(spec.published!=Not && !off(spec.owner)) spec.generated else Nil))).toMap,
      all.map((spec,id) => spec.title -> id).toMap)
  }
  private def numbered(prefix: String,count: Int): List[String] = List.tabulate(count)(number => f"$prefix-$number%03d")
  private val common="common"
  /** The corpus of the cases of equal answers: for reader a its own ten sessions and, through a group with each
    * owner, the two of b, whose indexing is on, and the two of c, whose indexing is off. Whole tag lists of 0, 1, 31,
    * 32, 33 and 100 tags; a tag of the metadata that a piece carries too (`shared`, `melon-007`, `kiwi`); tags equal
    * under the fold (`Kiwi`, `kiwi`, `KIWI`; `Melon-007`, `melon-007`); publications with a lineage and without one,
    * and a lineage whose tags are not its generation's ([[corpus]]); heads that were never published, a head ahead of
    * its publication, and a session without a time. */
  private val sessions=List(
    Spec("a","zero",Nil,Nil,List("the needle of zero"),Lineage,Some("2026-01-01T00:00:00Z")),
    Spec("a","thirty-one",List(common),numbered("fig",30),List("a needle and amber","copper here","a bridge there"),Lineage,Some("2026-01-02T00:00:00Z"),project=Some("beta"),model=Some("model-b")),
    Spec("a","thirty-two",List(common,"Zulu"),numbered("kiwi",30),List("amber alone"),Lineage,Some("2026-01-03T00:00:00Z"),project=None),
    Spec("a","thirty-three",Nil,numbered("lime",33),List("a needle in thirty-three"),Plain,Some("2026-02-03T00:00:00Z"),branch=Some("side")),
    Spec("a","hundred",List(common,"melon-007","Melon-007","zebra"),numbered("melon",97),List("the copper bridge of a hundred","needle"),Lineage,Some("2026-03-05T00:00:00Z"),model=Some("model-a"),producer="Pi"),
    Spec("a","both",List("shared","Kiwi","kiwi"),List("shared","KIWI","kiwi","generated-only",common),List("needle and amber both"),Lineage,Some("2026-03-05T00:00:00Z")),
    Spec("a","plain",List("shared","plain-own"),List("shared","plain-generated"),List("the copper bridge, plain","amber"),Plain,Some("2026-03-07T00:00:00Z"),project=Some("Alpha")),
    Spec("a","ahead",List("first-revision"),List("ahead-generated",common),List("needle ahead"),Lineage,Some("2026-04-01T00:00:00Z"),revised=Some(List("second-revision",common))),
    Spec("a","one",List("solo"),Nil,List("needle unpublished"),Not,Some("2026-04-02T00:00:00Z"),model=Some("model-a")),
    Spec("a","timeless",List(common),Nil,List("amber without a time"),Not,None,branch=None),
    Spec("b","shared-published",List(common,"of-b"),numbered("pear",40),List("needle of b","amber of b"),Lineage,Some("2026-02-10T00:00:00Z"),project=Some("beta")),
    Spec("b","shared-head",List("of-b"),Nil,List("needle head of b"),Not,Some("2026-02-11T00:00:00Z")),
    Spec("c","off-published",List(common,"of-c"),numbered("plum",40),List("needle of c"),Lineage,Some("2026-02-12T00:00:00Z")),
    Spec("c","off-plain",List("of-c"),List("c-generated"),List("amber of c"),Plain,Some("2026-02-13T00:00:00Z"),project=None))
  private def corpus(s: PostgresStore): Stored = {
    val written=store(s,sessions,Set("b","c"),Set("c"))
    // The two tables of the generated tags are told apart: a root's publication writes its tags into both, and a
    // session with a lineage shows the lineage's. So the lineage of one session gets a tag that its generation does
    // not have, as a later version of the lineage would bring one, and the generation a tag that no reader is to see.
    val both=written.titles("both")
    s.db.transaction { c =>
      assertEquals(Sql.exec(c,"INSERT INTO ch_lineage_tags(lineage,tag,pieces) SELECT g.lineage,'of-the-lineage',1 FROM ch_sources s JOIN ch_generations g ON g.id=s.published WHERE s.id=? AND g.lineage_version IS NOT NULL",both),1)
      assertEquals(Sql.exec(c,"INSERT INTO ch_generation_tags(generation,tag) SELECT s.published,'of-the-generation' FROM ch_sources s WHERE s.id=?",both),1)
    }
    val stored=written.copy(whole=written.whole.updated(both,ArchiveRows.tags(written.whole(both):+"of-the-lineage")))
    assertEquals(stored.whole.values.map(_.size).toList.sorted,List(0,1,1,1,1,2,3,3,7,31,32,33,42,100),"the sizes of the sessions' whole tag lists")
    assertEquals(stored.whole(both),List("common","generated-only","KIWI","Kiwi","kiwi","of-the-lineage","shared"),"a tag of the metadata and of a piece once; tags equal under the fold each; the lineage's own tag")
    assertEquals(stored.whole(stored.titles("off-published")),List("common","of-c"),"an owner whose indexing is off: the tags of the metadata")
    assertEquals(stored.whole(stored.titles("ahead")),List("ahead-generated","common","second-revision"),"the head's metadata and the publication of the earlier revision")
    // As the store holds them: of a six publications with a lineage and two without, of b one with a lineage, and of c,
    // whose indexing is off, one of each.
    val publications=s.db.transaction(c => Sql.rows(c,"SELECT s.owner,g.lineage_version IS NOT NULL,count(*) FROM ch_sources s JOIN ch_generations g ON g.id=s.published GROUP BY 1,2 ORDER BY 1,2")(r => (r.getString(1),r.getBoolean(2),r.getInt(3))))
    assertEquals(publications,List(("a",false,2),("a",true,6),("b",true,1),("c",false,1),("c",true,1)),"the publications without a lineage and with one, by owner")
    stored
  }

  private enum View { case Listed, Searched }
  import View.*
  /** A page as a view answers it: the page; of a search its evidence and every charge of the read, in their order
    * (the first is the page's, [[ArchiveIndex.sourceSearch]]). */
  private final case class Answer(page: ArchiveResult,evidence: List[ArchiveSearchEvidence],charges: List[Long])
  private def vectors(parsed: ParsedArchiveExpression): List[ArchiveVector] = if(parsed.mode==SearchMode.Lexical) Nil else parsed.textOperands.map(ArchiveVector(_,east))
  private def answer(r: Recorded,view: View,reader: String,query: ArchiveQuery): Answer = {
    val parsed=ArchiveExpression.parse(query.expression)
    view match {
      case Listed => Answer(r.index.browse(reader,query,parsed,vectors(parsed)),Nil,Nil)
      case Searched =>
        val charges=List.newBuilder[Long]
        val result=r.index.sourceSearch(reader,query,parsed,SearchTexts.of(query,parsed).map(ArchiveVector(_,east)),ReadBudget.admitted(new ReadAdmission { def consume(bytes: Long): Unit = charges+=bytes }))
        Answer(result.page,result.evidence,charges.result())
    }
  }
  /** Whether a read is a search that is answered by clauses: its statements are the route's, not the list's. */
  private def byClauses(view: View,query: ArchiveQuery): Boolean = view==Searched && ArchiveClauses.route(query,ArchiveExpression.parse(query.expression))!=ClauseRoute.Statements
  /** The statement of a page's rows without the cursor it is declared for: the select, as a plan is asked of. */
  private def selectOf(statement: Sent): Sent = statement.copy(sql=statement.sql.substring(statement.sql.indexOf("WITH "+corpusRelation)))
  /** Every page of a query from its first, each after the cursor of the one before it, at most `most` of them; and the
    * statements sent for them that send the corpus. */
  private def pages(r: Recorded,view: View,reader: String,query: ArchiveQuery,most: Int=40): (List[Answer],List[Sent]) = r.sent(walk(r,view,reader,query,most))
  private def walk(r: Recorded,view: View,reader: String,query: ArchiveQuery,most: Int): List[Answer] = {
    val read=List.newBuilder[Answer]; var cursor=Option.empty[String]; var more=true; var count=0
    while(more && count<most) { val page=answer(r,view,reader,query.copy(cursor=cursor)); read+=page; count+=1; cursor=page.page.nextCursor; more=cursor.nonEmpty }
    read.result()
  }
  /** An answer without what binds it to the text of its expression: the page with every row, its total and its order,
    * the next cursor as its JSON without the digest of the expression (`query`: a cursor is of one expression, so each
    * side of a comparison continues with its own), the evidence and every charge. */
  private def content(answer: Answer): (ArchiveResult,Option[Json],List[ArchiveSearchEvidence],List[Long]) =
    (answer.page.copy(nextCursor=None),answer.page.nextCursor.map(cursor => Wire.parse(new String(Base64.getUrlDecoder.decode(cursor),UTF_8)).mapObject(_.remove("query"))),answer.evidence,answer.charges)
  private def described(view: View,reader: String,query: ArchiveQuery): String =
    s"$view for ${reader}: «${query.expression}» by ${query.sort} ${query.direction}, relevance ${if(query.preferRelevance) "preferred" else "not preferred"}, ${query.limit} rows a page"
  /** The page statement of a query's first page as the index compiles it for a list ([[PostgresArchiveIndex.statement]]). */
  private def compiled(r: Recorded,reader: String,query: ArchiveQuery): Sent = {
    val parsed=ArchiveExpression.parse(query.expression); val statement=r.index.statement(reader,query,parsed,vectors(parsed),None,Some(r.stored))
    Sent(statement.text,statement.args)
  }
  /** The controls of the comparison of `query` with [[inCorpus]] of it: the two expressions have the same mode and
    * the same terms, the page statement of the second builds the tag lists in the corpus, and that of `query` has the
    * form `expected`. */
  private def compared(r: Recorded,reader: String,query: ArchiveQuery,expected: Form): Unit = {
    val what=described(Listed,reader,query)
    val (plain,tagged)=(ArchiveExpression.parse(query.expression),ArchiveExpression.parse(inCorpus(query.expression)))
    assertEquals((tagged.mode,tagged.terms),(plain.mode,plain.terms),s"$what: the terms of «${inCorpus(query.expression)}»")
    assertEquals(form(compiled(r,reader,inCorpus(query))),Form.Corpus,s"$what: the statement of «${inCorpus(query.expression)}»")
    assertEquals(form(compiled(r,reader,query)),expected,s"$what: the statement of the expression itself")
  }
  /** The pages of a query and the pages of [[inCorpus]] of it, which are to be the same ([[content]]): every row with
    * every field, the totals, the order, the cursors and, of a search, the evidence and every charge. Every row
    * carries the first tags of its session's whole list as the fixture holds it. The statements sent for the second
    * have the corpus form, those sent for `query` the form `expected`. */
  private def same(r: Recorded,stored: Stored,view: View,reader: String,query: ArchiveQuery,expected: Form=Form.Page): List[Answer] = {
    val what=described(view,reader,query)
    val (answered,sent)=pages(r,view,reader,query)
    val (tagged,taggedSent)=pages(r,view,reader,inCorpus(query))
    assertEquals(answered.map(content),tagged.map(content),s"$what: the read, and the read of «${inCorpus(query.expression)}», whose tag lists are built in the corpus")
    val rows=answered.flatMap(_.page.rows)
    assertEquals(rows.map(row => row.head.id -> row.tags),rows.map(row => row.head.id -> stored.shown(row.head.id)),s"$what: the tags of the rows")
    assertEquals((rows.map(_.head.id).distinct.size,rows.size.toLong),(rows.size,answered.head.page.total),s"$what: the pages hold every row of the total once")
    if(byClauses(view,query)) {
      // A search that is answered by clauses, as the search of its expression joined to NOT tag: is too: each read of
      // a page sends the corpus in one statement, the statement of the page's rows, with the page's ids; a page
      // without a row sends none. Whatever the expression's fields and the order's column: the corpus of that
      // statement builds no tag list.
      assert(byClauses(view,inCorpus(query)),s"$what: «${inCorpus(query.expression)}» is answered by clauses too")
      for((read,statements) <- List(answered -> sent,tagged -> taggedSent)) {
        assertEquals(statements.map(form),statements.map(_ => Form.Rows),what)
        assertEquals(statements.map(_.args.last),read.filter(_.page.rows.nonEmpty).map(page => page.page.rows.map(_.head.id.toString).mkString("{",",","}"): Sql.Param),s"$what: one statement of rows for each page that has rows, of the page's ids")
      }
    } else {
      compared(r,reader,query,expected)
      assertEquals(forms(taggedSent),Set(Form.Corpus),s"$what: the statements sent for «${inCorpus(query.expression)}»")
      assertEquals(forms(sent),Set(expected),s"$what: the statements sent for the expression itself")
    }
    answered
  }
  private def query(expression: String,sort: ArchiveSort=ArchiveSort.LastTimestamp,direction: SortDirection=SortDirection.Desc,relevance: Boolean=false,limit: Int=5): ArchiveQuery =
    ArchiveQuery(expression,sort,direction,None,limit,relevance)
  private val views=List(Listed,Searched)
  private val either=List(false,true)

  test("specified: under every order, in both directions, with relevance preferred and not, the list and the search answer the same pages whether the tag lists are built for the page or in the corpus") { recorded { (s,r) =>
    val stored=corpus(s)
    val visible=stored.owners.size
    for(view <- views; expression <- List("","needle"); sort <- ArchiveSort.all; direction <- List(SortDirection.Asc,SortDirection.Desc); relevance <- either) {
      val answered=same(r,stored,view,"a",query(expression,sort,direction,relevance),if(sort==ArchiveSort.Tags) Form.Corpus else Form.Page)
      val what=described(view,"a",query(expression,sort,direction,relevance))
      // Fourteen sessions, five a page: a first page, a second by its cursor and a last one smaller than the limit.
      if(expression.isEmpty) assertEquals((answered.map(_.page.rows.size),answered.head.page.total),(List(5,5,4),visible.toLong),what)
      else assert(answered.size>=2 && answered.head.page.relevanceOrdered==relevance,what)
      // The session without a time is the last under the order by time, in both directions.
      if(expression.isEmpty && sort==ArchiveSort.LastTimestamp) assertEquals(answered.last.page.rows.last.head.id,stored.titles("timeless"),what)
      // What is compared of a search is not empty: its rows have evidence, and the read is charged.
      if(view==Searched) assert(answered.forall(_.charges.nonEmpty) && (expression.isEmpty || answered.head.evidence.exists(_.matches.nonEmpty)),what)
    }
  }}

  private val modes=List("","mode:semantic ","mode:lexical ")
  /** One term, a term of several items, a written AND and OR (in a group: a mode is not written beside an OR), NOT of a
    * term, the fields `project:`, `after:` and `user:` alone and beside terms. */
  private val expressions=List("needle","copper bridge","needle AND amber","(needle OR amber)","NOT needle","project:alpha","after:2026-02-11","user:b","needle project:alpha","amber AND NOT user:b","(needle OR amber) AND after:2026-02-11")
  test("specified: for no text, a term, a term of several items, AND, OR, NOT and the fields project:, after: and user:, in every mode, the list and the search answer the same pages whether the tag lists are built for the page or in the corpus") { recorded { (s,r) =>
    val stored=corpus(s)
    val several=ArchiveExpression.parse("copper bridge")
    assertEquals((several.mode,several.terms.map(_.items)),(SearchMode.Hybrid,List(List("copper","bridge"))),"a term of two items")
    for(view <- views; mode <- modes; expression <- expressions; relevance <- either) same(r,stored,view,"a",query(mode+expression,relevance=relevance))
    // What the fields select of the fourteen, so that the pages compared are not empty ones: the project under the
    // fold, the sessions from the instant on, the owner.
    def total(expression: String): Long = same(r,stored,Listed,"a",query(expression)).head.page.total
    assertEquals((total("project:alpha"),total("after:2026-02-11"),total("user:b"),total("mode:lexical NOT needle")),(10L,8L,2L,5L))
    // A page smaller than the limit as the only one.
    assertEquals(same(r,stored,Searched,"a",query("user:b")).map(_.page.rows.size),List(2))
    // Other readers, each in a group with a alone: b and c, whose indexing is off, read the ten sessions of a and
    // their own two, and not each other's.
    for(view <- views; reader <- List("b","c"); expression <- List("","mode:lexical needle","project:alpha","user:"+reader)) {
      val q=query(expression); val rows=same(r,stored,view,reader,q).flatMap(_.page.rows)
      assert(rows.nonEmpty && rows.forall(row => Set("a",reader)(row.head.ownerId)),described(view,reader,q))
      if(expression.isEmpty) assertEquals(rows.groupMapReduce(_.head.ownerId)(_ => 1)(_+_),Map("a" -> 10,reader -> 2),described(view,reader,q))
    }
    for(view <- views; relevance <- either) assert(same(r,stored,view,"b",query("needle",relevance=relevance)).head.page.rows.nonEmpty)
  }}

  /** The rows a statement returns, each as its columns' texts by their names. */
  private def returned(db: Database,statement: Sent): List[Map[String,Option[String]]] = db.transaction(c => Sql.rows(c,statement.sql,statement.args*) { r =>
    val columns=r.getMetaData; (1 to columns.getColumnCount).map(column => columns.getColumnLabel(column) -> Option(r.getString(column))).toMap
  })
  /** The page relation of a search's first page as the index builds it ([[PostgresArchiveIndex.execute]]): its columns
    * with their types, its rows as PostgreSQL's JSON of them, and what building it charged. */
  private def relation(r: Recorded,reader: String,query: ArchiveQuery): (Set[(String,String)],List[Json],List[Long]) = {
    val charges=List.newBuilder[Long]
    val parsed=ArchiveExpression.parse(query.expression)
    val (columns,rows)=IndexedRead.transaction(r.db) { c =>
      r.index.execute(c,reader,query,parsed,vectors(parsed),Some(ReadMaterialization(ReadBudget.admitted(new ReadAdmission { def consume(bytes: Long): Unit = charges+=bytes }))))
      val columns=scala.util.Using.resource(c.prepareStatement("SELECT * FROM ch_archive_search_page LIMIT 0")) { p => scala.util.Using.resource(p.executeQuery()) { rows =>
        val described=rows.getMetaData; (1 to described.getColumnCount).map(column => described.getColumnLabel(column) -> described.getColumnTypeName(column)).toSet
      }}
      (columns,Sql.rows(c,"SELECT to_jsonb(p)::text FROM ch_archive_search_page p ORDER BY p.id")(row => Wire.parse(row.getString(1))))
    }
    (columns,rows,charges.result())
  }

  /** Expressions that select no session of the fixture: a literal no head holds, a field no session has, a term
    * beside such a field, and a literal with its own negation. */
  private val nothing=List("mode:lexical absentliteral","project:absent","needle project:absent","mode:semantic needle AND user:nobody","mode:lexical needle AND NOT needle")
  test("specified: a search that matches nothing is answered as before, an empty page of a total of zero: the list and a search that is not answered by clauses by a statement that returns one row of NULLs whose tags are NULL, a search that is answered by clauses without a statement of rows and without a charge") { recorded { (s,r) =>
    val stored=corpus(s)
    for(view <- views; expression <- nothing; relevance <- either) {
      val q=query(expression,relevance=relevance)
      val answered=same(r,stored,view,"a",q)
      assertEquals(answered.map(page => (page.page.rows,page.page.total,page.page.nextCursor,page.evidence)),List((Nil,0L,None,Nil)),described(view,"a",q))
      // A search that is answered by clauses reads no row for an empty page (`same`: it sent no statement of rows) and
      // is charged nothing.
      if(byClauses(view,q)) assertEquals(answered.map(_.charges),List(Nil),described(view,"a",q))
    }
    // The row itself. Of the list, the statement's one row; a semantic leg is read through the index in both forms.
    for(expression <- nothing; relevance <- either) {
      val q=query(expression,relevance=relevance); val what=described(Listed,"a",q)
      val (statement,tagged)=(compiled(r,"a",q),compiled(r,"a",inCorpus(q)))
      assertEquals((form(statement),form(tagged)),(Form.Page,Form.Corpus),what)
      val rows=returned(s.db,statement)
      assertEquals(rows,returned(s.db,tagged),what)
      assertEquals(rows.map(row => (row("total"),row("id"),row("metadata"),row("tag_values"),row("sort_value"))),List((Some("0"),None,None,None,None)),what)
    }
    // Of a search that is not answered by clauses, the row of the page relation, and what the page is charged for it.
    for(expression <- nothing; relevance <- either; q=query(expression,relevance=relevance); if !byClauses(Searched,q)) {
      val what=described(Searched,"a",q)
      val (columns,rows,charges)=relation(r,"a",q)
      assertEquals((columns,rows,charges),relation(r,"a",inCorpus(q)),what)
      assertEquals(rows.map(row => (row.hcursor.get[Long]("total").toOption,row.hcursor.downField("id").focus,row.hcursor.downField("tag_values").focus)),List((Some(0L),Some(Json.Null),Some(Json.Null))),what)
      assertEquals(charges.size,1,what)
    }
  }}

  test("specified: the page relation of a search that is not answered by clauses has the same columns of the same types, the same rows and the same charge whether the tag lists are built for the page or in the corpus") { recorded { (s,r) =>
    val stored=corpus(s)
    // A search that is answered by clauses builds no page relation: what it reads of its page's rows and is charged
    // for them is ArchiveRowTagsTest's, and the plan of its statement of rows ArchiveClauseSearchTest's.
    val requests=for(expression <- List("","needle","copper bridge","mode:semantic needle","mode:lexical (needle OR amber)","NOT needle"); relevance <- either; q=query(expression,relevance=relevance,limit=ArchiveSearchPolicy.maximumPageSize); if !byClauses(Searched,q)) yield q
    assertEquals(requests.size,9,"every expression where relevance is not preferred, and with it those without a text that is not negated and in mode:lexical")
    for(q <- requests) {
      val what=described(Searched,"a",q)
      val ((columns,rows,charges),sent)=r.sent(relation(r,"a",q))
      val (tagged,taggedSent)=r.sent(relation(r,"a",inCorpus(q)))
      assertEquals((columns,rows,charges),tagged,what)
      assert(rows.size>=2 && columns.contains("tag_values" -> "json"),s"$what: $columns")
      // Every row of the relation carries the first tags of its session's whole list, the lookahead's too.
      val tags=rows.map(row => row.hcursor.get[UUID]("id").toOption.get -> row.hcursor.get[List[String]]("tag_values").toOption.get)
      assertEquals(tags,tags.map((id,_) => id -> stored.shown(id)),what)
      compared(r,"a",q,Form.Page)
      assertEquals((forms(sent),forms(taggedSent)),(Set(Form.Page),Set(Form.Corpus)),what)
    }
  }}

  /** The statements of a read that count a semantic leg's visible set. */
  private def counts(statements: List[Sent]): List[Sent] = statements.filter(statement => statement.sql.startsWith("WITH "+corpusRelation) && statement.sql.contains(visibleCount))
  test("specified: the statement that counts a semantic leg's visible set builds no tag list for an expression without tag: and builds the corpus's for one with; every statement of a read that sends the corpus has the read's one form; a search that is answered by clauses sends no such count, and names a tag table in its statement of rows and, where its clauses' fields read the tags, in the statements that read the fields") { recorded { (s,r) =>
    val stored=corpus(s)
    def counted(view: View,q: ArchiveQuery): (List[Sent],List[Sent]) = { val sent=pages(r,view,"a",q,1)._2; (counts(sent),sent) }
    /** The relation `corpus` of a count's statement, whole: of the count up to a bound, in which the statement's
      * select follows the relation, and of the count behind the gate, which a read under a required field sends
      * since unit LC of the campaign of the embedding models (the list counts first; the expression joined to NOT
      * tag: is under one) and in which the relation `gate` follows it. */
    def corpusOf(statement: Sent): String = {
      val ends=List(") "+visibleCount,"),gate AS MATERIALIZED(").map(statement.sql.indexOf(_)).filter(_>=0)
      assertEquals(ends.size,1,s"a count's statement, up to a bound or behind the gate: ${statement.sql}")
      statement.sql.substring(0,ends.head+1)
    }
    for(view <- views; expression <- List("needle","mode:semantic needle","copper bridge OR amber","needle project:alpha"); relevance <- either; q=query(expression,relevance=relevance); if byClauses(view,q)) {
      // A search that is answered by clauses counts no visible set of a corpus: a clause counts its admitted sessions'
      // pieces. Of all it sends, the statement of its page's rows alone names a tag table. Where its clauses' fields
      // read the tags, the clauses' statements, which admit by them, and the statement of the heads, which matches by
      // them, name the tag tables too; the corpus of the statement of rows builds no tag list all the same.
      val what=described(view,"a",q)
      val (_,all)=r.every(walk(r,view,"a",q,1)); val (_,allTagged)=r.every(walk(r,view,"a",inCorpus(q),1))
      assertEquals(counts(all)++counts(allTagged),Nil,what)
      assertEquals(all.filter(statement => named(statement.sql)>0).map(form),List(Form.Rows),what)
      val (rows,byFields)=allTagged.filter(statement => named(statement.sql)>0).partition(_.sql.contains(corpusRelation))
      assertEquals(rows.map(form),List(Form.Rows),what)
      assert(byFields.nonEmpty && byFields.forall(statement => statement.sql.startsWith("WITH admitted AS MATERIALIZED(") || statement.sql.startsWith("WITH heads AS MATERIALIZED(")),s"$what: ${byFields.map(_.sql.take(60))}")
    }
    for(view <- views; expression <- List("needle","mode:semantic needle","copper bridge OR amber","needle project:alpha"); relevance <- either; q=query(expression,relevance=relevance); if !byClauses(view,q)) {
      val what=described(view,"a",q)
      val (page,sent)=counted(view,q)
      val (tagged,taggedSent)=counted(view,inCorpus(q))
      assert(page.nonEmpty && tagged.size==page.size,s"$what: the read counts the visible set of its legs, which hold fewer pieces than a window")
      compared(r,"a",q,Form.Page)
      assertEquals((forms(sent),forms(taggedSent)),(Set(Form.Page),Set(Form.Corpus)),what)
      page.zip(tagged).foreach { (without,withTags) =>
        assertEquals(named(without.sql),0,s"$what: the count's statement names no tag table: ${without.sql}")
        assert(!without.sql.contains(" AS tags") && !without.sql.contains("jsonb_array_elements_text"),s"$what: ${without.sql}")
        // The relation `corpus` of the two statements differs by its column of the tag lists alone.
        val column=withTags.sql.substring(withTags.sql.indexOf(",\n      ARRAY(SELECT tag FROM "),withTags.sql.indexOf(" AS tags")+" AS tags".length)
        assertEquals(named(column),tagTables.size,s"$what: the corpus's column of the tag lists: $column")
        assert(corpusOf(without).startsWith("WITH "+corpusRelation) && corpusOf(without).endsWith(")"),s"$what: ${without.sql}")
        assertEquals(corpusOf(without),corpusOf(withTags).replace(column,""),what)
      }
    }
    // With tag: in the expression, also negated, in a group, and where it becomes the legs' restriction; and under the
    // order by Tags: the count's statement builds the tag lists, as every statement of the read does.
    val reading=List(query("needle tag:common"),query("needle AND NOT tag:common",relevance=true),query("mode:semantic (needle OR tag:common)"),query("needle",sort=ArchiveSort.Tags),query("needle",sort=ArchiveSort.Tags,relevance=true))
    for(view <- views; q <- reading) {
      val what=described(view,"a",q)
      // A search that is answered by clauses sends the corpus in its statement of rows alone, which builds no tag list
      // there whatever the expression's fields and the order's column.
      if(byClauses(view,q)) assertEquals(pages(r,view,"a",q,1)._2.map(form),List(Form.Rows),what)
      else {
        val (tagged,sent)=counted(view,q)
        assert(tagged.nonEmpty,what)
        assertEquals(forms(sent),Set(Form.Corpus),what)
        tagged.foreach(statement => assertEquals(named(statement.sql),tagTables.size,s"$what: ${statement.sql}"))
      }
    }
    assertEquals(stored.tagged(common,Set("a","b","c")).size,8)
  }}

  /** Inputs whose statements read each session's whole tag list, each with two SHA-256 of the texts of the statements
    * that send the corpus, in the order they are sent for the list's first page and its second and then for the
    * search's first page and its second, one row a page, over this fixture: for a space of the form `piece`, as the
    * tree before the unit sent them (d1aec161f, before the stored form `text` too: a space of that form is searched
    * by those statements still), and for a space of the form `text`, as the tree of that form sent them before the
    * unit. An input without a semantic operand has one text for both. A digest that differs is printed with its
    * input. Three inputs are searched by clauses since unit D of the one retrieval (`needle tag:common` in the
    * default mode and by meaning, and `needle` under the order by Tags, each with relevance): their digests are of
    * the list's two pages alone, taken on the tree before that unit, where the digests of four pages held. The
    * six inputs with a semantic operand send the count of the operand's visible set, which since unit NF of the
    * campaign of the embedding models asks for the search rows of the admitted sessions, session by session
    * (PostgresArchiveIndex.visibleRows): their digests, of both forms, are of that unit's tree, and each is the
    * digest that stood here before it once the count's rows are written as they were.
    *
    * Nine inputs stand here since unit LC of that campaign, where twelve stood, and the numbers above are of the
    * twelve: the three with a text that is not lexical under a required field are in [[countedFirst]]. */
  private val today=List[((String,ArchiveSort,Boolean),(String,String))](
    ("tag:common",ArchiveSort.LastTimestamp,false) -> ("f37ddef9b69f4c1990a9329fed076c43b5ed658ce8755b1b327857a8420d6bd8","f37ddef9b69f4c1990a9329fed076c43b5ed658ce8755b1b327857a8420d6bd8"),
    ("NOT tag:common",ArchiveSort.LastTimestamp,false) -> ("61ae4feaa950fc56443b5f2e8cf66ca0b2827e0bdb55ae9a53339be70d1b8fee","61ae4feaa950fc56443b5f2e8cf66ca0b2827e0bdb55ae9a53339be70d1b8fee"),
    ("(needle OR tag:common)",ArchiveSort.LastTimestamp,true) -> ("1b58d21b24b401c24b92194b968a3a82776d365aa611f9260338223d510f56aa","77c7962ef41d5634a4f7ae145a3f2ab6820fec24d8cad23b34e21f9f18a995fd"),
    ("mode:lexical needle tag:common",ArchiveSort.LastTimestamp,true) -> ("8656594d4b849baf5ce30dcd98bbd65add42fdd6670ad8edfcf75ebd29373943","8656594d4b849baf5ce30dcd98bbd65add42fdd6670ad8edfcf75ebd29373943"),
    ("",ArchiveSort.Tags,false) -> ("71a120e47ae61f1d32b8bc7d2e5219ada765da6c91f72158b82d2240eff5c858","71a120e47ae61f1d32b8bc7d2e5219ada765da6c91f72158b82d2240eff5c858"),
    ("project:alpha",ArchiveSort.Tags,true) -> ("15734b1c5114479db75a894f591b6ebd3bd0fc9ea1a1a44b245d844cbab69990","15734b1c5114479db75a894f591b6ebd3bd0fc9ea1a1a44b245d844cbab69990"),
    ("needle",ArchiveSort.Tags,false) -> ("4ab9f4e065a4b0f4af7ab4ea5b5778555d1757a3901670e3b80922230020a00d","10a9c361723e2eb494fc84773e12a394d4c19ae5f65ea8fb5493e048cccc5f54"),
    ("needle",ArchiveSort.Tags,true) -> ("3c0f234684040b67aa65c7e5f1c266e060b2869cc5e98074a7e8b2b50903f9b9","fd562cee8e325c1d81a25089585e8089c100b1bc69d2937e75c161ce7436d3a6"),
    ("mode:lexical needle",ArchiveSort.Tags,true) -> ("5e1d6e48eb05a23d07dda6653261ec2a0c4b4add852164fd90109e4404437da5","5e1d6e48eb05a23d07dda6653261ec2a0c4b4add852164fd90109e4404437da5"))
  /** The inputs with a text that is not lexical under a required field, which had a digest among [[today]]'s until
    * unit LC of the campaign of the embedding models (the list counts first). Their list, and their search where
    * it is not answered by clauses, now counts first, behind the gate, and sends its page once with the legs exact,
    * where it sent the page through the index first: other statements in another order than the digests held. By
    * the coordinator's ruling on the unit no digest is taken again. What the case executes of these inputs
    * stands: each statement that sends the corpus builds the tag lists there, and the rows carry their tags; and
    * NarrowFilterLegTest's cases of unit LC execute the route, under `tag:` too. */
  private val countedFirst=List[(String,ArchiveSort,Boolean)](("needle tag:common",ArchiveSort.LastTimestamp,true),("mode:semantic needle tag:common",ArchiveSort.LastTimestamp,true),("needle AND NOT tag:common",ArchiveSort.Title,false))
  private def before(digests: (String,String)): String = form match { case SpaceForm.Piece => digests._1; case SpaceForm.Text => digests._2 }
  test("specified: the nine pinned inputs, with tag: in the expression or under the order by Tags, send the statements of before the unit, byte for byte, which build the tag lists in the corpus; the three inputs with a text that is not lexical under a required field count first since unit LC and have no pinned statement: they are executed, and every statement of theirs that sends the corpus builds the tag lists there; no statement reads c.tags of a corpus without them") { recorded { (s,r) =>
    val stored=corpus(s)
    def twoPages(q: ArchiveQuery,read: List[View]): (List[List[Answer]],List[Sent]) = r.sent(read.map(view => walk(r,view,"a",q,2)))
    val digests=(today.map(_._1)++countedFirst).map { case (expression,sort,relevance) =>
      val q=query(expression,sort,SortDirection.Asc,relevance,1); val what=described(Listed,"a",q)+", and searched"
      // The statements of before are the list's, and a search's where it is not answered by clauses.
      val read=views.filterNot(byClauses(_,q))
      val (answered,sent)=twoPages(q,read)
      assertEquals(answered.map(_.map(_.page.rows.size)),read.map(_ => List(1,1)),s"$what: a first page and a second")
      // A search that is answered by clauses: its statements of rows build no tag list in the corpus, with tag: among
      // a clause's fields and under the order by Tags too.
      if(read!=views) {
        val (searched,rows)=r.sent(walk(r,Searched,"a",q,2))
        assertEquals((searched.map(_.page.rows.size),rows.map(form)),(List(1,1),List(Form.Rows,Form.Rows)),s"$what: searched by clauses, a first page and a second, each with its statement of rows")
        assertEquals(searched.flatMap(_.page.rows).map(row => row.head.id -> row.tags),searched.flatMap(_.page.rows).map(row => row.head.id -> stored.shown(row.head.id)),s"$what: the tags of the rows")
      }
      assertEquals(forms(sent),Set(Form.Corpus),what)
      // The reads of c.tags: every one is of a corpus that has the column (`form` refuses any other text).
      assert(sent.forall(statement => !statement.sql.contains(pageRelation) || statement.sql.contains("c.tags")),s"$what: a page statement reads the corpus's tags")
      val rows=answered.flatten.flatMap(_.page.rows)
      assertEquals(rows.map(row => row.head.id -> row.tags),rows.map(row => row.head.id -> stored.shown(row.head.id)),s"$what: the tags of the rows")
      (expression,sort,relevance) -> Wire.hash(sent.map(_.sql).mkString("\u0001"))
    }
    // The digests of the inputs that have one: those of `today`, which stand first; the inputs that count first have none.
    val held=digests.take(today.size)
    assertEquals(held.map(_._2),today.map((_,pinned) => before(pinned)),held.map { case ((expression,sort,relevance),digest) => s"$form: (${Json.fromString(expression).noSpaces},ArchiveSort.$sort,$relevance) -> \"$digest\"," }.mkString("\n","\n","\n"))
    // What tag: selects is decided by the whole lists, as before: the sessions that hold the tag, also one whose row
    // does not show it (zebra is the last of the hundred tags of its session), and the rest under NOT.
    val everyone=Set("a","b","c")
    def selected(expression: String): Set[UUID] = same(r,stored,Listed,"a",query(expression,limit=100),Form.Corpus).flatMap(_.page.rows).map(_.head.id).toSet
    assertEquals(selected("tag:common"),stored.tagged(common,everyone))
    assertEquals(selected("NOT tag:COMMON"),stored.owners.keySet--stored.tagged(common,everyone))
    assertEquals(selected("tag:zebra"),Set(stored.titles("hundred")))
    assert(!stored.shown(stored.titles("hundred")).contains("zebra") && stored.whole(stored.titles("hundred")).last=="zebra")
    assertEquals(selected("tag:plum-001 OR tag:c-generated"),Set.empty[UUID],"the generated tags of an owner whose indexing is off select nothing")
    // The order by Tags is by the first tag of the whole list; a session without a tag is last in both directions.
    val untagged=stored.titles("zero")
    for(direction <- List(SortDirection.Asc,SortDirection.Desc)) {
      val rows=same(r,stored,Listed,"a",query("",ArchiveSort.Tags,direction,limit=100),Form.Corpus).flatMap(_.page.rows)
      assertEquals(rows.map(_.head.id),rows.sorted(using ArchiveRows.ordering(ArchiveSort.Tags,direction)).map(_.head.id),direction.toString)
      assertEquals(rows.last.head.id,untagged,direction.toString)
    }
  }}

  private def nodes(json: Json): List[Json] = json.asArray.map(_.toList.flatMap(nodes)).getOrElse(json.asObject.fold(Nil)(node => json::node.values.toList.flatMap(nodes)))
  /** How often a statement, executed again as it was sent, went to the tables of the generated tags: the loops of the
    * plan's nodes that read them, as `EXPLAIN (ANALYZE)` counts them. A session's tag list is built by one such read:
    * of the lineage's tags for a generation with a lineage, else of the generation's (GenerationRows.tags). */
  private def probes(s: PostgresStore,statement: Sent): Long = {
    val plan=s.db.transaction(c => Wire.parse(Sql.rows(c,"EXPLAIN (ANALYZE,FORMAT JSON) "+statement.sql,statement.args*)(_.getString(1)).mkString))
    val reads=nodes(plan).filter(_.hcursor.get[String]("Relation Name").exists(tagTables.contains))
    assert(reads.nonEmpty,s"the plan reads the tag tables\n${plan.spaces2}")
    reads.map(_.hcursor.get[Double]("Actual Loops").toOption.get.toLong).sum
  }
  test("specified: a page statement builds a tag list for the rows of its page with the lookahead and for no other session, where a statement of the corpus form builds one for every visible session; the list and the search; a search that is answered by clauses builds one for each row of its page") { recorded { (s,r) =>
    val bulk=List.tabulate(300)(number => Spec("a",f"bulk-$number%03d",List("bulk"),List(f"topic-$number%03d"),List(s"needle number $number"),Lineage,Some(f"2026-03-${1+number%28}%02dT00:${number%60}%02d:00Z")))
    val others=List.tabulate(6)(number => Spec("a",s"plain-$number",List("bulk"),List(s"plain-$number"),List(s"needle plain $number"),Plain,Some(f"2026-04-0${1+number}T00:00:00Z")))++
      List.tabulate(6)(number => Spec("b",s"shared-$number",Nil,List(s"shared-$number"),List(s"needle shared $number"),Lineage,Some(f"2026-05-0${1+number}T00:00:00Z")))++
      List.tabulate(6)(number => Spec("a",s"head-$number",List("head"),Nil,List(s"needle head $number"),Not,Some(f"2026-06-0${1+number}T00:00:00Z")))
    val stored=store(s,bulk++others,Set("b"),Set.empty)
    val visible=stored.owners.size
    assertEquals(visible,318)
    s.db.transaction { c => List("ch_sources","ch_revision_info","ch_generations","ch_lineage_tags","ch_generation_tags","ch_search_chunks","ch_search_words").foreach(table => Sql.exec(c,s"ANALYZE $table")) }
    val limit=10
    for(view <- views; expression <- List("","needle","mode:semantic needle","mode:lexical needle","needle OR project:alpha"); relevance <- either) {
      val q=query(expression,relevance=relevance,limit=limit); val what=described(view,"a",q)
      val (page,sent)=pages(r,view,"a",q,1)
      val (tagged,taggedSent)=pages(r,view,"a",inCorpus(q),1)
      assertEquals(page.map(content),tagged.map(content),what)
      assertEquals((page.head.page.rows.size,page.head.page.nextCursor.nonEmpty),(limit,true),s"$what: a full page that is not the last")
      assertEquals(page.head.page.rows.map(row => row.head.id -> row.tags),page.head.page.rows.map(row => row.head.id -> stored.shown(row.head.id)),what)
      if(byClauses(view,q)) {
        // A search that is answered by clauses: its statement of rows builds a tag list for each row of its page, and
        // there is no lookahead. So does that of the expression joined to NOT tag:, whose clauses admit by the tags.
        assertEquals((sent.map(form),taggedSent.map(form)),(List(Form.Rows),List(Form.Rows)),what)
        assertEquals((probes(s,selectOf(sent.head)),probes(s,selectOf(taggedSent.head))),(limit.toLong,limit.toLong),s"$what: built for the page, a tag list for each of its rows, in both reads")
      } else {
        val (statements,taggedStatements)=(sent.filter(_.sql.contains(pageRelation)),taggedSent.filter(_.sql.contains(pageRelation)))
        // Each read sent its page statement. With a semantic leg it is no longer asserted that both send it equally often:
        // PostgreSQL plans the first pass as a walk of the vector index or a sort of the vector table, at another estimate
        // in each form, and a short walk sends it once more (.local/embedding-models-20261205/evidence/PT/REPORT-PT.md).
        assert(statements.nonEmpty && taggedStatements.nonEmpty,what)
        if(vectors(ArchiveExpression.parse(q.expression)).isEmpty) assertEquals(statements.size,taggedStatements.size,what)
        // How often each read executes its page statement, held for each read on its own.
        // The read without the field goes through the index first where it has a leg, and executes its page
        // statement once more, with the leg exact, only where its count shows that the first execution left a leg
        // short of the set (SemanticLeg.complete). Whether it did is taken from that read's own statements,
        // executed again as they were sent under a read's scan settings: the count's number, and the rows that
        // each leg gave the first execution, which every row of a page carries. A read that sent no count had a
        // full window from each leg, and a read without a leg sends its page once.
        val legs={ val parsed=ArchiveExpression.parse(q.expression); if(parsed.mode==SearchMode.Lexical) Nil else parsed.terms.indices.toList }
        val leftShort=legs.nonEmpty && counts(sent).headOption.zip(statements.headOption).exists { (count,first) =>
          val (size,walked)=s.db.transaction { c =>
            SemanticLeg.configure(c,SemanticLegBudget.production)
            val select=selectOf(first)
            (Sql.one(c,count.sql,count.args*)(_.getLong(1)).get,Sql.rows(c,select.sql,select.args*)(row => legs.map(leg => row.getLong(s"ann_rows_$leg"))).head)
          }
          walked.exists(_<math.min(SearchPolicy.candidatesPerLeg.toLong,size))
        }
        assertEquals(statements.size,if(leftShort) 2 else 1,s"$what: the executions of the page statement without the field, whose first ${if(leftShort) "left a leg short of the set" else "left no leg short"}")
        // The expression joined to NOT tag: is under a required field. With a leg its read counts the legs' set
        // first (unit LC of the campaign of the embedding models: the list counts first); on this fixture the
        // count finds the set within the bound of its limit, and the read executes its page statement once, with
        // the legs exact. Without a leg it sends its page once, as the read without the field does.
        assertEquals(taggedStatements.size,1,s"$what: the executions of the page statement under the field")
        // Every execution of the page statement, the second of a leg that the first left short too.
        assertEquals(taggedStatements.map(probes(s,_)),taggedStatements.map(_ => visible.toLong),s"$what: built in the corpus, a tag list for every visible session")
        assertEquals(statements.map(probes(s,_)),statements.map(_ => limit+1L),s"$what: built for the page, a tag list for each of its rows and the lookahead")
        compared(r,"a",q,Form.Page)
      }
    }
  }}
}
class ArchivePageTagsTest extends ArchivePageTagsCases(SpaceForm.Text)
class ArchivePageTagsPieceTest extends ArchivePageTagsCases(SpaceForm.Piece)
