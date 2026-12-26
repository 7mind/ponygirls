package haystack.storage

import cats.effect.IO
import cats.syntax.all.*
import haystack.domain.*
import java.util.concurrent.ConcurrentLinkedQueue
import scala.jdk.CollectionConverters.*
import TestSupport.*
import TransferSupport.*

/** The contract of [[StoreExport]]: what a store gives a migration, whatever keeps it. */
abstract class StoreExportContract(adapter: StorageAdapter) extends ContractSuite {
  private def all[A](read: Option[String] => IO[ExportPiece[A]]): IO[Vector[Vector[A]]] = {
    def loop(after: Option[String], pieces: Vector[Vector[A]]): IO[Vector[Vector[A]]] = read(after).flatMap(piece => piece.next.fold(IO.pure(pieces :+ piece.records))(next => loop(Some(next), pieces :+ piece.records)))
    loop(None, Vector.empty)
  }
  private def started(store: StoreUnderTest): IO[HaystackStorage & StoreExport] = IO(store.source(policy, profile, indexing)).flatTap(storage => storage.migrate(Activity) *> storage.initializeProjection)

  test("an export gives every revision and every recorded write once, as the ports answer them, in pieces within their bounds, the revisions of an item in order and its last one current [" + adapter.label + "]") {
    run(adapter.store.use { store => for {
      storage <- started(store)
      written <- corpus(storage.items)
      bounds = PieceBounds(3, 20000)
      (origin, activity, revisions, writes) <- storage.exporting(bounds)(view => (all(view.revisions), all(view.writes)).mapN((revisions, writes) => (view.origin, view.activityProject, revisions, writes)))
      _ = assertEquals(activity, Activity)
      _ = assert(origin.nonEmpty)
      // Within the bounds: at most three records, and more than one only while their texts weigh the bound together.
      _ = assert(revisions.forall(piece => piece.size <= bounds.records && (piece.size == 1 || piece.map(_.documentCanonical.getBytes("UTF-8").length.toLong).sum <= bounds.bytes)), revisions.map(_.size))
      _ = assert(revisions.dropRight(1).forall(_.nonEmpty) && writes.dropRight(1).forall(_.size == bounds.records))
      // What the ports answer, revision by revision.
      keys = written.map(_.operation.key).distinct
      expected <- keys.flatTraverse { key => storage.items.history(key).flatMap(_.reverse.traverse { meta =>
        storage.items.revision(key, meta.revision).map(_.get).map(item => RevisionSnapshot(key, meta.revision, item.documentCanonical, item.metadata, meta.tokenId, false)) }) }
      _ = assertEquals(revisions.flatten.map(_.copy(current = false)).sortBy(r => r.key.qualified -> r.revision), expected.sortBy(r => r.key.qualified -> r.revision))
      // The revisions of an item follow each other from 1, and exactly the last is current.
      _ = revisions.flatten.groupBy(_.key).foreach { (key, own) =>
        assertEquals(own.map(_.revision), (1L to own.size.toLong).toVector, key)
        assertEquals(own.map(_.current), Vector.fill(own.size - 1)(false) :+ true, key)
      }
      _ = assertEquals(revisions.flatten.map(_.key).distinct.size, keys.count(key => written.exists(write => write.operation.key == key && write.answer.isRight)))
      // Every write of the corpus, accepted or refused, under its identity and with what it answered; the replay added none.
      _ = assertEquals(writes.flatten.map(write => (write.userId, write.tokenId, write.requestId, write.digest, write.outcome.fold(fault => Left(fault.code -> fault.currentRevision), done => Right(done.revision -> done.metadata)))).toSet,
        written.map(write => (write.principal.userId, write.principal.tokenId, write.operation.requestId, write.operation.digest, write.answer)).toSet)
      _ = assertEquals(writes.flatten.size, written.size)
      _ = assert(writes.flatten.forall(write => !write.outcome.exists(_.replayed)))
      // A second export of the unchanged store names the same store and gives the same from the same positions.
      again <- storage.exporting(bounds)(view => (all(view.revisions), all(view.writes)).mapN((revisions, writes) => (view.origin, revisions, writes)))
      _ = assertEquals(again, (origin, revisions, writes))
    } yield () })
  }

  test("a piece is cut where its bounds fall, also at an item's current revision while items follow: by the number of records and by the weight of the texts every revision is given once, and no piece of several records passes its weight [" + adapter.label + "]") {
    run(adapter.store.use { store => for {
      storage <- started(store)
      heavy = doc("heavy", fields = s"""{"note":"${"word " * 6000}"}""")
      operations = Vector(op("p:a"), op("p:a", 1L, doc("a second")), op("p:b"), op("p:c"), op("p:d", document = heavy))
      _ <- operations.traverse_(storage.items.commit(_, Alice, Now))
      size = (index: Int) => operations(index).documentCanonical.getBytes("UTF-8").length.toLong
      pieces = (bounds: PieceBounds) => storage.exporting(bounds)(view => all(view.revisions)).map { found =>
        assert(found.forall(piece => piece.size == 1 || piece.map(_.documentCanonical.getBytes("UTF-8").length.toLong).sum <= bounds.bytes), found.map(_.size))
        // A store that cannot tell that nothing follows a full piece ends with a piece that holds nothing; no other piece is empty.
        assert(found.dropRight(1).forall(_.nonEmpty), found.map(_.size))
        found.filter(_.nonEmpty).map(_.map(revision => revision.key.qualified -> revision.revision))
      }
      (a, b, c, d) = (Vector("p:a" -> 1L, "p:a" -> 2L), "p:b" -> 1L, "p:c" -> 1L, "p:d" -> 1L)
      // Three records: the piece ends on the only revision of `p:b`, and two items follow.
      records <- pieces(PieceBounds(3, 1L << 30)); _ = assertEquals(records, Vector(a :+ b, Vector(c, d)))
      // The weight of exactly the first three texts: the same cut by weight; then the light text alone, since the
      // heavy one would pass the weight behind it, and the heavy one alone, which passes it by itself.
      weighed <- pieces(PieceBounds(100, size(0) + size(1) + size(2))); _ = assertEquals(weighed, Vector(a :+ b, Vector(c), Vector(d)))
      // One byte less: the third text no longer fits behind the first two.
      lighter <- pieces(PieceBounds(100, size(0) + size(1) + size(2) - 1)); _ = assertEquals(lighter, Vector(a, Vector(b, c), Vector(d)))
      // A piece for each record, and one piece for all.
      single <- pieces(PieceBounds(1, 1L << 30)); _ = assertEquals(single, (a :+ b :+ c :+ d).map(Vector(_)))
      whole <- pieces(PieceBounds(100, 1L << 30)); _ = assertEquals(whole, Vector(a :+ b :+ c :+ d))
    } yield () })
  }

