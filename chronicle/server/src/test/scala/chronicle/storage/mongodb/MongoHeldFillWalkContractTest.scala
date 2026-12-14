package chronicle.storage.mongodb

import cats.effect.IO
import chronicle.*
import com.mongodb.client.model.Filters
import java.util.UUID
import ponygirls.mongodb.{Query,Stored}

final class MongoHeldFillWalkContractTest private (backend: MongoHeldMixedBackend) extends HeldFillWalkContract(backend) {
  def this() = this(new MongoHeldMixedBackend)

  protected def lane(a: SessionArchive): HeldFillWalk.Lane = {
    val active=backend.world.deployment(a)
    new MongoHeldFillWalk(active.storage,active.catalog,active.kept,MongoHeldReading)
  }
  protected def mixedInstall(a: SessionArchive): HeldMixedInstallFixture=backend.world.damage
  override protected def runVerification(reading: HeldSearchVerify.Lane,beforeSecondLook: IO[Unit])
    (report: HeldSearchVerify.Finding => Unit): IO[Boolean] = new MongoHeldSearchVerify(reading,beforeSecondLook).run(report)
  /** The generic head install needs a sealed result on its first call; this store seals over several calls, so its own
    * install (exact projection) runs after the detach on the one writer, with the two pieces switches it uses reserved. */
  protected def installForeign(f: PiecesPreparationContract.Fixture,plant: HeldMixedInstallFixture.ForeignInstall): Unit =
    backend.world.active.storage.searchUnits.get.writeJoined(MongoSearchUnits.Switches(pieces=2,heads=0)) { (_,_,pieces,_) =>
      PiecesPurge.detach(pieces,plant.source.toString)
      MongoHeadDualWrite.install(pieces,plant.projection,plant.request)
    }

  private def storage(a: SessionArchive): MongoStorage = a.asInstanceOf[MongoStorage]
  protected def nativePointer(a: SessionArchive,id: UUID): Option[UUID] =
    storage(a).reading(Sources.get(_,id).get.published.map(_.generation))
  protected def rawClearPointer(a: SessionArchive,id: UUID): Unit = storage(a).writing { unit =>
    val before=Sources.get(unit,id).get
    require(before.published.nonEmpty)
    Sources.collection.in(unit).put(Sources.document(before.copy(published=None)))
  }
  protected def generationRetired(a: SessionArchive,id: UUID): Boolean = storage(a).reading(Generations.get(_,id).get.retired)
  private def posting(a: SessionArchive,id: UUID): Option[Stored] = storage(a).reading { unit =>
    val words=SearchDocs.words
    words.in(unit).first(Query(Filters.eq(SearchEntry.Id,id.toString))).map(Stored(words.name,_))
  }
  protected def postingPresent(a: SessionArchive,id: UUID): Boolean=posting(a,id).nonEmpty
  protected def dropPosting(a: SessionArchive,id: UUID): Unit = {
    val key=posting(a,id).get.id
    require(storage(a).writing(unit => SearchDocs.words.in(unit).delete(key)))
    assertEquals(storage(a).reading(SearchDocs.words.in(_).get(key)),None)
  }
  override def munitTestTransforms: List[TestTransform] = super.munitTestTransforms :+
    new TestTransform("MongoDB walk elapsed time and host load",t => t.withBody(() => MongoHeldFillFixture.timed(t.name)(t.body())))
}
