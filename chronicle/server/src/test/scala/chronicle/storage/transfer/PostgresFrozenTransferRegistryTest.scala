package chronicle.storage.transfer

import cats.effect.IO
import cats.effect.unsafe.implicits.global
import chronicle.{Fixtures as PgFixtures, Wire as ProductWire, *}
import chronicle.api.*
import chronicle.storage.transfer.Manifest.*
import io.circe.Json
import java.lang.reflect.{InvocationTargetException, Proxy}
import java.nio.charset.StandardCharsets.UTF_8
import java.sql.{Connection, DriverManager}
import java.time.Instant
import java.util.{Base64, Properties, UUID}
import java.util.concurrent.{ConcurrentLinkedQueue, FutureTask, TimeUnit}
import org.postgresql.PGConnection
import ponygirls.auth.{AccountExportSql, AccountRecord, IndexingChoice, IndexingPreferenceSql, IndexingService}
import ponygirls.retrieval.{Adoption, EmbeddingManifest, ManifestDetails, ManifestSource}
import ponygirls.runtime.JdbcConnectionFactory
import scala.concurrent.duration.*
import scala.jdk.CollectionConverters.*
import scala.util.Using

final class PostgresFrozenTransferRegistryTest extends munit.FunSuite {
  import PostgresTransferFenceFixture.*
  private val one = Bounds(1,Bounds.Production.bytes)
  private val wider = Bounds(32,Bounds.Production.bytes)
  private val waitForSession = 10.seconds

  private def run[A](io: IO[A]): A = io.unsafeRunSync()
  private def refusal(io: IO[?]): Refusal = intercept[TransferFailure](run(io)).code
  private def frozen(db: Database): (PostgresTransferFence, Frozen) = {
    val fence = current(db)
    fence -> run(fence.freeze(request()))
  }
  private def scan(reader: PostgresFrozenTransferRegistry, kind: Kind, bounds: Bounds,
    after: Option[Cursor] = None): Vector[Record] = {
    val records = Vector.newBuilder[Record]
    var next = after
    var pages = 0
    var more = true
    while (more) {
      val p = run(reader.page(kind,next,bounds)).page
      records ++= p.records
      next = p.next.map(c => decodeCursor(encodeCursor(c)))
      more = next.nonEmpty
      pages += 1
      assert(pages < 100,"fixture scan did not terminate")
    }
    records.result()
  }

  test("authority pages retain linked directory facts, expiries, epoch and actual mutation replay") {
    owned { f =>
      val bmp = "e\uE000"
      val astral = "e\uD800\uDC00"
      val extra = List(f.config.users.head.copy(id=bmp,login="zz"),f.config.users.head.copy(id=astral,login="aa"))
      val declared = AccountFixtures.switchedOn(f.config.copy(users=f.config.users.map(u => u.copy(enabled=u.id!="c"))++extra))
      val (operator,secret) = AccountFixtures.configured("a")
      val config = declared.copy(staticTokens=List(operator.copy(operateJobs=true)))
      Using.resource(new Database(config,IndexProfileCatalog.current(config))) { db =>
        db.initialize()
        val auth = new Auth(db,config)
        val (_,a) = AccountFixtures.session(auth,"a")
        val (_,b) = AccountFixtures.session(auth,"b")
        val bearer = auth.bearer(secret)
        val mutations = Vector.newBuilder[Record.Mutation]
        def mutate(actor: Identity, login: Identity, op: Operation): UUID = {
          val req = ClientEnvelope(uuid(),op)
          val result = auth.mutate(actor,req).asInstanceOf[Result.Mutation]
          val durable = auth.receipt(login,req.requestId)
          assert(durable == result,"the product did not replay the committed mutation")
          val digest = ProductWire.hash(ProductWire.canonical(ProductWire.encode(Operation.codecJson,op)))
          mutations += Record.Mutation(actor.user.id,req.requestId,digest,Value.SemanticJson(ProductWire.encode(Result.codecJson,durable)),actor.token.map(_.id))
          result.receipt.entityId.get
        }
        val group = mutate(a,a,Operation.CreateGroup("transfer group"))
        val accepted = mutate(a,a,Operation.Invite(group,"b"))
        val seen = auth.groups(b).invitations.find(_.id == accepted).get
        mutate(b,b,Operation.AcceptInvite(accepted,true))
        val open = mutate(a,a,Operation.Invite(group,bmp))
        val directory = new PostgresOwnerMutations(new PostgresAccountUnits(db))
        val openSeen = directory.groups(bmp).invitations.find(_.id == open).get
        val second = mutate(a,a,Operation.CreateGroup("second group"))
        val authority = auth.groups(a).groups
        val archive = new PostgresArchive(db,config)
        val job = archive.ingest("a",PgFixtures.snapshot()).jobId
        val claim = archive.claim(db.profiles.knownProfiles,ClaimScope.AllOwners,60).get
        archive.fail(claim,"model-http")
        mutate(bearer,a,Operation.RetryJob(job))
        val epochs = new PostgresEpochs(db)
        val expectedEpochs = Record.Epochs(epochs.security(),epochs.indexing())
        val expectedUsers = DeclaredUsers.declared(config).map(u => u.id -> u).toMap
        val (fence,witness) = frozen(db)
        val reader = new PostgresFrozenTransferRegistry(fence,witness)
        val expectedMemberKeys = Set(group -> "a",group -> "b",second -> "a")
        val expectedInvites = Set(Record.Invite(accepted,group,"b",Instant.parse(seen.expiresAt),true),
          Record.Invite(open,group,bmp,Instant.parse(openSeen.expiresAt),false))
        val expected = Map[Kind,Vector[Record]](
          Kind.Group -> authority.map(g => Record.Group(g.id,g.ownerId,g.name)).toVector,
          Kind.Member -> expectedMemberKeys.toVector.map((g,u) => Record.Member(g,u)),
          Kind.Invite -> expectedInvites.toVector,
          Kind.Mutation -> mutations.result(),
          Kind.Epochs -> Vector(expectedEpochs))
        expected.foreach { (kind,rows) =>
          val ordered = rows.sortBy(key)(using keyOrder)
          val small = scan(reader,kind,one)
          assert(small == ordered,s"$kind differed from the product observations")
          assert(scan(reader,kind,wider) == ordered,s"$kind changed with the bounds")
        }
        val users = scan(reader,Kind.User,one).collect { case user: Record.User => user }
        assert(users.map(_.id)==Vector("a","b","c",bmp,astral),"users were not in UTF-8 byte order")
        assert(users.forall(u => expectedUsers.get(u.id).exists(d => (u.login,u.enabled,u.credentialIdentity)==(d.login,d.enabled,d.credential))))
        val first = run(reader.page(Kind.User,None,one)).page
        val saved = first.next.map(c => decodeCursor(encodeCursor(c)))
        f.reopened { reopened =>
          val rest = scan(new PostgresFrozenTransferRegistry(reopened,witness),Kind.User,wider,saved)
          assert(first.records ++ rest == users,"a reopened keyset did not resume after its last record")
        }
      }
    }
  }