  test("an export is of one state: what is committed while it is open is in none of its pieces, or it fails as written to [" + adapter.label + "]") {
    run(adapter.store.use { store => for {
      storage <- started(store)
      _ <- Vector("p:a", "p:b", "p:c").traverse_(key => storage.items.commit(op(key), Alice, Now))
      result <- storage.exporting(PieceBounds(1, 1000)) { view => for {
        first <- view.revisions(None)
        // Another unit of work of the same store, while the export is open.
        _ <- store.open(policy, profile, indexing).items.commit(op("p:0-before-the-others"), Bot, Later) *> storage.items.commit(op("p:b", 1L, doc("changed")), Bot, Later)
        rest <- all(after => view.revisions(after.orElse(first.next)))
        writes <- all(view.writes)
      } yield (first.records ++ rest.flatten).map(revision => revision.key.qualified -> revision.revision) -> writes.flatten.size }.attempt
      _ = result match {
        case Right(seen) => assertEquals(seen, Vector("p:a" -> 1L, "p:b" -> 1L, "p:c" -> 1L).sorted -> 3)
        case Left(TransferRefused(refusal)) => assertEquals(refusal, TransferRefusal.SourceChanged)
        case Left(other) => throw other
      }
      // The next export is of the store as it is now.
      now <- storage.exporting(PieceBounds(10, 100000))(view => (all(view.revisions), all(view.writes)).mapN((revisions, writes) => revisions.flatten.size -> writes.flatten.size))
      _ = assertEquals(now, 5 -> 5)
    } yield () })
  }

  test("an empty store exports nothing, and a store that was never laid out is refused [" + adapter.label + "]") {
    run(adapter.store.use { store => for {
      refused <- store.source(policy, profile, indexing).exporting(PieceBounds.production)(_ => IO.unit).attempt
      _ = assertEquals(refused.left.toOption.collect { case TransferRefused(refusal) => refusal }, Some(TransferRefusal.SourceNotCurrent))
      storage <- started(store)
      empty <- storage.exporting(PieceBounds.production)(view => (view.revisions(None), view.writes(None)).tupled)
      _ = assertEquals(empty, (ExportPiece(Vector.empty[RevisionSnapshot], None), ExportPiece(Vector.empty[RecordedWrite], None)))
    } yield () })
  }
}
class MemoryStoreExportTest extends StoreExportContract(MemoryStorageAdapter)
class PostgresStoreExportTest extends StoreExportContract(PostgresStorageAdapter)
class ClickHouseStoreExportTest extends StoreExportContract(ClickHouseStorageAdapter)

/** The contract of [[StoreImport]]: what a store takes of a migration and what it refuses, whatever keeps it. The
  * pieces are made by hand: no export gives what these cases need a store to refuse. */
abstract class StoreImportContract(adapter: StorageAdapter) extends ContractSuite {
  private val source = ImportSource("store-of-the-case", "content-of-the-case")
  private val text = doc("imported")
  private def revision(key: String, number: Long, current: Boolean, by: String = "alice", created: java.time.Instant = Now, document: String = text): RevisionSnapshot =
    RevisionSnapshot(QualifiedId.decodeKey(key), number, op(document = document).documentCanonical, ItemMetadata(created, "alice", Now.plusSeconds(number), by), "token-" + number, current)
  private def write(request: String, outcome: Either[Fault, CommitSuccess] = Left(Fault("conflict", "revision conflict", Some(2L)))): RecordedWrite =
    RecordedWrite("alice", "t1", request, op().digest, outcome, Now)
  private def refused(unit: IO[Unit], refusal: TransferRefusal): IO[Unit] = unit.attempt.map(result => assertEquals(result.left.toOption.collect { case TransferRefused(found) => found }, Some(refusal)))
  /** What the store holds, as its own export gives it. */
  private def held(target: HaystackStorage & StoreExport): IO[(Vector[RevisionSnapshot], Vector[RecordedWrite])] =
    target.exporting(PieceBounds(1000, 1L << 30))(view => (view.revisions(None), view.writes(None)).mapN((revisions, writes) => revisions.records -> writes.records))
  private def importing(body: (StoreUnderTest, HaystackStorage & StoreImport & StoreExport) => IO[Unit]): Unit = run(adapter.store.use { store =>
    val target = store.target(policy, profile, indexing)
    target.importState.map(assertEquals(_, ImportState.Empty)) *> target.beginImport(Activity, source, "start") *> body(store, target)
  })
  private def progress(target: StoreImport, sequence: Long, resume: String): IO[Unit] = target.importState.map(assertEquals(_, ImportState.Unfinished(source, ImportProgress(sequence, resume))))

  test("an import fills an empty store piece by piece and records how far it came; until its last unit no server starts on the store, after it the store is a store as any other [" + adapter.label + "]") {
    importing { (store, target) => for {
      _ <- progress(target, 0L, "start")
      _ <- target.importRevisions(1L, Vector(revision("p:a", 1L, false), revision("p:a", 2L, false, by = "bot")), "after one")
      _ <- progress(target, 1L, "after one")
      // An item goes on in the next piece, and an empty piece is a piece.
      _ <- target.importRevisions(2L, Vector(revision("p:a", 3L, true), revision("q:b", 1L, true)), "after two")
      _ <- target.importRevisions(3L, Vector.empty, "after three")
      committed = Right(CommitSuccess(3L, ItemMetadata(Now, "alice", Later, "bot"), false))
      _ <- target.importWrites(4L, Vector(write(requestId()), write(requestId(), committed)), "after four")
      _ <- progress(target, 4L, "after four")
      server = store.open(policy, profile, indexing)
      unfinished <- (server.migrate(Activity).attempt, server.initializeProjection.attempt).tupled
      _ = assertEquals(unfinished, (Left(Fault("config", StoreImport.UnfinishedText)), Left(Fault("config", StoreImport.UnfinishedText))))
      _ <- refused(target.completeImport(3L), TransferRefusal.OutOfOrder)
      _ <- target.completeImport(4L)
      _ <- target.importState.map(assertEquals(_, ImportState.Complete(source)))
      _ <- server.migrate(Activity) *> server.initializeProjection
      current <- server.items.current(ItemKey("p", "a")).map(_.map(item => (item.revision, item.documentCanonical, item.metadata)))
      _ = assertEquals(current, Some((3L, op(document = text).documentCanonical, ItemMetadata(Now, "alice", Now.plusSeconds(3), "alice"))))
      history <- server.items.history(ItemKey("p", "a"))
      _ = assertEquals(history, Vector(RevisionMeta(3L, Now.plusSeconds(3), "alice", "token-3"), RevisionMeta(2L, Now.plusSeconds(2), "bot", "token-2"), RevisionMeta(1L, Now.plusSeconds(1), "alice", "token-1")))
      all <- server.items.allCurrent().map(_.map(_.key.qualified).sorted); _ = assertEquals(all, Vector("p:a", "q:b"))
      // The store goes on as one that commits wrote: the next revision, and another project is still refused.
      next <- server.items.commit(op("p:a", 3L, doc("after the import")), Bot, Later); _ = assertEquals(next.revision, 4L)
      other <- store.open(policy, profile, indexing).migrate("another-project").attempt; _ = assertEquals(other, Left(Fault("config", "activity namespace mismatch")))
      // Nothing more is imported into it.
      _ <- refused(target.importRevisions(5L, Vector(revision("p:late", 1L, true)), "late"), TransferRefusal.NotImporting)
      _ <- refused(target.completeImport(4L), TransferRefusal.NotImporting)
      _ <- refused(target.beginImport(Activity, source, "start"), TransferRefusal.TargetOccupied)
    } yield () }
  }

