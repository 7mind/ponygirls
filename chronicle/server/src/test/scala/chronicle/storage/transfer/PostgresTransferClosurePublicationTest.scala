package chronicle.storage.transfer

import cats.effect.IO
import cats.effect.unsafe.implicits.global
import chronicle.{Fixtures as PgFixtures, Wire as ProductWire, *}
import chronicle.api.*
import java.sql.Connection
import java.util.UUID

/** Planted faults against a product-built history. Every case builds its own history by the product's worker, mutates
  * stored rows before freeze (the guards refuse writes after it), and judges the refusal by its code. */
final class PostgresTransferClosurePublicationTest extends munit.FunSuite {
  import PostgresTransferFenceFixture.*

  private def run[A](io: IO[A]): A = io.unsafeRunSync()

  private def requestFor(texts: Vector[String], source: SourceIdentity, revision: Int): IngestRequest = {
    val messages = texts.zipWithIndex.map((t,i) => Message(s"m$i",None,"user",t,None,i)).toList
    val raw = messages.map(m => io.circe.Json.obj("id" -> io.circe.Json.fromString(m.id),"text" -> io.circe.Json.fromString(m.text)).noSpaces+"\n").mkString
    PgFixtures.snapshot().copy(source=source,expectedRevision=revision,digest=ProductWire.hash(raw),
      messages=messages,files=List(RawFile("session.jsonl",ProductWire.hash(raw),raw)))
  }
  private val summary = "stems running run repeated"
  private val tags = List("the","running")
  private def scripted: ScriptedAnnotator = new ScriptedAnnotator {
    def annotate(owner: String,window: ProblemPassages.Window,previous: Option[ProblemPassages.Carry]): IO[ProblemPassages.Decision] = IO {
      import ProblemPassages.*
      Decision(window.fragments.zipWithIndex.map { (f,i) =>
        val lo = Point(i,0); val hi = Point(i+1,0)
        if (f.text.startsWith("context ")) Part(lo,hi,false,"",Nil,Kind.Context)
        else Part(lo,hi,false,summary,tags)
      })
    }
  }
  private def embed: Embedder = new Embedder {
    // A distinct direction for each text, so equal text is the only way to share a vector.
    def documents(owner: String,text: List[String]): IO[List[List[Double]]] = IO(text.map(t => List(1.0,(math.abs(t.hashCode)%97)/97.0+0.1,0.5)))
    def query(owner: String,text: String): IO[List[Double]] = IO.raiseError(new AssertionError("unexpected query"))
  }
  // Each version appends to the previous one's messages, which is what makes a publication incremental.
  private def tail(version: Int): Vector[String] = Vector.tabulate(version*2)(i => if (i%2 == 0) s"the running tail $i" else s"context tail $i")

  private final case class History(session: UUID, lineage: UUID, versions: Vector[UUID])

  /** A root and `versions-1` incremental versions of one source, written by the product. */
  private def history(db: Database, config: Config, postgres: PostgresArchive, versions: Int): History = {
    val worker = ModelFixtures.worker(postgres,scripted,embed,config,logstage.IzLogger())
    val source = PgFixtures.snapshot().source
    val contents = Vector.tabulate(76)(i => if (i%2 == 1) s"context $i" else s"the running $i")
    val root = postgres.ingest("a",requestFor(contents,source,0)); assert(run(worker.once))
    (1 until versions).foreach { v =>
      postgres.ingest("a",requestFor(contents ++ tail(v),source,v)); assert(run(worker.once))
    }
    val dump = db.transaction(c => Sql.rows(c,"SELECT id,lineage,lineage_version,retired,revision FROM ch_generations ORDER BY revision,lineage_version")(r => (r.getString(1).take(4),Option(r.getString(2)).map(_.take(4)),r.getObject(3),r.getBoolean(4),r.getInt(5))))
    assertEquals(db.transaction(c => int(c,"SELECT count(DISTINCT lineage)::int FROM ch_generations")),1,dump.toString)
    val ids = db.transaction(c => Sql.rows(c,"SELECT id FROM ch_generations WHERE lineage IS NOT NULL ORDER BY lineage_version")(r => r.getObject(1,classOf[UUID]))).toVector
    assertEquals(ids.size,versions)
    History(root.sessionId,ids.head,ids)
  }

