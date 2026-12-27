package chronicle.storage.clickhouse

import chronicle.storage.transfer.*
import ponygirls.clickhouse.{Engines,Wire,WireRequest,WireAnswer,WireLost}
import java.nio.charset.StandardCharsets.UTF_8
import java.util.concurrent.atomic.{AtomicBoolean,AtomicInteger,AtomicReference}
import scala.concurrent.duration.*
import chronicle.storage.transfer.Manifest.{Kind as Logical, *}

final class ClickHouseTransferControlTest extends ClickHouseTransferFixture {
  test("late physical damage leaves earlier products fenced and refuses consumption of the altered frame") { ClickHouseFixture { fixture =>
    val t = target(fixture)
    val source = new FrozenMemory(t.id, authority)
    val r = source.reservation
    run(t.importer.reserve(source.admit(t.importer)))
    val copied = copyTo(t.importer, source, !_.phase.isInstanceOf[Phase.Copy])
    val one = Bounds(1, batches.bytes)
    refused(Refusal.Limit,Some(Logical.User))(run(t.importer.fill(r,copied,Bounds(1,1))))
    assertEquals(run(t.importer.journal(r)),copied)
    val beforeLast = authority.dropRight(1).foldLeft(copied)((p, _) => run(t.importer.fill(r,p,one)).next)
    val lost = new AtomicBoolean(true)
    val faulty = new Target(fixture,fixture.over(wire => new Wire { def send(req: WireRequest): WireAnswer = {
      val answer = wire.send(req)
      if (ClickHouseFixture.text(req).startsWith("INSERT INTO control ") && new String(req.body,UTF_8).contains("\"kind\":\"" + ClickHouseTransferRows.Journal + "\"") && lost.compareAndSet(true,false))
        throw new java.io.IOException("synthetic loss of the last validation reply")
      answer
    }}),Engines.Units)
    refused(Refusal.Interrupted)(run(faulty.importer.fill(r,beforeLast,one)))
    val receipt = run(t.importer.committed(r,beforeLast.sequence)).get
    val (engine,wire) = fixture.recorded(); val reopen = new Target(fixture,engine,Engines.Units)
    val earlier = wire.requests.size; assertEquals(run(reopen.importer.fill(r,beforeLast,one)),receipt)
    assert(!wire.requests.drop(earlier).exists(req => ClickHouseFixture.text(req).contains(s"FROM ${ClickHouseTransferRows.AuthorityTable.name}")))
    val last = receipt.next
    val previous = t.physical.current()
    val table = ClickHouseTransferRows.AuthorityTable.name
    // Same physical corruption as the protocol's damaged-last-row case, but between the final slice and its seal.
    fixture.db.command(s"INSERT INTO $table SELECT * FROM $table ORDER BY source DESC, ordinal DESC LIMIT 1 SETTINGS insert_deduplicate = 0")
    assertEquals(t.physical.current(), previous)
    var at = last
    val result = intercept[TransferFailure] {
      while (at.phase != Phase.Ready) at = run(t.importer.fill(r, at, one)).next
    }
    assertEquals(result.code, Refusal.InvalidBytes)
    assertEquals(result.kind, Some(Logical.Epochs))
    val reopened = target(fixture)
    assert(run(reopened.engine.read(Users.all)).nonEmpty)
    assert(run(reopened.engine.read(ClickHouseTransferAuthority.epochs)).isEmpty)
    assertEquals(run(reopened.importer.standing(Some(r.id))), TargetStanding.Reserved(r, at))
    refused(Refusal.NotReady)(run(reopened.importer.exporting(batches)(ReadbackWitness.scan(source.manifest, _, batches))))
    val ordinary = fixture.storage()
    refused(Refusal.NotReady)(ordinary.start(deployment, _ => ()))
    refused(Refusal.NotReady)(ordinary.writing(_.put(EpochRow.row(ChronicleKinds.SecurityKey, 1))))
    refused(Refusal.NotReady)(ordinary.staging(_.open(ChronicleTables.Values, "ordinary", "test")))
    refused(Refusal.NotReady)(run(ordinary.collect(quiet)))
    assertEquals(run(reopened.importer.disable(source.cancel)).id, r.id)
  }}
  private def receipts(expected: Int,count: Int): Vector[Record] = Vector(authority.head,Record.Epochs(expected,0)) ++
    (1 to count).map(TestReceiptFamily.record)
  private def targetWith(f: ClickHouseFixture,family: TestReceiptFamily,bound: Bounds = batches): Target =
    new Target(f,f.engine(),Engines.Units,bound,Placement.Store,Vector(family))
  test("a Files declaration with no extents is refused on an empty matching target") { ClickHouseFixture { f =>
    val placement = Placement.Files(chronicle.storage.transfer.Fixtures.fileRoot)
    val t = new Target(f,f.engine(),Engines.Units,batches,placement)
    val source = new FrozenMemory(t.id,authority,batches,placement)
    refused(Refusal.Placement)(source.admit(t.importer)); assert(run(t.importer.standing()).isInstanceOf[TargetStanding.Empty])
  }}
  test("run bounds are bound on reopen and a prepared page is never trimmed") { ClickHouseFixture { f =>
    val one = Bounds(1,batches.bytes); val t = new Target(f,f.engine(),Engines.Units,one)
    val source = new FrozenMemory(t.id,authority,one); run(t.importer.reserve(source.admit(t.importer)))
    val before = head(f); val r = source.reservation
    refused(Refusal.Deployment)(run(target(f).importer.commit(source.incoming(Progress.Initial))))
    val tooLarge = ImportUnit.prepare(r,Progress.Initial,Page(authority.take(2),None),batches)
    refused(Refusal.Limit,Some(Logical.User))(run(t.importer.commit(tooLarge)))
    assertEquals(head(f),before); assertEquals(run(t.importer.journal(r)),Progress.Initial)
  }}
  test("reverse coverage refuses both the empty receipt family and a later-sorting extra before installing any user") {
    for (n <- Vector(0,2)) ClickHouseFixture { f =>
      val family = new TestReceiptFamily(false,None,batches.bytes); val t = targetWith(f,family)
      val source = new FrozenMemory(t.id,receipts(1,n)); run(t.importer.reserve(source.admit(t.importer)))
      refused(Refusal.InvalidDensity,Some(Logical.IngestReceipt))(ready(t.importer,source))
      assert(run(t.engine.read(Users.all)).isEmpty)
    }
  }
  test("preflight tests the whole native receipt datum and a primary group crossing a census page, before any reservation") { ClickHouseFixture { f =>
    val size = canonicalJson(TestReceiptFamily.record(1).result.asInstanceOf[Value.SemanticJson].json).size.toLong
    for ((max,limit,n) <- Vector((size-1,2,1),(size,2,3))) {
      val family = new TestReceiptFamily(false,Some(limit),max); val bound = Bounds(2,batches.bytes)
      val t = targetWith(f,family,bound); val source = new FrozenMemory(t.id,receipts(n,n),bound)
      val error = refused(Refusal.Limit,Some(Logical.IngestReceipt))(source.admit(t.importer))
      assertEquals(error.range,Some(rangeOf(key(TestReceiptFamily.record(n))))); assert(run(t.importer.standing()).isInstanceOf[TargetStanding.Empty])
    }
  }}
  test("native-sized alternative cuts across census pages and joint products are priced before reserve") { ClickHouseFixture { f =>
    val b = Bounds(2,BlockBytes); val t = new Target(f,f.engine(),Engines.Units,b)
    val records = (1 to 4).map { i => val id = TestReceiptFamily.uuid(i)
      val text = if (i == 2 || i == 3) "\\" * 140000 else "short"
      val result = chronicle.api.Result.Mutation(chronicle.api.MutationReceipt(id,text,None))
      Record.Mutation("owner",id,digest.hex,Value.SemanticJson(chronicle.Wire.encode(chronicle.api.Result.codecJson,result)),None)
    }.toVector
    val all = Vector(authority.head,Record.Epochs(1,1)) ++ records
    val safer = Bounds(1,b.bytes); val single = new Target(f,f.engine(),Engines.Units,safer)
    new FrozenMemory(single.id,all,safer).admit(single.importer)
    val source = new FrozenMemory(t.id,all,b); val e = refused(Refusal.Limit,Some(Logical.Mutation))(source.admit(t.importer))
    assertEquals(e.range,Some(rangeOf(key(records(2))))); assert(run(t.importer.standing()).isInstanceOf[TargetStanding.Empty])
    val units = Engines.Units.copy(rows = 14)
    def importer(pair: Boolean) = new Target(f,f.engine(units),units,batches,Placement.Store,Vector(new TestReceiptFamily(pair,None,batches.bytes)))
    val separate = importer(false); val receiptsOnly = new FrozenMemory(separate.id,receipts(2,2)); receiptsOnly.admit(separate.importer)
    val joint = importer(true); refused(Refusal.Limit,Some(Logical.IngestReceipt))(receiptsOnly.admit(joint.importer))
    assert(run(joint.importer.standing()).isInstanceOf[TargetStanding.Empty])
    // Actually realize the costly legal cut: the two receipts end two separate Copy units,
    // so joint promotion must unname both complete physical frames in its final block.
    val fit = units.copy(rows = units.rows+1); val exact = new Target(f,f.engine(fit),fit,batches,Placement.Store,Vector(new TestReceiptFamily(true,None,batches.bytes)))
    val cut = new FrozenMemory(exact.id,receipts(2,2),Bounds(1,batches.bytes)); run(exact.importer.reserve(cut.admit(exact.importer)))
    var at = copyTo(exact.importer,cut,!_.phase.isInstanceOf[Phase.Copy]); var installed = Option.empty[NativeCost.ClickHouse]
    while (at.phase != Phase.Ready) {
      val entry = run(exact.importer.fill(cut.reservation,at,batches)); val proof = entry.evidence.asInstanceOf[CommitEvidence.ClickHouse]
      if (proof.stages.nonEmpty) installed = Some(proof.cost)
      at = entry.next
    }
    assertEquals(installed.map(_.rowVersions),Some(fit.rows.toLong))
  }}
  test("native row JSON must hold a whole frame proof and both private cursor positions before reservation") { ClickHouseFixture { f =>
    val units = Engines.Units.copy(rowJson = 4096); val small = Bounds(4,batches.bytes)
    val groups = (1 to 48).map(i => Record.Group(TestReceiptFamily.uuid(i),"owner",s"friends-$i")).toVector
    val rows = Vector(authority.head,Record.Epochs(1,1)) ++ groups
    val fit = new Target(f,f.engine(units),units,small); new FrozenMemory(fit.id,rows,small).admit(fit.importer)
    // The census's own cuts contain only four hashes. A later legal cut contains all 48.
    val wider = new Target(f,f.engine(units),units,Bounds.Production); val source = new FrozenMemory(wider.id,rows,small)
    val group = refused(Refusal.Limit,Some(Logical.Group))(source.admit(wider.importer)); assert(group.range.nonEmpty)
    val accounts = run(chronicle.storage.transfer.Fixtures.goldenDirectoryAndPreference).map(Record.Account.apply)
    val long = new FrozenMemory(wider.id,Vector(Record.Epochs(1,1)) ++ accounts,small,opaquePrefix = "p" * 3000)
    refused(Refusal.Limit,Some(Logical.Fingerprint))(long.admit(wider.importer))
    assert(run(wider.importer.standing()).isInstanceOf[TargetStanding.Empty])
  }}
  test("opaque account admission prices a permutation not seen in any source page") { ClickHouseFixture { f =>
    import ponygirls.auth.*
    import chronicle.storage.transfer.{Fixtures as F}
    // Directory ids are bounded by the real account writer. Vary a supported configured token
    // name instead; both the primary and the owner lookup contain it in their product rows.
    def managed(n: Int,name: String): Record = {
      val source = new MemoryAccountStorage(F.clock)
      val user = AccountUser("owner","human","owner",Some("owner"),Some(F.testCredential),true,AccountOrigin.Declarative)
      val token = ManagedToken(s"token-$n","owner",Digest.hash(utf8(n.toString)).hex,name,Vector("api"))
      run(source.transaction(_.install(true,DeclaredDirectory(Vector(user),Set.empty),Vector(user),Some(Vector(token)))))
      Record.Account(F.accountRows(source).find(_.kind == AccountRecord.Tokens).get)
    }
    val rows = Vector(managed(1,"x" * 8000),managed(2,"short"),managed(3,"short"),managed(4,"y" * 8000),Record.Epochs(0,0))
    val one = Bounds(1,30000); val two = Bounds(2,one.bytes)
    val small = new Target(f,f.engine(),Engines.Units,one); new FrozenMemory(small.id,rows,one).admit(small.importer)
    val packed = new Target(f,f.engine(),Engines.Units,two); val source = new FrozenMemory(packed.id,rows,two)
    val err = refused(Refusal.Limit,Some(Logical.Token))(source.admit(packed.importer))
    assert(err.range.nonEmpty); assert(run(packed.importer.standing()).isInstanceOf[TargetStanding.Empty])
  }}
  test("authority pages independently invert a serving declaration, group creation, invitation acceptance and operation replay") { ClickHouseFixture { f =>
    val declared = new chronicle.ArchiveDeclaration {
      def users = deployment.users.map(_.copy(enabled = true)); def accountsEnabled = true
      def profiles = deployment.profiles; def tokens = deployment.tokens
    }
    val engine = f.engine(); val store = f.storage(engine); store.start(declared,_ => ())
    store.mutations.mutate("owner") { u => u.created(group,"native friends"); u.invited(invite,group,"reserved"); u.receipted(request,digest.hex,None)(response) }
    val until = java.time.Instant.parse(store.mutations.groups("reserved").invitations.find(_.id == invite).get.expiresAt)
    store.mutations.mutate("reserved")(_.accepted(invite,group))
    val expected = declared.users.map(u => Record.User(u.id,u.login,u.enabled,u.credential)).toVector ++ Vector(Record.Group(group,"owner","native friends"),
      Record.Member(group,"owner"),Record.Member(group,"reserved"),Record.Invite(invite,group,"reserved",until,true),
      Record.Mutation("owner",request,digest.hex,Value.SemanticJson(chronicle.Wire.encode(chronicle.api.Result.codecJson,response)),None),
      Record.Epochs(store.security(),store.indexing()))
    val t = target(f); val auth = ClickHouseTransferAuthority.deployment(declared)
    val source = new FrozenMemory(t.id,expected,declarationHash = auth.identity); val h = t.physical.current().get
    val fixed: ExportWitness.Target = ExportWitness.Target(source.reservation,NativeHead(t.id,h.sequence,utf8(h.id)))
    val reader = new ClickHouseTransferAuthority(auth,Engines.config(f.db,Engines.Units),batches)
    for (k <- expected.map(_.kind).distinct) {
      val page = run(engine.read(v => reader.page(v,fixed,k,None,batches)))
      assertEquals(page.records,expected.filter(_.kind == k).sortBy(key)(using keyOrder))
    }
    val admin = run(engine.read(v => Users.get(v,"owner"))).get
    store.writing(_.put(UserRow.row(admin.copy(admin = !admin.admin))))
    val changed = t.physical.current().get; val now: ExportWitness.Target = fixed.copy(head = NativeHead(t.id,changed.sequence,utf8(changed.id)))
    refused(Refusal.InvalidRecord,Some(Logical.User))(run(engine.read(v => reader.page(v,now,Logical.User,None,batches))))
    store.writing { v => v.put(UserRow.row(admin)); v.put(ponygirls.clickhouse.Row(ponygirls.auth.clickhouse.AccountKinds.SessionId,"orphan","missing",ponygirls.clickhouse.Columns.empty)) }
    val orphan = t.physical.current().get; val bad: ExportWitness.Target = now.copy(head = NativeHead(t.id,orphan.sequence,utf8(orphan.id)))
    refused(Refusal.MissingLink,Some(Logical.BrowserSession))(run(engine.read { v =>
      var pos = reader.checkProducts(v,bad,None,batches); while (pos.nonEmpty) pos = reader.checkProducts(v,bad,pos,batches)
    }))
  }}
  test("a store that holds an identity of provider sign-in is refused at the first step of the authority's check; without one that step is taken") { ClickHouseFixture { f =>
    val declared = new chronicle.ArchiveDeclaration {
      def users = deployment.users.map(_.copy(enabled = true)); def accountsEnabled = true
      def profiles = deployment.profiles; def tokens = deployment.tokens
    }
    val engine = f.engine(); val store = f.storage(engine); store.start(declared,_ => ())
    val t = target(f); val auth = ClickHouseTransferAuthority.deployment(declared)
    val source = new FrozenMemory(t.id,Vector.empty,declarationHash = auth.identity)
    def witness: ExportWitness.Target = { val h = t.physical.current().get; ExportWitness.Target(source.reservation,NativeHead(t.id,h.sequence,utf8(h.id))) }
    val reader = new ClickHouseTransferAuthority(auth,Engines.config(f.db,Engines.Units),batches)
    val without = witness
    run(engine.read(v => reader.checkProducts(v,without,None,batches)))
    store.writing(_.put(ponygirls.clickhouse.Row(ponygirls.auth.clickhouse.AccountKinds.Identity,"0"*64,"{}",ponygirls.clickhouse.Columns.empty)))
    val held = witness
    refused(Refusal.SourceLayout,None)(run(engine.read(v => reader.checkProducts(v,held,None,batches))))
  }}
  test("a supplied group larger than the frozen census refuses in the family validation step with a closed owner link") { ClickHouseFixture { f =>
    val family = new TestReceiptFamily(false,Some(2),batches.bytes); val t = targetWith(f,family)
    val source = new FrozenMemory(t.id,receipts(2,2)); val r = source.reservation
    run(t.importer.reserve(source.admit(t.importer))); val start = copyTo(t.importer,source,_.phase == Phase.Copy(Logical.IngestReceipt,None))
    val p = source.incoming(start).page; val extra = ImportUnit.prepare(r,start,p.copy(records = p.records :+ TestReceiptFamily.record(3)),batches)
    run(t.importer.commit(extra)); val copied = copyTo(t.importer,source,!_.phase.isInstanceOf[Phase.Copy]); val user = run(t.importer.fill(r,copied,batches))
    val epoch = run(t.importer.fill(r,user.next,batches)); val control = run(t.importer.fill(r,epoch.next,batches))
    refused(Refusal.Limit,Some(Logical.IngestReceipt))(run(t.importer.fill(r,control.next,batches)))
    assertEquals(run(t.importer.journal(r)),control.next); assert(run(t.engine.read(Users.all)).isEmpty)
  }}
  test("a product namespace that fits staging but not its required intent refuses before reservation") { ClickHouseFixture { f =>
    val units = Engines.Units.copy(rowJson = 4096)
    val family = new TestReceiptFamily(false,None,batches.bytes,"n" * units.rowJson)
    val t = new Target(f,f.engine(units),units,batches,Placement.Store,Vector(family))
    val source = new FrozenMemory(t.id,receipts(1,1))
    run(t.importer.preflight(source.reservation,source.manifest,source).attempt) match {
      case Left(e: TransferFailure) => assertEquals(e,TransferFailure(Refusal.Limit,Some(Logical.IngestReceipt),Some(rangeOf(key(TestReceiptFamily.record(1))))))
      case Left(e) => throw e
      case Right(a) =>
        run(t.importer.reserve(a)); val copied = copyTo(t.importer,source,!_.phase.isInstanceOf[Phase.Copy])
        refused(Refusal.Limit,Some(Logical.IngestReceipt))(fill(t.importer,source,copied))
        fail("the product intent did not fit; admission must refuse before reserving this target")
    }
    assert(run(t.importer.standing()).isInstanceOf[TargetStanding.Empty])
  }}
  test("blocked native mutation receipts reblock independently, across real field predecessors and several physical INSERTs in one copy") {
    val mutations = (1 to 3).map { i =>
      val id = TestReceiptFamily.uuid(i); val answer = chronicle.api.Result.Mutation(chronicle.api.MutationReceipt(id,"x" * (BlockBytes + i),Some(group)))
      id -> StoredMutation(digest.hex,answer,Option.when(i % 2 == 0)(token))
    }.toVector
    val parents = ClickHouseFixture { donor =>
      val db = donor.engine(); run(db.createTables(Nil)); run(db.write(v => mutations.foreach((id,m) => v.put(MutationRow.row("owner",id,m)))))
      mutations.flatMap { (id,original) =>
        val retained = run(db.read(v => MutationRow.get(v,"owner",id))).get
        assert(retained == original)
        val bytes = canonicalJson(chronicle.Wire.encode(chronicle.api.Result.codecJson,original.result))
        val m = Record.Mutation("owner",id,original.digest,Value.Blocked(ValueForm.SemanticJson,ValueRef(bytes.size,Digest.hash(bytes))),original.token)
        m +: bytes.grouped(BlockBytes).zipWithIndex.map((block,i) => Record.ValueBlock(key(m),ValueField.Result,i.toLong * BlockBytes,block)).toVector
      }
    }
    ClickHouseFixture { f =>
      val t = target(f); val source = new FrozenMemory(t.id,authority ++ parents); val r = source.reservation
      run(t.importer.reserve(source.admit(t.importer))); val at = copyTo(t.importer,source,_.phase == Phase.Copy(Logical.ValueBlock,None))
      val page = source.incoming(at); val committed = run(t.importer.commit(page)); val native = committed.evidence.asInstanceOf[CommitEvidence.ClickHouse]
      assert(native.stages.size > 1); assertEquals(committed.digest,page.digest); assertEquals(committed.next,page.next)
      val reopen = target(f); fill(reopen.importer,source,committed.next)
      run(reopen.importer.exporting(batches)(ReadbackWitness.scan(source.manifest,_,batches)))
      mutations.foreach((id,m) => assert(run(reopen.engine.read(v => MutationRow.get(v,"owner",id))).contains(m)))
      val (id,original) = mutations.head
      val altered = original.copy(result = chronicle.api.Result.Mutation(chronicle.api.MutationReceipt(id,"y" * (BlockBytes+1),Some(group))))
      run(reopen.engine.write(_.put(MutationRow.row("owner",id,altered))))
      val first = run(reopen.importer.exporting(batches)(_.page(Logical.ValueBlock,None))).records.head.asInstanceOf[Record.ValueBlock]
      assert(first.bytes == canonicalJson(chronicle.Wire.encode(chronicle.api.Result.codecJson,altered.result)).take(BlockBytes))
      refused(Refusal.ManifestMismatch)(run(reopen.importer.exporting(batches)(ReadbackWitness.scan(source.manifest,_,batches))))
      run(reopen.engine.write(_.delete(ChronicleKinds.Mutation.name,ChronicleKinds.Mutation.key("owner",id))))
      refused(Refusal.ManifestMismatch)(run(reopen.importer.exporting(batches)(ReadbackWitness.scan(source.manifest,_,batches))))
      val extra = TestReceiptFamily.uuid(99)
      run(reopen.engine.write { v => v.put(MutationRow.row("owner",id,original)); v.put(MutationRow.row("owner",extra,original)) })
      refused(Refusal.ManifestMismatch)(run(reopen.importer.exporting(batches)(ReadbackWitness.scan(source.manifest,_,batches))))
    }
  }
  test("lost separate product INSERTs never publish half a dependency pair; lost final block is read-only replay") { ClickHouseFixture { f =>
    val family = new TestReceiptFamily(true,None,batches.bytes)
    val horizon = 16.seconds; val units = Engines.Units.copy(duration = horizon / 2)
    val arm = new AtomicReference(""); val pending = new AtomicInteger(0)
    def observing() = new Target(f,f.over(inner => new Wire {
      def send(req: WireRequest): WireAnswer = {
        val sql = ClickHouseFixture.text(req); val mode = arm.get()
        val insert = sql.startsWith(s"INSERT INTO ${family.table.name} ")
        val finalBlock = sql.startsWith("INSERT INTO control ") && new String(req.body,UTF_8).contains("\"kind\":\"" + family.naming + "\"")
        if ((mode == "lost-insert" && insert && pending.decrementAndGet() == 0) || (mode == "lost-final" && finalBlock)) {
          arm.set(""); inner.send(req); if (finalBlock) throw new java.io.IOException("synthetic stop after the final block") else throw WireLost(WireLost.Reason.Connection)
        } else if (mode == "before-final" && finalBlock) { arm.set(""); throw new java.io.IOException("synthetic stop before the final block") }
        else inner.send(req)
      }
    },units),units,batches,Placement.Store,Vector(family))
    val initial = observing(); val source = new FrozenMemory(initial.id,receipts(3,3)); val r = source.reservation
    run(initial.importer.reserve(source.admit(initial.importer))); var at = copyTo(initial.importer,source,!_.phase.isInstanceOf[Phase.Copy])
    def names(kind: String) = run(initial.engine.read(_.range(ponygirls.clickhouse.KeyRange(kind,"",None,10,false))))
    while (names(ClickHouseTransferRows.Named).exists(n => n.body.contains("\"kind\":\"Epochs\""))) at = run(initial.importer.fill(r,at,batches)).next
    val shared = names(ClickHouseTransferRows.Named).head.key
    val (sweeper,limits) = f.configured(base => base.copy(units = units,collection = base.collection.copy(horizon = horizon,stagingHorizon = horizon,buckets = 1)))
    val ordinary = f.storage(sweeper,config,limits); refused(Refusal.NotReady)(ordinary.start(deployment,_ => ()))
    for ((mode,n) <- Vector("lost-insert" -> 1,"lost-insert" -> 2,"before-final" -> 0)) {
      pending.set(n); arm.set(mode)
      refused(Refusal.Interrupted)(run(observing().importer.fill(r,at,batches)))
      val reopened = observing(); assertEquals(run(reopened.importer.journal(r)),at); assertEquals(run(reopened.importer.committed(r,at.sequence)),None)
      assert(names(family.naming).isEmpty); assert(names(ClickHouseTransferRows.Named).exists(_.key == shared))
    }
    arm.set("lost-final"); refused(Refusal.Interrupted)(run(observing().importer.fill(r,at,batches)))
    val reopened = observing(); val committed = run(reopened.importer.committed(r,at.sequence)).get
    val before = head(f); assertEquals(run(reopened.importer.fill(r,at,batches)),committed); assertEquals(head(f),before)
    assertEquals(names(family.naming).size,2); assert(names(ClickHouseTransferRows.Named).exists(_.key == shared))
    fill(reopened.importer,source,committed.next); assert(names(ClickHouseTransferRows.Named).isEmpty)
    val witness = run(reopened.importer.exporting(batches)(ReadbackWitness.scan(source.manifest,_,batches)))
    val verified = run(reopened.importer.verifyAt(r,witness)); refused(Refusal.NotReady)(run(ordinary.collect(quiet)))
    run(reopened.importer.complete(verified,retire(verified),None))
    def count(table: String) = f.db.rows(s"SELECT count() AS n FROM $table").head.whole("n")
    val productNames = names(family.naming); assert(count(family.table.name) > productNames.size)
    assert(count(ClickHouseTransferRows.FamilyTable.name) > 0)
    run(cats.effect.IO.sleep(horizon*2 + 1.second))
    run(ordinary.collect(quiet)); assertEquals(count(ClickHouseTransferRows.FamilyTable.name),0L)
    // The test product table is deliberately not registered with Chronicle. Give the real collector
    // its fixture-only declaration; production family tables belong in their product's catalogue.
    run(sweeper.collect(List(family.table))); assertEquals(count(family.table.name),productNames.size.toLong)
    assertEquals(run(initial.engine.read(v => productNames.map(family.read(v,_)))),(1 to 3).map(TestReceiptFamily.record).toVector)
  }}