  test("a piece that is not the next one is refused, sent twice or ahead of its turn, and changes nothing [" + adapter.label + "]") {
    importing { (_, target) => for {
      _ <- target.importRevisions(1L, Vector(revision("p:a", 1L, true)), "one")
      before <- held(target)
      _ <- refused(target.importRevisions(1L, Vector(revision("p:a", 1L, true)), "again"), TransferRefusal.OutOfOrder)
      _ <- refused(target.importRevisions(1L, Vector(revision("p:other", 1L, true)), "again"), TransferRefusal.OutOfOrder)
      _ <- refused(target.importRevisions(3L, Vector(revision("p:b", 1L, true)), "ahead"), TransferRefusal.OutOfOrder)
      _ <- refused(target.importWrites(0L, Vector(write(requestId())), "behind"), TransferRefusal.OutOfOrder)
      _ <- refused(target.importWrites(3L, Vector(write(requestId())), "ahead"), TransferRefusal.OutOfOrder)
      _ <- progress(target, 1L, "one")
      after <- held(target); _ = assertEquals(after, before)
      _ <- target.importRevisions(2L, Vector(revision("p:b", 1L, true)), "two") *> progress(target, 2L, "two")
    } yield () }
  }

  test("revisions that are not 1 to the current one, in order and of one creation, are refused whole, within a piece and across pieces; an import does not end on an item without its current revision [" + adapter.label + "]") {
    importing { (_, target) => for {
      _ <- refused(target.importRevisions(1L, Vector(revision("p:a", 2L, true)), "x"), TransferRefusal.BrokenChain)
      _ <- refused(target.importRevisions(1L, Vector(revision("p:a", 1L, false), revision("p:a", 3L, true)), "x"), TransferRefusal.BrokenChain)
      _ <- refused(target.importRevisions(1L, Vector(revision("p:a", 1L, false), revision("p:b", 1L, true)), "x"), TransferRefusal.BrokenChain)
      _ <- refused(target.importRevisions(1L, Vector(revision("p:a", 1L, true), revision("p:a", 2L, true)), "x"), TransferRefusal.BrokenChain)
      _ <- refused(target.importRevisions(1L, Vector(revision("p:a", 1L, false), revision("p:a", 2L, true, created = Later)), "x"), TransferRefusal.BrokenChain)
      // The good revision that came before the bad one in its piece is not kept either.
      nothing <- held(target); _ = assertEquals(nothing, (Vector.empty, Vector.empty))
      _ <- progress(target, 0L, "start")
      _ <- target.importRevisions(1L, Vector(revision("p:a", 1L, false)), "open")
      _ <- refused(target.importRevisions(2L, Vector(revision("p:a", 3L, true)), "x"), TransferRefusal.BrokenChain)
      _ <- refused(target.importRevisions(2L, Vector(revision("p:b", 1L, true)), "x"), TransferRefusal.BrokenChain)
      _ <- refused(target.importRevisions(2L, Vector(revision("p:a", 1L, true)), "x"), TransferRefusal.BrokenChain)
      _ <- refused(target.completeImport(1L), TransferRefusal.BrokenChain)
      _ <- target.importState.map(state => assert(state.isInstanceOf[ImportState.Unfinished]))
      _ <- target.importRevisions(2L, Vector(revision("p:a", 2L, true)), "closed") *> target.completeImport(2L)
    } yield () }
  }

  test("an item and a recorded write arrive once: a second one is refused, in its piece or in a later one, before or after the keys the import has reached, and what the store holds stays [" + adapter.label + "]") {
    importing { (_, target) => for {
      // Keys in an order that is not the order of their qualified ids: a key before one the import has reached is no duplicate by that.
      _ <- target.importRevisions(1L, Vector(revision("p:m", 1L, true), revision("p:z", 1L, true), revision("p:a", 1L, true)), "one")
      _ <- target.importRevisions(2L, Vector(revision("a:first", 1L, false), revision("a:first", 2L, true), revision("p:b", 1L, true)), "two")
      _ <- refused(target.importRevisions(3L, Vector(revision("p:n", 1L, true), revision("p:m", 1L, true)), "x"), TransferRefusal.Duplicate)
      _ <- refused(target.importRevisions(3L, Vector(revision("p:z", 1L, true)), "x"), TransferRefusal.Duplicate)
      _ <- refused(target.importRevisions(3L, Vector(revision("zz:new", 1L, true), revision("zz:new", 1L, true)), "x"), TransferRefusal.Duplicate)
      _ <- refused(target.importRevisions(3L, Vector(revision("a:first", 1L, true)), "x"), TransferRefusal.Duplicate)
      first = requestId()
      _ <- target.importWrites(3L, Vector(write(first)), "three")
      _ <- refused(target.importWrites(4L, Vector(write(requestId()), write(first)), "x"), TransferRefusal.Duplicate)
      again = requestId()
      _ <- refused(target.importWrites(4L, Vector(write(again), write(again)), "x"), TransferRefusal.Duplicate)
      found <- held(target)
      _ = assertEquals(found._1.map(r => r.key.qualified -> r.revision).sorted, Vector("a:first" -> 1L, "a:first" -> 2L, "p:a" -> 1L, "p:b" -> 1L, "p:m" -> 1L, "p:z" -> 1L))
      _ = assertEquals(found._2.map(_.requestId), Vector(first))
      _ <- progress(target, 3L, "three")
    } yield () }
  }

  test("a record the store's readers would not read is refused: a text outside the envelope, a write of another digest format or spelling of its request, an outcome told as a replay [" + adapter.label + "]") {
    importing { (_, target) => for {
      _ <- refused(target.importRevisions(1L, Vector(revision("p:a", 1L, true).copy(documentCanonical = """{"title":"no shape"}""")), "x"), TransferRefusal.InvalidRecord)
      _ <- refused(target.importRevisions(1L, Vector(revision("p:a", 1L, true).copy(documentCanonical = "not json")), "x"), TransferRefusal.InvalidRecord)
      _ <- refused(target.importRevisions(1L, Vector(revision("p:a", 1L, true).copy(key = ItemKey("", "a"))), "x"), TransferRefusal.InvalidRecord)
      _ <- refused(target.importWrites(1L, Vector(write(requestId()).copy(digest = OperationDigest("haystack-op-v1", "00"))), "x"), TransferRefusal.InvalidRecord)
      _ <- refused(target.importWrites(1L, Vector(write(requestId().toUpperCase)), "x"), TransferRefusal.InvalidRecord)
      _ <- refused(target.importWrites(1L, Vector(write(requestId(), Right(CommitSuccess(1L, ItemMetadata(Now, "a", Now, "a"), true)))), "x"), TransferRefusal.InvalidRecord)
      nothing <- held(target); _ = assertEquals(nothing, (Vector.empty, Vector.empty))
      _ <- progress(target, 0L, "start")
    } yield () }
  }

