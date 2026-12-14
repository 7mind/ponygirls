package chronicle.storage.clickhouse

import chronicle.*
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/** The neutral held fill walk contract's seams over the actual joined Archive of [[ClickHouseHeldProofLegFixture]], on the
  * real fills, historical publications, retirement and transitions of [[ClickHouseFillLegFixture]] (one owned database for
  * each case). The walk is the product's [[ClickHouseHeldFillWalk]] over a storage, its catalog and the occurrence of its
  * deployment observed when the lane is made; the verifier the contract runs is the product's [[ClickHouseHeldSearchVerify]]
  * over that lane's reading. The fill fixture's initial archive is not a native deployment; the case's peer, a storage over
  * the same engine and the same configuration, stands for it, and each archive that a transition starts stands for itself.
  *
  * Damage is planted in the store's own stored form and read back by a handle of an engine of its own before the walk runs:
  *  - the raw published pointer: the source row is read, is the row the plant names, and is then written again with the
  *    pointer alone cleared; the stored row after equals that, the generation row and the scope row are unchanged;
  *  - the posting: the lexical posting of a piece is the body row of its slot in the pieces table; exactly one physical row
  *    is deleted and every other row is still there;
  *  - the foreign install: one joined pieces writer detaches the ordinary life and installs the plant's projection and
  *    request; the contract reads the life, the head, the pin, the version, the owners and the chunk back.
  * A retirement is the store's own ([[ClickHouseStore]]'s `retire`), read back from both the generation and its scope. */
