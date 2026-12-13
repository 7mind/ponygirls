package chronicle.storage.transfer

import cats.effect.unsafe.implicits.global
import chronicle.{PostgresTransferFence,PostgresFrozenTransferRead,Sql,StorageFailure,PostgresFrozenTransferBatch as N, PostgresTransferOrderDirectory as D, PostgresTransferOrderSeam as O, PostgresTransferBlockSeam as B}
import java.nio.file.{Files,Path}
import scala.util.Using
import scala.jdk.CollectionConverters.*
import Manifest.*
import PostgresTransferFenceFixture.*

final class PostgresTransferDirectoryRangeTest extends munit.FunSuite {
  private def base[A](use: Path=>A): A = {
    val path=Files.createTempDirectory("directory-range")
    try use(path) finally Using.resource(Files.walk(path))(_.iterator().asScala.toVector.reverse.foreach(Files.delete))
  }
  private val k=Kind.Message
  private def pos(n: Long): N.Position = N.Position.Native(O.Frontier.At(0,O.Address(Vector(B.Coordinate.Number(n)),None),None,None))
  private val start=N.Position.Native(O.Frontier.Start)
  private val end=N.Position.Native(O.Frontier.End)
  private def refuse(code: Refusal)(act: => Any): Unit = assertEquals(intercept[TransferFailure](act).code,code)

  test("an empty consumed range reopens at its native key; an older replay binds the interior, not just the endpoints") {
    owned { fixture =>
      fixture.db.initialize(); val fence=current(fixture.db); val f=fence.freeze(request()).unsafeRunSync()
      base { path =>
        def opened[A](use: (N.Handle,N.Borrowed)=>A): A = Using.resource(D.open(path,f,Set(k),Set.empty)) { d =>
          fence.readFrozen(f) { s => d.borrow(s,f,_=>None) { b =>
            while (d.prepareStep()==B.DirectoryState.Checking) ()
            use(d,b)
          }}.unsafeRunSync()
        }
        val step=opened { (_,b) =>
          assertEquals(b.position(k,N.Pass.Recording),None)
          val a=N.Advance(b.binding(k),start,pos(5),digest("1,3,5"),b.dependencies(Set.empty,Set.empty)); b.record(a,Vector.empty); a
        }
        opened { (_,b) =>
          assertEquals(b.position(k,N.Pass.Recording),Some(pos(5)))
          b.record(step.copy(before=pos(5),through=end,ordered=digest("7")),Vector.empty)
        }
        opened { (d,b) =>
          b.record(step,Vector.empty)
          refuse(Refusal.JournalDivergence)(b.record(step.copy(ordered=digest("1,4,5")),Vector.empty))
          refuse(Refusal.JournalGap)(b.record(step.copy(before=pos(4)),Vector.empty))
          assertEquals(b.position(k,N.Pass.Recording),Some(end)); assertEquals(b.position(k,N.Pass.Comparison),None)
          b.compare(step.copy(through=end,ordered=digest("1,3,5,7")),Vector.empty); d.publish(); assertEquals(d.seek(None),None)
        }
      }
    }
  }
  private val family=Kind.Message
  private val origin: ArchiveOrigin.Epoch=ArchiveOrigin.Epoch(Fixtures.id(21))
  private def item(n: Int,text: String): B.PreparedField = {
    val bytes=utf8(text); val parent=Key(family,Vector(Part.Archive(origin),Part.Num(n)))
    B.PreparedField(B.Entry(parent,ValueField.Message,ValueForm.SemanticJson,ValueRef(bytes.size,Digest.hash(bytes)),
      B.Locator(Vector(B.Coordinate.Id(origin.id),B.Coordinate.Number(n)))),B.Grid.Datum)
  }
  private def reference(f: B.PreparedField): N.Reference = N.Reference(f.entry.parent,f.entry.field,f.entry.form,f.entry.ref)
  private def step(b: N.Borrowed,from: N.Position,to: N.Position,ordered: String) =
    N.Advance(b.binding(k),from,to,digest(ordered),b.dependencies(Set.empty,Set.empty))
  private final class Cut extends RuntimeException
  private final class Volume(val fixture: PostgresTransferFenceFixture.Fixture,val f: Frozen,val path: Path,val kinds: Set[Kind],val observer: String=>Unit) {
    val fence=current(fixture.db)
    def open[A](use: N.Handle=>A): A = Using.resource(D.configured(D.SortBudget,observer).open(path,f,Set(k),kinds))(use)
    def unit[A](d: N.Handle)(use: N.Borrowed=>A): A = fence.readFrozen(f) { s=> d.borrow(s,f,id=>locked(s,id))(use) }.unsafeRunSync()
    def recover(d: N.Handle): Unit = {
      var state=unit(d)(_=>d.prepareStep()); while (state==B.DirectoryState.Checking) state=unit(d)(_=>d.prepareStep())
    }
    def reopened[A](use: (N.Handle,N.Borrowed)=>A): A = open { d=> recover(d); unit(d)(b=>use(d,b)) }
  }
  private def locked(s: PostgresTransferFence.ReadSession,oid: Long): Option[O.HeapFile] = {
    val name=Sql.one(s.connection,"SELECT relname FROM pg_catalog.pg_class WHERE oid=?::bigint::oid",oid)(_.getString(1))
    name.flatMap { n=> Sql.exec(s.connection,s"LOCK TABLE ONLY ${s.table(n)} IN ACCESS SHARE MODE")
      Sql.one(s.connection,"""SELECT c.oid::bigint, CASE WHEN reltablespace=0 THEN d.dattablespace ELSE reltablespace END::bigint,
        pg_catalog.pg_relation_filenode(c.oid)::bigint FROM pg_catalog.pg_class c JOIN pg_catalog.pg_database d ON d.datname=current_database() WHERE c.oid=?::bigint::oid""",oid)(r=>O.HeapFile(r.getLong(1),r.getLong(2),r.getLong(3))) }
  }
  private def withFrozen[A](use: (PostgresTransferFenceFixture.Fixture,Frozen)=>A): A = owned { fix=>fix.db.initialize(); val f=current(fix.db).freeze(request()).unsafeRunSync(); use(fix,f) }
  private def cursor(f: Frozen,k: Key,field: ValueField,offset: Long) = Cursor(Kind.ValueBlock,ExportWitness.Source(f).snapshot,
    CursorPosition.Keyset(Key(Kind.ValueBlock,Vector(Part.Parent(k),Part.Num(field.ordinal),Part.Num(offset)))))