  test("opaque account kinds end independently, including shortened native preference prefixes and no shadow") {
    owned { f =>
      val enabled = AccountFixtures.switchedOn(f.config)
      val config = enabled.copy(accounts=enabled.accounts.map(a => a.copy(enrollment=a.enrollment.copy(enabled=true))))
      Using.resource(new Database(config,IndexProfileCatalog.current(config))) { db =>
        db.initialize()
        val auth = new Auth(db,config)
        val (session,admin) = AccountFixtures.session(auth,"a")
        val dispatch = new AccountFixtures.Dispatcher(auth)
        dispatch.signUp(AccountFixtures.username())
        val invited = dispatch.request("POST","/admin/enrollments",Some(Json.obj("username" -> Json.fromString(AccountFixtures.username()))),Some(session),Some("a"))
        assertEquals(invited.status,200)
        val token = auth.mutate(admin,ClientEnvelope(uuid(),Operation.MintToken("for transfer",List(Scope.Read,Scope.Raw)))).asInstanceOf[Result.Token].result
        auth.mutate(admin,ClientEnvelope(uuid(),Operation.RevokeToken(token.token.id)))
        db.transaction { c =>
          val own = IndexingPreferenceSql.store(c,IndexingService.Chronicle,config.indexingPolicy)
          own.setChoice("a",IndexingChoice.Disable)
          own.setOverride("a",IndexingChoice.Enable)
          own.setOverride("b",IndexingChoice.Enable)
          IndexingPreferenceSql.store(c,IndexingService.Manure,config.indexingPolicy).setChoice("c",IndexingChoice.Disable)
          Sql.exec(c,s"SET LOCAL search_path TO ${quote(f.outside)},public")
          IndexingPreferenceSql.initialize(c)
          IndexingPreferenceSql.store(c,IndexingService.Chronicle,config.indexingPolicy).setChoice("shadow",IndexingChoice.Disable)
        }
        def exported(service: IndexingService): Vector[AccountRecord] = db.transaction { c =>
          val library = AccountExportSql.on(c,service)
          val out = Vector.newBuilder[AccountRecord]
          var next = Option.empty[String]
          var more = true
          while (more) { val part = library.records(next,8); out ++= part.records; next = part.next; more = next.nonEmpty }
          out.result()
        }
        val expected = exported(IndexingService.Chronicle).groupBy(_.kind)
        val foreign = exported(IndexingService.Manure).filter(_.kind == AccountRecord.Preferences)
        val (fence,witness) = frozen(db)
        val reader = new PostgresFrozenTransferRegistry(fence,witness)
        val kinds = Kind.values.filter(_.accountKind.nonEmpty).toVector
        val times = Vector.newBuilder[(Int,Long,Long,Long)]
        kinds.foreach { kind =>
          val expectedKind = expected(kind.accountKind.get)
          assert(expectedKind.nonEmpty)
          val start = System.nanoTime()
          val measure = run(reader.page(kind,None,wider))
          times += ((measure.candidates,measure.nativeBytes,measure.frameBytes,System.nanoTime()-start))
          val actual = scan(reader,kind,one).collect { case Record.Account(row) => row }
          assertEquals(actual,expectedKind)
          assertEquals(scan(reader,kind,wider),expectedKind.map(Record.Account.apply))
        }
        val first = run(reader.page(Kind.Preference,None,one)).page
        val short = Bounds(wider.records,encode(first.records.head).size.toLong)
        val truncated = run(reader.page(Kind.Preference,None,short)).page
        assert(truncated == first,"byte-shortening did not preserve the native preference position")
        assertEquals(scan(reader,Kind.Preference,wider,truncated.next),expected(AccountRecord.Preferences).drop(1).map(Record.Account.apply))
        val widePreference = run(reader.page(Kind.Preference,None,wider)).page
        assertEquals(widePreference.next,None)
        assert(!widePreference.records.exists { case Record.Account(r) => foreign.contains(r); case _ => false })
        val ledger = db.transaction(EmbeddingLedger.saved).get
        val nextKind = scan(reader,Kind.Adoption,wider).collect { case a: Record.Adoption => a.id }
        assert(nextKind == Vector(ledger.manifest.id),"ending preferences skipped or duplicated an adoption")
        val badIssuer = first.next.get.position match {
          case CursorPosition.Account(_,pos) => first.next.get.copy(position=CursorPosition.Account(uuid(),pos))
          case _ => fail("expected an account position")
        }
        assertEquals(refusal(reader.page(Kind.Preference,Some(badIssuer),one)),Refusal.InvalidCursor)
        assertEquals(refusal(reader.page(Kind.Token,first.next.map(_.copy(kind=Kind.Token)),one)),Refusal.InvalidCursor)
        val observed = times.result()
        val nativeWire = db.transaction(c => Sql.one(c,"""SELECT max(bytes) FROM (
          SELECT sum(octet_length(to_jsonb(t)::text)) bytes FROM ponygirls_account_users t UNION ALL
          SELECT sum(octet_length(to_jsonb(t)::text)) FROM ponygirls_account_sessions t UNION ALL
          SELECT sum(octet_length(to_jsonb(t)::text)) FROM ponygirls_account_tokens t UNION ALL
          SELECT sum(octet_length(to_jsonb(t)::text)) FROM ponygirls_imperative_users t UNION ALL
          SELECT sum(octet_length(to_jsonb(t)::text)) FROM ponygirls_imperative_enrollments t UNION ALL
          SELECT sum(octet_length(to_jsonb(t)::text)) FROM ponygirls_indexing_preferences t) charges""")(_.getLong(1)).get)
        val preference = db.transaction(c => Sql.one(c,"""SELECT max(octet_length(owner_key)),max(pg_column_size(t))
          FROM ponygirls_indexing_preferences t WHERE user_choice IS NOT NULL AND admin_override IS NOT NULL""")(r => r.getInt(1) -> r.getInt(2)).get)
        println(s"frozen-account sample max candidates=${observed.map(_._1).max} nativeCharge=${observed.map(_._2).max} nativeJsonProxy=$nativeWire frameBytes=${observed.map(_._3).max} wallMs=${observed.map(_._4).max/1000000} preferenceOwnerBytes=${preference._1} preferenceTupleBytes=${preference._2}")
      }
    }
  }

