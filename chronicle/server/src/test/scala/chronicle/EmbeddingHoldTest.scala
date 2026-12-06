package chronicle

import chronicle.api.*
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import ponygirls.retrieval.ManifestEvent

/** A serving server whose embedding service changes under it: Chronicle's own embedding request passes the guard of
  * the bound identity. The server is `Main.served` on the suite's database, with one indexing lane, against the
  * loopback service; the lanes' claims and the service's embedding requests are counted. */
final class EmbeddingHoldTest extends munit.FunSuite {
  import IdentityCases.*
  override val munitTimeout: scala.concurrent.duration.Duration = scala.concurrent.duration.DurationInt(5).minutes
  /** One lane: a job that fails is claimed again by the lane that ran it, and by no other meanwhile. */
  private val oneLane: Config => Config = config => config.copy(indexing=config.indexing.copy(annotationSessions=1))
  private def total(found: Either[Failure,SearchResult]): Either[(String,String),Int] = found.map(_.total).left.map(failure => (failure.code,failure.message))
  private def complete(store: PostgresStore,id: UUID): Unit = awaited(s"the job is indexed: ${job(store.db,id)}")(job(store.db,id)._1=="Complete")
  private val held=Left(("embedding-held","semantic and hybrid search are held: the embedding service reports another model than the index was built with; word search is not affected"))
  private val stampRefused=Left(("unavailable","semantic and hybrid search failed: an answer of the embedding service does not carry the stamp of the model the index was built with; word search is not affected"))

