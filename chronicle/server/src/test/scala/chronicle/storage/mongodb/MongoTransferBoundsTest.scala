package chronicle.storage.mongodb

import cats.effect.IO
import cats.effect.unsafe.implicits.global
import chronicle.storage.transfer.*
import chronicle.storage.transfer.Manifest.*
import chronicle.storage.transfer.{Fixtures as F}
import ponygirls.mongodb.{ServerSuite,TestDatabase}

final class MongoTransferBoundsTest extends ServerSuite {
  import MongoTransferProtocolTest.{Single,authoritySeed,deployment,prepare}
  private def open(db: TestDatabase, seed: F.Seed, bounds: Bounds, docs: Int = ServerSuite.Limits.unitDocuments) =
    MongoTransfer.open(db.endpoint,ServerSuite.Limits.copy(unitDocuments = docs),deployment(seed),bounds)
  private def refused[A](io: IO[A], code: Refusal): IO[TransferFailure] = io.attempt.map {
    case Left(e: TransferFailure) => assertEquals(e.code,code); e
    case Left(other) => throw other
    case Right(_) => fail(s"expected $code")
  }
  private def drive(source: StoreExport, t: StoreImport, r: Reservation, b: Bounds, p: Progress, stop: Option[Kind] = None): IO[Progress] = p.phase match {
    case Phase.Copy(k,_) if stop.contains(k) => IO.pure(p)
    case Phase.Copy(k,c) => source.exporting(b)(_.page(k,c)).map(ImportUnit.prepare(r,p,_,b)).flatMap(t.commit).flatMap(e => IO.defer(drive(source,t,r,b,e.next,stop)))
    case Phase.Ready => IO.pure(p)
    case _ => t.fill(r,p,b).flatMap(e => IO.defer(drive(source,t,r,b,e.next,stop)))
  }
  private def result(id: Int, chars: Int): (Record.Mutation,Vector[Record.ValueBlock]) = {
    val request = F.id(id)
    val res = chronicle.api.Result.Mutation(chronicle.api.MutationReceipt(request,"x" * chars,None))
    val wire = canonicalJson(chronicle.Wire.encode(chronicle.api.Result.codecJson,res))
    val row: Record.Mutation = Record.Mutation(F.owner,request,"mutation",Value.Blocked(ValueForm.SemanticJson,ValueRef(wire.size,Digest.hash(wire))),None)
    row -> wire.grouped(BlockBytes).zipWithIndex.map[Record.ValueBlock]((b,i) => Record.ValueBlock(key(row),ValueField.Result,i.toLong * BlockBytes,b)).toVector
  }
  /** Keep the eight envelopes within the wire and BSON budgets; the native SHA and receipt writes tip it over. */
  private def nearFull(): (Vector[Record.Mutation],Page) = {
    val stage = new MongoTransferStage(F.hash,k => MongoTransferAuthority.unsupported(k))
    val (sample,blocks) = result(90,BlockBytes)
    val overhead = MongoTransferStage.size(stage.document(blocks.head)) - blocks.head.bytes.size
    val jsonOverhead = sample.result.asInstanceOf[Value.Blocked].ref.length - BlockBytes
    val chars = ((Bounds.Production.bytes - 8 * overhead) / 4 - jsonOverhead).toInt
    val all = (90 until 94).map(i => result(i,chars)).toVector
    val pg = Page(all.flatMap(_._2),None)
    val env = pg.records.map(b => MongoTransferStage.size(stage.document(b))).sum
    assert(env <= Bounds.Production.bytes && env + overhead > Bounds.Production.bytes)
    all.map(_._1) -> pg
  }
  database.test("the frozen census charges SHA progress, control, fence and receipt on the full copy page") { db =>
    val (parents,page) = nearFull(); val seed = authoritySeed.copy(records = authoritySeed.records ++ parents ++ page.records)
    F.memory(seed,F.Options()).use { pair => open(db,seed,Bounds.Production).use { target => for {
      rm <- prepare(pair.source,target,seed); (r,m) = rm
      e <- refused(pair.source.exporting(Bounds.Production)(target.preflight(r,m,_)),Refusal.Limit)
      state <- target.standing(); _ <- IO { assertEquals(e.kind,Some(Kind.ValueBlock)); assertEquals(e.range,Some(rangeOf(key(page.records.last)))); assert(state.isInstanceOf[TargetStanding.Empty]) }
    } yield () } }.unsafeRunSync()
  }
  database.test("an unexpectedly expensive prepared block page rolls back every block, SHA checkpoint and receipt") { db =>
    val (parents,page) = nearFull(); val seed = authoritySeed
    F.memory(seed,F.Options()).use { pair => open(db,seed,Bounds.Production).use { target => for {
      rm <- prepare(pair.source,target,seed); (r,m) = rm
      a <- pair.source.exporting(Bounds.Production)(target.preflight(r,m,_)); _ <- target.reserve(a)
      at <- drive(pair.source,target,r,Bounds.Production,Progress.Initial,Some(Kind.Mutation))
      added <- target.commit(ImportUnit.prepare(r,at,Page(parents,None),Bounds.Production))
      b <- drive(pair.source,target,r,Bounds.Production,added.next,Some(Kind.ValueBlock))
      before <- IO(db.rows(MongoTransferJournal.control.name)); head <- IO(db.store().read(_.head))
      _ <- refused(target.commit(ImportUnit.prepare(r,b,page,Bounds.Production)),Refusal.Limit)
      p <- target.journal(r); receipt <- target.committed(r,b.sequence)
      _ <- IO { assertEquals(p,b); assertEquals(receipt,None); assertEquals(db.store().read(_.head),head)
        assertEquals(db.rows(MongoTransferJournal.control.name),before); assert(!db.rows(MongoTransferStage.collection.name).exists(MongoTransferStage.kindOf(_) == Kind.ValueBlock)) }
    } yield () } }.unsafeRunSync()
  }
  database.test("one-record packing admits eight disabled users on a ten-document runtime; a wider page cannot advance") { db =>
    val users = Vector.tabulate(8)(i => Record.User(s"user-$i",s"login-$i",false,"credential"))
    val seed = MongoTransferRegistryImportFixtures.closeUsers(authoritySeed.copy(records = users :+ Record.Epochs(1,1)))
    F.memory(seed,F.Options()).use { pair => open(db,seed,Single,10).use { target => for {
      rm <- prepare(pair.source,target,seed); (r,m) = rm
      a <- pair.source.exporting(Single)(target.preflight(r,m,_)); _ <- target.reserve(a)
      wide = ImportUnit.prepare(r,Progress.Initial,Page(users.take(2),None),Bounds.Production)
      _ <- refused(target.commit(wide),Refusal.Limit); p <- target.journal(r); _ <- IO(assertEquals(p,Progress.Initial))
      first <- pair.source.exporting(Single)(_.page(Kind.User,None)).map(ImportUnit.prepare(r,p,_,Single))
      _ <- open(db,seed,Bounds.Production,10).use(wrong => refused(wrong.commit(first),Refusal.Deployment))
      _ <- IO(assertEquals(db.rows(MongoTransferStage.collection.name),Vector.empty))
      ready <- drive(pair.source,target,r,Single,p); _ <- IO { assertEquals(ready.phase,Phase.Ready); assertEquals(db.rows(Users.collection.name).size,users.size) }
    } yield () } }.unsafeRunSync()
  }
  database.test("a one-record runner cannot consume a blocked mutation and its windows in one promotion") { db =>
    val (row,blocks) = result(90,BlockBytes); val seed = authoritySeed.copy(records = authoritySeed.records ++ (row +: blocks))
    F.memory(seed,F.Options()).use { pair => open(db,seed,Single).use { target => for {
      rm <- prepare(pair.source,target,seed); (r,m) = rm
      e <- refused(pair.source.exporting(Single)(target.preflight(r,m,_)),Refusal.Limit); state <- target.standing()
      _ <- IO { assertEquals(e.kind,Some(row.kind)); assertEquals(e.range,Some(rangeOf(key(row)))); assert(state.isInstanceOf[TargetStanding.Empty]) }
    } yield () } }.unsafeRunSync()
  }
}