  private var observed = ""
  private var held = -1L
  private def verdict(db: Database): Either[Refusal,Unit] = {
    val fence = current(db)
    val frozen = run(fence.freeze(request()))
    run(PostgresTransferClosurePublication.check(fence,frozen,None).attempt) match {
      case Left(failure: TransferFailure) => observed = failure.toString; Left(failure.code)
      case Left(other) => throw other
      case Right(evidence) => held = evidence.largestStartsHeld; Right(())
    }
  }
  private def refuses(code: Refusal, versions: Int = 3)(plant: (Connection,History) => Unit): Unit = owned { f =>
    f.db.initialize()
    val h = history(f.db,f.config,new PostgresArchive(f.db,f.config),versions)
    f.db.transaction(c => plant(c,h))
    assertEquals(verdict(f.db),Left(code),observed)
  }
  private def int(c: Connection, sql: String, args: Sql.Param*): Int = Sql.one(c,sql,args*)(_.getInt(1)).get
  private def id(c: Connection, sql: String, args: Sql.Param*): UUID = Sql.one(c,sql,args*)(_.getObject(1,classOf[UUID])).get
  private def text(c: Connection): StoredVector.Text = Sql.one(c,"SELECT id,(descriptor->>3)::integer FROM ch_embedding_spaces WHERE vector_form='text'")(r =>
    StoredVector.Text(r.getString(1),r.getInt(2))).get

  test("a healthy carried history of three versions closes") {
    owned { f =>
      f.db.initialize()
      history(f.db,f.config,new PostgresArchive(f.db,f.config),3)
      assertEquals(verdict(f.db),Right(()),observed)
      val passages = f.db.transaction(c => int(c,"SELECT max(passage_count)::int FROM ch_generations"))
      // The newest version's starts are held, plus one origin's own at a time.
      assert(held >= passages && held <= 2L*passages,s"held $held starts for $passages passages")
    }
  }

  test("a root whose parts are all Context has no passage and no piece, and closes") {
    owned { f =>
      f.db.initialize()
      val pg = new PostgresArchive(f.db,f.config)
      val worker = ModelFixtures.worker(pg,scripted,embed,f.config,logstage.IzLogger())
      pg.ingest("a",requestFor(Vector("context 1","context 3"),PgFixtures.snapshot().source,0))
      assert(run(worker.once))
      assertEquals(f.db.transaction(c => int(c,"SELECT passage_count::int+(SELECT count(*)::int FROM ch_chunks) FROM ch_generations WHERE lineage IS NOT NULL")),0)
      assertEquals(verdict(f.db),Right(()),observed)
      assertEquals(held,0L)
    }
  }

  test("a lineage whose first version was all Context and that grows by a passage closes, with the root's empty piece row visible for version 0") {
    owned { f =>
      f.db.initialize()
      val pg = new PostgresArchive(f.db,f.config)
      val worker = ModelFixtures.worker(pg,scripted,embed,f.config,logstage.IzLogger())
      val source = PgFixtures.snapshot().source
      val contexts = Vector("context 1","context 3")
      pg.ingest("a",requestFor(contexts,source,0)); assert(run(worker.once))
      pg.ingest("a",requestFor(contexts ++ Vector("the running 4","the running 5"),source,1)); assert(run(worker.once))
      val shape = f.db.transaction(c => Sql.rows(c,"SELECT count(DISTINCT lineage)::int,max(lineage_version),max(passage_count)::int FROM ch_generations WHERE lineage IS NOT NULL")(r => (r.getInt(1),r.getInt(2),r.getInt(3))))
      assertEquals(shape,List((1,1,shape.head._3)),"one lineage of two versions")
      assert(shape.head._3 > 0)
      assertEquals(verdict(f.db),Right(()),observed)
    }
  }

