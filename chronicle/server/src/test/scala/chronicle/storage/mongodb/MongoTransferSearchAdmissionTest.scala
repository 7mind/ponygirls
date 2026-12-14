package chronicle.storage.mongodb

import cats.effect.IO
import cats.effect.std.Hotswap
import cats.effect.unsafe.implicits.global
import cats.syntax.all.*
import chronicle.{SearchPolicy, SessionProjection}
import chronicle.storage.transfer.*
import chronicle.storage.transfer.Manifest.*
import chronicle.storage.transfer.{Fixtures as F, TransferPairSupport as Pair}
import java.util.concurrent.atomic.AtomicBoolean
import ponygirls.mongodb.{ServerSuite, TestDatabase}
import ponygirls.retrieval.{RetrievalLayout, RetrievalUnit}
import ponygirls.retrieval.mongodb.{MongoRetrieval, RetrievalLimits}

final class MongoTransferSearchAdmissionTest extends ServerSuite {
  import MongoTransferRegistryImportFixtures.{One, Wide, closeUsers, pages, refused, until}

  private val Heads = SessionProjection.headsNamespace
  private val Pieces = SessionProjection.piecesNamespace
  private val owner = "b&"
  private val reader = "b/"
  private val disabled = "disabled"
  private val group = F.id(301)
  private val otherGroup = F.id(302)
  private val enabled = Vector(owner, reader)
  private val members = Vector(owner, reader, disabled)
  private val directory: Vector[Record] = enabled.map(a => Record.User(a, a, true, "fixture")) :+ Record.User(disabled, disabled, false, "fixture")
  private val accounts: Vector[Record] = Vector(Heads, Pieces).flatMap(ns => enabled.map(Record.AdmissionAccount(ns, _)))
  private val edges: Vector[Record] = Vector(Heads, Pieces).flatMap(ns => members.map(Record.AdmissionMember(ns, _, group.toString)))
  private def closed(users: Vector[Record], rest: Vector[Record]): Vector[Record] =
    closeUsers(F.Seed(F.header(Placement.Store), users ++ rest :+ Record.Epochs(12, 3), Map.empty)).records
  private val records: Vector[Record] = closed(directory, members.map(Record.Member(group, _)) ++ accounts ++ edges ++
    Vector(Record.Group(group, owner, "joined"), Record.Group(otherGroup, owner, "not joined")))

  /** The source serves exactly these rows, closed or not: a directory and facts that disagree reach the importer's own checks. */
  private def served(frozen: Frozen, rows: Map[Kind, Vector[Record]])(kind: Kind, after: Option[Cursor], bounds: Bounds): IO[Page] = IO {
    val last = after.map(_.position match {
      case CursorPosition.Keyset(k) => k
      case _ => throw TransferFailure(Refusal.InvalidCursor, Some(kind))
    })
    val rest = rows(kind).dropWhile(r => last.exists(k => keyOrder.lteq(key(r), k)))
    val taken = rest.take(bounds.records)
    Page(taken, Option.when(rest.size > taken.size)(Cursor(kind, ExportWitness.Source(frozen).snapshot, CursorPosition.Keyset(key(taken.last)))))
  }

  private def frozen(db: TestDatabase, input: Vector[Record], seam: MongoTransfer.Seam = MongoTransfer.Seam.none)(
    work: (MongoTransfer, IO[MongoTransfer], Pair.Slice) => IO[Unit]): Unit = {
    val seed = F.Seed(F.header(Placement.Store), input, Map.empty)
    Hotswap.create[IO, MongoTransfer].use { handles =>
      val reopen = handles.swap(MongoTransferProtocolTest.open(db, seed, seam = seam, bounds = Wide))
      for {
        t <- reopen
        id <- t.targetId
        frozen = Frozen(FreezeRequest(FreezeId(seed.header.freeze), id, Placement.Store), seed.header)
        byKind = input.groupBy(_.kind).view.mapValues(_.sortBy(key)(using keyOrder)).toMap
        source = F.frozenSlice(frozen, byKind, served(frozen, byKind), IO.unit)
        manifest <- source.exporting(Wide)(ExportView.scan(_, Wide))
        _ <- work(t, reopen, Pair.Slice(source, manifest, Reservation(frozen, manifest.root), byKind))
      } yield ()
    }.unsafeRunSync()
  }