  test("an import retains the identities its revisions name by the revisions alone: the creator of an item and the author of a revision that no recorded write names are names nobody registers under afterwards, as the principal of a recorded write is; a name nothing holds is free [" + adapter.label + "]") {
    importing { (store, target) =>
      // Pieces made by hand, as a store holds them whose ledger has no row of an author: an item created by one
      // identity and revised by another, and one recorded write, of a third. Each name has capitals.
      def by(creator: String, author: String)(record: RevisionSnapshot): RevisionSnapshot = record.copy(metadata = record.metadata.copy(createdBy = creator, modifiedBy = author))
      for {
        _ <- target.importRevisions(1L, Vector(by("FormerCreator", "FormerCreator")(revision("p:a", 1L, false)), by("FormerCreator", "LaterAuthor")(revision("p:a", 2L, true))), "one")
        _ <- target.importWrites(2L, Vector(write(requestId()).copy(userId = "LedgerOnly")), "two")
        _ <- target.completeImport(2L)
        server = store.open(policy, profile, indexing)
        _ <- server.migrate(Activity) *> server.initializeProjection
        answered <- signUps(server, Vector("formercreator", "laterauthor", "ledgeronly", "freshname"))
        _ = assertEquals(answered, Vector(Left("UsernameUnavailable"), Left("UsernameUnavailable"), Left("UsernameUnavailable"), Right("active")))
      } yield ()
    }
  }

  test("an import begins on a store that holds nothing only: a store a server laid out, one that holds an item and one in the middle of an import take none [" + adapter.label + "]") {
    run((adapter.store, adapter.store).tupled.use { (laidOut, written) => for {
      server <- IO(laidOut.open(policy, profile, indexing))
      _ <- server.migrate(Activity)
      target = laidOut.target(policy, profile, indexing)
      _ <- target.importState.map(assertEquals(_, ImportState.Occupied))
      _ <- refused(target.beginImport(Activity, source, "start"), TransferRefusal.TargetOccupied)
      _ <- refused(target.importRevisions(1L, Vector(revision("p:a", 1L, true)), "x"), TransferRefusal.NotImporting)
      _ <- refused(target.completeImport(0L), TransferRefusal.NotImporting)
      // The refusals wrote nothing: the server goes on.
      _ <- server.initializeProjection *> server.items.commit(op(), Alice, Now)
      other = written.open(policy, profile, indexing)
      _ <- other.migrate(Activity) *> other.initializeProjection *> other.items.commit(op(), Alice, Now)
      _ <- written.target(policy, profile, indexing).importState.map(assertEquals(_, ImportState.Occupied))
      _ <- refused(written.target(policy, profile, indexing).beginImport(Activity, source, "start"), TransferRefusal.TargetOccupied)
    } yield () })
    importing { (_, target) => refused(target.beginImport(Activity, ImportSource("another", "content"), "start"), TransferRefusal.TargetOccupied) *> progress(target, 0L, "start") }
  }

  test("an import, ended or not, is left for its source by one unit: from then on no server starts on the store, as a configuration fault that names the source says, and the store takes neither a piece nor the import's last unit nor another import and says that it was left; the same again changes nothing; a store that holds no import of that source is refused and stays as it is [" + adapter.label + "]") {
    val left = Left(Fault("config", StoreImport.retiredText(source.origin)))
    // In the middle of its import.
    importing { (store, target) => for {
      _ <- target.importRevisions(1L, Vector(revision("p:a", 1L, true)), "after one")
      _ <- refused(target.retireImport(ImportSource("another", source.content)), TransferRefusal.NotOfSource)
      _ <- refused(target.retireImport(ImportSource(source.origin, "other content")), TransferRefusal.NotOfSource)
      _ <- progress(target, 1L, "after one")
      _ <- target.retireImport(source)
      _ <- target.importState.map(assertEquals(_, ImportState.Retired(source)))
      server = store.open(policy, profile, indexing)
      start <- (server.migrate(Activity).attempt, server.initializeProjection.attempt).tupled; _ = assertEquals(start, (left, left))
      _ <- refused(target.importRevisions(2L, Vector(revision("q:b", 1L, true)), "after two"), TransferRefusal.NotImporting)
      _ <- refused(target.completeImport(1L), TransferRefusal.NotImporting)
      _ <- refused(target.beginImport(Activity, source, "start"), TransferRefusal.TargetOccupied)
      _ <- target.retireImport(source)
      _ <- target.importState.map(assertEquals(_, ImportState.Retired(source)))
    } yield () }
    // Ended: a store as any other, until it is left.
    importing { (store, target) => for {
      _ <- target.importRevisions(1L, Vector(revision("p:a", 1L, true)), "after one") *> target.completeImport(1L)
      server = store.open(policy, profile, indexing)
      _ <- server.migrate(Activity) *> server.initializeProjection
      _ <- target.retireImport(source)
      _ <- target.importState.map(assertEquals(_, ImportState.Retired(source)))
      again = store.open(policy, profile, indexing)
      start <- (again.migrate(Activity).attempt, again.initializeProjection.attempt).tupled; _ = assertEquals(start, (left, left))
    } yield () }
    // A store a server laid out and one that holds nothing hold no import: nothing is left, and the server goes on.
    run((adapter.store, adapter.store).tupled.use { (laidOut, empty) => for {
      server <- IO(laidOut.open(policy, profile, indexing))
      _ <- server.migrate(Activity)
      _ <- refused(laidOut.target(policy, profile, indexing).retireImport(source), TransferRefusal.NotOfSource)
      _ <- server.migrate(Activity) *> server.initializeProjection *> server.items.commit(op(), Alice, Now)
      _ <- refused(empty.target(policy, profile, indexing).retireImport(source), TransferRefusal.NotOfSource)
      _ <- empty.target(policy, profile, indexing).importState.map(assertEquals(_, ImportState.Empty))
    } yield () })
  }
}
class MemoryStoreImportTest extends StoreImportContract(MemoryStorageAdapter)
class ClickHouseStoreImportTest extends StoreImportContract(ClickHouseStorageAdapter)

/** A migration between two stores ([[StoreMigration]], over the ports alone): what the target answers afterwards, and
  * what a run does that is stopped, repeated or disturbed. */
