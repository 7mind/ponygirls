package chronicle

import cats.effect.IO
import cats.effect.unsafe.implicits.global
import java.nio.charset.StandardCharsets.UTF_8
import java.util.{Base64,UUID}


final class PostgresSearchVerifyTest extends SearchVerifyContract(PostgresPiecesPreparationFixture) {
  import PiecesPreparationContract.{Owner,request,rows}
  import PiecesCarryFixture.OrdinaryVector

  test("a verifier page is server-enforced read only and an ingest and publication commit while it is open") {
    val config=PiecesCarryFixture.config
    PostgresAdapter.database(config) { store =>
      val db=store.db
      val resolution=EmbeddingResolution.declared(config,db.transaction(EmbeddingLedger.saved))
      val lane=new PostgresSearchVerify(db,new SearchFill(db,resolution,SearchFill.Retries,SearchFill.RetryPause))
      val refused=intercept[StorageFailure] {
        db.searchUnits.readForFill { (c,_,_) => Sql.exec(c,"UPDATE ch_sources SET revision=revision") }
      }
      assertEquals(refused.state,Some("25006"))

      val initial=request(1,None,0)
      val before=store.postgres.ingest(Owner,initial)
      val original=store.postgres.claim(Set(config.profile),ClaimScope.Owner(Owner),300).get
      assert(store.postgres.publishProblems(original,rows(original,2,OrdinaryVector)))
      val generation=store.postgres.session(Owner,before.sessionId).view.generationId
      assertEquals(store.postgres.ingest(Owner,request(2,Some(initial.source),1)).sessionId,before.sessionId)
      val claim=store.postgres.claim(Set(config.profile),ClaimScope.Owner(Owner),300).get
      assertEquals(claim.sessionId,before.sessionId)
      val ingested=lane.read { at =>
        val first=at.sources(None)
        assertEquals(first.map(_.id),List(before.sessionId))
        assert(at.expected(first.head).expected.isInstanceOf[PiecesFill.Expected.Install])
        assertEquals(first.head.published,generation)
        SearchVerify.Namespace.values.foreach { ns =>
          assert(at.index(ns).manifestHead(before.sessionId.toString).nonEmpty)
          assert(at.index(ns).manifestRecords(None,1).exists(_.source==before.sessionId.toString))
        }
        // These transactions have returned while the verifier's PostgreSQL snapshot is still open.
        val writer=store.opened()
        assert(writer.publishProblems(claim,rows(claim,2,OrdinaryVector)))
        val second=writer.ingest(Owner,request(1,None,0))
        assertEquals(at.sources(None),first)
        assert(at.expected(first.head).expected.isInstanceOf[PiecesFill.Expected.Install])
        second.sessionId
      }
      lane.read { at =>
        assertEquals(at.sources(None).map(_.id).toSet,Set(before.sessionId,ingested))
        val current=at.source(before.sessionId).get
        assert(at.expected(current).expected.isInstanceOf[PiecesFill.Expected.Install])
        assertNotEquals(current.published,generation)
      }
    }
  }

  test("the command exits nonzero for refused preflight or a finding, and always prints final counts") {
    SearchFillFixture.fixture { f =>
      val content=IdentityCases.json(f.config,IdentityCases.declared(f.config))
      def command(name: String,extra: List[String]) = IdentityCases.written(content)(path => IdentityCases.command((name::path::extra)*))
      def finalLine(output: String) = output.linesIterator.toList.last
      val (invalid,invalidOut,invalidErr)=command("search-verify",List("unexpected"))
      assertEquals(invalid,1)
      assert(invalidErr.exists(_.contains("code=invalid")),invalidErr.mkString("\n"))
      assert(finalLine(invalidOut).contains("completed=false"))
      val row=f.store.postgres.ingest(Owner,request(1,None,0))
      val (clean,cleanOut,cleanErr)=command("search-verify",List("pieces"))
      assertEquals(clean,0,cleanErr.mkString("\n"))
      assert(finalLine(cleanOut).contains("completed=true"))
      f.drop(row.sessionId)
      val (dirty,dirtyOut,dirtyErr)=command("search-verify",Nil)
      assertEquals(dirty,1,dirtyErr.mkString("\n"))
      assert(dirtyOut.contains(s"search-verify head-missing session=${row.sessionId}"))
      assert(finalLine(dirtyOut).contains("head-missing=1"))
      assertEquals(f.pins(row.sessionId)._1,None)

      val marker=f.db.transaction(c => Sql.one(c,"DELETE FROM ch_schema_migrations WHERE version=(SELECT max(version) FROM ch_schema_migrations) RETURNING version")(_.getInt(1)).get)
      try {
        val (fillStatus,_,fillErr)=command("search-fill",Nil)
        val (verifyStatus,out,err)=command("search-verify",Nil)
        assertEquals(verifyStatus,fillStatus)
        assertEquals(verifyStatus,1)
        assert(fillErr.exists(_.contains("code=migration-required")),fillErr.mkString("\n"))
        assert(err.exists(_.contains("code=migration-required")),err.mkString("\n"))
        assert(finalLine(out).contains("completed=false"))
      } finally f.db.transaction(c => Sql.exec(c,"INSERT INTO ch_schema_migrations VALUES(?)",marker))
    }
  }