  test("successive product adoptions and retargets preserve all registered identities and the ledger's exact bytes") {
    owned { f =>
      val second = f.config.copy(embedding=f.config.embedding.copy(revision="second space",dimensions=4))
      def readFacts(db: Database) = db.transaction(c => (EmbeddingLedger.saved(c).get,EmbeddingSpaceChange.latest(c)))
      f.db.initialize()
      val (first,_) = readFacts(f.db)
      val profile1 = f.db.profiles.preferred
      val profile2 = IndexProfileCatalog.current(second).preferred
      val manifest2 = EmbeddingManifest(profile2.embedding,Some(ManifestDetails("reported model","a"*64,"runtime","float32","pool",64,4,Nil)))
      val (mid,change1) = Using.resource(new Database(second,IndexProfileCatalog.current(second))) { db =>
        val resolution = EmbeddingResolution(Some(first),Adoption.decide(Some(first),Right(manifest2)),ManifestSource.Reported)
        new PostgresLifecycle(db,second,resolution,_ => (),Database.startupCandidateIndexBytes).start(ArchiveDeclaration.of(second,db.profiles),_ => ())
        readFacts(db)
      }
      f.db.initialize()
      val (last,change2) = readFacts(f.db)
      val targets = f.db.transaction(c => f.config.users.map(u => u.id -> OwnerTargets.read(c,u.id,false)).toMap)
      val (fence,witness) = frozen(f.db)
      val reader = new PostgresFrozenTransferRegistry(fence,witness)
      val adoptions = Vector(first,mid,last).zipWithIndex.map { (a,i) =>
        Record.Adoption(EmbeddingLedger.namespace,i+1L,a.manifest.id,Value.Opaque(a.manifest.json.noSpaces.getBytes(UTF_8).toVector),a.source==ManifestSource.Reported,a.adoptedAt)
      }
      val before = System.nanoTime()
      val adoptedPage = run(reader.page(Kind.Adoption,None,wider))
      val wallMs = (System.nanoTime()-before)/1000000
      assert(scan(reader,Kind.Adoption,one)==adoptions,"the ordinal seek disagreed with the observed adoptions")
      assert(adoptedPage.page.records==adoptions,"wide adoption page changed the ledger contents")
      val opaqueBytes = Vector(first,mid,last).map(_.manifest.json.noSpaces.getBytes(UTF_8).length).sum
      println(s"frozen-adoption sample candidates=${adoptedPage.candidates} storedDocumentBytes=$opaqueBytes nativeBytes=${adoptedPage.nativeBytes} frameBytes=${adoptedPage.frameBytes} wallMs=$wallMs")
      val profiles = Vector(profile1,profile2).map(p => Record.Profile(p.profile,p.embedding.id,p.policy.toString,Value.SemanticJson(p.descriptor)))
      assert(scan(reader,Kind.Profile,one)==profiles.sortBy(key)(using keyOrder),"a registered profile was lost or changed")
      val spaces = Vector(profile1,profile2).map(p => Record.Space(p.embedding.id,p.embedding.dimensions,Value.SemanticJson(p.embedding.json)))
      assert(scan(reader,Kind.Space,wider)==spaces.sortBy(key)(using keyOrder),"a registered space or its width was lost or changed")
      val wantTargets = targets.toVector.map((owner,t) => Record.OwnerTarget(owner,t.profile,t.epoch)).sortBy(key)(using keyOrder)
      assert(scan(reader,Kind.OwnerTarget,one)==wantTargets,"an owner target differed from the product read")
      val changes = scan(reader,Kind.SpaceChange,one).collect { case c: Record.SpaceChange =>
        EmbeddingSpaceChange.Record(c.changedAt,c.profile,c.space,c.earlierProfiles,c.owners,c.jobsEnded,c.jobsQueued,c.failuresCarried,c.runsContinued,c.chainsDropped)
      }
      assert(changes==Vector(change1.get,change2.get),"the retargeting history differed from the observations after each start")
    }
  }

