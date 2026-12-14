package chronicle.storage.clickhouse

import chronicle.*
import io.circe.Json
import java.lang.reflect.InvocationTargetException
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import ponygirls.clickhouse.{Row as NativeRow}
import ponygirls.retrieval.{AdmissionPage, Incarnation, ManifestHead, ManifestPin, RetrievalReads, ValueCorpus}
import scala.collection.mutable
import scala.util.{Failure, Success, Try}

/** The store-neutral contract of serving a restored (earlier-space) publication, over the ordinary verification leg's
  * fixture ([[ClickHouseVerifyLegFixture]]: the actual joined Archive, the fill and the owner directory that the contract writes
  * through), with the held switch leg's lane ([[ClickHouseHeldSwitchLegFixture.lane]]) bound to the archive that each deployment
  * of the case started, and the restored-routes fixture's doors ([[ClickHouseRestoredRoutesFixture.Deployment]]): one storage and
  * profile for the MCP door and the joined Archive door, a separate writer for the consent change.
  *
  * Damage is planted in the store's own stored form, and the planted row and its anchor are read back by a handle of an engine
  * of its own, as native rows, before a door is called (the head beside them, and [[terminal]], are read in a fresh snapshot
  * of the deployment's own storage):
  *  - the terminal row. The receipt is the one leaf `/receipt` (missing) or `/receipt/0/0`, `/receipt/1/2` (a life or a
  *    metadata revision of another head) of the body of the stored `HeldRestore` row, its kind, key and nonce kept; a row of a
  *    foreign birth or revision binding is the canonical row of the rebound seal. A life that is not the target's is not an
  *    image that the product's decoder returns, so [[terminal]] reads the stored image with the receipt taken out, takes the
  *    receipt's life and head from the stored leaves, and shows that the decoder refuses exactly where the life is not the
  *    target's. Each plant first finds the stored row to be the image of the plant before it (or the original), and the plant
  *    differs from the ORIGINAL canonical row in exactly the intended leaf.
  *  - the posting. A posting row of `ch_pieces` carries chunk, words, cost and link and no writer. The native attribution of a
  *    posting is the batch (`ch.batch`) that names its stage: the batch's key and `a2` carry the origin, the writer generation;
  *    the reader finds the batches under the prefix of the generation that the lineage's segment names as the slot's writer. A
  *    posting is misattributed by re-keying its batch under another origin (a delete and a put in one unit; the batch's stage,
  *    vectors, range and body are kept, the key's sequence number is the first free under the new origin), and the posting's
  *    row, the vector row and every other batch are read again and found unchanged. A deleted posting is the one physical row
  *    removed, read again as absent.
  *  - the delivered bodies and the validated locators are observed inside the real borrower of the joined Archive. */
