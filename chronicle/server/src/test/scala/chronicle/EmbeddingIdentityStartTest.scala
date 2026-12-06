package chronicle

import chronicle.api.*
import java.time.Clock
import java.util.UUID
import java.util.concurrent.atomic.{AtomicInteger,AtomicReference}
import ponygirls.retrieval.{AdoptedManifest,Adoption,EmbeddingManifest,ManifestEvent,ManifestSource}
import ponygirls.retrieval.postgres.PostgresManifestLedger
import ponygirls.runtime.StartFailure
import scala.collection.mutable.ListBuffer
import scala.jdk.CollectionConverters.*
import scala.util.Using

/** A start resolves the embedding identity before anything is built from it and records it in the ledger of adopted
  * manifests: Chronicle's own stages (`Main.served`, the commands of `Main.run`) and `PostgresLifecycle.start` on the
  * suite's database, against a loopback embedding service that reports its manifest and stamps its answers. */
abstract class EmbeddingIdentityStartCases(form: SpaceForm) extends munit.FunSuite {
  import IdentityCases.*
  override val munitTimeout: scala.concurrent.duration.Duration = scala.concurrent.duration.DurationInt(5).minutes
  /** A case on the suite's database, its configured embedding space registered in the suite's form. */
  private def scenario(adjust: Config => Config)(run: (Config,PostgresStore,ProviderStub) => Unit): Unit = IdentityCases.scenario(form,adjust)(run)
  /** A case of an archive as a release before the unit left it: its space is of the form `piece`, with vectors in
    * rows and the index over the search rows. */
  private def pieceOnly(name: String)(body: => Unit): Unit = form match { case SpaceForm.Piece => test(name)(body); case SpaceForm.Text => () }
  private def catalog(config: Config): IndexProfileCatalog = IndexProfileCatalog.current(config)
  /** Adapters of the configuration a server resolved, on a pool of their own: the catalogue of `config`. */
  private def under[A](config: Config)(use: (Database,PostgresArchive) => A): A = Using.resource(new Database(config,catalog(config)))(db => use(db,new PostgresArchive(db,config)))
  private def complete(store: PostgresStore,id: UUID): Unit = awaited(s"the job is indexed: ${job(store.db,id)}")(job(store.db,id)._1=="Complete")
  private def total(found: Either[Failure,SearchResult]): Either[(String,String),Int] = found.map(_.total).left.map(failure => (failure.code,failure.message))
  private def manifestLines(lines: List[String]): List[String] = lines.filter(_.startsWith("embedding manifest"))
  private def space(config: Config): String = EmbeddingSpaceDescriptor.from(config.embedding).id