  private def timed[A](name: String)(run: => A): A = {
    val start = System.nanoTime()
    val load = java.nio.file.Files.readString(java.nio.file.Path.of("/proc/loadavg")).takeWhile(_ != ' ')
    try run finally println(f"search admission $name%s ${(System.nanoTime() - start) / 1000000.0}%.1f ms at load $load%s")
  }

  /** A change of the product made through the adapter's own admission writes. */
  private def change(db: TestDatabase, namespace: String)(write: RetrievalUnit => Unit): IO[Unit] = IO.blocking {
    val index = new MongoRetrieval(namespace, None, SearchPolicy.candidatesPerLeg, None, RetrievalLimits.production, RetrievalLayout.Manifest)
    db.store().write(unit => write(index.on(unit)))
  }

  database.test("actual admission reads back in manifest order, a lost promotion reply writes no second fact and a changed fact is refused") { db =>
    timed("copy, lost reply, readback") {
      val armed = new AtomicBoolean(false)
      val fault = new MongoTransfer.Seam {
        override def after(step: MongoTransfer.Step): Unit =
          if (step == MongoTransfer.Step.Link && armed.compareAndSet(true, false)) throw TransferFailure(Refusal.Interrupted)
      }
      frozen(db, records, fault) { (initial, reopen, slice) =>
        val r = slice.reservation
        val store = db.store()
        val prior = slice.rows(Kind.OwnerTarget).last
        for {
          copied <- Pair.copy(initial, slice, Wide)
          p <- until(initial, slice.source, r, Wide, copied)(_.phase match {
            case Phase.Link(raw) =>
              val at = MongoTransferControl.position(raw)
              at.promoting && at.last == MongoTransferStage.id(key(prior))
            case _ => false
          })
          head <- IO.blocking(store.read(_.head))
          _ <- IO(armed.set(true))
          _ <- refused(initial.fill(r, p, Wide), Refusal.Interrupted)
          fresh <- reopen
          receipt <- fresh.committed(r, p.sequence).map(_.getOrElse(fail("no durable admission receipt")))
          durable <- fresh.journal(r)
          replay <- fresh.fill(r, p, Wide)
          _ <- IO.blocking {
            assertEquals(replay, receipt)
            assertEquals(durable, receipt.next)
            assertEquals(store.read(_.head), head + 1)
            assertEquals(db.rows(MongoRetrieval.AdmissionAccounts).size, 1)
          }
          _ <- Pair.fill(fresh, r, Wide, durable)
          _ <- fresh.exporting(Wide)(ExportView.scan(_, Wide)).map(slice.manifest.requireSame)
          _ <- fresh.exporting(One) { view => for {
            a <- pages(view, Kind.AdmissionAccount)
            e <- pages(view, Kind.AdmissionMember)
            _ <- IO {
              assertEquals(a, accounts)
              assertEquals(e, edges.sortBy(key)(using keyOrder))
            }
          } yield () }
          scanned = fresh.exporting(One)(ReadbackWitness.scan(slice.manifest, _, One))
          _ <- change(db, Pieces)(_.setAdmissionMembership(disabled, group.toString, false))
          lost <- refused(scanned, Refusal.MissingLink)
          _ <- IO(assertEquals(lost.kind, Some(Kind.AdmissionMember)))
          _ <- change(db, Pieces)(_.setAdmissionMembership(disabled, group.toString, true))
          _ <- scanned
          _ <- change(db, Pieces)(_.setAdmissionEnabled(disabled, true))
          extra <- refused(scanned, Refusal.MissingLink)
          _ <- IO(assertEquals(extra.kind, Some(Kind.AdmissionAccount)))
        } yield ()
      }
    }
  }

  // The admitted census: one namespace's keys of a kind, held and ordered at readback.
  private val measuredKeys = Vector.tabulate(Wide.records)(i => f"user$i%03d" + "x" * 1024)
  private def censusRecords(keys: Vector[String]): Vector[Record] =
    closed(keys.map(a => Record.User(a, a, true, "fixture"): Record), Vector(Heads, Pieces).flatMap(ns => keys.map(Record.AdmissionAccount(ns, _))))