private[clickhouse] object ClickHouseHeldWalkLegFixture extends PiecesPreparationContract.Backend {
  import ChronicleKinds.{Gen, Pub, Src}
  import ClickHouseHeldProofLegFixture.Archive
  import munit.Assertions.*

  val forms = List(SpaceForm.Piece)
  val pieceCountSealCursor: Boolean = ClickHouseFillLegFixture.pieceCountSealCursor

  /** The native deployment each archive of the running case stands for. */
  private val initial = new ConcurrentHashMap[SessionArchive, Archive]()
  private val witnesses = new ConcurrentHashMap[ClickHouseFixture, ClickHouseStorage]()

  def use(config: Config, form: SpaceForm)(work: PiecesPreparationContract.Fixture => Unit): Unit =
    ClickHouseFillLegFixture.use(config, form)(f => within(f, work))
  def withAlternate(config: Config, catalog: IndexProfileCatalog)(work: PiecesPreparationContract.Fixture => Unit): Unit =
    ClickHouseFillLegFixture.withAlternate(config, catalog)(f => within(f, work))

  private def within(f: PiecesPreparationContract.Fixture, work: PiecesPreparationContract.Fixture => Unit): Unit = {
    val peer = ClickHouseHeldProofLegFixture.archive(f.competing)
    require(initial.put(f.archive, peer) == null)
    try work(f) finally { initial.remove(f.archive); witnesses.remove(peer.db); () }
  }

  private def deployment(a: SessionArchive): Archive = Option(initial.get(a)).getOrElse(ClickHouseHeldProofLegFixture.archive(a))

  /** The walk over the deployment, which keeps the occurrence it observed until the walk ends. */
  def lane(a: SessionArchive): HeldFillWalk.Lane = {
    val d = deployment(a)
    new ClickHouseHeldFillWalk(d.native, d.catalog, ClickHouseHeldReading.observe(d.native, d.catalog))
  }

  /** The verifier of the product over the reading of the walk's own lane. */
  def verify(reading: HeldSearchVerify.Lane, beforeSecondLook: cats.effect.IO[Unit])(report: HeldSearchVerify.Finding => Unit): cats.effect.IO[Boolean] =
    new ClickHouseHeldSearchVerify(reading, beforeSecondLook).run(report)

  /** A handle of an engine of its own, which no case writes through. */
  private def witness(d: Archive): ClickHouseStorage = witnesses.computeIfAbsent(d.db, db => db.storage(db.engine()))

  private def sourceRow(d: Archive, id: UUID) = witness(d).reading(_.get(Src.name, Src.key(id)))

  def nativePointer(a: SessionArchive, id: UUID): Option[UUID] =
    sourceRow(deployment(a), id).map(SrcRow.value).flatMap(_.published).map(_.generation)

  /** Only the raw published pointer of the source row is cleared. The stored row is the one named, the stored row after is
    * that row with the pointer alone absent, and the generation and its scope are the same rows as before. */
  def rawClearPointer(a: SessionArchive, id: UUID): Unit = {
    val d = deployment(a)
    val before = sourceRow(d, id).getOrElse(fail("the source row is absent"))
    val source = SrcRow.value(before)
    val pointer = source.published.getOrElse(fail("the source has no published pointer to clear"))
    assertEquals(before, SrcRow.row(source), "the stored source row is not canonical")
    def around = witness(d).reading(view => (view.get(Gen.name, Gen.key(id, pointer.generation)), view.get(Pub.name, PubRow.key(source.owner, id))))
    val related = around
    assert(related._1.nonEmpty && related._2.nonEmpty, "the generation or its scope is absent before the plant")
    val cleared = source.copy(published = None)
    d.native.writing { view =>
      assertEquals(view.get(Src.name, Src.key(id)), Some(before), "the source row changed before the plant")
      view.put(SrcRow.row(cleared))
    }
    assertEquals(sourceRow(d, id), Some(SrcRow.row(cleared)), "the stored source row after the plant")
    assertEquals(SrcRow.value(sourceRow(d, id).get), cleared)
    assertEquals(around, related, "the plant changed the generation or its scope")
  }

  private def generations(d: Archive): Vector[StoredGeneration] = witness(d).reading { view =>
    Users.rest(view, GenRow.kind, view.range(GenRow.kind.page()(None, Users.PageRows))).map(GenRow.value)
  }

  /** The generation's own mark; the scope that names it carries the same one, or the retirement was not the store's. */
  def generationRetired(a: SessionArchive, generation: UUID): Boolean = {
    val d = deployment(a)
    val g = generations(d).find(_.id == generation).getOrElse(fail(s"no generation $generation"))
    witness(d).reading { view =>
      val owner = SrcRow.value(view.get(Src.name, Src.key(g.source)).getOrElse(fail("the source of the generation is absent"))).owner
      val scope = view.get(Pub.name, PubRow.key(owner, g.source)).map(PubRow.value).filter(_.generation == generation)
      scope.foreach(s => assertEquals(s.retired, g.retired, "the scope and the generation disagree on the retirement"))
    }
    g.retired
  }

  private def sql(s: String): String = "'" + s.replace("\\", "\\\\").replace("'", "\\'") + "'"
  private def posting(piece: UUID) = s"JSONExtractString(value,'id')=${sql(piece.toString)}"
  private def count(d: Archive, predicate: String): Long =
    d.db.db.rows(s"SELECT count() AS n FROM ${ChronicleTables.Pieces.name} WHERE $predicate").head.whole("n")

  def postingPresent(a: SessionArchive, piece: UUID): Boolean = count(deployment(a), posting(piece)) > 0

  /** The lexical posting of a piece is its slot's row in the pieces table: that one row is deleted and no other. */
  def dropPosting(a: SessionArchive, piece: UUID): Unit = {
    val d = deployment(a)
    assertEquals(count(d, posting(piece)), 1L, "the posting is not one physical row")
    val others = count(d, s"NOT (${posting(piece)})")
    d.db.db.command(s"ALTER TABLE ${ChronicleTables.Pieces.name} DELETE WHERE ${posting(piece)} SETTINGS mutations_sync=2")
    assertEquals(count(d, posting(piece)), 0L)
    assertEquals(count(d, s"NOT (${posting(piece)})"), others, "the deletion took another row")
  }

  /** Detach and install on one joined pieces writer of the case's deployment. */
  def installForeign(f: PiecesPreparationContract.Fixture, plant: HeldMixedInstallFixture.ForeignInstall): Unit =
    deployment(f.archive).units.writeJoined { (_, _, pieces, _) =>
      PiecesPurge.detach(pieces, plant.source.toString)
      HeadDualWrite.install(pieces, plant.projection, plant.request)
    }

  /** The exact pointed generation's row deleted, the pointer left as it is; both read back by a handle of its own. */
  def deleteGeneration(a: SessionArchive, id: UUID): Unit = {
    val d = deployment(a)
    val g = nativePointer(a, id).getOrElse(fail("the source has no published pointer"))
    val before = witness(d).reading(_.get(Gen.name, Gen.key(id, g))).getOrElse(fail("the pointed generation has no row"))
    d.native.writing { view =>
      assertEquals(view.get(Gen.name, Gen.key(id, g)), Some(before), "the generation row changed before the plant")
      view.delete(Gen.name, Gen.key(id, g))
    }
    assertEquals(witness(d).reading(_.get(Gen.name, Gen.key(id, g))), None)
    assertEquals(nativePointer(a, id), Some(g))
  }

  /** The pointer's revision moved to another number, its generation kept; the whole stored source row is read back. */
  def misbindPointer(a: SessionArchive, id: UUID): Unit = {
    val d = deployment(a)
    val before = sourceRow(d, id).getOrElse(fail("the source row is absent"))
    val source = SrcRow.value(before)
    val pointer = source.published match {
      case Some(p: PublishedGeneration.Lineage) => p
      case other => fail(s"the pointer is not a lineage's: $other")
    }
    val moved = source.copy(published = Some(pointer.copy(revision = pointer.revision + 1)))
    d.native.writing { view =>
      assertEquals(view.get(Src.name, Src.key(id)), Some(before), "the source row changed before the plant")
      view.put(SrcRow.row(moved))
    }
    assertEquals(sourceRow(d, id), Some(SrcRow.row(moved)))
    assertEquals(nativePointer(a, id), Some(pointer.generation))
  }

  /** The parent of the generation the pointer names, as the stored generation row states it. */
  def parentOfPointed(a: SessionArchive, id: UUID): UUID = {
    val d = deployment(a)
    val g = nativePointer(a, id).getOrElse(fail("the source has no published pointer"))
    generations(d).find(_.id == g).flatMap(_.parent).getOrElse(fail("the pointed generation has no parent"))
  }
}