  test("a first start with a reported identity adopts the manifest and registers its space; the server is built with the manifest's identity, and indexing and semantic search work under it; a second start keeps it and changes nothing") {
    scenario(identity) { (fixture,store,stub) =>
      // The service serves another space than the database was started with, of another model, width and prefixes, and
      // no user has a target yet.
      val config=fixture.copy(embedding=fixture.embedding.copy(model="reported-model",revision="reported-"+UUID.randomUUID(),dimensions=5,sendDimensions=true,queryPrefix="q5: ",documentPrefix="d5: "))
      val served=manifest(config)
      stub.serve(served); withoutLedger(store.db)
      val token=readToken(store.db,fixture,"a")
      store.db.transaction { c => Sql.exec(c,"DELETE FROM ch_owner_targets"); Sql.exec(c,"DROP INDEX IF EXISTS ch_search_hnsw_d5") }
      assert(!registered(store.db)._1.contains(served.id))
      // The sessions of the database that hold a transaction open while the start asks its service: none.
      val open=new AtomicInteger(-1)
      stub.beforeManifest = n => if(n==1) open.set(store.db.transaction(c =>
        Sql.one(c,"SELECT count(*) FROM pg_stat_activity WHERE datname=current_database() AND pid<>pg_backend_pid() AND state LIKE 'idle in transaction%'")(_.getInt(1)).get))
      val file=reportedFile(fixture,stub)
      val receipt=serving(file) { server =>
        assertEquals(open.get,0,"the service is asked with no transaction open")
        assertEquals(manifestLines(server.startLines),List(ManifestEvent.Adopted(None,served).line))
        assertEquals(ledger(store.db),List((served.id,"reported",true)))
        assert(registered(store.db)._1.contains(served.id) && registered(store.db)._2.contains(config.profile),"the space and the profile of the manifest are registered")
        assertEquals(store.db.transaction(c => Sql.rows(c,"SELECT DISTINCT profile FROM ch_owner_targets")(_.getString(1))),List(config.profile),"every user's target is the profile of the adopted manifest")
        // The manifest's space had no row: the start registered it in the form text (SV.R1), made its two tables, and
        // asked for no index over the search rows of its dimensions (SV.R21). Before the unit of the stored vectors
        // a start made that index.
        assertEquals(store.db.transaction(c => Sql.one(c,"SELECT concat_ws('|',(SELECT vector_form FROM ch_embedding_spaces WHERE id=?),(SELECT count(*) FROM pg_class WHERE relkind='r' AND relname IN(?,?)),to_regclass('ch_search_hnsw_d5') IS NOT NULL)",
          served.id,StoredVector.Text(served.id,5).vectors,StoredVector.Text(served.id,5).pieces)(_.getString(1))),Some("text|2|f"),"the start made the tables of the manifest's space, and no index over the search rows")
        val receipt=under(config)((_,archive) => archive.ingest("a",Fixtures.snapshot()))
        complete(store,receipt.jobId)
        assertEquals(store.db.transaction(c => Sql.one(c,"SELECT g.profile FROM ch_sources s JOIN ch_generations g ON g.id=s.published WHERE s.id=?",receipt.sessionId)(_.getString(1))),Some(config.profile))
        // The space's stored vectors, each reached through its piece's reference (SV.R5): the search rows hold none.
        val adopted=StoredVector.Text(served.id,5)
        assertEquals(store.db.transaction(c => Sql.rows(c,s"SELECT DISTINCT vector_dims(v.embedding),sc.embedding IS NULL FROM ch_search_chunks sc${adopted.referred("sc.id")}")(r => (r.getInt(1),r.getBoolean(2)))),List((5,true)))
        assertEquals(total(server.search(token,"archive",SearchMode.Semantic)),Right(1))
        assertEquals(total(server.search(token,"archive",SearchMode.Hybrid)),Right(1))
        assertEquals(total(server.search(token,"archive",SearchMode.Lexical)),Right(1))
        // The embedder's requests: the manifest's model, its dimensions sent, its prefixes.
        val requests=stub.embeddingRequests.asScala.toList.map(Wire.parse(_).hcursor)
        assertEquals(requests.map(_.get[String]("model").toOption).distinct,List(Some("reported-model")))
        assertEquals(requests.map(_.get[Int]("dimensions").toOption).distinct,List(Some(5)))
        val inputs=requests.map(_.get[List[String]]("input").toOption.get)
        assert(inputs.head.nonEmpty && inputs.head.forall(_.startsWith("d5: ")),"the indexing batch has the manifest's document prefix")
        assertEquals(inputs.tail,List(List("q5: archive"),List("q5: archive")),"the queries have the manifest's query prefix")
        receipt
      }
      val before=(ledger(store.db),registered(store.db),jobs(store.db),targets(store.db),vectors(store.db))
      serving(file) { server =>
        assertEquals(manifestLines(server.startLines),List(ManifestEvent.Kept(served.id).line))
        assertEquals((ledger(store.db),registered(store.db),jobs(store.db),targets(store.db),vectors(store.db)),before,"nothing is registered anew and no job changes")
        assertEquals(job(store.db,receipt.jobId)._1,"Complete")
        assertEquals(total(server.search(token,"archive",SearchMode.Semantic)),Right(1))
      }
    }
  }
  test("the manifest's deadline bounds a start's wait for its service: a manifest that arrives after it is not taken, and the saved one stays bound") {
    scenario(identity) { (config,store,stub) =>
      // Saved: the fixture's start adopted the declared manifest of this space. The service answers its manifest late.
      assertEquals(ledger(store.db).map(_._1).lastOption,Some(space(config)))
      stub.serve(manifest(config))
      stub.stall = (path,_) => path=="/manifest"
      val deadline=scala.concurrent.duration.DurationInt(300).millis
      assert(stub.stallFor>=deadline*4)
      val rows=ledger(store.db)
      serving(reportedFile(config,stub),EmbeddingIdentity.Watch(scala.concurrent.duration.DurationInt(100).millis,deadline)) { server =>
        assertEquals(manifestLines(server.startLines),List(ManifestEvent.Unverified(space(config),"model-timeout").line))
        assert(stub.manifestCalls.get>=1)
        assertEquals(ledger(store.db),rows)
      }
    }
  }
  test("the switch from a declared identity to a reported one of the same values changes nothing, and with the service unreachable at that start the saved manifest stays bound and the server serves") {
    scenario(identity) { (config,store,stub) =>
      withoutLedger(store.db)
      val token=readToken(store.db,config,"a")
      val stated=EmbeddingManifest(EmbeddingSpaceDescriptor.from(config.embedding),None)
      val first=serving(declaredFile(config)) { server =>
        assertEquals(manifestLines(server.startLines),List(ManifestEvent.Adopted(None,stated).line))
        val receipt=store.postgres.ingest("a",Fixtures.snapshot()); complete(store,receipt.jobId)
        assertEquals(total(server.search(token,"archive",SearchMode.Semantic)),Right(1))
        assertEquals(stub.manifestCalls.get,0,"a declared identity asks its service nothing")
        receipt
      }
      assertEquals(ledger(store.db),List((space(config),"declared",false)))
      val before=(ledger(store.db),registered(store.db),jobs(store.db),targets(store.db),vectors(store.db))
      // The service now reports the manifest of the same seven values, with its details, and stamps its answers.
      val served=manifest(config); assertEquals(served.id,stated.id)
      stub.serve(served)
      val file=reportedFile(config,stub)
      val second=serving(file) { server =>
        assertEquals(manifestLines(server.startLines),List(ManifestEvent.Kept(served.id).line))
        assertEquals((ledger(store.db),registered(store.db),jobs(store.db),targets(store.db),vectors(store.db)),before,"the same space and profile, no target, no job and no vector changed, and nothing adopted")
        assert(stub.manifestCalls.get>=1)
        assertEquals(total(server.search(token,"archive",SearchMode.Semantic)),Right(1))
        // No owner's target is refused: the owner ingests, and the session is indexed under the profile it had.
        val receipt=store.postgres.ingest("a",Fixtures.snapshot()); complete(store,receipt.jobId)
        assertEquals(total(server.search(token,"archive",SearchMode.Semantic)),Right(2))
        receipt
      }
      assertEquals(store.db.transaction(c => Sql.rows(c,"SELECT DISTINCT j.profile FROM ch_jobs j")(_.getString(1))),List(config.profile))
      // The service cannot be asked at the next start (its manifest path answers 503); it still serves the model.
      stub.manifest=None
      val kept=(ledger(store.db),registered(store.db),jobs(store.db),targets(store.db),vectors(store.db))
      serving(file) { server =>
        assertEquals(manifestLines(server.startLines),List(ManifestEvent.Unverified(served.id,"model-http").line))
        assertEquals((ledger(store.db),registered(store.db),jobs(store.db),targets(store.db),vectors(store.db)),kept)
        assertEquals(total(server.search(token,"archive",SearchMode.Semantic)),Right(2))
        assertEquals(total(server.search(token,"archive",SearchMode.Lexical)),Right(2))
        // Unverified is no hold: the lanes claim and index.
        val receipt=store.postgres.ingest("a",Fixtures.snapshot()); complete(store,receipt.jobId)
        assertEquals(total(server.search(token,"archive",SearchMode.Semantic)),Right(3))
      }
      // Back to the declared block: its start reads the ledger as a reported one's does, and keeps the saved manifest.
      serving(declaredFile(config)) { server =>
        assertEquals(manifestLines(server.startLines),List(ManifestEvent.Kept(stated.id).line))
        assertEquals((ledger(store.db),registered(store.db),targets(store.db)),(kept._1,kept._2,kept._4))
        assertEquals(total(server.search(token,"archive",SearchMode.Semantic)),Right(3))
      }
      assertEquals(List(first,second).map(receipt => job(store.db,receipt.jobId)._1),List("Complete","Complete"))
    }
  }
  test("a start after the service's manifest changed adopts it and retargets the owners of its annotation identity: their targets move, the start tells the record of the retargeting, and until the job that it queued has run what is published stays, word search answers and semantic and hybrid search are refused with the change's progress; then their Activity reads and ingest are answered, a retry of the earlier profile's job is refused, the published session is queued under the adopted manifest's profile and the worker embeds it again, after which semantic search answers; a rebuild stays the owner's") {
    scenario(identity) { (config,store,stub) =>
      withoutLedger(store.db)
      val earlier=manifest(config); stub.serve(earlier)
      val file=reportedFile(config,stub)
      val token=readToken(store.db,config,"a")
      val receipt=serving(file) { server =>
        val receipt=store.postgres.ingest("a",Fixtures.snapshot()); complete(store,receipt.jobId)
        assertEquals(total(server.search(token,"archive",SearchMode.Semantic)),Right(1))
        receipt
      }
      val next=revised(config,"changed-"+UUID.randomUUID()); val changed=manifest(next)
      stub.serve(changed)
      def owners(): List[(String,Long)] = store.db.transaction(c => Sql.rows(c,"SELECT profile,epoch FROM ch_owner_targets ORDER BY owner")(r => (r.getString(1),r.getLong(2))))
      val kept=owners()
      assertEquals(kept.map(_._1).distinct,List(config.profile))
      val annotated=stub.chatCalls.get
      assert(annotated>0,"the session was annotated under the earlier profile")
      /** The generation that the session publishes, with its profile. */
      def publication(): Option[(UUID,String)] = store.db.transaction(c => Sql.one(c,"SELECT g.id,g.profile FROM ch_sources s JOIN ch_generations g ON g.id=s.published WHERE s.id=?",receipt.sessionId)(r => (r.getObject(1,classOf[UUID]),r.getString(2))))
      val published=(publication(),vectors(store.db))
      assertEquals(published._1.map(_._2),Some(config.profile))
      // The start that retargets is of a process without workers: no lane claims the job that it queues, so what the
      // start left is read before that job has run.
      standby(file) { server =>
        // U7.R8: the adoption's line, no line of owners left behind, and the line of the retargeting's record: three
        // owners moved, and the one published session queued to be embedded again.
        assertEquals(manifestLines(server.startLines),List(ManifestEvent.Adopted(Some(earlier.id),changed).line))
        assertEquals(server.startLines.filter(_.startsWith("embedding space last changed")),List(EmbeddingSpaceCases.changeLine(store.db,next,1,3,0,1,0,0,0)))
        assertEquals(ledger(store.db),List((earlier.id,"reported",true),(changed.id,"reported",true)))
        assert(registered(store.db)._1.contains(changed.id) && registered(store.db)._2.contains(next.profile))
        // U7.R1, U7.R3: every owner targets the adopted manifest's profile, at its next epoch.
        assertEquals(owners(),kept.map((_,epoch) => (next.profile,epoch+1)))
        // U7.R6: the start wrote nothing else. The session publishes the generation of the earlier profile that it
        // published, every stored vector is as it was, and word search answers; semantic and hybrid search are
        // refused while the session is to be embedded again, with the progress for its owner (U7.R19, U7.R22).
        val queued=store.db.transaction(c => Sql.one(c,"SELECT j.id FROM ch_jobs j WHERE j.session_id=? AND j.profile=?",receipt.sessionId,next.profile)(_.getObject(1,classOf[UUID]))).getOrElse(fail("no job under the adopted manifest's profile"))
        assertEquals((publication(),vectors(store.db)),published,"what is published stays")
        assertEquals(total(server.search(token,"archive",SearchMode.Lexical)),Right(1))
        List(SearchMode.Semantic,SearchMode.Hybrid).foreach { mode =>
          assertEquals(total(server.search(token,"archive",mode)),Left(("embedding-change","semantic and hybrid search are refused while the archive is embedded again after a change of the embedding model: 0 of 1 sessions that you can read are embedded; word search is not affected")),mode.toString)
        }
        assertEquals((server.claims.get,job(store.db,queued)),(0,("Queued",0,None,None)),"the job under the adopted manifest's profile has not run")
      }
      serving(file) { server =>
        def refused(work: => Any): (String,String) = { val error=intercept[DomainError](work); (error.code,error.detail) }
        under(next) { (db,archive) =>
          // U7.R5: the session published under the earlier profile has a job under the adopted one, which the worker
          // runs: the session is embedded again and published under the adopted manifest's profile.
          val again=db.transaction(c => Sql.one(c,"SELECT j.id FROM ch_jobs j WHERE j.session_id=? AND j.profile=?",receipt.sessionId,next.profile)(_.getObject(1,classOf[UUID]))).getOrElse(fail("no job under the adopted manifest's profile"))
          complete(store,again)
          assertEquals(db.transaction(c => Sql.one(c,"SELECT g.profile FROM ch_sources s JOIN ch_generations g ON g.id=s.published WHERE s.id=?",receipt.sessionId)(_.getString(1))),Some(next.profile))
          // U7.R13: it took the decision that the earlier publication was built from, and asked the annotation model nothing.
          assertEquals(stub.chatCalls.get,annotated,"no annotation request for the session that is embedded again")
          List(SearchMode.Semantic,SearchMode.Hybrid,SearchMode.Lexical).foreach(mode => assertEquals(total(server.search(token,"archive",mode)),Right(1),mode.toString))
          // The owners' Activity reads and ingest are answered (b's session is none that a's token reads); a retry of
          // the earlier profile's job is refused, since it is no job of the owner's target (U7.R4); a switch's preview
          // finds the owner on the deployment's profile.
          assertEquals(new PostgresActivity(db,Clock.systemUTC()).jobs("a",ActivityJobsQuery(None,ActivityJobScope.Current,"",ActivityJobSort.JobId,SortDirection.Asc,None,20)).jobs.map(_.profile).distinct,List(next.profile))
          assertEquals(archive.ingest("b",Fixtures.snapshot()).revision,1)
          assertEquals(refused(archive.retry("a",receipt.jobId)),("conflict","job superseded by the target model profile"))
          val selection=db.transaction(c => OwnerProfileSwitch.preview(c,"a",catalog(next)))
          assertEquals((selection.currentProfile,selection.targetProfile),(next.profile,next.profile))
          assertEquals(job(store.db,receipt.jobId)._1,"Complete","the earlier profile's job is as it was")
          // A rebuild stays the owner's: the worker indexes the session again under the adopted manifest.
          Fixtures.rebuild(db,"a")
          val rebuilt=db.transaction(c => Sql.one(c,"SELECT j.id FROM ch_jobs j WHERE j.session_id=? AND j.profile=?",receipt.sessionId,next.profile)(_.getObject(1,classOf[UUID])).get)
          complete(store,rebuilt)
          assertEquals(total(server.search(token,"archive",SearchMode.Semantic)),Right(1))
          archive.ingest("a",Fixtures.snapshot())
        }
      }
    }
  }
  test("nothing saved and the service unreachable: the start fails with its one line, model-identity-unknown, before anything is written") {
    scenario(identity) { (config,store,stub) =>
      val unknown="""chronicle failure stage=identity code=model-identity-unknown error=DomainError message="model-identity-unknown""""
      written(json(config,reported(config,stub.manifestUrl))) { path =>
        // A database without a ledger table, and one whose ledger is empty.
        List[() => Unit](() => withoutLedger(store.db),() => { store.db.initialize(); store.db.transaction(c => Sql.exec(c,"DELETE FROM ch_embedding_manifests")); () }).foreach { arrange =>
          arrange()
          val before=(registered(store.db),targets(store.db),store.db.transaction(c => Sql.one(c,"SELECT to_regclass('ch_embedding_manifests') IS NOT NULL")(_.getBoolean(1)).get))
          List("serve","serve-standby","migrate","reseed-claim-order").foreach { name =>
            assertEquals(command(name,path),(1,"",List(unknown)),name)
          }
          assertEquals((registered(store.db),targets(store.db),store.db.transaction(c => Sql.one(c,"SELECT to_regclass('ch_embedding_manifests') IS NOT NULL")(_.getBoolean(1)).get)),before)
        }
        // An answer that is no manifest is a service that could not be asked, too.
        stub.manifest=Some("""{"format":"embedding-manifest-v1"}""")
        assertEquals(command("migrate",path),(1,"",List(unknown)))
        // A manifest without details is none that a service reports.
        stub.manifest=Some(EmbeddingManifest(EmbeddingSpaceDescriptor.from(config.embedding),None).json.noSpaces)
        assertEquals(command("migrate",path),(1,"",List(unknown)))
        assert(stub.manifestCalls.get>=10)
      }
    }
  }
  test("a configuration that cannot be used fails the start as a configuration failure, whatever is saved: an unreadable credential in the stage identity, a manifest URL of another origin where the file is read") {
    scenario(identity) { (config,store,stub) =>
      stub.serve(manifest(config))
      // Something is saved: the fixture's start adopted the declared manifest.
      assertEquals(ledger(store.db).map(_._1).lastOption,Some(space(config)))
      val missing=config.copy(embedding=config.embedding.copy(credentialFile=config.embedding.credentialFile+".missing"))
      written(json(missing,reported(missing,stub.manifestUrl))) { path =>
        assertEquals(command("migrate",path),(1,"",List("""chronicle failure stage=identity code=config error=DomainError message="model credential file unavailable"""")))
      }
      written(json(config,reported(config,"http://127.0.0.1:1/manifest"))) { path =>
        List("serve","migrate").foreach { name =>
          assertEquals(command(name,path),(1,"",List("""chronicle failure stage=config code=config error=DomainError message="the manifest URL is not of the embedding operation's origin"""")),name)
        }
      }
      written(json(config,reported(config,stub.manifestUrl).mapObject(_.add("model",io.circe.Json.fromString("m"))))) { path =>
        assertEquals(command("serve",path),(1,"",List(s"""chronicle failure stage=config code=config error=DomainError message="${EmbeddingBlock.both}"""")))
      }
    }
  }
  test("migrate resolves a reported identity as a serving start does and reports the decision among its lines; reseed-claim-order resolves it and settles nothing") {
    scenario(identity) { (config,store,stub) =>
      withoutLedger(store.db)
      val served=manifest(config); stub.serve(served)
      written(json(config,reported(config,stub.manifestUrl))) { path =>
        assertEquals(command("migrate",path),(0,"",List("chronicle claim order start fill rows=0","chronicle "+ManifestEvent.Adopted(None,served).line)))
        assertEquals(ledger(store.db),List((served.id,"reported",true)))
        assertEquals(command("migrate",path),(0,"",List("chronicle claim order start fill rows=0","chronicle "+ManifestEvent.Kept(served.id).line)))
        assertEquals(command("reseed-claim-order",path),(0,"claim order reseed rows=0 bulk=0 fresh=0\n",Nil))
        // The service reports another manifest: a migration adopts it and retargets the three owners, and its last line
        // is of the record of that retargeting (U7.R8); no owner is left on another space.
        val moved=revised(config,"migrated-"+UUID.randomUUID()); val changed=manifest(moved); stub.serve(changed)
        assertEquals(command("reseed-claim-order",path),(0,"claim order reseed rows=0 bulk=0 fresh=0\n",Nil))
        assertEquals(ledger(store.db),List((served.id,"reported",true)),"a reseed is no start: it adopts nothing")
        val adopting=command("migrate",path)
        def retargeted: String = "chronicle "+EmbeddingSpaceCases.changeLine(store.db,moved,1,3,0,0,0,0,0)
        assertEquals(adopting,(0,"",List("chronicle claim order start fill rows=0","chronicle "+ManifestEvent.Adopted(Some(served.id),changed).line,retargeted)))
        assertEquals(ledger(store.db),List((served.id,"reported",true),(changed.id,"reported",true)))
        // The service cannot be asked: the saved manifest is the identity, unverified, and nothing is written. The
        // start tells the record of the latest retargeting again.
        stub.manifest=None
        assertEquals(command("migrate",path),(0,"",List("chronicle claim order start fill rows=0","chronicle "+ManifestEvent.Unverified(changed.id,"model-http").line,retargeted)))
        assertEquals(ledger(store.db).size,2)
        assertEquals(store.spaceChanges.size,1,"one retargeting is on record")
      }
    }
  }
  test("a start records its decision only while the ledger still holds the adoption it was made on: after another start's adoption meanwhile it fails conflict and leaves the ledger and the profiles as they were, and the next start decides on what it finds") {
    scenario(identity) { (config,store,stub) =>
      val (b,c)=(revised(config,"b-"+UUID.randomUUID()),revised(config,"c-"+UUID.randomUUID()))
      val (ma,mb,mc)=(manifest(config),manifest(b),manifest(c))
      def saved(): Option[AdoptedManifest] = store.db.transaction(EmbeddingLedger.saved)
      /** What a process tells its start that read `read` and whose service answered the manifest of `of`. */
      def answered(of: Config,read: Option[AdoptedManifest]): EmbeddingResolution = EmbeddingResolution(read,Adoption.decide(read,Right(manifest(of))),ManifestSource.Reported)
      /** What a process tells its start that read `read` and could not ask its service: it is built under what it read. */
      def unasked(read: Option[AdoptedManifest],code: String): EmbeddingResolution = EmbeddingResolution(read,Adoption.decide(read,Left(code)),ManifestSource.Reported)
      /** A start of a process built under `of` and told `resolution`: what it told of the ledger, or its failure. */
      def start(of: Config,resolution: EmbeddingResolution): Either[(String,String),List[String]] = Using.resource(new Database(of,catalog(of))) { db =>
        val told=ListBuffer.empty[String]
        try { new PostgresLifecycle(db,of,resolution,line => { told+=line; () }).start(ArchiveDeclaration.of(of,catalog(of)),_ => ()); Right(told.toList) }
        catch { case error: DomainError => Left((error.code,error.detail)) }
      }
      def state() = (ledger(store.db),registered(store.db),targets(store.db),jobs(store.db),store.db.transaction(x => Sql.one(x,"SELECT to_regclass('ch_search_hnsw_d3') IS NOT NULL")(_.getBoolean(1))))
      val conflict="""chronicle failure stage=migrate code=conflict error=DomainError message="conflict""""
      withoutLedger(store.db)
      // Without another start in between, a decision is recorded as it was made: an adoption is written, a kept and an
      // unverified manifest write nothing.
      assertEquals(start(config,answered(config,saved())),Right(List(ManifestEvent.Adopted(None,ma).line)))
      assertEquals(start(config,answered(config,saved())),Right(List(ManifestEvent.Kept(ma.id).line)))
      assertEquals(start(config,unasked(saved(),"model-transport")),Right(List(ManifestEvent.Unverified(ma.id,"model-transport").line)))
      assertEquals(ledger(store.db).map(_._1),List(ma.id))
      // Through the server's own stages: `migrate` reads A and asks its service, which reports B; while it asks, another
      // process's start adopts C. The start of `migrate` fails in its stage, and nothing of it exists.
      stub.serve(mb)
      val asked=new AtomicInteger(0); val other=new AtomicReference[Either[(String,String),List[String]]](Right(Nil))
      stub.beforeManifest = _ => if(asked.incrementAndGet()==1) other.set(start(c,answered(c,saved())))
      written(json(config,reported(config,stub.manifestUrl))) { path =>
        assert(!registered(store.db)._1.contains(mb.id))
        assertEquals(command("migrate",path),(1,"",List(conflict)))
        assertEquals(other.get.map(_.head),Right(ManifestEvent.Adopted(Some(ma.id),mc).line),"the other process's start adopted while the service was asked")
        assertEquals(ledger(store.db).map(_._1),List(ma.id,mc.id),"the ledger is as the other start left it")
        assert(!registered(store.db)._1.contains(mb.id) && !registered(store.db)._2.contains(b.profile),"the space and the profile of the failed start's manifest are not registered")
        // The next start decides on what it finds: C is saved, and the service reports B. It retargets the owners, whom
        // the other process's start had moved to C's profile, and its last line is of that record (U7.R8).
        val decided=command("migrate",path)
        assertEquals(decided,(0,"",List("chronicle claim order start fill rows=0","chronicle "+ManifestEvent.Adopted(Some(mc.id),mb).line,"chronicle "+EmbeddingSpaceCases.changeLine(store.db,b,1,3,0,0,0,0,0))))
        assertEquals(ledger(store.db).map(_._1),List(ma.id,mc.id,mb.id))
        assert(registered(store.db)._1.contains(mb.id) && registered(store.db)._2.contains(b.profile))
      }
      // Whatever a process decided on an adoption that was replaced since, its start fails the same way: an unverified
      // manifest is not adopted again after another start replaced it, and neither is another one adopted or kept.
      val read=saved()
      assertEquals(read.map(_.manifest.id),Some(mb.id))
      assertEquals(start(c,answered(c,read)).map(_.head),Right(ManifestEvent.Adopted(Some(mb.id),mc).line))
      store.db.transaction(x => Sql.exec(x,"DROP INDEX IF EXISTS ch_search_hnsw_d3"))
      val before=state()
      List[(String,Config,EmbeddingResolution)](
        ("unverified",b,unasked(read,"model-transport")),
        ("kept",b,answered(b,read)),
        ("adopting another manifest",config,answered(config,read)),
        ("adopting the manifest the other start adopted",c,answered(c,read)),
        ("declared",config,EmbeddingResolution.declared(config,read))).foreach { (name,of,resolution) =>
        val refused=start(of,resolution)
        assertEquals(refused.left.map(_._1),Left("conflict"),name)
        assertEquals(Main.failureLine(StartFailure.StageFailure("migrate",None,DomainError(refused.left.toOption.get._1,refused.left.toOption.get._2))),conflict)
        assertEquals(state(),before,name)
      }
      assertEquals(before._5,Some(false),"a failed start made no index either")
      // The next start decides on what it finds, and a declared identity is decided and recorded the same way.
      // A start that succeeds tells the record of the latest retargeting after its decision (U7.R8): here the one of the
      // start that adopted C, and then the one of the start that adopts A again.
      assertEquals(start(c,unasked(saved(),"model-timeout")),Right(List(ManifestEvent.Unverified(mc.id,"model-timeout").line,EmbeddingSpaceCases.changeLine(store.db,c,1,3,0,0,0,0,0))))
      val declared=EmbeddingResolution.declared(config,saved())
      assertEquals(start(config,declared).map(_.head),Right(ManifestEvent.Adopted(Some(mc.id),declared.manifest).line))
      assertEquals(start(config,EmbeddingResolution.declared(config,saved())),Right(List(ManifestEvent.Kept(ma.id).line,EmbeddingSpaceCases.changeLine(store.db,config,1,3,0,0,0,0,0))))
      assertEquals(ledger(store.db).last,(ma.id,"declared",false))
      // A start told another identity than its configuration's is a wiring fault, before anything is read.
      assertEquals(start(config,answered(b,saved())).left.map(_._1),Left("internal"))
    }
  }
  test("the saved adoption is read where the start makes its relations: an archive in a schema of its own, behind which the search path has another archive's ledger, begins with none and keeps its own") {
    scenario(identity) { (config,store,stub) =>
      // The suite's archive, in the first schema of its path, has adopted a manifest.
      val other=revised(config,"other-"+UUID.randomUUID())
      Using.resource(new Database(other,catalog(other)))(_.initialize())
      assertEquals(store.db.transaction(EmbeddingLedger.saved).map(_.manifest.id),Some(manifest(other).id))
      val schema="embedding_identity_"+UUID.randomUUID().toString.replace("-","")
      store.db.transaction(c => Sql.exec(c,s"CREATE SCHEMA $schema"))
      try {
        val scoped=config.copy(jdbcUrl=config.jdbcUrl+(if(config.jdbcUrl.contains("?")) "&" else "?")+"currentSchema="+schema+",public")
        // The fixture's database, whose connections have the path (a production URL has no parameters; a role's search
        // path gives the same there). The process's configuration is the suite's.
        Using.resource(Fixtures.database(scoped,catalog(config))) { db =>
          def told(resolution: EmbeddingResolution): List[String] = { val lines=ListBuffer.empty[String]; new PostgresLifecycle(db,config,resolution,line => { lines+=line; () }).start(ArchiveDeclaration.of(config,catalog(config)),_ => ()); lines.toList }
          assertEquals(db.transaction(c => Sql.one(c,"SELECT to_regclass('ch_embedding_manifests') IS NOT NULL")(_.getBoolean(1))),Some(true),"the other archive's ledger is on the path")
          assertEquals(db.transaction(EmbeddingLedger.saved),None)
          val own=manifest(config)
          assertEquals(told(EmbeddingResolution.declared(config,db.transaction(EmbeddingLedger.saved))).head,ManifestEvent.Adopted(None,own).line)
          assertEquals(db.transaction(EmbeddingLedger.saved).map(_.manifest.id),Some(own.id))
          assertEquals(told(EmbeddingResolution.declared(config,db.transaction(EmbeddingLedger.saved))),List(ManifestEvent.Kept(own.id).line))
          // A fixture's start reads the same way.
          db.initialize()
          assertEquals(ledger(db),List((own.id,"declared",false)))
        }
        assertEquals(store.db.transaction(EmbeddingLedger.saved).map(_.manifest.id),Some(manifest(other).id),"the other archive's ledger is as it was")
      } finally { store.db.transaction(c => Sql.exec(c,s"DROP SCHEMA $schema CASCADE")); () }
    }
  }
  test("the ledger is found in a schema whose name needs quoting: the saved adoption is read in a schema with an upper-case letter in its name, a schema of the folded name beside it or not, and the second decision keeps") {
    // The ledger's own part of two starts. A whole start in such a schema is refused before its ledger, by the lookup
    // of migration 034 (`current_schema()::regnamespace`), which is not this unit's.
    scenario(identity) { (config,store,stub) =>
      val schema="Tenant_"+UUID.randomUUID().toString.replace("-","")
      def quoted(name: String): String = "\""+name+"\""
      store.db.transaction(c => Sql.exec(c,"CREATE SCHEMA "+quoted(schema)))
      try {
        // The path names the schema as SQL writes such a name, in double quotes (%22 in a URL's parameter).
        val scoped=config.copy(jdbcUrl=config.jdbcUrl+(if(config.jdbcUrl.contains("?")) "&" else "?")+"currentSchema=%22"+schema+"%22,public")
        Using.resource(Fixtures.database(scoped,catalog(config))) { db =>
          assertEquals(db.transaction(c => Sql.one(c,"SELECT current_schema()")(_.getString(1))),Some(schema))
          val own=EmbeddingManifest(EmbeddingSpaceDescriptor.from(config.embedding),None)
          def decided(): EmbeddingResolution = EmbeddingResolution.declared(config,db.transaction(EmbeddingLedger.saved))
          // Before migration 037 made the table there: none saved, whatever the later schema of the path holds.
          assertEquals(store.db.transaction(EmbeddingLedger.saved).map(_.manifest.id),Some(own.id))
          assertEquals(db.transaction(EmbeddingLedger.saved),None)
          db.transaction(c => Sql.exec(c,PostgresManifestLedger.definition(EmbeddingLedger.table)))
          val first=decided(); assertEquals(first.decision,Adoption.Adopted(own,None))
          db.transaction(c => EmbeddingLedger.record(c,first))
          assertEquals(db.transaction(EmbeddingLedger.saved).map(_.manifest.id),Some(own.id))
          val second=decided(); assertEquals(second.decision,Adoption.Kept(own))
          db.transaction(c => EmbeddingLedger.record(c,second))
          assertEquals(db.transaction(c => Sql.one(c,"SELECT n.nspname FROM pg_class r JOIN pg_namespace n ON n.oid=r.relnamespace WHERE r.oid='ch_embedding_manifests'::regclass")(_.getString(1))),Some(schema))
          // With a schema of the folded name beside it, which a cast of the name to a namespace would find instead.
          store.db.transaction(c => Sql.exec(c,"CREATE SCHEMA "+quoted(schema.toLowerCase(java.util.Locale.ROOT))))
          val third=decided(); assertEquals(third.decision,Adoption.Kept(own))
          db.transaction(c => EmbeddingLedger.record(c,third))
          assertEquals(ledger(db),List((own.id,"declared",false)))
        }
      } finally { store.db.transaction { c => Sql.exec(c,"DROP SCHEMA "+quoted(schema)+" CASCADE"); Sql.exec(c,"DROP SCHEMA IF EXISTS "+quoted(schema.toLowerCase(java.util.Locale.ROOT))+" CASCADE") }; () }
    }
  }
  /** A published archive as the release before the ledger left it (the state of every deployment before this release:
    * profiles and a space registered, the owners' targets, a published generation with its vectors, and no table
    * `ch_embedding_manifests`), started directly with a declared block or with a reported one whose manifest states
    * the same seven values. */
  private def startedOnAPublishedArchive(reportedBlock: Boolean): Unit = scenario(identity) { (config,store,stub) =>
    val stated=EmbeddingManifest(EmbeddingSpaceDescriptor.from(config.embedding),None); val served=manifest(config)
    assertEquals(served.id,stated.id)
    val token=readToken(store.db,config,"a")
    serving(declaredFile(config)) { server =>
      val receipt=store.postgres.ingest("a",Fixtures.snapshot()); complete(store,receipt.jobId)
      assertEquals(total(server.search(token,"archive",SearchMode.Semantic)),Right(1))
    }
    withoutLedger(store.db)
    def ledgerTable(): Option[Boolean] = store.db.transaction(c => Sql.one(c,"SELECT to_regclass('ch_embedding_manifests') IS NOT NULL")(_.getBoolean(1)))
    def migrated(): Option[Int] = store.db.transaction(c => Sql.one(c,"SELECT count(*) FROM ch_schema_migrations WHERE version=37")(_.getInt(1)))
    assertEquals((ledgerTable(),migrated()),(Some(false),Some(0)))
    val before=archived(store.db)
    // The state the case is about: something of each kind is there.
    assert(List("profiles","spaces","targets","generations","jobs","vectors").forall(before(_).nonEmpty),before.toString)
    assert(before("published").exists(!_.endsWith(" none")) && before("vector index").exists(_.startsWith(s"ch_search_hnsw_d${config.embedding.dimensions} ")),before.toString)
    assert(registered(store.db)._1.contains(stated.id) && registered(store.db)._2.contains(config.profile))
    stub.serve(served)
    val (file,adopted,row)=if(reportedBlock) (reportedFile(config,stub),served,(served.id,"reported",true)) else (declaredFile(config),stated,(stated.id,"declared",false))
    serving(file) { server =>
      assertEquals(manifestLines(server.startLines),List(ManifestEvent.Adopted(None,adopted).line),"one adoption, and no owner left on another space")
      before.keys.toList.sorted.foreach(part => assertEquals(archived(store.db)(part),before(part),part))
      assertEquals(ledger(store.db),List(row))
      assertEquals(total(server.search(token,"archive",SearchMode.Semantic)),Right(1))
      assertEquals(stub.manifestCalls.get>0,reportedBlock)
    }
    before.keys.toList.sorted.foreach(part => assertEquals(archived(store.db)(part),before(part),part))
    assertEquals((ledger(store.db),ledgerTable(),migrated()),(List(row),Some(true),Some(1)))
  }
  pieceOnly("a published archive of the release before the ledger, started with today's declared block: the profiles, the spaces, the targets, the published generation, the jobs, the vectors and the vector index are as they were, and the ledger holds one adoption of the archive's embedding space") {
    startedOnAPublishedArchive(reportedBlock=false)
  }
  pieceOnly("a published archive of the release before the ledger, started directly with a reported block whose manifest states the same seven values: the same rows, the same vector index, no job, and one adoption of that id") {
    startedOnAPublishedArchive(reportedBlock=true)
  }
  test("a model without a document prefix: a reported manifest whose document prefix is empty is adopted, and its space verifies where ingest and semantic search verify it") {
    scenario(config => config.copy(embedding=config.embedding.copy(documentPrefix=""))) { (config,store,stub) =>
      withoutLedger(store.db)
      val served=manifest(config)
      assertEquals((served.space.queryPrefix,served.space.documentPrefix),("query: ",""))
      stub.serve(served)
      val token=readToken(store.db,config,"a")
      serving(reportedFile(config,stub)) { server =>
        assertEquals(manifestLines(server.startLines),List(ManifestEvent.Adopted(None,served).line))
        assertEquals(ledger(store.db),List((served.id,"reported",true)))
        val inputs=stub.embeddingRequests.size
        // Ingest verifies the owner's target space, the worker embeds the passages as they are, and search verifies it.
        val receipt=store.postgres.ingest("a",Fixtures.snapshot()); complete(store,receipt.jobId)
        assertEquals(total(server.search(token,"archive",SearchMode.Semantic)),Right(1))
        assertEquals(total(server.search(token,"archive",SearchMode.Hybrid)),Right(1))
        val sent=stub.embeddingRequests.asScala.toList.drop(inputs).flatMap(body => Wire.parse(body).hcursor.get[List[String]]("input").toOption.get)
        assert(sent.exists(_.startsWith("query: ")) && sent.exists(!_.startsWith("query: ")) && !sent.exists(_.startsWith("passage: ")),sent.map(_.take(24)).toString)
      }
    }
  }
  test("a start's decision is recorded in a read-committed transaction: a connection of another isolation level is refused before anything is read, and nothing is written") {
    scenario(identity) { (config,store,stub) =>
      val b=manifest(revised(config,"b-"+UUID.randomUUID()))
      val saved=store.db.transaction(EmbeddingLedger.saved)
      val resolution=EmbeddingResolution(saved,Adoption.decide(saved,Right(b)),ManifestSource.Reported)
      assertEquals(resolution.decision,Adoption.Adopted(b,saved.map(_.manifest)))
      val before=ledger(store.db)
      List(java.sql.Connection.TRANSACTION_REPEATABLE_READ,java.sql.Connection.TRANSACTION_SERIALIZABLE).foreach { level =>
        val refused=intercept[DomainError](store.db.transaction { c => c.setTransactionIsolation(level); EmbeddingLedger.record(c,resolution) })
        assertEquals((refused.code,refused.detail),("internal","the ledger of embedding manifests is recorded in a read-committed transaction"),level.toString)
        assertEquals(ledger(store.db),before,level.toString)
      }
      // At the level of a start's transaction the same decision is recorded.
      store.db.transaction(c => EmbeddingLedger.record(c,resolution))
      assertEquals(ledger(store.db).map(_._1),before.map(_._1):+b.id)
    }
  }
  test("a start runs at READ COMMITTED whatever the default level of its connections is: with a default of repeatable read, and of read uncommitted, it starts and records its adoption, and the pool's next borrower has the default again") {
    scenario(identity) { (config,store,stub) =>
      val own=EmbeddingManifest(EmbeddingSpaceDescriptor.from(config.embedding),None)
      List("repeatable read","read uncommitted").foreach { level =>
        withoutLedger(store.db)
        // The default of a session, as a role's or a database's setting gives it: a start-up option of the connection.
        val scoped=config.copy(jdbcUrl=config.jdbcUrl+(if(config.jdbcUrl.contains("?")) "&" else "?")+"options=-c%20default_transaction_isolation="+level.replace(" ","%5C%20"))
        Using.resource(Fixtures.database(scoped,catalog(config))) { db =>
          def borrowed(): Option[String] = db.transaction(c => Sql.one(c,"SHOW transaction_isolation")(_.getString(1)))
          assertEquals(borrowed(),Some(level),"the default level of this pool's connections")
          val told=ListBuffer.empty[String]
          new PostgresLifecycle(db,config,EmbeddingResolution.declared(config,db.transaction(EmbeddingLedger.saved)),line => { told+=line; () }).start(ArchiveDeclaration.of(config,catalog(config)),_ => ())
          assertEquals(told.toList,List(ManifestEvent.Adopted(None,own).line),level)
          assertEquals(ledger(db),List((own.id,"declared",false)),level)
          assertEquals(borrowed(),Some(level),"the level the start set does not reach the pool's next borrower")
          // A fixture's start is the same start, and keeps.
          db.initialize()
          assertEquals(ledger(db),List((own.id,"declared",false)),level)
        }
      }
    }
  }
}
final class EmbeddingIdentityStartTest extends EmbeddingIdentityStartCases(SpaceForm.Text)
final class EmbeddingIdentityStartPieceTest extends EmbeddingIdentityStartCases(SpaceForm.Piece)
