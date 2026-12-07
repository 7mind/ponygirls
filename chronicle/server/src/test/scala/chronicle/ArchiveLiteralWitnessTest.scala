package chronicle

import chronicle.api.*
import java.nio.charset.StandardCharsets.UTF_8
import java.util.UUID
import scala.concurrent.duration.*

/** An archive search's literal witnesses read the head epoch's messages the page query names as the literal's first
  * trigram candidates, and answer what a scan of the head's messages answers (ingest-c L3). */
class ArchiveLiteralWitnessTest extends munit.FunSuite {
  override val munitTimeout=2.minutes
  private val messages=2000
  private val rare="quokka zephyr"
  private val triple="umbra vortex"
  /** One more folded scalar than fragments overlap: its occurrences are not bounded by one fragment. */
  private val long="longword "+"y"*(ArchiveProjection.overlapScalars+1-"longword ".length)
  /** The most distinct text operands an expression has, each on the trigram path; every padded session holds all of them. */
  private val words=List.tabulate(16)(index => f"pad$index%02dword")
  private val padded="padded"
  private val pageRows=ArchiveSearchPolicy.maximumPageSize+1
  private final case class Shared(config: Config,db: Database,archive: PostgresArchive,index: PostgresArchiveIndex,epoch: UUID,legacy: UUID)
  private var opened=Option.empty[Database]
  private lazy val shared: Shared = {
    val config=Fixtures.config(); val db=Fixtures.database(config,IndexProfileCatalog.current(config)); opened=Some(db); db.initialize()
    db.transaction { c =>
      Sql.exec(c,"TRUNCATE ch_epochs,ch_sources,ch_revisions,ch_ingest_receipts,ch_jobs,ch_generations,ch_chunks CASCADE")
      Sql.exec(c,"UPDATE ch_owner_targets SET profile=?,epoch=0",config.profile)
      PostgresAdapter.unregistered(c,config)
    }
    val archive=new PostgresArchive(db,config)
    val texts=List.tabulate(messages) { position =>
      val needles=(if(position==messages-1) List(rare) else Nil)++(if(Set(10,20,messages-1)(position)) List(triple) else Nil)++(if(position==30) List(long) else Nil)
      (s"message $position of a long session"::needles).mkString(" ")
    }
    val epoch=archive.ingest("a",snapshot(texts)).sessionId
    val legacy=new PostgresArchive(db,config,RevisionLayoutPolicy.Legacy).ingest("a",snapshot(List(s"legacy $triple note",s"second $triple"))).sessionId
    // A full page of matches: legacy heads and one epoch head, titled for the page budget case.
    val layouts=archive::List.fill(pageRows-1)(new PostgresArchive(db,config,RevisionLayoutPolicy.Legacy))
    layouts.foreach { layout =>
      val request=snapshot(List(words.mkString(" "),words.reverse.mkString(" ")))
      layout.ingest("a",request.copy(metadata=request.metadata.copy(title=padded)))
    }
    db.transaction { c =>
      assert(RevisionContent.resolve(c,epoch,1).exists(_.isInstanceOf[RevisionContent.Epoch]))
      assert(RevisionContent.resolve(c,legacy,1).exists(_.isInstanceOf[RevisionContent.Legacy]))
    }
    Shared(config,db,archive,new PostgresArchiveIndex(db,archive,config),epoch,legacy)
  }
  override def afterAll(): Unit = opened.foreach(_.close())
  private def database(run: Shared => Unit): Unit = {
    if(!sys.env.contains("CHRONICLE_TEST_JDBC")) { Check(!sys.env.contains("CHRONICLE_REQUIRE_POSTGRES"),"test","PostgreSQL required"); assume(false,"PostgreSQL explicitly skipped: use scripts/test-postgres.sh") }
    run(shared)
  }
  private def snapshot(texts: List[String]): IngestRequest = {
    val messages=texts.zipWithIndex.map((text,index) => Message(s"m$index",None,"user",text,Some("2026-01-01T00:00:00Z"),index))
    val raw=messages.map(message => s"{\"id\":\"${message.id}\"}\n").mkString
    Fixtures.snapshot().copy(messages=messages,files=List(RawFile("session.jsonl",Wire.hash(raw),raw)),digest=Wire.hash(raw))
  }
  private def query(parsed: ParsedArchiveExpression): ArchiveQuery = ArchiveQuery(parsed.textOperands.mkString(" "),ArchiveSort.LastTimestamp,SortDirection.Desc,None,ArchiveSearchPolicy.maximumPageSize,false)
  private def lexical(operands: String*): ParsedArchiveExpression = ArchiveExpression.parse("mode:lexical "+operands.map(operand => s"\"$operand\"").mkString("("," OR ",")"))

