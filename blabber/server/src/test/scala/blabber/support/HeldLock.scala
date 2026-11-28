package blabber.support

import cats.effect.{IO, Resource}
import cats.syntax.all.*
import java.sql.Connection
import java.util.concurrent.{CompletableFuture, CountDownLatch}
import ponygirls.runtime.JdbcDatabase
import scala.util.Using

/** A transaction of its own that takes locks (`lock`) and keeps them while the resource is open: acquired once `lock`
  * has run, released (the transaction ends) when the resource closes, on every way out. A holder that fails before it
  * holds fails the acquisition, so a failing step fails the test and never strands the holder or hangs it. */
object HeldLock {
  def resource(database: JdbcDatabase)(lock: Connection => Unit): Resource[IO, Unit] = Resource.make(IO.defer {
    val held = new CompletableFuture[Unit]
    val release = new CountDownLatch(1)
    database.transaction { c => lock(c); held.complete(()); release.await() }.start.flatMap { holder =>
      IO.race(IO.fromCompletableFuture(IO.pure(held)), holder.joinWithNever).flatMap {
        case Left(_) => IO.pure((holder, release))
        case Right(_) => IO.raiseError(new AssertionError("the lock holder ended before it held its locks"))
      }.onError { case _ => IO(release.countDown()) *> holder.cancel }
    }
  }) { (holder, release) => IO(release.countDown()) *> holder.joinWithNever }.void

  /** `SELECT … FOR UPDATE` of one row by its text or numeric key. */
  def row(table: String, key: String, value: Any)(c: Connection): Unit =
    Using.resource(c.prepareStatement(s"SELECT 1 FROM $table WHERE $key = ? FOR UPDATE")) { s => s.setObject(1, value); s.executeQuery().close() }
}