abstract class StoreTransferContract(from: StorageAdapter, to: StorageAdapter) extends ContractSuite {
  override val munitTimeout = scala.concurrent.duration.Duration(180, "s")
  private val label = from.label + " to " + to.label
  private val small = PieceBounds(3, 20000)
  /** What the corpus wrote: the items' writes and, where the case has the account rows, their secrets. */
  private final class Corpus(val items: Vector[Written], held: Option[ponygirls.auth.AccountTransferSupport.Corpus]) {
    def accounts: ponygirls.auth.AccountTransferSupport.Corpus = held.getOrElse(throw new AssertionError("the case wrote no account rows"))
  }
  /** Two stores of the pair, the first started and filled: with the items' corpus, and with the account library's
    * unless the case asks nothing of the account rows (`itemsOnly`). */
  private def pair(body: (StoreUnderTest, HaystackStorage & StoreExport, Corpus, StoreUnderTest, HaystackStorage & StoreImport & StoreExport) => IO[Unit]): Unit = filled(accounts = true)(body)
  private def itemsOnly(body: (StoreUnderTest, HaystackStorage & StoreExport, Corpus, StoreUnderTest, HaystackStorage & StoreImport & StoreExport) => IO[Unit]): Unit = filled(accounts = false)(body)
  private def filled(accounts: Boolean)(body: (StoreUnderTest, HaystackStorage & StoreExport, Corpus, StoreUnderTest, HaystackStorage & StoreImport & StoreExport) => IO[Unit]): Unit =
    run((from.store, to.store).tupled.use { (first, second) => for {
      source <- IO(first.source(policy, profile, indexing))
      _ <- source.migrate(Activity) *> source.initializeProjection
      written <- corpus(source.items)
      rows <- if (accounts) accountCorpus(source).map(Some(_)) else IO.none
      _ <- body(first, source, new Corpus(written, rows), second, second.target(policy, profile, indexing))
    } yield () })
  /** Every answer of the two ports about the corpus: the items' and the accounts'. */
  private def everything(storage: HaystackStorage, written: Corpus): IO[Vector[(String, Any)]] =
    (answers(storage.items, written.items), accountAnswers(storage, written.accounts), identityAnswers(storage, written.accounts)).mapN(_ ++ _ ++ _)
  private def refusal(result: Either[Throwable, StoreMigration.Summary]): Option[String] = result.left.toOption.map(ponygirls.runtime.StartFailure.unstage(_)._3).collect {
    case StoreMigrationRefused(refusal) => refusal.toString
    case TransferRefused(refusal) => refusal.toString
  }
  private def stopAt(step: StoreMigration.Step): StoreMigration.Step => IO[Unit] = reached => IO.raiseWhen(reached == step)(new IllegalStateException("the run of the case dies here"))

  test("a migration of the corpus in small pieces: the target holds what the source holds, a server starts on it, and every answer of its ports is the source's, a retried write among them [" + label + "]") {
    pair { (first, source, written, second, target) => for {
      _ <- first match {
        case pg: PostgresStorageAdapter.Store => pg.sql { c =>
          for (table <- Vector("enabled_accounts", "memberships", "source_admission", "extra_attributes")) {
            assertEquals(postgres.Sql.rows(c, s"SELECT count(*) FROM pony_retrieval_$table")(_.getLong(1)).head, 0L, table)
          }
        }
        case _ => IO.unit
      }
      lines <- IO(new ConcurrentLinkedQueue[String])
      summary <- migration(source, target, small, lines).run
      _ = assertEquals(summary.content.count(StoreMigration.Revisions), written.items.count(_.answer.isRight).toLong)
      _ = assertEquals(summary.content.count(StoreMigration.Writes), written.items.size.toLong)
      _ = assertEquals(ponygirls.auth.AccountRecord.Kinds.map(summary.content.count), Vector(3L, 5L, 2L, 6L, 1L, 3L, 4L))
      _ <- target.importState.map(state => assert(state.isInstanceOf[ImportState.Complete], state))
      // No line of the run holds a value of the store: names of steps and kinds, and numbers.
      _ = assert(lines.asScala.forall(_.matches("[a-z]+( [a-z]+)*( [a-z-]+=[0-9a-z,]+)*")), lines.asScala.toVector)
      _ = assert(summary.pieces > 12L, summary.pieces)
      server = second.open(policy, profile, indexing)
      _ <- server.migrate(Activity) *> server.initializeProjection
      expected <- everything(source, written)
      found <- everything(server, written)
      _ = expected.zip(found).foreach((first, second) => assertEquals(second, first))
      _ = assertEquals(found.size, expected.size)
      // The identities the items and the ledger name came along with them: nobody registers under an author's name
      // or under the name of a refused write's principal, whatever its capitals were; a name nothing holds is free.
      _ = assertEquals(found.takeRight(3).map(_._2), Vector[Any](Left("UsernameUnavailable"), Left("UsernameUnavailable"), Right("active")))
      // The index is rebuilt by the start: every current item is projected, and a lexical query finds what the source's finds.
      words <- Vector("restored", "zed", "tilde", "alpha", "percent", "restoring").traverse(word => (retrieved(source, word), retrieved(server, word)).tupled)
      _ = words.foreach((first, second) => assertEquals(second, first))
      // The preferences came along: the account that chose not to be indexed (the corpus's `alice`) vetoes the
      // items she wrote on the target as on the source, and the others' are found.
      _ = assertEquals(words.map(_._2.nonEmpty), Vector(true, true, true, false, false, true), words)
      // A second run finds a completed target and does nothing.
      again <- migration(source, target, small, lines).run.attempt
      _ = assertEquals(refusal(again), Some("TargetComplete"))
    } yield () }
  }

  test("a migration in pieces of three records of any weight, which end at items' ends while items follow: the target's own export gives in several pieces what it holds, and the run completes [" + label + "]") {
    itemsOnly { (_, source, written, second, target) => for {
      lines <- IO(new ConcurrentLinkedQueue[String])
      summary <- migration(source, target, PieceBounds(3, 1L << 20), lines).run
      _ = assertEquals(summary.content.count(StoreMigration.Revisions), written.items.count(_.answer.isRight).toLong)
      // The target's content was counted through its export in pieces of three: every piece of revisions of the
      // copy but the last was full, so the verification read as many.
      _ = assert(lines.asScala.count(_.matches("copy kind=revisions piece=[0-9]+ records=3")) >= 5, lines.asScala.toVector)
      server = second.open(policy, profile, indexing)
      _ <- server.migrate(Activity) *> server.initializeProjection
      expected <- answers(source.items, written.items)
      found <- answers(server.items, written.items)
      _ = expected.zip(found).foreach((first, second) => assertEquals(second, first))
    } yield () }
  }

  test("a source of which a row is changed in place while a run copies it, nothing added and nothing removed, fails the run: an account's preference, which no answer of the items shows [" + label + "]") {
    itemsOnly { (first, source, _, second, target) => for {
      lines <- IO(new ConcurrentLinkedQueue[String])
      // An account has a preference: another choice changes its row and its epoch, and adds no row.
      choose = (choice: ponygirls.auth.IndexingChoice) => first.open(policy, profile, indexing).accounts.transaction { store =>
        store.indexing(ponygirls.auth.IndexingService.Haystack, indexing).setChoice("somebody", choice); () }
      _ <- choose(ponygirls.auth.IndexingChoice.Disable)
      changed <- migration(source, target, small, lines, step => IO.whenA(step == StoreMigration.Step.Piece(2L))(choose(ponygirls.auth.IndexingChoice.Enable))).run.attempt
      _ = assertEquals(refusal(changed), Some("SourceChanged"))
      _ <- target.importState.map(state => assert(state.isInstanceOf[ImportState.Unfinished], state))
      refused <- second.open(policy, profile, indexing).migrate(Activity).attempt; _ = assertEquals(refused, Left(Fault("config", StoreImport.UnfinishedText)))
    } yield () }
  }