  test("passage rows that the stored count says exist but are missing, and a link of an origin that has none, are refused") {
    refuses(Refusal.MissingLink,versions = 1) { (c,h) =>
      assert(int(c,"SELECT passage_count::int FROM ch_generations WHERE id=?",h.lineage) > 0)
      Sql.exec(c,"DELETE FROM ch_problem_passages WHERE generation=?",h.lineage); ()
    }
    refuses(Refusal.MissingLink,versions = 1) { (c,h) =>
      Sql.exec(c,"UPDATE ch_generations SET lineage=NULL,lineage_version=NULL WHERE id=?",h.lineage)
      Sql.exec(c,"DELETE FROM ch_lineage_segments WHERE lineage=?",h.lineage)
      Sql.exec(c,"DELETE FROM ch_generation_lineage WHERE generation=?",h.lineage)
      Sql.exec(c,"DELETE FROM ch_lineage_tags WHERE lineage=?",h.lineage)
      Sql.exec(c,"UPDATE ch_search_chunks SET ordinal=NULL WHERE generation=?",h.lineage)
      Sql.exec(c,"DELETE FROM ch_problem_passages WHERE generation=?",h.lineage); ()
    }
    owned { f =>
      f.db.initialize()
      val pg = new PostgresArchive(f.db,f.config)
      val worker = ModelFixtures.worker(pg,scripted,embed,f.config,logstage.IzLogger())
      val source = PgFixtures.snapshot().source
      val contexts = Vector("context 1","context 3")
      pg.ingest("a",requestFor(contexts,source,0)); assert(run(worker.once))
      pg.ingest("a",requestFor(contexts ++ Vector("the running 4","the running 5"),source,1)); assert(run(worker.once))
      f.db.transaction { c =>
        val root = id(c,"SELECT id FROM ch_generations WHERE lineage_version=0")
        val grown = id(c,"SELECT id FROM ch_generations WHERE lineage_version=1")
        // The root has no passage. Give it one piece that links a passage ordinal, with the foreign key out of the way.
        Sql.exec(c,"ALTER TABLE ch_problem_pieces DROP CONSTRAINT IF EXISTS ch_problem_pieces_generation_passage_ordinal_fkey")
        Sql.exec(c,"INSERT INTO ch_chunks(id,generation,value,ordinal) SELECT gen_random_uuid(),?,value,0 FROM ch_chunks WHERE generation=? AND ordinal=0 LIMIT 1",root,grown)
        Sql.exec(c,"INSERT INTO ch_problem_pieces(generation,chunk_id,passage_ordinal,piece_ordinal) SELECT generation,id,0,0 FROM ch_chunks WHERE generation=?",root)
        Sql.exec(c,"UPDATE ch_generation_lineage SET pieces=1 WHERE generation=?",root); ()
      }
      assertEquals(verdict(f.db),Left(Refusal.MissingLink),observed)
    }
  }

  test("a second visible row over the same positions with another stagedBy conflicts while its lifetime intersects") {
    refuses(Refusal.InvalidInterval) { (c,h) =>
      assertEquals(Sql.exec(c,"""INSERT INTO ch_lineage_segments(lineage,origin,kind,since,until,lo_major,lo,hi_major,hi,staged_by)
        SELECT lineage,origin,kind,since,until,lo_major,lo,hi_major,hi,? FROM ch_lineage_segments
        WHERE lineage=? AND kind='piece' AND since=1 AND staged_by=? LIMIT 1""",h.lineage,h.lineage,h.versions(1)),1)
    }
  }

  test("a carried fragment pointed at a real origin of the same lineage with the same ordinals is a substitution") {
    refuses(Refusal.InvalidInterval) { (c,h) =>
      assertEquals(Sql.exec(c,"""UPDATE ch_lineage_segments SET origin=? WHERE ctid=(SELECT ctid FROM ch_lineage_segments
        WHERE lineage=? AND kind='piece' AND since=1 AND origin=? LIMIT 1)""",h.versions(1),h.lineage,h.lineage),1)
    }
  }

  test("a row that ends after the last switched version is refused") {
    refuses(Refusal.InvalidInterval) { (c,h) =>
      assertEquals(Sql.exec(c,"""UPDATE ch_lineage_segments SET until=9 WHERE ctid=(SELECT ctid FROM ch_lineage_segments
        WHERE lineage=? AND kind='context' AND until IS NULL LIMIT 1)""",h.lineage),1)
    }
  }

  test("a live version under a retired root loses its intervals and is refused") {
    refuses(Refusal.InvalidInterval) { (c,h) => Sql.exec(c,"UPDATE ch_generations SET retired=true WHERE id=?",h.lineage); () }
  }