  database.test("measure the admitted census of one namespace") { db =>
    timed("census") {
      frozen(db, censusRecords(measuredKeys)) { (target, _, slice) => for {
        copied <- Pair.copy(target, slice, Wide)
        staged <- IO.blocking {
          db.rows(MongoTransferStage.collection.name).filter(MongoTransferStage.kindOf(_) == Kind.AdmissionAccount)
            .groupBy(_.getDocument("row").getString("namespace").getValue).view.mapValues(_.map(MongoTransferStage.size).sum).toMap
        }
        _ <- until(target, slice.source, slice.reservation, Wide, copied)(_.phase == Phase.Ready)
        _ <- target.exporting(Wide) { view => for {
          start <- IO.monotonic
          rows <- pages(view, Kind.AdmissionAccount)
          end <- IO.monotonic
          _ <- IO {
            assertEquals(rows, slice.rows(Kind.AdmissionAccount))
            println(f"search admission census measured ${(end - start).toNanos / 1000000.0}%.1f ms; ${rows.size} facts in two namespaces, " +
              s"stage charge ${staged(Heads)}/${staged(Pieces)} bytes, frames ${rows.map(encode(_).size.toLong).sum} bytes")
          }
        } yield () }
      } yield () }
    }
  }

  database.test("an admission census beyond the limit is refused before reservation") { db =>
    timed("census refusal") {
      val extra = "zzz"
      frozen(db, censusRecords(measuredKeys.take(Wide.records) :+ extra)) { (target, _, slice) => for {
        before <- Pair.pristine(target)
        err <- refused(slice.source.exporting(Wide)(target.preflight(slice.reservation, slice.manifest, _)), Refusal.Limit)
        after <- Pair.pristine(target)
        _ <- IO {
          assertEquals(err.kind, Some(Kind.AdmissionAccount))
          assertEquals(err.range, Some(rangeOf(key(Record.AdmissionAccount(Heads, extra)))))
          assertEquals(after, before)
        }
      } yield () }
    }
  }

  private val omitted = Record.AdmissionMember(Pieces, disabled, group.toString)
  private val substituted = Record.AdmissionMember(Pieces, disabled, otherGroup.toString)
  for ((label, edit, offending) <- Vector[(String, Vector[Record] => Vector[Record], Kind)](
    ("a missing membership edge of a disabled member in one namespace", _.filterNot(_ == omitted), Kind.AdmissionMember),
    ("the absence of the whole membership kind", _.filterNot(_.kind == Kind.AdmissionMember), Kind.AdmissionMember),
    ("an equally numerous substitution of a group", _.map(r => if (r == omitted) substituted else r), Kind.AdmissionMember),
    ("an enabled projection of a disabled user", _ :+ Record.AdmissionAccount(Heads, disabled), Kind.AdmissionAccount),
    ("a missing account of an enabled user in one namespace", _.filterNot(_ == Record.AdmissionAccount(Pieces, reader)), Kind.AdmissionAccount)
  )) database.test(s"stage refuses $label before promotion") { db =>
    timed(label) {
      frozen(db, edit(records)) { (target, _, slice) => for {
        copied <- Pair.copy(target, slice, Wide)
        failed <- refused(Pair.fill(target, slice.reservation, Wide, copied), Refusal.MissingLink)
        _ <- IO.blocking {
          assertEquals(failed.kind, Some(offending))
          assertEquals(db.rows(Users.collection.name), Vector.empty)
          assertEquals(db.rows(Sharing.members.name), Vector.empty)
          assertEquals(db.rows(MongoRetrieval.AdmissionAccounts), Vector.empty)
          assertEquals(db.rows(MongoRetrieval.AdmissionEdges), Vector.empty)
        }
      } yield () }
    }
  }

  for ((label, bad, offending) <- Vector[(String, Record, Kind)](
    ("a namespace that is not Chronicle's", Record.AdmissionAccount("foreign", owner), Kind.AdmissionAccount),
    ("a group that is not a canonical UUID", Record.AdmissionMember(Heads, owner, group.toString.toUpperCase), Kind.AdmissionMember)
  )) database.test(s"preflight refuses $label") { db =>
    frozen(db, records :+ bad) { (target, _, slice) => for {
      before <- Pair.pristine(target)
      err <- refused(slice.source.exporting(Wide)(target.preflight(slice.reservation, slice.manifest, _)), Refusal.InvalidRecord)
      after <- Pair.pristine(target)
      _ <- IO { assertEquals(err.kind, Some(offending)); assertEquals(after, before) }
    } yield () }
  }
}