  test("a competing commit between product acknowledgements is not an intent of the pending promotion") { ClickHouseFixture { f =>
    val family = new TestReceiptFamily(true,None,batches.bytes); val armed = new AtomicBoolean(true); val competitor = f.engine()
    val engine = f.over(wire => new Wire { def send(request: WireRequest): WireAnswer = {
      val answer = wire.send(request)
      if (ClickHouseFixture.text(request).startsWith(s"INSERT INTO ${family.table.name} ") && armed.compareAndSet(true,false))
        run(competitor.write(_.put(ponygirls.clickhouse.Row("other","event","",ponygirls.clickhouse.Columns.empty))))
      answer
    }})
    val t = new Target(f,engine,Engines.Units,batches,Placement.Store,Vector(family)); val source = new FrozenMemory(t.id,receipts(2,2)); val r = source.reservation
    run(t.importer.reserve(source.admit(t.importer))); val end = copyTo(t.importer,source,!_.phase.isInstanceOf[Phase.Copy])
    refused(Refusal.TargetChanged)(fill(t.importer,source,end)); assert(!armed.get())
    val reopen = targetWith(f,family); val at = run(reopen.importer.journal(r)); assertEquals(run(reopen.importer.committed(r,at.sequence)),None)
    refused(Refusal.TargetChanged)(run(reopen.importer.fill(r,at,batches)))
    assert(run(competitor.read(_.range(ponygirls.clickhouse.KeyRange(family.naming,"",None,1,false)))).isEmpty)
    assertEquals(run(reopen.importer.disable(source.cancel)).id,r.id)
  }}

}