  test("a lineage beyond the interval cap refuses Limit before any of its rows is trusted") {
    refuses(Refusal.Limit,versions = 1) { (c,h) =>
      val rows = PostgresTransferClosurePublication.MaxLineageRows+1
      assertEquals(Sql.exec(c,"""INSERT INTO ch_lineage_segments(lineage,origin,kind,since,lo_major,lo,hi_major,hi,staged_by)
        SELECT ?,?,'piece',NULL,0,1000+n,0,1001+n,? FROM generate_series(1,?) n""",h.lineage,h.lineage,h.lineage,rows),rows)
    }
  }

  test("interval rows named by a generation that is not a lineage root are refused") {
    refuses(Refusal.InvalidInterval) { (c,h) =>
      Sql.exec(c,"""INSERT INTO ch_lineage_segments(lineage,origin,kind,since,lo_major,lo,hi_major,hi,staged_by)
        VALUES(?,?,'piece',0,0,0,0,1,?)""",h.versions(1),h.versions(1),h.versions(1)); ()
    }
  }

  test("a gap at the highest retained ordinal of the open range is a missing end") {
    refuses(Refusal.InvalidDensity) { (c,h) =>
      assertEquals(Sql.exec(c,"""DELETE FROM ch_chunks WHERE id=(SELECT id FROM ch_chunks WHERE generation=? ORDER BY ordinal DESC LIMIT 1)""",h.versions(2)),1)
    }
  }

  test("a duplicate chunk at the highest retained ordinal is a tied end") {
    refuses(Refusal.InvalidDensity) { (c,h) =>
      assertEquals(Sql.exec(c,"""INSERT INTO ch_chunks(id,generation,value,ordinal) SELECT gen_random_uuid(),generation,value,ordinal
        FROM ch_chunks WHERE generation=? ORDER BY ordinal DESC LIMIT 1""",h.versions(2)),1)
    }
  }

  test("a retained piece without its link names no passage") {
    refuses(Refusal.MissingLink) { (c,h) =>
      assertEquals(Sql.exec(c,"DELETE FROM ch_problem_pieces WHERE generation=? AND piece_ordinal=0",h.lineage),1)
    }
  }

  test("a hole in a carried range of context spans or of source spans refuses") {
    refuses(Refusal.InvalidDensity) { (c,h) =>
      assertEquals(Sql.exec(c,"DELETE FROM ch_context_spans WHERE generation=? AND ordinal=0",h.lineage),1)
    }
    refuses(Refusal.InvalidDensity) { (c,h) =>
      assertEquals(Sql.exec(c,"""DELETE FROM ch_problem_spans WHERE ctid=(SELECT ctid FROM ch_problem_spans WHERE generation=? ORDER BY ordinal LIMIT 1)""",h.lineage),1)
    }
  }

  test("a reference to another owner's vector or to another text's key does not bind the piece, whatever its width") {
    refuses(Refusal.MissingLink) { (c,h) =>
      val t = text(c)
      val chunk = id(c,s"SELECT chunk FROM ${t.pieces} ORDER BY chunk LIMIT 1")
      Sql.exec(c,s"INSERT INTO ${t.vectors}(owner,text_key,embedding) SELECT 'mallory',text_key,embedding FROM ${t.vectors} WHERE (owner,text_key)=(SELECT owner,text_key FROM ${t.pieces} WHERE chunk=?)",chunk)
      assertEquals(Sql.exec(c,s"UPDATE ${t.pieces} SET owner='mallory' WHERE chunk=?",chunk),1)
    }
    refuses(Refusal.MissingLink) { (c,h) =>
      val t = text(c)
      val chunk = id(c,s"SELECT chunk FROM ${t.pieces} ORDER BY chunk LIMIT 1")
      assertEquals(Sql.exec(c,s"UPDATE ${t.pieces} SET text_key=(SELECT text_key FROM ${t.vectors} v WHERE v.text_key<>(SELECT text_key FROM ${t.pieces} WHERE chunk=?) LIMIT 1) WHERE chunk=?",chunk,chunk),1)
    }
  }

  test("two posting rows with exchanged words have the same count and are refused") {
    refuses(Refusal.InvalidPosting) { (c,h) =>
      assertEquals(Sql.exec(c,"""WITH two AS MATERIALIZED (SELECT id,words,row_number() OVER (ORDER BY ordinal) n FROM ch_search_words WHERE generation=? ORDER BY ordinal LIMIT 2)
        UPDATE ch_search_words w SET words=o.words FROM two t JOIN two o ON o.n=3-t.n WHERE w.id=t.id""",h.lineage),2)
    }
  }