  private def randomModel(bytes: Int): String = {
    val data = new Array[Byte](bytes)
    new java.util.Random(47L).nextBytes(data)
    Base64.getEncoder.withoutPadding().encodeToString(data)
  }

  test("a product profile crosses the inline boundary and survives a reopened block copy") {
    owned { f =>
      import PostgresTransferBlockSeam.*
      val model = randomModel(BlockBytes*3/4+65536)
      val config = f.config.copy(annotation=f.config.annotation.copy(model=model))
      f.db.initialize()
      Using.resource(new Database(config,IndexProfileCatalog.current(config))) { db =>
        db.initialize()
        val configured = db.profiles.preferred
        val canonical = canonicalJson(configured.descriptor)
        val native = db.transaction(c => Sql.one(c,"SELECT octet_length(descriptor::text),pg_column_size(descriptor) FROM ch_index_profiles WHERE profile=?",configured.profile)(r => r.getInt(1) -> r.getInt(2)).get)
        assert(canonical.size > BlockBytes,"the registered profile did not cross the inline boundary")
        val auth = new Auth(db,config)
        val (_, actor) = AccountFixtures.session(auth,"a")
        val operation = ClientEnvelope(uuid(),Operation.CreateGroup("covered group"))
        auth.mutate(actor,operation)
        val receipt = auth.receipt(actor,operation.requestId)
        val (fence,witness) = frozen(db)
        val inline = new PostgresFrozenTransferRegistry(fence,witness)
        val reader = new PostgresFrozenTransferRegistryBlocks(inline,PostgresTransferDatumRenderer)
        val charge = run(fence.readFrozen(witness) { s =>
          import PostgresFrozenTransferRead.*
          val range = inline.orderedRange(s,Kind.Profile,None).get._1
          requireOrders(s,Vector(range.order))
          val charges = range.candidates(s.connection,wider.records)
          // The independent probe applies the original reader's byte admission to each actual candidate.
          assertEquals(charges.size,2)
          charges.map { c =>
            val (accepted,nativeCharge) = admit(Kind.Profile,List(c),NativeBytes)
            assertEquals(accepted.size,1)
            nativeCharge
          }.max
        })
        val earlier = run(fence.readFrozen(witness)(s => reader.parents(s,witness,Kind.Mutation,None,wider))).read.page
        val mutation = earlier.records.collectFirst { case m: Record.Mutation if m.request == operation.requestId => m }.get
        assert(mutation.result == Value.SemanticJson(ProductWire.encode(Result.codecJson,receipt)),"receipt changed on the block-aware path")
        val spaces = run(fence.readFrozen(witness)(s => reader.parents(s,witness,Kind.Space,None,wider))).read.page.records
        assert(spaces.contains(Record.Space(configured.embedding.id,configured.embedding.dimensions,Value.SemanticJson(configured.embedding.json))),
          "the block-aware space path changed the verified identity or width")
        def parentPage(dir: Directory,at: Option[Cursor],bounds: Bounds): Page =
          run(PostgresFrozenTransferRegistryBlocks.parentPage(fence,dir,reader,Kind.Profile,at,bounds)).page
        def independent(dir: Directory, at: Option[Cursor]): Unit = {
          val p = run(fence.readFrozen(witness)(s => reader.parents(s,witness,Kind.Profile,at,wider))).read.page
          dir.compare(Kind.Profile,at,wider,p)
          p.next.foreach(c => independent(dir,Some(c)))
        }
        val start = System.nanoTime()
        withBlockBase { base =>
          val profile = Using.resource(PostgresTransferBlockDirectory.open(base,witness,Set(Kind.Profile))) { directory =>
            val observed = run(fence.readFrozen(witness)(s => reader.parents(s,witness,Kind.Profile,None,wider))).read.page
            val row = observed.records.maxBy(r => encode(r).size)
            val shortened = Bounds(wider.records,encode(row).size.toLong)
            val prefix = parentPage(directory,None,shortened)
            assert(prefix.records.size == 1 && prefix.next.nonEmpty,"the framed budget did not shorten the native prefix")
            val suffix = parentPage(directory,prefix.next,wider)
            assert(suffix.next.isEmpty && prefix.records ++ suffix.records == observed.records,"the recorded frontier skipped a registry row")
            independent(directory,None); directory.publish()
            observed.records.collectFirst { case r: Record.Profile if r.id == configured.profile => r }.get
          }
          val reference = profile.descriptor match {
            case Value.Blocked(ValueForm.SemanticJson,ref) => ref
            case _ => fail("the admitted profile had no blocked descriptor")
          }
          val parentMs = (System.nanoTime()-start)/1000000
          val blocks = f.reopened { reopened =>
            val reopenedReader = new PostgresFrozenTransferRegistryBlocks(new PostgresFrozenTransferRegistry(reopened,witness),PostgresTransferDatumRenderer)
            Using.resource(PostgresTransferBlockDirectory.open(base,witness,Set(Kind.Profile))) { directory =>
              assertEquals(intercept[TransferFailure](directory.seek(None)).code,Refusal.NotReady)
              var steps = 0
              while (directory.prepareStep() == DirectoryState.Checking && steps < 20) steps += 1
              def page(at: Option[Cursor], bounds: Bounds): IO[Page] = PostgresTransferBlockDirectory.page(reopened,directory,Vector(reopenedReader),at,bounds)
              assertEquals(refusal(page(None,Bounds(1,BlockBytes))),Refusal.Limit)
              val early = System.nanoTime()
              val first = run(page(None,one))
              val middle = System.nanoTime()
              val last = run(page(first.next.map(c => decodeCursor(encodeCursor(c))),one))
              val end = System.nanoTime()
              val contended = new KindReader {
                val kinds = reopenedReader.kinds
                def parents(s: PostgresTransferFence.ReadSession, w: Frozen, k: Kind, after: Option[Cursor], bounds: Bounds): ParentPage =
                  reopenedReader.parents(s,w,k,after,bounds)
                def block(s: PostgresTransferFence.ReadSession, entry: Entry, window: Window): Bytes = {
                  assertEquals(refusal(fence.beginCancel(witness.request.id)),Refusal.SourceBusy)
                  reopenedReader.block(s,entry,window)
                }
              }
              val held = run(PostgresTransferBlockDirectory.page(reopened,directory,Vector(contended),None,one))
              assert(held == first,"cancellation moved standing between the index seek and native read")
              assert(last.next.isEmpty,"a short tail advanced the block cursor")
              val result = (first.records ++ last.records).collect { case b: Record.ValueBlock => b }
              val proof = new ByteCheck(reference)
              result.foreach(b => proof.block(b.offset,b.bytes))
              proof.finish()
              assert(result.flatMap(_.bytes) == canonical,"reopened blocks changed the configured descriptor's exact canonical bytes")
              val lastKey = Cursor(Kind.ValueBlock,ExportWitness.Source(witness).snapshot,CursorPosition.Keyset(key(result.last)))
              assert(run(page(Some(lastKey),one)).records.isEmpty,"a late cursor did not reach EOF")
              assert(run(fence.standing) == SourceStanding.Frozen(witness),"the reads changed standing")
              run(fence.beginCancel(witness.request.id))
              assertEquals(refusal(page(Some(lastKey),one)),Refusal.SourceChanged)
              println(s"frozen-profile blocks storedBytes=${native._2} sourceTextBytes=${native._1} nativeCharge=$charge canonicalBytes=${canonical.size} prepareMs=$parentMs firstMs=${(middle-early)/1000000} tailMs=${(end-middle)/1000000}")
              result
            }
          }
          memoryRegistry(profile,blocks,canonical)
        }
      }
    }
  }

