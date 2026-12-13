package chronicle.storage.mongodb

import cats.effect.{IO,Resource}
import cats.effect.unsafe.implicits.global
import cats.syntax.all.*
import chronicle.storage.transfer.*
import chronicle.storage.transfer.Manifest.*
import chronicle.storage.transfer.{Fixtures as F}
import com.mongodb.client.MongoClients
import com.mongodb.client.model.{Filters,Updates}
import java.util.concurrent.atomic.AtomicReference
import ponygirls.mongodb.{Doc, MongoLimits, ServerSuite, TestDatabase}
import scala.util.Using

final class MongoTransferControlTest extends ServerSuite {
  import MongoTransfer.Step
  import MongoTransferProtocolTest.{authoritySeed, deployment}

  // Independently computed from what the ordinary registry was given, not by the family's readback.
  private def fixture(db: TestDatabase, count: Int, modelBytes: Int = BlockBytes): F.Seed = {
    val config = chronicle.Fixtures.config()
    val profiles = (0 until count).toList.map { i =>
      val model = if (i == 0) "x" * modelBytes else s"model-$i"
      chronicle.IndexProfileCatalog.current(config.copy(annotation = config.annotation.copy(model = model))).preferred
    }
    Using.resource(new TestDatabase(db.server)) { donor =>
      val store = donor.store()
      store.write { unit => Registry.registering(unit,profiles).foreach((c,d) => c.in(unit).insert(d)) }
      assertEquals(store.read(Registry.all).map(_.profile).toSet,profiles.map(_.profile).toSet)
    }
    val space = profiles.head.embedding
    val records = profiles.toVector.flatMap { p =>
      val bytes = canonicalJson(p.descriptor)
      val v = if (bytes.size <= BlockBytes) Value.SemanticJson(p.descriptor) else Value.Blocked(ValueForm.SemanticJson,ValueRef(bytes.size,Digest.hash(bytes)))
      val row = Record.Profile(p.profile,space.id,p.policy.toString,v)
      row +: (if (bytes.size <= BlockBytes) Vector.empty else bytes.grouped(BlockBytes).zipWithIndex.map((b,n) => Record.ValueBlock(key(row),ValueField.Descriptor,n.toLong * BlockBytes,b)).toVector)
    }
    authoritySeed.copy(records = authoritySeed.records ++ Vector(Record.Space(space.id,space.dimensions,Value.SemanticJson(space.json))) ++ records)
  }
  private final class Fault extends MongoTransfer.Seam {
    val armed = new AtomicReference[Option[Step]](None)
    val abort = new AtomicReference[Option[Step]](None)
    override def before(s: Step): Unit = { val p = abort.get(); if (p.contains(s) && abort.compareAndSet(p,None)) throw TransferFailure(Refusal.Interrupted) }
    def arm(s: Step): Unit = armed.set(Some(s))
    override def after(s: Step): Unit = { val p = armed.get(); if (p.contains(s) && armed.compareAndSet(p,None)) throw TransferFailure(Refusal.Interrupted) }
  }
  private def open(db: TestDatabase, seed: F.Seed, seam: MongoTransfer.Seam = MongoTransfer.Seam.none, limits: MongoLimits = ServerSuite.Limits) =
    MongoTransfer.open(db.endpoint, limits, deployment(seed), Bounds.Production, seam, Vector(new MongoTransferTestFamily(Bounds.Production)))
  private def error[A](io: IO[A], code: Refusal): IO[TransferFailure] = io.attempt.map {
    case Left(e: TransferFailure) => assertEquals(e.code,code); e
    case Left(e) => throw e
    case Right(_) => fail(s"expected $code")
  }
  private def copy(source: StoreExport, importer: MongoTransfer, r: Reservation, start: Progress, stop: Progress => Boolean = _ => false): IO[Progress] = start.phase match {
    case Phase.Copy(k, after) if !stop(start) =>
      val bounds = if (k == Kind.ValueBlock) MongoTransferProtocolTest.Single else Bounds.Production
      source.exporting(bounds)(_.page(k,after)).flatMap(p => importer.commit(ImportUnit.prepare(r,start,p,bounds))).flatMap(e => IO.defer(copy(source,importer,r,e.next,stop)))
    case _ => IO.pure(start)
  }
  private def fill(importer: MongoTransfer, r: Reservation, p: Progress, stop: Progress => Boolean = _ => false): IO[Progress] =
    if (p.phase == Phase.Ready || stop(p)) IO.pure(p) else importer.fill(r,p,Bounds.Production).flatMap(e => IO.defer(fill(importer,r,e.next,stop)))
  private def peak(db: TestDatabase, size: Int): Unit = {
    val stage = MongoTransferStage.collection
    val rows = db.rows(stage.name)
    val progress = db.rows(MongoTransferJournal.control.name).filter(_.getString("_id").getValue.startsWith("block/"))
    val bson = (rows ++ progress).map(MongoTransferStage.size).sum
    val entries = rows.map(r => 1L + r.getArray("unique").size()).sum + progress.size
    val stats = Using.resource(MongoClients.create(db.server.uri)) { c => c.getDatabase(db.name).runCommand(Doc("collStats" -> Doc.text(stage.name))) }
    println(s"stage peak profiles=$size rows=${rows.size} obligations=${progress.size} BSON=$bson indexEntries=$entries storage=${stats.get("storageSize")} indexes=${stats.get("totalIndexSize")}")
    for (k <- Seq(Kind.Profile,Kind.ValueBlock)) {
      val matching = rows.filter(_.getInt32("kind").getValue == k.id); val largest = matching.maxBy(MongoTransferStage.size)
      println(s"stage $k maxBson=${MongoTransferStage.size(largest)} keys=${1 + largest.getArray("unique").size()}")
    }
  }
  private def charge(db: TestDatabase, r: Reservation, e: JournalEntry): Unit = e.evidence match {
    case CommitEvidence.Mongo(_,cost) => println(s"unit phase=${e.expected.phase} cost=$cost")
    case _ => fail("not measured")
  }