  test("while the service reports another manifest: no embedding request for indexing or for a query, no claim and no job change, the job in flight charged once, semantic and hybrid search answered embedding-held, lexical search and stored vectors untouched; the service back, both work again without a restart") {
    scenario(oneLane) { (config,store,stub) =>
      withoutLedger(store.db)
      val bound=manifest(config); val other=manifest(revised(config,"other-"+UUID.randomUUID()))
      stub.serve(bound)
      val token=readToken(store.db,config,"a")
      serving(reportedFile(config,stub)) { server =>
        val first=store.postgres.ingest("a",Fixtures.snapshot()); complete(store,first.jobId)
        assertEquals(total(server.search(token,"archive",SearchMode.Semantic)),Right(1))
        // An idle lane claims again and again: the count is of the lanes' own claims.
        val idling=server.claims.get; awaited("an idle lane keeps claiming")(server.claims.get>idling)
        val changedLine=ManifestEvent.Changed(bound.id,other).line
        // The service changes while a job is in flight: during the annotation call of its attempt. The call is
        // answered once the binding has learned of the change, so that what follows is the hold's and no race.
        val flipped=new AtomicBoolean(false)
        stub.beforeChat = _ => if(flipped.compareAndSet(false,true)) { stub.serve(other); awaited("the binding learns that its service reports another manifest")(server.lines.contains(changedLine)) }
        val (requests,published)=(stub.embeddingCalls.get,vectors(store.db))
        val second=store.postgres.ingest("a",Fixtures.snapshot())
        awaited(s"the attempt in flight fails for the hold: ${job(store.db,second.jobId)}")(job(store.db,second.jobId)._3.nonEmpty)
        assertEquals(job(store.db,second.jobId),("Queued",1,Some("model-identity"),Some("Embedding")),"the job in flight when the hold began is charged once, as a model failure at its stage is")
        assertEquals(server.lines.count(_==changedLine),1,"the transition is logged once")
        // The hold. The one lane was in that job's attempt when the hold began, so every question it asks before a
        // claim from now on is answered `held`: two such answers are two of its iterations, and neither claimed.
        val (claims,rows,answers)=(server.claims.get,jobs(store.db),server.heldAnswers.get)
        awaited("the lane asks twice while the binding holds")(server.heldAnswers.get>=answers+2)
        assertEquals(server.claims.get,claims,"no claim is made while the binding holds")
        assertEquals(jobs(store.db),rows,"no job changes while the binding holds")
        assertEquals(job(store.db,second.jobId),("Queued",1,Some("model-identity"),Some("Embedding")))
        List(SearchMode.Semantic,SearchMode.Hybrid).foreach(mode => assertEquals(total(server.search(token,"archive",mode)),held,mode.toString))
        assertEquals(total(server.search(token,"archive",SearchMode.Lexical)),Right(1),"lexical search is not affected")
        assertEquals(stub.embeddingCalls.get,requests,"no embedding request reached the service, for the indexing batch or for a query")
        assertEquals(vectors(store.db),published,"stored vectors are untouched")
        assertEquals(ledger(store.db),List((bound.id,"reported",true)),"a hold adopts nothing")
        // The service goes back to the bound manifest: the binding verifies it again, and nothing was lost.
        stub.serve(bound)
        awaited("the binding verifies the bound manifest again")(server.lines.contains(ManifestEvent.Restored(bound.id).line))
        complete(store,second.jobId)
        assertEquals(job(store.db,second.jobId)._2,2,"the job was claimed again once the hold had ended")
        assertEquals(total(server.search(token,"archive",SearchMode.Semantic)),Right(2))
        assert(stub.embeddingCalls.get>requests && server.claims.get>claims)
        assertEquals(vectors(store.db).filter(published.toSet),published,"what was published before the hold is as it was")
      }
    }
  }
  test("an answer that does not carry the bound manifest's stamp gives no vector, for an indexing batch and for a query; outside a hold the refusal is the charged failure it is, the lanes keep claiming, and a search is unavailable with the stamp's sentence, never the hold's") {
    scenario(oneLane) { (config,store,stub) =>
      withoutLedger(store.db)
      val bound=manifest(config); stub.serve(bound)
      val token=readToken(store.db,config,"a")
      serving(reportedFile(config,stub)) { server =>
        val first=store.postgres.ingest("a",Fixtures.snapshot()); complete(store,first.jobId)
        val published=vectors(store.db)
        // The service still reports the bound manifest; its answers lose their stamp, then carry another one.
        List[Option[String]](None,Some(manifest(revised(config,"another")).id)).foreach { stamp =>
          stub.stamp=stamp
          val requests=stub.embeddingCalls.get
          val unstamped=store.postgres.ingest("a",Fixtures.snapshot())
          awaited(s"the job ends failed after its attempts: ${job(store.db,unstamped.jobId)}")(job(store.db,unstamped.jobId)._1=="Failed")
          assertEquals(job(store.db,unstamped.jobId),("Failed",Jobs.attemptLimit,Some("model-identity"),Some("Embedding")),"every attempt is charged, and the lane claimed the job again each time")
          assertEquals(stub.embeddingCalls.get-requests,Jobs.attemptLimit,"each attempt's request reached the service; none of the answers gave a vector")
          assertEquals(vectors(store.db),published,"nothing of the refused answers is stored")
          assertEquals(store.db.transaction(c => Sql.one(c,"SELECT published IS NULL FROM ch_sources WHERE id=?",unstamped.sessionId)(_.getBoolean(1))),Some(true))
          val before=stub.embeddingCalls.get
          List(SearchMode.Semantic,SearchMode.Hybrid).foreach(mode => assertEquals(total(server.search(token,"archive",mode)),stampRefused,mode.toString))
          assertEquals(stub.embeddingCalls.get-before,2,"each query's request reached the service, and its answer was refused")
          assertEquals(total(server.search(token,"archive",SearchMode.Lexical)),Right(1))
        }
        assert(!server.lines.exists(_.startsWith("embedding service reports another manifest")),"the service reports the bound manifest throughout: no hold")
        // Another failure of a query embedding is answered as it was: its own code.
        stub.serve(bound)
        stub.embedding = _ => 500
        assertEquals(server.search(token,"archive",SearchMode.Semantic).left.map(_.code),Left("model-http"))
        stub.embedding = _ => 200
        assertEquals(total(server.search(token,"archive",SearchMode.Semantic)),Right(1))
      }
    }
  }
  test("a service that cannot be asked is no hold: the transition is logged, the lanes claim and index, and search answers") {
    scenario(oneLane) { (config,store,stub) =>
      withoutLedger(store.db)
      val bound=manifest(config); stub.serve(bound)
      val token=readToken(store.db,config,"a")
      serving(reportedFile(config,stub)) { server =>
        // The manifest path answers 503; the embedding operation keeps answering, stamped.
        stub.manifest=None
        awaited("the binding learns that its service cannot be asked")(server.lines.contains(ManifestEvent.Unverified(bound.id,"model-http").line))
        val claims=server.claims.get; awaited("the lanes keep claiming")(server.claims.get>claims)
        assertEquals(server.heldAnswers.get,0,"no lane was told that embedding is held")
        val receipt=store.postgres.ingest("a",Fixtures.snapshot()); complete(store,receipt.jobId)
        assertEquals(job(store.db,receipt.jobId)._2,1)
        assertEquals(total(server.search(token,"archive",SearchMode.Semantic)),Right(1))
        stub.serve(bound)
        awaited("the binding verifies the bound manifest again")(server.lines.contains(ManifestEvent.Restored(bound.id).line))
        assertEquals(server.lines.count(_==ManifestEvent.Unverified(bound.id,"model-http").line),1)
      }
    }
  }
  test("a process that serves without workers holds too: while the service reports another manifest its semantic and hybrid searches are answered embedding-held, its lexical search answers and it sends no embedding request; another process's start adopts that manifest beside it, and its answers stay as they are until it is started again") {
    scenario(oneLane) { (config,store,stub) =>
      withoutLedger(store.db)
      val bound=manifest(config); val next=revised(config,"other-"+UUID.randomUUID()); val other=manifest(next)
      stub.serve(bound)
      val token=readToken(store.db,config,"a")
      val file=reportedFile(config,stub)
      def manifestLines(server: Running): List[String] = server.startLines.filter(_.startsWith("embedding manifest"))
      // A process with workers indexes the archive; the process of the case has none.
      serving(file) { _ => val first=store.postgres.ingest("a",Fixtures.snapshot()); complete(store,first.jobId) }
      val published=vectors(store.db)
      standby(file) { server =>
        assertEquals(manifestLines(server),List(ManifestEvent.Kept(bound.id).line))
        assertEquals(total(server.search(token,"archive",SearchMode.Semantic)),Right(1))
        stub.serve(other)
        awaited("the binding learns that its service reports another manifest")(server.lines.contains(ManifestEvent.Changed(bound.id,other).line))
        val requests=stub.embeddingCalls.get
        def answersOfTheHold(): Unit = {
          List(SearchMode.Semantic,SearchMode.Hybrid).foreach(mode => assertEquals(total(server.search(token,"archive",mode)),held,mode.toString))
          assertEquals(total(server.search(token,"archive",SearchMode.Lexical)),Right(1),"lexical search is not affected")
          assertEquals(stub.embeddingCalls.get,requests,"no embedding request reached the service")
        }
        answersOfTheHold()
        // Another process's start beside it adopts the manifest the service reports now.
        assertEquals(startedBeside(next).head,ManifestEvent.Adopted(Some(bound.id),other).line)
        assertEquals(ledger(store.db).map(_._1),List(bound.id,other.id))
        assert(registered(store.db)._1.contains(other.id) && registered(store.db)._2.contains(next.profile))
        // The process stays bound to the manifest it was started under: its answers are as they were.
        answersOfTheHold()
        assertEquals(server.lines.count(_==ManifestEvent.Changed(bound.id,other).line),1)
        assertEquals(server.claims.get,0,"a process without workers claims nothing")
        assertEquals(vectors(store.db),published,"stored vectors are untouched")
      }
      // Started again, it is bound to the adopted manifest: no hold. The start beside it queued the published session to
      // be embedded again, and no worker has run that job: the refusal is the change's, with its progress (U7.R22).
      standby(file) { server =>
        assertEquals(manifestLines(server),List(ManifestEvent.Kept(other.id).line))
        List(SearchMode.Semantic,SearchMode.Hybrid).foreach { mode =>
          assertEquals(total(server.search(token,"archive",mode)),Left(("embedding-change","semantic and hybrid search are refused while the archive is embedded again after a change of the embedding model: 0 of 1 sessions that you can read are embedded; word search is not affected")),mode.toString)
        }
        assertEquals(total(server.search(token,"archive",SearchMode.Lexical)),Right(1))
        assert(!server.lines.exists(_.startsWith("embedding service reports another manifest")),"the restarted process holds nothing")
      }
    }
  }
}