  test("a lineage piece whose search ordinal was replaced by NULL is refused") {
    refuses(Refusal.InvalidPosting) { (c,h) =>
      assertEquals(Sql.exec(c,"UPDATE ch_search_chunks SET ordinal=NULL WHERE id=(SELECT id FROM ch_search_chunks WHERE generation=? ORDER BY ordinal LIMIT 1)",h.lineage),1)
    }
  }

  test("a search row of a piece that no version holds is an extra") {
    refuses(Refusal.InvalidPosting,versions = 2) { (c,h) =>
      // Ordinal 0 of the second version's origin lies in no range of any version: its pieces start at the parent's cut.
      val extra = UUID.randomUUID()
      assertEquals(Sql.exec(c,"INSERT INTO ch_chunks(id,generation,value,ordinal) SELECT ?,generation,value,0 FROM ch_chunks WHERE generation=? LIMIT 1",extra,h.versions(1)),1)
      assertEquals(Sql.exec(c,"""INSERT INTO ch_search_chunks(id,generation,session_id,revision,profile,ordinal,embedding)
        SELECT ?,g.id,g.session_id,g.revision,g.profile,0,NULL FROM ch_generations g WHERE g.id=?""",extra,h.versions(1)),1)
    }
  }

  test("a flat generation of an earlier release closes, also with the NULLs of an interrupted upgrade; a wrong slot does not") {
    def flat(c: Connection, h: History): Unit = {
      Sql.exec(c,"UPDATE ch_generations SET lineage=NULL,lineage_version=NULL WHERE id=?",h.lineage)
      Sql.exec(c,"DELETE FROM ch_lineage_segments WHERE lineage=?",h.lineage)
      Sql.exec(c,"DELETE FROM ch_generation_lineage WHERE generation=?",h.lineage)
      Sql.exec(c,"DELETE FROM ch_lineage_tags WHERE lineage=?",h.lineage)
      Sql.exec(c,"UPDATE ch_search_chunks SET ordinal=NULL WHERE generation=?",h.lineage); ()
    }
    owned { f =>
      f.db.initialize()
      val h = history(f.db,f.config,new PostgresArchive(f.db,f.config),1)
      f.db.transaction(flat(_,h))
      assertEquals(verdict(f.db),Right(()))
    }
    owned { f =>
      f.db.initialize()
      val h = history(f.db,f.config,new PostgresArchive(f.db,f.config),1)
      // A root interrupted in its last phase across the upgrade: the batches written before it hold NULL, the later ones their slots.
      f.db.transaction { c => flat(c,h); Sql.exec(c,"UPDATE ch_search_chunks s SET ordinal=c.ordinal FROM ch_chunks c WHERE c.id=s.id AND s.generation=? AND c.ordinal>=16",h.lineage); () }
      assertEquals(verdict(f.db),Right(()))
    }
    refuses(Refusal.InvalidPosting,versions = 1) { (c,h) =>
      flat(c,h)
      assertEquals(Sql.exec(c,"UPDATE ch_search_chunks SET ordinal=7 WHERE id=(SELECT id FROM ch_chunks WHERE generation=? AND ordinal=3)",h.lineage),1)
    }
    refuses(Refusal.InvalidDensity,versions = 1) { (c,h) =>
      flat(c,h)
      assertEquals(Sql.exec(c,"DELETE FROM ch_chunks WHERE id=(SELECT id FROM ch_chunks WHERE generation=? ORDER BY ordinal DESC LIMIT 1)",h.lineage),1)
    }
  }

  test("a link bound to the next passage, with a real passage and a valid foreign key, is refused in a lineage and in a flat generation") {
    refuses(Refusal.MissingLink) { (c,h) =>
      assertEquals(Sql.exec(c,"UPDATE ch_problem_pieces SET passage_ordinal=passage_ordinal+1 WHERE generation=? AND piece_ordinal=0",h.lineage),1)
    }
    refuses(Refusal.MissingLink,versions = 1) { (c,h) =>
      Sql.exec(c,"UPDATE ch_generations SET lineage=NULL,lineage_version=NULL WHERE id=?",h.lineage)
      Sql.exec(c,"DELETE FROM ch_lineage_segments WHERE lineage=?",h.lineage)
      Sql.exec(c,"DELETE FROM ch_generation_lineage WHERE generation=?",h.lineage)
      Sql.exec(c,"DELETE FROM ch_lineage_tags WHERE lineage=?",h.lineage)
      Sql.exec(c,"UPDATE ch_search_chunks SET ordinal=NULL WHERE generation=?",h.lineage)
      assertEquals(Sql.exec(c,"UPDATE ch_problem_pieces SET passage_ordinal=passage_ordinal+1 WHERE generation=? AND piece_ordinal=0",h.lineage),1)
    }
  }