  test("a run that dies after each unit in turn: the next run goes on after the last piece the target holds, and the last one ends as an uninterrupted run does [" + label + "]") {
    pair { (_, source, written, second, target) => IO.ref(Vector.empty[StoreMigration.Step]).flatMap { steps =>
      val lines = new ConcurrentLinkedQueue[String]
      // Each run goes one unit further than the one before it and dies there; a server never starts in between.
      // Pieces of eight records: several of every kind, the account rows among them, and half the runs of pieces of three.
      def attempt(dieAt: StoreMigration.Step): IO[Either[Throwable, StoreMigration.Summary]] =
        migration(source, target, PieceBounds(8, 20000), lines, step => steps.update(_ :+ step) *> stopAt(dieAt)(step)).run.attempt
      // Until a run ends: the run that is to die at the piece after the last one meets no such piece and completes.
      def onward(sequence: Long, died: Vector[Long]): IO[Vector[Long]] = attempt(StoreMigration.Step.Piece(sequence)).flatMap {
        case Right(_) => IO.pure(died)
        case Left(_) => target.importState.flatMap {
          case ImportState.Unfinished(_, progress) =>
            second.open(policy, profile, indexing).migrate(Activity).attempt.flatMap { refused =>
              assertEquals(refused, Left(Fault("config", StoreImport.UnfinishedText)))
              if (sequence > 80L) IO.raiseError(new AssertionError("the runs do not end")) else onward(sequence + 1, died :+ progress.sequence)
            }
          case other => IO.raiseError(new AssertionError(other))
        }
      }
      for {
        begun <- attempt(StoreMigration.Step.Begun); _ = assert(begun.isLeft)
        _ <- target.importState.map(state => assertEquals(Some(state).collect { case ImportState.Unfinished(_, progress) => progress.sequence }, Some(0L)))
        died <- onward(1L, Vector.empty)
        // Every unit was once the last of a run, in order, and none was made twice.
        seen <- steps.get
        pieces = seen.collect { case StoreMigration.Step.Piece(sequence) => sequence }
        _ = assertEquals(pieces, (1L to pieces.size.toLong).toVector)
        _ = assertEquals(died, pieces)
        _ = assertEquals(seen.count(_ == StoreMigration.Step.Begun), 1)
        _ = assert(pieces.size > 6, pieces)
        _ = assert(Vector("revisions", "writes", "accounts").forall(kind => lines.asScala.count(_.startsWith(s"copy kind=$kind ")) >= 2), lines.asScala.toVector)
        _ <- target.importState.map(state => assert(state.isInstanceOf[ImportState.Complete], state))
        server = second.open(policy, profile, indexing)
        _ <- server.migrate(Activity) *> server.initializeProjection
        // The last run verified the account rows by their content; the items' answers, and that the accounts answer at all.
        expected <- answers(source.items, written.items)
        found <- answers(server.items, written.items)
        _ = expected.zip(found).foreach((first, second) => assertEquals(second, first))
        signedIn <- (source.accounts.read(_.activeImperativeUsers()), server.accounts.read(_.activeImperativeUsers())).tupled
        _ = assertEquals(signedIn, (3, 3))
      } yield ()
    } }
  }

  test("a run that dies when the target is verified and not yet completed is completed by the next run without a piece [" + label + "]") {
    itemsOnly { (_, source, _, second, target) => for {
      lines <- IO(new ConcurrentLinkedQueue[String])
      died <- migration(source, target, PieceBounds(50, 1L << 20), lines, stopAt(StoreMigration.Step.Verified)).run.attempt; _ = assert(died.isLeft)
      refused <- second.open(policy, profile, indexing).migrate(Activity).attempt; _ = assertEquals(refused, Left(Fault("config", StoreImport.UnfinishedText)))
      before = lines.asScala.count(_.startsWith("copy "))
      _ <- migration(source, target, PieceBounds(50, 1L << 20), lines).run
      _ = assertEquals(lines.asScala.count(_.startsWith("copy ")), before)
      _ <- second.open(policy, profile, indexing).migrate(Activity)
    } yield () }
  }

  test("a source that is written while a run copies it fails the run, which completes nothing; the next run refuses the target, as it refuses one of another source and one that a server wrote [" + label + "]") {
    itemsOnly { (first, source, _, second, target) => for {
      lines <- IO(new ConcurrentLinkedQueue[String])
      // A server that was not stopped: a commit through another storage of the source, after the run's second piece.
      disturbed <- migration(source, target, small, lines, step => IO.whenA(step == StoreMigration.Step.Piece(2L))(first.open(policy, profile, indexing).items.commit(op("p:written-meanwhile"), Bot, Later).void)).run.attempt
      _ = assertEquals(refusal(disturbed), Some("SourceChanged"))
      _ <- target.importState.map(state => assert(state.isInstanceOf[ImportState.Unfinished], state))
      refused <- second.open(policy, profile, indexing).migrate(Activity).attempt; _ = assertEquals(refused, Left(Fault("config", StoreImport.UnfinishedText)))
      // The source is not what the target's import began with: no run goes on from it.
      again <- migration(source, target, small, lines).run.attempt
      _ = assertEquals(refusal(again), Some("TargetOtherSource"))
    } yield () }
    run((from.store, to.store).tupled.use { (first, second) => for {
      source <- IO(first.source(policy, profile, indexing))
      _ <- source.migrate(Activity) *> source.initializeProjection *> source.items.commit(op(), Alice, Now)
      server = second.open(policy, profile, indexing)
      _ <- server.migrate(Activity)
      lines = new ConcurrentLinkedQueue[String]
      occupied <- migration(source, second.target(policy, profile, indexing), small, lines).run.attempt
      _ = assertEquals(refusal(occupied), Some("TargetOccupied"))
      other <- new StoreMigration(retirable(source), second.target(policy, profile, indexing), Successor, "another-project", small, _ => IO.unit, _ => IO.unit, IO.pure(false)).run.attempt
      _ = assertEquals(refusal(other), Some("OtherProject"))
      stopped <- new StoreMigration(retirable(source), second.target(policy, profile, indexing), Successor, Activity, small, _ => IO.unit, _ => IO.unit, IO.pure(true)).run.attempt
      _ = assertEquals(refusal(stopped), Some("Interrupted"))
      // None of the refusals wrote to the target: the server on it goes on.
      _ <- server.initializeProjection *> server.items.commit(op(), Alice, Now)
    } yield () })
  }
}
class MemoryToMemoryTransferTest extends StoreTransferContract(MemoryStorageAdapter, MemoryStorageAdapter)
class PostgresToMemoryTransferTest extends StoreTransferContract(PostgresStorageAdapter, MemoryStorageAdapter)
class MemoryToClickHouseTransferTest extends StoreTransferContract(MemoryStorageAdapter, ClickHouseStorageAdapter)
class ClickHouseToMemoryTransferTest extends StoreTransferContract(ClickHouseStorageAdapter, MemoryStorageAdapter)
class ClickHouseToClickHouseTransferTest extends StoreTransferContract(ClickHouseStorageAdapter, ClickHouseStorageAdapter)
/** PostgreSQL to ClickHouse, the pair a deployment migrates: it needs both owned stores, so it runs in the
  * configuration of its own (`BothStoresSuites`, `haystack/scripts/test-both-stores.sh`). */