private[clickhouse] object ClickHouseHeldServingLegFixture {
  import ChronicleKinds.{Batch, HeldRestore}
  import ClickHouseRestoredRoutesFixture.{Deployment, NativePosting}
  import munit.Assertions.*

  val backend: PiecesPreparationContract.Backend = ClickHouseVerifyLegFixture

  def archive(a: SessionArchive): ClickHouseHeldProofLegFixture.Archive = ClickHouseHeldProofLegFixture.archive(a)

  // ---- the deployments ----------------------------------------------------------------------------------------------

  /** Both doors over the storage and the profile of the deployment that the archive is. */
  def deployment(a: SessionArchive, beforeFence: () => Unit = () => ()): Deployment = {
    val h = archive(a)
    new Deployment(h.native, h.catalog.preferred, beforeFence)
  }

  private def enabledOf(reads: RetrievalReads): Set[String] = {
    val found = Set.newBuilder[String]
    var after = Option.empty[String]
    var more = true
    while (more) {
      val page = reads.admissionAccounts(after, AdmissionPage.MaxLimit)
      found ++= page.rows
      after = page.next
      more = page.next.nonEmpty
    }
    found.result()
  }

  /** The configured enabled states are the enabled accounts of BOTH admission namespaces of the deployment's storage. No
    * consent is written: the plant only reads the facts a start (or a restart) left. */
  def admitted(a: SessionArchive, settings: Config): Unit = {
    val wanted = settings.users.filter(_.enabled).map(_.id).toSet
    val (pieces, heads) = archive(a).units.readSnapshot((_, _, pieces, heads) => (enabledOf(pieces), enabledOf(heads)))
    assertEquals(pieces, wanted, "the enabled accounts of the pieces namespace are not the configured ones")
    assertEquals(heads, wanted, "the enabled accounts of the heads namespace are not the configured ones")
    println(s"held serving deployment admits ${wanted.toVector.sorted.mkString(",")} in the pieces and the heads namespace")
  }

  // ---- the stored terminal row ----------------------------------------------------------------------------------------

  private def parsed(text: String): Json = io.circe.parser.parse(text).fold(e => fail(s"a body is not JSON: $e"), identity)

  /** The leaves at which two bodies differ: a path for each, where a value of another type or a missing member is one. */
  private def differences(a: Json, b: Json, path: String = ""): List[String] = (a.asObject, b.asObject) match {
    case (Some(x), Some(y)) => (x.keys.toList ++ y.keys.toList).distinct.flatMap { k =>
      (x(k), y(k)) match {
        case (Some(p), Some(q)) => differences(p, q, s"$path/$k")
        case _ => List(s"$path/$k")
      }
    }
    case _ => (a.asArray, b.asArray) match {
      case (Some(x), Some(y)) if x.size == y.size => x.zip(y).zipWithIndex.flatMap { case ((p, q), i) => differences(p, q, s"$path/$i") }.toList
      case _ => if (a == b) Nil else List(path)
    }
  }

  private def receiptJson(r: HeldRestoreJournal.Receipt): Json = Json.arr(
    Json.arr(Json.fromLong(r.life.epoch), Json.fromBoolean(r.life.live)),
    Json.arr(Json.fromString(r.head.pin.version), Json.fromString(r.head.pin.id), Json.fromString(r.head.metadataRevision)))

  private def leaf(json: Json, path: Int*): Json = path.foldLeft(json)((at, i) => at.asArray.flatMap(_.lift(i)).getOrElse(fail(s"no leaf $path in $json")))

  /** What the stored image says, in the types of the row, without the product decoder's check of the receipt's life against
    * the target: the image with the receipt taken out is canonical (the product decodes it), and the receipt is the one the
    * stored leaves name. Where the product decodes the image itself the two are equal; where it refuses, the receipt's life is
    * not the target's. */
  def decoded(id: UUID, native: NativeRow): HeldRestoreJournal.Row = {
    val body = parsed(native.body)
    val stored = body.hcursor.downField("receipt").focus.getOrElse(fail("the stored row has no receipt member"))
    val product = Try(ClickHouseHeldRestoreRows.current(id, native))
    if (stored.isNull) product.get
    else {
      val bare = native.copy(body = body.hcursor.downField("receipt").set(Json.Null).top.getOrElse(fail("no body")).noSpaces)
      val row = ClickHouseHeldRestoreRows.current(id, bare)
      val life = Incarnation(leaf(stored, 0, 0).asNumber.flatMap(_.toLong).getOrElse(fail("no epoch")), leaf(stored, 0, 1).asBoolean.getOrElse(fail("no live flag")))
      val head = ManifestHead(ManifestPin(leaf(stored, 1, 0).asString.get, leaf(stored, 1, 1).asString.get), leaf(stored, 1, 2).asString.get)
      val read = row.copy(receipt = Some(row.installed(life, head)))
      product match {
        case Success(accepted) => assertEquals(accepted, read, "the product's decoding is not the stored leaves")
        case Failure(_) => assertNotEquals(life, row.effective.target.incarnation, "the product refused a receipt of the target's own life")
      }
      read
    }
  }

  /** The case's reading of the terminal row, anchor and head: one fresh snapshot of the deployment's storage, the row
    * decoded by [[decoded]]. */
  def terminal[A](a: SessionArchive, id: UUID)(read: (HeldRestoreJournal.Reader, RetrievalReads) => A): A =
    archive(a).units.readSnapshot { (view, _, index, _) =>
      val journal = ClickHouseHeldRestoreJournal.read(view, id)
      read(new HeldRestoreJournal.Reader {
        def current: Option[HeldRestoreJournal.Row] = view.get(HeldRestore.name, HeldRestore.key(id)).map(decoded(id, _))
        def anchor(life: Incarnation, version: String) = journal.anchor(life, version)
      }, index)
    }

  private final case class Image(original: NativeRow, last: NativeRow)
  private val images = new ConcurrentHashMap[UUID, Image]()
  private val witnesses = new ConcurrentHashMap[ClickHouseFixture, ClickHouseStorage]()
  private val planters = new ConcurrentHashMap[ClickHouseFixture, ClickHouseStorage]()
  /** A handle of an engine of its own reads what a plant wrote, another one writes it. */
  private def witness(f: ClickHouseFixture): ClickHouseStorage = witnesses.computeIfAbsent(f, _ => f.storage(f.engine()))
  private def planter(f: ClickHouseFixture): ClickHouseStorage = planters.computeIfAbsent(f, _ => f.storage(f.engine()))

  private def stored(f: ClickHouseFixture, id: UUID): Option[NativeRow] = witness(f).reading(_.get(HeldRestore.name, HeldRestore.key(id)))

  def plant(a: SessionArchive, damage: HeldServingDamage): Unit = {
    val h = archive(a)
    val id = damage.row.cursor.session
    val before = stored(h.db, id).getOrElse(fail("no stored restoration to damage"))
    val image = images.computeIfAbsent(id, _ => Image(before, before))
    // The row is the image of the plant before this one, or the original: the loop of a case restores nothing between plants.
    assertEquals(before, image.last, "the stored row is not the image of the earlier plant")
    val original = image.original
    assertEquals(parsed(original.body).noSpaces, original.body)
    val nonce = UUID.fromString(original.columns.s1)
    val (wanted, paths): (NativeRow, Option[List[String]]) = damage match {
      case HeldServingDamage.MissingReceipt(row) =>
        assert(row.receipt.isEmpty)
        val body = parsed(original.body).hcursor.downField("receipt").set(Json.Null).top.getOrElse(fail("no body"))
        original.copy(body = body.noSpaces) -> Some(List("/receipt"))
      case HeldServingDamage.BorrowedReceipt(row) =>
        val body = parsed(original.body).hcursor.downField("receipt").set(receiptJson(row.receipt.getOrElse(fail("no receipt")))).top.getOrElse(fail("no body"))
        original.copy(body = body.noSpaces) -> None
      case HeldServingDamage.ForeignBinding(row) =>
        // A foreign birth or revision binding is an input of the seal: the canonical row of the rebound seal, under the same nonce.
        ClickHouseHeldRestoreRows.entry(id, nonce, ClickHouseRestoredRoutesFixture.rebound(row, row.seal.binding)) -> Some(Nil)
    }
    val changed = differences(parsed(original.body), parsed(wanted.body))
    damage match {
      case HeldServingDamage.MissingReceipt(_) => assertEquals(changed, paths.get)
      // One leaf of the stored receipt: the life's epoch or the head's metadata revision, as the plant says.
      case HeldServingDamage.BorrowedReceipt(_) => assert(List(List("/receipt/0/0"), List("/receipt/1/2")).contains(changed), s"a borrowed receipt differs in one leaf: $changed")
      case _ => assertNotEquals(changed, Nil)
    }
    assertEquals((wanted.kind, wanted.key, wanted.columns), (original.kind, original.key, original.columns))
    val anchor = ClickHouseHeldRestoreRows.anchorKey(id, damage.row.stage.get.stage.incarnation, damage.row.stage.get.stage.version)
    val anchored = witness(h.db).reading(_.get(ChronicleKinds.HeldRestoreAnchor.name, anchor))
    val head = h.units.readSnapshot((_, _, index, _) => index.manifestHead(id.toString))
    planter(h.db).writing { view =>
      assertEquals(view.get(HeldRestore.name, HeldRestore.key(id)), Some(image.last), "the row changed before the plant")
      view.put(wanted)
    }
    assertEquals(stored(h.db, id), Some(wanted), "stored form after the plant")
    assertEquals(witness(h.db).reading(_.get(ChronicleKinds.HeldRestoreAnchor.name, anchor)), anchored, "the anchor is not the plant's")
    assertEquals(h.units.readSnapshot((_, _, index, _) => index.manifestHead(id.toString)), head, "the head is not the plant's")
    images.put(id, image.copy(last = wanted))
  }

  // ---- the stored posting ---------------------------------------------------------------------------------------------

  /** The physical key of a posting: the staged row of `ch_pieces`. */
  private final case class Locator(owner: String, source: UUID, stage: String, ordinal: Int) {
    def native: NativePosting = NativePosting(owner, source, stage, ordinal)
  }

  private def locate(f: ClickHouseFixture, chunk: UUID): Locator = {
    val rows = f.db.rows(s"SELECT namespace, source, stage, ordinal FROM ${ChronicleTables.Pieces.name} WHERE JSONExtractString(value,'id')='$chunk'")
    assertEquals(rows.size, 1, "the chunk is not in one physical posting")
    val r = rows.head
    Locator(r.text("namespace"), UUID.fromString(r.text("source")), r.text("stage"), r.whole("ordinal").toInt)
  }

  /** Every batch of the store, read by the witnessing handle: kind `batch`, prefix empty (a case's store holds a handful). */
  private def batches(f: ClickHouseFixture): Vector[NativeRow] = witness(f).reading(_.range(Batch.page()(None, 64)))

  private def batchOf(f: ClickHouseFixture, stage: String): NativeRow = {
    val found = batches(f).filter(_.columns.s1 == stage)
    assertEquals(found.size, 1, s"stage $stage is not named by one batch")
    found.head
  }

  private def physical(f: ClickHouseFixture, at: Locator): Vector[Vector[String]] =
    f.db.rows(s"SELECT value,words,cost,link FROM ${ChronicleTables.Pieces.name} WHERE namespace='${at.owner}' AND source='${at.source}' AND stage='${at.stage}' AND ordinal=${at.ordinal}")
      .map(r => Vector("value", "words", "cost", "link").map(r.text))

  /** The writer of the posting at its key: where it exists, the origin of the batch that names its stage. A posting is
    * read at the same physical key at every call. */
  def reader(f: ClickHouseFixture, chunk: UUID): () => Option[HeldPostingWriter] = {
    val at = locate(f, chunk)
    () => at.native.read(f).map(_ => HeldPostingWriter(BatchRow.value(batchOf(f, at.stage)).origin, None))
  }

  /** Delete the physical posting row; or move the batch that names its stage under another writer, and show that the
    * posting, its vectors and every other batch stand as they were. */
  def damage(f: ClickHouseFixture, chunk: UUID, damage: HeldPostingDamage): Unit = {
    val at = locate(f, chunk)
    val posting = physical(f, at)
    assertEquals(posting.size, 1)
    val all = batches(f)
    val named = batchOf(f, at.stage)
    val b = BatchRow.value(named)
    assertEquals(BatchRow.row(b), named, "the stored batch is not canonical")
    println(s"held serving posting at ${at.owner}/${at.source}/${at.stage}/${at.ordinal}: columns value,words,cost,link only (no writer); " +
      s"named by batch key=${named.key} s1=${named.columns.s1} s2=${named.columns.s2} a1=${named.columns.a1} a2=${named.columns.a2}")
    damage match {
      case HeldPostingDamage.Delete =>
        at.native.delete(f)
        assertEquals(at.native.read(f), None)
        assertEquals(physical(f, at), Vector.empty)
        assertEquals(batches(f), all, "a deleted posting leaves the batches as they were")
      case HeldPostingDamage.Misattribute(writer) =>
        assertNotEquals(b.origin, writer)
        def free(n: Int): Int = if (batches(f).exists(_.key == BatchRow.row(b.copy(origin = writer, n = n)).key)) free(n + 1) else n
        val moved = BatchRow.row(b.copy(origin = writer, n = free(b.n)))
        assertEquals(moved.copy(key = named.key, columns = moved.columns.copy(a2 = named.columns.a2)), named, "only the attribution of the batch differs")
        assertEquals(BatchRow.value(moved).origin, writer)
        planter(f).writing { view =>
          assertEquals(view.get(Batch.name, named.key), Some(named), "the batch changed before the plant")
          assertEquals(view.get(Batch.name, moved.key), None)
          view.delete(Batch.name, named.key)
          view.put(moved)
        }
        assertEquals(witness(f).reading(_.get(Batch.name, named.key)), None)
        assertEquals(witness(f).reading(_.get(Batch.name, moved.key)), Some(moved))
        assertEquals(batches(f).sortBy(_.key), (all.filterNot(_.key == named.key) :+ moved).sortBy(_.key), "only the one batch is moved")
        assertEquals(physical(f, at), posting, "the posting is read again as it was")
        assertEquals(at.native.read(f).map(_.id), Some(chunk))
        println(s"held serving attribution: batch ${named.key} (origin ${b.origin}) is stored again as ${moved.key} (origin $writer, a2=${moved.columns.a2}); posting row, vector stage ${named.columns.s2} and the other batches were read again and are unchanged")
    }
  }

  // ---- delivery ---------------------------------------------------------------------------------------------------------

  /** The real joined Archive borrower of the deployment, with the places that its fields selected (the locators it validated)
    * and the chunks that its hydration returned as available (the bodies it delivered) counted inside its snapshot. The
    * observer of the borrower's own `fetched` is only the announcement of a delivery: it must agree with the delivery. */
  def observing[A](d: Deployment, chunk: UUID)(work: (ManifestArchiveInterfaces.Joined, () => Int, () => Int) => A): A = {
    import ManifestArchiveInterfaces.*
    val began = d.bodies
    began.clear()
    val delivered = mutable.ArrayBuffer.empty[UUID]
    var validated = 0
    val method = classOf[ManifestArchiveClickHouseJoined].getDeclaredMethod("read", classOf[String], classOf[Page], classOf[ReadBudget], classOf[Function1[?, ?]])
    method.setAccessible(true)
    val joined = new Joined {
      protected def read[B](reader: String, page: Page, budget: ReadBudget)(use: ReadUnit => B): B = {
        val observed: ReadUnit => B = unit => use(new ReadUnit {
          export unit.{members, now, rank, remaining, semantic}
          val fields: Fields = new Fields {
            private val underlying = unit.fields
            export underlying.{browse, qualifyingIds, finishClauses}
            def finishList(facts: Facts): Selection = {
              val selected = underlying.finishList(facts)
              validated += selected.places.valuesIterator.flatten.count { place =>
                val address = place.ref.address
                address.corpus == ValueCorpus.Publications && address.id == chunk.toString
              }
              selected
            }
          }
          val hydration: Hydration = new Hydration {
            def bind(address: Address): Bound = unit.hydration.bind(address)
            def piece(ref: Bound): PieceRead = {
              val result = unit.hydration.piece(ref)
              result match {
                case PieceRead.Available(value) => delivered += value.id; ()
                case PieceRead.Retired(_) => ()
              }
              result
            }
          }
        })
        try method.invoke(d.joined, reader, page, budget, observed).asInstanceOf[B]
        catch { case e: InvocationTargetException => throw e.getCause }
      }
    }
    val result = work(joined, () => delivered.size, () => validated)
    assertEquals(delivered.toVector, Vector(chunk))
    assertEquals(delivered.toVector, began.toVector, "a delivery was announced that was not made, or made unannounced")
    result
  }
}