  test("a held vector of a piece space that differs from its search row in one stored component is refused") {
    PostgresAdapter.database(PgFixtures.config(),SpaceForm.Piece) { store =>
      val h = history(store.db,store.config,store.postgres,2)
      val fence = current(store.db)
      def check(): Either[Refusal,Unit] = {
        val frozen = run(fence.freeze(request()))
        try run(PostgresTransferClosurePublication.check(fence,frozen,None).attempt) match {
          case Left(failure: TransferFailure) => Left(failure.code)
          case Left(other) => throw other
          case Right(_) => Right(())
        } finally {
          val cancelled = run(fence.beginCancel(frozen.request.id))
          run(fence.thaw(cancelled,negative(cancelled),None))
        }
      }
      assertEquals(check(),Right(()))
      assertEquals(store.db.transaction(c => Sql.exec(c,"""UPDATE ch_search_chunks SET embedding=embedding+'[0.001,0,0]'::vector
        WHERE id=(SELECT id FROM ch_chunks WHERE generation=? AND ordinal=1)""",h.lineage)),1)
      assertEquals(check(),Left(Refusal.InvalidPosting))
    }
  }

  /** The root that a release before migration 028 published: it switched without activating the root's segments, so the
    * generation has no version and its segment rows stay hidden, staged by the root itself. */
  private def unactivate(c: Connection, root: UUID): Unit = {
    assertEquals(Sql.exec(c,"UPDATE ch_generations SET lineage_version=NULL WHERE id=? AND lineage=id",root),1)
    assert(Sql.exec(c,"UPDATE ch_lineage_segments SET since=NULL WHERE lineage=?",root) > 0)
    Sql.exec(c,"DELETE FROM ch_lineage_tags WHERE lineage=?",root); ()
  }
  /** The unactivated root of one source, as the published head or after a later revision replaced it, and `check` on it. */
  private def unactivated(superseded: Boolean)(check: (PostgresTransferFenceFixture.Fixture,History) => Unit): Unit = owned { f =>
    f.db.initialize()
    val pg = new PostgresArchive(f.db,f.config)
    val h = history(f.db,f.config,pg,1)
    f.db.transaction(unactivate(_,h.lineage))
    if (superseded) {
      val worker = ModelFixtures.worker(pg,scripted,embed,f.config,logstage.IzLogger())
      val contents = Vector.tabulate(76)(i => if (i%2 == 1) s"context $i" else s"the running $i")
      pg.ingest("a",requestFor(contents :+ "the running replaced",pg.headSnapshot("a",h.session).source,1)); assert(run(worker.once))
    }
    val state = f.db.transaction(c => Sql.one(c,"""SELECT g.lineage_version IS NULL,g.retired,s.published=g.id FROM ch_generations g JOIN ch_sources s ON s.id=g.session_id
      WHERE g.id=?""",h.lineage)(r => (r.getBoolean(1),r.getBoolean(2),r.getBoolean(3))))
    assertEquals(state,Some((true,false,!superseded)))
    check(f,h)
  }

  test("an unactivated lineage root that is the published head closes") {
    unactivated(superseded = false)((f,_) => assertEquals(verdict(f.db),Right(()),observed))
  }

  test("an unactivated lineage root that a later revision superseded still closes") {
    unactivated(superseded = true)((f,_) => assertEquals(verdict(f.db),Right(()),observed))
  }

