package manure.storage.mongodb

import cats.effect.IO
import com.mongodb.client.model.Filters
import java.time.Clock
import java.util.concurrent.CompletableFuture
import java.util.concurrent.atomic.AtomicReference
import manure.{AuthReads,AuthTxn,Exact,StoreAuthReads,StoreAuthTxn}
import manure.storage.RootLease
import org.bson.BsonDocument
import ponygirls.auth.mongodb.MongoAccounts
import ponygirls.mongodb.{MongoStore,Query,ReadUnit,WriteUnit}

private[mongodb] object Collections:
  val Root = "manure_root"
  val Binding = "binding"
  val Receipt = "receipt"
  val Artifacts = "manure_artifacts"
  val Creator = "creator"
  val Edits = "manure_edits"
  val Author = "author"

/** None for `binding` means startup did not enforce a persistent binding. Such a start is still fenced by the
  * migration receipt. The documents are compared in the writer's snapshot; the runtime's head check prevents a
  * writer from committing against a snapshot that predates a concurrent migration. */
private[mongodb] final case class RootAccepted(receipt: Option[BsonDocument],binding: Option[Option[BsonDocument]])

final class RootBindingChanged private[mongodb] () extends RuntimeException("root-binding-changed")

private[mongodb] final class RootFence:
  private val accepted = new AtomicReference(Option.empty[RootAccepted])
  private val raised = new CompletableFuture[Unit]()

  def accept(found: RootAccepted): Unit = accepted.set(Some(found))
  def refused: IO[Unit] = IO.fromCompletableFuture(IO(raised.thenApply[Unit](_ => ())))

  def verify(view: ReadUnit): Unit =
    val start = accepted.get().getOrElse(throw new IllegalStateException("manure invariant: writing before root startup"))
    val roots = view.in(Collections.Root)
    if raised.isDone || roots.get(Collections.Receipt) != start.receipt || !start.binding.forall(_ == roots.get(Collections.Binding)) then
      raised.complete(())
      throw new RootBindingChanged()

private[mongodb] final class ReadingUnit(val view: ReadUnit,val accounts: AuthReads)
private[mongodb] final class WritingUnit(val view: WriteUnit,val accounts: AuthTxn)

/** One Mongo transaction per call; account and service writes use that same transaction. Blocking holds the
  * caller (and its payload scopes) until the writing unit is answered, even if the caller is cancelled. */
private[mongodb] final class MongoUnits(store: MongoStore,root: RootLease,fence: RootFence,clock: Clock):
  def transaction[A](work: WritingUnit => A): IO[A] = IO.blocking(store.write { view =>
    val result = root.run {
      fence.verify(view)
      MongoAccounts.writing(view,clock,identity) { accounts =>
        // The creators are read by their index. The edits have none on the author: every edit is read for a name
        // that no edit records.
        val auth = new StoreAuthTxn(accounts,() => MongoAccounts.initializeLayout(view),username => {
          Exact.utf8(username)
          view.in(Collections.Artifacts).first(Query(Filters.eq(Collections.Creator,username))).nonEmpty
        },username => {
          Exact.utf8(username)
          view.in(Collections.Edits).first(Query(Filters.eq(Collections.Author,username))).nonEmpty
        })
        work(new WritingUnit(view,auth))
      }
    }
    root.validate()
    result
  })

  def read[A](work: ReadingUnit => A): IO[A] = IO.blocking(store.read { view =>
    root.run(MongoAccounts.reading(view,clock)(reads => work(new ReadingUnit(view,new StoreAuthReads(reads)))))
  })