  database.test("the last validation and each promotion are fenced and recoverable; a product without its deletion never commits") { db =>
    val seed = fixture(db,2); val fault = new Fault
    F.memory(seed,F.Options()).use { pair =>
      val reserved = open(db,seed).use { target => for {
        ready <- MongoTransferProtocolTest.prepare(pair.source,target,seed); (r,manifest) = ready
        a <- pair.source.exporting(Bounds.Production)(target.preflight(r,manifest,_)); _ <- target.reserve(a)
        mid <- copy(pair.source,target,r,Progress.Initial,p => p.phase match { case Phase.Copy(Kind.ValueBlock,Some(_)) => true; case _ => false })
      } yield (r,manifest,mid) }
      reserved.flatMap { (r,manifest,mid) =>
        val validated = open(db,seed,fault).use { target => for {
          stored <- target.journal(r); _ <- IO(assertEquals(stored,mid))
          block <- target.committed(r,Sequence(mid.sequence.value - 1)); _ <- IO(charge(db,r,block.get))
          copied <- copy(pair.source,target,r,stored)
          first <- target.fill(r,copied,Bounds.Production)
          _ <- IO { charge(db,r,first); peak(db,2); fault.arm(Step.Validated) }
          _ <- error(fill(target,r,first.next),Refusal.Interrupted)
          _ <- IO { assertEquals(db.rows(Registry.spaces.name),Vector.empty); assertEquals(db.rows(Users.collection.name),Vector.empty) }
        } yield () }
        validated *> open(db,seed,fault).use { target => for {
          at <- target.journal(r); _ <- IO(fault.arm(Step.Products))
          _ <- error(target.fill(r,at,Bounds.Production),Refusal.Interrupted)
          same <- target.journal(r); _ <- IO { assertEquals(same,at); assertEquals(db.rows(Users.collection.name),Vector.empty) }
          _ <- IO(fault.arm(Step.Link)); _ <- error(target.fill(r,at,Bounds.Production),Refusal.Interrupted)
          saved <- target.committed(r,at.sequence).map(_.get); _ <- IO(charge(db,r,saved))
          replay <- open(db,seed).use(_.fill(r,at,Bounds.Production)); _ <- IO(assertEquals(replay,saved))
          partial <- fill(target,r,saved.next,_ => db.rows(Registry.spaces.name).nonEmpty)
          _ <- error(target.exporting(Bounds.Production)(_ => IO.unit),Refusal.NotReady)
          _ <- IO { assertEquals(db.rows(Registry.profiles.name),Vector.empty)
            val config = chronicle.Fixtures.config(); val ordinary = new MongoStorage(db.store(),config,chronicle.IndexProfileCatalog.current(config),Limits.production,UnitSeam.none)
            assertEquals(intercept[chronicle.DomainError](ordinary.writing(_.in("served").insert(Doc("_id" -> Doc.text("bad"))))).code,"transfer-reserved")
          }
          _ <- open(db,seed,fault).use { reopened => for {
            p <- reopened.journal(r); _ <- IO(assertEquals(p,partial)); last <- fill(reopened,r,p,_ => db.rows(Registry.profiles.name).size == 1)
            before <- IO(db.rows(MongoTransferStage.collection.name))
            _ <- IO(fault.abort.set(Some(Step.Link))); _ <- error(reopened.fill(r,last,Bounds.Production),Refusal.Interrupted)
            state <- reopened.journal(r); _ <- IO { assertEquals(state,last); assertEquals(db.rows(Registry.profiles.name).size,1); assertEquals(db.rows(MongoTransferStage.collection.name),before) }
            _ <- fill(reopened,r,state)
            _ <- reopened.exporting(Bounds.Production)(ReadbackWitness.scan(manifest,_,Bounds.Production))
          } yield () }
          _ <- IO { assertEquals(db.rows(MongoTransferStage.collection.name),Vector.empty); assertEquals(db.store().read(Registry.all).size,2) }
        } yield () }
      }
    }.unsafeRunSync()
  }
  database.test("blocked authority results round-trip from the native mutation-receipt codec, including token attribution") { db =>
    val owner = F.owner; val request = F.id(77); val group = F.id(78)
    val answer = chronicle.api.Result.Mutation(chronicle.api.MutationReceipt(request,"x" * BlockBytes,Some(group)))
    val receipt = StoredMutationReceipt("native-result",answer,Some(group))
    val retained = Using.resource(new TestDatabase(db.server)) { donor =>
      val store = donor.store(); store.write(MutationReceipts.insert(_,owner,request,receipt)); store.read(MutationReceipts.get(_,owner,request)).get
    }
    val bytes = canonicalJson(chronicle.Wire.encode(chronicle.api.Result.codecJson,retained.result))
    val parent = Record.Mutation(owner,request,retained.digest,Value.Blocked(ValueForm.SemanticJson,ValueRef(bytes.size,Digest.hash(bytes))),retained.token)
    val blocks = bytes.grouped(BlockBytes).zipWithIndex.map((b,i) => Record.ValueBlock(key(parent),ValueField.Result,i.toLong * BlockBytes,b)).toVector
    val seed = MongoTransferRegistryImportFixtures.closeUsers(authoritySeed.copy(records = authoritySeed.records ++ Vector(parent) ++ blocks))
    F.memory(seed,F.Options()).use { pair => MongoTransferProtocolTest.open(db,seed,bounds = Bounds.Production).use { target => for {
      rm <- MongoTransferProtocolTest.prepare(pair.source,target,seed); (r,m) = rm
      a <- pair.source.exporting(Bounds.Production)(target.preflight(r,m,_)); _ <- target.reserve(a)
      p <- copy(pair.source,target,r,Progress.Initial); _ <- fill(target,r,p)
      _ <- target.exporting(Bounds.Production)(ReadbackWitness.scan(m,_,Bounds.Production))
      _ <- IO(assertEquals(db.store().read(MutationReceipts.get(_,owner,request)),Some(receipt)))
    } yield () } }.unsafeRunSync()
  }
  database.test("a full 256-profile copy page commits one receipt, then a foreign stage binding refuses validation") { db =>
    val count = Bounds.Production.records; val seed = fixture(db,count)
    F.memory(seed,F.Options()).use { pair => open(db,seed).use { target => for {
      ready <- MongoTransferProtocolTest.prepare(pair.source,target,seed); (r,manifest) = ready
      a <- pair.source.exporting(Bounds.Production)(target.preflight(r,manifest,_)); _ <- target.reserve(a)
      at <- copy(pair.source,target,r,Progress.Initial,_.phase == Phase.Copy(Kind.Profile,None))
      pg <- pair.source.exporting(Bounds.Production)(_.page(Kind.Profile,None)); _ <- IO(assertEquals(pg.records.size,count))
      first = pg.records.head.asInstanceOf[Record.Profile]
      duplicate = Page(Vector(first,first.copy(id = first.id + "z")),None)
      _ <- error(target.commit(ImportUnit.prepare(r,at,duplicate,Bounds.Production)),Refusal.Duplicate)
      unchanged <- target.journal(r); _ <- IO { assertEquals(unchanged,at); assertEquals(db.rows(Registry.profiles.name),Vector.empty) }
      one <- target.commit(ImportUnit.prepare(r,at,pg,Bounds.Production)); _ <- IO(charge(db,r,one))
      end <- copy(pair.source,target,r,one.next)
      _ <- IO { peak(db,count)
        Using.resource(MongoClients.create(db.server.uri)) { client => client.getDatabase(db.name).getCollection(MongoTransferStage.collection.name)
          .updateOne(Filters.eq("kind",Kind.User.id),Updates.set("binding",Doc.bytes(Digest.hash(utf8("wrong")).bytes.toArray))) }
      }
      _ <- error(target.fill(r,end,Bounds.Production),Refusal.WrongReservation)
      still <- target.journal(r); _ <- IO(assertEquals(still,end))
    } yield () } }.unsafeRunSync()
  }
  database.test("an empty registered family still checks the children required by the staged authority singleton") { db =>
    F.memory(authoritySeed,F.Options()).use { pair => open(db,authoritySeed).use { target => for {
      ready <- MongoTransferProtocolTest.prepare(pair.source,target,authoritySeed); (r,m) = ready
      a <- pair.source.exporting(Bounds.Production)(target.preflight(r,m,_)); _ <- target.reserve(a)
      at <- copy(pair.source,target,r,Progress.Initial)
      // Even if there was no row of its own to journal, reopening without the registered family's obligations cannot skip them.
      _ <- MongoTransferProtocolTest.open(db,bounds = Bounds.Production).use(other => error(other.fill(r,at,Bounds.Production),Refusal.Deployment))
      failure <- error(fill(target,r,at),Refusal.InvalidDensity)
      _ <- IO { assertEquals(failure.kind,Some(Kind.Space)); assertEquals(db.rows(Users.collection.name),Vector.empty) }
    } yield () } }.unsafeRunSync()
  }
  database.test("the coverage sweep rejects a real space after the required last space before any promotion") { db =>
    val initial = fixture(db,1,16); val config = chronicle.Fixtures.config()
    val current = chronicle.IndexProfileCatalog.current(config).preferred.embedding
    val extra = (0 until 256).iterator.map(i => chronicle.IndexProfileCatalog.current(config.copy(
      embedding = config.embedding.copy(revision = s"extra-$i"))).preferred).find(p => textOrder.gt(p.embedding.id,current.id)).get
    Using.resource(new TestDatabase(db.server)) { donor =>
      val store = donor.store(); store.write(u => Registry.registering(u,List(extra)).foreach((c,d) => c.in(u).insert(d)))
      assertEquals(store.read(Registry.get(_,extra.profile)).map(_.space),Some(extra.embedding.id))
    }
    val e = extra.embedding
    val seed = initial.copy(records = initial.records :+ Record.Space(e.id,e.dimensions,Value.SemanticJson(e.json)))
    F.memory(seed,F.Options()).use { pair => open(db,seed).use { target => for {
      rm <- MongoTransferProtocolTest.prepare(pair.source,target,seed); (r,m) = rm
      a <- pair.source.exporting(Bounds.Production)(target.preflight(r,m,_)); _ <- target.reserve(a)
      p <- copy(pair.source,target,r,Progress.Initial); err <- error(fill(target,r,p),Refusal.InvalidDensity)
      _ <- IO { assertEquals(err.kind,Some(Kind.Space)); assertEquals(db.rows(Registry.spaces.name),Vector.empty); assertEquals(db.rows(Users.collection.name),Vector.empty) }
    } yield () } }.unsafeRunSync()
  }
  for (modelBytes <- Seq(3 * BlockBytes,(Bounds.Production.bytes / 2 + 1).toInt)) database.test(s"a profile of $modelBytes model bytes beyond a whole-datum or unit charge refuses before reservation") { db =>
    val seed = fixture(db,1,modelBytes)
    F.memory(seed,F.Options()).use { pair => open(db,seed).use { target => for {
      ready <- MongoTransferProtocolTest.prepare(pair.source,target,seed); (r,m) = ready
      failure <- error(pair.source.exporting(Bounds.Production)(target.preflight(r,m,_)),Refusal.Limit)
      state <- target.standing(); _ <- IO {
        val profile = seed.records.find(_.kind == Kind.Profile).get
        assertEquals(failure.kind,Some(Kind.Profile)); assertEquals(failure.range,Some(rangeOf(key(profile)))); assert(state.isInstanceOf[TargetStanding.Empty])
      }
    } yield () } }.unsafeRunSync()
  }
}