  private def withBlockBase[A](use: java.nio.file.Path => A): A = {
    val base = java.nio.file.Files.createTempDirectory("chronicle-profile-blocks")
    try use(base) finally Using.resource(java.nio.file.Files.newDirectoryStream(base)) { stream =>
      stream.iterator().asScala.foreach(java.nio.file.Files.delete)
      java.nio.file.Files.delete(base)
    }
  }

  private def memoryRegistry(row: Record.Profile, blocks: Vector[Record.ValueBlock], canonical: Bytes): Unit = {
    val seed = Fixtures.seed()
    val fixtureParent = seed.records.collectFirst { case p: Record.Profile => p }.get
    val parent = fixtureParent.copy(descriptor=row.descriptor)
    val adapted = blocks.map[Record.ValueBlock](b => Record.ValueBlock(key(parent),b.field,b.offset,b.bytes))
    val archive = seed.replace { case p: Record.Profile if p.id == fixtureParent.id => parent }
    val withBlocks = archive.copy(records=archive.records ++ adapted)
    def request(p: Fixtures.Pair): FreezeRequest = FreezeRequest(FreezeId(seed.header.freeze),p.targetId,seed.header.placement)
    def seal(p: Fixtures.Pair): IO[SealedManifest] = p.source.freeze(request(p)) *> p.source.exporting(wider)(ExportView.scan(_,wider))
    run(Fixtures.memory(withBlocks,Fixtures.Options()).use { p => for {
      expected <- seal(p)
      _ <- new StoreMigration(p.source,p.target,None,seed.header.archive,request(p),wider,IO.pure(false),_ => IO.unit).run
      reopened <- p.reopenTarget
      _ <- reopened.exporting(wider) { v => for {
        read <- ExportView.scan(v,wider)
        _ <- IO(expected.requireSame(read))
        page <- v.page(Kind.ValueBlock,None)
        copied = page.records.collect { case b: Record.ValueBlock if b.parent == key(parent) => b }.flatMap(_.bytes)
        _ <- IO(assert(copied == canonical,"the reopened target changed the copied registry bytes"))
      } yield () }
    } yield () })
    val first = adapted.head
    val last = adapted.last
    val extra = Record.ValueBlock(last.parent,last.field,last.offset+BlockBytes,last.bytes)
    val substituted = Record.ValueBlock(first.parent,first.field,first.offset,first.bytes.updated(0,(first.bytes.head ^ 1).toByte))
    val variants = Vector(adapted.dropRight(1),adapted :+ extra,substituted +: adapted.tail)
    variants.foreach { bad =>
      val broken = archive.copy(records=archive.records ++ bad)
      assertEquals(refusal(Fixtures.memory(broken,Fixtures.Options()).use(seal)),Refusal.InvalidBytes)
    }
  }