  test("a tombstone with an installed pieces head is wrong even with a dead incarnation") {
    SearchFillFixture.fixture { f =>
      val offered=request(1,None,0)
      val id=f.store.postgres.ingest(Owner,offered).sessionId
      f.purge(Owner,id)
      f.db.searchUnits.write((_,pieces,_) => HeadDualWrite.install(pieces,Owner,id,1,offered,None))
      val namespace=Base64.getUrlEncoder.withoutPadding.encodeToString(SessionProjection.piecesNamespace.getBytes(UTF_8))
      assertEquals(f.db.transaction(c => Sql.exec(c,"UPDATE pony_retrieval_mf_lives SET live=false WHERE namespace=?",namespace)),1)
      val contents=IdentityCases.json(f.config,IdentityCases.declared(f.config))
      val (exit,out,err)=IdentityCases.written(contents)(path => IdentityCases.command("search-verify",path))
      assertEquals(exit,1,err.mkString("\n"))
      assert(out.contains(s"search-verify pieces-unexpected session=$id reason=tombstone"),out)
      assert(out.linesIterator.toList.last.contains("tombstone-live=0"))
    }
  }

  test("a misbound stored seek key is refused by the existing walk and is never a clean run") {
    SearchFillFixture.fixture { f =>
      val offered=request(1,None,0)
      val id=f.store.postgres.ingest(Owner,offered).sessionId
      f.db.searchUnits.write((_,pieces,_) => HeadDualWrite.install(pieces,Owner,id,1,offered,None))
      val namespace=Base64.getUrlEncoder.withoutPadding.encodeToString(SessionProjection.piecesNamespace.getBytes(UTF_8))
      assertEquals(f.db.transaction(c => Sql.exec(c,"UPDATE pony_retrieval_mf_heads SET raw_source=convert_to('!','UTF8') WHERE namespace=?",namespace)),1)
      val resolution=EmbeddingResolution.declared(f.config,f.db.transaction(EmbeddingLedger.saved))
      val lane=new PostgresSearchVerify(f.db,new SearchFill(f.db,resolution,SearchFill.Retries,SearchFill.RetryPause))
      val refusal=intercept[ponygirls.retrieval.RetrievalError] {
        SearchVerify.reporting(_ => ())(new SearchVerify(lane,IO.unit).run(false,_)).unsafeRunSync()
      }
      assertEquals((refusal.code,refusal.reason),("unavailable",Some(ponygirls.retrieval.UnavailableReason.Incomplete)))
    }
  }

  test("a missing middle Chronicle slot is confirmed as pieces-content") {
    val config=PiecesCarryFixture.config
    PostgresAdapter.database(config,SpaceForm.Piece) { store =>
      val id=store.postgres.ingest(Owner,request(3,None,0)).sessionId
      val claim=store.postgres.claim(Set(config.profile),ClaimScope.Owner(Owner),300).get
      assert(store.postgres.publishProblems(claim,rows(claim,2,OrdinaryVector)))
      val generation=store.postgres.session(Owner,id).view.generationId.get
      assertEquals(store.db.transaction(c => Sql.exec(c,"DELETE FROM ch_chunks WHERE generation=? AND ordinal=1",generation)),1)
      val contents=IdentityCases.json(config,IdentityCases.declared(config))
      val (exit,out,err)=IdentityCases.written(contents)(path => IdentityCases.command("search-verify",path,"pieces"))
      assertEquals(exit,1,err.mkString("\n"))
      assert(out.contains(s"search-verify pieces-content session=$id slot=1"),out)
    }
  }

  private def flatPublication(store: PostgresStore): (UUID,UUID) = {
    val id=store.postgres.ingest(Owner,request(3,None,0)).sessionId
    val claim=store.postgres.claim(Set(store.config.profile),ClaimScope.Owner(Owner),300).get
    assert(store.postgres.publishProblems(claim,rows(claim,2,OrdinaryVector)))
    val generation=store.postgres.session(Owner,id).view.generationId.get
    store.db.transaction { c =>
      assertEquals(Sql.exec(c,"DELETE FROM ch_generation_lineage WHERE generation=?",generation),1)
      assertEquals(Sql.exec(c,"UPDATE ch_generations SET lineage=NULL,lineage_version=NULL WHERE id=?",generation),1)
    }
    (id,generation)
  }