/** Test-only receipt store. Product requests replay the native ReceiptRow codec. The product key is a
  * directory entry, the immutable value lives in its named stage; there is no shadow archive to export. */
private[clickhouse] final class TestReceiptFamily(pair: Boolean, groupMax: Option[Int],maxDatum: Long,namespacePrefix: String = "", paddedBytes: Int = 0,
  priceSiblings: (Record,Int) => Int = (_,n) => n) extends ClickHouseTransferKindSeam {
  import cats.effect.IO
  import chronicle.api.IngestReceipt
  import chronicle.storage.transfer.ImportClosure.*
  import ClickHouseTransferKindSeam.*
  import io.circe.{Codec,Json}
  import ponygirls.clickhouse.{Columns,KeyRange,ReadView,Row,StageNames,StagedColumn,StagedRow,StagedTable,StagedValue}
  import java.util.UUID
  var groupObserved: StageView => Unit = _ => ()
  val family = FamilyOrder.Archive
  val kinds = Set(Logical.IngestReceipt)
  val naming = "ch.test.receipt"
  private val prefixCensus = new ClickHouseTransferControlPrefixes(Bounds.Production.bytes,Bounds.Production.bytes)
  val table = StagedTable("ch_test_receipt",List(StagedColumn.Text("value")),List(StageNames.s1(naming)))
  val tables = Vector(table)
  val groups = groupMax.toVector.map(n => Logical.IngestReceipt -> GroupLimit(2,n,Bounds.Production.bytes)).toMap
  private final case class Payload(owner: String,source: String,request: UUID,digest: String,result: Json)
  private given Codec[Payload] = Codec.forProduct5("owner","source","request","digest","result")(Payload.apply)(s => (s.owner,s.source,s.request,s.digest,s.result))
  private def bad: Nothing = throw TransferFailure(Refusal.InvalidRecord,Some(Logical.IngestReceipt))
  private def payload(r: Record): Payload = r match {
    case Record.IngestReceipt(o,s,i,d,Value.SemanticJson(j)) => Payload(o,s,i,d,j)
    case _ => bad
  }
  private def checked(r: Record): (Row,Payload) = {
    val p = payload(r); val b = canonicalJson(p.result)
    if (b.size > maxDatum) throw TransferFailure(Refusal.Limit,Some(r.kind),Some(rangeOf(key(r))))
    val receipt = chronicle.Wire.decode(IngestReceipt.codecJson,p.result)
    if (receipt.requestId != p.request || canonicalJson(chronicle.Wire.encode(IngestReceipt.codecJson,receipt)) != b) bad
    ReceiptRow.row(p.digest,receipt) -> p
  }
  def stage(row: Record): NativeRow = {
    val p = payload(row); NativeRow(summon[Codec[Payload]].apply(p),Vector(NativeIdentity(naming,p.request.toString)))
  }
  def restore(kind: Logical, native: Json): Record = {
    val p = native.as[Payload].getOrElse(bad); Record.IngestReceipt(p.owner,p.source,p.request,p.digest,Value.SemanticJson(p.result))
  }
  def cost(r: Record,source: FrozenRecord): IO[Cost] = {
    val others = if (pair) source.source.page(r.kind,Some(Cursor(r.kind,source.source.witness.snapshot,CursorPosition.Keyset(key(r))))).map(_.records.headOption.toVector) else IO.pure(Vector.empty)
    others.map { siblings =>
      val products = (r +: siblings).map(checked)
      val namingRows = products.map((_,p) => name(p,ClickHouseTransferRows.SizedStage))
      // Price each sibling's extra last-use deletions. Separate legal copy cuts can make both
      // products the last users of different frame names, even if they ordinarily share a page.
      val extra = siblings.flatMap { other =>
        val p = ClickHouseTransferStage.prepare(other,source.source.witness.snapshot,_ => this)
        import ClickHouseTransferRows.*
        val frame = slot(Sequence(0)) + "/" + slot(Sequence(0))
        Vector(Index -> p.keyId, Checked -> p.keyId, Named -> frame, Remaining -> frame) ++ p.unique.map(Claim -> _)
      }
      val inserts = products.map { (row,p) =>
        val statement = product(row,p); val (content,frames,chars) = ClickHouseTransferPromotion.evidence(statement)
        InsertCost(table,statement.namespace,statement.source,statement.rows.size,chars,content.length,frames.map(_.length).max,utf8(naming + ":" + p.request.toString).size)
      }
      val changes = namingRows.iterator.map(Measure.of).sum + extra.iterator.map(Measure.deletion).sum
      val joinedRead = siblings.iterator.map(s => ClickHouseTransferStage.prepare(s,source.source.witness.snapshot,_ => this).frameBytes).sum
      Cost(namingRows.size+extra.size,changes+joinedRead,namingRows.map(RawFiles.maxControlLine).max,products.size,
        inserts.map(_.characters).sum,inserts,0,Set.empty,priceSiblings(r,siblings.size))
    }
  }
  def validate(v: StageView,row: Record,pos: Option[Bytes]): Option[Bytes] = {
    checked(row)
    if (groupMax.nonEmpty && payload(row).request == TestReceiptFamily.uuid(1)) {
      val group = v.group(row.kind,key(row).parts.take(2)); val revisions = group.map(r => ReceiptRow.value(checked(r)._1)._2.revision).sorted
      if (!revisions.zipWithIndex.forall((revision,i) => revision == i+1)) throw TransferFailure(Refusal.InvalidDensity,Some(row.kind))
      groupObserved(v)
    }; None
  }
  /** Fixture convention: the security epoch declares how many successive historical receipts belong to
    * this owner/source. Both sweeps explicitly seek once more past the expected last child. */
  def coverage(v: StageView,pos: Option[Bytes]): Option[Bytes] = {
    val epochs = v.get(Link.Exact(key(Record.Epochs(0,0)))).get.asInstanceOf[Record.Epochs]
    val previous = pos.fold(0)(p => java.nio.ByteBuffer.wrap(p.toArray).getInt)
    def k(i: Int) = key(TestReceiptFamily.record(i))
    val after = Option.when(previous > 0)(k(previous)); val expected = Option.when(previous < epochs.security)(k(previous+1))
    val actual = v.next(Logical.IngestReceipt,Vector.empty,after).map(key)
    cover(CoverageStep(Logical.IngestReceipt,after,expected,actual)).map(_ => java.nio.ByteBuffer.allocate(4).putInt(previous+1).array.toVector)
  }
  private def name(p: Payload,id: String) = Row(naming,p.request.toString,"",Columns.empty.copy(s1 = id,s2 = p.source,a1 = Vector(p.owner)))
  private def product(r: Row,p: Payload) = ProductInsert(table,namespacePrefix + p.owner,p.request.toString,Vector(StagedRow(0,List(StagedValue.Text(r.body.padTo(paddedBytes,' '))))))
  def promote(u: ReadView,v: StageView,row: Record,pos: Option[Bytes]): Promotion = {
    val extra = if (pair) v.next(row.kind,key(row).parts.take(2),Some(key(row))).toVector else Vector.empty
    val products = (row +: extra).map(checked)
    Promotion(products.map(product),
      (unit,acks) => products.zip(acks).foreach((p,a) => unit.put(name(p._2,a.id))),None,extra.map(key))
  }
  def read(unit: ReadView,n: Row): Record.IngestReceipt = {
    val owner = n.columns.a1.head
    val rows = unit.staged(table,namespacePrefix + owner,n.key,n.columns.s1,0,2)
    val body = rows match { case Vector(StagedRow(0,List(StagedValue.Text(text)))) => text; case _ => throw TransferFailure(Refusal.InvalidBytes,Some(Logical.IngestReceipt)) }
    val (digest,r) = ReceiptRow.value(Row(ReceiptRow.kind.name,n.key,body,Columns.empty))
    if (r.requestId.toString != n.key) bad
    Record.IngestReceipt(owner,n.columns.s2,r.requestId,digest,Value.SemanticJson(chronicle.Wire.encode(IngestReceipt.codecJson,r)))
  }
  def page(u: ReadView,at: ExportWitness.Target,k: Logical,after: Option[Cursor],bounds: Bounds): Page = {
    val last = after.map(_.position.asInstanceOf[CursorPosition.Keyset].last.parts.last.asInstanceOf[Part.Id].value.toString)
    val rows = prefixCensus.narrowed(u,at.head).range(KeyRange(naming,"",last,bounds.records,false)).map(read(u,_)); Page(rows,rows.lastOption.map(r => Cursor(k,at.snapshot,CursorPosition.Keyset(key(r)))))
  }
  def productBlock(u: ReadView,at: ExportWitness.Target,o: BlockObligation,n: Long): Bytes = bad
  def checkProducts(u: ReadView,at: ExportWitness.Target,pos: Option[Bytes],bounds: Bounds): Option[Bytes] = None
}
private[clickhouse] object TestReceiptFamily {
  def uuid(n: Int) = new java.util.UUID(0,n)
  def record(n: Int): Record.IngestReceipt = {
    val receipt = chronicle.api.IngestReceipt(uuid(n),uuid(0),n,uuid(n+1))
    Record.IngestReceipt("owner","source",receipt.requestId,Digest.hash(utf8(n.toString)).hex,Value.SemanticJson(chronicle.Wire.encode(chronicle.api.IngestReceipt.codecJson,receipt)))
  }
}