  test("a retained historical owner key can end a page and resume after reopen") {
    owned { f =>
      val historicalId = "b"*9000
      val declaration = f.config.users.head.copy(id=historicalId,login="historical")
      val unsupported = f.config.copy(users=f.config.users :+ declaration)
      f.db.initialize()
      val rejected = intercept[DomainError](Using.resource(new Database(unsupported,IndexProfileCatalog.current(unsupported)))(_.initialize()))
      assertEquals(rejected.code,"config")
      val user = DeclaredUsers.declared(f.config).head
      f.db.transaction { c =>
        // baf7c31c81c7a6ddf57d38fb3b2e656e1fd76ffd, chronicle/server/src/main/scala/chronicle/PostgresLifecycle.scala:101.
        Sql.exec(c,"INSERT INTO ch_users(id,login,enabled,credential) VALUES(?,?,?,?) ON CONFLICT(id) DO UPDATE SET login=excluded.login,enabled=excluded.enabled,credential=excluded.credential",historicalId,declaration.login,true,user.credential)
      }
      f.db.initialize()
      val (fence,witness) = frozen(f.db)
      val reader = new PostgresFrozenTransferRegistry(fence,witness)
      val prefix = run(reader.page(Kind.User,None,Bounds(3,wider.bytes))).page
      assert(prefix.records.lastOption.exists {
        case historical: Record.User => historical.id==historicalId && historical.login==declaration.login && !historical.enabled
        case _ => false
      },"the disabled historical owner did not end the page")
      val after = prefix.next.map(c => decodeCursor(encodeCursor(c)))
      val suffix = f.reopened(reopened => scan(new PostgresFrozenTransferRegistry(reopened,witness),Kind.User,one,after))
      val expectedIds = Vector("a","b",historicalId,"c")
      val actualIds = (prefix.records++suffix).collect { case u: Record.User => u.id }
      assert(actualIds==expectedIds,"the reopened reader lost or duplicated a user after a historical owner")
      assert(prefix.records++suffix==scan(reader,Kind.User,wider),"the page cut changed the user stream")
    }
  }

  test("a compressed product profile cannot bypass native admission or change standing") {
    owned { f =>
      val config = f.config.copy(annotation=f.config.annotation.copy(model="q"*(BlockBytes*2)))
      Using.resource(new Database(config,IndexProfileCatalog.current(config))) { db =>
        db.initialize()
        val native = db.transaction(c => Sql.one(c,"SELECT pg_column_size(descriptor),octet_length(descriptor::text) FROM ch_index_profiles")(
          r => r.getLong(1) -> r.getLong(2)).get)
        assert(native._1 < native._2/10,"the fixture did not exercise TOAST compression")
        val (fence,witness) = frozen(db)
        val start = System.nanoTime()
        withBlockBase { base =>
          val reader = new PostgresFrozenTransferRegistryBlocks(new PostgresFrozenTransferRegistry(fence,witness),PostgresTransferDatumRenderer)
          Using.resource(PostgresTransferBlockDirectory.open(base,witness,Set(Kind.Profile))) { directory =>
            assertEquals(refusal(PostgresFrozenTransferRegistryBlocks.parentPage(fence,directory,reader,Kind.Profile,None,one)),Refusal.Limit)
            assertEquals(directory.recorded(Kind.Profile),PostgresTransferBlockSeam.Coverage.Start)
          }
        }
        val tookMs = (System.nanoTime()-start)/1000000
        assert(run(fence.standing)==SourceStanding.Frozen(witness),"the read did not leave the original freeze in place")
        println(s"frozen-profile refusal storedBytes=${native._1} sourceTextBytes=${native._2} wallMs=$tookMs")
      }
    }
  }

  test("maximum row pages and reopened successors use an indexed native keyset") {
    owned { f =>
      val fixtureRows = Bounds.Production.records+17
      val users = List.tabulate(fixtureRows)(i => f.config.users.head.copy(id=f"transfer-$i%04d",login=f"login-$i%04d"))
      val config = f.config.copy(users=users.reverse)
      Using.resource(new Database(config,IndexProfileCatalog.current(config))) { db =>
        db.initialize()
        val (fence,witness) = frozen(db)
        val reader = new PostgresFrozenTransferRegistry(fence,witness)
        val start = System.nanoTime()
        val first = run(reader.page(Kind.User,None,Bounds.Production))
        val firstNanos = System.nanoTime()-start
        val second = f.reopened(fence => scan(new PostgresFrozenTransferRegistry(fence,witness),Kind.User,Bounds.Production,first.page.next))
        val actual = (first.page.records++second).collect { case user: Record.User => user.id }
        assert(actual == users.map(_.id).toVector,"indexed keyset changed or omitted directory rows")
        assertEquals(first.page.records.size,Bounds.Production.records)
        val early = run(reader.page(Kind.User,None,one)).page.next
        val bound = Bounds(16,wider.bytes)
        def examined(after: Option[Cursor]): Vector[Int] = {
          val returned = run(reader.page(Kind.User,after,bound)).page.records.size
          assertEquals(returned,bound.records)
          run(fence.readFrozen(witness) { s =>
            import PostgresFrozenTransferRead.*
            val range = reader.orderedRange(s,Kind.User,after).get._1
            requireOrders(s,Vector(range.order))
            val (accepted,_) = admit(Kind.User,range.candidates(s.connection,bound.records),NativeBytes)
            Vector(range.sizeProbe(bound.records),range.payload(accepted.size)).map { query =>
              val plan = Sql.one(s.connection,s"EXPLAIN (ANALYZE,FORMAT JSON) ${query.sql}",query.args*)(r => ProductWire.parse(r.getString(1))).get
              val scan = plan.asArray.get.head.hcursor.downField("Plan").downField("Plans").downArray
              val node = scan.get[String]("Node Type").toOption.get
              assert(node.startsWith("Index") && scan.downField("Index Cond").succeeded,"a resumed statement did not seek its key range")
              assertEquals(scan.get[Int]("Actual Loops").toOption.get,1)
              val rows = scan.get[Int]("Actual Rows").toOption.get
              assertEquals(rows,returned)
              rows + scan.get[Int]("Rows Removed by Filter").getOrElse(0) + scan.get[Int]("Rows Removed by Index Recheck").getOrElse(0)
            }
          })
        }
        val shortPrefix = examined(early)
        val longPrefix = examined(first.page.next)
        assertEquals(longPrefix,shortPrefix)
        assert(longPrefix.forall(_<=bound.records),"resuming examined rows outside the requested range")
        println(s"frozen-user sample candidates=${first.candidates} nativeCharge=${first.nativeBytes} frameBytes=${first.frameBytes} wallMs=${firstNanos/1000000} resumedProbeRows=${longPrefix.head} resumedPayloadRows=${longPrefix.last}")
      }
    }
  }