  for (superseded <- Vector(false,true)) {
    val state = if (superseded) "superseded" else "published"
    for ((fault,code) <- Vector("a missing link" -> Refusal.MissingLink,"a missing last piece" -> Refusal.InvalidDensity))
      test(s"an unactivated lineage root, $state, with $fault in its own payload is refused") {
        unactivated(superseded) { (f,h) =>
          f.db.transaction { c =>
            if (code == Refusal.MissingLink) assertEquals(Sql.exec(c,"DELETE FROM ch_problem_pieces WHERE generation=? AND piece_ordinal=0",h.lineage),1)
            else assertEquals(Sql.exec(c,"DELETE FROM ch_chunks WHERE id=(SELECT id FROM ch_chunks WHERE generation=? ORDER BY ordinal DESC LIMIT 1)",h.lineage),1)
          }
          assertEquals(verdict(f.db),Left(code),observed)
        }
      }
  }

  test("a newest version that re-annotated a one-passage root's window as all Context closes: the root's pieces start where the newest version's end") {
    owned { f =>
      f.db.initialize()
      var everything = false
      val annotator = new ScriptedAnnotator {
        def annotate(owner: String,window: ProblemPassages.Window,previous: Option[ProblemPassages.Carry]): IO[ProblemPassages.Decision] = IO {
          import ProblemPassages.*
          Decision(window.fragments.zipWithIndex.map { (fragment,i) =>
            val lo = Point(i,0); val hi = Point(i+1,0)
            if (everything || fragment.text.startsWith("context ")) Part(lo,hi,false,"",Nil,Kind.Context)
            else Part(lo,hi,false,summary,tags)
          })
        }
      }
      val pg = new PostgresArchive(f.db,f.config)
      val worker = ModelFixtures.worker(pg,annotator,embed,f.config,logstage.IzLogger())
      val source = PgFixtures.snapshot().source
      pg.ingest("a",requestFor(Vector("the running 0"),source,0)); assert(run(worker.once))
      everything = true
      pg.ingest("a",requestFor(Vector("the running 0","the running 1"),source,1)); assert(run(worker.once))
      val shape = f.db.transaction(c => Sql.rows(c,"""SELECT g.lineage_version,g.passage_count>0,l.pieces>0 FROM ch_generations g
        JOIN ch_generation_lineage l ON l.generation=g.id ORDER BY g.lineage_version""")(r => (r.getInt(1),r.getBoolean(2),r.getBoolean(3))))
      assertEquals(shape,List((0,true,true),(1,false,false)))
      assertEquals(verdict(f.db),Right(()),observed)
    }
  }

  test("a stored piece count of a passage that is not a whole number is a malformed record") {
    refuses(Refusal.InvalidRecord,versions = 1) { (c,h) =>
      assertEquals(Sql.exec(c,"""UPDATE ch_problem_passages SET value=jsonb_set(value,'{pieceCount}','"x"') WHERE generation=? AND ordinal=0""",h.lineage),1)
    }
  }

  test("a stored first-piece list or next passage ordinal of a parent's cut that is not a whole number in range is an invalid interval") {
    refuses(Refusal.InvalidInterval,versions = 2) { (c,h) =>
      assertEquals(Sql.exec(c,"""UPDATE ch_generation_lineage SET cut=jsonb_set(cut,'{firstPieces}','["x"]') WHERE generation=?""",h.lineage),1)
    }
    refuses(Refusal.InvalidInterval,versions = 2) { (c,h) =>
      assertEquals(Sql.exec(c,"""UPDATE ch_generation_lineage SET cut=jsonb_set(cut,'{state,nextPassageOrdinal}','99999999999') WHERE generation=?""",h.lineage),1)
    }
  }

  /** A current flat stage, as a release before 028 left one: a generation without lineage or version, its stage row bound
    * to its job's live run, the job queued, and the source not pointing at it. Built from a product history by raw writes. */
  private def flatStage(c: Connection, h: History): Unit = {
    Sql.exec(c,"UPDATE ch_generations SET lineage=NULL,lineage_version=NULL WHERE id=?",h.lineage)
    Sql.exec(c,"DELETE FROM ch_lineage_segments WHERE lineage=?",h.lineage)
    Sql.exec(c,"DELETE FROM ch_generation_lineage WHERE generation=?",h.lineage)
    Sql.exec(c,"DELETE FROM ch_lineage_tags WHERE lineage=?",h.lineage)
    assertEquals(Sql.exec(c,"UPDATE ch_sources SET published=NULL WHERE id=?",h.session),1)
    val (job,run) = Sql.one(c,"SELECT id,run_id FROM ch_jobs WHERE session_id=?",h.session)(r => (r.getObject(1,classOf[UUID]),r.getObject(2,classOf[UUID]))).get
    assertEquals(Sql.exec(c,"UPDATE ch_jobs SET state='Queued' WHERE id=?",job),1)
    assertEquals(Sql.exec(c,"UPDATE ch_generations SET run_id=? WHERE id=?",run,h.lineage),1)
    Sql.exec(c,"INSERT INTO ch_staged_generations(generation,job_id,run_id,phase,resume) VALUES(?,?,?,'Passages','{\"step\":0}'::jsonb)",h.lineage,job,run); ()
  }