class BothStoresTransferTest extends StoreTransferContract(PostgresStorageAdapter, ClickHouseStorageAdapter)

/** A migration retires its source, and going back takes it back ([[StoreMigration]], [[StoreReturn]], over the ports
  * alone): on the pairs whose source keeps a retirement (a store on the engine is the source of no tool). */
abstract class StoreRetirementContract(from: StorageAdapter, to: StorageAdapter) extends ContractSuite {
  override val munitTimeout = scala.concurrent.duration.Duration(180, "s")
  private val label = from.label + " to " + to.label
  private val bounds = PieceBounds(50, 1L << 20)
  private val Elsewhere = "memory://127.0.0.1:1/another_store"
  private type Source = HaystackStorage & StoreExport & StoreRetirement
  private val lines = new ConcurrentLinkedQueue[String]
  /** Two stores of the pair, the first started and filled with the items' corpus. */
  private def pair(body: (StoreUnderTest, Source, StoreUnderTest, HaystackStorage & StoreImport & StoreExport) => IO[Unit]): Unit =
    run((from.store, to.store).tupled.use { (first, second) => for {
      source <- IO(retirable(first.source(policy, profile, indexing)))
      _ <- source.migrate(Activity) *> source.initializeProjection
      _ <- corpus(source.items)
      _ <- body(first, source, second, second.target(policy, profile, indexing))
    } yield () })
  private def refusal(result: Either[Throwable, Any]): Option[String] = result.left.toOption.map(ponygirls.runtime.StartFailure.unstage(_)._3).collect {
    case StoreMigrationRefused(refusal) => refusal.toString
    case TransferRefused(refusal) => refusal.toString
  }
  private val dies = new IllegalStateException("the run of the case dies here")
  private def stopAt(step: StoreMigration.Step): StoreMigration.Step => IO[Unit] = reached => IO.raiseWhen(reached == step)(dies)
  private def retirement(source: Source): IO[Option[Retirement]] = source.exporting(bounds)(view => IO.pure(view.retirement))
  /** What a start is told on a store, by a storage opened anew: nothing, or the code and the text of its refusal. */
  private def start(store: StoreUnderTest): IO[Either[String, Unit]] = store.open(policy, profile, indexing).migrate(Activity).attempt.map(_.left.map {
    case fault: Fault => fault.code + ": " + fault.message
    case other => throw other
  })
  private def back(source: Source, target: Option[StoreImport], after: StoreReturn.Step => IO[Unit] = _ => IO.unit, successor: String = Successor): IO[Either[Throwable, Unit]] =
    new StoreReturn(source, cats.effect.Resource.pure(target), successor, line => IO { lines.add(line); () }, after).run.attempt
  private def last(count: Int): Vector[String] = lines.asScala.toVector.takeRight(count)

  test("a migration retires its source when the target is verified and before the target's last unit: a run that dies at the verification leaves the source a store that starts; one that dies between the two leaves both stores refused, the source by a configuration fault that names the target; the next run copies nothing and completes, and then the target starts and the source does not; a run after it finds the target complete [" + label + "]") {
    pair { (first, source, second, target) => for {
      early <- migration(source, target, bounds, lines, stopAt(StoreMigration.Step.Verified)).run.attempt; _ = assert(early.isLeft)
      _ <- retirement(source).map(assertEquals(_, None))
      _ <- start(first).map(assertEquals(_, Right(())))
      died <- migration(source, target, bounds, lines, stopAt(StoreMigration.Step.Retired)).run.attempt; _ = assert(died.isLeft)
      held <- retirement(source); _ = assertEquals(held.map(_.successor), Some(Successor))
      refused <- start(first); _ = assert(refused.left.exists(text => text.startsWith("config: ") && text.contains(Successor)), refused)
      _ <- start(second).map(assertEquals(_, Left("config: " + StoreImport.UnfinishedText)))
      // The same target under another name is another store to the source: the run that would complete it is refused.
      state <- target.importState
      elsewhere <- migration(source, target, bounds, lines, successor = Elsewhere).run.attempt; _ = assertEquals(refusal(elsewhere), Some(s"SourceRetired($Successor)"))
      _ <- target.importState.map(assertEquals(_, state))
      before = lines.asScala.count(_.startsWith("copy "))
      _ <- migration(source, target, bounds, lines).run
      _ = assertEquals(lines.asScala.count(_.startsWith("copy ")), before)
      _ = assertEquals(last(2).head, "retire source")
      _ <- retirement(source).map(assertEquals(_, held))
      _ <- start(second).map(assertEquals(_, Right(())))
      _ <- start(first).map(assertEquals(_, refused))
      again <- migration(source, target, bounds, lines).run.attempt; _ = assertEquals(refusal(again), Some("TargetComplete"))
    } yield () }
  }

  test("a source that is retired for another store, or for this one with other content than it holds, is refused before the target is written to; a store keeps one retirement, takes no other and gives back exactly the one it holds [" + label + "]") {
    pair { (first, source, _, target) => for {
      other <- IO.pure(Retirement.of(Elsewhere, "content"))
      _ <- source.retire(other) *> source.retire(other)
      refused <- migration(source, target, bounds, lines).run.attempt; _ = assertEquals(refusal(refused), Some(s"SourceRetired($Elsewhere)"))
      _ <- target.importState.map(assertEquals(_, ImportState.Empty))
      stale = Retirement.of(Successor, "what the source does not hold")
      _ <- source.retire(stale).attempt.map(result => assertEquals(refusal(result), Some("SourceRetired")))
      _ <- source.restore(stale).attempt.map(result => assertEquals(refusal(result), Some("SourceRetired")))
      _ <- retirement(source).map(assertEquals(_, Some(other)))
      _ <- source.restore(other) *> source.restore(other)
      _ <- retirement(source).map(assertEquals(_, None))
      _ <- start(first).map(assertEquals(_, Right(())))
      _ <- source.retire(stale)
      again <- migration(source, target, bounds, lines).run.attempt; _ = assertEquals(refusal(again), Some(s"SourceRetired($Successor)"))
      _ <- target.importState.map(assertEquals(_, ImportState.Empty))
      _ <- retirement(source).map(assertEquals(_, Some(stale)))
    } yield () }
  }