  test("a missing first slot in a flat publication is confirmed as pieces-content") {
    val config=PiecesCarryFixture.config
    PostgresAdapter.database(config,SpaceForm.Piece) { store =>
      val (id,generation)=flatPublication(store)
      assertEquals(store.db.transaction(c => Sql.exec(c,"DELETE FROM ch_chunks WHERE generation=? AND ordinal=0",generation)),1)
      val contents=IdentityCases.json(config,IdentityCases.declared(config))
      val (exit,out,err)=IdentityCases.written(contents)(path => IdentityCases.command("search-verify",path,"pieces"))
      assertEquals(exit,1,err.mkString("\n"))
      assert(out.contains(s"search-verify pieces-content session=$id slot=0"),out)
    }
  }

  test("restoring the final flat slot between content looks counts as moving") {
    val config=PiecesCarryFixture.config
    PostgresAdapter.database(config,SpaceForm.Piece) { store =>
      val (_,generation)=flatPublication(store)
      val slot=2
      val (chunk,ranking)=store.db.transaction { c =>
        val saved=Sql.one(c,"""SELECT to_jsonb(ch)::text,to_jsonb(r)::text FROM ch_chunks ch JOIN ch_search_chunks r USING(id)
          WHERE ch.generation=? AND ch.ordinal=?""",generation,slot)(r => (r.getString(1),r.getString(2))).get
        assertEquals(Sql.exec(c,"DELETE FROM ch_chunks WHERE generation=? AND ordinal=?",generation,slot),1)
        saved
      }
      val db=store.db
      val resolution=EmbeddingResolution.declared(config,db.transaction(EmbeddingLedger.saved))
      val lane=new PostgresSearchVerify(db,new SearchFill(db,resolution,SearchFill.Retries,SearchFill.RetryPause))
      var restored=false
      val verifier=new SearchVerify(lane,IO.blocking {
        assert(!restored)
        db.transaction { c =>
          assertEquals(Sql.exec(c,"INSERT INTO ch_chunks SELECT * FROM jsonb_populate_record(NULL::ch_chunks,?::jsonb)",chunk),1)
          assertEquals(Sql.exec(c,"INSERT INTO ch_search_chunks SELECT * FROM jsonb_populate_record(NULL::ch_search_chunks,?::jsonb)",ranking),1)
        }
        restored=true
      })
      val lines=scala.collection.mutable.ListBuffer.empty[String]
      val clean=SearchVerify.reporting(line => { lines+=line; () })(verifier.run(true,_)).unsafeRunSync()
      assert(restored)
      assert(clean,lines.mkString("\n"))
      assert(lines.last.contains("moving=1"),lines.last)
      assert(lines.last.contains("pieces-content=0"),lines.last)
    }
  }

  for((name,missing) <- List(
    "live epoch drift and a missing archive slot report both receipt-mismatch and pieces-content" -> Some(1),
    "live epoch drift alone reports receipt-mismatch" -> None
  )) test(name) {
    val config=PiecesCarryFixture.config
    PostgresAdapter.database(config,SpaceForm.Piece) { store =>
      val (id,generation)=flatPublication(store)
      val encoding=Base64.getUrlEncoder.withoutPadding
      val namespace=encoding.encodeToString(SessionProjection.piecesNamespace.getBytes(UTF_8))
      val source=encoding.encodeToString(id.toString.getBytes(UTF_8))
      store.db.transaction { c =>
        assertEquals(Sql.exec(c,"UPDATE pony_retrieval_mf_lives SET epoch=epoch+1 WHERE namespace=? AND source_id=? AND live",namespace,source),1)
        missing.foreach(slot => assertEquals(Sql.exec(c,"DELETE FROM ch_chunks WHERE generation=? AND ordinal=?",generation,slot),1))
      }
      val contents=IdentityCases.json(config,IdentityCases.declared(config))
      val (exit,out,err)=IdentityCases.written(contents)(path => IdentityCases.command("search-verify",path,"pieces"))
      assertEquals(exit,1,err.mkString("\n"))
      val lines=out.linesIterator.toList
      val findings=lines.init
      assertEquals(findings.size,1+missing.size,out)
      assert(findings.exists(_.startsWith(s"search-verify receipt-mismatch session=$id ")),out)
      missing.foreach(slot => assert(findings.contains(s"search-verify pieces-content session=$id slot=$slot"),out))
      assert(lines.last.contains("retained-installations=0"),out)
    }
  }

}
