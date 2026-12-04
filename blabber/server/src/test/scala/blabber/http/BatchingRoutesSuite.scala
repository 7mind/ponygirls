package blabber.http

import blabber.support.{BatchingHeldRoutes, BatchingPullStore, ChatSuite, FailingChatStore, FailurePoint, HeldRoutes, HeldStore, StoreEntry}
import cats.effect.IO
import cats.syntax.all.*
import ponygirls.storage.{StorageFailure, StorageFailureClass}

/** The routes over a store that writes the acknowledgements of pulls later, in steps, with the steps held back
  * ([[BatchingPullStore]] over a store that fails where the case says): what several requests are answered whose
  * acknowledgements one failed step took. */
abstract class BatchingRoutesCases(leg: HeldRoutes) extends ChatSuite {
  private def check(name: String)(body: (Routes, HeldStore[FailingChatStore]) => IO[Unit]): Unit = test(name) { run(leg.routes.use(body.tupled)) }
  private def answer(reply: Reply): (Int, Option[String], Option[String]) = (reply.status, reply.code, reply.header("Retry-After"))
  /** The pulls of two sessions, their acknowledgements taken by one step, which the store fails as armed (or not). */
  private def step(routes: Routes, store: HeldStore[FailingChatStore], failure: Option[StorageFailure]): IO[List[Reply]] = for {
    _ <- store.hold
    pulls <- List(routes.pull(Accounts.Alice, "pi:a1", after = 0), routes.pull(Accounts.Bob, "pi:b1", after = 0)).traverse(_.start)
    _ <- eventually("two pulls have read their answers and wait for a step")(store.waiting.map(_ == 2))
    _ <- failure.traverse_(store.inner.failNext(StoreEntry.Transaction, _, FailurePoint.Refused))
    _ <- store.release
    replies <- pulls.traverse(_.joinWithNever)
  } yield replies

  check("pulls whose acknowledgements one step took are each answered as that step ended: refused for another writer, unavailable with the shortest wait and no failure line; refused as too large, an outage's answer and a line each; and answered when the step is made") { (routes, store) => for {
    _ <- routes.attach(Accounts.Alice, "pi:a1", "api").map(reply => assertEquals(reply.status, 200))
    _ <- routes.attach(Accounts.Bob, "pi:b1", "reviewer").map(reply => assertEquals(reply.status, 200))
    failures = (lines: Vector[String]) => lines.filter(_.startsWith("blabber failure"))
    before <- (routes.lines.get.map(failures), store.steps).tupled
    refused <- step(routes, store, Some(FailingChatStore.failure(StorageFailureClass.ConflictWithWriter)))
    quiet <- (routes.lines.get.map(failures), store.steps).tupled
    _ = assertEquals((refused.map(answer), quiet), (List.fill(2)((503, Some("unavailable"), Some("1"))), before))
    large <- step(routes, store, Some(FailingChatStore.failure(StorageFailureClass.UnitTooLarge)))
    lines <- routes.lines.get.map(failures)
    _ = assertEquals((large.map(answer), lines.drop(before._1.size)), (List.fill(2)((503, Some("unavailable"), Some("5"))), Vector.fill(2)("blabber failure route=pull error=unit-too-large")))
    made <- step(routes, store, None)
    steps <- store.steps
    _ = assertEquals((made.map(_.status), steps), (List(200, 200), before._2 :+ 2))
  } yield () }
}

/** The test store over the in-memory composition ([[BatchingPullStore]]). */
final class BatchingRoutesSuite extends BatchingRoutesCases(BatchingHeldRoutes)
/** The same case on Blabber's storage on ClickHouse, the store that fails under its steps and the steps held through
  * the hook it is built with ([[blabber.support.ClickHouseHeld]]). */
final class ClickHouseHeldRoutesSuite extends BatchingRoutesCases(blabber.support.ClickHouseHeld) {
  /** The bound of a case is the leg's (owner decision Q297). */
  override protected def bound: scala.concurrent.duration.FiniteDuration = blabber.support.ClickHouseAdapter.bound
}