  test("going back leaves the target for the source and then takes the source back: a run that dies between the two leaves both stores refused, the target by a configuration fault that names the source, and the next run completes; the source then starts again with what it held, the target takes neither a server nor a migration, and there is nothing more to go back from [" + label + "]") {
    pair { (first, source, second, target) => for {
      _ <- migration(source, target, bounds, lines).run
      origin <- source.exporting(bounds)(view => IO.pure(view.origin))
      items <- source.items.allCurrent().map(_.map(item => item.key -> item.revision))
      // For another store than the one the source was retired for, nothing is done.
      other <- back(source, Some(target), successor = Elsewhere); _ = assertEquals(refusal(other), Some(s"RetiredForAnother($Successor)"))
      _ <- start(second).map(assertEquals(_, Right(())))
      died <- back(source, Some(target), _ => IO.raiseError(dies)); _ = assert(died.isLeft && refusal(died).isEmpty, died)
      left = Left("config: " + StoreImport.retiredText(origin))
      _ <- start(second).map(assertEquals(_, left))
      // The target that was left takes no migration, also while the source is still retired for it: the run says so.
      early <- migration(source, target, bounds, lines).run.attempt; _ = assertEquals(refusal(early), Some("TargetRetired"))
      _ <- source.standing.map(found => assertEquals(found.origin -> found.retirement.map(_.successor), origin -> Some(Successor)))
      refused <- start(first); _ = assert(refused.left.exists(_.contains(Successor)), refused)
      _ <- target.importState.map(state => assert(state.isInstanceOf[ImportState.Retired], state))
      done <- back(source, Some(target)); _ = assertEquals(done, Right(()))
      _ = assertEquals(last(3), Vector("source retired", "target retired already", StoreReturn.Restored))
      _ <- start(first).map(assertEquals(_, Right(())))
      _ <- retirement(source).map(assertEquals(_, None))
      after <- first.open(policy, profile, indexing).items.allCurrent().map(_.map(item => item.key -> item.revision)); _ = assertEquals(after, items)
      _ <- start(second).map(assertEquals(_, left))
      onward <- migration(source, target, bounds, lines).run.attempt; _ = assertEquals(refusal(onward), Some("TargetRetired"))
      _ <- retirement(source).map(assertEquals(_, None))
      nothing <- back(source, Some(target)); _ = assertEquals(refusal(nothing), Some("SourceNotRetired"))
    } yield () }
  }

  test("revert probes only the matching target, and an unavailable target requires explicit authorization [" + label + "]") {
    pair { (_, source, _, _) => IO.ref(0).flatMap { probes =>
      val unreachable = cats.effect.Resource.eval(probes.update(_ + 1).as(Left("unavailable")))
      def revert(to: String, allowed: Boolean) = new StoreReturn(source, unreachable, to, _ => IO.unit, _ => IO.unit,
        StoreMigrationRefusal.RetiredForAnother.apply, allowed).run.attempt
      val held = Retirement.of(Successor, "test content")
      for {
        _ <- source.retire(held)
        wrong <- revert(Elsewhere, true)
        _ = assertEquals(wrong.left.toOption.map(ponygirls.runtime.StartFailure.unstage),
          Some(("source", None, StoreMigrationRefused(StoreMigrationRefusal.RetiredForAnother(Successor)))))
        _ <- probes.get.map(assertEquals(_, 0))
        refused <- revert(Successor, false)
        _ = assertEquals(refused.left.toOption.map(ponygirls.runtime.StartFailure.unstage),
          Some(("target", None, StoreMigrationRefused(StoreMigrationRefusal.TargetUnreachable))))
        _ <- retirement(source).map(assertEquals(_, Some(held)))
        missing <- new StoreReturn(source, cats.effect.Resource.pure(Right(None)), Successor, _ => IO.unit, _ => IO.unit,
          StoreMigrationRefusal.RetiredForAnother.apply, withoutTarget = false).run.attempt
        _ = assertEquals(missing.left.toOption.map(ponygirls.runtime.StartFailure.unstage),
          Some(("target", None, StoreMigrationRefused(StoreMigrationRefusal.TargetUnreachable))))
        _ <- retirement(source).map(assertEquals(_, Some(held)))
        allowed <- revert(Successor, true)
        _ = assertEquals(allowed, Right(()))
        _ <- retirement(source).map(assertEquals(_, None))
        _ <- probes.get.map(assertEquals(_, 2))
      } yield ()
    }}
  }

  test("going back from a target that is not the source's migration, or without the target: a target that holds another source's import, or what a server wrote, is refused, and the source stays retired; one that holds nothing has nothing to leave; without the target the run says that it is not retired, takes the source back, and the target starts as before [" + label + "]") {
    pair { (first, source, second, target) => for {
      _ <- migration(source, target, bounds, lines).run
      done <- back(source, None); _ = assertEquals(done, Right(()))
      _ = assertEquals(last(3), Vector("source retired", StoreReturn.NotRetired, StoreReturn.Restored))
      _ <- start(first).map(assertEquals(_, Right(())))
      _ <- start(second).map(assertEquals(_, Right(())))
    } yield () }
    run((from.store, to.store, to.store, to.store).tupled.use { (first, foreign, served, empty) => for {
      source <- IO(retirable(first.source(policy, profile, indexing)))
      _ <- source.migrate(Activity) *> source.initializeProjection *> source.items.commit(op(), Alice, Now)
      held = Retirement.of(Successor, "content")
      _ <- source.retire(held)
      other = foreign.target(policy, profile, indexing)
      _ <- other.beginImport(Activity, ImportSource("another store", "content"), "start")
      another <- back(source, Some(other)); _ = assertEquals(refusal(another), Some("TargetNotOfSource"))
      _ <- other.importState.map(state => assert(state.isInstanceOf[ImportState.Unfinished], state))
      server = served.open(policy, profile, indexing)
      _ <- server.migrate(Activity)
      written <- back(source, Some(served.target(policy, profile, indexing))); _ = assertEquals(refusal(written), Some("TargetNotOfSource"))
      _ <- server.migrate(Activity)
      _ <- retirement(source).map(assertEquals(_, Some(held)))
      done <- back(source, Some(empty.target(policy, profile, indexing))); _ = assertEquals(done, Right(()))
      _ = assertEquals(last(3), Vector("source retired", "target empty", StoreReturn.Restored))
      _ <- retirement(source).map(assertEquals(_, None))
    } yield () })
  }
}
class MemoryToMemoryRetirementTest extends StoreRetirementContract(MemoryStorageAdapter, MemoryStorageAdapter)
class PostgresToMemoryRetirementTest extends StoreRetirementContract(PostgresStorageAdapter, MemoryStorageAdapter)
class MemoryToClickHouseRetirementTest extends StoreRetirementContract(MemoryStorageAdapter, ClickHouseStorageAdapter)
/** PostgreSQL to ClickHouse, the pair a deployment migrates and goes back on (`BothStoresSuites`). */
class BothStoresRetirementTest extends StoreRetirementContract(PostgresStorageAdapter, ClickHouseStorageAdapter)
