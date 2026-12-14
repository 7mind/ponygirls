package chronicle

import chronicle.api.*
import chronicle.storage.memory.{ProblemPieceLink,ProblemSourceSpan}
import java.nio.charset.StandardCharsets.UTF_8
import java.util.UUID

/** Explicit synthetic coverage for archive/read fixtures; not an annotation executor. */
object TestPublications {
  /** Stores `chunks` as the claim's current-format publication without the publication validation (no passages, spans
    * or context): stored read-boundary payloads, including deliberately malformed or oversized chunks and tags.
    * A chunk's vector goes where the form of the space of the claim's profile stores it
    * (docs/drafts/20261205-2200-chronicle-distinct-vectors-spec.md, SV.R5, SV.R6, SV.R26). Of the form `piece`: into
    * the rows of the chunk and of its search row. Of the form `text`: under the lock of the claim's owner, as a
    * publication's batch holds it, the vector of the first chunk of each text that the owner has no vector for is
    * stored as the store converts one (StoredVector.Text.unit; the specification's section 17, A14), each chunk
    * has a reference to its owner's vector of its text, and no row of a chunk holds a vector.
    */
  def stored(db: Database,claim: Claim,chunks: List[IndexedChunk]): Unit = db.transaction { c =>
    val generation=UUID.randomUUID()
    val form=StoredVector.ofProfile(c,claim.profile).getOrElse(throw DomainError("test","stored publication fixture profile is not registered"))
    Sql.exec(c,"INSERT INTO ch_generations(id,session_id,revision,profile,passage_format,passage_count,run_id) VALUES(?,?,?,?,'ContextAwareProblems',0,?)",generation,claim.sessionId,claim.revision,claim.profile,claim.runId)
    form match { case text: StoredVector.Text => Sql.exec(c,"SELECT pg_advisory_xact_lock_shared(hashtextextended(?,0))",text.lock(claim.owner)); case StoredVector.Piece => () }
    chunks.zipWithIndex.foreach { (indexed,ordinal) =>
      val chunk=indexed.chunk
      val (value,document,vector)=(Wire.encode(Chunk.codecJson,chunk).noSpaces,s"${chunk.text} ${chunk.summary} ${chunk.tags.mkString(" ")}",indexed.vector.mkString("[",",","]"))
      form match {
        case StoredVector.Piece =>
          Sql.exec(c,"INSERT INTO ch_chunks(id,generation,value,document,embedding,ordinal) VALUES(?,?,?::jsonb,to_tsvector('english',?),?::vector,?)",chunk.id,generation,value,document,vector,ordinal)
        case text: StoredVector.Text =>
          val key=StoredVector.key(chunk.text)
          Sql.exec(c,"INSERT INTO ch_chunks(id,generation,value,document,embedding,ordinal) VALUES(?,?,?::jsonb,to_tsvector('english',?),NULL,?)",chunk.id,generation,value,document,ordinal)
          Sql.exec(c,s"INSERT INTO ${text.vectors}(owner,text_key,embedding) VALUES(?,decode(?,'hex'),?::${text.parameter}) ON CONFLICT(owner,text_key) DO NOTHING",claim.owner,key,text.unit(indexed.vector).mkString("[",",","]"))
          Sql.exec(c,s"INSERT INTO ${text.pieces}(chunk,owner,text_key) VALUES(?,?,decode(?,'hex'))",chunk.id,claim.owner,key)
      }
    }
    chunks.flatMap(_.chunk.tags).distinct.foreach(tag => Sql.exec(c,"INSERT INTO ch_generation_tags(generation,tag) VALUES(?,?)",generation,tag))
    // The search rows of the session's earlier generations go; in a space of the form `text` their chunks' references
    // go with them, as a retirement takes both (SV.R16).
    form match { case text: StoredVector.Text => Sql.exec(c,s"DELETE FROM ${text.pieces} r USING ch_search_chunks s WHERE s.id=r.chunk AND s.session_id=? AND s.generation<>?",claim.sessionId,generation); case StoredVector.Piece => () }
    Sql.exec(c,"DELETE FROM ch_search_chunks WHERE session_id=?",claim.sessionId)
    // A search row has its chunk's ordinal, as the production writer copies it (PassageStorage.writeSearchRows).
    Sql.exec(c,"INSERT INTO ch_search_chunks(id,generation,session_id,revision,profile,document,embedding,ordinal) SELECT ch.id,ch.generation,g.session_id,g.revision,g.profile,ch.document,ch.embedding,ch.ordinal FROM ch_chunks ch JOIN ch_generations g ON g.id=ch.generation WHERE g.id=?",generation)
    Sql.exec(c,"UPDATE ch_sources SET published=? WHERE id=?",generation,claim.sessionId)
    Check(Sql.exec(c,"UPDATE ch_jobs SET state='Complete',error=NULL,failure_stage=NULL,lease_until=NULL WHERE id=? AND state='Running' AND run_id=?",claim.jobId,claim.runId)==1,"test","stored publication fixture job missing")
  }
  def from(claim: Claim,values: List[IndexedChunk]): ProblemsPublication = {
    val messages=claim.messages.decoded
    val source=values.map { indexed =>
      Check(indexed.chunk.spans.size==1,"test","fixture requires one exact source span per retrieval piece")
      val span=indexed.chunk.spans.head
      val position=messages.indexWhere(_.id==span.messageId)
      Check(position>=0,"test","fixture message is absent")
      ProblemPassages.SourceSpan(span.messageId,position,span.start,span.end)
    }
    val chunks=values.map { indexed =>
      indexed.copy(chunk=indexed.chunk.copy(summary=if(indexed.chunk.summary.isEmpty) "synthetic problem" else indexed.chunk.summary))
    }
    val passages=chunks.zip(source).zipWithIndex.map { case ((indexed,span),ordinal) =>
      val id=UUID.nameUUIDFromBytes(s"synthetic-passage:${indexed.chunk.id}".getBytes(UTF_8))
      ProblemPassages.Passage(id,ordinal,indexed.chunk.summary,indexed.chunk.summary,indexed.chunk.tags,span.startPoint,span.endPoint,span.end.toLong-span.start,1L,1L)
    }.toVector
    val context=messages.zipWithIndex.flatMap { (message,position) =>
      var offset=0; val output=Vector.newBuilder[ProblemPassages.SourceSpan]
      source.filter(_.messagePosition==position).sortBy(_.start).foreach { span =>
        Check(span.start>=offset,"test","overlapping fixture coverage")
        if(span.start>offset) output+=ProblemPassages.SourceSpan(message.id,position,offset,span.start)
        offset=span.end
      }
      val end=message.text.getBytes(UTF_8).length
      if(offset<end) output+=ProblemPassages.SourceSpan(message.id,position,offset,end)
      output.result()
    }.toVector
    new ProblemsPublication(chunks,passages,source.zipWithIndex.map((span,i) => ProblemSourceSpan(i,0L,span)).toVector,
      chunks.zip(source).zipWithIndex.map { case ((indexed,span),i) => ProblemPieceLink(indexed.chunk.id,i,span) }.toVector,context)
  }
}