  test("wrong whole witness, wrong cursor after refreeze, and retired or active standing fail closed") {
    owned { f =>
      f.db.initialize()
      val (fence,first) = frozen(f.db)
      val reader = new PostgresFrozenTransferRegistry(fence,first)
      val page = run(reader.page(Kind.User,None,one)).page
      assertEquals(scan(reader,Kind.Group,wider),Vector.empty)
      assertEquals(scan(reader,Kind.Enrollment,wider),Vector.empty)
      val forged = first.copy(request=first.request.copy(successor=first.request.successor.copy(instance=uuid())))
      assertEquals(refusal(new PostgresFrozenTransferRegistry(fence,forged).page(Kind.User,None,one)),Refusal.SourceChanged)
      val changedHeader = first.copy(header=first.header.copy(frozenAt=first.header.frozenAt.plusNanos(1000)))
      assertEquals(refusal(new PostgresFrozenTransferRegistry(fence,changedHeader).page(Kind.User,None,one)),Refusal.SourceChanged)
      val cancelling = run(fence.beginCancel(first.request.id))
      assertEquals(refusal(reader.page(Kind.User,page.next,one)),Refusal.SourceChanged)
      run(fence.thaw(cancelling,negative(cancelling),None))
      assertEquals(refusal(reader.page(Kind.User,page.next,one)),Refusal.SourceChanged)
      val second = run(fence.freeze(request()))
      val next = new PostgresFrozenTransferRegistry(fence,second)
      assertEquals(refusal(reader.page(Kind.User,page.next,one)),Refusal.SourceChanged)
      assertEquals(refusal(next.page(Kind.User,page.next,one)),Refusal.InvalidCursor)
      val reservation = Reservation(second,digest("fixture seal"))
      run(fence.retire(reservation,proof(reservation)))
      assertEquals(refusal(next.page(Kind.User,None,one)),Refusal.SourceChanged)
    }
  }

  private def beside[A](work: => A): FutureTask[A] = {
    val task = new FutureTask[A](() => work)
    Thread.ofPlatform().daemon().start(task)
    task
  }
  private def result[A](task: FutureTask[A]): A = task.get(waitForSession.toSeconds,TimeUnit.SECONDS)
  private final class Sessions(beforeCommit: Int => Unit) extends JdbcConnectionFactory {
    private val opened = new ConcurrentLinkedQueue[Integer]()
    def pids: Vector[Int] = opened.iterator().asScala.map(_.intValue()).toVector
    def open(url: String, properties: Properties): Connection = {
      val conn = DriverManager.getConnection(url,properties)
      val pid = conn.unwrap(classOf[PGConnection]).getBackendPID
      opened.add(pid)
      Proxy.newProxyInstance(classOf[Connection].getClassLoader,Array(classOf[Connection]),(_,method,args) => {
        if (method.getName == "commit") beforeCommit(pid)
        try method.invoke(conn,Option(args).getOrElse(Array.empty[Object])*) catch { case e: InvocationTargetException => throw e.getCause }
      }).asInstanceOf[Connection]
    }
  }
  private def awaitWait(c: Connection, session: Sessions, holder: Int, mode: String, peer: FutureTask[?]): Unit = {
    val end = waitForSession.fromNow
    def observe(): List[(String,Boolean,Boolean)] = {
      val pids = session.pids
      if (pids.isEmpty) Nil else {
        val parameters = pids.map(_ => "?").mkString(",")
        Sql.rows(c,s"""SELECT w.mode,w.granted,EXISTS(SELECT 1 FROM pg_catalog.pg_locks h
          WHERE h.pid=? AND h.granted AND h.locktype=w.locktype AND h.database=w.database
            AND h.classid=w.classid AND h.objid=w.objid AND h.objsubid=w.objsubid)
          FROM pg_catalog.pg_locks w WHERE w.locktype='advisory' AND w.pid IN ($parameters)""",(holder +: pids)*)(r =>
          (r.getString(1),r.getBoolean(2),r.getBoolean(3)))
      }
    }
    var seen = Set.empty[(String,Boolean,Boolean)]
    val needed = (mode,false,true)
    while (!seen(needed) && end.hasTimeLeft() && !peer.isDone) seen ++= observe()
    assert(seen(needed),s"no blocked advisory lock matching its holder; observed (mode,granted,same lock): $seen; peer finished=${peer.isDone}")
  }