/** On-demand H14 measurements. Separate from registered suites so the bulk run can be scheduled in its
  * own quiet interval. Every invocation uses the owned server's fixture; no endpoint argument. */
private[clickhouse] object ClickHouseTransferMeasurements extends ClickHouseTransferFixtureData {
  def main(args: Array[String]): Unit = {
    eligible() // scheduling, before opening a database or starting a measurement
    args.toList match {
    case "commits" :: Nil => control()
    case "page" :: n :: Nil if Set("32","256")(n) => pages(n.toInt)
    case "group" :: Nil => groupCeiling()
    case "authority" :: n :: Nil if Set("production","ceiling")(n) => authoritySeeks(n == "ceiling")
    case _ => throw new IllegalArgumentException("expected commits, page 32|256, group, or authority production|ceiling")
    }
  }
  private def client(f: ClickHouseFixture,w: Wire) = new ponygirls.clickhouse.ClickHouseClient(w,f.db.name,Engines.config(f.db,Engines.Units).statements,() => java.util.UUID.randomUUID().toString)
  private def receipts(expected: Int,count: Int) = Vector(authority.head,Record.Epochs(expected,0)) ++ (1 to count).map(TestReceiptFamily.record)
  private val loadCeiling = sys.env.get("CHRONICLE_TRANSFER_MEASURE_LOAD").fold(90.0)(_.toDouble.min(90.0))
  private def eligible(): String = {
    val until = Deadline.now + 10.minutes
    var load = loadNow
    while (load.toDouble >= loadCeiling && until.hasTimeLeft()) { Thread.sleep(1000L); load = loadNow }
    require(load.toDouble < loadCeiling,"measurement not started: host load"); load
  }
  private def loadNow = java.nio.file.Files.readString(java.nio.file.Path.of("/proc/loadavg")).takeWhile(_ != ' ')
  private def peakBytes(f: ClickHouseFixture) = f.db.rows("SELECT sum(bytes_on_disk) AS bytes FROM system.parts WHERE active AND database = currentDatabase()").head.whole("bytes")
  private def control(): Unit = ClickHouseFixture { f =>
    val (engine,wire) = f.recorded(); val ordinary = f.storage(engine); ordinary.start(deployment,_ => ())
    ordinary.writing(v => v.put(v.get(ChronicleKinds.Layout.name,ChronicleKinds.LayoutKey).get))
    val load = eligible(); val before = wire.requests.size; val start = System.nanoTime()
    for (n <- 1 to 64) ordinary.writing(_.put(EpochRow.row(ChronicleKinds.SecurityKey,n)))
    val seconds = (System.nanoTime()-start)/1e9; val sent = wire.requests.drop(before); val commits = sent.count(r => ClickHouseFixture.named(r) == "block")
    assertEquals(ordinary.security(),64L); assertEquals(commits,64)
    println(s"transfer-control commits=$commits seconds=$seconds commits/s=${commits/seconds} statements=${sent.size} load=$load")
  }
  private def pages(size: Int): Unit = ClickHouseFixture { f =>
    var observed: MeasuredWire = null
    val abandon = new AtomicBoolean(false)
    val engine = f.over(w => { observed = new MeasuredWire(w); new Wire { def send(req: WireRequest): WireAnswer = {
      val answer = observed.send(req)
      if (ClickHouseFixture.text(req).startsWith(s"INSERT INTO ${ClickHouseTransferRows.AuthorityTable.name} ") && abandon.compareAndSet(true,false)) throw WireLost(WireLost.Reason.Connection)
      answer
    }}}); val b = Bounds.Production
    val t = new Target(f,engine,Engines.Units,b,physicalClient = Some(client(f,observed)))
    val groups = (1 to size).map(i => Record.Group(TestReceiptFamily.uuid(i),"owner",s"friends-$i")).toVector
    val source = new FrozenMemory(t.id,Vector(authority.head,Record.Epochs(1,1)) ++ groups,b); val r = source.reservation
    run(t.importer.reserve(source.admit(t.importer)))
    var maxDisk = 0L; def sample(): Unit = maxDisk = maxDisk.max(peakBytes(f))
    def timed(label: String)(op: => JournalEntry): JournalEntry = {
      val previous = head(f); val load = eligible(); observed.clear(); val start = System.nanoTime(); val entry = op; val seconds = (System.nanoTime()-start)/1e9
      val evidence = entry.evidence.asInstanceOf[CommitEvidence.ClickHouse]; val cost = evidence.cost; val requests = observed.sent
      val rows = f.db.rows(s"SELECT kind,key,body,s1,s2,a1,a2,deleted FROM control WHERE seq > $previous AND seq <= ${evidence.head.generation}")
      val physicalBytes = rows.map(r => if (r.text("kind") == "commit") Measure.HeaderBytes else if (r.whole("deleted") != 0) Measure.deletion(r.text("kind"),r.text("key")) else
        Measure.of(ponygirls.clickhouse.Row(r.text("kind"),r.text("key"),r.text("body"),ponygirls.clickhouse.Columns.empty.copy(s1 = r.text("s1"),s2 = r.text("s2"),a1 = r.texts("a1"),a2 = r.texts("a2"))))).sum
      println(s"transfer-page shape=$size phase=$label seconds=$seconds rows/s=${size/seconds} finalVersions=${cost.rowVersions} finalBytes=${cost.chargedBytes} allVersions=${rows.size} allBytes=$physicalBytes stagedRows=${cost.stagedRows} characters=${cost.statementCharacters} statements=${requests.size} readRows=${requests.map(_.readRows).sum} readBytes=${requests.map(_.readBytes).sum} load=$load")
      sample(); entry
    }
    val at = copyTo(t.importer,source,_.phase == Phase.Copy(Logical.Group,None)); val prepared = source.incoming(at); abandon.set(true)
    refused(Refusal.Interrupted)(run(t.importer.commit(prepared))); sample()
    timed("stage")(run(t.importer.commit(prepared)))
    val copied = copyTo(t.importer,source,!_.phase.isInstanceOf[Phase.Copy]); val user = run(t.importer.fill(r,copied,b)); val validated = timed("validate")(run(t.importer.fill(r,user.next,b)))
    import ClickHouseTransferRows.{given,*}
    assertEquals(run(engine.read(v => unpack[SealProgress](lookup(v,State,RunningSeal).body).evidence.orderedCount)),size+1L)
    var pos = validated.next
    while (run(engine.read(Users.all)).isEmpty) pos = run(t.importer.fill(r,pos,b)).next
    val installed = timed("promote")(run(t.importer.fill(r,pos,b))); assertEquals(run(engine.read(_.range(ChronicleKinds.Group.page()(None,size+1)))).size,size); sample()
    val load = eligible(); fill(t.importer,source,installed.next); val before = peakBytes(f); sample()
    assertEquals(run(engine.read(_.range(ChronicleKinds.Group.page()(None,size+1)))).size,size)
    val physical = f.db.rows(s"SELECT count() AS n FROM ${ClickHouseTransferRows.AuthorityTable.name}").head.whole("n"); assert(physical >= 2L*size)
    println(s"transfer-peak shape=$size observedActiveBytes=$maxDisk readyBytes=$before scratchRows=$physical abandonedAttempts=1 load=$load")
    val checked = run(t.importer.exporting(b)(ReadbackWitness.scan(source.manifest,_,b))); run(t.importer.verifyAt(r,checked))
  }
  private def groupCeiling(): Unit = ClickHouseFixture { f =>
    val b = Bounds.Production; val family = new TestReceiptFamily(false,Some(Engines.Units.rows),b.bytes)
    // The limit belongs to the actual frame shape. Price one additional native address batch so the
    // near-bound case does not degenerate to reading a whole parent prefix once per individual key.
    var sum = 0L; var largest = 0L; var address = 0L; var n = 0; var full = false
    while (!full) {
      val p = ClickHouseTransferStage.prepare(TestReceiptFamily.record(n+1),digest,_ => family)
      val latest = ClickHouseTransferStage.locators(p,"0" * 41,0,digest,p.frameBytes).head
      largest = largest.max(p.frameBytes); address = address.max(Measure.of(latest))
      if (sum + p.frameBytes + largest + address*(n+1).min(b.records) > b.bytes) full = true
      else { sum += p.frameBytes; n += 1 }
    }
    var wire: MeasuredWire = null; val engine = f.over(w => { wire = new MeasuredWire(w); wire.capturing = false; wire })
    val t = new Target(f,engine,Engines.Units,b,Placement.Store,Vector(family),Some(client(f,wire))); val source = new FrozenMemory(t.id,receipts(n,n),b); val r = source.reservation
    run(t.importer.reserve(source.admit(t.importer)))
    val copied = copyTo(t.importer,source,!_.phase.isInstanceOf[Phase.Copy]); val owner = run(t.importer.fill(r,copied,b)).next
    val epoch = run(t.importer.fill(r,owner,b)).next; val probes = run(t.importer.fill(r,epoch,b)).next
    family.groupObserved = v => {
      for ((label,i) <- Vector("early" -> 1,"late" -> (n-1))) {
        val load = loadNow; val before = wire.sent.size; val start = System.nanoTime()
        val prior = key(TestReceiptFamily.record(i)); val next = v.next(prior.kind,Vector.empty,Some(prior))
        val ms = (System.nanoTime()-start)/1e6; val delta = wire.sent.drop(before)
        assertEquals(next.map(key),Some(key(TestReceiptFamily.record(i+1))))
        println(s"transfer-stage-seek where=$label rows=$n statements=${delta.size} readRows=${delta.map(_.readRows).sum} readBytes=${delta.map(_.readBytes).sum} ms=$ms load=$load")
      }
    }
    val load = eligible(); wire.capturing = true; val start = System.nanoTime(); val checked = run(t.importer.fill(r,probes,b)); val elapsed = (System.nanoTime()-start)/1e9
    val unitRead = wire.sent; wire.capturing = false
    assertEquals(run(t.importer.journal(r)),checked.next); assert(run(engine.read(Users.all)).isEmpty)
    println(s"transfer-group rows=$n frameBytes=$sum workingAddressBytes=${address*b.records} seconds=$elapsed statements=${unitRead.size} readRows=${unitRead.map(_.readRows).sum} readBytes=${unitRead.map(_.readBytes).sum} load=$load")
    ClickHouseFixture { other =>
      val capped = new Target(other,other.engine(),Engines.Units,b,Placement.Store,Vector(family))
      val oneMore = new FrozenMemory(capped.id,receipts(n+1,n+1),b)
      refused(Refusal.Limit,Some(Logical.IngestReceipt))(oneMore.admit(capped.importer))
      assert(run(capped.importer.standing()).isInstanceOf[TargetStanding.Empty])
    }
  }
  private def authoritySeeks(ceiling: Boolean): Unit = ClickHouseFixture { f =>
    var wire: MeasuredWire = null; val engine = f.over(w => { wire = new MeasuredWire(w); wire.capturing = false; wire })
    val store = f.storage(engine); store.start(deployment,_ => ())
    def datum(i: Int) = { val id = TestReceiptFamily.uuid(i); val result = chronicle.api.Result.Mutation(chronicle.api.MutationReceipt(id,"CreateGroup",Some(group)))
      MutationRow.row("owner",id,StoredMutation(digest.hex,result,None)) }
    val sample = datum(1); val n = if (ceiling) (Bounds.Production.bytes / Measure.of(sample)).toInt else 86
    (1 to n).grouped(Bounds.Production.records).foreach(page => store.writing(v => page.map(datum).foreach(v.put)))
    val t = target(f); val r = new FrozenMemory(t.id,authority).reservation; val h = t.physical.current().get
    val at: ExportWitness.Target = ExportWitness.Target(r,NativeHead(t.id,h.sequence,utf8(h.id)))
    val reader = new ClickHouseTransferAuthority(binding,Engines.config(f.db,Engines.Units),Bounds.Production)
    for ((label,last) <- Vector("early" -> 0,"late" -> (n-1))) {
      val after = Option.when(last>0)(Cursor(Logical.Mutation,at.snapshot,CursorPosition.Keyset(Key(Logical.Mutation,Vector(Part.Text("owner"),Part.Id(TestReceiptFamily.uuid(last)))))))
      val load = eligible(); wire.clear(); wire.capturing = true; val start = System.nanoTime()
      val page = run(engine.read(v => reader.page(v,at,Logical.Mutation,after,Bounds(1,Bounds.Production.bytes))))
      val ms = (System.nanoTime()-start)/1e6; val metrics = wire.sent; wire.capturing = false
      assertEquals(page.records.head.asInstanceOf[Record.Mutation].request,TestReceiptFamily.uuid(last+1))
      println(s"transfer-authority prefix rows=$n charged=${n*Measure.of(sample)} where=$label statements=${metrics.size} readRows=${metrics.map(_.readRows).sum} readBytes=${metrics.map(_.readBytes).sum} ms=$ms load=$load")
    }
  }
}