  test("a current flat stage closes, and one whose linked passage stores its piece count as text is a malformed record") {
    owned { f =>
      f.db.initialize()
      val h = history(f.db,f.config,new PostgresArchive(f.db,f.config),1)
      f.db.transaction(flatStage(_,h))
      assertEquals(verdict(f.db),Right(()),observed)
    }
    refuses(Refusal.InvalidRecord,versions = 1) { (c,h) =>
      flatStage(c,h)
      assertEquals(Sql.exec(c,"""UPDATE ch_problem_passages SET value=jsonb_set(value,'{pieceCount}','"x"') WHERE generation=? AND ordinal=0""",h.lineage),1)
    }
  }

  test("an unactivated lineage root whose search rows carry the NULL ordinals of a release before 028 closes: the flat ordinal rule applies") {
    unactivated(superseded = false) { (f,h) =>
      // That release wrote a root's search rows without the slot a lineage release stores: the existing flat case above
      // ("the NULLs of an interrupted upgrade") and PostgresHeldPiecesProofTest (`ties`, the unactivated root's NULL ordinal)
      // plant it the same way. A versioned rule would refuse every such row InvalidPosting.
      assert(f.db.transaction(c => Sql.exec(c,"UPDATE ch_search_chunks SET ordinal=NULL WHERE generation=?",h.lineage)) > 0)
      assertEquals(verdict(f.db),Right(()),observed)
    }
  }

  test("the lineage seek, the interval read and the search page are index range scans at early, late and final cuts") {
    owned { f =>
      f.db.initialize()
      val h = history(f.db,f.config,new PostgresArchive(f.db,f.config),3)
      val fence = current(f.db)
      val frozen = run(fence.freeze(request()))
      run(fence.readFrozen(frozen) { s =>
        PostgresFrozenTransferRead.requireOrders(s,Vector(PostgresFrozenTransferRead.Ordered("ch_generations",Vector("lineage","lineage_version"))))
        def plan(q: PostgresFrozenTransferRead.Query): (String,Int,Int) = {
          val json = Sql.one(s.connection,s"EXPLAIN (ANALYZE,FORMAT JSON) ${q.sql}",q.args*)(r => io.circe.parser.parse(r.getString(1)).toOption.get).get
          val top = json.asArray.get.head.hcursor.downField("Plan")
          def nodes(c: io.circe.ACursor): List[io.circe.ACursor] = c :: c.downField("Plans").values.toList.flatMap(_.toList.map(_.hcursor)).flatMap(nodes)
          val scans = nodes(top).filter(n => n.get[String]("Node Type").exists(t => t.contains("Scan") && !t.contains("Result")))
          val first = scans.head
          (first.get[String]("Node Type").toOption.get,first.get[Int]("Actual Rows").toOption.get,first.get[Int]("Rows Removed by Filter").getOrElse(0))
        }
        val seeks = Vector(None,Some(h.lineage),Some(new UUID(-1L,-1L))).map(a => plan(PostgresTransferClosurePublication.lineageSeek(s,a)))
        val reads = plan(PostgresTransferClosurePublication.segmentsQuery(s,h.lineage))
        val pages = Vector(None,Some(new UUID(Long.MaxValue,0L)),Some(new UUID(-1L,-1L))).map(a => plan(PostgresTransferClosurePublication.searchPageQuery(s,a)))
        (seeks ++ Vector(reads) ++ pages).foreach { (kind,_,removed) => assert(kind.contains("Index"),kind); assertEquals(removed,0) }
        assertEquals(seeks.map(_._2),Vector(1,0,0))
        println(s"closure publication plans: lineage seek ${seeks.map(_._2).mkString("/")} rows (first/after the only lineage/end), interval read ${reads._2} rows, search page ${pages.map(_._2).mkString("/")} rows (first/middle/end)")
      })
    }
  }
}