  for (matching<-Vector(false,true)) test(s"all observed native writes recover exactly one prefix, comparison=$matching") {
    withFrozen { (fix,f)=>
      val one=item(2,"\"" + ("x" * BlockBytes) + "\""); val two=item(5,"\"" + ("é" * BlockBytes) + "\"")
      def run(stop: Option[Int]): Vector[String] = base { path=>
        val cuts=Vector.newBuilder[String]; var i=0; var armed=false; var cut=""
        val v=new Volume(fix,f,path,Set.empty,s=>if(armed && s!="read-run" && s!="spill") {
          cuts+=s; i+=1; if(stop.contains(i)) { cut=s; throw new Cut } })
        def write(b: N.Borrowed,last: Boolean): Unit = {
          val a=if(last) step(b,pos(2),end,"3,4,5") else step(b,start,pos(2),"0,1,2")
          b.record(a,Vector(if(last) two else one))
        }
        def compare(b: N.Borrowed,last: Boolean): Unit = {
          val a=if(last) step(b,pos(4),end,"3,2,1,0") else step(b,start,pos(4),"5,4")
          b.compare(a,Vector(reference(if(last) one else two)))
        }
        v.open { d=>v.recover(d); v.unit(d)(write(_,false))
          if(matching) { v.unit(d)(write(_,true)); v.unit(d)(compare(_,false)) }
          armed=true
          def action(): Unit = v.unit(d)(b=>if(matching) compare(b,true) else write(b,true))
          if(stop.nonEmpty) intercept[Cut](action()) else action(); armed=false
        }
        v.open { d=>v.recover(d); v.unit(d) { b=>
          val p=b.position(k,if(matching) N.Pass.Comparison else N.Pass.Recording)
          val prior=if(matching) pos(4) else pos(2)
          if(cut=="renamed") assert(Set(Some(prior),Some(end)).contains(p))
          else assertEquals(p,Some(if(cut.isEmpty || cut=="committed") end else prior))
          if(matching) compare(b,true) else write(b,true)
        }; if(!matching) { v.unit(d)(compare(_,false)); v.unit(d)(compare(_,true)) }
        v.unit(d) { _=>d.publish(); assertEquals(d.seek(None).map(_.entry),Some(one.entry))
          assertEquals(d.seek(Some(cursor(f,one.entry.parent,ValueField.Message,BlockBytes))).map(_.entry),Some(two.entry))
          assertEquals(d.seek(Some(cursor(f,two.entry.parent,ValueField.Message,2L*BlockBytes))),None) }
        }; cuts.result()
      }
      val cuts=run(None); assert(cuts.contains("range-data-forced") && cuts.contains("replacement-forced") && cuts.contains("renamed") && cuts.contains("committed"))
      cuts.indices.foreach(i=>run(Some(i+1)))
    }
  }
  test("independent reverse obligations reject omissions, extras, repeats, and same-length substitutions without consuming a suffix") {
    withFrozen { (fix,f)=>
      val a=item(1,"x" * (BlockBytes+1)); val b=item(4,"y" * (BlockBytes+1)); val c=item(7,"z" * (BlockBytes+1))
      for ((record,reverse)<-Vector(Vector(a)->Vector(a,b), Vector(a,b,c)->Vector(a,b),Vector(a,b)->Vector(a,a),
        Vector(a,b)->Vector(a,b.copy(entry=b.entry.copy(ref=a.entry.ref))),Vector(a,b)->Vector(a,c))) base { path=>
        val v=new Volume(fix,f,path,Set.empty,_=>()); v.reopened((_,loan)=>loan.record(step(loan,start,end,"0..7"),record))
        v.reopened { (d,loan)=>refuse(Refusal.ManifestMismatch)(loan.compare(step(loan,start,end,"7..0"),reverse.map(reference)))
          assertEquals(loan.position(k,N.Pass.Comparison),None); refuse(Refusal.NotReady)(d.publish()) }
      }
    }
  }
  test("dense and native positions have distinct modes; a saved borrow, index and partition have no authority") {
    withFrozen { (fix,f)=>base { path=>
      val v=new Volume(fix,f,path,Set(k),_=>()); val zero=O.Step(O.Frontier.Start,O.Frontier.End,Vector.empty,Vector.empty,Set.empty)
      v.open { d=> v.recover(d); v.fence.readFrozen(f) { s=>
        val p=d.order.partition(f,k,id=>locked(s,id)); p.prepare(zero); p.compare(zero) }.unsafeRunSync()
        for (fail<-Vector(false,true)) {
          var loan: N.Borrowed=null; var ix: O.Index=null; var p: O.Partition=null
          def use(): Unit = v.unit(d) { b=>loan=b; ix=b.order; p=ix.partition(f,k,_=>None)
            assertEquals(p.state,O.State.Complete); if(fail) throw new Cut }
          if(fail) intercept[Cut](use()) else use()
          refuse(Refusal.NotReady)(loan.position(k,N.Pass.Recording)); refuse(Refusal.NotReady)(ix.partition(f,k,_=>None)); refuse(Refusal.NotReady)(p.seek(None,1))
        }
        val page=Page(Vector.empty,None); d.record(k,None,Bounds.Production,B.ParentPage(PostgresFrozenTransferRead.ReadPage(page,0,0,0),Vector.empty))
      }
      v.reopened { (d,b)=>assertEquals(b.position(k,N.Pass.Recording),Some(N.Position.Dense(B.Coverage.End)))
        refuse(Refusal.JournalGap)(b.record(step(b,start,end,"none"),Vector.empty)); b.compare(step(b,start,end,"none"),Vector.empty); d.publish() }
      v.open { d=>refuse(Refusal.NotReady)(d.prepareStep()); v.recover(d); refuse(Refusal.NotReady)(d.seek(None)); v.unit(d)(_=>assertEquals(d.seek(None),None)) }
    }}
  }
  private def withMessages[A](bodies: Vector[String],scratch: Option[java.util.UUID]=None)(use: (PostgresTransferFenceFixture.Fixture,Frozen,java.util.UUID,RevisionId,RevisionId)=>A): A = owned { fix=>
    fix.db.initialize(); val seed=new chronicle.PostgresArchive(fix.db,fix.config).ingest("a",chronicle.Fixtures.snapshot()); val epoch=uuid()
    fix.db.transaction { c=>Sql.exec(c,"INSERT INTO ch_epochs(id,session_id,raw_path) VALUES (?,?,'new')",epoch,seed.sessionId)
      scratch.foreach(id=>Sql.exec(c,"INSERT INTO ch_epochs(id,session_id,raw_path) VALUES (?,?,'scratch')",id,seed.sessionId))
      bodies.zipWithIndex.foreach((body,i)=>Sql.exec(c,"INSERT INTO ch_epoch_messages(epoch,position,message_id,value) VALUES (?,?,?,jsonb_build_object('id',?::text,'text',?::text))",epoch,i,s"m$i",s"m$i",body))
      Sql.exec(c,"""INSERT INTO ch_revisions(session_id,revision,epoch,envelope,message_count,record_count,raw_bytes,message_bytes,fragment_count,raw_state,message_chain,message_time)
        SELECT session_id,revision+1,?,envelope,?,record_count,raw_bytes,message_bytes,fragment_count,raw_state,message_chain,message_time FROM ch_revisions WHERE session_id=? AND revision=?""",epoch,bodies.size,seed.sessionId,seed.revision)
    }
    use(fix,current(fix.db).freeze(request()).unsafeRunSync(),epoch,RevisionId(seed.sessionId,seed.revision+1),RevisionId(seed.sessionId,seed.revision))
  }
  private type Selected=(java.util.UUID,Int,RevisionId)
  private def positions(s: PostgresTransferFence.ReadSession): Vector[Selected] = Sql.rows(s.connection,s"""SELECT m.epoch,m.position,r.session_id,r.revision FROM ONLY ${s.table("ch_epoch_messages")} m
    JOIN ONLY ${s.table("ch_revisions")} r ON r.epoch=m.epoch AND m.position<r.message_count ORDER BY m.epoch,m.position""")(r=>(r.getObject(1,classOf[java.util.UUID]),r.getInt(2),RevisionId(r.getObject(3,classOf[java.util.UUID]),r.getInt(4)))).toVector
  private def readMessage(s: PostgresTransferFence.ReadSession,e: java.util.UUID,i: Int,cut: RevisionId) = {
    val origin=ArchiveOrigin.Epoch(e); val p=Key(k,Vector(Part.Archive(origin),Part.Num(i))); val c=new chronicle.PostgresFrozenTransferArchive.UnitRead(s,k,Placement.Store)
    val loc=chronicle.PostgresFrozenTransferArchive.epochLocator(c,p,cut)
    val value=chronicle.PostgresTransferDatumRenderer.admit(s,k,chronicle.PostgresFrozenTransferArchive.datum(c,p,ValueField.Message,loc,false)).prove()
    val field=Option.when(value.ref.length>BlockBytes)(B.PreparedField(B.Entry(p,ValueField.Message,ValueForm.SemanticJson,value.ref,loc),B.Grid.Datum))
    val id=value.json.hcursor.get[String]("id").toOption.get
    Record.Message(origin,i,id,field.fold[Value](Value.SemanticJson(value.json))(_=>Value.Blocked(ValueForm.SemanticJson,value.ref))) -> field
  }
  private def ids(keys: Vector[Selected]): String=keys.map((e,i,_)=>s"$e:$i").mkString(",")
  private def fields(s: PostgresTransferFence.ReadSession,keys: Vector[Selected]): Vector[B.PreparedField]=keys.flatMap((e,i,cut)=>readMessage(s,e,i,cut)._2)
  private def native(e: java.util.UUID,i: Int): N.Position=N.Position.Native(O.Frontier.At(0,O.Address(Vector(B.Coordinate.Id(e),B.Coordinate.Number(i)),None),None,None))
  private def checked[A](v: Volume,d: N.Handle)(use: (PostgresTransferFence.ReadSession,N.Borrowed)=>A): A=v.fence.readFrozen(v.f)(s=>d.borrow(s,v.f,id=>locked(s,id))(b=>use(s,b))).unsafeRunSync()
  private def compareAndPublish(v: Volume): Unit=v.open { d=>v.recover(d); checked(v,d) { (s,b)=>
    val cuts=Sql.rows(s.connection,s"SELECT epoch,session_id,revision,message_count FROM ONLY ${s.table("ch_revisions")} ORDER BY session_id DESC,revision DESC")(r=>(r.getObject(1,classOf[java.util.UUID]),RevisionId(r.getObject(2,classOf[java.util.UUID]),r.getInt(3)),r.getInt(4)))
    val keys=cuts.flatMap((e,r,n)=>(0 until n).reverse.map(i=>(e,i,r))).toVector
    b.compare(step(b,start,end,ids(keys)),fields(s,keys).map(reference)); d.publish()
  }}
  // One new checked read per selection, including the final empty seek. Keep its actual continuation flag and bytes.
  private def windows(v: Volume,expected: Int): Vector[Option[(B.Selection,Bytes)]]=v.open { d=>v.recover(d); var next=Option.empty[Cursor]; var done=false
    val trace=Vector.newBuilder[Option[(B.Selection,Bytes)]]; var count=0
    while(!done) { val observed=checked(v,d) { (s,b)=>d.seek(next).map { sel=>
      val reader=new chronicle.PostgresFrozenTransferArchive(v.f,chronicle.PostgresTransferDatumRenderer,b.order,new chronicle.PostgresFrozenTransferArchiveFiles.Reads(None))
      val got=reader.block(s,sel.entry,sel.window); val offset=sel.window match { case B.Window.Datum(n)=>n; case _=>fail("not an epoch message window") }
      next=Some(cursor(v.f,sel.entry.parent,sel.entry.field,offset)); sel->got
    }}; trace+=observed; done=observed.isEmpty; if(!done) { count+=1; assert(count<=expected) } }; trace.result()
  }
  private def heap(s: PostgresTransferFence.ReadSession,relation: String): O.Heap = {
    val table=s.table(relation); val oid=Sql.one(s.connection,s"SELECT '$table'::regclass::oid::bigint")(_.getLong(1)).get
    val file=locked(s,oid).get; val horizon=Sql.one(s.connection,s"SELECT pg_relation_size('$table')/current_setting('block_size')::bigint")(_.getLong(1)).get
    O.Heap(file,horizon)
  }
  for (after<-Vector("resume","cancel","rewrite")) test(s"backend lost after the force of the root: $after") {
    val body="x"*(BlockBytes+9)+"😀"; val original=utf8(s"""{"id":"m0","text":"$body"}""")
    withMessages(Vector(body)) { (fix,f,_,_,_)=>base { path=>
      var pid=Option.empty[Int]; val orderKind=Kind.Interval
      val v=new Volume(fix,f,path,Set(orderKind),label=>if(label=="replacement-forced") pid.foreach { id=>
        pid=None; Using.resource(fix.connection()) { c=>assert(Sql.one(c,"SELECT pg_catalog.pg_terminate_backend(?,?)",id,1000)(_.getBoolean(1)).contains(true)) } })
      def prepare(volume: Volume): Unit=volume.open { d=>volume.recover(d); volume.fence.readFrozen(f) { s=>
        val zero=O.Step(O.Frontier.Start,O.Frontier.End,Vector.empty,Vector.empty,Set(heap(s,"ch_epoch_messages")))
        val p=d.order.partition(f,orderKind,id=>locked(s,id)); p.prepare(zero); p.compare(zero) }.unsafeRunSync() }
      def advance(volume: Volume,interrupt: Boolean): Unit=volume.open { d=>volume.recover(d); checked(volume,d) { (s,b)=>
        val keys=positions(s); val a=step(b,start,end,ids(keys)).copy(dependencies=b.dependencies(Set(orderKind),Set.empty)); val fs=fields(s,keys)
        if(interrupt) pid=Sql.one(s.connection,"SELECT pg_backend_pid()")(_.getInt(1)); b.record(a,fs) }}
      prepare(v); intercept[StorageFailure](advance(v,true)); assertEquals(pid,None)
      after match {
        case "cancel" => v.fence.beginCancel(f.request.id).unsafeRunSync(); refuse(Refusal.SourceChanged)(v.reopened((d,_)=>d.seek(None)))
        case "rewrite" => Using.resource(fix.connection())(c=>Sql.exec(c,"VACUUM FULL ch_epoch_messages")); refuse(Refusal.SourceChanged)(advance(v,false))
        case _=>v.reopened { (_,b)=>assert(Set(None,Some(end)).contains(b.position(k,N.Pass.Recording))) }; advance(v,false); compareAndPublish(v)
          base { other=>val clean=new Volume(fix,f,other,Set(orderKind),_=>()); prepare(clean); advance(clean,false); compareAndPublish(clean)
            val n=1+(original.size-1)/BlockBytes; val resumed=windows(v,n); val uninterrupted=windows(clean,n); assertEquals(resumed,uninterrupted)
            assertEquals(resumed.flatten.map((sel,_)=>sel.window->sel.more),Vector(B.Window.Datum(0L)->true,B.Window.Datum(BlockBytes.toLong)->false))
            assertEquals(resumed.last,None); assertEquals(resumed.flatten.flatMap(_._2),original) }
      }
    }}
  }
  test("changing only a locator, valid grid or obligation diverges on replay; another volume cannot adopt the step") {
    withFrozen { (fix,f)=>base { path=>
      val v=new Volume(fix,f,path,Set.empty,_=>()); val field=item(8,"R"*(BlockBytes+4)); val a=v.reopened { (_,b)=>
        val a=step(b,start,end,"0..8"); b.record(a,Vector(field)); a }
      v.reopened { (_,b)=>
        refuse(Refusal.JournalDivergence)(b.record(a,Vector(field.copy(entry=field.entry.copy(locator=B.Locator(Vector.empty))))))
        refuse(Refusal.JournalDivergence)(b.record(a,Vector(field.copy(grid=B.Grid.Elements(Vector(B.ElementPosition(0,0),B.ElementPosition(1,2)))))))
        val cmp=step(b,start,end,"8..0"); b.compare(cmp,Vector(reference(field)))
        refuse(Refusal.JournalDivergence)(b.compare(cmp,Vector.empty)); assertEquals(b.position(k,N.Pass.Comparison),Some(end)) }
      base { other=>new Volume(fix,f,other,Set.empty,_=>()).reopened { (_,b)=>
        refuse(Refusal.SourceChanged)(b.record(a,Vector(field))); assertEquals(b.position(k,N.Pass.Recording),None) } }
    }}
  }
  test("a damaged accessed page on a live volume and a truncated committed arena on reopen both refuse") {
    withFrozen { (fix,f)=>base { path=>
      val v=new Volume(fix,f,path,Set.empty,_=>()); val a=item(3,"a"*(BlockBytes+1)); val arena=path.resolve(D.RangeFile)
      v.open { d=>v.recover(d); v.unit(d)(b=>b.record(step(b,start,end,"0..3"),Vector(a))); v.unit(d)(b=>b.compare(step(b,start,end,"3..0"),Vector(reference(a))))
        v.unit(d)(_=>d.publish()); val bytes=Files.readAllBytes(arena)
        // The last copy of the locator is in the matched leaf reached by the published root, not in an obsolete run.
        val offsets=bytes.toVector.sliding(a.entry.ref.sha256.bytes.size).zipWithIndex.collect { case (hash,i) if hash==a.entry.ref.sha256.bytes=>i }.toVector
        assert(offsets.nonEmpty); val bad=bytes.clone(); bad(offsets.last)=(bad(offsets.last)^1).toByte; Files.write(arena,bad)
        refuse(Refusal.JournalDivergence)(v.unit(d)(_=>d.seek(None))); Files.write(arena,bytes)
        Using.resource(java.nio.channels.FileChannel.open(arena,java.nio.file.StandardOpenOption.WRITE))(_.truncate(bytes.length-1))
      }; val before=Files.size(arena); refuse(Refusal.JournalGap)(v.reopened((_,b)=>b.position(k,N.Pass.Recording))); assertEquals(Files.size(arena),before)
    }}
  }
  test("interrupted first range creation cleans only its reserved empty leaf; a foreign sentinel and the lock survive") {
    withFrozen { (fix,f)=>for(foreign<-Vector(false,true)) base { path=>
      val v=new Volume(fix,f,path,Set.empty,label=>if(label=="created:"+D.RangeFile) throw new Cut)
      v.open { d=>v.recover(d); intercept[Cut](v.unit(d)(b=>b.record(step(b,start,end,"one"),Vector.empty))) }
      val leaf=path.resolve(D.RangeFile); assertEquals(Files.size(leaf),0L); val anchor=path.resolve("lock")
      val key=Files.readAttributes(anchor,classOf[java.nio.file.attribute.BasicFileAttributes]).fileKey()
      val sentinel=Array[Byte](17,42); if(foreign) Files.write(leaf,sentinel)
      v.open { d=>def terminal(): Unit=d.cleanup(SourceStanding.Active(f.header.archive),TargetStanding.Disabled(Disabled(f.request.id,f.request.successor,Fixtures.id(70))))
        if(foreign) { refuse(Refusal.SourceLayout)(terminal()); assert(Files.readAllBytes(leaf).sameElements(sentinel)) }
        else { terminal(); assert(!Files.exists(leaf)); assert(!Files.exists(path.resolve("coverage"))) }
        refuse(Refusal.SourceBusy)(D.open(path,f,Set(k),Set.empty)); assertEquals(Files.readAttributes(anchor,classOf[java.nio.file.attribute.BasicFileAttributes]).fileKey(),key)
      }
    }}
  }
  test("a byte cut withholds the blocked edge; reopening returns its original UTF-8 windows and never advances an inadmissible first row") {
    val bodies=Vector("small","q"*180000,"x"*(BlockBytes-20)+"😀tail"+"y"*80)
    val originals=bodies.zipWithIndex.map((v,i)=>utf8(s"""{"id":"m$i","text":"$v"}"""))
    withMessages(bodies) { (fix,f,epoch,cut,seed)=>base { path=>val v=new Volume(fix,f,path,Set.empty,_=>()); val origin=ArchiveOrigin.Epoch(epoch)
      val expected=originals.zipWithIndex.map { (bytes,i)=>val v=if(bytes.size>BlockBytes) Value.Blocked(ValueForm.SemanticJson,ValueRef(bytes.size,Digest.hash(bytes)))
        else Value.SemanticJson(io.circe.Json.obj("id"->io.circe.Json.fromString(s"m$i"),"text"->io.circe.Json.fromString(bodies(i))))
        Record.Message(origin,i,s"m$i",v) }
      def at(r: RevisionId,e: java.util.UUID,i: Int)=N.Position.Native(O.Frontier.At(0,O.Address(Vector(B.Coordinate.Id(r.session),B.Coordinate.Number(r.revision),B.Coordinate.Id(e),B.Coordinate.Number(i)),None),None,None))
      def call[A](fn: (PostgresTransferFence.ReadSession,N.Borrowed)=>A): A = v.open { d=>v.recover(d); checked(v,d)(fn) }
      val prior=call { (s,b)=>val keys=positions(s).filter(_._3==seed); val stop=at(seed,keys.last._1,keys.last._2)
        b.record(step(b,start,stop,ids(keys)),fields(s,keys)); stop }
      val limit=Bounds(3,expected.take(2).map(encode(_).size.toLong).sum)
      call { (s,b)=>val keys=Sql.rows(s.connection,s"SELECT position FROM ONLY ${s.table("ch_epoch_messages")} WHERE epoch=? ORDER BY position LIMIT 3",epoch)(r=>(epoch,r.getInt(1),cut)).toVector
        val values=keys.map((e,i,r)=>readMessage(s,e,i,r)); val framed=new PostgresFrozenTransferRead(v.fence,f).result(k,None,limit,values.map(_._1),true,keys.size,0)
        assertEquals(framed.page.records,expected.take(2)); val n=framed.page.records.size
        b.record(step(b,prior,at(cut,epoch,keys(n-1)._2),ids(keys.take(n))),values.take(n).flatMap(_._2)) }
      val before=at(cut,epoch,1)
      call { (s,b)=>assertEquals(b.position(k,N.Pass.Recording),Some(before)); refuse(Refusal.Limit) {
        val (row,field)=readMessage(s,epoch,2,cut); new PostgresFrozenTransferRead(v.fence,f).result(k,None,Bounds(1,1),Vector(row),false,1,0)
        b.record(step(b,before,end,"2"),field.toVector) }; assertEquals(b.position(k,N.Pass.Recording),Some(before)) }
      call { (s,b)=>val resume=b.position(k,N.Pass.Recording).get
        val (id,n)=resume match {
          case N.Position.Native(O.Frontier.At(0,O.Address(Vector(B.Coordinate.Id(session),B.Coordinate.Number(rev),B.Coordinate.Id(e),B.Coordinate.Number(i)),None),None,None)) if session==cut.session && rev==cut.revision => e->Math.toIntExact(i)
          case _=>fail("unexpected resumed revision key") }
        val keys=Sql.rows(s.connection,s"SELECT position FROM ONLY ${s.table("ch_epoch_messages")} WHERE epoch=? AND position>? ORDER BY position LIMIT 2",id,n)(r=>(id,r.getInt(1),cut)).toVector
        assertEquals(keys.map(_._2),Vector(2)); val rows=keys.map((e,i,r)=>readMessage(s,e,i,r)); assertEquals(rows.map(_._1),expected.drop(2))
        b.record(step(b,resume,end,ids(keys)),rows.flatMap(_._2)) }
      compareAndPublish(v); val trace=windows(v,1+(originals(2).size-1)/BlockBytes); assertEquals(trace.flatten.size,2); assertEquals(trace.last,None)
      assertEquals(trace.flatten.flatMap(_._2),originals(2))
    }}
  }
  test("an identical logical order rebuilt under a new incarnation cannot authorize the old native prefix") {
    withFrozen { (fix,f)=>base { path=>val v=new Volume(fix,f,path,Set(k),_=>()); val zero=O.Step(O.Frontier.Start,O.Frontier.End,Vector.empty,Vector.empty,Set.empty)
      def order(): Unit=v.open { d=>v.recover(d); v.fence.readFrozen(f){ s=>val p=d.order.partition(f,k,id=>locked(s,id)); p.prepare(zero); p.compare(zero) }.unsafeRunSync() }
      order(); val root=path.resolve("coverage"); val dense=Files.readAllBytes(root)
      v.reopened { (_,b)=>b.record(step(b,start,end,"0..2").copy(dependencies=b.dependencies(Set(k),Set.empty)),Vector.empty) }
      val native=Files.readAllBytes(root); val arena=path.resolve(D.RangeFile); val committed=Files.readAllBytes(arena)
      Files.write(root,dense); Files.delete(arena)
      val ord=path.resolve("prepared-order"); Files.delete(ord.resolve("order-state")); Files.delete(ord.resolve("order-runs")); order()
      Files.write(root,native); Files.createFile(arena,java.nio.file.attribute.PosixFilePermissions.asFileAttribute(java.nio.file.attribute.PosixFilePermissions.fromString("rw-------"))); Files.write(arena,committed)
      refuse(Refusal.SourceChanged)(v.reopened((_,b)=>b.position(k,N.Pass.Recording)))
      assert(Files.readAllBytes(arena).sameElements(committed)); assert(Files.readAllBytes(root).sameElements(native))
    }}
  }
  test("an unprovable pending stamp preserves the old root and every byte until the operator removes it") {
    withFrozen { (fix,f)=>for(n<-Vector(1,Digest.hash(Vector.empty).bytes.size-1,Digest.hash(Vector.empty).bytes.size)) base { path=>
      val root=path.resolve("coverage"); var pending=Option.empty[Path]; var armed=false
      val v=new Volume(fix,f,path,Set(k),label=>if(armed && label.startsWith("created:pending-")) {
        val file=path.resolve(label.stripPrefix("created:")); pending=Some(file)
        val bytes=Files.readAllBytes(root).take(n); if(n==Digest.hash(Vector.empty).bytes.size) bytes(0)=(bytes(0)^1).toByte
        Files.write(file,bytes); throw new Cut })
      val first=item(2,"p"*(BlockBytes+1)); val finish=item(5,"q"*(BlockBytes+2)); var old=Option.empty[N.Advance]
      v.open { d=>v.recover(d); v.fence.readFrozen(f){ s=>val p=d.order.partition(f,k,id=>locked(s,id)); val z=O.Step(O.Frontier.Start,O.Frontier.End,Vector.empty,Vector.empty,Set.empty); p.prepare(z); p.compare(z) }.unsafeRunSync()
        v.unit(d) { b=>val a=step(b,start,pos(2),"0,1,2").copy(dependencies=b.dependencies(Set(k),Set.empty)); old=Some(a); b.record(a,Vector(first)) }
      }
      val committed=Files.readAllBytes(root); v.open { d=>v.recover(d); armed=true
        intercept[Cut](v.unit(d)(b=>b.record(step(b,pos(2),end,"3,4,5"),Vector(finish)))); armed=false }
      val file=pending.get; val residue=Files.readAllBytes(file); assertEquals(residue.length,n)
      refuse(Refusal.SourceLayout)(v.open(_=>())); assert(Files.readAllBytes(root).sameElements(committed)); assert(Files.readAllBytes(file).sameElements(residue))
      Files.delete(file)
      v.reopened { (_,b)=>assertEquals(b.position(k,N.Pass.Recording),Some(pos(2))); b.record(old.get,Vector(first))
        refuse(Refusal.JournalDivergence)(b.record(old.get.copy(dependencies=N.Dependencies(Map.empty,Set.empty)),Vector(first)))
        b.record(step(b,pos(2),end,"3,4,5"),Vector(finish)) }
      v.reopened { (d,b)=>b.compare(step(b,start,end,"5..0"),Vector(reference(finish),reference(first))); d.publish()
        assertEquals(d.seek(None).map(_.entry),Some(first.entry)); assertEquals(d.seek(Some(cursor(f,first.entry.parent,ValueField.Message,BlockBytes))).map(_.entry),Some(finish.entry)) }
    }}
  }
  test("an unadmitted inherited seek refuses while the admitted owner is still inside its callback") {
    withFrozen { (fix,f)=>base { path=>val v=new Volume(fix,f,path,Set(k),_=>()); v.open { d=>v.recover(d)
      v.fence.readFrozen(f) { s=>val p=d.order.partition(f,k,id=>locked(s,id)); val z=O.Step(O.Frontier.Start,O.Frontier.End,Vector.empty,Vector.empty,Set.empty); p.prepare(z); p.compare(z) }.unsafeRunSync()
      v.unit(d)(b=>b.record(step(b,start,end,"0"),Vector.empty))
      v.unit(d) { _=>val probe=new java.util.concurrent.FutureTask[Refusal](()=>intercept[TransferFailure](d.seek(None)).code)
        val thread=new Thread(probe); thread.start(); assertEquals(probe.get(5,java.util.concurrent.TimeUnit.SECONDS),Refusal.SourceBusy) }
    }}}
  }
  test("unsorted block metadata exceeding the production sort budget merges without changing the reverse walk's cuts") {
    withFrozen { (fix,f)=>base { path=>
      val bytes=utf8("{\"id\":\"only\",\"text\":\"" + ("x" * BlockBytes) + "\"}"); val value=ValueRef(bytes.size,Digest.hash(bytes))
      val n=3200; def field(i: Int) = { val epoch=Fixtures.id(i); val key=Key(k,Vector(Part.Archive(ArchiveOrigin.Epoch(epoch)),Part.Num(0)))
        B.PreparedField(B.Entry(key,ValueField.Message,ValueForm.SemanticJson,value,B.Locator(Vector(B.Coordinate.Id(epoch),B.Coordinate.Number(0)))),B.Grid.Datum) }
      val ordered=Vector.tabulate(n)(field).sortBy(_.entry.parent)(using keyOrder); var spills=0
      def sequence(fields: Vector[B.PreparedField]): Digest = { val sha=java.security.MessageDigest.getInstance("SHA-256")
        fields.foreach(f=>sha.update(encodeKey(f.entry.parent).toArray)); Digest(sha.digest().toVector) }
      val v=new Volume(fix,f,path,Set.empty,label=>if(label=="spill") spills+=1)
      v.reopened { (_,b)=>b.record(step(b,start,end,"record").copy(ordered=sequence(ordered.reverse)),ordered.reverse) }; assert(spills>0)
      val split=n/3; v.reopened { (_,b)=>b.compare(step(b,start,pos(split),"compare").copy(ordered=sequence(ordered.take(split))),ordered.take(split).map(reference)) }
      v.reopened { (d,b)=>b.compare(step(b,pos(split),end,"compare").copy(ordered=sequence(ordered.drop(split))),ordered.drop(split).map(reference)); d.publish() }
      v.reopened { (d,_)=>assertEquals(d.seek(None).map(_.entry),Some(ordered.head.entry)); val before=ordered(n-2).entry
        assertEquals(d.seek(Some(cursor(f,before.parent,before.field,BlockBytes))).map(_.entry),Some(ordered.last.entry)) }
    }}
  }
  test("real dense partial frontiers reopen as dense for each pass and cannot be continued as native ranges") {
    withFrozen { (fix,f)=>base { path=>val v=new Volume(fix,f,path,Set.empty,_=>()); val snap=ExportWitness.Source(f).snapshot
      def row(n: Int)=Record.Message(origin,n,s"m$n",Value.SemanticJson(io.circe.Json.fromString(s"v$n")))
      val next=Cursor(k,snap,CursorPosition.Keyset(key(row(1)))); val first=Page(Vector(row(1)),Some(next)); val last=Page(Vector(row(3)),None)
      def parent(p: Page)=B.ParentPage(PostgresFrozenTransferRead.ReadPage(p,p.records.size,0,p.records.map(encode(_).size.toLong).sum),Vector.empty)
      v.open { d=>v.recover(d); d.record(k,None,Bounds.Production,parent(first)) }
      v.reopened { (d,b)=>assertEquals(b.position(k,N.Pass.Recording),Some(N.Position.Dense(B.Coverage.After(next))))
        refuse(Refusal.JournalGap)(b.record(step(b,start,end,"1,3"),Vector.empty)); d.record(k,Some(next),Bounds.Production,parent(last)); d.compare(k,None,Bounds.Production,first) }
      v.reopened { (d,b)=>assertEquals(b.position(k,N.Pass.Comparison),Some(N.Position.Dense(B.Coverage.After(next))))
        refuse(Refusal.JournalGap)(b.compare(step(b,start,end,"1,3"),Vector.empty)); d.compare(k,Some(next),Bounds.Production,last); d.publish(); assertEquals(d.seek(None),None) }
    }}
  }
  test("dense comparison rejects a skipped native field before it acknowledges a nonterminal cut") {
    withFrozen { (fix,f)=>base { path=>val v=new Volume(fix,f,path,Set.empty,_=>())
      val a=item(1,"x"*(BlockBytes+1)); val b=item(2,"y"*(BlockBytes+1))
      def row(i: Int,value: Value)=Record.Message(origin,i,s"m$i",value)
      def blocked(i: Int,x: B.PreparedField)=row(i,Value.Blocked(x.entry.form,x.entry.ref))
      val inline=Value.SemanticJson(io.circe.Json.Null); val snap=ExportWitness.Source(f).snapshot
      def at(i: Int)=Cursor(k,snap,CursorPosition.Keyset(key(row(i,inline))))
      v.reopened((_,loan)=>loan.record(step(loan,start,end,"0,1,2,3"),Vector(b,a)))
      v.reopened((d,_)=>d.compare(k,None,Bounds.Production,Page(Vector(row(0,inline)),Some(at(0)))))
      v.reopened { (d,_)=>refuse(Refusal.ManifestMismatch)(d.compare(k,Some(at(0)),Bounds.Production,Page(Vector(row(1,inline),blocked(2,b)),Some(at(2))))) }
      v.reopened { (d,loan)=>assertEquals(loan.position(k,N.Pass.Comparison),Some(N.Position.Dense(B.Coverage.After(at(0)))))
        d.compare(k,Some(at(0)),Bounds.Production,Page(Vector(blocked(1,a),blocked(2,b)),Some(at(2))))
        d.compare(k,Some(at(2)),Bounds.Production,Page(Vector(row(3,inline)),None)); d.publish() }
    }}
  }
  test("the existing locator-size refusal precedes UTF-8 conversion in a range fingerprint") {
    withFrozen { (fix,f)=>base { path=>val v=new Volume(fix,f,path,Set.empty,_=>()); val field=item(1,"x"*(BlockBytes+1))
      val text="\ud800"+("x" * Bounds.Production.bytes.toInt); val oversized=field.copy(entry=field.entry.copy(locator=B.Locator(Vector(B.Coordinate.Text(text)))))
      v.reopened { (_,b)=>refuse(Refusal.Limit)(b.record(step(b,start,end,"1"),Vector(oversized))); assertEquals(b.position(k,N.Pass.Recording),None) }
    }}
  }
  test("normal recovery discards first-range creations and forced, name-synced orphan arenas before coverage replacement") {
    withFrozen { (fix,f)=>val a=item(4,"x"*(BlockBytes+3)); for(label<-Vector("created:"+D.RangeFile,"stamped:"+D.RangeFile,"frame-header","frame-body","range-data-forced","range-names-synced")) base { path=>
      var armed=false; val v=new Volume(fix,f,path,Set.empty,event=>if(armed && event==label) throw new Cut)
      var stopped=Option.empty[N.Advance]; val root=path.resolve("coverage")
      val old=v.open { d=>v.recover(d); val bytes=Files.readAllBytes(root); armed=true
        intercept[Cut](v.unit(d) { b=>val first=step(b,start,end,"0..4"); stopped=Some(first); b.record(first,Vector(a)) }); armed=false; bytes }
      assert(Files.readAllBytes(root).sameElements(old)); v.reopened { (d,b)=>
        assertEquals(b.position(k,N.Pass.Recording),None); assert(!Files.exists(path.resolve(D.RangeFile))); refuse(Refusal.NotReady)(d.publish())
        b.record(stopped.get,Vector(a)) }
      v.reopened { (d,b)=>b.compare(step(b,start,end,"4..0"),Vector(reference(a))); d.publish()
        assertEquals(d.seek(None),Some(B.Selection(a.entry,B.Window.Datum(0),true)))
        assertEquals(d.seek(Some(cursor(f,a.entry.parent,a.entry.field,0))),Some(B.Selection(a.entry,B.Window.Datum(BlockBytes.toLong),false)))
        assertEquals(d.seek(Some(cursor(f,a.entry.parent,a.entry.field,BlockBytes))),None) }
    }}
  }
  test("a published reopened native directory rechecks an exclusively nonemitting heap at the final empty seek") {
    val scratch=uuid(); withMessages(Vector("x"*(BlockBytes+9)),Some(scratch)) { (fix,f,epoch,_,_)=>base { path=>val v=new Volume(fix,f,path,Set.empty,_=>())
      val before=native(scratch,0)
      v.open { d=>v.recover(d); checked(v,d) { (s,b)=>val read=heap(s,"ch_epochs")
        val reject=Sql.one(s.connection,s"""SELECT e.id, EXISTS(SELECT FROM ONLY ${s.table("ch_revisions")} r WHERE r.epoch=e.id)
          FROM ONLY ${s.table("ch_epochs")} e WHERE e.id=?""",scratch)(r=>r.getObject(1,classOf[java.util.UUID])->r.getBoolean(2))
        assertEquals(reject,Some(scratch->false)); b.record(step(b,start,before,scratch.toString).copy(dependencies=b.dependencies(Set.empty,Set(read))),Vector.empty) }
        checked(v,d) { (s,b)=>val keys=positions(s); b.record(step(b,before,end,ids(keys)),fields(s,keys)) }
      }; compareAndPublish(v)
      v.open { d=>v.recover(d); val parent=Key(k,Vector(Part.Archive(ArchiveOrigin.Epoch(epoch)),Part.Num(0)))
        val last=v.unit(d) { _=>val sel=d.seek(Some(cursor(f,parent,ValueField.Message,0))).get; assertEquals(sel.window,B.Window.Datum(BlockBytes.toLong)); assert(!sel.more)
          cursor(f,sel.entry.parent,sel.entry.field,BlockBytes) }
        v.unit(d)(_=>assertEquals(d.seek(Some(last)),None))
        Using.resource(fix.connection())(c=>Sql.exec(c,"VACUUM FULL ch_epochs")); refuse(Refusal.SourceChanged)(v.unit(d)(_=>d.seek(Some(last))))
      }
    }}
  }
  test("an admitted multibyte key and locator larger than a sort run charge replay in both passes") {
    withFrozen { (fix,f)=>base { path=>val kind=Kind.Profile; val fence=current(fix.db); val text="🌾"*70000
      val parent=Key(kind,Vector(Part.Text(text))); val loc=B.Locator(Vector(B.Coordinate.Text(text+"é")))
      val field=B.PreparedField(B.Entry(parent,ValueField.Descriptor,ValueForm.SemanticJson,ValueRef(BlockBytes+1L,digest("plant")),loc),B.Grid.Datum)
      def call[A](fn: (N.Handle,N.Borrowed)=>A): A=Using.resource(D.open(path,f,Set(kind),Set.empty)) { d=>
        def unit[T](use: N.Borrowed=>T)=fence.readFrozen(f)(s=>d.borrow(s,f,_=>None)(use)).unsafeRunSync()
        while(unit(_=>d.prepareStep())==B.DirectoryState.Checking) (); unit(b=>fn(d,b)) }
      val a=call { (_,b)=>val step=N.Advance(b.binding(kind),start,end,Digest.hash(encodeKey(parent)),b.dependencies(Set.empty,Set.empty)); b.record(step,Vector(field)); step }
      call { (_,b)=>b.record(a,Vector(field)); refuse(Refusal.JournalDivergence)(b.record(a,Vector(field.copy(entry=field.entry.copy(locator=B.Locator(Vector(B.Coordinate.Text(text+"è"))))))))
        b.compare(a,Vector(reference(field))) }
      call { (d,b)=>b.compare(a,Vector(reference(field))); refuse(Refusal.JournalDivergence)(b.compare(a,Vector(reference(field).copy(parent=Key(kind,Vector(Part.Text(text+"a")))))))
        d.publish(); assertEquals(d.seek(None).map(_.entry.parent),Some(parent)) }
    }}
  }
}
