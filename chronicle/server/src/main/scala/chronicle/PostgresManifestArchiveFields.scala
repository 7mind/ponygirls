package chronicle

import chronicle.api.*
import java.sql.Connection
import java.util.UUID
import io.circe.{Decoder,Json}
import ponygirls.retrieval.ValueCorpus
import ManifestArchiveInterfaces.*
import PostgresManifestArchiveSql.{mismatch,uuid}

private[chronicle] final class PostgresManifestArchiveFields(c: Connection,archive: PostgresArchive,reader: String,page: Page,
    guard: PostgresManifestArchiveRead.Guard,materialization: ReadMaterialization,hydration: PostgresManifestArchiveHydration) extends Fields {
  private val sql=new PostgresManifestArchiveSql(archive,reader,page)
  private val query=page.query
  private val empty=Facts(Vector.empty,Vector.empty)

  private def position: Option[ArchiveCursor] = page.cursor.map { p => p.anchor.fold(p) { anchor =>
    val source=sql.anchor(p,anchor.revision)
    materialization.admit(guard.statement(ReadSources.bytes(c,source)))
    val key=guard.statement(Sql.one(c,source.sql,source.args*)(r => Option(r.getString(1))))
      .getOrElse(throw DomainError("conflict","sort cursor anchor unavailable; restart query"))
    p.copy(last=RevisionSortAnchor.resolve(anchor,key),anchor=None)
  }}
  def qualifyingIds(fields: ArchiveExpression): QualifyingIds = {
    guard.check()
    val source=sql.ids(fields)
    guard.statement(Sql.rows(c,source.sql,source.args*)(_.getObject(1,classOf[UUID]).toString)).toVector
  }
  def browse(): ArchiveResult = {
    guard.check()
    read(sql.browse(position),false,false,empty,Nil).page
  }
  private def confirm(facts: Facts): Unit = {
    val words=facts.words.iterator.filter(_.corpus==ValueCorpus.Publications).map(w=>(w.source,w.version,w.publication))
    val cut=facts.candidates.iterator.map(_.ref).map(r=>(r.source,r.version,r.publication))
    (words++cut).toSet.foreach((id,v,p)=>hydration.confirm(uuid(id),v,p))
  }
  def finishList(facts: Facts): Selection = {
    guard.check()
    confirm(facts)
    read(sql.list(facts,position,true),ArchiveExpression.relevanceOrdered(query,page.parsed),false,facts,Nil)
  }
  def finishClauses(facts: Facts): Selection = {
    guard.check()
    val clauses=page.route match {
      case ClauseRoute.Clauses(clauses) => clauses
      case _ => throw DomainError("internal","not an Archive clause page")
    }
    confirm(facts)
    read(sql.clauses(facts,clauses,page.cursor),true,true,facts,clauses)
  }

  private case class Selected(row: ArchiveRow,key: Option[String],score: String,headMatch: Boolean,pieceMatch: Boolean)
  private case class Entry(total: Long,more: Boolean,value: Option[Selected])
  private def get[A: Decoder](value: Json,key: String): A = value.hcursor.get[A](key).fold(_ => mismatch(),identity)
  private def parse(value: Json): Entry = {
    def field[A: Decoder](key: String): A = get[A](value,key)
    val selected=field[Option[String]]("id").map { idText =>
      val id=uuid(idText)
      val revision=field[Int]("revision")
      val indexed=field[Option[Int]]("indexed_revision")
      val published=field[Option[String]]("generation").map(g => ContentView(indexed.getOrElse(mismatch()),Some(uuid(g))))
      val format=published.map { _ =>
        if(!field[Option[String]]("published_format").exists(GenerationRows.formats.contains)) mismatch()
        PassageFormat.ContextAwareProblems
      }
      val head=SessionInfo(ContentView(revision,None),id,field[String]("owner"),revision,indexed,
        Wire.decode(Metadata.codecJson,field[Json]("metadata")),Wire.decode(SourceIdentity.codecJson,field[Json]("source")),
        Completion.parse(field[String]("completion")).getOrElse(mismatch()),field[Boolean]("redacted"))
      val job=field[Option[String]]("job_id").map { jid =>
        JobInfo(uuid(jid),id,revision,JobState.parse(field[String]("job_state")).getOrElse(mismatch()),
          field[Int]("job_attempts"),field[Option[String]]("job_error"),field[Int]("completed_windows"),field[Option[Int]]("total_windows"),
          field[Option[String]]("failure_stage").map(IndexingFailureStage.parse(_).getOrElse(mismatch())))
      }
      val row=ArchiveRow(head,published,None,field[Option[String]]("last_timestamp"),field[Int]("message_count"),field[List[String]]("tag_values"),job,format)
      val (h,p)=(field[Boolean]("head_match"),field[Boolean]("piece_match"))
      Selected(row.copy(matchedView=ManifestArchiveRules.matchedView(row,h,p)),field[Option[String]]("sort_value"),field[String]("score"),h,p)
    }
    Entry(field[Long]("total"),field[Boolean]("more"),selected)
  }
  private def read(source: ReadSources.Query,ranked: Boolean,byClause: Boolean,facts: Facts,clauses: List[ArchiveClause]): Selection = {
    val maximum=if(byClause) query.limit else query.limit+1
    val entries=guard.statement(materialization.selected(c,ReadSources.Selection(source,"page_no NULLS LAST",maximum))(parse))
    val header=entries.headOption.getOrElse(mismatch())
    val rows=entries.flatMap(_.value).take(query.limit)
    val next=Option.when(header.more)(rows.lastOption.getOrElse(mismatch())).map { last =>
      if(byClause) ManifestArchiveRules.clauseCursor(query,reader,ArchiveClauseSession(last.row.head.id,new java.math.BigDecimal(last.score),last.key,Nil))
      else if(ranked) ManifestArchiveRules.listCursor(query,reader,new java.math.BigDecimal(last.score),last.key,last.row.head.id)
      else ArchivePaging.cursor(query,reader,last.key,last.row.head.id,last.row.head.revision)
    }
    val scope=ManifestArchiveRules.countScope(page)
    val result=ArchiveResult(rows.map(_.row),header.total,next,scope,Option.when(scope==ArchiveTextScope.BoundedCandidateSets)(SearchPolicy.candidatesPerLeg),ranked)
    if(page.surface==Surface.Cards) ArchiveSearchPolicy.result(ArchiveSearchResult(result,Nil))
    val words=facts.words.groupBy(_.source)
    val candidates=facts.candidates.groupBy(_.ref.source)
    val positives=ArchiveExpression.positiveTerms(page.parsed).toSet
    val places=rows.flatMap { entry =>
      val id=entry.row.head.id
      val ownWords=words.getOrElse(id.toString,Vector.empty)
      val ownCandidates=candidates.getOrElse(id.toString,Vector.empty)
      def word(w: Word): Address = hydration.address(w.corpus,id,w.version,w.publication,w.hit.ordinal,w.hit.chunkId)
      def candidate(fact: Candidate): Address = {
        val r=fact.ref
        hydration.address(ValueCorpus.Publications,id,r.version,r.publication,r.ordinal,r.chunkId)
      }
      val selected=if(byClause) {
        val headAddresses=if(entry.headMatch) ownWords.filter(_.corpus==ValueCorpus.Heads).map(word) else Vector.empty
        val addresses=ownCandidates.map(f => f -> candidate(f))
        val bindings=hydration.boundAll(headAddresses++addresses.map(_._2))
        val bound=addresses.map((f,a)=>f->bindings(a))
        val pieces=bound.map { (f,b) =>
          val piece=uuid(f.ref.chunkId)
          ArchiveClausePiece(f.index,id,piece,b.tieOrdinal,ManifestArchiveRules.pieceScore(f.ref.score,id,piece),f.ref.matched)
        }.toList
        val pins=bound.map((f,b) => (f.index,uuid(f.ref.chunkId)) -> b).toMap
        val head=ArchiveClauseHead(id,entry.key,if(entry.headMatch) Set(0) else Set.empty,Option.when(entry.headMatch)(ManifestArchiveRules.flatScore))
        ManifestArchiveRules.clausePlaces(clauses,ArchiveClauseMerge.sessions(pieces,List(head)).head,pins)
      } else {
        val positive=ownWords.filter(w => positives(w.index) &&
          (if(w.corpus==ValueCorpus.Heads) entry.headMatch else entry.pieceMatch))
        val wordAddresses=positive.map(w => w.index -> word(w))
        val semanticAddresses=ownCandidates.filter(f => entry.pieceMatch && positives(f.index))
          .map(f => (f.index,f.ref.distance.getOrElse(mismatch()),candidate(f)))
        val bindings=hydration.boundAll(wordAddresses.map(_._2)++semanticAddresses.map(_._3))
        val wordPins=wordAddresses.map((i,a)=>i->bindings(a)).toList
        val semantic=semanticAddresses.map((i,d,a)=>(i,d,bindings(a))).toList
        ManifestArchiveRules.listPlaces(page.parsed,wordPins,semantic)
      }
      ManifestArchiveRules.checkPlaces(entry.row,selected)
      Option.when(selected.nonEmpty)(id -> selected)
    }.toMap
    Selection(result,places)
  }
}
