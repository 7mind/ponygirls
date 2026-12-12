package chronicle.storage.transfer

import cats.effect.unsafe.implicits.global
import chronicle.{Fixtures as PgFixtures, Wire as ProductWire, *}
import chronicle.api.{Chunk,Message}
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.{Files,Path}
import java.util.UUID
import scala.util.Using
import Manifest.*
import PostgresTransferFenceFixture.{Fixture,current}
import PostgresTransferThroughput.*
import PostgresTransferOrderSeam.{CombinedDirectory, Factory}

/** Control archives are product-written. Native scale plants exercise readers, not target
  * closure or a migration. The historical comparison uses one origin/shared vector and samples
  * 512 Message/Admission parents at the large size; the diverse fixture walks through EOF. */
private[transfer] object PostgresTransferThroughputBaseline {
  private val wide = Bounds.Production
  private val historicalWidth = 3
  private val diverseWidth = 256
  private val group = 256
  private def uuid(i: Int, role: String) = UUID.nameUUIDFromBytes(s"xt1/$role/$i".getBytes(UTF_8))
  private def publish(f: Fixture, count: Int): (PublicationPieces.Target.Published,Chunk) = {
    val archive = new PostgresArchive(f.db,f.config)
    val width = f.config.embedding.dimensions
    val v = 1d :: List.fill(width-1)(0d)
    if (count == 1) PublicationPiecesContract.publishOne(archive,f.config,v)
    else {
      val messages = PublicationFixtures.passages(count)
      val session = archive.ingest("a",PublicationFixtures.request(messages)).sessionId
      val claim = archive.claim(archive.knownProfiles,ClaimScope.Owner("a"),Worker.Leases.production.lease.toSeconds.toInt).get
      val chunks = messages.map(m => IndexedChunk(Fragments.split(List(m)).head.copy(sessionId=session,summary="control",tags=List("control")),v))
      require(archive.publish(claim,chunks)); PublicationPieces.Target.Published(session,archive.session("a",session).view.generationId.get) -> chunks.head.chunk
    }
  }

  /** A separate committed epoch with real message chain, raw continuation and record keys. No
    * trigger suppression, whole-file string, or UPDATE of an immutable revision. */
  private def epoch(f: Fixture,n: Int,historical: Boolean): Unit = {
    val session = uuid(n,"session"); val e = uuid(n,"epoch")
    val base = PgFixtures.snapshot(); val sha = ResumableSha256(); var chain = MessageChain.initial; var messageBytes = 0L; var fragments = 0L
    f.db.transaction { c =>
      Sql.exec(c,"INSERT INTO ch_sources(id,owner,source_key,revision) VALUES(?,'a',?,1)",session,session.toString)
      Sql.exec(c,"INSERT INTO ch_epochs(id,session_id,raw_path) VALUES(?,?,'plant.jsonl')",e,session)
    }
    (0 until n).grouped(group).foreach { indexes =>
      val messages = indexes.map { i =>
        val empty = PublicationFixtures.message(s"m$i",i,"")
        val width = if (historical) 2048-ProductWire.encode(Message.codecJson,empty).noSpaces.length-1
          else if (i%99 == 0) 16256 else 1024+Math.floorMod(i*997,4096)
        val pattern = java.lang.Long.toHexString(i*7046029254386353131L)+" text "
        val noise = if (historical) "" else {
          val bytes = new Array[Byte](width/6); new java.util.Random(i.toLong).nextBytes(bytes)
          java.util.Base64.getEncoder.encodeToString(bytes)
        }
        empty.copy(text=(noise+pattern*((width/pattern.length)+1)).take(width))
      }
      chain = MessageChain.extend(chain,messages)
      val offset = sha.length
      val raw = messages.map(m => ProductWire.encode(Message.codecJson,m).noSpaces+"\n").mkString
      sha.update(raw.getBytes(UTF_8))
      f.db.transaction { c =>
        Using.resource(c.prepareStatement("INSERT INTO ch_epoch_messages(epoch,position,message_id,value) VALUES(?,?,?,?::jsonb)")) { st =>
          for ((m,i) <- messages.zip(indexes)) {
            val json = ProductWire.encode(Message.codecJson,m).noSpaces
            messageBytes += json.getBytes(UTF_8).length; fragments += (m.text.length+2044)/2045
            st.setObject(1,e); st.setInt(2,i); st.setString(3,m.id); st.setString(4,json); st.addBatch()
          }; st.executeBatch()
        }
        Sql.exec(c,"INSERT INTO ch_epoch_records SELECT ?,i,sha256(convert_to('m'||i,'UTF8')) FROM generate_series(?::int,?::int) i",e,indexes.head,indexes.last)
        Sql.exec(c,"INSERT INTO ch_epoch_raw(epoch,byte_offset,content) VALUES(?,?,?)",e,offset,raw)
      }
    }
    val hex = java.util.HexFormat.of()
    f.db.transaction { c =>
      Sql.exec(c,"""INSERT INTO ch_revisions(session_id,revision,epoch,envelope,message_count,record_count,raw_bytes,message_bytes,
        fragment_count,raw_state,message_chain) VALUES(?,1,?,?::jsonb,?,?,?,?,?,decode(?,'hex'),decode(?,'hex'))""",
        session,e,EpochWriter.envelope(base.copy(digest=hex.formatHex(sha.digest))),n,n,sha.length,messageBytes,fragments,hex.formatHex(sha.state),hex.formatHex(chain))
      ArchiveProjection.persistEpoch(c,session,1,base,n,None)
    }
  }

  private def scale(f: Fixture,n: Int,hist: Boolean): Unit = {
    val (target,seed) = publish(f,1); val gen = target.generation
    // Reconstruct the surviving historical width measurement: 19,490,000 framed bytes for
    // 10,000 three-dimensional pieces, one in four with a posting. This sizes ASCII fixture
    // text only. No frame, vector proof or posting from here is supplied to a measured read.
    val bits = VectorBits.Present(historicalWidth,Vector(java.lang.Float.floatToRawIntBits(1f),0,0))
    def sample(legacy: Option[LegacySearch]): Record =
      Record.Piece(PieceId(gen,1,seed.id),Value.SemanticJson(ProductWire.encode(Chunk.codecJson,seed)),bits,legacy)
    val terms = SearchWords.of(SearchWords.document(seed)).groupMapReduce(identity)(_ => 1L)(_+_).iterator.map(CountedWord.apply).toVector
    val posting = PostingEvidence.fromWords("a",target.session,IndexSubject.Publication(gen),seed.id.toString,terms)
    val posted = sample(Some(LegacySearch(Some(1),bits,posting)))
    val extra = 19490000 / 10000 - (3*encode(sample(None)).size + encode(posted).size)/4
    val sentence = " checked synthetic publication evidence under frozen history."
    val template = seed.copy(summary=seed.summary+(sentence*(extra/sentence.length+1)).take(extra))
    val text = f.db.transaction(c => StoredVector.ofProfile(c,f.config.profile)) match {
      case Some(t: StoredVector.Text) => t
      case _ => throw new IllegalStateException("scale fixture requires the text vector form")
    }
    epoch(f,n,hist)
    val namespaces = f.db.transaction(c => Sql.rows(c,"SELECT DISTINCT namespace FROM pony_retrieval_enabled_accounts")(_.getString(1)))
    require(namespaces.size == PostgresFrozenTransferSearchNative.namespaces.size)
    val span = f.db.transaction(c => Sql.one(c,"SELECT id FROM ch_problem_passages WHERE generation=? AND ordinal=0",gen)(_.getObject(1,classOf[UUID])).get)
    var done = 0; var originIndex = 0
    while (done < n) {
      // Mean hundreds of pieces per generation, with empty and short origins interspersed.
      val size = if (hist) n else math.min(n-done,Vector(0,2,16,1486)(originIndex%4))
      val g = if (hist) gen else uuid(originIndex,"generation")
      if (!hist) f.db.transaction(c => Sql.exec(c,"INSERT INTO ch_generations(id,session_id,revision,profile,passage_format,passage_count) SELECT ?,session_id,revision,profile,'ContextAwareProblems',? FROM ch_generations WHERE id=?",g,(size+7)/8,gen))
      val fanout = if (hist) n else 8
      for (indexes <- (0 until size).grouped(group)) {
        f.db.transaction { c =>
          val source = if (hist) seed.text else "different synthetic passage "
          val rank = if (hist) "j+1" else "j"
          // Temporary, connection-local key batch used only in setup; disappears before the freeze.
          Sql.exec(c,s"""CREATE TEMP TABLE xt1 ON COMMIT DROP AS SELECT i,j,$rank AS ordinal,md5('xt1/chunk/'||i)::uuid AS id,
            CASE WHEN ? THEN ? ELSE ?||i END AS body,j / ? AS passage,md5('xt1/passage/'||?::text||'/'||(j / ?))::uuid AS passage_id
            FROM generate_series(?::int,?::int) AS j CROSS JOIN LATERAL (SELECT ?::int+j AS i) x""",hist,source,source,fanout,g,fanout,indexes.head,indexes.last,done)
          if (!hist) Sql.exec(c,"""INSERT INTO ch_problem_passages(generation,ordinal,id,initial_summary,value,span_count)
            SELECT DISTINCT ?,passage,passage_id,'plant',jsonb_build_object('ordinal',passage),least(?,?::int-?*passage) FROM xt1 ON CONFLICT DO NOTHING""",g,fanout,size,fanout)
          Sql.exec(c,"""INSERT INTO ch_chunks(id,generation,ordinal,value) SELECT id,?,ordinal,?::jsonb || jsonb_build_object('id',id,'text',body) FROM xt1""",
            g,ProductWire.encode(Chunk.codecJson,template).noSpaces)
          if (!hist) {
            // Fully populated, independently seeded vectors. Normalize with the owning stored
            // form before PostgreSQL rounds to half precision; count distinct STORED values below.
            Using.resource(c.prepareStatement(s"INSERT INTO ${text.vectors}(owner,text_key,embedding) VALUES('a',sha256(convert_to(?,'UTF8')),?::${text.parameter})")) { st =>
              indexes.foreach { j =>
                val i = done+j; val random = new java.util.SplittableRandom(i.toLong)
                val v = text.unit(Vector.fill(text.dimensions)(random.nextDouble(-1d,1d)))
                st.setString(1,source+i); st.setString(2,v.mkString("[",",","]")); st.addBatch()
              }
              st.executeBatch()
            }
          }
          Sql.exec(c,s"INSERT INTO ${text.pieces}(chunk,owner,text_key) SELECT id,'a',sha256(convert_to(body,'UTF8')) FROM xt1")
          Sql.exec(c,"INSERT INTO ch_problem_pieces(generation,chunk_id,passage_ordinal,piece_ordinal) SELECT ?,id,passage,ordinal FROM xt1",g)
          Sql.exec(c,"""INSERT INTO ch_problem_spans(generation,passage_id,ordinal,message_id,message_position,start_byte,end_byte)
            SELECT ?,CASE WHEN ? THEN ?::uuid ELSE passage_id END,CASE WHEN ? THEN ordinal ELSE j%? END,'m0',0,0,1 FROM xt1""",g,hist,span,hist,fanout)
          Sql.exec(c,"INSERT INTO ch_generation_tags SELECT ?,'t'||i FROM xt1",g)
          Sql.exec(c,"INSERT INTO ch_search_chunks(id,generation,session_id,revision,profile,ordinal) SELECT x.id,g.id,g.session_id,g.revision,g.profile,x.ordinal FROM xt1 x,ch_generations g WHERE g.id=? AND x.i%4=0",g)
          Sql.exec(c,"INSERT INTO ch_collector_progress SELECT 'a','c'||i,i+1,'{}',now() FROM xt1")
          Sql.exec(c,"INSERT INTO ch_users(id,login,enabled,credential) SELECT 'xt1_'||i,'xt1_'||i,i%2=0,'synthetic' FROM xt1")
          for (ns <- namespaces) Sql.exec(c,"INSERT INTO pony_retrieval_enabled_accounts(namespace,account) SELECT ?,convert_to('xt1_'||i,'UTF8') FROM xt1 WHERE i%2=0",ns)
        }
      }
      done += size; originIndex += 1
    }
  }
  private def census(f: Fixture): Unit = {
    val text = StoredVector.Text(f.db.profiles.preferred.embedding.id,f.config.embedding.dimensions)
    def distribution(label: String,sql: String): Unit = f.db.transaction { c =>
      val cells = Sql.one(c,sql)(r => (1 to r.getMetaData.getColumnCount).map(r.getString).mkString(",")).get
      println(s"PLANT $label=$cells")
    }
    // Count actual stored identities. In particular do not infer vector diversity from keys,
    // nor ask a single fixture statement to sort the text form of all embeddings at once.
    val stored = scala.collection.mutable.HashSet.empty[java.nio.ByteBuffer]
    val keys = scala.collection.mutable.HashSet.empty[String]
    var after = Option.empty[(String,String)]
    var more = true
    while (more) {
      val pred = after.fold("")(_ => "WHERE (owner,text_key)>(?,decode(?,'hex'))")
      val vals = f.db.transaction(c => Sql.rows(c,s"SELECT owner,encode(text_key,'hex'),halfvec_send(embedding) FROM ${text.vectors} $pred ORDER BY owner,text_key LIMIT ?",
        (after.toList.flatMap((owner,key) => List[Sql.Param](owner,key)) :+ group)*)(r => (r.getString(1),r.getString(2),r.getBytes(3))))
      vals.foreach((_,k,v) => { keys += k; stored += java.nio.ByteBuffer.wrap(v) })
      after = vals.lastOption.map((o,k,_) => (o,k)); more = vals.size == group
    }
    println(s"PLANT distinctTextKeys=${keys.size} distinctStoredVectors=${stored.size} registeredWidth=${text.dimensions}")
    val texts = scala.collection.mutable.HashSet.empty[String]
    var prior = Option.empty[UUID]; var count = 0L; var total = 0L; var minimum = Option.empty[Int]; var maximum = Option.empty[Int]
    more = true
    while (more) {
      val pred = prior.fold("")(_ => "WHERE id>?")
      val vals = f.db.transaction(c => Sql.rows(c,s"SELECT id,value->>'text',octet_length(value::text) FROM ch_chunks $pred ORDER BY id LIMIT ?",(prior.toList :+ group)*) { r =>
        (r.getObject(1,classOf[UUID]),r.getString(2),r.getInt(3))
      })
      vals.foreach { (_,s,n) => texts += s; count+=1; total+=n; minimum=Some(minimum.fold(n)(_.min(n))); maximum=Some(maximum.fold(n)(_.max(n))) }
      prior=vals.lastOption.map(_._1); more=vals.size==group
    }
    println(s"PLANT pieces=$count distinctTexts=${texts.size} pieceJsonBytesMin=$minimum mean=${Option.when(count>0)(total.toDouble/count)} max=$maximum")
    distribution("origins,empty,min,p50,p90,p99,max","""SELECT count(*),count(*) FILTER(WHERE n=0),min(n),percentile_disc(0.5) WITHIN GROUP(ORDER BY n),percentile_disc(0.9) WITHIN GROUP(ORDER BY n),percentile_disc(0.99) WITHIN GROUP(ORDER BY n),max(n) FROM (SELECT g.id,count(c.id) n FROM ch_generations g LEFT JOIN ch_chunks c ON c.generation=g.id GROUP BY g.id) t""")
    distribution("passages,linksPerPassageMin,linksPerPassageMax", "SELECT count(*),min(n),max(n) FROM (SELECT count(*) n FROM ch_problem_pieces GROUP BY generation,passage_ordinal)t")
    distribution("databaseBytes,admissions", "SELECT pg_database_size(current_database()),(SELECT count(*) FROM pony_retrieval_enabled_accounts)")
    distribution("rawFiles,minFileBytes,meanFileBytes,maxFileBytes", "SELECT count(*),min(n),avg(n),max(n) FROM (SELECT sum(octet_length(content)) n FROM ch_epoch_raw GROUP BY epoch)t")
    distribution("messages,minWidth,meanWidth,maxWidth,rawBytes,postings,recordKeys", "SELECT count(*),min(octet_length(value->>'text')),avg(octet_length(value->>'text')),max(octet_length(value->>'text')),(SELECT sum(octet_length(content)) FROM ch_epoch_raw),(SELECT count(*) FROM ch_search_words),(SELECT count(*) FROM ch_epoch_records) FROM ch_epoch_messages")
  }

  /** Capture registration at the normal combined open, never infer an empty kind or open another
    * directory for the raw reader. No partition leaves an individual checked read. */
  private class Open extends Factory {
    var volume: Option[CombinedDirectory] = None
    var orderKinds = Set.empty[Kind]; var blocks = Set.empty[Kind]
    def open(base: Path, frozen: Frozen, blockKinds: Set[Kind], orders: Set[Kind]): CombinedDirectory = {
      val d = PostgresTransferOrderDirectory.open(base,frozen,blockKinds,orders)
      volume = Some(d); blocks=blockKinds; orderKinds=orders; d
    }
  }
  private def directReads(f: Fixture,w: Frozen,fence: PostgresTransferFence,volume: CombinedDirectory): (Kind,Option[Cursor]) => PostgresFrozenTransferRead.ReadPage = {
    val reg = new PostgresFrozenTransferRegistry(fence,w); val index = volume.order
    val render = PostgresTransferDatumRenderer
    val readers = Vector(new PostgresFrozenTransferRegistryBlocks(reg,render),new PostgresFrozenTransferWork(fence,render),
      new PostgresFrozenTransferPublication(render,index),new PostgresFrozenTransferArchive(w,render,index,new PostgresFrozenTransferArchiveFiles.Reads(None)),
      new PostgresFrozenTransferSearch(w,render,index,f.db.profiles,f.config.indexingPolicy.defaultEnabled))
    (k,after) => readers.find(_.kinds(k)).fold(reg.page(k,after,wide))(owner => fence.readFrozen(w)(owner.parents(_,w,k,after,wide).read)).unsafeRunSync()
  }
  /** Separate warm cell on its own plant: prime the worker, catalogue and actual native seeks
    * on this fixture, not the measured volume. No prepared order or observation is reused. */
  private def prime(f: Fixture,w: Frozen): Unit = directory { dir =>
    val start = System.nanoTime(); val open = new Open; val fence = current(f.db)
    val (prep,close) = PostgresTransferPreparation.openWith(fence,w,dir,f.db.profiles,f.config.indexingPolicy.defaultEnabled,None,open).allocated.unsafeRunSync()
    try {
      prep.prepareOrder.unsafeRunSync()
      val direct = directReads(f,w,fence,open.volume.get)
      val rows = Kind.values.iterator.filterNot(_ == Kind.ValueBlock).map(k => direct(k,None).page.records.size).sum
      println(s"PRIMER complete-order-and-census plus first native page per directly readable kind; rows=$rows seconds=${(System.nanoTime()-start)/1e9}; not a full payload scan")
    } finally close.unsafeRunSync()
  }
  private def walk(label: String,f: Fixture,w: Frozen,m: Traffic,path: Path,profile: Boolean,historicalLimit: Boolean): Unit = {
    val r = new Reporter(label,f,m,path,profile); val factory = new Open; val fence = current(f.db)
    def bounds(k: Kind, width: Int): Bounds =
      if (label.startsWith("product-") && (k == Kind.Message || k == Kind.RecordKey)) Bounds(width,wide.bytes) else wide
    def open() = PostgresTransferPreparation.openWith(fence,w,path,f.db.profiles,f.config.indexingPolicy.defaultEnabled,None,factory).allocated.unsafeRunSync()
    def pages(k: Kind,stats: Counts)(read: Option[Cursor] => Page): Unit = {
      val sample = historicalLimit && (k == Kind.Message || k == Kind.AdmissionAccount)
      var after = Option.empty[Cursor]
      var more = true
      while (more) {
        val p = read(after); after=p.next
        more=after.nonEmpty && (!sample || stats.rows < 512)
      }
    }
    val (p,close) = r.phase("open-recover",None)(_ => open())
    try {
      for (compare <- Vector(false,true); k <- factory.orderKinds.toVector.sortBy(_.id)) {
        r.phase(if (compare) "independent-census" else "prepare-order",Some(k)) { st =>
          var end = false
          while (!end) { end = p.orderStep(k,compare).unsafeRunSync(); st.steps += 1 }
        }
      }
      val direct = directReads(f,w,fence,factory.volume.get)
      println(s"M fixture=$label phase=reader-only kind=${Kind.ValueBlock} NA=composed-only; measured in assembly-page")
      for (k <- Kind.values if k != Kind.ValueBlock) r.phase("reader-only",Some(k)) { st =>
        pages(k,st) { after =>
          val read = direct(k,after)
          st.read(read); read.page
        }
      }
      for (compare <- Vector(false,true); k <- factory.blocks.toVector.sortBy(_.id)) r.phase(if (compare) "compare" else "record",Some(k)) { st =>
        var more = true
        while (more) {
          val got = (if (compare) p.compareParentsStepWithEvidence(k,bounds(k,3))
            else p.recordParentsStepWithEvidence(k,bounds(k,2))).unsafeRunSync()
          got.foreach(st.read); more=got.exists(_.page.next.nonEmpty)
        }
      }
      r.phase("publish",None)(_ => p.publishBlocks.unsafeRunSync())
      for (k <- Kind.values) r.phase("assembly-page",Some(k)) { st =>
        pages(k,st) { after => val read = p.pageWithEvidence(k,after,bounds(k,2)).unsafeRunSync(); st.read(read); read.page }
      }
    } finally close.unsafeRunSync()
    val (fresh,finish) = r.phase("reopen-recover",None)(_ => open())
    try for (k <- Kind.values) r.phase("reopened-page",Some(k)) { st =>
      pages(k,st) { after => val read = fresh.pageWithEvidence(k,after,bounds(k,3)).unsafeRunSync(); st.read(read); read.page }
    }
    finally finish.unsafeRunSync()
  }

  // Do not stop or restart PostgreSQL. Eviction on the verified private server keeps the
  // listener continuously bound, and the OS cache is not ours to drop. The extension lives
  // in the runner database, not in the service's fenced schema.
  private def cold(database: String): Unit = verifiedAdmin(None) { (c,data) =>
    require(Vector("fsync","synchronous_commit","full_page_writes").forall(name => Sql.one(c,"SELECT current_setting(?)",name)(_.getString(1)).contains("on")))
    Sql.exec(c,"CREATE EXTENSION IF NOT EXISTS pg_buffercache WITH SCHEMA public")
    val oid = Sql.one(c,"SELECT oid::bigint FROM pg_database WHERE datname=?",database)(_.getLong(1)).get
    val size = Sql.one(c,"SHOW shared_buffers")(_.getString(1)).get
    Sql.exec(c,"CHECKPOINT")
    val (evicted,flushed,skipped) = Sql.one(c,"SELECT buffers_evicted,buffers_flushed,buffers_skipped FROM public.pg_buffercache_evict_all()") { r =>
      (r.getInt(1),r.getInt(2),r.getInt(3))
    }.get
    val retained = Sql.one(c,"SELECT count(*) FROM public.pg_buffercache WHERE reldatabase=?::oid",oid)(_.getLong(1)).get
    println(s"CLUSTER storage=${Files.getFileStore(data).`type`()} sharedBuffers=$size evicted=$evicted flushed=$flushed skipped=$skipped fixtureBuffersRemaining=$retained postmasterRestarted=false droppedOsCache=false")
    require(retained == 0,s"cold control unavailable: $retained fixture buffers remain")
  }
  /** Shared with subsequent family mains. Use inside the durable pg-one runner: create the
    * private catalogue, publish the control, plant all native rows BEFORE freeze, inventory its
    * actual distribution, and dispose of the database as soon as the callback returns. */
  def withPlant[A](shape: String,n: Int)(use: (Fixture,Frozen,Traffic) => A): A = {
    require(Set("initialized","product","diverse","historical")(shape))
    require(if (shape == "initialized") n == 0 else n > 0 && n <= 102400,"fixture exceeds the plant allocation")
    val width = if (shape == "diverse") diverseWidth else historicalWidth
    withFixture(width) { (f,meter) =>
      f.db.initialize(); shape match {
        case "initialized" => ()
        case "product" => publish(f,n)
        case _ => scale(f,n,shape == "historical")
      }
      census(f)
      use(f,current(f.db).freeze(PostgresTransferFenceFixture.request()).unsafeRunSync(),meter)
    }
  }
  private def child(suffix: String,width: Int,label: String,profile: Boolean,id: UUID,sample: Boolean,cache: String): Unit = {
    require(suffix.matches("[0-9a-f]{32}")); val role = s"fence_$suffix"
    val base = PgFixtures.config(); val cfg = base.copy(databaseUser=role,jdbcUrl=base.jdbcUrl.take(base.jdbcUrl.lastIndexOf('/')+1)+s"fence_db_$suffix",embedding=base.embedding.copy(dimensions=width))
    val meter = new Traffic
    Using.resource(Database.withFactory(cfg,IndexProfileCatalog.current(cfg),meter)) { db =>
      val f = new Fixture(cfg,role,s"Behind $suffix",db)
      val frozen = current(db).standing.unsafeRunSync() match {
        case SourceStanding.Frozen(w) if w.request.id.value == id => w
        case _ => throw TransferFailure(Refusal.SourceChanged)
      }
      if (cache == "warm") prime(f,frozen)
      directory { p =>
        val state = if (cache == "cold") "evicted-fixture-buffers-fresh-jvm-os-uncontrolled" else "same-worker-primed-first-pages"
        println(s"VOLUME fixture=$label cache=$state filesystem=${Files.getFileStore(p).`type`()} newVolume=true; cache condition at startup, not cold storage for subsequent phases; reader-only and assembly are separate invocations")
        walk(s"$label/$state",f,frozen,meter,p,profile,sample)
      }
    }
  }
  def run(args: Array[String]): Unit = {
    if (args.headOption.contains("child")) { child(args(1),args(2).toInt,args(3),args(4).toBoolean,UUID.fromString(args(5)),args(6).toBoolean,args(7)); return }
    val (shape,n,profile,cache) = args.toVector match {
      case Vector(s,n,mode,c) if Set("wall","profile")(mode) && Set("cold","warm")(c) => (s,n.toInt,mode == "profile",c)
      case _ => throw new IllegalArgumentException("expected: initialized|product|historical|diverse population wall|profile cold|warm (one owned cell)")
    }
    source()
    withPlant(shape,n) { (f,frozen,_) =>
      if (cache == "cold") cold(f.config.jdbcUrl.split('/').last)
      val name = PostgresTransferThroughput.getClass.getName.stripSuffix("$")
      val process = new ProcessBuilder(Path.of(sys.props("java.home"),"bin","java").toString,"-cp",sys.props("java.class.path"),name,
        "child",f.schema.stripPrefix("fence_"),f.config.embedding.dimensions.toString,s"$shape-$n",profile.toString,frozen.request.id.value.toString,(shape=="historical" && n>=100000).toString,cache)
      val child = process.inheritIO().start()
      try {
        require(child.waitFor(1,java.util.concurrent.TimeUnit.DAYS),s"measurement did not finish in one day: $shape/$n")
        require(child.exitValue()==0,s"baseline child failed: $shape/$n profile=$profile")
      } finally if (child.isAlive) {
        child.destroy()
        if (!child.waitFor(5,java.util.concurrent.TimeUnit.SECONDS)) child.destroyForcibly()
      }
    }
  }
}