  test("a rare literal's witness reads only its candidate messages") { database { s =>
    val parsed=lexical(rare)
    val plan=s.db.transaction { c =>
      val row=s.index.execute(c,"a",query(parsed),parsed,Nil,Some(ReadMaterialization.unrestricted))._2 match {
        case List(row) => row
        case rows => fail(s"expected the epoch session alone, got $rows")
      }
      val content=RevisionContent.resolve(c,row.value.head.id,row.value.head.revision).get
      val selection=ArchiveSearchWitnesses.literalSelection(content,List(rare),ArchiveSearchPolicy.maximumMatches,row.literalPositions)
      Sql.rows(c,"EXPLAIN (ANALYZE,BUFFERS) "+selection.query.sql,selection.query.args*)(_.getString(1))
    }
    // A plan node and its detail lines, up to the next node.
    val nodes=plan.foldLeft(List.empty[List[String]]) { (nodes,line) =>
      if(nodes.isEmpty || line.trim.startsWith("->")) List(line)::nodes else (nodes.head:+line)::nodes.tail
    }.reverse
    val read=nodes.filter(_.head.contains(" on ch_epoch_messages"))
    val text=plan.mkString("\n")
    println("ARCHIVE LITERAL WITNESS PLAN\n"+text)
    assert(read.nonEmpty,text)
    read.foreach { node =>
      val rows=raw"actual time=\S+ rows=([0-9.]+) loops=([0-9]+)".r.findFirstMatchIn(node.head).map(m => m.group(1).toDouble*m.group(2).toInt).getOrElse(fail(text))
      val removed=node.tail.flatMap(raw"Rows Removed by Filter: ([0-9.]+)".r.findFirstMatchIn(_)).map(_.group(1).toDouble).sum
      assert(rows<=ArchiveSearchPolicy.maximumMatches && removed==0,text)
    }
  }}
  test("literal positions leave the page budget as it was: a page just under it with one operand passes with sixteen operands, admitting the same bytes") { database { s =>
    def search(parsed: ParsedArchiveExpression): (ArchiveSearchResult,List[Long]) = {
      val admitted=List.newBuilder[Long]
      val caller=ReadBudget.admitted(new ReadAdmission { def consume(bytes: Long): Unit = admitted+=bytes })
      (s.index.sourceSearch("a",query(parsed),parsed,Nil,caller),admitted.result())
    }
    val one=lexical(words.head)
    // Each padded title byte is one page byte: fill the page to within `slack` of the source budget. The title padded is
    // that of the lookahead row, which the page is charged for and the result does not hold: the result has a budget of
    // its own, smaller than the sources'.
    val slack=1024L
    val (plain,charged)=search(one)
    val title=ArchiveSearchPolicy.maximumSourceBytes-slack-charged.sum
    val lookahead=s.db.transaction(c => Sql.rows(c,"SELECT session_id FROM ch_revision_info WHERE metadata->>'title'=?",padded)(_.getObject(1,classOf[UUID]))).filterNot(plain.page.rows.map(_.head.id).toSet) match {
      case List(id) => id
      case other => fail(s"one lookahead row expected, got $other")
    }
    s.db.transaction(c => Sql.exec(c,"UPDATE ch_revision_info SET metadata=jsonb_set(metadata,'{title}',to_jsonb(?||repeat('t',?))) WHERE session_id=?",padded,title.toInt,lookahead))
    val (near,budget)=search(one)
    assert(budget.sum>ArchiveSearchPolicy.maximumSourceBytes-2*slack && budget.sum<=ArchiveSearchPolicy.maximumSourceBytes,budget)
    assertEquals(near.page.rows.size,ArchiveSearchPolicy.maximumPageSize)
    val (all,admitted)=search(lexical(words*))
    assertEquals(admitted,budget)
    // The cursor binds the query text; everything else is the same page and evidence.
    assertEquals(all.copy(page=all.page.copy(nextCursor=None)),near.copy(page=near.page.copy(nextCursor=None)))
  }}
  test("archive search evidence equals the scan's for a late rare literal, three hits, two operands, an operand longer than the overlap and a legacy head") { database { s =>
    val cases=List(
      lexical(rare) -> Map(s.epoch -> List("m1999")),
      lexical(triple) -> Map(s.epoch -> List("m10","m20"),s.legacy -> List("m0","m1")),
      lexical(rare,triple) -> Map(s.epoch -> List("m1999","m10"),s.legacy -> List("m0","m1")),
      // The parser bounds a literal to 512 bytes, and so to 512 folded scalars.
      ParsedArchiveExpression(ArchiveExpression.Text(long),SearchMode.Lexical,List(TextTerm.single(long)),ArchiveExpression.True) -> Map(s.epoch -> List("m30")))
    cases.foreach { (parsed,expected) =>
      val result=s.index.sourceSearch("a",query(parsed),parsed,Nil,ReadBudget.unrestricted)
      assertEquals(result.evidence.map(evidence => evidence.sessionId -> evidence.matches.map(_.span.messageId)).toMap,expected,parsed.textOperands)
      val scanned=s.db.transaction(c => result.page.rows.map(row => ArchiveSearchEvidence(row.head.id,ArchiveSearchWitnesses.read(c,s.archive,"a",row,parsed,Nil,Map.empty,Nil,true,ReadMaterialization.unrestricted))))
      assertEquals(result.evidence,scanned,parsed.textOperands)
    }
  }}
  test("specified: in hybrid the evidence of a literal is the place of its words in a published piece, the exact bytes; a head that is not published has none, and mode:lexical keeps the heads' messages") { database { s =>
    // Sessions of another owner, read by that owner: the cases above read the first owner's alone.
    val text="ünïcode İ prefix, then Quokka-Zephyr and ArchiveIndex.scala"
    val request=snapshot(List(text))
    val published=s.archive.ingest("b",request).sessionId
    val claim=s.archive.claim(Set(s.config.profile),ClaimScope.Owner("b"),300).get
    assertEquals(claim.sessionId,published)
    assert(s.archive.publish(claim,Fragments.split(request.messages).map(chunk => IndexedChunk(chunk.copy(sessionId=published),List(1.0,0.0,0.0)))))
    val view=s.archive.session("b",published).view
    val head=s.archive.ingest("b",snapshot(List("quokka zephyr and archive index, not published"))).sessionId
    def search(mode: SearchMode,operand: String): ArchiveSearchResult = {
      val parsed=ParsedArchiveExpression(ArchiveExpression.Text(operand),mode,List(TextTerm.single(operand)),ArchiveExpression.True)
      s.index.sourceSearch("b",query(parsed),parsed,if(mode==SearchMode.Lexical) Nil else List(ArchiveVector(operand,List(1.0,0.0,0.0))),ReadBudget.unrestricted)
    }
    def marked(found: ArchiveSourceMatch): String = new String(text.getBytes(UTF_8).slice(found.span.start,found.span.end),UTF_8)
    List(rare -> "Quokka-Zephyr","archive_index" -> "ArchiveIndex","ArchiveIndex.scala" -> "ArchiveIndex.scala").foreach { (operand,bytes) =>
      val hybrid=search(SearchMode.Hybrid,operand)
      assertEquals(hybrid.page.rows.map(row => row.head.id -> row.matchedView),List(published -> Option(view)),operand)
      val found=hybrid.evidence.head.matches
      assertEquals(found.map(_.copy(span=Span("m0",0,0))),List(ArchiveSourceMatch(view,Span("m0",0,0),ArchiveMatchKind.Literal,operand,None)),operand)
      assertEquals(marked(found.head),bytes,operand)
    }
    val lexical=search(SearchMode.Lexical,rare)
    assertEquals(lexical.page.rows.map(_.head.id),List(head))
    assertEquals(lexical.evidence.head.matches,List(ArchiveSourceMatch(ContentView(1,None),Span("m0",0,rare.length),ArchiveMatchKind.Literal,rare,None)))
  }}
}
