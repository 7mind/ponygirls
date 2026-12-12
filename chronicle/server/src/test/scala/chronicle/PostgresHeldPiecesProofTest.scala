package chronicle

import java.util.UUID
import HeldPiecesProof.*
import Outcome.*

final class PostgresHeldPiecesProofTest extends HeldPiecesProofContract(PostgresPiecesPreparationFixture) {
  private def db(a: SessionArchive)=a.asInstanceOf[PostgresArchive].db
  def store(a: SessionArchive): HeldPiecesWork.Store = new PostgresHeldPiecesProof(db(a))
  def ties(a: SessionArchive,generation: UUID) = {
    db(a).transaction { c => Sql.exec(c,"UPDATE ch_search_chunks SET ordinal=CASE ordinal WHEN 1 THEN NULL WHEN 2 THEN 31 ELSE ordinal END WHERE generation=?",generation) }
    Vector(Some(0),None,Some(31),Some(3))
  }
  def change(a: SessionArchive,session: UUID,generation: UUID,piece: UUID,damage: String): () => Unit = {
    val t=StoredVector.Text(EmbeddingSpaceDescriptor.from(config.embedding).id,config.embedding.dimensions)
    val original=IndexProfileCatalog.current(config).preferred
    val target=if(damage!="missing-disabled-target") None else db(a).transaction(c => Sql.one(c,
      "SELECT profile,epoch FROM ch_owner_targets WHERE owner=?",PiecesPreparationContract.Owner)(r => OwnerTarget(r.getString(1),r.getLong(2))))
    db(a).transaction { c => damage match {
      case "missing-disabled-target" => Sql.exec(c,"DELETE FROM ch_owner_targets WHERE owner=?",PiecesPreparationContract.Owner)
      case "missing-posting" => Sql.exec(c,"DELETE FROM ch_search_chunks WHERE id=?",piece)
      case "foreign-reference" => Sql.exec(c,s"UPDATE ${t.pieces} dest SET text_key=(SELECT src.text_key FROM ${t.pieces} src WHERE src.chunk<>? AND src.text_key<>dest.text_key LIMIT 1) WHERE dest.chunk=?",piece,piece)
      case "foreign-owner" =>
        Sql.exec(c,s"INSERT INTO ${t.vectors} SELECT 'another-owner',v.text_key,v.embedding FROM ${t.vectors} v JOIN ${t.pieces} p USING(owner,text_key) WHERE p.chunk=?",piece)
        Sql.exec(c,s"UPDATE ${t.pieces} SET owner='another-owner' WHERE chunk=?",piece)
      case "missing-vector" => Sql.exec(c,s"DELETE FROM ${t.pieces} WHERE chunk=?",piece)
      case "missing-profile" => Sql.exec(c,"DELETE FROM ch_index_profiles WHERE profile=?",config.profile)
      case "wrong-descriptor" => Sql.exec(c,"UPDATE ch_index_profiles SET descriptor='[]'::jsonb WHERE profile=?",config.profile)
    }}
    () => db(a).transaction { c => damage match {
      case "missing-disabled-target" => target.foreach(t => Sql.exec(c,"INSERT INTO ch_owner_targets(owner,profile,epoch) VALUES(?,?,?)",PiecesPreparationContract.Owner,t.profile,t.epoch))
      case "missing-profile" | "wrong-descriptor" =>
        Sql.exec(c,"UPDATE ch_index_profiles SET descriptor=?::jsonb WHERE profile=?",original.descriptor.noSpaces,original.profile); IndexProfiles.register(c,original)
      case "missing-vector" | "foreign-owner" | "foreign-reference" =>
        Sql.exec(c,s"""INSERT INTO ${t.pieces}(chunk,owner,text_key) SELECT id,?,sha256(convert_to(value->>'text','UTF8')) FROM ch_chunks WHERE id=?
          ON CONFLICT(chunk) DO UPDATE SET owner=excluded.owner,text_key=excluded.text_key""",PiecesPreparationContract.Owner,piece)
      case _ => ()
    }; () }
  }
  def replaceRevisionBinding(a: SessionArchive,id: UUID,rev: Int,replacement: UUID): Unit = db(a).transaction { c =>
    // Owned corruption fixture: replace just the otherwise immutable column; the trigger state is
    // restored in the same transaction. No data or authority is supplied to the producer.
    Sql.exec(c,"ALTER TABLE ch_revisions DISABLE TRIGGER ch_immutable_revision")
    assertEquals(Sql.exec(c,"UPDATE ch_revisions SET binding_id=? WHERE session_id=? AND revision=?",replacement,id,rev),1)
    Sql.exec(c,"ALTER TABLE ch_revisions ENABLE TRIGGER ch_immutable_revision"); ()
  }
  test("a published unactivated lineage root reads flat membership and its generation tags") { scenario(4,SpaceForm.Piece) { (_,h,a,p) =>
    db(a).transaction { c =>
      Sql.exec(c,"UPDATE ch_generations SET lineage_version=NULL WHERE id=? AND lineage=id",h.generation)
      Sql.exec(c,"UPDATE ch_lineage_segments SET since=NULL WHERE lineage=?",h.generation)
      Sql.exec(c,"DELETE FROM ch_lineage_tags WHERE lineage=?",h.generation)
    }
    val ranks=ties(a,h.generation); val s=proof(p,h.id,1); assertEquals(s.binding.source.lineage,None)
    val pieces=(0 until 4).flatMap(at => p.withSeal(s)(_.pieces(at,1))).toVector
    assertEquals(pieces.map(_.chunk.id),h.chunks.map(_.id.toString)); assertEquals(pieces.map(_.ordinal),ranks.map(ponygirls.retrieval.HeldOrdinal.Legacy(_)))
    assert(p.withSeal(s)(_.attributes(None,32)).contains(SessionProjection.Keys.publishedTag.pair("tag1")))
  }}
  test("a versionless child is not an unactivated flat root") { withChild { (_,line,a,p) =>
    val gen=line.key.candidate
    db(a).transaction(c => Sql.exec(c,"UPDATE ch_generations SET lineage_version=NULL WHERE id=?",gen))
    assertEquals(finish(p,line.session,1),Omitted(line.session,gen,Reason.Lineage))
  }}
  for(boundary <- List("prefix","seal")) test(s"loss of just the published parent invalidates the $boundary") { withChild { (f,line,a,p) =>
    val id=line.session; val gen=line.key.candidate; val real=store(a); create(f,id)
    def move(): Unit = db(a).transaction(c => assertEquals(Sql.exec(c,"UPDATE ch_generation_lineage SET parent=NULL WHERE generation=? AND parent IS NOT NULL",gen),1))
    if(boundary=="prefix") {
      val mark=prefix(p,real,id); val before=real.unit(id,false)(_.checkpoint()); move()
      assertEquals(p.advance(mark,1),Stale); assertEquals(real.unit(id,false)(_.checkpoint()),before)
    } else {
      val s=proof(p,id,1); p.withSeal(s) { read =>
        assert(read.verify(ponygirls.retrieval.HeldAccess.Import(s.request))); move(); assert(!read.verify(ponygirls.retrieval.HeldAccess.Import(s.request)))
      }; stale(p.withSeal(s)(_ => ()))
    }
  }}
  for(foreign <- List(false,true)) test(if(foreign) "a child-labelled posting of an unrelated storage slot is not authenticated"
      else "a child posting at an inherited slot is additional legacy content, not an ignored row") { withChild { (_,line,a,p) =>
    val gen=line.key.candidate; val extra=UUID.randomUUID()
    db(a).transaction { c =>
      // In the second shape even scanning the child's physical chunks would miss this extra search row.
      assertEquals(Sql.exec(c,"""INSERT INTO ch_chunks(id,generation,value,embedding,ordinal)
        SELECT ?,CASE WHEN ? THEN generation ELSE ? END,jsonb_set(value,'{id}',to_jsonb(?::text)),embedding,? FROM ch_chunks
        WHERE generation=(SELECT parent FROM ch_generation_lineage WHERE generation=?) AND ordinal=0""",extra,foreign,gen,extra.toString,if(foreign) 99 else 0,gen),1)
      assertEquals(Sql.exec(c,"""INSERT INTO ch_search_chunks(id,generation,session_id,revision,profile,embedding,ordinal)
        SELECT ch.id,g.id,g.session_id,g.revision,g.profile,ch.embedding,0 FROM ch_chunks ch CROSS JOIN ch_generations g WHERE g.id=? AND ch.id=?""",gen,extra),1)
    }
    assertEquals(finish(p,line.session,1),Omitted(line.session,gen,Reason.Posting))
  }}
  test("a pre-lineage flat root proves its own slots, generated tags and nullable posting") { scenario(4,SpaceForm.Piece) { (_,h,a,p) =>
    db(a).transaction { c =>
      Sql.exec(c,"DELETE FROM ch_lineage_segments WHERE lineage=?",h.generation)
      Sql.exec(c,"DELETE FROM ch_lineage_tags WHERE lineage=?",h.generation)
      Sql.exec(c,"DELETE FROM ch_generation_lineage WHERE generation=?",h.generation)
      Sql.exec(c,"UPDATE ch_generations SET lineage=NULL,lineage_version=NULL WHERE id=?",h.generation)
    }
    val ordinals=ties(a,h.generation); val s=proof(p,h.id,1); assertEquals(s.binding.source.lineage,None)
    val pieces=(0 until 4).flatMap(at => p.withSeal(s)(_.pieces(at,1))).toVector
    assertEquals(pieces.map(_.chunk.id),h.chunks.map(_.id.toString)); assertEquals(pieces.map(_.ordinal),ordinals.map(ponygirls.retrieval.HeldOrdinal.Legacy(_)))
    assert(p.withSeal(s)(_.attributes(None,32)).contains(SessionProjection.Keys.publishedTag.pair("tag1")))
  }}
  test("deleting the flat root's last slot cannot make a shorter apparently complete publication") { scenario(3,SpaceForm.Piece) { (_,h,a,p) =>
    db(a).transaction { c =>
      Sql.exec(c,"DELETE FROM ch_lineage_segments WHERE lineage=?",h.generation)
      Sql.exec(c,"DELETE FROM ch_generation_lineage WHERE generation=?",h.generation)
      Sql.exec(c,"UPDATE ch_generations SET lineage=NULL,lineage_version=NULL WHERE id=?",h.generation)
      Sql.exec(c,"DELETE FROM ch_chunks WHERE id=?",h.chunks.last.id)
    }
    assertEquals(finish(p,h.id,1),Omitted(h.id,h.generation,Reason.Coverage))
  }}
  test("the PostgreSQL vector type refuses a nonfinite stored component") { scenario(1,SpaceForm.Piece) { (_,h,a,_) =>
    val failure=intercept[StorageFailure](db(a).transaction(c => Sql.exec(c,"UPDATE ch_chunks SET embedding='[NaN,0,1]'::vector WHERE id=?",h.chunks.head.id)))
    assertEquals(StorageFailure.state(failure),Some("22000"))
  }}
  for((damage,why) <- List("wrong-source" -> Reason.Posting,"wrong-posting-profile" -> Reason.Posting,"hole" -> Reason.Coverage,"duplicate-slot" -> Reason.Coverage,
    "duplicate-id" -> Reason.Identity,"future-closed" -> Reason.Lineage,"future-open" -> Reason.Lineage,"overlap" -> Reason.Coverage,"oversized-singleton" -> Reason.Piece,"number-summary" -> Reason.Piece,"boolean-text" -> Reason.Piece,"malformed-tags" -> Reason.Piece,"malformed-metadata" -> Reason.Attributes,"wrong-width" -> Reason.Vector,"zero" -> Reason.Vector))
    test(s"damaged PostgreSQL evidence: $damage") { scenario(3,SpaceForm.Piece) { (_,h,a,p) =>
      val foreign=Option.when(damage=="wrong-source")(a.ingest(PiecesPreparationContract.Owner,PiecesPreparationContract.request(1,None,0)).sessionId)
      db(a).transaction { c => damage match {
        case "wrong-source" => Sql.exec(c,"UPDATE ch_search_chunks SET session_id=? WHERE id=?",foreign.get,h.chunks.last.id)
        case "wrong-posting-profile" => Sql.exec(c,"UPDATE ch_search_chunks SET profile=? WHERE id=?",next.profile,h.chunks.last.id)
        case "hole" => Sql.exec(c,"DELETE FROM ch_chunks WHERE id=?",h.chunks.last.id)
        case "duplicate-slot" => Sql.exec(c,"UPDATE ch_chunks SET ordinal=0 WHERE id=?",h.chunks.last.id)
        case "duplicate-id" => Sql.exec(c,"UPDATE ch_chunks SET value=jsonb_set(value,'{id}',to_jsonb(?::text)) WHERE id=?",h.chunks.head.id.toString,h.chunks.last.id)
        case "overlap" => Sql.exec(c,"""INSERT INTO ch_lineage_segments(lineage,origin,kind,since,lo_major,lo,hi_major,hi)
          SELECT lineage,origin,kind,since,lo_major,lo,0,1 FROM ch_lineage_segments WHERE lineage=? AND kind='piece'""",h.generation)
        case "malformed-metadata" => Sql.exec(c,"UPDATE ch_revision_info SET metadata='{}'::jsonb WHERE session_id=? AND revision=?",h.id,h.job.revision)
        case "number-summary" => Sql.exec(c,"UPDATE ch_chunks SET value=jsonb_set(value,'{summary}','17'::jsonb) WHERE id=?",h.chunks.last.id)
        case "boolean-text" => Sql.exec(c,"UPDATE ch_chunks SET value=jsonb_set(value,'{text}','false'::jsonb) WHERE id=?",h.chunks.last.id)
        case "malformed-tags" => Sql.exec(c,"UPDATE ch_chunks SET value=jsonb_set(value,'{tags}',to_jsonb(repeat('w',?))) WHERE id=?",1024*1024+1,h.chunks.last.id)
        case "oversized-singleton" => Sql.exec(c,"UPDATE ch_chunks SET value=jsonb_set(value,'{text}',to_jsonb(repeat('w',?))) WHERE id=?",4*1024*1024+1,h.chunks.last.id)
        case "future-closed" => Sql.exec(c,"UPDATE ch_lineage_segments SET until=since+1 WHERE lineage=? AND kind='piece'",h.generation)
        case "future-open" => Sql.exec(c,"UPDATE ch_lineage_segments SET since=since+1 WHERE lineage=? AND kind='piece'",h.generation)
        case _ =>
          val vector=if(damage=="zero") "[0,0,0]" else "[1,2]"
          Sql.exec(c,"UPDATE ch_chunks SET embedding=?::vector WHERE id=?",vector,h.chunks.last.id)
          Sql.exec(c,"UPDATE ch_search_chunks SET embedding=?::vector WHERE id=?",vector,h.chunks.last.id)
      }}
      assertEquals(finish(p,h.id,1),Omitted(h.id,h.generation,why))
    }}
}