  test("a blocked reader takes a new marker snapshot after cancellation commits") {
    owned { f =>
      f.db.initialize()
      val (fence,witness) = frozen(f.db)
      Using.resource(f.connection()) { observe =>
        Sql.exec(observe,"ALTER ROLE CURRENT_USER SET default_transaction_isolation TO 'repeatable read'")
        val readerSessions = new Sessions(_ => ())
        Using.resource(Database.withFactory(f.config,f.db.profiles,readerSessions)){ readerDb =>
          val reader = new PostgresFrozenTransferRegistry(current(readerDb),witness)
          run(reader.page(Kind.User,None,one)) // borrow and warm the real reader connection before contention
          var peer = Option.empty[FutureTask[Refusal]]
          val cancelFactory = new Sessions(holder => {
            val pending = beside(refusal(reader.page(Kind.User,None,one)))
            peer = Some(pending)
            awaitWait(observe,readerSessions,holder,"ShareLock",pending)
          })
          val cancelling = Using.resource(Database.withFactory(f.config,f.db.profiles,cancelFactory))(db => run(current(db).beginCancel(witness.request.id)))
          assertEquals(result(peer.get),Refusal.SourceChanged)
          run(fence.thaw(cancelling,negative(cancelling),None))
        }
      }
    }
  }

  test("the fence cannot change standing while a checked unit is still consuming rows") {
    owned { f =>
      f.db.initialize()
      val (fence,witness) = frozen(f.db)
      val reader = new PostgresFrozenTransferRegistry(fence,witness)
      val expected = run(reader.page(Kind.Epochs,None,one)).page
      f.reopened { other =>
        val checked = run(fence.readFrozen(witness) { s =>
          assertEquals(refusal(other.beginCancel(witness.request.id)),Refusal.SourceBusy)
          val epochs = Sql.rows(s.connection,s"SELECT revision,indexing_revision FROM ${s.table("ch_security_epoch")}") { r =>
            Record.Epochs(r.getLong(1),r.getLong(2))
          }.toVector
          Page(epochs,None)
        })
        assertEquals(checked,expected)
        val gt = run(other.beginCancel(witness.request.id))
        assert(run(fence.standing)==SourceStanding.Cancelling(gt),"the cancellation did not commit after the read")
      }
    }
  }

  test("a changed native account shape or guard cannot be read as the previous layout") {
    owned { f =>
      f.db.initialize()
      val (fence,witness) = frozen(f.db)
      val reader = new PostgresFrozenTransferRegistry(fence,witness)
      run(reader.page(Kind.User,None,one))
      val write = intercept[StorageFailure](run(fence.readFrozen(witness)(s => Sql.exec(s.connection,"CREATE TABLE refused_by_read_unit(id int)"))))
      assertEquals(write.state,Some("25006"))
      f.db.transaction(c => Sql.exec(c,"ALTER TABLE ponygirls_account_users ADD COLUMN later_value bytea"))
      assertEquals(refusal(reader.page(Kind.Fingerprint,None,one)),Refusal.SourceLayout)
      f.db.transaction(c => Sql.exec(c,"ALTER TABLE ponygirls_account_users DROP COLUMN later_value"))
      f.db.transaction(c => Sql.exec(c,"ALTER TABLE ch_groups DISABLE TRIGGER ch_transfer_frozen"))
      assertEquals(refusal(reader.page(Kind.User,None,one)),Refusal.SourceLayout)
    }
  }

  test("an ICU-locale database cannot be paged by an incompatible native primary-key order") {
    PostgresAdapter.required()
    val initial = PgFixtures.config()
    val suffix = uuid().toString.replace("-","")
    val role = s"locale_$suffix"
    val database = s"locale_db_$suffix"
    val config = initial.copy(jdbcUrl=initial.jdbcUrl.take(initial.jdbcUrl.lastIndexOf('/')+1)+database,databaseUser=role)
    def administer(settings: Config)(work: Connection => Unit): Unit = OwnedDatabase.connected(settings)(work)
    administer(initial)(c => Sql.exec(c,s"CREATE ROLE $role LOGIN PASSWORD '${PgFixtures.databasePassword}'"))
    try {
      administer(initial)(c => Sql.exec(c,s"CREATE DATABASE $database TEMPLATE template0 LOCALE_PROVIDER icu ICU_LOCALE 'en'"))
      try {
        administer(config.copy(databaseUser=initial.databaseUser)) { c =>
          Sql.exec(c,"CREATE EXTENSION vector")
          Sql.exec(c,"CREATE EXTENSION pg_trgm")
          Sql.exec(c,s"GRANT CREATE ON SCHEMA public TO $role")
        }
        Using.resource(new Database(config,IndexProfileCatalog.current(config))) { db =>
          db.initialize()
          val (fence,witness) = frozen(db)
          assertEquals(refusal(new PostgresFrozenTransferRegistry(fence,witness).page(Kind.User,None,wider)),Refusal.SourceLayout)
          assert(run(fence.standing)==SourceStanding.Frozen(witness),"the read did not leave the original freeze in place")
        }
      } finally administer(initial)(c => Sql.exec(c,s"DROP DATABASE $database"))
    } finally administer(initial)(c => Sql.exec(c,s"DROP ROLE $role"))
  }
}
